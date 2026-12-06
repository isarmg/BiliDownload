package cc.kafuu.bilidownload.common.download

import cc.kafuu.bilidownload.common.CommonLibs
import cc.kafuu.bilidownload.common.constant.DashType
import cc.kafuu.bilidownload.common.manager.DownloadManager
import cc.kafuu.bilidownload.common.model.AppModel
import cc.kafuu.bilidownload.common.model.BatchQualityMismatchMode
import cc.kafuu.bilidownload.common.model.ResultWrapper
import cc.kafuu.bilidownload.common.model.bili.BiliDashModel
import cc.kafuu.bilidownload.common.model.bili.BiliResourceModel
import cc.kafuu.bilidownload.common.model.bili.BiliVideoPartModel
import cc.kafuu.bilidownload.common.network.IServerCallback
import cc.kafuu.bilidownload.common.network.manager.NetworkManager
import cc.kafuu.bilidownload.common.network.model.BiliPlayStreamDash
import cc.kafuu.bilidownload.common.network.model.BiliPlayStreamResource
import cc.kafuu.bilidownload.common.room.repository.DownloadRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 批量下载资源列表条目的应用用例。
 *
 * 该类负责资源解析、播放流加载、画质不匹配策略以及下载任务入队；需要用户作出
 * 选择的步骤通过回调交给调用方，因此不依赖具体页面或对话框实现。
 */
