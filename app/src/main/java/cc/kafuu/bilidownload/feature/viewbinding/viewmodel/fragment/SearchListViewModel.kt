package cc.kafuu.bilidownload.feature.viewbinding.viewmodel.fragment

import android.util.Log
import androidx.lifecycle.viewModelScope
import cc.kafuu.bilidownload.common.constant.SearchType
import cc.kafuu.bilidownload.common.model.LoadingStatus
import cc.kafuu.bilidownload.common.model.bili.BiliMediaModel
import cc.kafuu.bilidownload.common.model.bili.BiliVideoModel
import cc.kafuu.bilidownload.common.network.IServerCallback
import cc.kafuu.bilidownload.common.network.manager.NetworkManager
import cc.kafuu.bilidownload.common.network.model.BiliSearchData
import cc.kafuu.bilidownload.common.network.model.BiliSearchMediaResultData
import cc.kafuu.bilidownload.common.network.model.BiliSearchVideoResultData
import cc.kafuu.bilidownload.common.network.model.BiliSeasonData
import cc.kafuu.bilidownload.common.network.model.BiliVideoData
import cc.kafuu.bilidownload.common.utils.BiliAddressParser
import cc.kafuu.bilidownload.common.utils.BvConvertUtils
import cc.kafuu.bilidownload.common.utils.NetworkUtils
import cc.kafuu.bilidownload.feature.viewbinding.view.activity.PersonalDetailsActivity
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.common.BiliResourceRVViewModel
import kotlinx.coroutines.launch
import java.util.Locale

/** 管理关键词检索与分享地址解析，详情解析失败时回退到普通搜索并维护分页状态。 */
class SearchListViewModel : BiliResourceRVViewModel() {
    var keyword: String? = null

    @SearchType
    var searchType: Int = SearchType.VIDEO

    private var mNextPage = 1

    companion object {
        private const val TAG = "SearchListViewModel"
        private val mBiliSearchRepository = NetworkManager.biliSearchRepository
        private val mBiliVideoRepository = NetworkManager.biliVideoRepository
    }

    /**
     * 刷新数据列表
     */
    override fun onRefreshData(onSucceeded: (() -> Unit)?, onFailed: (() -> Unit)?) {
        doSearch(
            loadingStatus = LoadingStatus.loadingStatus(visibility = false),
            loadMore = false,
            forceSearch = true,
            onSucceeded = onSucceeded, onFailed = onFailed
        )
    }

    /**
     * 加载更多数据
     */
    override fun onLoadMoreData(onSucceeded: (() -> Unit)?, onFailed: (() -> Unit)?) {
        doSearch(
            loadingStatus = LoadingStatus.loadingStatus(visibility = false),
            loadMore = true,
            forceSearch = true,
            onSucceeded = onSucceeded, onFailed = onFailed
        )
    }

    /**
     * 根据当前关键词检索或解析详情，加载中的请求由状态守卫拦截。
     *
     * @param loadMore 是否延续当前分页，为 false 时重置页码。
     * @param forceSearch 是否直接进行关键词检索，跳过链接与内容 ID 的解析。
     */
    fun doSearch(
        loadingStatus: LoadingStatus,
        loadMore: Boolean,
        forceSearch: Boolean = false,
        onSucceeded: (() -> Unit)? = null,
        onFailed: (() -> Unit)? = null
    ) {
        if (keyword == null || loadingStatusMessageMutableLiveData.value?.statusCode == LoadingStatus.CODE_LOADING) {
            if (keyword != null) Log.d(TAG, "doSearch: Search execution")
            return
        }
        val keyword = keyword ?: return

        setLoadingStatus(status = loadingStatus)

        if (!forceSearch && !loadMore && tryOpenAddress(text = keyword)) return

        if (!loadMore) mNextPage = 1

        when (searchType) {
            SearchType.VIDEO -> mBiliSearchRepository.requestSearchVideo(
                keyword = keyword, page = mNextPage,
                callback = createSearchCallback(
                    onSucceeded = onSucceeded,
                    onFailed = onFailed,
                    loadMore = loadMore
                )
            )

            SearchType.MEDIA_BANGUMI -> mBiliSearchRepository.requestSearchMediaBangumi(
                keyword = keyword, page = mNextPage,
                callback = createSearchCallback(
                    onSucceeded = onSucceeded,
                    onFailed = onFailed,
                    loadMore = loadMore
                )
            )

            SearchType.MEDIA_FT -> mBiliSearchRepository.requestSearchMediaFt(
                keyword = keyword, page = mNextPage,
                callback = createSearchCallback(
                    onSucceeded = onSucceeded,
                    onFailed = onFailed,
                    loadMore = loadMore
                )
            )
        }
    }

    /**
     * 强制搜索
     */
    private fun forceSearch() {
        // 失败兜底路径需要绕过 doSearch 的"已在加载中"早返回守卫。
        // 否则前一次失败回调触发的兜底会被静默丢弃，导致 loading 状态永远不会被清除。
        setLoadingStatus(status = LoadingStatus.waitStatus())
        doSearch(
            loadingStatus = LoadingStatus.loadingStatus(),
            loadMore = false,
            forceSearch = true
        )
    }

