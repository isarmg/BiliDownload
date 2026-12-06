package cc.kafuu.bilidownload.common.download

import cc.kafuu.bilidownload.common.room.entity.DownloadResourceEntity
import cc.kafuu.bilidownload.common.room.repository.DownloadRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** 单个和批量导出共用的清理策略：复制完成并核验成功后，才允许删除该资源及其记录。 */
class ResourceExportUseCase(
    private val deleteResource: suspend (DownloadResourceEntity) -> Boolean =
        DownloadRepository::deleteResource,
) {
    /** 区分副本未保存、已导出、源清理成功和源清理失败，清理失败时副本仍有效。 */
    enum class Result {
        EXPORT_FAILED,
        EXPORTED,
        SOURCE_DELETED,
        SOURCE_DELETE_FAILED,
    }

    /**
     * [copyToDestination] 必须在目标文件关闭且核验成功后返回 true。
     * [onCommit] 在 IO 线程同步报告已完成的副本和清理结果，即使返回主线程时发生取消。
     * 删除失败不撤销导出副本，也不能被报告成导出失败，避免用户误以为目标未保存。
     */
    suspend fun execute(
        resource: DownloadResourceEntity,
        deleteSourceAfterExport: Boolean = false,
        onCommit: (Result) -> Unit = {},
        copyToDestination: suspend () -> Boolean,
    ): Result = withContext(Dispatchers.IO) {
        // 先等待目标关闭和内容核验；失败或取消都不能进入源资源清理阶段。
        currentCoroutineContext().ensureActive()
        val exported = try {
            copyToDestination()
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            false
        }
        if (!exported) return@withContext Result.EXPORT_FAILED
        if (!deleteSourceAfterExport || !currentCoroutineContext().isActive) {
            return@withContext Result.EXPORTED.also(onCommit)
        }

        // 允许在删源前取消；一旦开始，文件删除和资源记录更新需要一起收尾。
        val deleted = try {
            withContext(NonCancellable) { deleteResource(resource) }
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            false
        }
        val result = if (deleted) Result.SOURCE_DELETED else Result.SOURCE_DELETE_FAILED
        result.also(onCommit)
    }
}
