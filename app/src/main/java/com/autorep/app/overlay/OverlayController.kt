package com.autorep.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.autorep.app.accessibility.WeChatAccessibilityService
import com.autorep.app.ai.AiPolisherClient
import com.autorep.app.ai.CandidateContext
import com.autorep.app.ai.TemplateEngine
import com.autorep.app.data.PackRepository
import com.autorep.app.data.PackWithSteps
import com.autorep.app.data.SecureSettingsRepository
import com.autorep.app.data.StepType
import com.autorep.app.engine.DebugLogStore
import com.autorep.app.engine.IcebreakerSendEngine
import com.autorep.app.engine.SendEngineState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 微信界面上方的系统级悬浮交互控制器（针对 vivo OriginOS 专项优化）：
 * - 内置 WindowManager 级状态提示条，不依赖系统后台 Toast（OriginOS 不会拦截）
 * - 收起态：贴边磁吸胶囊球；预约倒计时显示「⏱ 5s 取消」，发送中变为红色「⏹ 停止 x/n」
 * - 展开态：支持选破冰包、填称呼/目标岗位/亮点、一键「AI 按岗位润色」、自动计划延时选择、整包/单步发送
 */
class OverlayController(
    private val appContext: Context,
    private val packRepository: PackRepository,
    private val settingsRepository: SecureSettingsRepository,
    private val sendEngine: IcebreakerSendEngine,
    private val aiPolisherClient: AiPolisherClient
) {
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var rootContainer: LinearLayout? = null
    private var collapsedPillView: TextView? = null
    private var statusBannerView: TextView? = null
    private var expandedCardView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var isAdded = false
    private var isExpanded = false

    private var cachedPacks: List<PackWithSteps> = emptyList()
    private var selectedPackId: Long? = null
    private var candidateGreeting: String = ""
    private var candidateRole: String = ""
    private var candidateHighlight: String = ""
    private var selectedScheduleSeconds: Int = 0
    private var aiPolishedOverride: String? = null
    private var aiPolishJob: Job? = null
    private var bannerHideJob: Job? = null

    // 展开面板动态刷新控件引用
    private var partnerStatusLabel: TextView? = null
    private var packChipsContainer: LinearLayout? = null
    private var roleInputRef: EditText? = null
    private var firstMsgPreviewEdit: EditText? = null
    private var aiStatusLabel: TextView? = null
    private var stepsSummaryContainer: LinearLayout? = null
    private var scheduleChipsContainer: LinearLayout? = null
    private var sendAllButton: TextView? = null

    init {
        scope.launch {
            packRepository.packsFlow.collectLatest { packs ->
                cachedPacks = packs
                if (selectedPackId == null || packs.none { it.pack.id == selectedPackId }) {
                    val first = packs.firstOrNull()
                    selectedPackId = first?.pack?.id
                    if (candidateRole.isBlank() && first != null) {
                        candidateRole = first.pack.defaultRole
                    }
                }
                if (isExpanded) refreshExpandedContent()
            }
        }
        scope.launch {
            settingsRepository.settingsFlow.collectLatest {
                syncVisibility()
                if (isExpanded) refreshExpandedContent()
            }
        }
        scope.launch {
            sendEngine.state.collectLatest { state ->
                updatePillForEngineState(state)
                syncVisibility()
                when (state) {
                    is SendEngineState.Completed -> showOverlayBanner("✅ ${state.summary}", isError = false)
                    is SendEngineState.Error -> showOverlayBanner("⚠️ ${state.message}", isError = true, durationMs = 4500L)
                    is SendEngineState.Aborted -> showOverlayBanner("⏹ ${state.reason}", isError = false)
                    else -> Unit
                }
            }
        }
        scope.launch {
            WeChatAccessibilityService.currentPartnerName.collectLatest { partner ->
                partnerStatusLabel?.text = if (partner.isNullOrBlank()) {
                    "当前会话：请进入人选微信聊天窗口"
                } else {
                    "当前人选：$partner"
                }
            }
        }
    }

    fun syncVisibility() {
        if (!Settings.canDrawOverlays(appContext)) {
            removeOverlayWindow()
            return
        }

        val settings = settingsRepository.current
        val shouldShow = WeChatAccessibilityService.isWeChatForeground.value ||
            sendEngine.isRunning ||
            settings.alwaysShowOverlay

        if (shouldShow) {
            ensureOverlayAdded()
        } else {
            collapseIfExpanded()
            removeOverlayWindow()
        }
    }

    fun showPreviewPanelFromApp() {
        if (!Settings.canDrawOverlays(appContext)) return
        settingsRepository.update { it.copy(alwaysShowOverlay = true) }
        ensureOverlayAdded()
        expandPanel()
    }

    private fun showOverlayBanner(message: String, isError: Boolean, durationMs: Long = 2800L) {
        val banner = statusBannerView ?: return
        bannerHideJob?.cancel()
        banner.text = message
        banner.background = roundedBg(
            fillColor = if (isError) "#B91C1C" else "#065F46",
            cornerDp = 10,
            strokeColor = "#FFFFFF",
            strokeWidthDp = 1
        )
        banner.visibility = View.VISIBLE
        bannerHideJob = scope.launch {
            delay(durationMs)
            statusBannerView?.visibility = View.GONE
        }
    }

    private fun ensureOverlayAdded() {
        if (isAdded && rootContainer != null) return

        val metrics = appContext.resources.displayMetrics
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (metrics.widthPixels - dp(88)).coerceAtLeast(0)
            y = (metrics.heightPixels * 0.34f).toInt()
        }

        val container = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
        }

        val pill = buildCollapsedPill()
        val banner = TextView(appContext).apply {
            visibility = View.GONE
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            maxWidth = dp(240)
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            setOnClickListener { visibility = View.GONE }
        }
        val card = buildExpandedCard()
        card.visibility = View.GONE

        container.addView(pill)
        container.addView(banner)
        container.addView(card)

        runCatching {
            windowManager.addView(container, params)
            rootContainer = container
            collapsedPillView = pill
            statusBannerView = banner
            expandedCardView = card
            layoutParams = params
            isAdded = true
            isExpanded = false
            updatePillForEngineState(sendEngine.state.value)
        }.onFailure { err ->
            DebugLogStore.log("悬浮窗", "添加悬浮窗失败: ${err.message}", isError = true)
        }
    }

    private fun removeOverlayWindow() {
        if (!isAdded) return
        bannerHideJob?.cancel()
        runCatching {
            rootContainer?.let { windowManager.removeViewImmediate(it) }
        }
        rootContainer = null
        collapsedPillView = null
        statusBannerView = null
        expandedCardView = null
        isAdded = false
        isExpanded = false
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildCollapsedPill(): TextView {
        val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startWinX = 0
        var startWinY = 0
        var dragging = false

        return TextView(appContext).apply {
            text = "⚡ 破冰"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            elevation = dp(6).toFloat()
            background = roundedBg("#07C160", cornerDp = 22, strokeColor = "#FFFFFF", strokeWidthDp = 1)

            setOnTouchListener { _, event ->
                val lp = this@OverlayController.layoutParams ?: return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startWinX = lp.x
                        startWinY = lp.y
                        dragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            dragging = true
                        }
                        if (dragging) {
                            val dm = appContext.resources.displayMetrics
                            lp.x = (startWinX + dx.toInt()).coerceIn(0, dm.widthPixels - width)
                            lp.y = (startWinY + dy.toInt()).coerceIn(dp(36), dm.heightPixels - dp(90))
                            updateWindowLayoutSafe()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (dragging) {
                            snapToNearestEdge()
                        } else {
                            onPillClicked()
                        }
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun onPillClicked() {
        if (sendEngine.isRunning) {
            sendEngine.cancelCurrentRun()
            return
        }
        WeChatAccessibilityService.instance?.refreshCurrentPartnerSnapshot()
        expandPanel()
    }

    private fun snapToNearestEdge() {
        val lp = layoutParams ?: return
        val pill = collapsedPillView ?: return
        val screenW = appContext.resources.displayMetrics.widthPixels
        val centerX = lp.x + pill.width / 2
        lp.x = if (centerX < screenW / 2) 0 else (screenW - pill.width).coerceAtLeast(0)
        updateWindowLayoutSafe()
    }

    private fun expandPanel() {
        if (!isAdded || isExpanded) return
        val lp = layoutParams ?: return
        val dm = appContext.resources.displayMetrics

        isExpanded = true
        collapsedPillView?.visibility = View.GONE
        statusBannerView?.visibility = View.GONE
        expandedCardView?.visibility = View.VISIBLE

        lp.width = (dm.widthPixels * 0.90f).toInt().coerceAtMost(dp(360))
        lp.x = ((dm.widthPixels - lp.width) / 2).coerceAtLeast(dp(12))
        lp.y = (dm.heightPixels * 0.10f).toInt()
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN

        refreshExpandedContent()
        updateWindowLayoutSafe()
    }

    private fun collapseIfExpanded() {
        if (!isAdded || !isExpanded) return
        val lp = layoutParams ?: return
        val dm = appContext.resources.displayMetrics

        aiPolishJob?.cancel()
        isExpanded = false
        expandedCardView?.visibility = View.GONE
        collapsedPillView?.visibility = View.VISIBLE

        lp.width = WindowManager.LayoutParams.WRAP_CONTENT
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        lp.x = (dm.widthPixels - dp(92)).coerceAtLeast(0)
        updateWindowLayoutSafe()
    }

    private fun updatePillForEngineState(state: SendEngineState) {
        val pill = collapsedPillView ?: return
        when (state) {
            is SendEngineState.Scheduled -> {
                pill.text = "⏱ ${state.remainingSeconds}s 取消"
                pill.background = roundedBg("#D97706", cornerDp = 22, strokeColor = "#FFFFFF", strokeWidthDp = 2)
            }
            is SendEngineState.Running -> {
                pill.text = "⏹ 停止 ${state.currentIndex}/${state.totalSteps}"
                pill.background = roundedBg("#E53935", cornerDp = 22, strokeColor = "#FFFFFF", strokeWidthDp = 2)
            }
            else -> {
                pill.text = "⚡ 破冰"
                pill.background = roundedBg("#07C160", cornerDp = 22, strokeColor = "#FFFFFF", strokeWidthDp = 1)
            }
        }
    }

    private fun buildExpandedCard(): View {
        val outer = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            elevation = dp(10).toFloat()
            background = roundedBg("#FFFFFF", cornerDp = 16, strokeColor = "#E0E6ED", strokeWidthDp = 1)
        }

        // 1. 顶部标题栏 + 收起按钮
        val headerRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val appTitle = TextView(appContext).apply {
            text = "⚡ HR 微信破冰工作台"
            setTextColor(Color.parseColor("#111827"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val partnerTv = TextView(appContext).apply {
            val current = WeChatAccessibilityService.currentPartnerName.value
            text = if (current.isNullOrBlank()) "当前会话：请进入人选微信聊天窗口" else "当前人选：$current"
            setTextColor(Color.parseColor("#07C160"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        partnerStatusLabel = partnerTv
        titleCol.addView(appTitle)
        titleCol.addView(partnerTv)

        val closeBtn = TextView(appContext).apply {
            text = "收起 ✕"
            setTextColor(Color.parseColor("#4B5563"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = roundedBg("#F3F4F6", cornerDp = 12)
            setOnClickListener { collapseIfExpanded() }
        }
        headerRow.addView(titleCol)
        headerRow.addView(closeBtn)
        outer.addView(headerRow)

        val scroll = ScrollView(appContext).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 2. 破冰包横向选择胶囊
        val chipScroll = HorizontalScrollView(appContext).apply {
            isHorizontalScrollBarEnabled = false
        }
        val chipsRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(6))
        }
        packChipsContainer = chipsRow
        chipScroll.addView(chipsRow)
        body.addView(chipScroll)

        // 3. 候选人称呼 + 带入昵称
        val greetingRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val greetingInput = EditText(appContext).apply {
            hint = "称呼（如：王老师 / 张工）"
            setText(candidateGreeting)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#111827"))
            setHintTextColor(Color.parseColor("#9CA3AF"))
            setSingleLine(true)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = roundedBg("#F9FAFB", cornerDp = 8, strokeColor = "#D1D5DB", strokeWidthDp = 1)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(SimpleWatcher { text ->
                candidateGreeting = text
                if (aiPolishedOverride == null) updateFirstMessagePreviewOnly()
            })
        }

        val fillNickBtn = TextView(appContext).apply {
            text = "带入昵称"
            setTextColor(Color.parseColor("#07C160"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(7), dp(8), dp(7))
            background = roundedBg("#ECFDF5", cornerDp = 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            setOnClickListener {
                val nick = WeChatAccessibilityService.instance?.refreshCurrentPartnerSnapshot()
                if (!nick.isNullOrBlank()) {
                    greetingInput.setText(nick)
                    greetingInput.setSelection(nick.length)
                } else {
                    showOverlayBanner("暂未识别到顶部聊天人选昵称", isError = true)
                }
            }
        }
        greetingRow.addView(greetingInput)
        greetingRow.addView(fillNickBtn)
        body.addView(greetingRow)

        // 4. 目标岗位输入（支持 AI 按岗位润色）
        val roleInput = EditText(appContext).apply {
            hint = "目标岗位（如：高级Java工程师 / 电商运营）"
            setText(candidateRole)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#111827"))
            setHintTextColor(Color.parseColor("#9CA3AF"))
            setSingleLine(true)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = roundedBg("#F9FAFB", cornerDp = 8, strokeColor = "#D1D5DB", strokeWidthDp = 1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            addTextChangedListener(SimpleWatcher { text ->
                if (hasFocus()) {
                    candidateRole = text
                    if (aiPolishedOverride == null) updateFirstMessagePreviewOnly()
                }
            })
        }
        roleInputRef = roleInput
        body.addView(roleInput)

        // 5. 亮点输入
        val highlightInput = EditText(appContext).apply {
            hint = "岗位/人选亮点（如：高并发架构 / 5年出海运营）"
            setText(candidateHighlight)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#111827"))
            setHintTextColor(Color.parseColor("#9CA3AF"))
            setSingleLine(true)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = roundedBg("#F9FAFB", cornerDp = 8, strokeColor = "#D1D5DB", strokeWidthDp = 1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            addTextChangedListener(SimpleWatcher { text ->
                candidateHighlight = text
                if (aiPolishedOverride == null) updateFirstMessagePreviewOnly()
            })
        }
        body.addView(highlightInput)

        // 6. 首句预览 + AI 按岗位润色栏
        val aiHeaderRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val aiStatusTv = TextView(appContext).apply {
            text = "首句破冰预览（可微调）："
            setTextColor(Color.parseColor("#4B5563"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        aiStatusLabel = aiStatusTv

        val resetTemplateBtn = TextView(appContext).apply {
            text = "还原"
            setTextColor(Color.parseColor("#6B7280"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener {
                aiPolishedOverride = null
                aiStatusTv.text = "首句破冰预览（原模板）："
                updateFirstMessagePreviewOnly()
            }
        }

        val aiPolishBtn = TextView(appContext).apply {
            text = "✨ AI 按岗位润色"
            setTextColor(Color.parseColor("#6D28D9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = roundedBg("#F3E8FF", cornerDp = 10)
            setOnClickListener { triggerAiPolish() }
        }
        aiHeaderRow.addView(aiStatusTv)
        aiHeaderRow.addView(resetTemplateBtn)
        aiHeaderRow.addView(aiPolishBtn)
        body.addView(aiHeaderRow)

        val previewEdit = EditText(appContext).apply {
            minLines = 2
            maxLines = 4
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#1F2937"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = roundedBg("#F8FAFC", cornerDp = 8, strokeColor = "#CBD5E1", strokeWidthDp = 1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
            addTextChangedListener(SimpleWatcher { edited ->
                if (hasFocus()) {
                    aiPolishedOverride = edited
                }
            })
        }
        firstMsgPreviewEdit = previewEdit
        body.addView(previewEdit)

        // 7. 步骤清单（支持单步点发）
        val stepsBox = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        stepsSummaryContainer = stepsBox
        body.addView(stepsBox)

        // 8. 自动计划定时选项
        val scheduleLabel = TextView(appContext).apply {
            text = "⏱ 执行计划："
            setTextColor(Color.parseColor("#4B5563"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        body.addView(scheduleLabel)

        val scheduleRow = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }
        scheduleChipsContainer = scheduleRow
        body.addView(scheduleRow)

        scroll.addView(body)
        outer.addView(scroll)

        // 9. 底部主按钮
        val sendBtn = TextView(appContext).apply {
            text = "🚀 一键发送破冰组合包"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = roundedBg("#07C160", cornerDp = 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setOnClickListener {
                val pack = currentSelectedPack()
                if (pack == null) {
                    showOverlayBanner("请先在 App 中创建破冰组合包", isError = true)
                    return@setOnClickListener
                }
                val candidate = CandidateContext(
                    greetingName = candidateGreeting,
                    targetRole = candidateRole.ifBlank { pack.pack.defaultRole },
                    highlight = candidateHighlight
                )
                val overrideText = firstMsgPreviewEdit?.text?.toString()?.trim()
                    ?.takeIf { it.isNotEmpty() }
                val delaySec = selectedScheduleSeconds
                collapseIfExpanded()
                sendEngine.startPackSend(
                    packWithSteps = pack,
                    candidate = candidate,
                    polishedFirstTextOverride = overrideText,
                    scheduleDelaySeconds = delaySec
                )
            }
        }
        sendAllButton = sendBtn
        outer.addView(sendBtn)

        return outer
    }

    private fun refreshExpandedContent() {
        val chipsRow = packChipsContainer ?: return
        chipsRow.removeAllViews()

        cachedPacks.forEach { item ->
            val selected = item.pack.id == selectedPackId
            val chip = TextView(appContext).apply {
                text = item.pack.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (selected) Color.WHITE else Color.parseColor("#374151"))
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = roundedBg(
                    fillColor = if (selected) "#07C160" else "#F3F4F6",
                    cornerDp = 14
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    selectedPackId = item.pack.id
                    candidateRole = item.pack.defaultRole
                    roleInputRef?.setText(candidateRole)
                    aiPolishedOverride = null
                    refreshExpandedContent()
                }
            }
            chipsRow.addView(chip)
        }

        rebuildScheduleChips()
        updateFirstMessagePreviewOnly()
        rebuildStepsSummaryList()
    }

    private fun rebuildScheduleChips() {
        val row = scheduleChipsContainer ?: return
        row.removeAllViews()
        val options = listOf(
            0 to "立即执行",
            5 to "5秒后自动",
            15 to "15秒后自动",
            30 to "30秒后自动"
        )
        options.forEach { (sec, label) ->
            val active = selectedScheduleSeconds == sec
            val chip = TextView(appContext).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(if (active) Color.WHITE else Color.parseColor("#374151"))
                setPadding(dp(9), dp(5), dp(9), dp(5))
                background = roundedBg(
                    fillColor = if (active) "#D97706" else "#F3F4F6",
                    cornerDp = 10
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                setOnClickListener {
                    selectedScheduleSeconds = sec
                    rebuildScheduleChips()
                    updateSendButtonLabel()
                }
            }
            row.addView(chip)
        }
    }

    private fun updateFirstMessagePreviewOnly() {
        val pack = currentSelectedPack()
        val firstTextStep = pack?.sortedSteps?.firstOrNull { it.stepType == StepType.TEXT }
        val preview = firstMsgPreviewEdit ?: return

        if (firstTextStep == null) {
            preview.setText("（当前组合包无文字步骤，将直接按序发送图片/文件）")
            preview.isEnabled = false
            return
        }

        preview.isEnabled = true
        val textToShow = aiPolishedOverride ?: TemplateEngine.render(
            template = firstTextStep.textContent,
            candidate = CandidateContext(
                greetingName = candidateGreeting,
                targetRole = candidateRole.ifBlank { pack.pack.defaultRole },
                highlight = candidateHighlight
            ),
            packDefaultRole = pack.pack.defaultRole,
            settings = settingsRepository.current
        )
        if (preview.text?.toString() != textToShow) {
            preview.setText(textToShow)
        }
    }

    private fun rebuildStepsSummaryList() {
        val box = stepsSummaryContainer ?: return
        box.removeAllViews()
        val pack = currentSelectedPack() ?: return
        val steps = pack.sortedSteps

        updateSendButtonLabel()

        steps.forEachIndexed { idx, step ->
            val row = LinearLayout(appContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(5), dp(8), dp(5))
                background = roundedBg("#F9FAFB", cornerDp = 8)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            }

            val badgeText = when (step.stepType) {
                StepType.TEXT -> "${idx + 1}. 💬 ${step.textContent}"
                StepType.IMAGE -> "${idx + 1}. 🖼️ 图片：${step.displayFileName}"
                StepType.FILE -> "${idx + 1}. 📄 文件：${step.displayFileName}"
            }

            val summaryTv = TextView(appContext).apply {
                text = badgeText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor("#374151"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val singleSendBtn = TextView(appContext).apply {
                text = "单发"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(Color.parseColor("#059669"))
                setPadding(dp(8), dp(3), dp(8), dp(3))
                background = roundedBg("#D1FAE5", cornerDp = 6)
                setOnClickListener {
                    val candidate = CandidateContext(
                        greetingName = candidateGreeting,
                        targetRole = candidateRole.ifBlank { pack.pack.defaultRole },
                        highlight = candidateHighlight
                    )
                    val firstTextId = steps.firstOrNull { it.stepType == StepType.TEXT }?.id
                    val override = if (step.id == firstTextId) {
                        firstMsgPreviewEdit?.text?.toString()?.trim()
                    } else null
                    collapseIfExpanded()
                    sendEngine.sendSingleStepOnly(pack, step, candidate, override)
                }
            }

            row.addView(summaryTv)
            row.addView(singleSendBtn)
            box.addView(row)
        }
    }

    private fun updateSendButtonLabel() {
        val count = currentSelectedPack()?.sortedSteps?.size ?: 0
        sendAllButton?.text = if (selectedScheduleSeconds > 0) {
            "⏱ 启动 ${selectedScheduleSeconds}s 后自动计划（共 $count 步）"
        } else {
            "🚀 一键发送整套破冰包（共 $count 步）"
        }
    }

    private fun triggerAiPolish() {
        val pack = currentSelectedPack() ?: return
        val firstTextStep = pack.sortedSteps.firstOrNull { it.stepType == StepType.TEXT }
        if (firstTextStep == null) {
            showOverlayBanner("当前组合包没有可润色的文字步骤", isError = true)
            return
        }

        val settings = settingsRepository.current
        val candidate = CandidateContext(
            greetingName = candidateGreeting,
            targetRole = candidateRole.ifBlank { pack.pack.defaultRole },
            highlight = candidateHighlight
        )
        val baseRendered = TemplateEngine.render(
            template = firstTextStep.textContent,
            candidate = candidate,
            packDefaultRole = pack.pack.defaultRole,
            settings = settings
        )

        aiPolishJob?.cancel()
        aiStatusLabel?.text = "✨ AI 正在结合岗位润色…"
        aiPolishJob = scope.launch {
            val result = aiPolisherClient.polishFirstMessage(
                baseTemplateRendered = baseRendered,
                candidate = candidate,
                packDefaultRole = pack.pack.defaultRole,
                settings = settings
            )
            result.onSuccess { polished ->
                aiPolishedOverride = polished
                aiStatusLabel?.text = "✨ AI 已按岗位润色（可微调）："
                firstMsgPreviewEdit?.setText(polished)
                DebugLogStore.log("AI润色", "按岗位[${candidate.targetRole}]润色成功")
            }.onFailure { err ->
                aiStatusLabel?.text = "首句破冰预览："
                val errMsg = err.message ?: "AI 润色失败，请检查设置中的 API Key"
                DebugLogStore.log("AI润色", errMsg, isError = true)
                showOverlayBanner(errMsg, isError = true, durationMs = 4000L)
            }
        }
    }

    private fun currentSelectedPack(): PackWithSteps? {
        return cachedPacks.firstOrNull { it.pack.id == selectedPackId }
            ?: cachedPacks.firstOrNull()
    }

    private fun updateWindowLayoutSafe() {
        val view = rootContainer ?: return
        val lp = layoutParams ?: return
        if (isAdded) {
            runCatching { windowManager.updateViewLayout(view, lp) }
        }
    }

    private fun roundedBg(
        fillColor: String,
        cornerDp: Int,
        strokeColor: String? = null,
        strokeWidthDp: Int = 0
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(cornerDp).toFloat()
            setColor(Color.parseColor(fillColor))
            if (strokeColor != null && strokeWidthDp > 0) {
                setStroke(dp(strokeWidthDp), Color.parseColor(strokeColor))
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            appContext.resources.displayMetrics
        ).toInt()
    }

    private class SimpleWatcher(private val onChanged: (String) -> Unit) : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            onChanged(s?.toString().orEmpty())
        }
    }
}
