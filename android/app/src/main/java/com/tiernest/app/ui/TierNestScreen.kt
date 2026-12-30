package com.tiernest.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tiernest.app.AppModel
import com.tiernest.app.BuildConfig
import com.tiernest.app.Dashboard
import com.tiernest.app.R
import com.tiernest.app.TierNestApp
import com.tiernest.app.data.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max

@Composable
fun TierNestScreen(model: AppModel, pager: PagerState, onConnect: () -> Unit) {
    val message by model.message.collectAsStateWithLifecycle()
    val settings by model.preferencePage.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val app = LocalContext.current.applicationContext as TierNestApp
    val settingsOpen = pager.currentPage == 3 && settings != PreferencePage.HOME
    var jump by remember { mutableStateOf<Job?>(null) }
    fun navigate(index: Int) {
        jump?.cancel()
        jump = scope.launch { pager.scrollToPage(index) }
    }
    val importFile = rememberConfigurationImport(model) { navigate(2) }
    LaunchedEffect(message) {
        if (message.isNotBlank()) {
            snackbar.showSnackbar(message)
            if (model.message.value == message) model.message.value = ""
        }
    }
    LaunchedEffect(pager.settledPage) {
        model.selectedPage = pager.settledPage
        app.uiPeersVisible.value = pager.settledPage == 1
        app.uiDataVisible.value = pager.settledPage < 2
    }
    DisposableEffect(app) { onDispose { app.uiDataVisible.value = false; app.uiPeersVisible.value = false } }
    BackHandler(pager.currentPage != 0 && !settingsOpen) { navigate(0) }
    AmbientBackground(Modifier.fillMaxSize()) {
        Scaffold(containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = { PageDock(pager) { navigate(it) } }) { padding ->
            HorizontalPager(
                state = pager,
                userScrollEnabled = !settingsOpen,
                modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
                key = { it },
            ) { page ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.fillMaxHeight().widthIn(max = 840.dp).fillMaxWidth()) {
                        when (page) {
                            0 -> Overview(model, onConnect, onConfig = { navigate(2) }, onImport = importFile,
                                onPeers = { navigate(1) }, onSettings = {
                                    model.preferencePage.value = it
                                    navigate(3)
                                })
                            1 -> {
                                val state by model.dashboard.collectAsStateWithLifecycle()
                                PeersScreen(state.peers, state.cidr, state.active)
                            }
                            2 -> NetworkConfiguration(model, importFile)
                            else -> AppPreferences(model, page == pager.settledPage, { navigate(2) }, importFile)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Overview(
    model: AppModel,
    onConnect: () -> Unit,
    onConfig: () -> Unit,
    onImport: () -> Unit,
    onPeers: () -> Unit,
    onSettings: (PreferencePage) -> Unit,
) {
    val state by model.dashboard.collectAsStateWithLifecycle()
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val draft by model.editor.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val saved = draft?.saved
    val needsReview = prefs.migrationReview.isNotEmpty()
    val setup = !prefs.requested && !state.active && !state.busy && saved?.text == ConfigCodec.template
    val action = when {
        prefs.requested -> ConnectionAction.STOP
        state.busy || state.active -> ConnectionAction.STOPPING
        needsReview -> ConnectionAction.REVIEW
        saved == null && busy -> ConnectionAction.LOADING
        saved == null -> ConnectionAction.RELOAD
        setup && draft?.dirty == true -> ConnectionAction.CONTINUE
        setup || saved.problem(prefs.connectionMode) != null -> ConnectionAction.CONFIGURE
        state.error.isNotBlank() -> ConnectionAction.RETRY
        else -> ConnectionAction.CONNECT
    }
    val phase = when (action) {
        ConnectionAction.CONFIGURE -> if (setup) "尚未配置" else "配置待检查"
        ConnectionAction.CONTINUE -> "配置未保存"
        ConnectionAction.REVIEW -> "待确认迁移"
        ConnectionAction.LOADING -> "读取配置中"
        ConnectionAction.RELOAD -> "读取配置失败"
        ConnectionAction.STOPPING -> "正在断开"
        else -> state.phase
    }
    val detail = when (action) {
        ConnectionAction.CONFIGURE -> if (setup) "填写组网名称和密钥，添加节点后即可连接。"
            else saved?.problem(prefs.connectionMode).orEmpty()
        ConnectionAction.CONTINUE -> "继续编辑草稿，保存后即可连接。"
        ConnectionAction.REVIEW -> "请先核对导入的模块配置和运行方式。"
        ConnectionAction.LOADING -> ""
        ConnectionAction.RELOAD -> "请重新读取本机的组网配置。"
        ConnectionAction.STOPPING -> "正在关闭连接并清理路由"
        else -> if (state.active && !state.busy) state.cidr.ifBlank { "等待虚拟 IPv4" } else state.detail
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("header") { OverviewHeader { onSettings(PreferencePage.APPEARANCE) } }
        item("connection") {
            ConnectionHero(phase, detail, prefs.connectionMode, state.active, state.busy, action,
                enabled = !busy || prefs.requested,
                onAction = when (action) {
                    ConnectionAction.REVIEW -> ({ onSettings(PreferencePage.BACKUP) })
                    ConnectionAction.CONFIGURE, ConnectionAction.CONTINUE -> onConfig
                    ConnectionAction.RELOAD -> model::reloadConfig
                    ConnectionAction.STOP -> model::stopConnection
                    else -> onConnect
                })
        }
        if (state.error.isNotBlank()) item("error") {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()) {
                Text(state.error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        if (state.active) {
            item("network") { ConnectionSummary(state, onPeers) }
            item("traffic") { TrafficPanel(state.samples, state.rxTotal, state.txTotal) }
        }
        item("mode") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GroupLabel("连接方式")
                ConnectionModePicker(model)
            }
        }
        if (setup && !needsReview) {
            item("import") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GroupLabel("已有配置")
                    SettingsCard(padding = 4.dp) {
                        PreferenceRow(Icons.Rounded.UploadFile, "导入 TOML 文件", "导入到草稿，检查后保存") {
                            if (!busy) onImport()
                        }
                        PreferenceRow(Icons.Rounded.FolderOpen, "从模块迁移", "导入旧模块的配置与备份") {
                            onSettings(PreferencePage.BACKUP)
                        }
                    }
                }
            }
        } else if (saved != null) {
            item("configuration") {
                SettingsCard(padding = 4.dp) {
                    PreferenceRow(Icons.Rounded.Tune, "管理组网配置",
                        if (draft?.dirty == true) "有未保存的修改" else "网络身份、节点和参数", onClick = onConfig)
                }
            }
        }
        if (state.active) {
            item("details") { ConnectionDetails(state) }
            if (state.excluded.isNotEmpty()) item("excluded") {
                SettingsCard {
                    Text("未接管的目标", fontWeight = FontWeight.SemiBold)
                    SmallNote("下列路由与本地网络重叠，或超出 IPv4 分流范围。")
                    SelectionContainer { Text(state.excluded.joinToString("、")) }
                }
            }
        }
    }
}

@Composable
private fun OverviewHeader(onAppearance: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.ic_connection), null, tint = colors.onPrimary,
            modifier = Modifier.background(colors.primary, RoundedCornerShape(15.dp)).padding(9.dp).size(26.dp))
        Column(Modifier.weight(1f)) {
            Text("TierNest", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() })
            Text("EasyTier 内核 v${BuildConfig.EASYTIER_VERSION}", style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant)
        }
        FilledTonalIconButton(onClick = onAppearance, colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = colors.surface.copy(alpha = 0.8f), contentColor = colors.onSurface)) {
            Icon(Icons.Rounded.Palette, "外观与动效", Modifier.size(22.dp))
        }
    }
}

