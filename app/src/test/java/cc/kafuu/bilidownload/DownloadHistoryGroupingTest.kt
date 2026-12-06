package cc.kafuu.bilidownload

import cc.kafuu.bilidownload.common.model.EpisodeDirectory
import cc.kafuu.bilidownload.common.model.TaskStatus
import cc.kafuu.bilidownload.common.room.dto.DownloadTaskWithVideoDetails
import cc.kafuu.bilidownload.common.room.entity.DownloadTaskEntity
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment.DownloadHistoryRow
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment.HistoryMultiSelectUiState
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment.groupDownloadHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DownloadHistoryGroupingTest {
    @Test
    fun groupsPreviouslyDownloadedPartsAtPositionOfNewestTask() {
        val thirdPart = completedTask(id = 9, cid = 13)
        val independent = completedTask(id = 8, bvid = "BVother", cid = 21)
        val secondPart = completedTask(id = 7, cid = 12)
        val firstPart = completedTask(id = 6, cid = 11)

        val rows =
            groupDownloadHistory(tasks = listOf(thirdPart, independent, secondPart, firstPart))

        assertEquals(2, rows.size)
        val group = rows.first() as DownloadHistoryRow.Group
        assertEquals(thirdPart.title, group.title)
        assertEquals(thirdPart.cover, group.cover)
        assertEquals(listOf(thirdPart, secondPart, firstPart), group.tasks)
        assertEquals(3, group.partCount)
        assertFalse(group.isExpanded)
        assertEquals(DownloadHistoryRow.Task(details = independent), rows.last())
    }

    @Test
    fun keepsMultipleDownloadsOfOnlyOnePartAsSeparateRowsInInputOrder() {
        val newer = completedTask(id = 9, cid = 13)
        val independent = completedTask(id = 8, bvid = "BVother", cid = 13)
        val older = completedTask(id = 7, cid = 13)
        val tasks = listOf(newer, independent, older)

        val rows = groupDownloadHistory(tasks = tasks)

        assertEquals(tasks.map { DownloadHistoryRow.Task(details = it) }, rows)
    }

    @Test
    fun groupsSameSeasonAcrossBvidsAndKeepsSameTitleSeasonsSeparate() {
        val seasonOne = listOf(
            completedTask(id = 9, bvid = "BVone", cid = 13, seasonName = "示例番剧 [ss27]"),
            completedTask(id = 7, bvid = "BVtwo", cid = 12, seasonName = "示例番剧 [ss27]"),
        )
        val seasonTwo = listOf(
            completedTask(id = 8, bvid = "BVthree", cid = 22, seasonName = "示例番剧 [ss28]"),
            completedTask(id = 6, bvid = "BVfour", cid = 21, seasonName = "示例番剧 [ss28]"),
        )

        val rows = groupDownloadHistory(
            tasks = listOf(seasonOne.first(), seasonTwo.first(), seasonOne.last(), seasonTwo.last())
        ).map { it as DownloadHistoryRow.Group }

        assertEquals(listOf("season:ss27", "season:ss28"), rows.map { it.key })
        assertEquals(listOf("示例番剧", "示例番剧"), rows.map { it.title })
        assertEquals(listOf(seasonOne, seasonTwo), rows.map { it.tasks })
    }

    @Test
    fun usesKnownSeasonForOlderDownloadAndCountsPartOnce() {
        val old = completedTask(id = 9, bvid = "BVone", cid = 11)
        val newer = completedTask(id = 8, bvid = "BVone", cid = 11, seasonName = "示例番剧 [ss27]")
        val secondPart =
            completedTask(id = 7, bvid = "BVtwo", cid = 12, seasonName = "示例番剧 [ss27]")

        val group = groupDownloadHistory(tasks = listOf(old, newer, secondPart))
            .single() as DownloadHistoryRow.Group

        assertEquals(listOf(old, newer, secondPart), group.tasks)
        assertEquals(2, group.partCount)
        assertEquals("示例番剧", group.title)
    }

    @Test
    fun selectingAGroupKeepsUnrelatedSelectionAndIgnoresUnavailableTasks() {
        val state = HistoryMultiSelectUiState(
            selectedIds = setOf(1L, 3L),
            availableIds = setOf(1L, 2L, 3L),
        )
        val groupTaskIds = setOf(1L, 2L, 4L)

        val groupSelected = state.toggleGroup(taskIds = groupTaskIds)

        assertEquals(setOf(1L, 2L, 3L), groupSelected.selectedIds)
        assertEquals(setOf(3L), groupSelected.toggleGroup(taskIds = groupTaskIds).selectedIds)
    }

    private fun completedTask(
        id: Long,
        cid: Long,
        bvid: String = "BVmultipage",
        seasonName: String? = null,
    ) = DownloadTaskWithVideoDetails(
        downloadTask = DownloadTaskEntity(
            id = id,
            status = TaskStatus.COMPLETED.code,
            biliBvid = bvid,
            biliCid = cid,
            episodeDirectory = seasonName?.let {
                EpisodeDirectory(
                    seasonName = it,
                    episodeName = "Part $cid"
                )
            },
        ),
        title = "示例投稿",
        description = "",
        cover = "cover-$bvid",
        partTitle = "Part $cid",
    )
}
