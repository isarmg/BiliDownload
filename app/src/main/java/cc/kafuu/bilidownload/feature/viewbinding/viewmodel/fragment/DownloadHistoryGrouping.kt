package cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment

import cc.kafuu.bilidownload.common.room.dto.DownloadTaskWithVideoDetails

/** 行的展开状态属于当前下载页，分集操作仍然使用原来的任务记录。 */
internal sealed interface DownloadHistoryRow {
    data class Task(
        val details: DownloadTaskWithVideoDetails,
        val isGrouped: Boolean = false,
    ) : DownloadHistoryRow

    data class Group(
        val key: String,
        val title: String,
        val cover: String,
        val tasks: List<DownloadTaskWithVideoDetails>,
        val partCount: Int,
        val isExpanded: Boolean = false,
    ) : DownloadHistoryRow
}

/** 按投稿或剧季组合当前筛选结果，保留分集顺序以及独立任务的相对位置。 */
internal fun groupDownloadHistory(tasks: List<DownloadTaskWithVideoDetails>): List<DownloadHistoryRow> {
    val entries =
        tasks.map { task -> HistoryEntry(details = task, season = task.readHistorySeason()) }

    // 旧记录只有 BVID，当前列表中同一 BVID 的剧季明确时可沿用该归属。
    val seasonsByVideo = entries.mapNotNull { entry ->
        entry.season?.let { season -> entry.details.downloadTask.biliBvid to season }
    }.groupBy(keySelector = { it.first }, valueTransform = { it.second })
        .mapValues { (_, seasons) -> seasons.distinctBy(HistorySeason::id).singleOrNull() }
    val entriesWithSource = entries.map { entry ->
        entry.copy(season = entry.season ?: seasonsByVideo[entry.details.downloadTask.biliBvid])
    }

    // 同一分集重复下载时保留各条记录，只有包含多个分集时才显示父项。
    val groups = entriesWithSource.groupBy(keySelector = HistoryEntry::sourceKey)
        .mapNotNull { (key, members) ->
            val parts = members.map { it.details.downloadTask }
                .distinctBy { task -> task.biliBvid to task.biliCid }
            if (parts.size < 2) return@mapNotNull null

            val first = members.first()
            key to DownloadHistoryRow.Group(
                key = key,
                title = first.season?.title ?: first.details.title,
                cover = first.details.cover,
                tasks = members.map(HistoryEntry::details),
                partCount = parts.size,
            )
        }.toMap()

    // 父项占用第一条分集的位置，其余分集在展开时显示。
    val displayedGroups = mutableSetOf<String>()
    return entriesWithSource.mapNotNull { entry ->
        val group = groups[entry.sourceKey]
            ?: return@mapNotNull DownloadHistoryRow.Task(details = entry.details)
        group.takeIf { displayedGroups.add(group.key) }
    }
}

private data class HistorySeason(val id: String, val title: String? = null)

private data class HistoryEntry(
    val details: DownloadTaskWithVideoDetails,
    val season: HistorySeason?,
) {
    val sourceKey = season?.let { "season:${it.id}" } ?: "video:${details.downloadTask.biliBvid}"
}

private val seasonIdPattern = Regex("""ss[1-9][0-9]*""")
private val seasonFolderPattern = Regex("""(.+) \[(ss[1-9][0-9]*)]""")

/** 剧季 ID 随目录名持久化，同名剧季和普通投稿仍有各自的身份。 */
private fun DownloadTaskWithVideoDetails.readHistorySeason(): HistorySeason? {
    val directoryName = downloadTask.episodeDirectory?.seasonName ?: return null
    if (seasonIdPattern.matches(directoryName)) return HistorySeason(id = directoryName)
    val match = seasonFolderPattern.matchEntire(directoryName) ?: return null
    return HistorySeason(id = match.groupValues[2], title = match.groupValues[1])
}
