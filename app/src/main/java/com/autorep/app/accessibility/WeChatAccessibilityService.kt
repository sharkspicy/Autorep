package com.autorep.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.autorep.app.AutorepApplication
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 微信无障碍核心服务：
 * 1. 感知前台应用是否为微信（驱动贴边悬浮球自动显隐）
 * 2. 实时识别当前微信聊天窗口的人选昵称
 * 3. 在用户主动点击悬浮面板后，执行文本填入/点击发送与文件分享确认闭环
 */
class WeChatAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isRunningFlow.value = true
        (applicationContext as? AutorepApplication)?.overlayController?.syncVisibility()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        // 忽略本应用自身悬浮窗事件，防止把微信前台状态误判为切走
        if (pkg == packageName) return
        // 忽略输入法软键盘弹出事件
        if (isInputMethodPackage(pkg)) return

        val inWeChat = pkg == WeChatNodeFinder.WECHAT_PACKAGE
        if (_isWeChatForeground.value != inWeChat) {
            _isWeChatForeground.value = inWeChat
            if (!inWeChat) {
                _currentPartnerName.value = null
            }
            (applicationContext as? AutorepApplication)?.overlayController?.syncVisibility()
        }

        if (inWeChat) {
            refreshCurrentPartnerSnapshot()
        }
    }

    override fun onInterrupt() {
        // 系统中断回调
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _isRunningFlow.value = false
        _isWeChatForeground.value = false
        _currentPartnerName.value = null
        (applicationContext as? AutorepApplication)?.overlayController?.syncVisibility()
        super.onDestroy()
    }

    fun refreshCurrentPartnerSnapshot(): String? {
        val root = rootInActiveWindow ?: return _currentPartnerName.value
        if (root.packageName?.toString() != WeChatNodeFinder.WECHAT_PACKAGE) {
            return _currentPartnerName.value
        }
        val screenHeight = resources.displayMetrics.heightPixels
        val detected = WeChatNodeFinder.detectChatPartnerName(root, screenHeight)
        if (!detected.isNullOrBlank()) {
            _currentPartnerName.value = detected
        }
        return _currentPartnerName.value
    }

    /**
     * 向当前打开的微信聊天框发送一条文本。
     */
    suspend fun sendTextStep(
        text: String,
        autoClickSend: Boolean,
        isCancelled: () -> Boolean
    ): Result<Unit> = runCatching {
        if (isCancelled()) return@runCatching
        val screenHeight = resources.displayMetrics.heightPixels

        var root = waitForWeChatRoot(isCancelled)
            ?: throw IllegalStateException("未检测到微信窗口，请先切回候选人微信聊天页")

        // 若当前处于语音“按住说话”模式，自动点击左下角切换回键盘输入
        WeChatNodeFinder.findSwitchToKeyboardButton(root, screenHeight)?.let { switchBtn ->
            switchBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(380)
            root = rootInActiveWindow ?: root
        }

        val editNode = pollNode(timeoutMs = 2500L, isCancelled = isCancelled) { r ->
            WeChatNodeFinder.findChatEditText(r, screenHeight)
        } ?: throw IllegalStateException("未找到微信聊天输入框，请确认已打开与人选的聊天窗口")

        val filled = WeChatNodeFinder.setEditTextContent(editNode, text) ||
            pasteViaClipboardFallback(editNode, text)

        if (!filled) {
            throw IllegalStateException("写入破冰话术失败，请检查无障碍权限状态")
        }

        if (!autoClickSend || isCancelled()) return@runCatching

        delay(420)
        val sendBtn = pollNode(timeoutMs = 2200L, isCancelled = isCancelled) { r ->
            WeChatNodeFinder.findSendButton(r)
        } ?: throw IllegalStateException("话术已填入输入框，但未找到“发送”按钮，请手动点击发送")

        sendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /**
     * 通过 FileProvider + Intent.ACTION_SEND 发送图片或文档附件，
     * 并在“最近聊天”精准匹配目标人选完成确认。
     */
    suspend fun sendMediaStep(
        localFilePath: String,
        mimeType: String,
        isImage: Boolean,
        targetPartnerName: String?,
        autoClickSend: Boolean,
        isCancelled: () -> Boolean
    ): Result<Unit> = runCatching {
        if (isCancelled()) return@runCatching
        val screenHeight = resources.displayMetrics.heightPixels
        val partner = targetPartnerName?.trim().orEmpty()

        ShareIntentSender.launchWeChatShare(
            context = this,
            localFilePath = localFilePath,
            mimeType = mimeType,
            isImage = isImage
        ).getOrThrow()

        // 若处于“安全确认模式”或未能提前读取到聊天对象名称，停在微信选择页交由 HR 手点确认，杜绝误发
        if (!autoClickSend || partner.isEmpty()) {
            return@runCatching
        }

        // 1. 等待微信“最近聊天 / 选择一个聊天”列表出现并精准点击目标人选
        val contactRow = pollNode(timeoutMs = 5500L, isCancelled = isCancelled) { r ->
            if (WeChatNodeFinder.isInShareContactPicker(r)) {
                WeChatNodeFinder.findContactRowInPicker(r, partner, screenHeight)
            } else {
                null
            }
        } ?: throw IllegalStateException("已在微信拉起文件分享，未在最近聊天中精确匹配到「$partner」，请手动点选确认")

        if (isCancelled()) return@runCatching
        contactRow.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        // 2. 等待分享确认弹窗（“取消” + “发送”）并点击“发送”
        delay(420)
        val confirmSendBtn = pollNode(timeoutMs = 3500L, isCancelled = isCancelled) { r ->
            if (WeChatNodeFinder.isShareConfirmDialogVisible(r)) {
                WeChatNodeFinder.findSendButton(r)
            } else {
                null
            }
        } ?: throw IllegalStateException("已选中「$partner」，请手动点击弹窗“发送”确认")

        if (isCancelled()) return@runCatching
        confirmSendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        // 3. 部分微信版本分享后会弹出“已发送 / 留在微信”，自动点击“留在微信”回到聊天窗口
        delay(550)
        val stayBtn = pollNode(timeoutMs = 1400L, isCancelled = isCancelled) { r ->
            WeChatNodeFinder.findStayInWeChatButton(r)
        }
        stayBtn?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private suspend fun waitForWeChatRoot(
        isCancelled: () -> Boolean
    ): AccessibilityNodeInfo? {
        return pollNode(timeoutMs = 2000L, isCancelled = isCancelled) { root ->
            root.takeIf { it.packageName?.toString() == WeChatNodeFinder.WECHAT_PACKAGE }
        }
    }

    private suspend fun <T> pollNode(
        timeoutMs: Long,
        intervalMs: Long = 220L,
        isCancelled: () -> Boolean,
        finder: (AccessibilityNodeInfo) -> T?
    ): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            val root = rootInActiveWindow
            if (root != null && root.packageName?.toString() == WeChatNodeFinder.WECHAT_PACKAGE) {
                val found = finder(root)
                if (found != null) return found
            }
            delay(intervalMs)
        }
        return null
    }

    private fun pasteViaClipboardFallback(editNode: AccessibilityNodeInfo, text: String): Boolean {
        return runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("autorep_msg", text))
            editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            editNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
    }

    private fun isInputMethodPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower.contains("inputmethod") ||
            lower.contains("ime") ||
            lower.contains("keyboard") ||
            lower.contains("sogou") ||
            lower.contains("iflytek") ||
            lower.contains("baidu.input") ||
            lower.contains("wetype")
    }

    companion object {
        @Volatile
        var instance: WeChatAccessibilityService? = null
            private set

        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

        private val _isWeChatForeground = MutableStateFlow(false)
        val isWeChatForeground: StateFlow<Boolean> = _isWeChatForeground.asStateFlow()

        private val _currentPartnerName = MutableStateFlow<String?>(null)
        val currentPartnerName: StateFlow<String?> = _currentPartnerName.asStateFlow()

        fun isAccessibilitySettingsEnabled(context: Context): Boolean {
            if (instance != null) return true
            val expected = "${context.packageName}/${WeChatAccessibilityService::class.java.canonicalName}"
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
