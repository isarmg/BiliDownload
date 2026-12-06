package cc.kafuu.bilidownload

import cc.kafuu.bilidownload.common.storage.ExportFileTransfer
import cc.kafuu.bilidownload.common.storage.ExportProgress
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ExportFileTransferTest {
    @Test
    fun reportsBytesSuccessfullyWrittenWithoutAssumingSourceSize() = runBlocking {
        val source = byteArrayOf(1, 2, 3, 4, 5)
        val output = ByteArrayOutputStream()
        val snapshots = mutableListOf<ExportProgress>()
        val copiedBytes = ExportFileTransfer.copy(
            input = ByteArrayInputStream(source),
            output = output,
            totalBytes = null,
        ) { progress -> snapshots.add(progress) }

        assertEquals(source.size.toLong(), copiedBytes)
        assertArrayEquals(source, output.toByteArray())
        assertEquals(0L, snapshots.first().copiedBytes)
        assertEquals(copiedBytes, snapshots.last().copiedBytes)
        assertNull(snapshots.last().totalBytes)
        assertTrue(snapshots.last().bytesPerSecond >= 0L)
    }

    @Test
    fun stopsBeforeWritingChunkWhenCancelledDuringRead() = runBlocking {
        val output = ByteArrayOutputStream()
        val source = ByteArray(128 * 1024) { 1 }
        val job = launch {
            val childContext = currentCoroutineContext()
            val input = object : ByteArrayInputStream(source) {
                override fun read(buffer: ByteArray): Int {
                    if (output.size() > 0) childContext.cancel()
                    return super.read(buffer)
                }
            }
            ExportFileTransfer.copy(
                input = input,
                output = output,
                totalBytes = source.size.toLong(),
            ) {}
        }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(64 * 1024, output.size())
    }
}
