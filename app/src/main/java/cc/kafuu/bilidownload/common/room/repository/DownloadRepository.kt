package cc.kafuu.bilidownload.common.room.repository

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import android.util.Log
import cc.kafuu.bilidownload.common.CommonLibs
import cc.kafuu.bilidownload.common.constant.DashType
import cc.kafuu.bilidownload.common.constant.DownloadResourceType
import cc.kafuu.bilidownload.common.model.AppModel
import cc.kafuu.bilidownload.common.model.DownloadPathMode
import cc.kafuu.bilidownload.common.model.EpisodeDirectory
import cc.kafuu.bilidownload.common.model.TaskStatus
import cc.kafuu.bilidownload.common.model.bili.BiliDashModel
import cc.kafuu.bilidownload.common.model.bili.BiliVideoPartModel
import cc.kafuu.bilidownload.common.room.entity.DownloadDashEntity
import cc.kafuu.bilidownload.common.room.entity.DownloadResourceEntity
import cc.kafuu.bilidownload.common.room.entity.DownloadTaskEntity
import cc.kafuu.bilidownload.common.room.entity.EpisodeDirectoryNameEntity
import cc.kafuu.bilidownload.common.storage.ResourceStorage
import cc.kafuu.bilidownload.common.storage.ResourcePublishBatchResult
import cc.kafuu.bilidownload.common.storage.ResourcePublishResult
import cc.kafuu.bilidownload.common.utils.DownloadFileNameUtils
import cc.kafuu.bilidownload.common.utils.MimeTypeUtils
import java.io.File

object DownloadRepository {
    private const val TAG = "DownloadRepository"

    internal fun getActiveTaskStatusCodes() = intArrayOf(
        TaskStatus.PREPARE.code,
        TaskStatus.DOWNLOADING.code,
        TaskStatus.SYNTHESIS.code,
        TaskStatus.PUBLISHING.code,
    )

    private val mDownloadTaskDao by lazy { CommonLibs.requireAppDatabase().downloadTaskDao() }
    private val mDownloadDashDao by lazy { CommonLibs.requireAppDatabase().downloadDashDao() }
    private val mDownloadResourceDao by lazy {
        CommonLibs.requireAppDatabase().downloadResourceDao()
    }

    suspend fun update(downloadTask: DownloadTaskEntity) {
        mDownloadTaskDao.update(downloadTask)
    }

    /** 判断分集当前是否已有活动任务，创建时会在事务内再次确认。 */
    suspend fun hasActiveTask(bvid: String, cid: Long): Boolean =
        mDownloadTaskDao.countTasksByVideoPartAndStatuses(
            bvid,
            cid,
            *getActiveTaskStatusCodes()
        ) > 0

    /**
     * 在同一事务内检查活动任务、分配番剧目录并创建任务及 DASH 记录。
     * 保存 groupId，使 PREPARE 任务也能在进程重建后恢复。
     */
    @Throws(IllegalStateException::class, SQLiteConstraintException::class)
    suspend fun createNewRecordIfAbsent(
        bvid: String,
        cid: Long,
        resources: List<BiliDashModel>,
        episode: BiliVideoPartModel.Episode? = null,
    ): Long? = CommonLibs.requireAppDatabase().withTransaction {
        if (hasActiveTask(bvid = bvid, cid = cid)) return@withTransaction null
        val task = DownloadTaskEntity.createEntity(
            bvid = bvid,
            cid = cid,
            episodeDirectory = episode?.let { resolveEpisodeDirectory(episode = it) },
        )
        val taskId = mDownloadTaskDao.insert(task)
            .also { if (it == -1L) throw IllegalStateException("Invalid download task id") }
        mDownloadTaskDao.update(task.copy(id = taskId, groupId = taskId))

        // 将所选资源与任务一起提交，恢复时可以重新取得对应的播放流。
        resources.map {
            DownloadDashEntity(
                dashId = it.dashId,
                taskId = taskId,
                codecId = it.codecId,
                type = it.type,
                codecs = it.codecs,
                mimeType = it.mimeType
            )
        }.let { mDownloadDashDao.insertOrUpdate(*it.toTypedArray()) }
        taskId
    }

