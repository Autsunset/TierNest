package com.tiernest.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tiernest.app.AppModel
import com.tiernest.app.data.*
import kotlinx.coroutines.launch

private val configTabs = ConfigTab.entries.map { it.label }

@OptIn(ExperimentalLayoutApi::class)
@Composable fun NetworkConfiguration(model: AppModel, onImport: () -> Unit) {
    val current by model.editor.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val draft = current
    if (draft == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator()
            else OutlinedButton(onClick = model::reloadConfig) { Text("重新读取配置") }
        }
        return
    }
    val error by model.editorError.collectAsStateWithLifecycle()
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val scrollStates = ConfigTab.entries.map { rememberLazyListState() }
    var showProblem by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<EndpointEdit?>(null) }
    val form = draft.form
    fun problem() = if (draft.tab == ConfigTab.SOURCE) null
        else form.problem(prefs.connectionMode, mtuEdited = form.mtu != draft.documentForm?.mtu)
    val issue = if (showProblem) problem() else null

    fun select(tab: ConfigTab) {
        focus.clearFocus()
        model.selectConfigTab(tab)
    }

    fun submit(action: () -> Unit) {
        focus.clearFocus()
        val failure = problem()
        showProblem = failure != null
        if (failure == null) {
            action()
            return
        }
        val tab = if (failure == FormProblem.MTU) ConfigTab.FEATURES else ConfigTab.IDENTITY
        select(tab)
        val item = if (failure == FormProblem.ADDRESS || failure == FormProblem.UNSAFE_ADDRESS) 1 else 0
        scope.launch { scrollStates[tab.ordinal].scrollToItem(item) }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The pager already consumes the keyboard inset. Give the remaining
        // space to the fields on small screens and in landscape.
        val showHeader = maxHeight >= 440.dp
        val showActions = maxHeight >= 250.dp || !WindowInsets.isImeVisible
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                ConfigHeader(draft, prefs.connectionMode, busy, showHeader, ::select, onImport, model::backup, model::reloadConfig) {
                    submit(model::validateDraft)
                }
            }
            if (error.isNotBlank()) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(error, Modifier.weight(1f).heightIn(max = 84.dp).verticalScroll(rememberScrollState())
                            .padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = { model.editorError.value = "" }) { Icon(Icons.Rounded.Close, "收起错误") }
                    }
                }
            }
            if (draft.tab == ConfigTab.SOURCE) {
                TomlEditor(draft.document, model::editSource, Modifier.weight(1f))
            } else {
                LazyColumn(Modifier.weight(1f), state = scrollStates[draft.tab.ordinal],
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    when (draft.tab) {
                        ConfigTab.IDENTITY -> {
                            item("identity") { IdentityFields(form, issue, model::editForm) }
                            item("device") {
                                val systemName by model.deviceName.collectAsStateWithLifecycle(initialValue = "")
                                DeviceFields(form, systemName, issue, model::editForm)
                            }
                            item("next") {
                                TextButton(onClick = { select(ConfigTab.ENDPOINTS) }, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (form.peers.isBlank()) "添加对等节点" else "管理节点与共享子网")
                                    Spacer(Modifier.width(8.dp))
                                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(18.dp))
                                }
                            }
                        }
                        ConfigTab.ENDPOINTS -> endpointGroups(form, model, onEdit = { edit = it })
                        ConfigTab.FEATURES -> {
                            item("interface") {
                                SettingsCard {
                                    SectionTitle(Icons.Rounded.Tune, "实例与网卡")
                                    EditorField("实例名称", form.instanceName,
                                        { value -> model.editForm { it.copy(instanceName = value) } }, placeholder = "tiernest")
                                    EditorField("MTU", form.mtu, { value -> model.editForm { it.copy(mtu = value) } },
                                        "576–9000，默认 1380", number = true, error = issue?.takeIf { it == FormProblem.MTU })
                                    SmallNote(if (prefs.connectionMode == ConnectionMode.ROOT) "Root 使用 tiernest0 网卡和本机 RPC。"
                                        else "VPN 网卡和出口由 Android 管理，内核在应用内运行。")
                                }
                            }
                            item("transport") {
                                FeatureGroup(Icons.Rounded.SwapVert, "连接与传输", transportOptions, form, prefs.connectionMode, model::editForm)
                            }
                            item("advanced") {
                                FeatureGroup(Icons.Rounded.Settings, "高级选项", advancedOptions, form, prefs.connectionMode, model::editForm)
                            }
                        }
                        ConfigTab.SOURCE -> Unit
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (showActions) {
                ConfigActions(busy, draft.dirty, prefs.requested, onValidate = { submit(model::validateDraft) },
                    onSave = { reconnect -> submit { model.saveDraft(reconnect) } })
            }
        }
    }
    edit?.let { current ->
        EndpointDialog(current, form, model) { edit = null }
    }
}

