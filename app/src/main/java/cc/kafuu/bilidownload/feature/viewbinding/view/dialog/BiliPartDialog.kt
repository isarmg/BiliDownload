package cc.kafuu.bilidownload.feature.viewbinding.view.dialog

import android.graphics.Rect
import android.os.Bundle
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import cc.kafuu.bilidownload.BR
import cc.kafuu.bilidownload.R
import cc.kafuu.bilidownload.common.CommonLibs
import cc.kafuu.bilidownload.common.adapter.PartResourceRVAdapter
import cc.kafuu.bilidownload.common.constant.ConfirmDialogStatus
import cc.kafuu.bilidownload.common.constant.DashType
import cc.kafuu.bilidownload.common.core.viewbinding.dialog.CoreAdvancedDialog
import cc.kafuu.bilidownload.common.ext.getSerializableByClass
import cc.kafuu.bilidownload.common.ext.putArgument
import cc.kafuu.bilidownload.common.model.ResultWrapper
import cc.kafuu.bilidownload.common.model.bili.BiliStreamResourceModel
import cc.kafuu.bilidownload.common.network.model.BiliPlayStreamResource
import cc.kafuu.bilidownload.databinding.DialogBiliPartBinding
import cc.kafuu.bilidownload.feature.viewbinding.viewmodel.dialog.BiliPartViewModel
import kotlinx.coroutines.launch
import java.io.Serializable