    /** 在创建任务的事务内复用每个剧季和分集第一次落库时分配的目录名。 */
    private suspend fun resolveEpisodeDirectory(episode: BiliVideoPartModel.Episode): EpisodeDirectory {
        val seasonId = "ss${episode.seasonId}"
        val episodeId = "ep${episode.episodeId}"
        return EpisodeDirectory(
            seasonName = resolveDirectoryName(
                biliKey = seasonId,
                identifier = seasonId,
                title = episode.seasonTitle
            ),
            episodeName = resolveDirectoryName(
                biliKey = "$seasonId/$episodeId",
                identifier = episodeId,
                title = episode.episodeTitle,
            ),
        )
    }

    /** 由任务创建事务保证同一 B 站标识只分配一次名称。 */
    private suspend fun resolveDirectoryName(
        biliKey: String,
        identifier: String,
        title: String
    ): String {
        mDownloadTaskDao.findEpisodeDirectoryName(biliKey = biliKey)?.let { return it }
        val name = DownloadFileNameUtils.buildDirectoryName(title = title, identifier = identifier)
        mDownloadTaskDao.insertEpisodeDirectoryName(
            EpisodeDirectoryNameEntity(
                biliKey = biliKey,
                name = name
            )
        )
        return name
    }

    suspend fun queryDashList(entity: DownloadTaskEntity) =
        mDownloadDashDao.queryDashListByTaskEntityId(entity.id)

    /**
     * @brief 为指定的任务登记资源
     * */
    suspend fun registerResource(
        id: Long = 0L,
        downloadTaskId: Long,
        resourceName: String,
        @DownloadResourceType downloadResourceType: Int,
        resourceFile: File,
        mimeType: String
    ): DownloadResourceEntity {
        val entity = DownloadResourceEntity(
            id = id,
            taskId = downloadTaskId,
            type = downloadResourceType,
            name = resourceName,
            mimeType = mimeType,
            storageSizeBytes = resourceFile.length(),
            creationTime = System.currentTimeMillis(),
            file = resourceFile.path
        )
        val id = mDownloadResourceDao.insert(entity)
        return entity.copy(id = id)
    }

    suspend fun registerResource(
        downloadTaskEntity: DownloadTaskEntity,
        downloadDashEntity: DownloadDashEntity,
    ): DownloadResourceEntity {
        val downloadResourceType = when (downloadDashEntity.type) {
            DashType.AUDIO -> DownloadResourceType.AUDIO
            DashType.VIDEO -> DownloadResourceType.VIDEO
            else -> throw IllegalArgumentException("Unknown download resource type")
        }
        val episodeDirectory = downloadTaskEntity.episodeDirectory
        val sourceFile = downloadDashEntity.getOutputFile(episodeDirectory = episodeDirectory)
        // 在 DOWNLOADING 状态被中断后，复用已登记的原路径，避免重复登记同一个分集流。
        if (episodeDirectory != null) {
            queryResourcesByTaskId(taskId = downloadTaskEntity.id)
                .firstOrNull { resource -> resource.type == downloadResourceType && resource.file == sourceFile.path }
                ?.let { return it }
        }
        val resourceFile = prepareDownloadResourceFile(
            downloadTaskEntity = downloadTaskEntity,
            downloadResourceType = downloadResourceType,
            sourceFile = sourceFile,
            mimeType = downloadDashEntity.mimeType
        )
        val resourceName = if (episodeDirectory == null && isExternalResourceFileNameEnabled()) {
            resourceFile.nameWithoutExtension
        } else if (downloadDashEntity.type == DashType.AUDIO) {
            "AUDIO"
        } else {
            "VIDEO"
        }
        return registerResource(
            downloadTaskId = downloadTaskEntity.id,
            resourceName = resourceName,
            downloadResourceType = downloadResourceType,
            resourceFile = resourceFile,
            mimeType = downloadDashEntity.mimeType
        )
    }

