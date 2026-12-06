package cc.kafuu.bilidownload.common.model.bili

import cc.kafuu.bilidownload.common.network.model.BiliSeasonData
import cc.kafuu.bilidownload.common.network.model.BiliSeasonEpisode
import cc.kafuu.bilidownload.common.network.model.BiliVideoData
import cc.kafuu.bilidownload.common.utils.BiliAddressParser
import cc.kafuu.bilidownload.common.utils.TimeUtils

data class BiliVideoPartModel(
    val bvid: String,
    val cid: Long,
    val name: String,
    val remark: String?,
    val directoryHint: DirectoryHint? = null,
) {
    /** 多分 P 稿件和番剧的目录身份及首次命名时使用的标题。 */
    @ConsistentCopyVisibility
    data class DirectoryHint internal constructor(
        val groupId: String,
        val groupTitle: String,
        val partId: String,
        val partTitle: String,
    )

    companion object {
        /** 单项和批量下载共用稿件快照，分 P 分开入队也位于同一父目录。 */
        fun fromVideo(video: BiliVideoData): List<BiliVideoPartModel> {
            val bvid = video.bvid
            val hasMultipartDirectory = video.pages.size > 1 &&
                bvid.startsWith("BV") && BiliAddressParser.findContentId(text = bvid) == bvid
            return video.pages.map { page ->
                BiliVideoPartModel(
                    bvid = bvid,
                    cid = page.cid,
                    name = page.part,
                    remark = TimeUtils.formatSecondTime(seconds = page.duration),
                    directoryHint = if (hasMultipartDirectory && page.cid > 0) {
                        DirectoryHint(
                            groupId = bvid,
                            groupTitle = video.title,
                            partId = "cid${page.cid}",
                            partTitle = page.part,
                        )
                    } else {
                        null
                    },
                )
            }
        }

        /** 同一番剧从单集详情和批量下载入口得到一致的分集标识与题名。 */
        fun fromEpisode(season: BiliSeasonData, episode: BiliSeasonEpisode): BiliVideoPartModel {
            val episodeTitle = "${episode.title} ${episode.longTitle}".trim()
            return BiliVideoPartModel(
                bvid = episode.bvid,
                cid = episode.cid,
                name = episodeTitle,
                remark = episode.badge,
                directoryHint = if (season.seasonId > 0 && episode.id > 0) {
                    DirectoryHint(
                        groupId = "ss${season.seasonId}",
                        groupTitle = season.title.ifBlank { season.seasonTitle },
                        partId = "ep${episode.id}",
                        partTitle = episodeTitle,
                    )
                } else {
                    null
                },
            )
        }
    }
}
