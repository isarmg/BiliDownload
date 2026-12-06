package cc.kafuu.bilidownload.common.adapter

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.updateLayoutParams
import cc.kafuu.bilidownload.R
import cc.kafuu.bilidownload.common.adapter.holder.ItemDownloadRecordHolder
import cc.kafuu.bilidownload.common.core.viewbinding.CoreRVAdapter
import cc.kafuu.bilidownload.common.core.viewbinding.CoreRVHolder
import cc.kafuu.bilidownload.common.utils.DensityUtils
import cc.kafuu.bilidownload.databinding.ItemDownloadGroupBinding
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment.DownloadHistoryRow
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment.HistoryViewModel
import com.google.android.material.card.MaterialCardView

class DownloadHistoryRVAdapter(private val viewModel: HistoryViewModel, context: Context) :
    CoreRVAdapter<HistoryViewModel>(viewModel, context) {

    private var mSelectedIds: Set<Long> = emptySet()
    private val mTaskSideMargin =
        context.resources.getDimensionPixelSize(R.dimen.download_history_card_side_margin)
    private val mPartSideMargin =
        context.resources.getDimensionPixelSize(R.dimen.download_history_part_side_margin)

    override fun getItemViewType(position: Int): Int =
        if (getItemData(position) is DownloadHistoryRow.Group) {
            TYPE_GROUP
        } else {
            TYPE_TASK
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CoreRVHolder<*> =
        when (viewType) {
            TYPE_GROUP -> GroupHolder(parent)
            else -> ItemDownloadRecordHolder(parent)
        }

    override fun onBindViewHolder(holder: CoreRVHolder<*>, position: Int) {
        when (val row = getItemData(position)) {
            is DownloadHistoryRow.Group -> bindGroup(holder = holder as GroupHolder, row = row)
            is DownloadHistoryRow.Task -> bindTask(
                holder = holder as ItemDownloadRecordHolder,
                row = row
            )
        }
        bindSelectionState(holder = holder, position = position)
    }

    /** 选择更新只影响样式，保留已经绑定的封面和展开状态。 */
    fun updateMultiSelectState(selectedIds: Set<Long>) {
        if (mSelectedIds == selectedIds) return
        mSelectedIds = selectedIds
        notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
    }

    /** 按下载组 ID 找到展开后的任务行，折叠时无需重绑。 */
    fun updateDownloadProgress(groupId: Long) {
        val position = mDataList?.indexOfFirst { row ->
            row is DownloadHistoryRow.Task && row.details.downloadTask.groupId == groupId
        } ?: return
        if (position >= 0) notifyItemChanged(position)
    }

    override fun onBindViewHolder(
        holder: CoreRVHolder<*>,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_SELECTION }) {
            bindSelectionState(holder = holder, position = position)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    private fun bindGroup(holder: GroupHolder, row: DownloadHistoryRow.Group) {
        val binding = holder.binding
        binding.cover = row.cover
        binding.centerCrop = viewModel.centerCrop
        binding.tvGroupTitle.text = row.title
        binding.tvPartCount.text = mContext.resources.getQuantityString(
            R.plurals.download_history_group_parts,
            row.partCount,
            row.partCount,
        )
        binding.cardRoot.setOnClickListener { viewModel.onGroupClick(key = row.key) }
        binding.cardRoot.setOnLongClickListener { viewModel.onGroupLongClick(key = row.key) }
        binding.btnExpandGroup.apply {
            rotation = if (row.isExpanded) -90f else 90f
            contentDescription = mContext.getString(
                if (row.isExpanded) R.string.download_history_group_collapse else R.string.download_history_group_expand,
                row.title,
            )
            setOnClickListener { viewModel.toggleGroupExpansion(key = row.key) }
        }
    }

    private fun bindTask(holder: ItemDownloadRecordHolder, row: DownloadHistoryRow.Task) {
        holder.binding.apply {
            data = row.details
            viewModel = this@DownloadHistoryRVAdapter.viewModel
            isGrouped = row.isGrouped
            val margin = if (row.isGrouped) mPartSideMargin else mTaskSideMargin
            val params = cardRoot.layoutParams as ViewGroup.MarginLayoutParams
            if (params.marginStart != margin || params.marginEnd != margin) {
                cardRoot.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    marginStart = margin
                    marginEnd = margin
                }
            }
        }
    }

    private fun bindSelectionState(holder: CoreRVHolder<*>, position: Int) {
        when (val row = getItemData(position)) {
            is DownloadHistoryRow.Task -> {
                val card = (holder as ItemDownloadRecordHolder).binding.cardRoot
                bindSelectionStyle(card, row.details.downloadTask.id in mSelectedIds)
            }

            is DownloadHistoryRow.Group -> {
                val card = (holder as GroupHolder).binding.cardRoot
                val selectedCount = row.tasks.count { it.downloadTask.id in mSelectedIds }
                bindSelectionStyle(card, isSelected = selectedCount > 0)
                ViewCompat.setStateDescription(
                    card,
                    if (selectedCount == 0) null else mContext.getString(
                        R.string.download_history_group_selected,
                        selectedCount,
                        row.tasks.size,
                    ),
                )
            }
        }
    }

    private fun bindSelectionStyle(cardRoot: MaterialCardView, isSelected: Boolean) {
        if (isSelected) {
            cardRoot.setCardBackgroundColor(
                ContextCompat.getColor(mContext, R.color.card_selected_background)
            )
            cardRoot.strokeColor = ContextCompat.getColor(mContext, R.color.card_selected_stroke)
            cardRoot.strokeWidth = DensityUtils.dpToPx(mContext, SELECTED_STROKE_WIDTH_DP)
        } else {
            cardRoot.setCardBackgroundColor(
                ContextCompat.getColor(mContext, R.color.general_item_background_color)
            )
            cardRoot.strokeColor = ContextCompat.getColor(mContext, R.color.card_unselected_stroke)
            cardRoot.strokeWidth = DensityUtils.dpToPx(mContext, DEFAULT_STROKE_WIDTH_DP)
        }
    }

    private class GroupHolder(parent: ViewGroup) : CoreRVHolder<ItemDownloadGroupBinding>(
        ItemDownloadGroupBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    ) {
        override fun getDataVariableId() = 0

        override fun getVMVariableId() = 0
    }

    companion object {
        private const val TYPE_TASK = 0
        private const val TYPE_GROUP = 1
        private const val PAYLOAD_SELECTION = "selection"
        private const val SELECTED_STROKE_WIDTH_DP = 1.5f
        private const val DEFAULT_STROKE_WIDTH_DP = 1f
    }
}
