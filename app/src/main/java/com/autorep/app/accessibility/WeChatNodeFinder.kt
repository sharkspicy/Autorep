package com.autorep.app.accessibility

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 针对手机微信 8.0.x View ID 高频混淆 & vivo OriginOS 多窗口特性设计的防混淆节点定位器：
 * 绝不依赖写死的混淆资源 ID，统一通过类名、语义文本、ContentDescription 与屏幕几何区域联合定位。
 */
object WeChatNodeFinder {

    const val WECHAT_PACKAGE = "com.tencent.mm"

    private val IGNORED_TOP_TITLES = setOf(
        "微信", "通讯录", "发现", "我", "返回", "搜索", "更多", "聊天信息", "详情", "+"
    )

    private val SHARE_PICKER_MARKERS = listOf(
        "最近聊天", "选择一个聊天", "创建新聊天", "发送给", "多选"
    )

    /**
     * 判断当前微信界面是否处于单聊/群聊会话页（底部存在输入框，或存在“切换到键盘”语音切换按钮）。
     */
    fun isInChatConversation(root: AccessibilityNodeInfo, screenHeight: Int): Boolean {
        if (isMainTabHome(root, screenHeight)) return false
        if (findChatEditText(root, screenHeight) != null) return true
        if (findSwitchToKeyboardButton(root, screenHeight) != null) return true
        return false
    }

    /**
     * 判断是否处于微信主界面底部四栏页（微信/通讯录/发现/我）。
     */
    fun isMainTabHome(root: AccessibilityNodeInfo, screenHeight: Int): Boolean {
        var bottomTabHits = 0
        val rect = Rect()
        traverse(root) { node ->
            val text = node.text?.toString()?.trim().orEmpty()
            if (text in setOf("微信", "通讯录", "发现", "我")) {
                node.getBoundsInScreen(rect)
                if (rect.top > screenHeight * 0.82) {
                    bottomTabHits++
                }
            }
        }
        return bottomTabHits >= 3
    }

    /**
     * 提取微信聊天窗口顶部标题栏的当前人选昵称/备注名。
     */
    fun detectChatPartnerName(root: AccessibilityNodeInfo, screenHeight: Int): String? {
        if (!isInChatConversation(root, screenHeight)) return null

        val topLimit = (screenHeight * 0.18).toInt()
        val rect = Rect()
        val candidates = mutableListOf<Pair<Int, String>>()

        traverse(root) { node ->
            if (node.className?.toString()?.contains("TextView") == true) {
                val raw = node.text?.toString()?.trim().orEmpty()
                if (raw.isNotEmpty() && raw !in IGNORED_TOP_TITLES) {
                    node.getBoundsInScreen(rect)
                    if (rect.top in 1..topLimit && rect.height() > 10 && rect.width() > 20) {
                        if (!raw.matches(Regex("^\\d{1,2}:\\d{2}$"))) {
                            val cleaned = raw
                                .replace("正在输入...", "")
                                .replace("(正在输入...)", "")
                                .trim()
                            if (cleaned.isNotEmpty()) {
                                candidates.add(rect.top to cleaned)
                            }
                        }
                    }
                }
            }
        }
        return candidates.minByOrNull { it.first }?.second
    }

    /**
     * 查找聊天页底部的文本输入框（限定在屏幕中下部，兼容微信自定义 EditText 子类）。
     */
    fun findChatEditText(root: AccessibilityNodeInfo, screenHeight: Int): AccessibilityNodeInfo? {
        val rect = Rect()
        var bestVisibleMatch: AccessibilityNodeInfo? = null
        var bestVisibleTop = -1
        var fallbackMatch: AccessibilityNodeInfo? = null
        var fallbackTop = -1

        traverse(root) { node ->
            val cls = node.className?.toString().orEmpty()
            val isEdit = node.isEditable ||
                cls == "android.widget.EditText" ||
                cls.contains("EditText", ignoreCase = true)
            if (isEdit) {
                node.getBoundsInScreen(rect)
                if (rect.bottom > screenHeight * 0.35 && rect.width() > 80 && rect.height() > 10) {
                    if (node.isVisibleToUser) {
                        if (rect.top > bestVisibleTop) {
                            bestVisibleTop = rect.top
                            bestVisibleMatch = node
                        }
                    } else if (rect.top > fallbackTop) {
                        fallbackTop = rect.top
                        fallbackMatch = node
                    }
                }
            }
        }
        return bestVisibleMatch ?: fallbackMatch
    }

