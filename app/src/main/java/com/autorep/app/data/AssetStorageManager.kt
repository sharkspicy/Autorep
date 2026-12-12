package com.autorep.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class ImportedAsset(
    val localFilePath: String,
    val displayFileName: String,
    val mimeType: String
)

/**
 * 将用户从系统相册或文件选择器导入的图片、PDF、Word、PPT 复制到 App 私有目录，
 * 并通过独立子目录保留原始文件名（避免微信发送文件气泡显示乱码哈希名）。
 */
class AssetStorageManager(private val context: Context) {

    private val rootDir: File
        get() = File(context.filesDir, "pack_assets").apply { mkdirs() }

    suspend fun importFromUri(uri: Uri, fallbackPrefix: String): ImportedAsset =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val rawName = queryDisplayName(uri)
            val detectedMime = resolver.getType(uri) ?: guessMimeFromName(rawName)
            val safeFileName = sanitizeFileName(rawName, fallbackPrefix, detectedMime)

            val slotDir = File(rootDir, UUID.randomUUID().toString().take(12)).apply { mkdirs() }
            val destFile = File(slotDir, safeFileName)

            resolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: throw IllegalStateException("无法读取所选文件，请重试")

            ImportedAsset(
                localFilePath = destFile.absolutePath,
                displayFileName = safeFileName,
                mimeType = detectedMime
            )
        }

    fun deleteAssetIfExists(localFilePath: String) {
        if (localFilePath.isBlank()) return
        runCatching {
            val file = File(localFilePath)
            val parent = file.parentFile
            if (file.exists()) file.delete()
            if (parent != null && parent != rootDir && parent.listFiles().isNullOrEmpty()) {
                parent.delete()
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                }
        }.getOrNull()
    }

    private fun guessMimeFromName(name: String?): String {
        val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return "application/octet-stream"
    }

    private fun sanitizeFileName(rawName: String?, prefix: String, mimeType: String): String {
        val cleaned = rawName
            ?.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            ?.trim()
            .orEmpty()
        if (cleaned.isNotEmpty()) return cleaned

        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "bin"
        return "${prefix}_${System.currentTimeMillis()}.$ext"
    }
}