@Composable private fun ConfigHeader(draft: ConfigDraft, mode: ConnectionMode, busy: Boolean, showTitle: Boolean,
                                     select: (ConfigTab) -> Unit, onImport: () -> Unit,
                                     onBackup: () -> Unit, onReload: () -> Unit, onValidate: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(false) }
    val status = when {
        draft.dirty -> "有未保存的修改"
        draft.saved.text == ConfigCodec.template -> "尚未配置"
        else -> "已保存"
    }
    val actions: @Composable () -> Unit = {
        if (showTitle) IconButton(onClick = onImport, enabled = !busy) { Icon(Icons.Rounded.FolderOpen, "导入 TOML 文件") }
        Box {
            IconButton(onClick = { menu = true }, enabled = !busy) { Icon(Icons.Rounded.MoreVert, "配置操作") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (!showTitle) DropdownMenuItem(text = { Text("导入 TOML 文件") }, onClick = { menu = false; onImport() })
                DropdownMenuItem(text = { Text("验证配置") }, onClick = { menu = false; onValidate() })
                DropdownMenuItem(text = { Text("备份已保存配置") }, onClick = { menu = false; onBackup() })
                DropdownMenuItem(text = { Text("重新加载") }, onClick = {
                    menu = false
                    if (draft.dirty) reload = true else onReload()
                })
            }
        }
    }
    if (showTitle) {
        SettingsHeader("组网配置", "${mode.label} · $status", trailing = actions)
        ChoiceStrip(configTabs, draft.tab.ordinal, { select(ConfigTab.entries[it]) })
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChoiceStrip(configTabs, draft.tab.ordinal, { select(ConfigTab.entries[it]) }, Modifier.weight(1f))
            actions()
        }
    }
    if (reload) AlertDialog(onDismissRequest = { reload = false }, title = { Text("重新加载配置？") },
        text = { Text("未保存的修改将被丢弃。") },
        confirmButton = { TextButton(onClick = { onReload(); reload = false }) { Text("重新加载") } },
        dismissButton = { TextButton(onClick = { reload = false }) { Text("取消") } })
}

@Composable private fun ConfigActions(busy: Boolean, dirty: Boolean, requested: Boolean,
                                      onValidate: () -> Unit, onSave: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { if (requested) onSave(false) else onValidate() },
            enabled = !busy && (!requested || dirty), modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            contentPadding = PaddingValues(8.dp)) {
            Text(if (requested) "仅保存" else "验证")
        }
        Button(onClick = { onSave(requested) }, enabled = !busy && (dirty || requested),
            modifier = Modifier.weight(1.85f).heightIn(min = 48.dp), contentPadding = PaddingValues(8.dp)) {
            Icon(Icons.Rounded.Save, null, Modifier.size(19.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (requested) "保存并应用" else "保存配置")
        }
    }
}

