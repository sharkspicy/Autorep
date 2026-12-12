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

    data class Scheduled(
        val packTitle: String,
        val remainingSeconds: Int,
        val totalSeconds: Int
    ) : SendEngineState()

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
 * 破冰组合包异步发送状态机（支持立即发送 + 预约延时自动计划）：
 * - 在触发前预留窗口焦点释放时间（450ms），避免悬浮面板刚收起时抢占微信窗口焦点
 * - 支持将首条文本替换为 AI 按岗位润色结果
 * - 每步之间插入拟人随机间隔，支持随时一键紧急停止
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
        get() = _state.value is SendEngineState.Running || _state.value is SendEngineState.Scheduled

    fun startPackSend(
        packWithSteps: PackWithSteps,
        candidate: CandidateContext,
        polishedFirstTextOverride: String?,
        scheduleDelaySeconds: Int = 0
    ) {
        if (isRunning) return

        val service = WeChatAccessibilityService.instance
        if (service == null) {
            val msg = "请先在系统设置中开启「破冰助手」无障碍服务"
            DebugLogStore.log("发送引擎", msg, isError = true)
            _state.value = SendEngineState.Error(msg)
            return
        }

        val steps = packWithSteps.sortedSteps
        if (steps.isEmpty()) {
            val msg = "当前破冰包还没有添加任何步骤"
            DebugLogStore.log("发送引擎", msg, isError = true)
            _state.value = SendEngineState.Error(msg)
            return
        }

        cancelRequested = false
        val settings = settingsRepository.current
        val firstTextStepId = steps.firstOrNull { it.stepType == StepType.TEXT }?.id

        activeJob = scope.launch {
            try {
                // 若设置了自动计划倒计时，先执行倒计时等待
                if (scheduleDelaySeconds > 0) {
                    DebugLogStore.log("自动计划", "已创建计划：「${packWithSteps.pack.title}」将在 ${scheduleDelaySeconds}s 后自动执行")
                    for (sec in scheduleDelaySeconds downTo 1) {
                        ensureNotCancelled()
                        _state.value = SendEngineState.Scheduled(
                            packTitle = packWithSteps.pack.title,
                            remainingSeconds = sec,
                            totalSeconds = scheduleDelaySeconds
                        )
                        delayWithCancelCheck(1000L)
                    }
                } else {
                    // 等待悬浮面板收起并让微信重新获得焦点
                    delayWithCancelCheck(450L)
                }

                ensureNotCancelled()
                val lockedPartnerName = service.refreshCurrentPartnerSnapshot()
                DebugLogStore.log(
                    "发送引擎",
                    "开始执行「${packWithSteps.pack.title}」（共 ${steps.size} 步，锁定对象=[$lockedPartnerName]）"
                )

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
                        statusText = "[${index + 1}/${steps.size}] $stepLabel"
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

                    if (index < steps.lastIndex) {
                        val waitMs = Random.nextLong(
                            from = settings.minDelayMs,
                            until = (settings.maxDelayMs + 1).coerceAtLeast(settings.minDelayMs + 100L)
                        )
                        _state.value = SendEngineState.Running(
                            packTitle = packWithSteps.pack.title,
                            currentIndex = index + 1,
                            totalSteps = steps.size,
                            statusText = "拟人停顿 ${String.format("%.1f", waitMs / 1000f)}s…"
                        )
                        delayWithCancelCheck(waitMs)
                    }
                }

                val modeHint = if (settings.autoClickSend) "已全部发出" else "已完成辅助填充，请手动确认发送"
                val summary = "「${packWithSteps.pack.title}」$modeHint"
                DebugLogStore.log("发送引擎", summary)
                _state.value = SendEngineState.Completed(summary)
            } catch (_: CancellationException) {
                DebugLogStore.log("发送引擎", "用户手动中止了执行")
                _state.value = SendEngineState.Aborted("已手动停止破冰执行")
            } catch (e: Throwable) {
                val errMsg = e.message ?: "发送中断，请检查微信聊天界面"
                DebugLogStore.log("发送引擎", errMsg, isError = true)
                _state.value = SendEngineState.Error(errMsg)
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
            val msg = "请先开启「破冰助手」无障碍服务"
            DebugLogStore.log("发送引擎", msg, isError = true)
            _state.value = SendEngineState.Error(msg)
            return
        }

        cancelRequested = false
        val settings = settingsRepository.current

        activeJob = scope.launch {
            try {
                delayWithCancelCheck(420L)
                val lockedPartnerName = service.refreshCurrentPartnerSnapshot()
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
                val okMsg = "单条${step.stepType.label}发送完成"
                DebugLogStore.log("发送引擎", okMsg)
                _state.value = SendEngineState.Completed(okMsg)
            } catch (_: CancellationException) {
                _state.value = SendEngineState.Aborted("已停止发送")
            } catch (e: Throwable) {
                val errMsg = e.message ?: "单条发送失败"
                DebugLogStore.log("发送引擎", errMsg, isError = true)
                _state.value = SendEngineState.Error(errMsg)
            }
        }
    }

    fun cancelCurrentRun() {
        cancelRequested = true
        activeJob?.cancel()
        activeJob = null
        if (_state.value is SendEngineState.Running || _state.value is SendEngineState.Scheduled) {
            _state.value = SendEngineState.Aborted("已手动紧急停止")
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
