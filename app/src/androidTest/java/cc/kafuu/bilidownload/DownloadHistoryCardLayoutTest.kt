package cc.kafuu.bilidownload

import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cc.kafuu.bilidownload.common.adapter.DownloadHistoryRVAdapter
import cc.kafuu.bilidownload.common.adapter.holder.ItemDownloadRecordHolder
import cc.kafuu.bilidownload.common.model.TaskStatus
import cc.kafuu.bilidownload.common.room.dto.DownloadTaskWithVideoDetails
import cc.kafuu.bilidownload.common.room.entity.DownloadTaskEntity
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment.DownloadHistoryRow
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment.HistoryViewModel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.FutureTask
import kotlin.math.roundToInt

/** 用真实 RecyclerView 验证展开后的分集卡片水平居中。 */
@RunWith(AndroidJUnit4::class)
class DownloadHistoryCardLayoutTest {
    @Test
    fun expandedPartsAreCenteredInBothDirections() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val verifyLayout = FutureTask {
            val context =
                ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_BiliDownload)
            val part = completedTask(id = 1)
            val historyAdapter = DownloadHistoryRVAdapter(HistoryViewModel(), context)
            historyAdapter.setDataList(
                listOf(
                    DownloadHistoryRow.Group(
                        key = "video:BV1ab411c7de",
                        title = part.title,
                        cover = part.cover,
                        tasks = listOf(part, completedTask(id = 2)),
                        partCount = 2,
                        isExpanded = true,
                    ),
                    DownloadHistoryRow.Task(details = part, isGrouped = true),
                    DownloadHistoryRow.Task(details = completedTask(id = 3)),
                )
            )

            // 用同一适配器在两种书写方向测量卡片，直接比较它们相对于列表边缘的位置。
            val density = context.resources.displayMetrics.density
            val width = (360 * density).roundToInt()
            val height = (480 * density).roundToInt()
            val normalMargin = (12 * density).roundToInt()
            val partMargin = (20 * density).roundToInt()
            for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                val list = RecyclerView(context).apply {
                    layoutDirection = direction
                    layoutManager = LinearLayoutManager(context)
                    adapter = historyAdapter
                    measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                    )
                    layout(0, 0, width, height)
                }
                val header = checkNotNull(list.findViewHolderForAdapterPosition(0)).itemView
                val episodeHolder =
                    list.findViewHolderForAdapterPosition(1) as ItemDownloadRecordHolder
                val episode = episodeHolder.itemView
                val single = checkNotNull(list.findViewHolderForAdapterPosition(2)).itemView
                assertEquals(normalMargin, header.left)
                assertEquals(width - normalMargin, header.right)
                assertEquals(header.left, single.left)
                assertEquals(header.right, single.right)
                assertEquals(partMargin, episode.left)
                assertEquals(width - partMargin, episode.right)

                // 两种任务共用卡片，复用为普通条目时恢复两侧默认边距。
                historyAdapter.onBindViewHolder(episodeHolder, 2)
                val recycledMargins = episode.layoutParams as ViewGroup.MarginLayoutParams
                assertEquals(normalMargin, recycledMargins.marginStart)
                assertEquals(normalMargin, recycledMargins.marginEnd)
                list.adapter = null
            }
        }
        instrumentation.runOnMainSync(verifyLayout)
        verifyLayout.get()
    }

    private fun completedTask(id: Long) = DownloadTaskWithVideoDetails(
        downloadTask = DownloadTaskEntity(
            id = id,
            status = TaskStatus.COMPLETED.code,
            biliBvid = "BV1ab411c7de",
            biliCid = id,
        ),
        title = "示例合集",
        description = "",
        cover = "",
        partTitle = "第${id}集",
    )
}
