package cc.kafuu.bilidownload.feature.viewbinding.view.fragment

import cc.kafuu.bilidownload.common.core.viewbinding.CoreFragmentBuilder
import cc.kafuu.bilidownload.feature.viewbinding.view.fragment.common.BiliResourceRVFragment
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment.ManuscriptViewModel

/** 展示 UP 主投稿，并使用资源列表的多选和下载流程。 */
class ManuscriptFragment :
    BiliResourceRVFragment<ManuscriptViewModel>(ManuscriptViewModel::class.java) {
    override val showSelectAllAction = true

    companion object {
        const val KEY_MID = "mid"

        class Builder(val mid: Long) : CoreFragmentBuilder<ManuscriptFragment>() {
            override fun onMallocFragment() = ManuscriptFragment()
            override fun onPreparationArguments() {
                putArgument(KEY_MID, mid)
            }
        }

        @JvmStatic
        fun builder(mid: Long) = Builder(mid)
    }

    override fun initViews() {
        super.initViews()
        mViewModel.hasMoreLiveData.observe(viewLifecycleOwner) { hasMore ->
            setEnableLoadMore(enable = hasMore)
        }
        mViewModel.initData(mid = arguments?.getLong(KEY_MID) ?: 0L)
    }

    /** 标题栏操作与长按共用资源列表的选择状态。 */
    fun enterBatchSelection() {
        if (view != null) mViewModel.enterBatchSelection()
    }

    /** 将宿主输入的关键词应用到投稿列表。 */
    fun search(keyword: String?) {
        if (view == null) return
        resetScrollPosition(autoRefresh = false)
        mViewModel.search(keyword = keyword)
    }
}