    /** 搜索框和系统分享使用同一套地址识别，短链接展开后再尝试直达。 */
    private fun tryOpenAddress(text: String): Boolean {
        val address = BiliAddressParser.extractSupportedAddress(text = text) ?: return false
        val shortUrl = BiliAddressParser.findB23ShortUrl(text = address)
            ?: return openResolvedAddress(address = address)
        viewModelScope.launch {
            val target = NetworkUtils.resolveBiliShortLink(url = shortUrl)
            if (target == null || !openResolvedAddress(address = target)) forceSearch()
        }
        return true
    }

    /** 作者主页直接打开其投稿列表，其余可识别地址沿用稿件和剧集详情入口。 */
    private fun openResolvedAddress(address: String): Boolean {
        BiliAddressParser.findUpProfileMid(text = address)?.let { mid ->
            setLoadingStatus(status = LoadingStatus.doneStatus())
            startActivity(
                targetClass = PersonalDetailsActivity::class.java,
                targetIntent = PersonalDetailsActivity.buildIntent(
                    mid = mid,
                    openManuscripts = true
                ),
            )
            return true
        }
        val id = BiliAddressParser.findContentId(text = address) ?: return false
        tryAnalysisId(id = id)
        return true
    }

    /**
     * 尝试直接解析视频id
     */
    private fun tryAnalysisId(id: String) = try {
        doAnalysisId(id = id)
    } catch (e: Exception) {
        e.printStackTrace()
        forceSearch()
    }

    /**
     * 根据ID调用其相对应的请求
     */
    private fun doAnalysisId(id: String) {
        if (id.length <= 2) {
            forceSearch()
            return
        }

        when (id.substring(0, 2).uppercase(Locale.ROOT)) {
            "BV" -> mBiliVideoRepository.requestVideoDetail(
                bvid = id,
                callback = createVideoDetailCallback()
            )

            "AV" -> mBiliVideoRepository.requestVideoDetail(
                bvid = BvConvertUtils.av2bv(av = id.substring(2)),
                callback = createVideoDetailCallback()
            )

            "SS" -> mBiliVideoRepository.requestSeasonDetailBySeasonId(
                seasonId = id.substring(2).toLong(),
                callback = createSeasonDetailCallback()
            )

            "EP" -> mBiliVideoRepository.requestSeasonDetailByEpId(
                epId = id.substring(2).toLong(),
                callback = createSeasonDetailCallback()
            )

            else -> forceSearch()
        }
    }

    /**
     * 获取视频详情回调
     */
    private fun createVideoDetailCallback() = object : IServerCallback<BiliVideoData> {
        override fun onSuccess(httpCode: Int, code: Int, message: String, data: BiliVideoData) {
            enterDetails(element = BiliVideoModel.create(data = data))
            postLoadingStatus(status = LoadingStatus.doneStatus())
        }

        override fun onFailure(httpCode: Int, code: Int, message: String) {
            Log.e(TAG, "onFailure: $message")
            forceSearch()
        }
    }

    /**
     * 获取电视剧详情回调
     */
    private fun createSeasonDetailCallback() = object : IServerCallback<BiliSeasonData> {
        override fun onSuccess(httpCode: Int, code: Int, message: String, data: BiliSeasonData) {
            enterDetails(element = BiliMediaModel.create(data = data))
            postLoadingStatus(status = LoadingStatus.doneStatus())
        }

        override fun onFailure(httpCode: Int, code: Int, message: String) {
            Log.e(TAG, "onFailure: $message")
            forceSearch()
        }
    }

    /**
     * 创建搜索结果回调接口
     */
    private fun <T> createSearchCallback(
        onSucceeded: (() -> Unit)?,
        onFailed: (() -> Unit)?,
        loadMore: Boolean
    ) = object : IServerCallback<BiliSearchData<T>> {
        override fun onSuccess(
            httpCode: Int,
            code: Int,
            message: String,
            data: BiliSearchData<T>
        ) {
            onSucceeded?.invoke()
            onLoadingCompleted(data = data, loadMore = loadMore)
        }

        override fun onFailure(httpCode: Int, code: Int, message: String) {
            onFailed?.invoke()
            LoadingStatus.errorStatus(visibility = !loadMore, message = message).let {
                postLoadingStatus(status = it)
            }
        }
    }

    /**
     * 搜索结果加载完成
     * 将搜索结果解析为列表数据
     */
    private fun onLoadingCompleted(data: BiliSearchData<*>, loadMore: Boolean) {
        Log.d(TAG, "onLoadingCompleted: $data")
        val searchData: MutableList<Any> = if (loadMore) {
            listMutableLiveData.value ?: mutableListOf()
        } else {
            mutableListOf()
        }
        searchData.addAll(data.result.orEmpty().mapNotNull { result ->
            when (result) {
                is BiliSearchVideoResultData -> if (result.type == "video") disposeResult(element = result) else null
                is BiliSearchMediaResultData -> disposeResult(element = result)
                else -> throw IllegalStateException("Unknown result from $result")
            }
        })
        updateList(newList = searchData)
        mNextPage++
    }

    /**
     * 将BiliSearchVideoResultData解析为BiliVideoModel
     */
    private fun disposeResult(element: BiliSearchVideoResultData) =
        BiliVideoModel.create(data = element)

    /**
     * 将BiliSearchMediaResultData解析为BiliMediaModel
     */
    private fun disposeResult(element: BiliSearchMediaResultData) =
        BiliMediaModel.create(data = element)

}
