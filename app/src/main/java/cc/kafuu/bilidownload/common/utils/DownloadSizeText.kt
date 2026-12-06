package cc.kafuu.bilidownload.common.utils

import cc.kafuu.bilidownload.R
import cc.kafuu.bilidownload.common.CommonLibs
import cc.kafuu.bilidownload.common.download.DownloadSize

/** 将已知、估算及未知大小转换为下载页面可显示的文字。 */
object DownloadSizeText {
    /** 部分流缺少长度时标明未知数量，保留可确认的字节数。 */
    fun format(size: DownloadSize): String {
        if (size.knownBytes == 0L && size.unknownStreams > 0) {
            return CommonLibs.getString(R.string.text_download_size_unavailable)
        }
        val knownSize = FileUtils.formatFileSize(sizeBytes = size.knownBytes)
        val formattedSize = if (size.hasEstimate) {
            CommonLibs.getString(R.string.text_download_size_estimated, knownSize)
        } else {
            knownSize
        }
        return if (size.unknownStreams > 0) {
            CommonLibs.getString(
                R.string.text_download_size_partial,
                formattedSize,
                size.unknownStreams,
            )
        } else {
            formattedSize
        }
    }
}
