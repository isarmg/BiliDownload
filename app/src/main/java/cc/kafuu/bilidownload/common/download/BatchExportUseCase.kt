package cc.kafuu.bilidownload.common.download

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import cc.kafuu.bilidownload.common.CommonLibs
import cc.kafuu.bilidownload.common.constant.DownloadResourceType
import cc.kafuu.bilidownload.common.model.AppModel
import cc.kafuu.bilidownload.common.room.entity.DownloadResourceEntity
import cc.kafuu.bilidownload.common.room.repository.DownloadRepository
import cc.kafuu.bilidownload.common.storage.ExportFileTransfer
import cc.kafuu.bilidownload.common.storage.ExportProgress
import cc.kafuu.bilidownload.common.utils.DownloadFileNameUtils
import cc.kafuu.bilidownload.common.utils.ExportFileNameUtils
import cc.kafuu.bilidownload.common.utils.FileUtils
import cc.kafuu.bilidownload.common.utils.MimeTypeUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** 将选中任务的可读资源复制到用户授权目录，兼容文件路径和已发布的 content URI。 */
class BatchExportUseCase(
    private val contextProvider: () -> Context = CommonLibs::requireContext,
    private val queryResources: suspend (Long) -> List<DownloadResourceEntity> =
        DownloadRepository::queryResourcesForExport,
    private val templatesProvider: () -> ExportFileNameUtils.Templates = AppModel::getExportFileNameTemplates,
    private val directoryProvider: (Context, Uri) -> DocumentFile? = DocumentFile::fromTreeUri,
    private val resourceExportUseCase: ResourceExportUseCase = ResourceExportUseCase(),
) {
    /** 开始选择目录前固定的导出目标与文件名参数。 */
    data class Source(
        val taskId: Long,
        val fileNameContext: DownloadFileNameUtils.TemplateContext,
        val directorySegments: List<String> = emptyList(),
    )

    /** [current] 为已处理项数，传输中的文件及其字节进度单独记录。 */
    data class Progress(
        val current: Int,
        val total: Int,
        val successCount: Int = 0,
        val unfinishedTargetCount: Int = 0,
        val fileName: String? = null,
        val transfer: ExportProgress? = null,
    )

    /** 导出结果中的总数以用户提交的去重任务快照为准，缺失源计入跳过数。 */
    sealed interface Result {
        data object NoExportableResources : Result
        data object InvalidDestination : Result
        data class Completed(
            val successCount: Int,
            val total: Int,
            val skippedCount: Int = 0,
            val deletedSourceCount: Int = 0,
            val sourceDeleteFailureCount: Int = 0,
            val unfinishedTargetCount: Int = 0,
        ) : Result {
            val failedCount: Int get() = total - successCount - skippedCount
        }
    }

    private data class ExportItem(
        val fileName: String,
        val mimeType: String,
        val sourceUri: Uri,
        val resource: DownloadResourceEntity,
    )

    private enum class ExportOutcome { SUCCESS, SKIPPED, FAILED, SOURCE_DELETED, SOURCE_DELETE_FAILED }

    /**
     * 在 IO 线程逐项导出；失败或取消时清理本次未完成的目标文件，不删除原资源。
     * [deleteSourceAfterExport] 开启时，目标关闭并回读核验成功后才清理对应源资源。
     * [onProgress] 可挂起，调用方可切回主线程发布状态，避免完成后收到迟到进度。
     */
    suspend fun execute(
        treeUri: Uri,
        sources: List<Source>,
        deleteSourceAfterExport: Boolean = false,
        onProgress: suspend (Progress) -> Unit,
    ): Result = withContext(Dispatchers.IO) {
        val context = contextProvider()
        val directory = try {
            directoryProvider(context, treeUri)?.takeIf { it.isDirectory && it.canWrite() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return@withContext Result.InvalidDestination
        val targets = sources.distinctBy { it.taskId }
        val templates = templatesProvider()
        var progress = Progress(current = 0, total = targets.size)
        var skippedCount = 0
        var deletedSourceCount = 0
        var sourceDeleteFailureCount = 0
        var currentItemCommitted = false
        onProgress(progress)

        // 每项在处理时重新校验可读来源；其他任务的删除或发布不会使整批提前退出。
        try {
            for (source in targets) {
                currentCoroutineContext().ensureActive()
                val outcome = exportSource(
                    context = context,
                    directory = directory,
                    source = source,
                    templates = templates,
                    deleteSourceAfterExport = deleteSourceAfterExport,
                    onTargetCleanupFailed = {
                        progress =
                            progress.copy(unfinishedTargetCount = progress.unfinishedTargetCount + 1)
                    },
                    onCommit = {
                        progress = progress.copy(successCount = progress.successCount + 1)
                        currentItemCommitted = true
                    },
                ) { fileName, transfer ->
                    onProgress(progress.copy(fileName = fileName, transfer = transfer))
                }
                if (outcome == ExportOutcome.SKIPPED) skippedCount++
                if (outcome == ExportOutcome.SOURCE_DELETED) deletedSourceCount++
                if (outcome == ExportOutcome.SOURCE_DELETE_FAILED) sourceDeleteFailureCount++
                progress = progress.copy(current = progress.current + 1)
                currentItemCommitted = false
                onProgress(progress)
            }
        } catch (cancelled: CancellationException) {
            // 即使取消发生在最后一个文件写完时，也把实际完成数和清理结果交回页面。
            if (currentItemCommitted) progress = progress.copy(current = progress.current + 1)
            withContext(NonCancellable) { onProgress(progress) }
            throw cancelled
        }
        if (skippedCount == targets.size) Result.NoExportableResources
        else Result.Completed(
            successCount = progress.successCount,
            total = targets.size,
            skippedCount = skippedCount,
            deletedSourceCount = deletedSourceCount,
            sourceDeleteFailureCount = sourceDeleteFailureCount,
            unfinishedTargetCount = progress.unfinishedTargetCount,
        )
    }

    /** 单项查询或复制失败记入失败数，后续任务仍可继续，取消则向上传播。 */
    private suspend fun exportSource(
        context: Context,
        directory: DocumentFile,
        source: Source,
        templates: ExportFileNameUtils.Templates,
        deleteSourceAfterExport: Boolean,
        onTargetCleanupFailed: () -> Unit,
        onCommit: () -> Unit,
        onTransfer: suspend (fileName: String, progress: ExportProgress) -> Unit,
    ): ExportOutcome = try {
        val item = buildExportItem(context = context, source = source, templates = templates)
        if (item == null) {
            ExportOutcome.SKIPPED
        } else {
            val destination = resolveEpisodeDirectory(directory, source.directorySegments)
            val result = resourceExportUseCase.execute(
                resource = item.resource,
                deleteSourceAfterExport = deleteSourceAfterExport,
                onCommit = { onCommit() },
            ) {
                copyItem(
                    context = context,
                    directory = destination,
                    item = item,
                    verifyContents = deleteSourceAfterExport,
                    onTargetCleanupFailed = onTargetCleanupFailed,
                ) { progress -> onTransfer(item.fileName, progress) }
            }
            when (result) {
                ResourceExportUseCase.Result.EXPORTED -> ExportOutcome.SUCCESS
                ResourceExportUseCase.Result.EXPORT_FAILED -> ExportOutcome.FAILED
                ResourceExportUseCase.Result.SOURCE_DELETED -> ExportOutcome.SOURCE_DELETED
                ResourceExportUseCase.Result.SOURCE_DELETE_FAILED -> ExportOutcome.SOURCE_DELETE_FAILED
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ExportOutcome.FAILED
    }

    /** 只在授权目录下逐级进入目录，遇到同名普通文件时报告该项导出失败。 */
    private fun resolveEpisodeDirectory(root: DocumentFile, segments: List<String>): DocumentFile {
        return segments.fold(root) { parent, segment ->
            if (segment.isBlank() || segment == "." || segment == ".." || '/' in segment || '\\' in segment) {
                throw IOException("无效的剧集目录名")
            }
            val child = parent.findFile(segment) ?: parent.createDirectory(segment)
            child?.takeIf { it.isDirectory } ?: throw IOException("无法创建剧集目录")
        }
    }

    /** 优先导出合成资源；首选源不可读时继续检查视频、音频等仍有效的候选。 */
    private suspend fun buildExportItem(
        context: Context,
        source: Source,
        templates: ExportFileNameUtils.Templates,
    ): ExportItem? {
        val resources = queryResources(source.taskId).sortedBy { resource ->
            when (resource.type) {
                DownloadResourceType.MIXED -> 0
                DownloadResourceType.VIDEO -> 1
                else -> 2
            }
        }
        // 路径失效不代表公共资源丢失，读取入口同时检查持久化的 MediaStore URI。
        for (resource in resources) {
            val file = File(resource.file)
            val uri = FileUtils.resolveReadUri(
                context = context,
                file = file,
                contentUri = resource.contentUri
            ) ?: continue
            val extension = file.extension.ifBlank {
                MimeTypeUtils.getExtensionFromMimeType(mimeType = resource.mimeType).orEmpty()
            }
            return ExportItem(
                fileName = ExportFileNameUtils.buildFileName(
                    resourceType = resource.type,
                    context = source.fileNameContext,
                    extension = extension,
                    templates = templates,
                ),
                mimeType = resource.mimeType,
                sourceUri = uri,
                resource = resource,
            )
        }
        return null
    }

    /** 输出句柄关闭成功后才计为完成；失败与取消只清理本次新建的副本。 */
    private suspend fun copyItem(
        context: Context,
        directory: DocumentFile,
        item: ExportItem,
        verifyContents: Boolean,
        onTargetCleanupFailed: () -> Unit,
        onProgress: suspend (ExportProgress) -> Unit,
    ): Boolean {
        var target: DocumentFile? = null
        var completed = false
        try {
            val name =
                FileUtils.resolveUniqueDocumentName(parent = directory, desiredName = item.fileName)
            currentCoroutineContext().ensureActive()
            target = directory.createFile(item.mimeType, name) ?: return false
            val resolver = context.contentResolver
            val digest = if (verifyContents) MessageDigest.getInstance("SHA-256") else null
            val totalBytes = item.resource.storageSizeBytes.takeIf { it > 0L }
            val copiedBytes = resolver.openInputStream(item.sourceUri)?.use { input ->
                val output =
                    resolver.openOutputStream(target.uri, "w") ?: throw IOException("无法打开目标")
                output.use { destination ->
                    ExportFileTransfer.copy(
                        input = input,
                        output = destination,
                        totalBytes = totalBytes,
                        digest = digest,
                        onProgress = onProgress,
                    )
                }
            } ?: throw IOException("无法打开源资源")

            // content URI 与文件路径使用相同核验规则，不能因路径缺失跳过删除前的校验。
            if (digest != null) {
                onProgress(
                    ExportProgress(
                        copiedBytes = copiedBytes,
                        totalBytes = totalBytes,
                        verifying = true
                    )
                )
                val verified = resolver.openInputStream(target.uri)?.use { input ->
                    ExportFileTransfer.verify(input = input, expectedDigest = digest.digest())
                } ?: false
                if (!verified) return false
            }
            completed = true
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        } finally {
            // 清理仅作用于本次创建的目标，不触碰已有同名文件和源资源。
            if (!completed && target != null) {
                val cleaned = runCatching { target.delete() }.getOrDefault(false)
                if (!cleaned) onTargetCleanupFailed()
            }
        }
    }
}
