package cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment

import androidx.lifecycle.MutableLiveData
import cc.kafuu.bilidownload.common.ext.liveData
import cc.kafuu.bilidownload.common.model.LoadingStatus
import cc.kafuu.bilidownload.common.model.action.popmessage.ToastMessageAction
import cc.kafuu.bilidownload.common.model.bili.BiliVideoModel
import cc.kafuu.bilidownload.common.network.IServerCallback
import cc.kafuu.bilidownload.common.network.manager.NetworkManager
import cc.kafuu.bilidownload.common.network.model.BiliSearchManuscriptData
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.common.BiliResourceRVViewModel

/** 管理同一位 UP 主的投稿分页及当前搜索范围内的下载选择。 */
class ManuscriptViewModel : BiliResourceRVViewModel() {
    private companion object {
        const val PAGE_SIZE = 20
    }

    private val mBiliSearchRepository = NetworkManager.biliSearchRepository
    private val mHasMoreLiveData = MutableLiveData(false)
    val hasMoreLiveData = mHasMoreLiveData.liveData()

    private var mMid: Long = 0
    private var mLatestPage = 0
    private var mKeyword: String? = null
    private var mRequestId = 0L
    private var mPendingLoadFailure: (() -> Unit)? = null

    /** 同一位 UP 主的视图重建时复用已加载的列表，保留多选的对象身份。 */
    fun initData(mid: Long) {
        if (mid <= 0L || mid == mMid) return
        mMid = mid
        loadPage(page = 1, showLoading = true)
    }

    /** 切换查询前清理空闲选择，避免提交当前列表之外的上次搜索结果。 */
    fun search(keyword: String?) {
        if (mMid <= 0L || batchDownloadRunningLiveData.value == true) return
        val query = keyword?.trim()?.takeIf { it.isNotEmpty() }
        cancelMultipleSelect()
        if (query != mKeyword) {
            mKeyword = query
            mLatestPage = 0
            mHasMoreLiveData.value = false
            updateList(newList = mutableListOf())
        }
        loadPage(page = 1, showLoading = true)
    }

    /** 投稿有可选条目时打开现有多选栏，用户自行选择需要下载的视频。 */
    fun enterBatchSelection() {
        if (!listMutableLiveData.value.isNullOrEmpty()) startMultipleSelectMode()
    }

    override fun onRefreshData(onSucceeded: (() -> Unit)?, onFailed: (() -> Unit)?) {
        loadPage(
            page = 1,
            showLoading = false,
            onSucceeded = onSucceeded,
            onFailed = onFailed,
        )
    }

    override fun onLoadMoreData(onSucceeded: (() -> Unit)?, onFailed: (() -> Unit)?) {
        if (mHasMoreLiveData.value != true) {
            onSucceeded?.invoke()
            return
        }
        loadPage(
            page = mLatestPage + 1,
            showLoading = false,
            onSucceeded = onSucceeded,
            onFailed = onFailed,
        )
    }

    private fun loadPage(
        page: Int,
        showLoading: Boolean,
        onSucceeded: (() -> Unit)? = null,
        onFailed: (() -> Unit)? = null,
    ) {
        if (mMid <= 0L) {
            onFailed?.invoke()
            return
        }
        // 新搜索可以取代在途的旧查询。先结束旧手势，再为新请求安装回调。
        val requestId = ++mRequestId
        mPendingLoadFailure?.invoke()
        mPendingLoadFailure = onFailed
        setLoadingStatus(LoadingStatus.loadingStatus(visibility = showLoading))

        val callback = object : IServerCallback<BiliSearchManuscriptData> {
            override fun onSuccess(
                httpCode: Int,
                code: Int,
                message: String,
                data: BiliSearchManuscriptData,
            ) {
                if (requestId != mRequestId) return
                mPendingLoadFailure = null
                if (page == 1) cancelMultipleSelect()
                onPageLoaded(data = data, page = page)
                onSucceeded?.invoke()
            }

            override fun onFailure(httpCode: Int, code: Int, message: String) {
                if (requestId != mRequestId) return
                mPendingLoadFailure = null
                val empty = listMutableLiveData.value.isNullOrEmpty()
                setLoadingStatus(LoadingStatus.errorStatus(visibility = empty, message = message))
                if (!empty) popMessage(ToastMessageAction(content = message))
                onFailed?.invoke()
            }
        }
        mBiliSearchRepository.requestSearchManuscript(
            mid = mMid,
            keyword = mKeyword,
            ps = PAGE_SIZE,
            pn = page,
            callback = callback,
        )
    }

    private fun onPageLoaded(data: BiliSearchManuscriptData, page: Int) {
        // 保留先出现的对象，若 UP 主更新投稿导致分页重复，已有多选仍绑定原稿件。
        val previous = if (page > 1) {
            listMutableLiveData.value.orEmpty().filterIsInstance<BiliVideoModel>()
        } else {
            emptyList()
        }
        val videos = data.list.videoList.map(BiliVideoModel::create)
        val manuscripts = (previous + videos).distinctBy { it.bvid }
        val pageSize = data.page.ps.takeIf { it > 0 } ?: PAGE_SIZE
        mLatestPage = page
        mHasMoreLiveData.value = videos.isNotEmpty() && page.toLong() * pageSize < data.page.count
        updateList(newList = manuscripts.toMutableList())
    }
}