@Composable
private fun ConnectionSummary(state: Dashboard, onPeers: () -> Unit) {
    val remoteCount = remember(state.peers) { state.peers.count { it.hops != 0 } }
    SettingsCard(padding = 14.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1.25f).padding(start = 4.dp)) {
                SmallNote("连接时长")
                Text(duration(state.uptimeSeconds), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Surface(onClick = onPeers, modifier = Modifier.weight(1f), color = Color.Transparent,
                shape = RoundedCornerShape(12.dp)) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        SmallNote("可见节点")
                        Text(remoteCount.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun ConnectionDetails(state: Dashboard) {
    val clock = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()) }
    SettingsCard {
        SectionTitle(Icons.Rounded.Lan, "网络详情")
        DetailLine("虚拟地址", state.cidr.ifBlank { "未分配" })
        DetailLine("当前网络", state.underlay)
        DetailLine("组网路由", "${state.routeCount} 个目标")
        if (state.table.isNotBlank()) DetailLine("策略路由", "表 ${state.table} · 优先级 ${state.priority}")
        if (state.connectionMode == ConnectionMode.ROOT) DetailLine("系统 VPN", if (state.vpn) "已检测到" else "未检测到")
        if (state.updatedAt > 0) DetailLine("数据更新", clock.format(java.util.Date(state.updatedAt)))
    }
}

@Composable
private fun TrafficPanel(samples: List<Pair<Float, Float>>, rx: Long, tx: Long) {
    val current = samples.lastOrNull()
    val colors = MaterialTheme.colorScheme
    SettingsCard {
        if (LocalDensity.current.fontScale >= 1.4f) {
            TrafficValue("接收", Icons.Rounded.ArrowDownward, colors.primary, current?.first, rx)
            TrafficValue("发送", Icons.Rounded.ArrowUpward, colors.tertiary, current?.second, tx)
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TrafficValue("接收", Icons.Rounded.ArrowDownward, colors.primary, current?.first, rx, Modifier.weight(1f))
                TrafficValue("发送", Icons.Rounded.ArrowUpward, colors.tertiary, current?.second, tx, Modifier.weight(1f))
            }
        }
        if (samples.size >= 2) TrafficChart(samples)
        else Box(Modifier.fillMaxWidth().heightIn(min = 76.dp), contentAlignment = Alignment.Center) {
            SmallNote("正在采集流量数据…")
        }
    }
}

