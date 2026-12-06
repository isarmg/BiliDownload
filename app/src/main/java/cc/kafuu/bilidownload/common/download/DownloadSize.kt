package cc.kafuu.bilidownload.common.download

/** 待下载流的字节总量，已知部分可能包含根据时长和码率计算的估算值。 */
data class DownloadSize(
    val knownBytes: Long = 0L,
    val hasEstimate: Boolean = false,
    val unknownStreams: Int = 0,
) {
    /** 合并多个资源的大小和精度。 */
    operator fun plus(other: DownloadSize): DownloadSize = DownloadSize(
        knownBytes = knownBytes + minOf(other.knownBytes, Long.MAX_VALUE - knownBytes),
        hasEstimate = hasEstimate || other.hasEstimate,
        unknownStreams = unknownStreams + other.unknownStreams,
    )
}