class BiliPartDialog :
    CoreAdvancedDialog<DialogBiliPartBinding, BiliPartDialog.Companion.Result, BiliPartViewModel>(
        BiliPartViewModel::class.java,
        R.layout.dialog_bili_part,
        BR.viewModel
    ) {
    companion object {
        const val KEY_TITLE_TEXT = "title_text"
        const val KEY_VIDEO_RESOURCES = "video_resources"
        const val KEY_AUDIO_RESOURCES = "audio_resources"
        private const val KEY_DURATION_SECONDS = "duration_seconds"

        fun buildDialog(
            title: String,
            videoResources: List<BiliPlayStreamResource>?,
            audioResources: List<BiliPlayStreamResource>?,
            durationSeconds: Int,
        ) = BiliPartDialog().apply {
            arguments = Bundle()
                .putArgument(KEY_TITLE_TEXT, title)
                .putArgument(KEY_DURATION_SECONDS, durationSeconds)
                .putArgument(KEY_VIDEO_RESOURCES, videoResources.orEmpty().map {
                    BiliStreamResourceModel(it, DashType.VIDEO)
                }.toTypedArray())
                .putArgument(KEY_AUDIO_RESOURCES, audioResources.orEmpty().map {
                    BiliStreamResourceModel(it, DashType.AUDIO)
                }.toTypedArray())
        }

        data class Result(
            val videoStream: BiliPlayStreamResource?,
            val audioStream: BiliPlayStreamResource?
        ) : Serializable
    }


    private var mTitleText: String? = null
    private var mVideoList: Array<BiliStreamResourceModel>? = null
    private var mAudioList: Array<BiliStreamResourceModel>? = null

    private lateinit var mAudioListAdapter: PartResourceRVAdapter
    private lateinit var mVideoListAdapter: PartResourceRVAdapter

    override fun initViews() {
        initArguments()
        initList()
        initViewMode()
    }

    private fun initArguments() {
        mTitleText = arguments?.getString(KEY_TITLE_TEXT)
        mVideoList = arguments?.getSerializableByClass<Array<BiliStreamResourceModel>>(
            KEY_VIDEO_RESOURCES
        )
        mAudioList = arguments?.getSerializableByClass<Array<BiliStreamResourceModel>>(
            KEY_AUDIO_RESOURCES
        )
    }

    private fun initViewMode() {
        mTitleText?.also { mViewModel.updateTitle(it) }
        mVideoList?.also { mViewModel.updateVideoResources(it.asList()) }
        mAudioList?.also { mViewModel.updateAudioResources(it.asList()) }
        mViewModel.loadResourceSizes(durationSeconds = arguments?.getInt(KEY_DURATION_SECONDS) ?: 0)

        mViewModel.dialogStatusLiveData.observe(viewLifecycleOwner) {
            onDialogStatusChanged(it)
        }
        mViewModel.currentVideoResourceLiveData.observe(viewLifecycleOwner) {
            it?.let { onVideoSelectStatusChanged(it) }
            updateConfirmText()
            renderSelectedDownloadSize()
        }
        mViewModel.currentAudioResourceLiveData.observe(viewLifecycleOwner) {
            it?.let { onAudioSelectStatusChanged(it) }
            updateConfirmText()
            renderSelectedDownloadSize()
        }
        mViewModel.previousResourceLiveData.observe(viewLifecycleOwner) {
            when (it?.type ?: return@observe) {
                DashType.VIDEO -> onVideoSelectStatusChanged(it)
                DashType.AUDIO -> onAudioSelectStatusChanged(it)
            }
        }
        mViewModel.resourceSizesLiveData.observe(viewLifecycleOwner) {
            mVideoListAdapter.notifyItemRangeChanged(0, mVideoListAdapter.itemCount)
            mAudioListAdapter.notifyItemRangeChanged(0, mAudioListAdapter.itemCount)
            renderSelectedDownloadSize()
        }
    }

    private fun initList() {
        mVideoListAdapter = PartResourceRVAdapter(mViewModel, requireContext())
        mAudioListAdapter = PartResourceRVAdapter(mViewModel, requireContext())

        mViewDataBinding.rvVideoSelectList.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = mVideoListAdapter
        }

        mViewDataBinding.rvAudioSelectList.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = mAudioListAdapter
        }
    }

    private fun onDialogStatusChanged(@ConfirmDialogStatus status: Int) {
        when (status) {
            ConfirmDialogStatus.CLOSED -> dismissWithResult()
            ConfirmDialogStatus.CONFIRMING -> onConfirm()
            ConfirmDialogStatus.CONFIRM_VIDEO_ONLY -> showVideoOnlyConfirmation()
            ConfirmDialogStatus.WAITING, ConfirmDialogStatus.SUBMITTED -> Unit
        }
    }

    private fun onConfirm() {
        if (!mViewModel.consumeConfirmation()) return
        Result(
            videoStream = mViewModel.currentVideoResourceLiveData.value?.resource,
            audioStream = mViewModel.currentAudioResourceLiveData.value?.resource
        ).also { dismissWithResult(it) }
    }

    /** 二次确认归当前选流窗口所有，关闭窗口时不提交下载。 */
    private fun showVideoOnlyConfirmation() {
        viewLifecycleOwner.lifecycleScope.launch {
            val warning = ConfirmDialog.buildDialog(
                title = getString(R.string.title_video_without_audio),
                message = getString(R.string.message_video_without_audio),
                leftButtonText = getString(R.string.action_return_to_audio_selection),
                rightButtonText = getString(R.string.action_download_without_audio),
            )
            try {
                val result = warning.showAndWaitResult(
                    lifecycleOwner = this@BiliPartDialog,
                    dialogTag = "VideoOnlyConfirmation",
                )
                val confirmed = (result as? ResultWrapper.Success)?.value
                mViewModel.onVideoOnlyConfirmation(confirmed = confirmed == true)
                if (confirmed == false) scrollToAudioChoices()
            } finally {
                if (warning.isAdded) warning.dismissAllowingStateLoss()
            }
        }
    }

    /** 将可选音轨滚动到可见位置，方便从提示返回后继续选择。 */
    private fun scrollToAudioChoices() {
        val scroll = mViewDataBinding.scrollPartResources
        val audioList = mViewDataBinding.rvAudioSelectList
        val bounds = Rect(0, 0, audioList.width, audioList.height)
        scroll.offsetDescendantRectToMyCoords(audioList, bounds)
        scroll.smoothScrollTo(0, bounds.top)
    }

    private fun onVideoSelectStatusChanged(item: BiliStreamResourceModel) {
        val index = mViewModel.videoResourcesLiveData.value?.indexOf(item) ?: return
        mVideoListAdapter.notifyItemChanged(index)
        updateConfirmText()
    }

    private fun onAudioSelectStatusChanged(item: BiliStreamResourceModel) {
        val index = mViewModel.audioResourcesLiveData.value?.indexOf(item) ?: return
        mAudioListAdapter.notifyItemChanged(index)
    }

    /** 合计固定在滚动区域下方，随选择及探测结果更新。 */
    private fun renderSelectedDownloadSize() {
        val text = mViewModel.getSelectedDownloadSizeText()
        mViewDataBinding.tvSelectedDownloadSize.isVisible = text != null
        mViewDataBinding.tvSelectedDownloadSize.text = text
    }

    private fun updateConfirmText() {
        val audio = mViewModel.currentAudioResourceLiveData.value
        val video = mViewModel.currentVideoResourceLiveData.value
        CommonLibs.getString(
            if (audio == null && video == null) {
                R.string.text_resource_not_selected
            } else if (audio == null) {
                R.string.text_resource_only_video
            } else if (video == null) {
                R.string.text_resource_only_audio
            } else {
                R.string.text_resource_download
            }
        ).also { mViewModel.updateConfirmText(it) }
    }
}