@Composable
private fun TrafficValue(label: String, icon: ImageVector, tint: Color, speed: Float?, total: Long, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
            Text(label, color = tint, style = MaterialTheme.typography.labelLarge)
        }
        Text(speed?.let(::rate) ?: "—", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        SmallNote("累计 ${bytes(total)}")
    }
}

private fun rate(value: Float): String = when {
    value >= 1024 * 1024 -> "%.1f MiB/s".format(value / (1024 * 1024))
    value >= 1024 -> "%.1f KiB/s".format(value / 1024)
    else -> "%.0f B/s".format(value)
}

@Composable
private fun TrafficChart(samples: List<Pair<Float, Float>>) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    Spacer(Modifier.fillMaxWidth().height(76.dp).padding(vertical = 2.dp)
        .semantics { contentDescription = "最近的接收与发送速率曲线" }.drawWithCache {
            val receive = Path()
            val transmit = Path()
            val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
            val peak = max(1024f, samples.maxOf { max(it.first, it.second) }) * 1.1f
            val spacing = size.width / samples.lastIndex
            samples.forEachIndexed { index, sample ->
                val position = index * spacing
                val incoming = size.height * (1f - sample.first / peak)
                val outgoing = size.height * (1f - sample.second / peak)
                if (index == 0) {
                    receive.moveTo(position, incoming)
                    transmit.moveTo(position, outgoing)
                } else {
                    receive.lineTo(position, incoming)
                    transmit.lineTo(position, outgoing)
                }
            }
            val area = Path().apply {
                addPath(receive)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            val fill = Brush.verticalGradient(listOf(primary.copy(alpha = 0.18f), Color.Transparent))
            onDrawBehind {
                for (line in 1..3) {
                    val height = size.height * line / 4
                    drawLine(grid, Offset(0f, height), Offset(size.width, height), 1f)
                }
                drawPath(area, fill)
                drawPath(receive, primary, style = stroke)
                drawPath(transmit, secondary, style = stroke)
            }
        })
}

@Composable internal fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, modifier = Modifier.weight(0.8f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer(Modifier.weight(1.2f)) {
            Text(value, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
        }
    }
}

internal fun bytes(value: Long): String = when {
    value >= 1024L * 1024 * 1024 -> "%.2f GiB".format(value / (1024.0 * 1024 * 1024))
    value >= 1024L * 1024 -> "%.1f MiB".format(value / (1024.0 * 1024))
    value >= 1024 -> "%.1f KiB".format(value / 1024.0)
    else -> "$value B"
}

private fun duration(seconds: Long) = "%02d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
