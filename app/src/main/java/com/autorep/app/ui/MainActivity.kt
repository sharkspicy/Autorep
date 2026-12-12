package com.autorep.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.autorep.app.AutorepApplication
import com.autorep.app.accessibility.WeChatAccessibilityService
import com.autorep.app.data.PackWithSteps
import com.autorep.app.data.StepType
import com.autorep.app.engine.DebugLogStore
import com.autorep.app.engine.SendEngineState
import com.autorep.app.overlay.OverlayKeepAliveService
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as AutorepApplication

        setContent {
            AutorepTheme {
                MainAppScaffold(app = app)
            }
        }
    }
}

@Composable
private fun MainAppScaffold(app: AutorepApplication) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var editingPack by remember { mutableStateOf<PackWithSteps?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            Surface(shadowElevation = 2.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "⚡ 破冰助手 Autorep",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "手机微信侧边悬浮 · 一键人选破冰（文字 / 图片 / 文档 + AI 润色）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (selectedTab == 0) {
                FloatingActionButton(
                    onClick = {
                        editingPack = null
                        showEditor = true
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Icon(Icons.Default.Add, contentDescription = "新建破冰包")
                }
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Inventory2, contentDescription = null) },
                    label = { Text("破冰组合包") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Schedule, contentDescription = null) },
                    label = { Text("计划与诊断") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("AI 与设置") }
                )
            }
        }
    ) { innerPadding ->
        Column(modifier = Modifier.padding(innerPadding)) {
            when (selectedTab) {
                0 -> PacksHomeScreen(
                    app = app,
                    onEditPack = { pack ->
                        editingPack = pack
                        showEditor = true
                    }
                )
                1 -> AutoPlanAndDiagnosticsScreen(app = app)
                else -> SettingsScreen(
                    settingsRepository = app.settingsRepository,
                    aiPolisherClient = app.aiPolisherClient
                )
            }
        }
    }

    if (showEditor) {
        PackEditorDialog(
            initialPack = editingPack,
            assetStorage = app.assetStorage,
            aiPolisherClient = app.aiPolisherClient,
            settingsRepository = app.settingsRepository,
            onDismiss = { showEditor = false },
            onSave = { packId, title, defaultRole, steps ->
                scope.launch {
                    app.packRepository.savePackWithSteps(packId, title, defaultRole, steps)
                    showEditor = false
                }
            }
        )
    }
}

