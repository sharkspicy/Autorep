package com.autorep.app.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DiagnosticLogEntry(
    val timestamp: String,
    val tag: String,
    val message: String,
    val isError: Boolean = false
)

/**
 * 轻量级内存诊断日志：
 * 即使在 vivo OriginOS 等屏蔽后台 Toast 的系统上，也能在 App 内和悬浮状态条清晰看到每一步执行轨迹与报错。
 */
object DebugLogStore {
    private const val MAX_ENTRIES = 120
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val _logs = MutableStateFlow<List<DiagnosticLogEntry>>(emptyList())
    val logs: StateFlow<List<DiagnosticLogEntry>> = _logs.asStateFlow()

    fun log(tag: String, message: String, isError: Boolean = false) {
        val entry = DiagnosticLogEntry(
            timestamp = timeFormat.format(Date()),
            tag = tag,
            message = message,
            isError = isError
        )
        val current = _logs.value
        _logs.value = (listOf(entry) + current).take(MAX_ENTRIES)
    }

    fun clear() {
        _logs.value = emptyList()
    }
}