    /**
     * 生成微信当前窗口树诊断摘要（用于排查特定机型或新版微信控件结构）。
     */
    fun buildTreeDiagnosticSummary(root: AccessibilityNodeInfo?, maxNodes: Int = 28): String {
        if (root == null) return "root=null"
        val sb = StringBuilder()
        var total = 0
        var captured = 0
        val rect = Rect()
        traverse(root) { node ->
            total++
            if (captured < maxNodes) {
                val cls = node.className?.toString()?.substringAfterLast('.') ?: "?"
                val txt = node.text?.toString()?.replace("\n", " ")?.take(16).orEmpty()
                val desc = node.contentDescription?.toString()?.replace("\n", " ")?.take(16).orEmpty()
                val interesting = node.isEditable ||
                    node.isClickable ||
                    cls.contains("Edit", true) ||
                    cls.contains("Button", true) ||
                    txt.isNotEmpty() ||
                    desc.isNotEmpty()
                if (interesting) {
                    node.getBoundsInScreen(rect)
                    sb.append("[$cls|ed=${node.isEditable}|vis=${node.isVisibleToUser}|clk=${node.isClickable}|t='$txt'|d='$desc'|${rect.left},${rect.top}-${rect.right},${rect.bottom}] ")
                    captured++
                }
            }
        }
        return "pkg=${root.packageName}, totalNodes=$total, sample($captured): $sb"
    }

    /**
     * 若微信当前处于“按住 说话”语音输入状态，查找左下角“切换到键盘”按钮。
     */
    fun findSwitchToKeyboardButton(
        root: AccessibilityNodeInfo,
        screenHeight: Int
    ): AccessibilityNodeInfo? {
        val rect = Rect()
        var target: AccessibilityNodeInfo? = null
        traverse(root) { node ->
            if (target != null) return@traverse
            val desc = node.contentDescription?.toString().orEmpty()
            if (desc.contains("切换到键盘") || desc.contains("切换键盘")) {
                node.getBoundsInScreen(rect)
                if (rect.top > screenHeight * 0.45) {
                    target = findClickableAncestor(node) ?: node
                }
            }
        }
        return target
    }

    /**
     * 查找聊天页右下角的“发送”按钮（严格限定屏幕中下部且偏右侧，防止误点聊天记录里的“发送”二字）。
     */
    fun findChatSendButton(
        root: AccessibilityNodeInfo,
        screenWidth: Int,
        screenHeight: Int
    ): AccessibilityNodeInfo? {
        val rect = Rect()
        val matches = root.findAccessibilityNodeInfosByText("发送").orEmpty()
        for (node in matches) {
            if (!node.isVisibleToUser) continue
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (text == "发送" || desc == "发送") {
                node.getBoundsInScreen(rect)
                if (rect.top > screenHeight * 0.35 && rect.left > screenWidth * 0.55) {
                    findClickableAncestor(node)?.let { return it }
                    if (node.isClickable && node.isEnabled) return node
                }
            }
        }
        return null
    }

    /**
     * 查找分享确认弹窗上的“发送”按钮（兼容 "发送" 或 "发送(1)"）。
     */
    fun findDialogSendButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val matches = root.findAccessibilityNodeInfosByText("发送").orEmpty()
        for (node in matches) {
            if (!node.isVisibleToUser) continue
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (text == "发送" || text.startsWith("发送(") || desc == "发送") {
                findClickableAncestor(node)?.let { return it }
                if (node.isClickable && node.isEnabled) return node
            }
        }
        return null
    }

    fun isInShareContactPicker(root: AccessibilityNodeInfo): Boolean {
        for (marker in SHARE_PICKER_MARKERS) {
            val list = root.findAccessibilityNodeInfosByText(marker)
            if (!list.isNullOrEmpty() && list.any { it.isVisibleToUser }) {
                return true
            }
        }
        return false
    }

    fun isShareConfirmDialogVisible(root: AccessibilityNodeInfo): Boolean {
        val hasCancel = root.findAccessibilityNodeInfosByText("取消")
            ?.any { it.isVisibleToUser && it.text?.toString()?.trim() == "取消" } == true
        val sendBtn = findDialogSendButton(root)
        return hasCancel && sendBtn != null
    }

    fun findStayInWeChatButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val list = root.findAccessibilityNodeInfosByText("留在微信").orEmpty()
        for (node in list) {
            if (node.isVisibleToUser) {
                findClickableAncestor(node)?.let { return it }
            }
        }
        return null
    }

    fun findContactRowInPicker(
        root: AccessibilityNodeInfo,
        partnerName: String,
        screenHeight: Int
    ): AccessibilityNodeInfo? {
        val targetName = partnerName.trim()
        if (targetName.isEmpty()) return null

        val rect = Rect()
        val matches = root.findAccessibilityNodeInfosByText(targetName).orEmpty()
        for (node in matches) {
            if (!node.isVisibleToUser) continue
            val nodeText = node.text?.toString()?.trim().orEmpty()
            if (nodeText == targetName) {
                node.getBoundsInScreen(rect)
                if (rect.top > screenHeight * 0.12) {
                    findClickableAncestor(node)?.let { return it }
                }
            }
        }
        return null
    }

    fun setEditTextContent(editNode: AccessibilityNodeInfo, text: String): Boolean {
        editNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun findClickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var current = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable && current.isEnabled) {
                return current
            }
            current = current.parent
            depth++
        }
        return null
    }

    private fun traverse(
        node: AccessibilityNodeInfo?,
        visitor: (AccessibilityNodeInfo) -> Unit
    ) {
        if (node == null) return
        visitor(node)
        val count = node.childCount
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull()
            if (child != null) {
                traverse(child, visitor)
            }
        }
    }
}
