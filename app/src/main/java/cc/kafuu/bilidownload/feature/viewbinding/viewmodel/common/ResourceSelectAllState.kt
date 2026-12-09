package cc.kafuu.bilidownload.feature.viewbinding.viewmodel.common

import cc.kafuu.bilidownload.common.model.bili.BiliResourceModel

/** 全选只使用当前加载的资源快照，之后出现的条目由用户继续选择。 */
internal class ResourceSelectAllState(
    resources: List<Any>,
    private val selected: Set<BiliResourceModel>,
    canChangeSelection: Boolean,
) {
    private val loaded = resources.filterIsInstance<BiliResourceModel>().toSet()
    val isEnabled = canChangeSelection && loaded.isNotEmpty()
    val isAllSelected = loaded.isNotEmpty() && selected.containsAll(loaded)

    fun toggledSelection(): Set<BiliResourceModel> = when {
        !isEnabled -> selected
        isAllSelected -> emptySet()
        else -> loaded
    }
}
