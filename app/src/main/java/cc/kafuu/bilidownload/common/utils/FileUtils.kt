package cc.kafuu.bilidownload.common.utils

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import cc.kafuu.bilidownload.common.manager.AccountManager
import cc.kafuu.bilidownload.common.network.NetworkConfig
import cc.kafuu.bilidownload.common.network.manager.NetworkManager
import cc.kafuu.bilidownload.common.storage.ExportFileTransfer
import cc.kafuu.bilidownload.common.storage.ExportProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * 连接本地文件、ContentResolver 与系统分享/导出入口，兼容路径和公共 URI 两类来源。
 *
 * 描述符和流由打开它们的方法或返回流的持有者关闭；文件删除与资源记录更新由业务用例负责。
 */
object FileUtils {
    /**
     * 格式化文件大小
     *
     * @param sizeBytes 文件大小，单位为字节
     * @return 格式化后的文件大小字符串
     */
    fun formatFileSize(sizeBytes: Long): String {
        if (sizeBytes < 1024) return "$sizeBytes B"
        val z = (63 - sizeBytes.countLeadingZeroBits()) / 10
        val sizeInUnit = sizeBytes.toDouble() / (1L shl (z * 10))
        return String.format(Locale.ROOT, "%.1f %sB", sizeInUnit, " KMGTPE"[z])
    }

    /**
     * 尝试分享文件
     *
     * @param context 上下文对象
     * @param title 分享对话框的标题
     * @param file 要分享的文件
     * @param mimetype 文件的MIME类型
     * @param contentUri 已登记到媒体库的读取 URI；可访问时优先于文件路径
     */
    fun tryShareFile(
        context: Context,
        title: String,
        file: File,
        mimetype: String,
        contentUri: String? = null
    ) {
        val uri = resolveReadUri(context = context, file = file, contentUri = contentUri) ?: return

        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimetype
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        context.startActivity(
            Intent.createChooser(intent, title)
        )
    }

