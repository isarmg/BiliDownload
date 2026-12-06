package cc.kafuu.bilidownload.common.model.bili

import cc.kafuu.bilidownload.common.network.model.BiliSeasonData
import cc.kafuu.bilidownload.common.network.model.BiliSeasonEpisode

data class BiliVideoPartModel(
    val bvid: String,
    val cid: Long,
    val name: String,
    val remark: String?,
    val episode: Episode? = null,
) {
    /** 番剧目录的稳定标识与首次命名所用的标题。普通投稿分 P 没有此信息。 */
    data class Episode(
        val seasonId: Long,
        val seasonTitle: String,
        val episodeId: Long,
        val episodeTitle: String,
    )

    companion object {
        /** 同一番剧从单集详情和批量下载入口得到一致的分集标识与题名。 */
        fun fromEpisode(season: BiliSeasonData, episode: BiliSeasonEpisode): BiliVideoPartModel {
            val episodeTitle = "${episode.title} ${episode.longTitle}".trim()
            return BiliVideoPartModel(
                bvid = episode.bvid,
                cid = episode.cid,
                name = episodeTitle,
                remark = episode.badge,
                episode = if (season.seasonId > 0 && episode.id > 0) {
                    Episode(
                        seasonId = season.seasonId,
                        seasonTitle = season.title.ifBlank { season.seasonTitle },
                        episodeId = episode.id,
                        episodeTitle = episodeTitle,
                    )
                } else {
                    null
                },
            )
        }
    }
}
