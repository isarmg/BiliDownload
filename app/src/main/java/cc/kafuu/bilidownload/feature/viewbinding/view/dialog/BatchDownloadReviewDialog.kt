package cc.kafuu.bilidownload.feature.viewbinding.view.dialog

import cc.kafuu.bilidownload.R
import cc.kafuu.bilidownload.common.CommonLibs
import cc.kafuu.bilidownload.common.download.BatchDownloadUseCase
import cc.kafuu.bilidownload.common.utils.DownloadSizeText

/** 复用确认弹窗，在提交按钮上方显示批次总大小。 */
internal fun buildBatchDownloadReviewDialog(review: BatchDownloadUseCase.Review): ConfirmDialog =
    ConfirmDialog.buildDialog(
        title = CommonLibs.getString(R.string.text_download_batch_review_title),
        message = CommonLibs.getString(
            R.string.text_download_batch_review_message,
            review.partCount,
            review.skippedCount,
            DownloadSizeText.format(size = review.downloadSize),
        ),
        leftButtonText = CommonLibs.getString(R.string.text_cancel),
        rightButtonText = CommonLibs.getString(R.string.text_resource_download),
    )
