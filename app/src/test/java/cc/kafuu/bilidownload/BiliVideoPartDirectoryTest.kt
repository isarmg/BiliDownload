package cc.kafuu.bilidownload

import cc.kafuu.bilidownload.common.model.bili.BiliVideoPartModel
import cc.kafuu.bilidownload.common.network.model.BiliVideoData
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BiliVideoPartDirectoryTest {
    @Test
    fun multipartPagesShareVideoDirectoryAndHaveDistinctPartDirectories() {
        val details = videoDetails(
            pages = """
                {"cid":91,"page":1,"part":"第一话","duration":85},
                {"cid":92,"page":2,"part":"第二话","duration":102}
            """.trimIndent()
        )

        val parts = BiliVideoPartModel.fromVideo(video = details)
        val directories = parts.map { requireNotNull(it.directoryHint) }

        assertEquals(listOf(details.bvid, details.bvid), directories.map { it.groupId })
        assertEquals(listOf(details.title, details.title), directories.map { it.groupTitle })
        assertEquals(listOf("cid91", "cid92"), directories.map { it.partId })
        assertEquals(listOf("第一话", "第二话"), directories.map { it.partTitle })
    }

    @Test
    fun singlePageVideoKeepsItsUnnestedDestination() {
        val details = videoDetails(pages = """{"cid":91,"page":1,"part":"第一话","duration":85}""")

        assertNull(BiliVideoPartModel.fromVideo(video = details).single().directoryHint)
    }

    private fun videoDetails(pages: String): BiliVideoData = Gson().fromJson(
        """{"bvid":"BV1ab411c7de","title":"示例合集","pages":[$pages]}""",
        BiliVideoData::class.java,
    )
}
