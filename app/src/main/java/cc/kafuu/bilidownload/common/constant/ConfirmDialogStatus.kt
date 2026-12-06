package cc.kafuu.bilidownload.common.constant

import androidx.annotation.IntDef


@IntDef(
    ConfirmDialogStatus.WAITING,
    ConfirmDialogStatus.CONFIRMING,
    ConfirmDialogStatus.CLOSED,
    ConfirmDialogStatus.CONFIRM_VIDEO_ONLY,
    ConfirmDialogStatus.SUBMITTED,
)
@Retention(
    AnnotationRetention.SOURCE
)
annotation class ConfirmDialogStatus {
    companion object {
        const val WAITING = 0
        const val CONFIRMING = 1
        const val CLOSED = 2
        const val CONFIRM_VIDEO_ONLY = 3
        const val SUBMITTED = 4
    }
}