    suspend fun buildMixedResourceOutputFile(
        downloadTaskEntity: DownloadTaskEntity,
        mimeType: String,
        fallbackBaseName: String
    ): File {
        if (!isExternalResourceFileNameEnabled()) {
            val suffix = MimeTypeUtils.getExtensionFromMimeType(mimeType) ?: "mkv"
            return File(
                CommonLibs.requireResourceWorkingDir(episodeDirectory = downloadTaskEntity.episodeDirectory),
                "$fallbackBaseName.$suffix",
            )
        }

        return buildExternalResourceFile(
            downloadTaskEntity = downloadTaskEntity,
            downloadResourceType = DownloadResourceType.MIXED,
            mimeType = mimeType,
            fallbackBaseName = fallbackBaseName
        )
    }

    fun getResourceNameForFile(
        @DownloadResourceType downloadResourceType: Int,
        resourceFile: File,
        fallbackName: String
    ): String {
        val isDownloadResourceType = when (downloadResourceType) {
            DownloadResourceType.AUDIO,
            DownloadResourceType.VIDEO,
            DownloadResourceType.MIXED -> true

            else -> false
        }
        return if (isExternalResourceFileNameEnabled() && isDownloadResourceType) {
            resourceFile.nameWithoutExtension
        } else {
            fallbackName
        }
    }

    private suspend fun prepareDownloadResourceFile(
        downloadTaskEntity: DownloadTaskEntity,
        @DownloadResourceType downloadResourceType: Int,
        sourceFile: File,
        mimeType: String
    ): File {
        // 分集流保留确定的下载路径供断点恢复，公共文件名在发布时生成。
        if (downloadTaskEntity.episodeDirectory != null || !isExternalResourceFileNameEnabled()) return sourceFile

        val targetFile = buildExternalResourceFile(
            downloadTaskEntity = downloadTaskEntity,
            downloadResourceType = downloadResourceType,
            mimeType = mimeType,
            fallbackBaseName = sourceFile.nameWithoutExtension
        )
        if (sourceFile.absolutePath == targetFile.absolutePath || !sourceFile.exists()) {
            return sourceFile
        }
        moveFile(sourceFile, targetFile)
        return targetFile
    }

    private suspend fun buildExternalResourceFile(
        downloadTaskEntity: DownloadTaskEntity,
        @DownloadResourceType downloadResourceType: Int,
        mimeType: String,
        fallbackBaseName: String
    ): File {
        val fallbackSuffix = if (downloadResourceType == DownloadResourceType.MIXED) {
            "mkv"
        } else {
            "bin"
        }
        val suffix = MimeTypeUtils.getExtensionFromMimeType(mimeType) ?: fallbackSuffix
        return DownloadFileNameUtils.buildUniqueFile(
            directory = CommonLibs.requireResourceWorkingDir(episodeDirectory = downloadTaskEntity.episodeDirectory),
            template = getTemplateForResourceType(downloadResourceType),
            context = getFileNameTemplateContext(downloadTaskEntity),
            extension = suffix,
            fallbackBaseName = fallbackBaseName
        )
    }

    private suspend fun getFileNameTemplateContext(
        downloadTaskEntity: DownloadTaskEntity
    ): DownloadFileNameUtils.TemplateContext {
        val details = mDownloadTaskDao.queryDownloadTaskDetailsByTaskId(downloadTaskEntity.id)
        return DownloadFileNameUtils.TemplateContext(
            videoName = details?.title ?: downloadTaskEntity.biliBvid,
            partName = details?.partTitle ?: downloadTaskEntity.biliCid.toString()
        )
    }

    private fun getTemplateForResourceType(
        @DownloadResourceType downloadResourceType: Int
    ) = when (downloadResourceType) {
        DownloadResourceType.AUDIO -> AppModel.audioResourceFileNameTemplate
        DownloadResourceType.VIDEO -> AppModel.videoResourceFileNameTemplate
        DownloadResourceType.MIXED -> AppModel.mixedResourceFileNameTemplate
        else -> DownloadFileNameUtils.DEFAULT_MIXED_TEMPLATE
    }

    private fun isExternalResourceFileNameEnabled(): Boolean {
        return AppModel.downloadPathMode != DownloadPathMode.INTERNAL
    }

