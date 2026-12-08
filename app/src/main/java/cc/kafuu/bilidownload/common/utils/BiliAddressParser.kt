package cc.kafuu.bilidownload.common.utils

import java.net.URI
import java.util.Locale

/** 从搜索输入和分享文本中识别可直接打开的 B 站内容、UP 主主页和短链接。 */
object BiliAddressParser {
    private val contentIdRegex = Regex(
        pattern = "(?<![A-Za-z0-9])(?:BV[A-Za-z0-9]{10}|av\\d+|ep\\d+|ss\\d+)(?![A-Za-z0-9])",
        option = RegexOption.IGNORE_CASE
    )
    private val urlRegex = Regex(
        pattern = """https?://[^\s<>"'，。；！？【】（）《》]+""",
        option = RegexOption.IGNORE_CASE
    )
    private val upProfilePath = Regex("""/([0-9]+)(?:/video)?/?""")
    private val mobileUpProfilePath = Regex("""/space/([0-9]+)(?:/video)?/?""")

    /** 将明确的 UP 主主页地址规范化，视频 ID 和短链接继续使用原有搜索入口。 */
    fun extractSupportedAddress(text: String?): String? {
        if (text.isNullOrBlank()) return null

        findUpProfileMid(text = text)?.let { return "https://$UP_PROFILE_HOST/$it" }
        findContentId(text)?.let { return it }
        return findB23ShortUrl(text)
    }

    /** 提取分享文本或已展开短链接中的 UP 主 UID。 */
    fun findUpProfileMid(text: String): Long? =
        findUrls(text = text).firstNotNullOfOrNull(::parseUpProfileMid)

    /** 从分享文本中提取第一个 b23.tv 地址，供调用方展开。 */
    fun findB23ShortUrl(text: String): String? {
        return findUrls(text = text).firstOrNull(::isB23ShortUrl)
    }

    /** 判断文本能否进入 B 站直达解析流程。 */
    fun containsSupportedAddress(text: String?): Boolean {
        return extractSupportedAddress(text) != null
    }

    /** 从文本提取 BV、AV、EP 或 SS，并统一 ID 前缀的大小写。 */
    fun findContentId(text: String): String? {
        val value = contentIdRegex.find(text)?.value ?: return null
        return value.take(2).uppercase(Locale.ROOT) + value.drop(2)
    }

    private fun findUrls(text: String): Sequence<String> = urlRegex.findAll(text)
        .map { it.value.trimTrailingPunctuation() }

    private fun parseUpProfileMid(url: String): Long? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.userInfo != null || uri.port != -1) return null
        val pattern = when (uri.host?.lowercase(Locale.ROOT)) {
            UP_PROFILE_HOST -> upProfilePath
            BILI_MOBILE_HOST -> mobileUpProfilePath
            else -> return null
        }
        val mid = pattern.matchEntire(uri.rawPath.orEmpty())?.groupValues?.get(1)?.toLongOrNull()
        return mid?.takeIf { it > 0 }
    }

    private fun isB23ShortUrl(url: String): Boolean {
        val host = runCatching { URI(url).host }.getOrNull() ?: return false
        return host.equals(B23_HOST, ignoreCase = true) ||
            host.endsWith(".$B23_HOST", ignoreCase = true)
    }

    private fun String.trimTrailingPunctuation(): String {
        return trimEnd(
            '.', ',', ';', '!', '。', '，', '；', '！', '？',
            ')', ']', '}', '）', '】'
        )
    }

    private const val B23_HOST = "b23.tv"
    private const val UP_PROFILE_HOST = "space.bilibili.com"
    private const val BILI_MOBILE_HOST = "m.bilibili.com"
}
