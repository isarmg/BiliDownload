package cc.kafuu.bilidownload.feature.viewbinding.view.dialog

import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import cc.kafuu.bilidownload.R
import cc.kafuu.bilidownload.common.storage.ExportProgress
import cc.kafuu.bilidownload.common.utils.FileUtils

/** 展示当前文档的导出进度，取消操作交给持有任务的 ViewModel。 */
internal class ExportProgressDialog(
    private val context: Context,
    private val onCancel: () -> Unit,
) {
    private val content =
        LayoutInflater.from(context).inflate(R.layout.dialog_export_progress, null)
    private val fileView = content.findViewById<TextView>(R.id.export_progress_file)
    private val itemsView = content.findViewById<TextView>(R.id.export_progress_items)
    private val statusView = content.findViewById<TextView>(R.id.export_progress_status)
    private val progressBar = content.findViewById<ProgressBar>(R.id.export_progress_bar)
    private val dialog = AlertDialog.Builder(context)
        .setTitle(R.string.batch_export_progress_title)
        .setView(content)
        .setNegativeButton(R.string.text_cancel, null)
        .setCancelable(false)
        .create()

    /** 刷新当前文件和批量项数，等待清理时保留对话框并禁用重复取消。 */
    fun render(
        progress: ExportProgress?,
        fileName: String?,
        items: String? = null,
        cancelling: Boolean
    ) {
        fileView.isVisible = !fileName.isNullOrBlank()
        fileView.text = fileName
        itemsView.isVisible = !items.isNullOrBlank()
        itemsView.text = items

        // 流关闭前仍是传输中。达到预期字节数时显示收尾，成功由宿主单独提示。
        val totalBytes = progress?.totalBytes?.takeIf { it > 0L }
        val finalizing =
            progress != null && totalBytes != null && progress.copiedBytes >= totalBytes
        val percent = if (progress != null && totalBytes != null) {
            (progress.copiedBytes * 100.0 / totalBytes).toInt().coerceIn(0, 99)
        } else null
        progressBar.isIndeterminate =
            percent == null || progress?.verifying == true || cancelling || finalizing
        if (percent != null) progressBar.progress = percent
        statusView.text = when {
            cancelling -> context.getString(R.string.export_progress_cancelling)
            progress == null -> context.getString(R.string.export_progress_preparing)
            progress.verifying -> context.getString(R.string.export_progress_verifying)
            finalizing -> context.getString(R.string.export_progress_finalizing)
            else -> formatProgress(progress, percent, totalBytes)
        }

        // 使用点击监听保持弹窗，待任务清理完成才由页面关闭。
        if (!dialog.isShowing) {
            dialog.show()
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener { onCancel() }
        }
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).isEnabled = !cancelling
    }

    private fun formatProgress(progress: ExportProgress, percent: Int?, totalBytes: Long?): String {
        val size = FileUtils.formatFileSize(progress.copiedBytes)
        val speed = FileUtils.formatFileSize(progress.bytesPerSecond)
        return if (percent != null && totalBytes != null) {
            context.getString(
                R.string.export_progress_known,
                percent,
                size,
                FileUtils.formatFileSize(totalBytes),
                speed
            )
        } else {
            context.getString(R.string.export_progress_unknown, size, speed)
        }
    }

    /** 宿主退出时释放窗口，导出协程的存续由 ViewModel 决定。 */
    fun dismiss() = dialog.dismiss()
}