    /**
     * 尝试使用其他应用打开文件
     *
     * @param context 上下文对象
     * @param title 应用选择器标题
     * @param file 要打开的文件
     * @param mimetype 文件的MIME类型
     * @param contentUri 已登记到媒体库的读取 URI；可访问时优先于文件路径
     * @return 是否成功启动系统应用选择器
     */
    fun tryOpenFileWithOtherApp(
        context: Context,
        title: String,
        file: File,
        mimetype: String,
        contentUri: String? = null
    ): Boolean {
        return try {
            val uri = resolveReadUri(context = context, file = file, contentUri = contentUri)
                ?: return false

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimetype)
                clipData = ClipData.newUri(context.contentResolver, file.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            context.startActivity(Intent.createChooser(intent, title))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    /**
     * 解析可授予其他组件读取权限的 URI。
     *
     * 优先验证并使用 MediaStore 的 `content://` URI；URI 缺失或失效时，如果文件仍存在，
     * 再通过 FileProvider 生成回退 URI。两种方式都不可用时返回 `null`。
     *
     * @param context 用于访问 ContentResolver 和 FileProvider 的上下文。
     * @param file URI 回退所使用的本地文件。
     * @param contentUri 数据库中保存的媒体库 URI。
     */
    fun resolveReadUri(context: Context, file: File, contentUri: String? = null): Uri? {
        contentUri?.let(Uri::parse)
            ?.takeIf { it.scheme == "content" && canReadUri(context = context, uri = it) }
            ?.let { return it }

        if (!file.isFile) return null
        return try {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    /** 通过实际打开文件描述符验证当前进程仍可读取 URI。 */
    private fun canReadUri(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 启动系统创建文档页面，仅选择目标位置，不执行文件复制。
     *
     * 此处缺少 Context，无法验证 URI 的当前读取权限，调用方必须先核验来源可读性。
     * 系统返回目标 URI 后再调用 [writeFileToUri]；取消选择由页面清理待导出状态。
     *
     * @param file 要导出的文件
     * @param name 建议的目标显示名称，进入系统选择器前统一清理非法字符。
     * @param mimetype 文件的MIME类型
     * @param createDocumentLauncher ActivityResultLauncher，用于启动创建文档的Intent
     * @param contentUri 路径失效时仍可使用的读取 URI，由调用方验证可读性。
     */
    fun tryExportFile(
        file: File,
        name: String,
        mimetype: String,
        createDocumentLauncher: ActivityResultLauncher<Intent>,
        contentUri: String? = null,
    ) {
        if (!file.isFile && contentUri.isNullOrBlank()) return
        // 调用方可能直接使用标题，系统创建文档前统一清理，避免非法字符导致创建失败。
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimetype
            putExtra(Intent.EXTRA_TITLE, DownloadFileNameUtils.sanitizeFileName(fileName = name))
        }
        createDocumentLauncher.launch(intent)
    }

    /**
     * 将路径或内容 URI 的数据复制到目标文档，方法自身不删除源文件或修改数据库。
     *
     * - 在 IO 线程执行，复制及核验之间传播取消。进度回调也在 IO 线程执行。
     * - 普通复制先检查可读目标是否为源文件别名，再以截断模式写入，兼容只支持写入的提供器。
     * - 核验复制要求目标支持非截断的读写描述符和回读，在写入前再次核对文件身份，写完后比较摘要。
     * - 仅调用方确认 URI 属于本次新建文档时才清理未完成目标；文件别名始终保留。
     *
     * @param context 上下文对象
     * @param uri 目标URI
     * @param sourceFile 源文件
     * @param verifyContents 是否以 SHA-256 回读核验；业务层计划删除源文件时必须开启。
     * @param sourceContentUri 首选来源 URI，失效时回退到源文件
     * @param sourceSizeHint 无法从描述符读取长度时使用的字节数估计。
     * @param onProgress 报告当前文档写入速率及核验阶段。
     * @param onTargetCleanupFailed URI 属于本次新建文档时可提供此回调，报告未完成副本无法删除。
     * @return 流关闭且本次要求的检查通过时为 true；普通复制成功不包含内容回读保证。
     */
    suspend fun writeFileToUri(
        context: Context,
        uri: Uri,
        sourceFile: File,
        verifyContents: Boolean = false,
        sourceContentUri: String? = null,
        sourceSizeHint: Long? = null,
        onProgress: suspend (ExportProgress) -> Unit = {},
        onTargetCleanupFailed: (() -> Unit)? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        var cleanupAllowed = false
        var completed = false
        val resolver = context.contentResolver
        val digest = if (verifyContents) MessageDigest.getInstance("SHA-256") else null
        try {
            var totalBytes: Long? = null
            val copiedBytes = openSourceInput(
                context = context,
                file = sourceFile,
                contentUri = sourceContentUri
            ).use { input ->
                val sourceStat = Os.fstat(input.fd)
                val regularSource = OsConstants.S_ISREG(sourceStat.st_mode)
                totalBytes =
                    if (regularSource) sourceStat.st_size else sourceSizeHint?.takeIf { it > 0L }

                // 先排除源与目标指向同一资源，之后的截断与失败清理才可触及目标。
                if (uri.toString() == sourceContentUri || isSameSource(
                        context = context,
                        uri = uri,
                        source = sourceStat
                    )
                ) {
                    return@withContext false
                }
                if (digest == null) {
                    cleanupAllowed = true
                    currentCoroutineContext().ensureActive()
                    val output = resolver.openOutputStream(uri, "wt") ?: return@withContext false
                    return@use output.use { destination ->
                        ExportFileTransfer.copy(
                            input = input,
                            output = destination,
                            totalBytes = totalBytes,
                            onProgress = onProgress,
                        )
                    }
                }

                // 回读核验需要非截断描述符；在写入前再比较实际打开的文件身份。
                val descriptor = resolver.openFileDescriptor(uri, "rw") ?: return@withContext false
                ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                    val targetStat = Os.fstat(descriptor.fileDescriptor)
                    val sourceAlias = sourceStat.st_dev == targetStat.st_dev &&
                        sourceStat.st_ino == targetStat.st_ino
                    if (sourceAlias) return@withContext false
                    cleanupAllowed = true
                    currentCoroutineContext().ensureActive()
                    output.channel.truncate(0)
                    val written = ExportFileTransfer.copy(
                        input = input,
                        output = output,
                        totalBytes = totalBytes,
                        digest = digest,
                        onProgress = onProgress,
                    )

                    // 普通文件核对复制前后长度；管道来源不能依赖 st_size 或随机访问能力。
                    if (regularSource && (written != sourceStat.st_size || input.channel.size() != written)) {
                        return@withContext false
                    }
                    written
                }
            }

            // 输出描述符关闭后重新读取目标，不能只相信提供器报告的长度或写入成功返回值。
            if (digest != null) {
                onProgress(
                    ExportProgress(
                        copiedBytes = copiedBytes,
                        totalBytes = totalBytes,
                        verifying = true
                    )
                )
                val verified = resolver.openInputStream(uri)?.use { input ->
                    ExportFileTransfer.verify(input = input, expectedDigest = digest.digest())
                } ?: false
                if (!verified) return@withContext false
            }
            completed = true
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            if (!completed && cleanupAllowed && onTargetCleanupFailed != null) {
                val cleaned =
                    runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(
                        false
                    )
                if (!cleaned) onTargetCleanupFailed()
            }
        }
    }

    /**
     * 优先打开 content URI，缺失、撤权或打开失败时回退到本地路径。
     *
     * 返回流接管 URI 描述符的所有权，调用方必须使用 use 关闭；不要求旧路径与 URI 同时有效。
     * URI 提供器可能返回管道，因此后续复制不能对所有来源都假设支持 seek 或具有可靠长度。
     */
    private fun openSourceInput(
        context: Context,
        file: File,
        contentUri: String?
    ): FileInputStream {
        val uri = contentUri?.let(Uri::parse)?.takeIf { it.scheme == "content" }
        val descriptor = uri?.let { sourceUri ->
            runCatching { context.contentResolver.openFileDescriptor(sourceUri, "r") }.getOrNull()
        }
        return descriptor?.let { ParcelFileDescriptor.AutoCloseInputStream(it) } ?: FileInputStream(
            file
        )
    }

    /**
     * 在任何可能截断文件的操作前，通过设备号与 inode 识别目标是否为源文件的别名。
     *
     * 返回 false 也可能表示提供器不支持读取，而非已经证明两者不同；普通复制保留只写兼容性，
     * 核验复制还必须在非截断的读写描述符上再次检查，不能省略第二道保护。
     */
    private fun isSameSource(context: Context, uri: Uri, source: StructStat): Boolean =
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                val target = Os.fstat(descriptor.fileDescriptor)
                source.st_dev == target.st_dev && source.st_ino == target.st_ino
            } ?: false
        }.getOrDefault(false)

    /** 返回目标目录中尚未被占用的显示文件名；写入文档提供方前再次清理并保留原扩展名。 */
    fun resolveUniqueDocumentName(parent: DocumentFile, desiredName: String): String {
        return DownloadFileNameUtils.resolveUniqueFileName(
            desiredName = DownloadFileNameUtils.sanitizeFileName(fileName = desiredName),
        ) {
            parent.findFile(it) != null
        }
    }

    /**
     * 从URL下载图片到临时文件
     *
     * @param url 图片URL
     * @param tempFile 临时文件
     * @return 成功返回true，失败返回false
     */
    suspend fun downloadImageToFile(url: String, tempFile: File): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().apply {
                    url(url)
                    get()
                    NetworkConfig.GENERAL_HEADERS.forEach { (key, value) -> addHeader(key, value) }
                    AccountManager.cookiesLiveData.value?.let { addHeader("Cookie", it) }
                }.build()

                val response = NetworkManager.okHttpClient.newCall(request).execute()
                if (!response.isSuccessful) {
                    return@withContext false
                }

                response.body()?.let { body ->
                    tempFile.outputStream().use { outputStream ->
                        body.byteStream().use { inputStream ->
                            inputStream.copyTo(outputStream, bufferSize = 2048)
                        }
                    }
                    true
                } ?: false
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
}
