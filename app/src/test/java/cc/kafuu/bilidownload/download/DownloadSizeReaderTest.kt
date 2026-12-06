package cc.kafuu.bilidownload.download

import cc.kafuu.bilidownload.common.download.DownloadSizeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadSizeReaderTest {
    @Test
    fun readsFullLengthFromSingleByteRange() {
        val bytes = DownloadSizeReader.readLength(
            code = 206,
            contentRange = "bytes 0-0/48395728",
            contentLength = "1",
        )
        assertEquals(48_395_728L, bytes)
    }

    @Test
    fun readsContentLengthWhenServerIgnoresRange() {
        val bytes = DownloadSizeReader.readLength(
            code = 200,
            contentRange = null,
            contentLength = "48395728",
        )
        assertEquals(48_395_728L, bytes)
    }

    @Test
    fun rejectsUnknownOrFailedResponseLengths() {
        assertNull(
            DownloadSizeReader.readLength(
                code = 206,
                contentRange = "bytes 0-0/*",
                contentLength = "1"
            )
        )
        assertNull(
            DownloadSizeReader.readLength(
                code = 206,
                contentRange = "bytes 1-1/42",
                contentLength = "1"
            )
        )
        assertNull(
            DownloadSizeReader.readLength(
                code = 403,
                contentRange = null,
                contentLength = "42"
            )
        )
    }
}
