package com.pocketforge.agent.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

enum class PreviewMediaCategory(val badge: String) {
    PDF("PDF 文档"),
    PPT("PPT 演示文稿"),
    WORD("Word 文档"),
    EXCEL("Excel 表格"),
    TEXT_CODE("文本代码"),
    IMAGE("图像"),
    VIDEO("视频"),
    APK("安卓安装包"),
    OTHER("文件资产")
}

object MediaExportShareHelper {

    fun classifyFile(file: File): PreviewMediaCategory {
        return when (file.extension.lowercase(Locale.US)) {
            "pdf" -> PreviewMediaCategory.PDF
            "pptx", "ppt" -> PreviewMediaCategory.PPT
            "docx", "doc" -> PreviewMediaCategory.WORD
            "xlsx", "xls", "csv" -> PreviewMediaCategory.EXCEL
            "jpg", "jpeg", "png", "webp", "bmp" -> PreviewMediaCategory.IMAGE
            "mp4", "mkv", "webm", "mov", "3gp" -> PreviewMediaCategory.VIDEO
            "apk" -> PreviewMediaCategory.APK
            "md", "txt", "json", "xml", "java", "kt", "log", "html", "py", "js" -> PreviewMediaCategory.TEXT_CODE
            else -> PreviewMediaCategory.OTHER
        }
    }

    fun resolveMimeType(file: File): String {
        val ext = file.extension.lowercase(Locale.US)
        return when (ext) {
            "pdf" -> "application/pdf"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "apk" -> "application/vnd.android.package-archive"
            "md", "txt", "log", "java", "kt", "json", "xml" -> "text/plain"
            "mp4" -> "video/mp4"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        }
    }

    fun openWithExternalApp(context: Context, file: File): String {
        if (!file.exists()) return "文件不存在: ${file.name}"
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, resolveMimeType(file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "选择外部应用打开 ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "已调起系统打开方式: ${file.name}"
        }.getOrElse { e ->
            "外部打开提示: ${e.message}"
        }
    }

    fun shareFileViaSystemSheet(context: Context, file: File): String {
        if (!file.exists()) return "文件不存在: ${file.name}"
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = resolveMimeType(file)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "分享 ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "已拉起系统分享面板"
        }.getOrElse { e ->
            "分享失败: ${e.message}"
        }
    }

    /**
     * Exports generated Images to System Gallery (`Pictures/PocketForge`),
     * Videos to System Gallery (`Movies/PocketForge`),
     * and Documents/APKs to Public `Download/PocketForge` via Android `MediaStore` (zero storage permission required on Android 10+!).
     */
    fun exportToPublicGalleryOrDownloads(context: Context, file: File): String {
        if (!file.exists()) return "文件不存在: ${file.name}"
        val category = classifyFile(file)
        val mime = resolveMimeType(file)
        val resolver = context.contentResolver

        return runCatching {
            val (collectionUri, relPath) = when (category) {
                PreviewMediaCategory.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_PICTURES}/PocketForge"
                PreviewMediaCategory.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_MOVIES}/PocketForge"
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "${Environment.DIRECTORY_DOWNLOADS}/PocketForge"
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(collectionUri, values)
                ?: return "写入系统公共目录失败"
            resolver.openOutputStream(itemUri)?.use { out ->
                file.inputStream().use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(itemUri, values, null, null)

            when (category) {
                PreviewMediaCategory.IMAGE, PreviewMediaCategory.VIDEO ->
                    "已保存至系统相册 ($relPath/${file.name})"
                else ->
                    "已导出至系统下载目录 ($relPath/${file.name})"
            }
        }.getOrElse { e ->
            "导出异常: ${e.message}"
        }
    }
}