@Composable
private fun PacksHomeScreen(
    app: AutorepApplication,
    onEditPack: (PackWithSteps) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val packs by app.packRepository.packsFlow.collectAsState(initial = emptyList())
    val accRunning by WeChatAccessibilityService.isRunningFlow.collectAsState()

    var hasOverlayPerm by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasAccPerm by remember {
        mutableStateOf(WeChatAccessibilityService.isAccessibilitySettingsEnabled(context))
    }
    var ignoringBattery by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var pendingDeletePack by remember { mutableStateOf<PackWithSteps?>(null) }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        OverlayKeepAliveService.start(context)
        app.overlayController.showPreviewPanelFromApp()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPerm = Settings.canDrawOverlays(context)
                hasAccPerm = WeChatAccessibilityService.isAccessibilitySettingsEnabled(context)
                ignoringBattery = isIgnoringBatteryOptimizations(context)
                app.overlayController.syncVisibility()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            PermissionChecklistCard(
                hasOverlayPerm = hasOverlayPerm,
                hasAccPerm = hasAccPerm || accRunning,
                ignoringBattery = ignoringBattery,
                onRequestOverlay = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    context.startActivity(intent)
                },
                onRequestAccessibility = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                onRequestBatteryWhitelist = {
                    requestIgnoreBatteryOptimizations(context)
                },
                onStartAndPreviewOverlay = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        OverlayKeepAliveService.start(context)
                        app.overlayController.showPreviewPanelFromApp()
                    }
                }
            )
        }

        item {
            Text(
                text = "我的破冰组合包（${packs.size}）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        items(packs, key = { it.pack.id }) { packWithSteps ->
            PackSummaryCard(
                packWithSteps = packWithSteps,
                onEdit = { onEditPack(packWithSteps) },
                onDelete = { pendingDeletePack = packWithSteps }
            )
        }

        item {
            Spacer(modifier = Modifier.height(64.dp))
        }
    }

    pendingDeletePack?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeletePack = null },
            title = { Text("确认删除破冰包？") },
            text = { Text("将删除「${target.pack.title}」及其关联的本地缓存附件副本。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            app.packRepository.deletePack(target)
                            pendingDeletePack = null
                        }
                    }
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletePack = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun PermissionChecklistCard(
    hasOverlayPerm: Boolean,
    hasAccPerm: Boolean,
    ignoringBattery: Boolean,
    onRequestOverlay: () -> Unit,
    onRequestAccessibility: () -> Unit,
    onRequestBatteryWhitelist: () -> Unit,
    onStartAndPreviewOverlay: () -> Unit
) {
    val allCoreReady = hasOverlayPerm && hasAccPerm

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (allCoreReady) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = if (allCoreReady) "✅ 核心权限已就绪（打开微信即可自动浮现）" else "⚙️ 首次使用：请开启以下 2 项核心权限",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            PermissionRow(
                title = "1. 系统悬浮窗权限",
                subtitle = "允许在手机微信界面侧边显示「⚡ 破冰」悬浮球",
                granted = hasOverlayPerm,
                actionLabel = "去开启",
                onAction = onRequestOverlay
            )

            PermissionRow(
                title = "2. 破冰助手无障碍服务",
                subtitle = "用于点击悬浮球后自动填入话术及完成图片/文档分享确认",
                granted = hasAccPerm,
                actionLabel = "去开启",
                onAction = onRequestAccessibility
            )

            PermissionRow(
                title = "3. 后台省电白名单（推荐）",
                subtitle = "防止切到微信后悬浮服务被系统省电策略回收",
                granted = ignoringBattery,
                actionLabel = "加入白名单",
                onAction = onRequestBatteryWhitelist
            )

            if (hasOverlayPerm) {
                FilledTonalButton(
                    onClick = onStartAndPreviewOverlay,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("启动常驻服务并立即预览悬浮窗")
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = null,
            tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!granted) {
            Spacer(Modifier.width(8.dp))
            Button(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackSummaryCard(
    packWithSteps: PackWithSteps,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val steps = packWithSteps.sortedSteps

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = packWithSteps.pack.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (packWithSteps.pack.defaultRole.isNotBlank()) {
                        Text(
                            text = "默认岗位：${packWithSteps.pack.defaultRole}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "编辑")
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "删除",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                steps.forEachIndexed { idx, step ->
                    val tag = when (step.stepType) {
                        StepType.TEXT -> "${idx + 1}. 💬 文字"
                        StepType.IMAGE -> "${idx + 1}. 🖼️ ${step.displayFileName.take(12)}"
                        StepType.FILE -> "${idx + 1}. 📄 ${step.displayFileName.take(14)}"
                    }
                    Text(
                        text = tag,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(8.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            val firstText = steps.firstOrNull { it.stepType == StepType.TEXT }?.textContent
            if (!firstText.isNullOrBlank()) {
                Text(
                    text = firstText,
                    maxLines = 2,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            OutlinedButton(
                onClick = onEdit,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text("编辑文字 / 图片 / 文档步骤")
            }
        }
    }
}

@Composable
private fun AutoPlanAndDiagnosticsScreen(app: AutorepApplication) {
    val context = LocalContext.current
    val settings by app.settingsRepository.settingsFlow.collectAsState()
    val engineState by app.sendEngine.state.collectAsState()
    val logs by DebugLogStore.logs.collectAsState()
    val accRunning by WeChatAccessibilityService.isRunningFlow.collectAsState()
    val inWeChat by WeChatAccessibilityService.isWeChatForeground.collectAsState()
    val partner by WeChatAccessibilityService.currentPartnerName.collectAsState()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "⏱ 自动计划与发送节奏预设",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "在微信悬浮面板中可选择「立即执行 / 5秒 / 15秒 / 30秒后自动执行」；此处可一键切换步骤间的拟人停顿节奏：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isFast = settings.minDelayMs <= 1000L && settings.maxDelayMs <= 1800L
                        val isHuman = settings.minDelayMs in 1200L..2000L && settings.maxDelayMs in 2500L..3600L
                        val isCautious = settings.minDelayMs >= 2800L
                        FilledTonalButton(
                            onClick = {
                                app.settingsRepository.update {
                                    it.copy(minDelayMs = 800L, maxDelayMs = 1500L)
                                }
                                Toast.makeText(context, "已切换为：快速连发 (0.8~1.5s)", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isFast) "✓ 快速" else "快速")
                        }
                        FilledTonalButton(
                            onClick = {
                                app.settingsRepository.update {
                                    it.copy(minDelayMs = 1500L, maxDelayMs = 3200L)
                                }
                                Toast.makeText(context, "已切换为：拟人标准 (1.5~3.2s)", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isHuman) "✓ 拟人" else "拟人")
                        }
                        FilledTonalButton(
                            onClick = {
                                app.settingsRepository.update {
                                    it.copy(minDelayMs = 3000L, maxDelayMs = 5500L)
                                }
                                Toast.makeText(context, "已切换为：稳健防封 (3.0~5.5s)", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isCautious) "✓ 稳健" else "稳健")
                        }
                    }

                    val stateSummary = when (val s = engineState) {
                        is SendEngineState.Idle -> "当前任务状态：空闲就绪"
                        is SendEngineState.Scheduled -> "自动计划倒计时：${s.remainingSeconds}s 后发送「${s.packTitle}」"
                        is SendEngineState.Running -> "执行中：${s.statusText}"
                        is SendEngineState.Completed -> "上次完成：${s.summary}"
                        is SendEngineState.Aborted -> "已中止：${s.reason}"
                        is SendEngineState.Error -> "上次异常：${s.message}"
                    }
                    Text(
                        text = stateSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (app.sendEngine.isRunning) {
                        Button(
                            onClick = { app.sendEngine.cancelCurrentRun() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("⏹ 立即中止当前自动计划")
                        }
                    }
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "🔍 实时状态与运行诊断日志",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "无障碍连接=${if (accRunning) "正常" else "未连接"} | 微信前台=${if (inWeChat) "是" else "否"} | 识别人选=${partner ?: "无"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val text = logs.joinToString("\n") {
                                    "[${it.timestamp}][${it.tag}] ${it.message}"
                                }
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("autorep_logs", text))
                                Toast.makeText(context, "已复制 ${logs.size} 条诊断日志", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Text("复制日志")
                        }
                        TextButton(onClick = { DebugLogStore.clear() }) {
                            Text("清空")
                        }
                    }
                }
            }
        }

        if (logs.isEmpty()) {
            item {
                Text(
                    text = "暂无运行日志。切到微信触发一次破冰后，每一步节点定位与发送结果都会记录在这里。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        } else {
            items(logs) { entry ->
                Text(
                    text = "[${entry.timestamp}][${entry.tag}] ${entry.message}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (entry.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

@SuppressLint("BatteryLife")
private fun requestIgnoreBatteryOptimizations(context: Context) {
    runCatching {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        )
        context.startActivity(intent)
    }.onFailure {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
