package cc.kafuu.bilidownload.common.storage

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** 导出当前文件的传输状态，未知总大小时 [totalBytes] 为 null。 */
data class ExportProgress(
    val copiedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val bytesPerSecond: Long = 0L,
    val verifying: Boolean = false,
)

/** 复制和核验复用同一取消检查，流的打开和关闭仍由调用方负责。 */
internal object ExportFileTransfer {
    private const val BUFFER_BYTES = 64 * 1024
    private const val UPDATE_INTERVAL_NANOS = 300_000_000L
    private const val NANOS_PER_SECOND = 1_000_000_000L

    /** 仅统计已成功写入的字节，按单调时间间隔报告速率。 */
    suspend fun copy(
        input: InputStream,
        output: OutputStream,
        totalBytes: Long?,
        digest: MessageDigest? = null,
        onProgress: suspend (ExportProgress) -> Unit,
    ): Long {
        var copiedBytes = 0L
        var reportedBytes = 0L
        var lastUpdate = System.nanoTime()
        onProgress(ExportProgress(totalBytes = totalBytes))

        // 在读写之间检查取消，以免读取期间点了取消仍写入下一块。
        val buffer = ByteArray(BUFFER_BYTES)
        val coroutineContext = currentCoroutineContext()
        while (true) {
            coroutineContext.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            coroutineContext.ensureActive()
            output.write(buffer, 0, count)
            digest?.update(buffer, 0, count)
            copiedBytes += count

            val now = System.nanoTime()
            if (now - lastUpdate >= UPDATE_INTERVAL_NANOS) {
                onProgress(progress(copiedBytes, totalBytes, reportedBytes, now - lastUpdate))
                reportedBytes = copiedBytes
                lastUpdate = now
            }
        }

        // 小文件可能在首个节流间隔内完成，仍发布一次实际写入量。
        coroutineContext.ensureActive()
        if (copiedBytes != reportedBytes) {
            onProgress(
                progress(
                    copiedBytes,
                    totalBytes,
                    reportedBytes,
                    System.nanoTime() - lastUpdate
                )
            )
        }
        coroutineContext.ensureActive()
        return copiedBytes
    }

    /** 读取目标完整内容以核验摘要，期间允许取消。 */
    suspend fun verify(input: InputStream, expectedDigest: ByteArray): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        val coroutineContext = currentCoroutineContext()
        while (true) {
            coroutineContext.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        coroutineContext.ensureActive()
        return MessageDigest.isEqual(expectedDigest, digest.digest())
    }

    private fun progress(
        copiedBytes: Long,
        totalBytes: Long?,
        previousBytes: Long,
        elapsedNanos: Long,
    ) = ExportProgress(
        copiedBytes = copiedBytes,
        totalBytes = totalBytes,
        bytesPerSecond = ((copiedBytes - previousBytes).toDouble() * NANOS_PER_SECOND /
            elapsedNanos.coerceAtLeast(1L)).toLong(),
    )
}
