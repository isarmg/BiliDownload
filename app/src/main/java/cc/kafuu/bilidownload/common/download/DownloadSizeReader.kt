package cc.kafuu.bilidownload.common.download

import cc.kafuu.bilidownload.common.manager.DownloadManager
import cc.kafuu.bilidownload.common.network.manager.NetworkManager
import cc.kafuu.bilidownload.common.network.model.BiliPlayStreamResource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

/** 通过范围请求读取流大小，最多并行探测六个流，响应正文不参与计算。 */
internal object DownloadSizeReader {
    private const val MAX_CONCURRENT_PROBES = 6
    private const val MAX_PROBE_URLS = 2
    private const val PROBE_TIMEOUT_MILLIS = 1500L
    private const val MAX_CACHED_URLS = 512
    private val singleByteRange = Regex("bytes 0-0/(\\d+)", RegexOption.IGNORE_CASE)
    private val probeSlots = Semaphore(MAX_CONCURRENT_PROBES)
    private val exactSizes = LinkedHashMap<List<Byte>, Long>()

    /** 返回流的字节大小，失效地址或缺少长度时回退至码率估算。 */
    suspend fun read(resource: BiliPlayStreamResource, durationSeconds: Int): DownloadSize {
        val urls = resource.getStreamUrls().mapNotNull(HttpUrl::parse).take(MAX_PROBE_URLS)
        val exactBytes = probeSlots.withPermit { urls.firstNotNullOfOrNull { probe(it) } }
        if (exactBytes != null) return DownloadSize(knownBytes = exactBytes)
        return estimate(resource = resource, durationSeconds = durationSeconds)
    }

    /** 未取得响应头时按 DASH 的比特率和时长估算，缺少输入则报告未知。 */
    fun estimate(resource: BiliPlayStreamResource, durationSeconds: Int): DownloadSize {
        if (durationSeconds <= 0 || resource.bandwidth <= 0L) return DownloadSize(unknownStreams = 1)
        val estimate = (resource.bandwidth.toDouble() * durationSeconds / 8.0).roundToLong()
        return DownloadSize(knownBytes = estimate.coerceAtLeast(1L), hasEstimate = true)
    }

    /** 只将成功解析的精确长度放入有界缓存，键不保留带鉴权的流地址。 */
    private suspend fun probe(url: HttpUrl): Long? {
        val cacheKey =
            MessageDigest.getInstance("SHA-256").digest(url.toString().toByteArray()).toList()
        synchronized(exactSizes) { exactSizes[cacheKey] }?.let { return it }
        val request = DownloadManager.buildRequest(url = url.toString()).newBuilder()
            .header("Range", "bytes=0-0")
            .header("Accept-Encoding", "identity")
            .build()
        val call = NetworkManager.downloadClient.newCall(request)
        call.timeout().timeout(PROBE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        // 服务器忽略 Range 时仍然只读取响应头，consumeResponse 负责关闭响应。
        val bytes = try {
            call.consumeResponse { response ->
                readLength(
                    code = response.code(),
                    contentRange = response.header("Content-Range"),
                    contentLength = response.header("Content-Length"),
                )
            }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            null
        } ?: return null
        synchronized(exactSizes) {
            if (exactSizes.size >= MAX_CACHED_URLS) exactSizes.remove(exactSizes.keys.first())
            exactSizes[cacheKey] = bytes
        }
        return bytes
    }

    /** 206 响应的 Content-Length 只有一个字节，完整大小须从 Content-Range 读取。 */
    internal fun readLength(code: Int, contentRange: String?, contentLength: String?): Long? {
        val rawLength = when (code) {
            206 -> contentRange?.let(singleByteRange::matchEntire)?.groupValues?.get(1)
            200 -> contentLength
            else -> null
        }
        return rawLength?.toLongOrNull()?.takeIf { it > 0L }
    }
}
