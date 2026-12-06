package cc.kafuu.bilidownload.feature.viewbinding.viewmodel.dialog

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import cc.kafuu.bilidownload.R
import cc.kafuu.bilidownload.common.CommonLibs
import cc.kafuu.bilidownload.common.constant.ConfirmDialogStatus
import cc.kafuu.bilidownload.common.constant.DashType
import cc.kafuu.bilidownload.common.core.viewbinding.CoreViewModel
import cc.kafuu.bilidownload.common.download.DownloadSize
import cc.kafuu.bilidownload.common.download.DownloadSizeReader
import cc.kafuu.bilidownload.common.ext.liveData
import cc.kafuu.bilidownload.common.model.bili.BiliStreamResourceModel
import cc.kafuu.bilidownload.common.utils.DownloadSizeText
import kotlinx.coroutines.launch

/** 管理选流、下载大小和只下载视频的确认流程。 */
class BiliPartViewModel : CoreViewModel() {
    private val mDialogStatusLiveData = MutableLiveData(ConfirmDialogStatus.WAITING)
    val dialogStatusLiveData = mDialogStatusLiveData.liveData()

    private val mTitleLiveData = MutableLiveData<String>()
    val titleLiveData = mTitleLiveData.liveData()

    private val mVideoResourcesLiveData = MutableLiveData<List<BiliStreamResourceModel>>(listOf())
    val videoResourcesLiveData = mVideoResourcesLiveData.liveData()

    private val mAudioResourcesLiveData = MutableLiveData<List<BiliStreamResourceModel>>(listOf())
    val audioResourcesLiveData = mAudioResourcesLiveData.liveData()

    private val mCurrentVideoResourceLiveData = MutableLiveData<BiliStreamResourceModel?>(null)
    val currentVideoResourceLiveData = mCurrentVideoResourceLiveData.liveData()

    private val mCurrentAudioResourceLiveData = MutableLiveData<BiliStreamResourceModel?>(null)
    val currentAudioResourceLiveData = mCurrentAudioResourceLiveData.liveData()

    private val mPreviousResourceLiveData = MutableLiveData<BiliStreamResourceModel?>(null)
    val previousResourceLiveData = mPreviousResourceLiveData.liveData()

    private val mConfirmTextLiveData =
        MutableLiveData(CommonLibs.getString(R.string.text_resource_not_selected))
    val confirmTextLiveData = mConfirmTextLiveData.liveData()

    private val mResourceSizesLiveData =
        MutableLiveData<Map<BiliStreamResourceModel, DownloadSize>>(emptyMap())
    val resourceSizesLiveData = mResourceSizesLiveData.liveData()
    private var mSizeRequestsStarted = false

    /** 在同一个选流窗口只探测一次，关闭窗口时随 ViewModel 取消请求。 */
    fun loadResourceSizes(durationSeconds: Int) {
        if (mSizeRequestsStarted) return
        mSizeRequestsStarted = true
        val resources =
            mVideoResourcesLiveData.value.orEmpty() + mAudioResourcesLiveData.value.orEmpty()
        for (item in resources.distinct()) {
            viewModelScope.launch {
                val size = DownloadSizeReader.read(
                    resource = item.resource,
                    durationSeconds = durationSeconds
                )
                mResourceSizesLiveData.value =
                    mResourceSizesLiveData.value.orEmpty() + (item to size)
            }
        }
    }

    /** 为选流列表显示单独的视频或音频大小，探测中用简短文案占位。 */
    fun getResourceSizeText(item: BiliStreamResourceModel): String =
        mResourceSizesLiveData.value?.get(item)?.let(DownloadSizeText::format)
            ?: CommonLibs.getString(R.string.text_download_size_loading)

    /** 选择变化后计算页脚合计，等待所选流的大小探测完成。 */
    fun getSelectedDownloadSizeText(): String? {
        val selected =
            listOfNotNull(mCurrentVideoResourceLiveData.value, mCurrentAudioResourceLiveData.value)
        if (selected.isEmpty()) return null
        val sizes = selected.mapNotNull { mResourceSizesLiveData.value?.get(it) }
        if (sizes.size != selected.size) return CommonLibs.getString(R.string.text_download_size_loading)
        return CommonLibs.getString(
            R.string.text_download_size_total,
            DownloadSizeText.format(size = sizes.fold(DownloadSize(), DownloadSize::plus)),
        )
    }

    /** 只有用户可以选音轨却未选时，才要求再次确认。 */
    fun onConfirm() {
        if (mDialogStatusLiveData.value != ConfirmDialogStatus.WAITING) return
        val hasVideo = mCurrentVideoResourceLiveData.value != null
        val hasAudio = mCurrentAudioResourceLiveData.value != null
        if (!hasVideo && !hasAudio) return
        val needsAudioWarning =
            hasVideo && !hasAudio && !mAudioResourcesLiveData.value.isNullOrEmpty()
        mDialogStatusLiveData.value = if (needsAudioWarning) {
            ConfirmDialogStatus.CONFIRM_VIDEO_ONLY
        } else {
            ConfirmDialogStatus.CONFIRMING
        }
    }

    /** 取消二次确认时保留已选资源，以便继续选择音轨。 */
    fun onVideoOnlyConfirmation(confirmed: Boolean) {
        if (mDialogStatusLiveData.value != ConfirmDialogStatus.CONFIRM_VIDEO_ONLY) return
        mDialogStatusLiveData.value = if (confirmed) {
            ConfirmDialogStatus.CONFIRMING
        } else {
            ConfirmDialogStatus.WAITING
        }
    }

    /** 同一个确认结果只允许宿主提交一次。 */
    fun consumeConfirmation(): Boolean {
        if (mDialogStatusLiveData.value != ConfirmDialogStatus.CONFIRMING) return false
        mDialogStatusLiveData.value = ConfirmDialogStatus.SUBMITTED
        return true
    }

    fun onClose() {
        if (mDialogStatusLiveData.value != ConfirmDialogStatus.WAITING) return
        mDialogStatusLiveData.value = ConfirmDialogStatus.CLOSED
    }

    fun onSelected(item: BiliStreamResourceModel) {
        if (mDialogStatusLiveData.value != ConfirmDialogStatus.WAITING) return
        var previousResource: BiliStreamResourceModel? = null
        when (item.type) {
            DashType.VIDEO -> {
                previousResource = mCurrentVideoResourceLiveData.value
                mCurrentVideoResourceLiveData.value =
                    if (currentVideoResourceLiveData.value == item) null else item
            }

            DashType.AUDIO -> {
                previousResource = mCurrentAudioResourceLiveData.value
                mCurrentAudioResourceLiveData.value =
                    if (mCurrentAudioResourceLiveData.value == item) null else item
            }
        }
        mPreviousResourceLiveData.value = previousResource
    }

    fun isSelected(item: BiliStreamResourceModel) = when (item.type) {
        DashType.VIDEO -> mCurrentVideoResourceLiveData.value == item
        DashType.AUDIO -> mCurrentAudioResourceLiveData.value == item
        else -> false
    }

    fun updateTitle(title: String) {
        mTitleLiveData.value = title
    }

    fun updateVideoResources(items: List<BiliStreamResourceModel>) {
        mVideoResourcesLiveData.value = items
    }

    fun updateAudioResources(items: List<BiliStreamResourceModel>) {
        mAudioResourcesLiveData.value = items
    }

    fun updateConfirmText(text: String) {
        mConfirmTextLiveData.value = text
    }
}