@Composable internal fun SectionTitle(icon: ImageVector, title: String) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, tint = colors.primary, modifier = Modifier
            .background(colors.primary.copy(alpha = 0.1f), RoundedCornerShape(11.dp)).padding(7.dp).size(19.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable private fun IdentityFields(form: NetworkForm, issue: FormProblem?, edit: ((NetworkForm) -> NetworkForm) -> Unit) {
    SettingsCard {
        SectionTitle(Icons.Rounded.Hub, "网络身份")
        EditorField("组网名称", form.name, { text -> edit { it.copy(name = text) } }, placeholder = "输入网络名称",
            error = issue?.takeIf { it == FormProblem.NAME }, next = true)
        EditorField("组网密钥", form.secret, { text -> edit { it.copy(secret = text) } },
            placeholder = if (form.hasCredential) "留空使用已有凭证" else "输入网络密钥",
            password = true, error = issue?.takeIf { it == FormProblem.SECRET })
        SmallNote(if (form.hasCredential) "已配置凭证，组网密钥可留空。" else "同一网络中的设备需使用相同的名称和密钥。")
    }
}

@Composable private fun DeviceFields(form: NetworkForm, systemName: String, issue: FormProblem?,
                                     edit: ((NetworkForm) -> NetworkForm) -> Unit) {
    val addressError = issue?.takeIf { it == FormProblem.ADDRESS || it == FormProblem.UNSAFE_ADDRESS }
    SettingsCard {
        SectionTitle(Icons.Rounded.Devices, "本机设置")
        EditorField("设备名称", form.hostname, { text -> edit { it.copy(hostname = text) } },
            hint = if (form.hostname.isBlank() && systemName.isNotBlank()) "自动使用 $systemName" else "", placeholder = systemName)
        PreferenceSwitch("自动分配 IPv4", if (form.dhcp) "通过 DHCP 获取虚拟地址" else "手动指定虚拟地址", form.dhcp) { value ->
            edit { it.copy(dhcp = value) }
        }
        if (!form.dhcp || addressError != null) {
            EditorField("虚拟 IPv4 / CIDR", form.ipv4, { text -> edit { it.copy(ipv4 = text) } },
                placeholder = "10.77.0.2/24", mono = true, error = addressError)
        }
    }
}

@Composable private fun TomlEditor(text: String, onChange: (String) -> Unit, modifier: Modifier) {
    val lines = remember(text) { text.count { it == '\n' } + 1 }
    OutlinedTextField(text, onChange, modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
        label = { Text("TOML 源码 · $lines 行") },
        shape = RoundedCornerShape(18.dp),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.74f),
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
}

private data class Feature(val key: String, val title: String, val hint: String)

private val transportOptions = listOf(
    Feature("enable_encryption", "数据加密", "保护节点之间的组网数据"),
    Feature("enable_ipv6", "IPv6 传输", "通过 IPv6 连接节点和打洞"),
    Feature("latency_first", "延迟优先", "优先选择时延较低的传输路径"),
    Feature("disable_p2p", "纯中继模式", "禁用 P2P 直连，使用中继路径"),
    Feature("bind_device", "绑定物理网卡", "将传输套接字绑定到出口设备"),
    Feature("private_mode", "私有模式", "限制其他网络通过本机中继"),
)
private val advancedOptions = listOf(
    Feature("disable_udp_hole_punching", "禁用 UDP 打洞", "关闭 UDP NAT 穿透"),
    Feature("disable_tcp_hole_punching", "禁用 TCP 打洞", "关闭 TCP NAT 穿透"),
    Feature("enable_kcp_proxy", "KCP TCP 代理", "实验性传输选项，按需启用"),
    Feature("use_smoltcp", "用户态 TCP 栈", "代理和 KCP 的兼容选项"),
)

@Composable private fun FeatureGroup(icon: ImageVector, title: String, options: List<Feature>, form: NetworkForm, mode: ConnectionMode,
                                     edit: ((NetworkForm) -> NetworkForm) -> Unit) {
    SettingsCard {
        SectionTitle(icon, title)
        Column {
            for ((key, label, hint) in options) {
                if (key == "bind_device" && mode == ConnectionMode.VPN) continue
                PreferenceSwitch(label, hint, form.features.getValue(key)) { value ->
                    edit { it.copy(features = it.features + (key to value)) }
                }
                if (key == "use_smoltcp" && form.features["enable_kcp_proxy"] == true && form.features[key] != true) {
                    SmallNote("KCP 未搭配用户态 TCP 栈，部分定制内核可能出现 Ping 正常、TCP 超时。", error = true)
                }
            }
        }
    }
}

@Composable fun EditorField(
    label: String, value: String, onChange: (String) -> Unit, hint: String = "",
    number: Boolean = false, mono: Boolean = false, placeholder: String = "",
    password: Boolean = false, error: FormProblem? = null, next: Boolean = false,
) {
    var visible by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val help = error?.message ?: hint
    val type = when {
        password -> KeyboardType.Password
        number -> KeyboardType.Number
        mono -> KeyboardType.Ascii
        else -> KeyboardType.Text
    }
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        placeholder = if (placeholder.isBlank()) null else ({ Text(placeholder) }),
        supportingText = if (help.isBlank()) null else ({ Text(help) }),
        isError = error != null, shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = colors.surface.copy(alpha = 0.66f),
            focusedContainerColor = colors.surface, unfocusedBorderColor = colors.outlineVariant),
        keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false,
            imeAction = if (next) ImeAction.Next else ImeAction.Done),
        visualTransformation = if (password && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (!password) null else ({
            IconButton(onClick = { visible = !visible }) {
                Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    if (visible) "隐藏密钥" else "显示密钥")
            }
        }),
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default))
}
