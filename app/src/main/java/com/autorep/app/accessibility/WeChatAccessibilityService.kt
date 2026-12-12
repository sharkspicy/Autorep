package com.autorep.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.autorep.app.AutorepApplication
import com.autorep.app.engine.DebugLogStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 微信无障碍核心服务：
 * 1. 通过 windows + rootInActiveWindow 双通道获取微信窗口树（解决 vivo OriginOS 多窗口/悬浮窗抢焦点问题）
 * 2. 实时识别当前微信聊天窗口的人选昵称
 * 3. 在用户主动触发破冰包或自动计划后，执行文本填入/点击发送与文件分享确认闭环
 */
class WeChatAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isRunningFlow.value = true
        DebugLogStore.log("无障碍", "微信快捷发送服务已连接就绪")
        (applicationContext as? AutorepApplication)?.overlayController?.syncVisibility()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg == packageName) return
        if (isInputMethodPackage(pkg)) return

        val inWeChat = pkg == WeChatNodeFinder.WECHAT_PACKAGE || getWeChatRootWindow() != null
        if (_isWeChatForeground.value != inWeChat) {
            _isWeChatForeground.value = inWeChat
            DebugLogStore.log("前台感知", if (inWeChat) "检测到微信进入前台" else "微信已切出后台 (当前:$pkg)")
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
        DebugLogStore.log("无障碍", "无障碍服务被系统中断", isError = true)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        _isRunningFlow.value = false
        _isWeChatForeground.value = false
        _currentPartnerName.value = null
        DebugLogStore.log("无障碍", "无障碍服务已断开")
        (applicationContext as? AutorepApplication)?.overlayController?.syncVisibility()
        super.onDestroy()
    }

    private fun getAllWeChatRoots(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        val active = rootInActiveWindow
        if (active != null && active.packageName?.toString() == WeChatNodeFinder.WECHAT_PACKAGE) {
            result.add(active)
        }
        val windowList = runCatching { windows }.getOrNull().orEmpty()
        windowList
            .sortedByDescending { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .forEach { win ->
                val root = runCatching { win.root }.getOrNull()
                if (root != null &&
                    root.packageName?.toString() == WeChatNodeFinder.WECHAT_PACKAGE &&
                    result.none { it == root }
                ) {
                    result.add(root)
                }
            }
        return result
    }

    private fun getWeChatRootWindow(): AccessibilityNodeInfo? {
        val roots = getAllWeChatRoots()
        return roots.maxByOrNull { it.childCount } ?: roots.firstOrNull()
    }

    fun refreshCurrentPartnerSnapshot(): String? {
        val screenHeight = resources.displayMetrics.heightPixels
        for (root in getAllWeChatRoots()) {
            val detected = WeChatNodeFinder.detectChatPartnerName(root, screenHeight)
            if (!detected.isNullOrBlank()) {
                if (detected != _currentPartnerName.value) {
                    _currentPartnerName.value = detected
                    DebugLogStore.log("人选识别", "锁定当前微信聊天对象：$detected")
                }
                return detected
            }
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
        val dm = resources.displayMetrics
        val screenWidth = dm.widthPixels
        val screenHeight = dm.heightPixels

        var root = waitForWeChatRoot(isCancelled)
            ?: throw IllegalStateException("未检测到微信窗口，请先切回候选人微信聊天页")

        // 若当前处于语音“按住说话”模式，自动点击左下角切换回键盘输入
        WeChatNodeFinder.findSwitchToKeyboardButton(root, screenHeight)?.let { switchBtn ->
            DebugLogStore.log("文本发送", "检测到语音模式，自动切换回文字键盘")
            switchBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(420)
            root = getWeChatRootWindow() ?: root
        }

        val editNode = pollNode(timeoutMs = 1600L, isCancelled = isCancelled) { r ->
            WeChatNodeFinder.findChatEditText(r, screenHeight)
        }
        if (editNode == null) {
            val allRoots = getAllWeChatRoots()
            val maxChildren = allRoots.maxOfOrNull { it.childCount } ?: 0
            if (allRoots.isNotEmpty() && maxChildren == 0) {
                // 微信 8.0.52+ / Android 15-16 屏蔽第三方无障碍节点树，自动切换剪贴板+手势降级发送
                WeChatGestureFallback.sendTextViaGestureFallback(
                    service = this,
                    text = text,
                    autoClickSend = autoClickSend,
                    isCancelled = isCancelled
                ).getOrThrow()
                return@runCatching
            }

            val activePkg = rootInActiveWindow?.packageName?.toString()
            val winDump = runCatching { windows }.getOrNull().orEmpty().joinToString(" | ") { w ->
                val r = runCatching { w.root }.getOrNull()
                "type=${w.type},pkg=${r?.packageName},ch=${r?.childCount}"
            }
            DebugLogStore.log(
                "节点诊断",
                "activePkg=$activePkg, wechatRoots=${allRoots.size}, windows=[$winDump]",
                isError = true
            )
            DebugLogStore.log(
                "节点树",
                WeChatNodeFinder.buildTreeDiagnosticSummary(allRoots.maxByOrNull { it.childCount }),
                isError = true
            )
            throw IllegalStateException("未找到微信聊天输入框，已记录窗口诊断日志，请到「计划与诊断」查看")
        }

        var filled = WeChatNodeFinder.setEditTextContent(editNode, text)
        DebugLogStore.log("文本发送", "ACTION_SET_TEXT 结果=$filled，字符数=${text.length}")
        if (!filled) {
            filled = pasteViaClipboardFallback(editNode, text)
            DebugLogStore.log("文本发送", "剪贴板粘贴兜底结果=$filled")
        }

        if (!filled) {
            throw IllegalStateException("写入破冰话术失败，请检查无障碍权限状态")
        }

        if (!autoClickSend || isCancelled()) return@runCatching

        delay(450)
        var sendBtn = pollNode(timeoutMs = 1800L, isCancelled = isCancelled) { r ->
            WeChatNodeFinder.findChatSendButton(r, screenWidth, screenHeight)
        }
        // 部分微信版本 ACTION_SET_TEXT 不触发发送按钮显现，尝试用剪贴板粘贴再唤醒一次
        if (sendBtn == null && !isCancelled()) {
            DebugLogStore.log("文本发送", "未检测到发送按钮，尝试剪贴板粘贴二次触发")
            val freshEdit = getWeChatRootWindow()?.let { WeChatNodeFinder.findChatEditText(it, screenHeight) }
            if (freshEdit != null) {
                WeChatNodeFinder.setEditTextContent(freshEdit, "")
                delay(120)
                pasteViaClipboardFallback(freshEdit, text)
                delay(400)
                sendBtn = pollNode(timeoutMs = 1800L, isCancelled = isCancelled) { r ->
                    WeChatNodeFinder.findChatSendButton(r, screenWidth, screenHeight)
                }
            }
        }

        val finalSendBtn = sendBtn ?: run {
            DebugLogStore.log(
                "发送按钮诊断",
                WeChatNodeFinder.buildTreeDiagnosticSummary(getWeChatRootWindow()),
                isError = true
            )
            throw IllegalStateException("话术已填入输入框，但未找到右下角“发送”按钮，请手动点击发送")
        }

        val clicked = finalSendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        DebugLogStore.log("文本发送", "点击发送按钮结果=$clicked", isError = !clicked)
        if (!clicked) {
            throw IllegalStateException("找到发送按钮但点击被系统拦截，请手动点发送")
        }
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

        DebugLogStore.log("附件分享", "拉起微信 ShareImgUI，目标人选=[$partner]")
        ShareIntentSender.launchWeChatShare(
            context = this,
            localFilePath = localFilePath,
            mimeType = mimeType,
            isImage = isImage
        ).getOrThrow()

        val maxChildren = getAllWeChatRoots().maxOfOrNull { it.childCount } ?: 0
        if (!autoClickSend || partner.isEmpty() || maxChildren == 0) {
            DebugLogStore.log("附件分享", "已拉起微信分享页，等待人工点选人选确认（maxCh=$maxChildren, partner=$partner）")
            return@runCatching
        }

        // 1. 等待微信“最近聊天 / 选择一个聊天”列表出现并精准点击目标人选
        val contactRow = pollNode(timeoutMs = 6000L, isCancelled = isCancelled) { r ->
            if (WeChatNodeFinder.isInShareContactPicker(r)) {
                WeChatNodeFinder.findContactRowInPicker(r, partner, screenHeight)
            } else {
                null
            }
        } ?: throw IllegalStateException("已在微信拉起文件分享，未在最近聊天中精确匹配到「$partner」，请手动点选确认")

        if (isCancelled()) return@runCatching
        contactRow.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        DebugLogStore.log("附件分享", "已点选聊天对象「$partner」")

        // 2. 等待分享确认弹窗（“取消” + “发送”）并点击“发送”
        delay(450)
        val confirmSendBtn = pollNode(timeoutMs = 3800L, isCancelled = isCancelled) { r ->
            if (WeChatNodeFinder.isShareConfirmDialogVisible(r)) {
                WeChatNodeFinder.findDialogSendButton(r)
            } else {
                null
            }
        } ?: throw IllegalStateException("已选中「$partner」，请手动点击弹窗“发送”确认")

        if (isCancelled()) return@runCatching
        confirmSendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        DebugLogStore.log("附件分享", "已点击分享弹窗发送按钮")

        // 3. 部分微信版本分享后会弹出“已发送 / 留在微信”，自动点击“留在微信”回到聊天窗口
        delay(550)
        val stayBtn = pollNode(timeoutMs = 1500L, isCancelled = isCancelled) { r ->
            WeChatNodeFinder.findStayInWeChatButton(r)
        }
        stayBtn?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private suspend fun waitForWeChatRoot(
        isCancelled: () -> Boolean
    ): AccessibilityNodeInfo? {
        val deadline = System.currentTimeMillis() + 2500L
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            getWeChatRootWindow()?.let { return it }
            delay(150L)
        }
        return null
    }

    private suspend fun <T> pollNode(
        timeoutMs: Long,
        intervalMs: Long = 200L,
        isCancelled: () -> Boolean,
        finder: (AccessibilityNodeInfo) -> T?
    ): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            val roots = getAllWeChatRoots()
            for (root in roots) {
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
            editNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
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
            lower.contains("wetype") ||
            lower.contains("vivo.ai")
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
            val pkg = context.packageName
            val clsFull = WeChatAccessibilityService::class.java.canonicalName ?: return false
            val clsShort = clsFull.removePrefix(pkg)
            val expectedFull = "$pkg/$clsFull"
            val expectedShort = "$pkg/$clsShort"
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            return enabledServices.split(':').any {
                it.equals(expectedFull, ignoreCase = true) ||
                    it.equals(expectedShort, ignoreCase = true)
            }
        }
    }
}