    private fun moveFile(source: File, target: File) {
        target.parentFile?.mkdirs()
        if (source.renameTo(target)) return

        source.inputStream().use { input ->
            target.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        source.delete()
    }

    /**
     * 插入或更新资源实体
     */
    suspend fun updateOrInsertResource(
        entity: DownloadResourceEntity
    ): DownloadResourceEntity {
        val id = mDownloadResourceDao.insert(entity)
        return entity.copy(id = id)
    }

    /**
     * 按当前存储策略发布单个资源，并把每个可恢复检查点写回数据库。
     *
     * 内部存储模式下通常直接返回原记录；公共存储模式下会委托 [ResourceStorage]
     * 完成复制、MediaStore 登记及源文件清理。发布异常会转换为失败结果，便于任务进入
     * 可重试状态，而不是让下载服务因未捕获异常退出。
     *
     * @param entity 待检查或发布的资源记录。
     * @param forcePublish 是否忽略当前内部存储设置，继续恢复已经开始的发布流程。
     */
    suspend fun publishResourceIfNeeded(
        entity: DownloadResourceEntity,
        forcePublish: Boolean = false
    ): ResourcePublishResult {
        return try {
            val task = getDownloadTaskByTaskId(id = entity.taskId)
            val file = File(entity.file)
            // 分集源保留下载时的固定名称，发布时按音频或视频模板为副本命名。
            val displayFileName = if (
                task?.episodeDirectory != null &&
                (entity.type == DownloadResourceType.AUDIO || entity.type == DownloadResourceType.VIDEO) &&
                file.name.startsWith("stream-${entity.taskId}-")
            ) {
                DownloadFileNameUtils.buildFileName(
                    template = getTemplateForResourceType(downloadResourceType = entity.type),
                    context = getFileNameTemplateContext(downloadTaskEntity = task),
                    extension = file.extension,
                    fallbackBaseName = file.nameWithoutExtension,
                )
            } else {
                null
            }
            val published = ResourceStorage.publishIfNeeded(
                resource = entity,
                forcePublish = forcePublish,
                episodeDirectory = task?.episodeDirectory,
                displayFileName = displayFileName,
            ) { checkpoint ->
                updateOrInsertResource(checkpoint)
            }
            ResourcePublishResult.Success(published)
        } catch (e: Exception) {
            Log.e(TAG, "Unable to publish resource ${entity.id}", e)
            ResourcePublishResult.Failure(
                resourceId = entity.id,
                reason = e.message ?: "Unknown publishing error",
                cause = e
            )
        }
    }

    /**
     * 发布指定任务下的全部资源，并分别收集成功项与失败项。
     *
     * 单个资源失败不会阻止其余资源继续处理，调用方应根据批量结果决定任务最终状态。
     *
     * @param taskId 下载任务的数据库主键。
     * @param forcePublish 是否强制完成已开始的发布流程。
     */
    suspend fun publishResourcesIfNeeded(
        taskId: Long,
        forcePublish: Boolean = false
    ): ResourcePublishBatchResult {
        val publishedResources = mutableListOf<DownloadResourceEntity>()
        val failures = mutableListOf<ResourcePublishResult.Failure>()
        queryResourcesByTaskId(taskId).forEach { resource ->
            when (val result = publishResourceIfNeeded(resource, forcePublish)) {
                is ResourcePublishResult.Success -> publishedResources += result.resource
                is ResourcePublishResult.Failure -> failures += result
            }
        }
        return ResourcePublishBatchResult(publishedResources, failures)
    }

    /**
     * @brief 删除下载任务及其相关联的记录，同时删除关联的文件和目录
     */
    suspend fun deleteDownloadTask(taskId: Long): Boolean {
        var success = CommonLibs.requireDownloadCacheDir(taskId).deleteRecursively()
        queryResourcesByTaskId(taskId).forEach { resource ->
            if (!ResourceStorage.delete(resource)) success = false
        }
        val episodeDirectory = getDownloadTaskByTaskId(id = taskId)?.episodeDirectory
        mDownloadDashDao.queryDashListByTaskEntityId(taskId).forEach { dash ->
            val output = dash.getOutputFile(episodeDirectory = episodeDirectory)
            if (!ResourceStorage.deleteFile(output, dash.mimeType)) success = false
            if (episodeDirectory == null && !ResourceStorage.deleteFile(
                    dash.getLegacyOutputFile(),
                    dash.mimeType
                )
            ) {
                success = false
            }
        }
        if (!success) return false

        mDownloadTaskDao.deleteTaskByTaskId(taskId)
        mDownloadDashDao.deleteTaskByTaskId(taskId)
        mDownloadResourceDao.deleteTaskByTaskId(taskId)
        return true
    }

    /**
     * 删除某个任务所有合成类型的资源
     */
    suspend fun deleteDownloadTaskMixedResource(taskId: Long): Boolean {
        var success = true
        mDownloadResourceDao.queryResourceByTaskIdAndResourceType(
            taskId, DownloadResourceType.MIXED
        ).forEach { resource ->
            if (ResourceStorage.delete(resource)) {
                mDownloadResourceDao.deleteById(resource.id)
            } else {
                success = false
            }
        }
        return success
    }

    /**
     * 删除某个任务的音频和视频源文件及其资源记录
     */
    suspend fun deleteDownloadTaskSourceResources(taskId: Long): Boolean {
        var success = true
        listOf(DownloadResourceType.VIDEO, DownloadResourceType.AUDIO).forEach { type ->
            mDownloadResourceDao.queryResourceByTaskIdAndResourceType(taskId, type)
                .forEach { resource ->
                    if (ResourceStorage.delete(resource)) {
                        mDownloadResourceDao.deleteById(resource.id)
                    } else {
                        success = false
                    }
                }
        }
        return success
    }

    /**
     * @brief 查询下载任务详情集LiveData，返回的信息包含此任务信息以及视频等相关信息
     */
    fun queryDownloadTasksDetailsLiveData(status: List<TaskStatus>) = run {
        mDownloadTaskDao.queryDownloadTasksDetailsLiveData(*status.map { it.code }.toIntArray())
    }

    /**
     * @brief 查询下载任务详情集LiveData，返回的信息包含此任务信息以及视频等相关信息
     */
    suspend fun queryDownloadTasksDetails(status: List<TaskStatus>) = run {
        mDownloadTaskDao.queryDownloadTasksDetails(*status.map { it.code }.toIntArray())
    }

    /**
     * @brief 根据下载任务组ID获取下载任务实体实例
     */
    suspend fun getDownloadTaskByGroupId(groupId: Long) = run {
        mDownloadTaskDao.getDownloadTaskByGroupId(groupId)
    }

    /**
     * @brief 根据下载任务实体id获取下载详情信息LiveData, 包含此任务信息以及视频等相关信息
     */
    fun queryDownloadTaskDetailByTaskId(entityId: Long) = run {
        mDownloadTaskDao.queryDownloadTaskDetailByTaskId(entityId)
    }

    /**
     * @brief 根据下载任务实体id查询和此任务有关的资源
     */
    fun queryResourcesLiveDataByTaskId(entityId: Long) = run {
        mDownloadResourceDao.queryResourcesLiveDataByTaskId(entityId)
    }

    /**
     * @brief 根据下载任务实体id查询和此任务有关的资源（LiveData）
     */
    private suspend fun queryResourcesByTaskId(taskId: Long) = run {
        mDownloadResourceDao.queryResourcesByTaskId(taskId)
    }

    /**
     * @brief 根据资源id获取资源记录实例
     */
    fun queryResourceLiveDataById(resourceId: Long) = run {
        mDownloadResourceDao.queryResourceLiveDataById(resourceId)
    }

    /**
     * @brief 根据资源id删除某个资源
     */
    suspend fun deleteResource(resource: DownloadResourceEntity): Boolean {
        if (!ResourceStorage.delete(resource)) return false
        mDownloadResourceDao.deleteById(resource.id)
        return true
    }

    /**
     * @brief 查询相关状态的任务实体集
     */
    suspend fun queryDownloadTaskDetailByTaskId(vararg statuses: TaskStatus) = run {
        mDownloadTaskDao.queryDownloadTask(*(statuses.map { it.code }.toIntArray()))
    }

    /**
     * @brief 根据下载任务的实体id取得此任务的实体实例
     */
    suspend fun getDownloadTaskByTaskId(id: Long) = run {
        mDownloadTaskDao.getDownloadTaskByTaskId(id)
    }

    suspend fun queryResourcesForExport(taskId: Long) = run {
        mDownloadResourceDao.queryResourcesByTaskId(taskId)
    }
}
