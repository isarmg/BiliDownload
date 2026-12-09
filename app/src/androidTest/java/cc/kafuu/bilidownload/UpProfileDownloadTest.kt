package cc.kafuu.bilidownload

import android.content.Intent
import android.view.View
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager2.widget.ViewPager2
import cc.kafuu.bilidownload.common.model.bili.BiliVideoModel
import cc.kafuu.bilidownload.feature.viewbinding.view.activity.PersonalDetailsActivity
import cc.kafuu.bilidownload.feature.viewbinding.view.activity.ShareReceiverActivity
import cc.kafuu.bilidownload.feature.viewbinding.view.fragment.ManuscriptFragment
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment.ManuscriptViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.FutureTask

/** 验证分享入口打开指定投稿页，并可通过标题栏选择多条稿件。 */
@RunWith(AndroidJUnit4::class)
class UpProfileDownloadTest {
    @Test
    fun sharedProfileOpensManuscriptsAndAllowsBatchSelection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val monitor =
            instrumentation.addMonitor(PersonalDetailsActivity::class.java.name, null, false)
        val share = Intent(Intent.ACTION_SEND).apply {
            setClass(context, ShareReceiverActivity::class.java)
            type = "text/plain"
            putExtra(
                Intent.EXTRA_TEXT,
                "示例作者 https://space.bilibili.com/123456/video?from=share"
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(share)
        val activity = checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 30_000))
            as PersonalDetailsActivity
        try {
            instrumentation.waitForIdleSync()
            val verify = FutureTask {
                val pager = activity.findViewById<ViewPager2>(R.id.vp2_personal)
                val fragment =
                    activity.supportFragmentManager.findFragmentByTag("f${pager.currentItem}")
                        as ManuscriptFragment
                assertEquals(
                    123456L,
                    fragment.requireArguments().getLong(ManuscriptFragment.KEY_MID)
                )

                // 模拟列表已有返回，仅验证选择入口，不依赖任何账号或媒体地址。
                val model = ViewModelProvider(fragment)[ManuscriptViewModel::class.java]
                val first = video(bvid = "BV1ab411c7de")
                val second = video(bvid = "BV1ab411c7df")
                model.updateList(newList = mutableListOf(first, second))
                val batchButton = activity.findViewById<View>(R.id.tv_manuscript_batch_download)
                assertTrue(batchButton.isShown)
                assertTrue(batchButton.performClick())
                assertEquals(true, model.multipleSelectModeLiveData.value)
                val selectAll = fragment.requireView()
                    .findViewById<TextView>(R.id.tv_select_all_multi_select)
                val download = fragment.requireView()
                    .findViewById<View>(R.id.tv_download_multi_select)
                assertTrue(selectAll.isShown)
                assertFalse(download.isEnabled)

                model.onResourceClick(first)
                assertTrue(selectAll.performClick())
                assertEquals(setOf(first, second), model.multipleSelectItemsLiveData.value)
                assertEquals(
                    context.getString(R.string.text_deselect_all),
                    selectAll.text.toString()
                )
                assertTrue(download.isEnabled)

                val later = video(bvid = "BV1ab411c7dg")
                model.updateList(newList = mutableListOf(first, second, later))
                assertEquals(setOf(first, second), model.multipleSelectItemsLiveData.value)
                assertEquals(
                    context.getString(R.string.text_select_all_loaded),
                    selectAll.text.toString()
                )
                assertTrue(selectAll.performClick())
                assertEquals(setOf(first, second, later), model.multipleSelectItemsLiveData.value)
                assertTrue(selectAll.performClick())
                assertTrue(model.multipleSelectItemsLiveData.value.orEmpty().isEmpty())
                assertEquals(true, model.multipleSelectModeLiveData.value)
                assertTrue(selectAll.isShown)
                assertFalse(download.isEnabled)
            }
            instrumentation.runOnMainSync(verify)
            verify.get()
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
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
