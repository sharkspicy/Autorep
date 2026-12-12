package com.autorep.app.accessibility

import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 针对手机微信 8.0.x View ID 高频混淆特性设计的防混淆节点定位器：
 * 绝不依赖写死的混淆资源 ID，统一通过类名、语义文本、ContentDescription 与屏幕区域几何特征定位。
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
                if (rect.top > screenHeight * 0.85) {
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

        val topLimit = (screenHeight * 0.16).toInt()
        val rect = Rect()
        val candidates = mutableListOf<Pair<Int, String>>()

        traverse(root) { node ->
            if (node.className?.toString()?.contains("TextView") == true) {
                val raw = node.text?.toString()?.trim().orEmpty()
                if (raw.isNotEmpty() && raw !in IGNORED_TOP_TITLES) {
                    node.getBoundsInScreen(rect)
                    if (rect.top in 1..topLimit && rect.height() > 10 && rect.width() > 20) {
                        // 过滤状态栏时间格式如 12:08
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
     * 查找聊天页底部的文本输入框（限定在屏幕中下部，防止误命中顶部搜索框）。
     */
    fun findChatEditText(root: AccessibilityNodeInfo, screenHeight: Int): AccessibilityNodeInfo? {
        val rect = Rect()
        var bestMatch: AccessibilityNodeInfo? = null
        var bestTop = -1

        traverse(root) { node ->
            val isEdit = node.isEditable || node.className?.toString() == "android.widget.EditText"
            if (isEdit && node.isVisibleToUser) {
                node.getBoundsInScreen(rect)
                if (rect.bottom > screenHeight * 0.42) {
                    if (rect.top > bestTop) {
                        bestTop = rect.top
                        bestMatch = node
                    }
                }
            }
        }
        return bestMatch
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
     * 查找可点击的“发送”按钮（兼容聊天输入框右侧发送按钮及分享确认弹窗右下角发送按钮）。
     */
    fun findSendButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val matches = root.findAccessibilityNodeInfosByText("发送").orEmpty()
        for (node in matches) {
            if (!node.isVisibleToUser) continue
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            // 兼容 "发送" 或 "发送(1)"
            if (text == "发送" || text.startsWith("发送(") || desc == "发送") {
                findClickableAncestor(node)?.let { return it }
            }
        }
        return null
    }

    /**
     * 判断当前是否已进入微信“发送给 / 最近聊天”分享选择界面。
     */
    fun isInShareContactPicker(root: AccessibilityNodeInfo): Boolean {
        for (marker in SHARE_PICKER_MARKERS) {
            val list = root.findAccessibilityNodeInfosByText(marker)
            if (!list.isNullOrEmpty() && list.any { it.isVisibleToUser }) {
                return true
            }
        }
        return false
    }

    /**
     * 判断当前是否弹出了分享确认弹窗（包含“取消”和“发送”两个按钮）。
     */
    fun isShareConfirmDialogVisible(root: AccessibilityNodeInfo): Boolean {
        val hasCancel = root.findAccessibilityNodeInfosByText("取消")
            ?.any { it.isVisibleToUser && it.text?.toString()?.trim() == "取消" } == true
        val sendBtn = findSendButton(root)
        return hasCancel && sendBtn != null
    }

    /**
     * 查找分享完成后的“留在微信”按钮（防止跳回第三方 App 中断后续连发）。
     */
    fun findStayInWeChatButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val list = root.findAccessibilityNodeInfosByText("留在微信").orEmpty()
        for (node in list) {
            if (node.isVisibleToUser) {
                findClickableAncestor(node)?.let { return it }
            }
        }
        return null
    }

    /**
     * 在微信“最近聊天”分享页精准匹配目标候选人昵称/备注并找到其可点击父容器。
     * 为确保零误发，仅允许精确匹配，绝不盲目点击列表第一项。
     */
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
                // 排除顶部标题栏区域，只匹配列表区条目
                if (rect.top > screenHeight * 0.12) {
                    findClickableAncestor(node)?.let { return it }
                }
            }
        }
        return null
    }

    fun setEditTextContent(editNode: AccessibilityNodeInfo, text: String): Boolean {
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
