package cc.kafuu.bilidownload

import cc.kafuu.bilidownload.common.model.bili.BiliVideoModel
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.common.ResourceSelectAllState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceSelectAllStateTest {
    private val first = video(bvid = "BV1ab411c7de")
    private val second = video(bvid = "BV1ab411c7df")

    @Test
    fun partialSelectionSelectsLoadedResourcesInTheirListOrder() {
        val state = ResourceSelectAllState(
            resources = listOf(first, "unavailable", second, first),
            selected = setOf(second),
            canChangeSelection = true,
        )

        assertTrue(state.isEnabled)
        assertFalse(state.isAllSelected)
        assertEquals(listOf(first, second), state.toggledSelection().toList())
    }

    @Test
    fun nextPageCanBeSelectedAfterTheOriginalSnapshot() {
        val original = ResourceSelectAllState(
            resources = listOf(first),
            selected = emptySet(),
            canChangeSelection = true,
        )
        val originalSelection = original.toggledSelection()
        val afterLoadMore = ResourceSelectAllState(
            resources = listOf(first, second),
            selected = originalSelection,
            canChangeSelection = true,
        )

        assertEquals(setOf(first), originalSelection)
        assertFalse(afterLoadMore.isAllSelected)
        assertEquals(setOf(first, second), afterLoadMore.toggledSelection())
    }

    @Test
    fun allSelectedClearsOnlyWhenSelectionCanChange() {
        val selected = setOf(first, second)
        val available = listOf(first, second)
        val editable = ResourceSelectAllState(available, selected, canChangeSelection = true)
        val locked = ResourceSelectAllState(available, selected, canChangeSelection = false)
        val empty = ResourceSelectAllState(emptyList(), emptySet(), canChangeSelection = true)

        assertTrue(editable.isAllSelected)
        assertEquals(emptySet<BiliVideoModel>(), editable.toggledSelection())
        assertFalse(locked.isEnabled)
        assertEquals(selected, locked.toggledSelection())
        assertFalse(empty.isEnabled)
        assertFalse(empty.isAllSelected)
    }

    private fun video(bvid: String) = BiliVideoModel(
        title = "示例投稿",
        cover = "",
        description = "",
        pubDate = 0,
        author = "示例作者",
        bvid = bvid,
        duration = "00:01:00",
    )
}