class BatchDownloadUseCase(
    private val resolveSources: suspend (
        List<BiliResourceModel>
    ) -> BatchDownloadResolver.ResolveResult = BatchDownloadResolver::resolve,
    private val loadDash: suspend (
        BiliVideoPartModel
    ) -> ResultWrapper<BiliPlayStreamDash, String> = ::loadPartDash,
    private val mismatchModeProvider: () -> BatchQualityMismatchMode = {
        AppModel.batchQualityMismatchMode
    },
    private val enqueueDownload: suspend (
        BiliVideoPartModel,
        List<BiliDashModel>
    ) -> Boolean = ::enqueuePart,
    private val readDownloadSize: suspend (BiliPlayStreamResource, Int) -> DownloadSize =
        DownloadSizeReader::read,
    private val isAlreadyQueued: suspend (BiliVideoPartModel) -> Boolean = {
        DownloadRepository.hasActiveTask(bvid = it.bvid, cid = it.cid)
    },
) {
    enum class DownloadScope {
        PREFERRED_PART,
        ALL_PARTS,
    }

    data class ScopeSelectionRequest(
        val sourceCount: Int,
        val totalPartCount: Int,
        val resolveFailureCount: Int,
    )

    data class StreamSelectionRequest(
        /** 首次选择时为空，由 UI 使用通用标题。 */
        val partTitle: String?,
        val dash: BiliPlayStreamDash,
    )

    /** 按照实际选中的音视频流统计待提交的分集。 */
    data class Review(
        val partCount: Int,
        val skippedCount: Int,
        val downloadSize: DownloadSize,
    )

    private data class PlannedPart(
        val part: BiliVideoPartModel,
        val streams: BatchDownloadResolver.StreamSelection,
        val durationSeconds: Int,
    )

    private data class DownloadPlan(
        val parts: List<PlannedPart>,
        val skippedCount: Int,
    )

    sealed interface Result {
        data object NoCandidates : Result
        data object Cancelled : Result

        data class Completed(
            val addedCount: Int,
            val skippedCount: Int,
            val requestedPartCount: Int,
        ) : Result
    }

    /** 已完成处理的分 P 数量；跳过数包括解析失败、规格不匹配和已有活动任务。 */
    data class Progress(
        val processedCount: Int,
        val total: Int,
        val addedCount: Int,
        val skippedCount: Int,
        val isPreparing: Boolean = false,
    )

    /** 解析列表资源并确定下载范围，按分 P 身份去重后逐项入队。 */
    suspend fun execute(
        sources: List<BiliResourceModel>,
        selectScope: suspend (ScopeSelectionRequest) -> DownloadScope?,
        selectStreams: suspend (
            StreamSelectionRequest
        ) -> BatchDownloadResolver.StreamSelection?,
        confirmDownloads: (suspend (Review) -> Boolean)? = null,
    ): Result {
        val resolveResult = resolveSources(sources)
        if (resolveResult.candidates.isEmpty()) return Result.NoCandidates

        val scope = selectDownloadScope(resolveResult, selectScope) ?: return Result.Cancelled
        val parts = resolveResult.candidates.flatMap { candidate ->
            when (scope) {
                DownloadScope.PREFERRED_PART -> listOf(candidate.preferredPart)
                DownloadScope.ALL_PARTS -> candidate.parts
            }
        }.distinctBy { it.bvid to it.cid }

        return enqueueParts(
            parts = parts,
            resolveFailureCount = resolveResult.failures.size,
            selectStreams = selectStreams,
            confirmDownloads = confirmDownloads,
        )
    }

    /**
     * 使用详情页已取得的分 P 快照建任务，无需再次解析稿件。
     *
     * 单项失败计入跳过数；协程取消会停止后续入队，已创建的任务继续由下载服务管理。
     * [onProgress] 在调用协程内回报已处理数量，首次规格选择取消时返回 [Result.Cancelled]。
     */
    suspend fun executeParts(
        parts: List<BiliVideoPartModel>,
        selectStreams: suspend (StreamSelectionRequest) -> BatchDownloadResolver.StreamSelection?,
        onProgress: (Progress) -> Unit = {},
        confirmDownloads: (suspend (Review) -> Boolean)? = null,
    ): Result = enqueueParts(
        parts = parts.distinctBy { it.bvid to it.cid },
        resolveFailureCount = 0,
        selectStreams = selectStreams,
        onProgress = onProgress,
        confirmDownloads = confirmDownloads,
    )

    private suspend fun selectDownloadScope(
        result: BatchDownloadResolver.ResolveResult,
        selectScope: suspend (ScopeSelectionRequest) -> DownloadScope?,
    ): DownloadScope? {
        if (result.candidates.none { it.parts.size > 1 }) {
            return DownloadScope.PREFERRED_PART
        }

        return selectScope(
            ScopeSelectionRequest(
                sourceCount = result.candidates.size,
                totalPartCount = result.candidates.sumOf { it.parts.size },
                resolveFailureCount = result.failures.size,
            )
        )
    }

    /** 先解析并确认全部待下载分集，用户确认后才允许建任务。 */
    private suspend fun enqueueParts(
        parts: List<BiliVideoPartModel>,
        resolveFailureCount: Int,
        selectStreams: suspend (
            StreamSelectionRequest
        ) -> BatchDownloadResolver.StreamSelection?,
        onProgress: (Progress) -> Unit = {},
        confirmDownloads: (suspend (Review) -> Boolean)?,
    ): Result {
        val plan = preparePlan(
            parts = parts,
            resolveFailureCount = resolveFailureCount,
            selectStreams = selectStreams,
            checkQueuedTasks = confirmDownloads != null,
            onProgress = onProgress,
        ) ?: return Result.Cancelled
        if (confirmDownloads != null && plan.parts.isNotEmpty()) {
            val review = Review(
                partCount = plan.parts.size,
                skippedCount = plan.skippedCount,
                downloadSize = readPlanSize(plan = plan),
            )
            if (!confirmDownloads(review)) return Result.Cancelled
        }

        // 复用现有原子建任务入口，其他页面可能在预览期间先创建同一分集的任务。
        var addedCount = 0
        var skippedCount = plan.skippedCount
        onProgress(Progress(0, plan.parts.size, addedCount, skippedCount))
        for ((index, entry) in plan.parts.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (enqueueIfAvailable(part = entry.part, streams = entry.streams)) addedCount++
            else skippedCount++
            onProgress(Progress(index + 1, plan.parts.size, addedCount, skippedCount))
        }
        return Result.Completed(addedCount, skippedCount, parts.size)
    }

    /** 固定实际流选择，预览前跳过已在队列中的分集，数据库建任务时再次去重。 */
    private suspend fun preparePlan(
        parts: List<BiliVideoPartModel>,
        resolveFailureCount: Int,
        selectStreams: suspend (StreamSelectionRequest) -> BatchDownloadResolver.StreamSelection?,
        checkQueuedTasks: Boolean,
        onProgress: (Progress) -> Unit,
    ): DownloadPlan? {
        val plannedParts = mutableListOf<PlannedPart>()
        var skippedCount = resolveFailureCount
        var preferred: BatchDownloadResolver.StreamSelection? = null
        onProgress(Progress(0, parts.size, 0, skippedCount, isPreparing = true))

        // 先检查队列与播放流可用性，后续分集只在规格不匹配并要求询问时重新选流。
        for ((index, part) in parts.withIndex()) {
            currentCoroutineContext().ensureActive()
            val dash =
                if (checkQueuedTasks && checkAlreadyQueued(part = part)) null else loadAvailableDash(
                    part
                )
            if (dash == null) {
                skippedCount++
            } else {
                val streams = if (preferred == null) {
                    selectStreams(StreamSelectionRequest(null, dash))
                        ?.also { preferred = it } ?: return null
                } else {
                    resolveStreams(part, dash, preferred, selectStreams)
                }
                if (streams == null || (streams.videoStream == null && streams.audioStream == null)) {
                    skippedCount++
                } else {
                    plannedParts += PlannedPart(
                        part = part,
                        streams = streams,
                        durationSeconds = dash.duration
                    )
                }
            }
            onProgress(Progress(index + 1, parts.size, 0, skippedCount, isPreparing = true))
        }
        return DownloadPlan(parts = plannedParts, skippedCount = skippedCount)
    }

    /** 分组测量已选流，超过批次的探测时间后使用已知结果和估算。 */
    private suspend fun readPlanSize(plan: DownloadPlan): DownloadSize {
        val sources = plan.parts.flatMap { entry ->
            listOfNotNull(entry.streams.videoStream, entry.streams.audioStream)
                .map { resource -> resource to entry.durationSeconds }
        }
        val sizes = arrayOfNulls<DownloadSize>(sources.size)

        // 已完成的探测结果保留，即使慢速 CDN 导致批次整体达到等待上限。
        withTimeoutOrNull(BATCH_SIZE_TIMEOUT_MILLIS) {
            for (group in sources.indices.chunked(SIZE_PROBE_GROUP_SIZE)) {
                coroutineScope {
                    for (index in group) {
                        launch {
                            val (resource, durationSeconds) = sources[index]
                            sizes[index] = readDownloadSize(resource, durationSeconds)
                        }
                    }
                }
            }
        }
        return sources.foldIndexed(DownloadSize()) { index, total, (resource, durationSeconds) ->
            total + (sizes[index] ?: DownloadSizeReader.estimate(resource, durationSeconds))
        }
    }

    /** 预览排除已活动的任务，检查失败时交由最终的事务判断。 */
    private suspend fun checkAlreadyQueued(part: BiliVideoPartModel): Boolean = try {
        isAlreadyQueued(part)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    /** 将单项网络或解析错误转为跳过，取消始终交给调用方处理。 */
    private suspend fun loadAvailableDash(part: BiliVideoPartModel): BiliPlayStreamDash? = try {
        (loadDash(part) as? ResultWrapper.Success)?.value
            ?.takeIf { !it.video.isNullOrEmpty() || it.getAllAudio().isNotEmpty() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /** 只提交含有效资源的任务，保留底层去重结果与取消语义。 */
    private suspend fun enqueueIfAvailable(
        part: BiliVideoPartModel,
        streams: BatchDownloadResolver.StreamSelection,
    ): Boolean {
        val resources = buildDashModels(streams)
        if (resources.isEmpty()) return false
        return try {
            enqueueDownload(part, resources)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun resolveStreams(
        part: BiliVideoPartModel,
        dash: BiliPlayStreamDash,
        preferred: BatchDownloadResolver.StreamSelection,
        selectStreams: suspend (
            StreamSelectionRequest
        ) -> BatchDownloadResolver.StreamSelection?,
    ): BatchDownloadResolver.StreamSelection? {
        BatchDownloadResolver.selectExactStreams(
            preferred.videoStream,
            preferred.audioStream,
            dash,
        )?.let { return it }

        return when (mismatchModeProvider()) {
            BatchQualityMismatchMode.AUTO_FALLBACK ->
                BatchDownloadResolver.selectCompatibleStreams(
                    preferred.videoStream,
                    preferred.audioStream,
                    dash,
                )

            BatchQualityMismatchMode.ASK -> selectStreams(
                StreamSelectionRequest(partTitle = part.name, dash = dash)
            )

            BatchQualityMismatchMode.SKIP -> null
        }
    }

    private fun buildDashModels(
        streams: BatchDownloadResolver.StreamSelection
    ) = buildList {
        streams.videoStream?.let {
            add(BiliDashModel.create(DashType.VIDEO, it))
        }
        streams.audioStream?.let {
            add(BiliDashModel.create(DashType.AUDIO, it))
        }
    }

    companion object {
        private const val SIZE_PROBE_GROUP_SIZE = 12
        private const val BATCH_SIZE_TIMEOUT_MILLIS = 8_000L

        private suspend fun loadPartDash(
            part: BiliVideoPartModel
        ): ResultWrapper<BiliPlayStreamDash, String> =
            suspendCancellableCoroutine { continuation ->
                val call = NetworkManager.biliVideoRepository.requestPlayStreamDash(
                    part.bvid,
                    part.cid,
                    object : IServerCallback<BiliPlayStreamDash> {
                        override fun onSuccess(
                            httpCode: Int,
                            code: Int,
                            message: String,
                            data: BiliPlayStreamDash,
                        ) {
                            if (continuation.isActive) {
                                continuation.resume(ResultWrapper.Success(data))
                            }
                        }

                        override fun onFailure(httpCode: Int, code: Int, message: String) {
                            if (continuation.isActive) {
                                continuation.resume(ResultWrapper.Error(message))
                            }
                        }
                    }
                )
                continuation.invokeOnCancellation { call.cancel() }
            }

        private suspend fun enqueuePart(
            part: BiliVideoPartModel,
            resources: List<BiliDashModel>,
        ): Boolean = DownloadManager.startDownload(
            context = CommonLibs.requireContext(),
            bvid = part.bvid,
            cid = part.cid,
            resources = resources,
            directoryHint = part.directoryHint,
        )
    }
}
