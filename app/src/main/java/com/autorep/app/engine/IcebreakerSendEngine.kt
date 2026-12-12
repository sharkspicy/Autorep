package com.autorep.app.engine

import com.autorep.app.accessibility.WeChatAccessibilityService
import com.autorep.app.ai.CandidateContext
import com.autorep.app.ai.TemplateEngine
import com.autorep.app.data.PackStepEntity
import com.autorep.app.data.PackWithSteps
import com.autorep.app.data.SecureSettingsRepository
import com.autorep.app.data.StepType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

sealed class SendEngineState {
    data object Idle : SendEngineState()
    data class Running(
        val packTitle: String,
        val currentIndex: Int,
        val totalSteps: Int,
        val statusText: String
    ) : SendEngineState()

    data class Completed(val summary: String) : SendEngineState()
    data class Aborted(val reason: String) : SendEngineState()
    data class Error(val message: String) : SendEngineState()
}

/**
 * 破冰组合包异步发送状态机：
 * - 支持将首条文本替换为 AI 个性化润色结果
 * - 每步之间插入拟人随机间隔（如 1.5s ~ 3.2s），规避机械高频风控
 * - 全程响应一键紧急停止（cancelCurrentRun）
 */
class IcebreakerSendEngine(
    private val settingsRepository: SecureSettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null

    @Volatile
    private var cancelRequested: Boolean = false

    private val _state = MutableStateFlow<SendEngineState>(SendEngineState.Idle)
    val state: StateFlow<SendEngineState> = _state.asStateFlow()

    val isRunning: Boolean
        get() = _state.value is SendEngineState.Running

    fun startPackSend(
        packWithSteps: PackWithSteps,
        candidate: CandidateContext,
        polishedFirstTextOverride: String?
    ) {
        if (isRunning) return

        val service = WeChatAccessibilityService.instance
        if (service == null) {
            _state.value = SendEngineState.Error("请先在系统设置中开启「破冰助手」无障碍服务")
            return
        }

        val steps = packWithSteps.sortedSteps
        if (steps.isEmpty()) {
            _state.value = SendEngineState.Error("当前破冰包还没有添加任何步骤")
            return
        }

        cancelRequested = false
        val settings = settingsRepository.current
        // 在发第一条前先锁定当前微信聊天窗口的人选昵称，供后续图片/文件分享精准匹配
        val lockedPartnerName = service.refreshCurrentPartnerSnapshot()
        val firstTextStepId = steps.firstOrNull { it.stepType == StepType.TEXT }?.id

        activeJob = scope.launch {
            try {
                steps.forEachIndexed { index, step ->
                    ensureNotCancelled()

                    val stepLabel = when (step.stepType) {
                        StepType.TEXT -> "发送文字话术"
                        StepType.IMAGE -> "发送图片 (${step.displayFileName.ifEmpty { "海报" }})"
                        StepType.FILE -> "发送文件 (${step.displayFileName.ifEmpty { "附件" }})"
                    }

                    _state.value = SendEngineState.Running(
                        packTitle = packWithSteps.pack.title,
                        currentIndex = index + 1,
                        totalSteps = steps.size,
                        statusText = "正在执行 [${index + 1}/${steps.size}]：$stepLabel"
                    )

                    executeSingleStep(
                        service = service,
                        step = step,
                        packWithSteps = packWithSteps,
                        candidate = candidate,
                        firstTextStepId = firstTextStepId,
                        polishedFirstTextOverride = polishedFirstTextOverride,
                        lockedPartnerName = lockedPartnerName,
                        autoClickSend = settings.autoClickSend
                    )

                    ensureNotCancelled()

                    // 若还有下一步，执行拟人随机停顿（带实时中断检测）
                    if (index < steps.lastIndex) {
                        val waitMs = Random.nextLong(
                            from = settings.minDelayMs,
                            until = (settings.maxDelayMs + 1).coerceAtLeast(settings.minDelayMs + 100L)
                        )
                        _state.value = SendEngineState.Running(
                            packTitle = packWithSteps.pack.title,
                            currentIndex = index + 1,
                            totalSteps = steps.size,
                            statusText = "拟人停顿 ${String.format("%.1f", waitMs / 1000f)}s，准备下一条…"
                        )
                        delayWithCancelCheck(waitMs)
                    }
                }

                val modeHint = if (settings.autoClickSend) "已全部发出" else "已完成辅助填充，请手动确认发送"
                _state.value = SendEngineState.Completed("「${packWithSteps.pack.title}」$modeHint")
            } catch (_: CancellationException) {
                _state.value = SendEngineState.Aborted("已手动停止破冰包发送")
            } catch (e: Throwable) {
                _state.value = SendEngineState.Error(e.message ?: "发送中断，请检查微信聊天界面")
            }
        }
    }

    fun sendSingleStepOnly(
        packWithSteps: PackWithSteps,
        step: PackStepEntity,
        candidate: CandidateContext,
        polishedTextOverride: String? = null
    ) {
        if (isRunning) return
        val service = WeChatAccessibilityService.instance
        if (service == null) {
            _state.value = SendEngineState.Error("请先开启「破冰助手」无障碍服务")
            return
        }

        cancelRequested = false
        val settings = settingsRepository.current
        val lockedPartnerName = service.refreshCurrentPartnerSnapshot()

        activeJob = scope.launch {
            try {
                _state.value = SendEngineState.Running(
                    packTitle = packWithSteps.pack.title,
                    currentIndex = 1,
                    totalSteps = 1,
                    statusText = "正在发送单条${step.stepType.label}…"
                )
                executeSingleStep(
                    service = service,
                    step = step,
                    packWithSteps = packWithSteps,
                    candidate = candidate,
                    firstTextStepId = step.id,
                    polishedFirstTextOverride = polishedTextOverride,
                    lockedPartnerName = lockedPartnerName,
                    autoClickSend = settings.autoClickSend
                )
                _state.value = SendEngineState.Completed("单条${step.stepType.label}发送完成")
            } catch (_: CancellationException) {
                _state.value = SendEngineState.Aborted("已停止发送")
            } catch (e: Throwable) {
                _state.value = SendEngineState.Error(e.message ?: "单条发送失败")
            }
        }
    }

    fun cancelCurrentRun() {
        cancelRequested = true
        activeJob?.cancel()
        activeJob = null
        if (_state.value is SendEngineState.Running) {
            _state.value = SendEngineState.Aborted("已手动紧急停止")
        }
    }

    fun resetBannerIfIdle() {
        if (!isRunning) {
            _state.value = SendEngineState.Idle
        }
    }

    private suspend fun executeSingleStep(
        service: WeChatAccessibilityService,
        step: PackStepEntity,
        packWithSteps: PackWithSteps,
        candidate: CandidateContext,
        firstTextStepId: Long?,
        polishedFirstTextOverride: String?,
        lockedPartnerName: String?,
        autoClickSend: Boolean
    ) {
        val settings = settingsRepository.current
        when (step.stepType) {
            StepType.TEXT -> {
                val finalMsg = if (step.id == firstTextStepId && !polishedFirstTextOverride.isNullOrBlank()) {
                    polishedFirstTextOverride.trim()
                } else {
                    TemplateEngine.render(
                        template = step.textContent,
                        candidate = candidate,
                        packDefaultRole = packWithSteps.pack.defaultRole,
                        settings = settings
                    )
                }
                service.sendTextStep(
                    text = finalMsg,
                    autoClickSend = autoClickSend,
                    isCancelled = { cancelRequested }
                ).getOrThrow()
            }

            StepType.IMAGE -> {
                service.sendMediaStep(
                    localFilePath = step.localFilePath,
                    mimeType = step.mimeType,
                    isImage = true,
                    targetPartnerName = lockedPartnerName,
                    autoClickSend = autoClickSend,
                    isCancelled = { cancelRequested }
                ).getOrThrow()
            }

            StepType.FILE -> {
                service.sendMediaStep(
                    localFilePath = step.localFilePath,
                    mimeType = step.mimeType,
                    isImage = false,
                    targetPartnerName = lockedPartnerName,
                    autoClickSend = autoClickSend,
                    isCancelled = { cancelRequested }
                ).getOrThrow()
            }
        }
    }

    private suspend fun delayWithCancelCheck(totalMs: Long) {
        var remaining = totalMs
        while (remaining > 0) {
            ensureNotCancelled()
            val slice = remaining.coerceAtMost(150L)
            delay(slice)
            remaining -= slice
        }
    }

    private fun ensureNotCancelled() {
        if (cancelRequested) {
            throw CancellationException("User cancelled send sequence")
        }
    }
}
