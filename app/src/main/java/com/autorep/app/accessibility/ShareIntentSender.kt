package com.autorep.app.accessibility

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * 通过 FileProvider + Intent.ACTION_SEND 将本地图片或 PDF/Office 文档直接投递至微信“发送给朋友”界面，
 * 绕开不同品牌手机系统相册与文件管理器千差万别的 UI 结构。
 */
object ShareIntentSender {

    private const val WECHAT_PACKAGE = "com.tencent.mm"
    private const val WECHAT_SHARE_CHAT_UI = "com.tencent.mm.ui.tools.ShareImgUI"

    fun launchWeChatShare(
        context: Context,
        localFilePath: String,
        mimeType: String,
        isImage: Boolean
    ): Result<Unit> = runCatching {
        val file = File(localFilePath)
        if (!file.exists() || !file.canRead()) {
            throw IllegalStateException("找不到本地素材文件：${file.name}，请重新导入")
        }

        val authority = "${context.packageName}.fileprovider"
        val contentUri = FileProvider.getUriForFile(context, authority, file)
        val resolvedMime = when {
            isImage -> if (mimeType.startsWith("image/")) mimeType else "image/*"
            mimeType.isNotBlank() -> mimeType
            else -> "*/*"
        }

        val directIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            component = ComponentName(WECHAT_PACKAGE, WECHAT_SHARE_CHAT_UI)
            putExtra(Intent.EXTRA_STREAM, contentUri)
            clipData = ClipData.newRawUri(file.name, contentUri)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }

        val pm = context.packageManager
        if (directIntent.resolveActivity(pm) != null) {
            context.startActivity(directIntent)
            return@runCatching
        }

        // 兜底：若微信未来变更了 ShareImgUI 类名，回退到包名级 ACTION_SEND
        val fallbackIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            setPackage(WECHAT_PACKAGE)
            putExtra(Intent.EXTRA_STREAM, contentUri)
            clipData = ClipData.newRawUri(file.name, contentUri)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        if (fallbackIntent.resolveActivity(pm) == null) {
            throw IllegalStateException("未检测到手机个人微信，请确认微信已安装")
        }
        context.startActivity(fallbackIntent)
    }
}
