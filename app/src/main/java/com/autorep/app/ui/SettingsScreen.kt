package com.autorep.app.ui

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.autorep.app.ai.AiPolisherClient
import com.autorep.app.data.SecureSettingsRepository
import kotlinx.coroutines.launch

private data class AiPreset(
    val label: String,
    val baseUrl: String,
    val model: String
)

private val AI_PRESETS = listOf(
    AiPreset("DeepSeek 官方", "https://api.deepseek.com/v1", "deepseek-chat"),
    AiPreset("硅基流动", "https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3"),
    AiPreset("通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"),
    AiPreset("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini")
)

@Composable
fun SettingsScreen(
    settingsRepository: SecureSettingsRepository,
    aiPolisherClient: AiPolisherClient
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved by settingsRepository.settingsFlow.collectAsState()

    var companyName by remember(saved.companyName) { mutableStateOf(saved.companyName) }
    var hrName by remember(saved.hrName) { mutableStateOf(saved.hrName) }
    var minDelayText by remember(saved.minDelayMs) { mutableStateOf(saved.minDelayMs.toString()) }
    var maxDelayText by remember(saved.maxDelayMs) { mutableStateOf(saved.maxDelayMs.toString()) }

    var aiBaseUrl by remember(saved.aiBaseUrl) { mutableStateOf(saved.aiBaseUrl) }
    var aiModel by remember(saved.aiModel) { mutableStateOf(saved.aiModel) }
    var aiApiKey by remember(saved.aiApiKey) { mutableStateOf(saved.aiApiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }

    fun persistDraft() {
        val minMs = minDelayText.toLongOrNull() ?: 1500L
        val maxMs = maxDelayText.toLongOrNull() ?: 3200L
        settingsRepository.update {
            it.copy(
                companyName = companyName.trim().ifEmpty { "我们公司" },
                hrName = hrName.trim().ifEmpty { "HR" },
                minDelayMs = minMs,
                maxDelayMs = maxMs,
                aiBaseUrl = aiBaseUrl,
                aiModel = aiModel,
                aiApiKey = aiApiKey
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. HR 身份与通用变量
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "招聘身份默认变量",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = companyName,
                    onValueChange = { companyName = it },
                    label = { Text("公司简称（对应 {公司} 变量）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = hrName,
                    onValueChange = { hrName = it },
                    label = { Text("HR 称呼（对应 {HR} 变量，如：HR小陈）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // 2. AI 破冰首句润色设置
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "✨ AI 破冰首句润色（OpenAI 兼容接口）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "API Key 使用系统 Keystore 本地加密保存，仅在您点击悬浮窗「AI 润色」时直连对应服务商。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AI_PRESETS.forEach { preset ->
                        FilterChip(
                            selected = aiBaseUrl.startsWith(preset.baseUrl),
                            onClick = {
                                aiBaseUrl = preset.baseUrl
                                aiModel = preset.model
                            },
                            label = { Text(preset.label) }
                        )
                    }
                }

                OutlinedTextField(
                    value = aiBaseUrl,
                    onValueChange = { aiBaseUrl = it },
                    label = { Text("Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = aiModel,
                    onValueChange = { aiModel = it },
                    label = { Text("模型名称（Model）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = aiApiKey,
                    onValueChange = { aiApiKey = it },
                    label = { Text("API Key（本地加密存储）") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "切换密钥可见"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        enabled = !isTesting,
                        onClick = {
                            persistDraft()
                            isTesting = true
                            testStatus = "正在测试接口连通性…"
                            scope.launch {
                                val res = aiPolisherClient.testConnection(aiBaseUrl, aiModel, aiApiKey)
                                isTesting = false
                                testStatus = res.fold(
                                    onSuccess = { "✅ 连通正常（模型返回：$it）" },
                                    onFailure = { "❌ ${it.message}" }
                                )
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isTesting) "测试中…" else "测试 AI 连通性")
                    }
                }

                if (!testStatus.isNullOrBlank()) {
                    Text(
                        text = testStatus!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (testStatus!!.startsWith("✅")) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                }
            }
        }

        // 3. 防封节流与安全开关
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "防封节流与安全策略",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = minDelayText,
                        onValueChange = { minDelayText = it.filter(Char::isDigit) },
                        label = { Text("最小间隔 (毫秒)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = maxDelayText,
                        onValueChange = { maxDelayText = it.filter(Char::isDigit) },
                        label = { Text("最大间隔 (毫秒)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("自动点击「发送」按钮", fontWeight = FontWeight.Medium)
                        Text(
                            text = "关闭后为安全确认模式：仅把话术填入微信输入框或打开文件分享页，由您手动点发送",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = saved.autoClickSend,
                        onCheckedChange = { checked ->
                            settingsRepository.update { it.copy(autoClickSend = checked) }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("全局常驻悬浮球（调试/预览）", fontWeight = FontWeight.Medium)
                        Text(
                            text = "默认关闭：仅在打开手机微信时自动浮现，离开微信自动隐藏",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = saved.alwaysShowOverlay,
                        onCheckedChange = { checked ->
                            settingsRepository.update { it.copy(alwaysShowOverlay = checked) }
                        }
                    )
                }
            }
        }

        Button(
            onClick = {
                persistDraft()
                Toast.makeText(context, "✅ 设置已保存", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("保存全部设置")
        }

        Spacer(modifier = Modifier.height(28.dp))
    }
}
