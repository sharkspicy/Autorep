package com.autorep.app.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.autorep.app.ai.AiPolisherClient
import com.autorep.app.ai.CandidateContext
import com.autorep.app.data.AssetStorageManager
import com.autorep.app.data.PackStepEntity
import com.autorep.app.data.PackWithSteps
import com.autorep.app.data.SecureSettingsRepository
import com.autorep.app.data.StepType
import kotlinx.coroutines.launch

@Composable
fun PackEditorDialog(
    initialPack: PackWithSteps?,
    assetStorage: AssetStorageManager,
    aiPolisherClient: AiPolisherClient,
    settingsRepository: SecureSettingsRepository,
    onDismiss: () -> Unit,
    onSave: (packId: Long?, title: String, defaultRole: String, steps: List<PackStepEntity>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var title by remember { mutableStateOf(initialPack?.pack?.title.orEmpty()) }
    var defaultRole by remember { mutableStateOf(initialPack?.pack?.defaultRole.orEmpty()) }
    var roleHighlights by remember { mutableStateOf("") }
    var polishingStepIndex by remember { mutableStateOf<Int?>(null) }
    val steps = remember {
        mutableStateListOf<PackStepEntity>().apply {
            if (initialPack != null) {
                addAll(initialPack.sortedSteps)
            } else {
                add(
                    PackStepEntity(
                        packId = 0,
                        stepType = StepType.TEXT,
                        textContent = "Hi {称呼}您好！我是{公司}的{HR}，看到您在{亮点}方面的经验很契合我们的【{岗位}】，先发您一份公司与团队资料了解下 👇"
                    )
                )
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    assetStorage.importFromUri(uri, fallbackPrefix = "company_poster")
                }.onSuccess { imported ->
                    steps.add(
                        PackStepEntity(
                            packId = initialPack?.pack?.id ?: 0,
                            stepType = StepType.IMAGE,
                            localFilePath = imported.localFilePath,
                            displayFileName = imported.displayFileName,
                            mimeType = imported.mimeType
                        )
                    )
                }.onFailure { err ->
                    Toast.makeText(context, err.message ?: "导入图片失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    assetStorage.importFromUri(uri, fallbackPrefix = "company_intro")
                }.onSuccess { imported ->
                    steps.add(
                        PackStepEntity(
                            packId = initialPack?.pack?.id ?: 0,
                            stepType = StepType.FILE,
                            localFilePath = imported.localFilePath,
                            displayFileName = imported.displayFileName,
                            mimeType = imported.mimeType
                        )
                    )
                }.onFailure { err ->
                    Toast.makeText(context, err.message ?: "导入文件失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 顶栏
                Surface(shadowElevation = 2.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                        Text(
                            text = if (initialPack == null) "新建破冰组合包" else "编辑破冰组合包",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (steps.isEmpty()) {
                                    Toast.makeText(context, "请至少添加 1 个破冰步骤", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                val validSteps = steps.filter {
                                    it.stepType != StepType.TEXT || it.textContent.isNotBlank()
                                }
                                if (validSteps.isEmpty()) {
                                    Toast.makeText(context, "文字步骤内容不能为空", Toast.LENGTH_SHORT).show()
                                    return@Button
                                }
                                onSave(
                                    initialPack?.pack?.id,
                                    title.ifBlank { "岗位破冰包" },
                                    defaultRole,
                                    validSteps
                                )
                            }
                        ) {
                            Text("保存")
                        }
                    }
                }

                // 主体编辑区
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("组合包名称（如：Java研发 · 标准破冰包）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = defaultRole,
                        onValueChange = { defaultRole = it },
                        label = { Text("对应默认岗位名（自动替换 {岗位} 变量，供 AI 润色参考）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = roleHighlights,
                        onValueChange = { roleHighlights = it },
                        label = { Text("岗位卖点 / JD 关键词（选填，供 AI 生成招呼语使用）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text(
                        text = "发送步骤顺序（共 ${steps.size} 步，按从上到下拟人间隔发送）",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )

                    steps.forEachIndexed { index, step ->
                        StepEditorCard(
                            index = index,
                            total = steps.size,
                            step = step,
                            isAiPolishing = polishingStepIndex == index,
                            onAiPolishStep = {
                                if (polishingStepIndex != null) return@StepEditorCard
                                polishingStepIndex = index
                                scope.launch {
                                    val res = aiPolisherClient.polishFirstMessage(
                                        baseTemplateRendered = step.textContent,
                                        candidate = CandidateContext(
                                            greetingName = "{称呼}",
                                            targetRole = defaultRole.ifBlank { title },
                                            highlight = roleHighlights
                                        ),
                                        packDefaultRole = defaultRole,
                                        settings = settingsRepository.current
                                    )
                                    polishingStepIndex = null
                                    res.onSuccess { generated ->
                                        steps[index] = step.copy(textContent = generated)
                                        Toast.makeText(context, "✨ 已根据岗位生成/润色招呼语", Toast.LENGTH_SHORT).show()
                                    }.onFailure { err ->
                                        Toast.makeText(context, err.message ?: "AI 润色失败", Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            onTextChange = { updatedText ->
                                steps[index] = step.copy(textContent = updatedText)
                            },
                            onMoveUp = {
                                if (index > 0) {
                                    val tmp = steps[index - 1]
                                    steps[index - 1] = steps[index]
                                    steps[index] = tmp
                                }
                            },
                            onMoveDown = {
                                if (index < steps.lastIndex) {
                                    val tmp = steps[index + 1]
                                    steps[index + 1] = steps[index]
                                    steps[index] = tmp
                                }
                            },
                            onDelete = {
                                steps.removeAt(index)
                            }
                        )
                    }

                    // 添加步骤按钮组
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                steps.add(
                                    PackStepEntity(
                                        packId = initialPack?.pack?.id ?: 0,
                                        stepType = StepType.TEXT,
                                        textContent = ""
                                    )
                                )
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Sms, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("加文字")
                        }

                        FilledTonalButton(
                            onClick = { imagePicker.launch("image/*") },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("加图片")
                        }

                        OutlinedButton(
                            onClick = { filePicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Description, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("加文件")
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun StepEditorCard(
    index: Int,
    total: Int,
    step: PackStepEntity,
    isAiPolishing: Boolean,
    onAiPolishStep: () -> Unit,
    onTextChange: (String) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                val badgeLabel = when (step.stepType) {
                    StepType.TEXT -> "步骤 ${index + 1} · 文字话术" + if (index == 0) "（支持 AI 润色）" else ""
                    StepType.IMAGE -> "步骤 ${index + 1} · 图片海报"
                    StepType.FILE -> "步骤 ${index + 1} · 文档附件"
                }
                Text(
                    text = badgeLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onMoveUp, enabled = index > 0) {
                    Icon(Icons.Default.ArrowUpward, contentDescription = "上移")
                }
                IconButton(onClick = onMoveDown, enabled = index < total - 1) {
                    Icon(Icons.Default.ArrowDownward, contentDescription = "下移")
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "删除步骤",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            when (step.stepType) {
                StepType.TEXT -> {
                    OutlinedTextField(
                        value = step.textContent,
                        onValueChange = onTextChange,
                        placeholder = { Text("输入破冰话术，点击下方标签可快速插入动态变量…") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AssistChip(
                            onClick = onAiPolishStep,
                            enabled = !isAiPolishing,
                            leadingIcon = {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null)
                            },
                            label = { Text(if (isAiPolishing) "AI 生成中…" else "AI 按岗位润色") }
                        )
                        listOf("{称呼}", "{岗位}", "{亮点}", "{公司}", "{HR}").forEach { token ->
                            AssistChip(
                                onClick = { onTextChange(step.textContent + token) },
                                label = { Text("+ $token") }
                            )
                        }
                    }
                }

                StepType.IMAGE, StepType.FILE -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(10.dp)
                            )
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (step.stepType == StepType.IMAGE) {
                                Icons.Default.Image
                            } else {
                                Icons.Default.Description
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = step.displayFileName.ifEmpty { "已导入本地附件" },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "已安全托管至本地私有目录（微信发送保留原文件名）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
