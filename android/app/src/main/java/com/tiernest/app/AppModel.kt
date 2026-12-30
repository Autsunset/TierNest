package com.tiernest.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tiernest.app.data.*
import com.tiernest.app.service.ConnectionService
import com.tiernest.app.service.HomeDetector
import com.tiernest.app.engine.NativeVpn
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class AppModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TierNestApp
    val dashboard = app.dashboard
    val prefs = MutableStateFlow(app.store.load())
    val editor = MutableStateFlow<ConfigDraft?>(null)
    val editorError = MutableStateFlow("")
    val homeError = MutableStateFlow("")
    val deviceName = flow { emit(withContext(Dispatchers.IO) { DeviceName.current(app) }) }
    val diagnosticLogging = app.diagnostics.enabled
    val diagnosticStorageError = app.diagnostics.storageError

    fun setDiagnosticLogging(enabled: Boolean) = task { app.diagnostics.setEnabled(enabled) }
    fun clearDiagnostics() = task { app.diagnostics.clear(); message.value = "本机诊断日志已清空" }
    fun exportDiagnostics(uri: android.net.Uri) = task {
        val report = app.diagnostics.report().toByteArray(Charsets.UTF_8)
        app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(report) } ?: error("无法写入诊断文件")
        message.value = "诊断日志已导出，可从文件管理器发送"
    }
    fun diagnosticExportUnavailable(error: Exception) {
        app.diagnostics.event(com.tiernest.app.diagnostics.LogEvent.OPERATION_FAILED, error)
        message.value = "系统无法打开保存界面，请检查系统文件管理器是否可用"
    }
    val preferencePage = MutableStateFlow(com.tiernest.app.ui.PreferencePage.HOME)
    var selectedPage = 0
    val busy = MutableStateFlow(false)
    val message = MutableStateFlow("")
    val storagePermissionNeeded = MutableStateFlow(false)
    private var pendingStorageTask: (suspend () -> Unit)? = null
    private val writes = Mutex()
    private val preferenceWrites = Mutex()
    private var preferenceRevision = 0L
    private var tabChange: Job? = null
    init {
        viewModelScope.launch { app.store.requested.collect { requested -> prefs.update { it.copy(requested = requested) } } }
        reloadConfig()
    }

    fun reloadPreferences() { prefs.update { it.copy(requested = app.store.load().requested) } }
    fun refreshConnection() {
        ConnectionService.refreshFromUserAction(app)
        reloadPreferences()
    }
    fun preference(change: (Preferences) -> Preferences) {
        val current = prefs.value
        val updated = change(current)
        if (updated == current) return
        val revision = ++preferenceRevision
        prefs.value = updated // Immediate visual feedback; fsync stays off the UI thread.
        viewModelScope.launch {
            try {
                // Acquire on the main dispatcher before dispatching IO so rapid
                // selections are persisted in the same order they were made.
                val (old, next) = preferenceWrites.withLock { withContext(Dispatchers.IO) {
                    val old = app.store.load()
                    old to app.store.update(change)
                } }
                if (revision == preferenceRevision) prefs.value = next.copy(requested = app.store.requested.value)
                if (old.screenSuspend != next.screenSuspend || old.automatic != next.automatic || old.homes != next.homes ||
                    old.detection != next.detection || old.interval != next.interval ||
                    old.hotspotAccess != next.hotspotAccess) ConnectionService.settingsChanged(app)
            } catch (error: Exception) {
                app.diagnostics.event(com.tiernest.app.diagnostics.LogEvent.SETTINGS_FAILED, error)
                if (revision == preferenceRevision) prefs.value = app.store.load()
                message.value = error.message ?: "设置保存失败"
            }
        }
    }

    fun stopConnection() {
        ConnectionService.request(app, false)
        reloadPreferences()
    }
    fun canConnect(): Boolean = runCatching {
        check(!busy.value) { "请等待当前操作完成" }
        check(prefs.value.migrationReview.isEmpty()) { "请先在设置中检查导入配置" }
        val saved = checkNotNull(editor.value?.saved) { "请先读取组网配置" }
        saved.problem(app.store.load().connectionMode)?.let { error(it) }
    }.onFailure { message.value = it.message ?: "请先配置网络" }.isSuccess
    fun startConnection() {
        if (!app.store.load().requested && canConnect()) ConnectionService.request(app, true)
        reloadPreferences()
    }

    fun chooseConnectionMode(mode: ConnectionMode) = task {
        withContext(Dispatchers.Main) { ConnectionService.request(app, false) }
        prefs.value = app.store.update { it.copy(connectionMode = mode, requested = false) }
        message.value = "已选择${mode.label}，点击连接后生效"
    }

    private suspend fun validateConfiguration(text: String): ConfigSnapshot {
        val mode = app.store.load().connectionMode
        val form = if (mode == ConnectionMode.ROOT) app.engine.validate(text)
        else withContext(Dispatchers.IO) {
            val prepared = ConfigCodec.prepare(text, mode, DeviceName.current(app))
            NativeVpn.validate(prepared.text)
            prepared.form
        }
        return ConfigSnapshot(text, form)
    }

    private suspend fun backupConfiguration(text: String): String =
        if (app.store.load().connectionMode == ConnectionMode.ROOT) app.engine.backup(text) else app.backups.create(text)

    fun task(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { writes.withLock { block() } } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: BackupPermissionRequiredException) {
                // The backup is a prerequisite: no configuration write has
                // happened. Keep this user action until Android answers.
                pendingStorageTask = block
                storagePermissionNeeded.value = true
            }
            catch (error: Exception) {
                app.diagnostics.event(com.tiernest.app.diagnostics.LogEvent.OPERATION_FAILED, error)
                message.value = error.message ?: "操作失败"
            }
            finally { busy.value = pendingStorageTask != null }
        }
    }

    fun consumeStoragePermissionRequest(): Boolean {
        if (!storagePermissionNeeded.value || pendingStorageTask == null) return false
        storagePermissionNeeded.value = false
        return true
    }

    fun onStoragePermissionResult(granted: Boolean) {
        val action = pendingStorageTask ?: return
        pendingStorageTask = null
        storagePermissionNeeded.value = false
        busy.value = false
        if (granted) task(action)
        else message.value = "未允许文件访问，未创建备份，原配置保留；可在系统设置授权后重试"
    }

    fun editForm(change: (NetworkForm) -> NetworkForm) { editor.update { it?.edit(change) }; editorError.value = "" }
    fun editSource(text: String) { editor.update { it?.editText(text) }; editorError.value = "" }
    fun editEntry(group: String, old: String, replacement: String?, index: Int): Boolean = runCatching {
        editor.update { checkNotNull(it).editEntry(group, old, replacement, index) }; editorError.value = ""
    }.onFailure { editorError.value = it.message ?: "修改失败" }.isSuccess
    fun selectConfigTab(tab: ConfigTab) {
        tabChange?.cancel()
        val draft = editor.value ?: return
        if (draft.tab == tab) return
        tabChange = viewModelScope.launch {
            try {
                // Parsing and encoding a large source document can span several
                // frames. A newer edit or save must win over a late conversion.
                val convert = (tab == ConfigTab.SOURCE && draft.form != draft.documentForm) ||
                    (draft.tab == ConfigTab.SOURCE && draft.documentForm == null)
                val next = if (convert) withContext(Dispatchers.Default) { draft.select(tab) } else draft.select(tab)
                if (editor.compareAndSet(draft, next)) editorError.value = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (editor.value === draft) editorError.value = error.message ?: "无法切换配置视图"
            }
        }
    }
    fun reloadConfig() {
        val revision = editor.value?.revision
        task {
            val loaded = ConfigDraft.load(app.store.readConfig())
            editor.update { draft ->
                if (draft == null || revision == null) loaded
                else draft.acknowledge(loaded.saved, revision)
            }
            editorError.value = ""
        }
    }
    fun importDraft(snapshot: ConfigSnapshot) {
        editor.update { checkNotNull(it).withImport(snapshot) }
        editorError.value = ""; message.value = "已导入到草稿，保存后生效"
    }
    fun validateDraft() {
        val snapshot = editor.value ?: return
        task {
            try {
                validateConfiguration(snapshot.payload())
                if (editor.value?.revision == snapshot.revision) {
                    editorError.value = ""
                    message.value = "配置验证通过"
                }
            } catch (error: Exception) {
                if (editor.value?.revision == snapshot.revision) editorError.value = error.message ?: "配置校验失败"
                throw error
            }
        }
    }
    fun saveDraft(reconnect: Boolean = false) {
        val snapshot = editor.value ?: return
        task { save(snapshot, reconnect) }
    }
    private suspend fun save(snapshot: ConfigDraft, reconnect: Boolean) {
        try {
            val text = snapshot.payload()
            val validated = validateConfiguration(text)
            val old = app.store.readConfig()
            if (old != ConfigCodec.template && old != text) backupConfiguration(old)
            app.store.writeConfig(text)
            editor.update { it?.acknowledge(validated, snapshot.revision) }
            editorError.value = ""
            message.value = "配置已保存${if (app.store.load().requested) "，重新连接后生效" else ""}"
            if (reconnect) withContext(Dispatchers.Main) {
                if (app.store.load().requested) {
                    ConnectionService.reconnect(app)
                    message.value = "配置已保存，按当前运行方式重新应用"
                }
            }
        } catch (error: Exception) {
            if (editor.value?.revision == snapshot.revision) editorError.value = error.message ?: "保存失败"
            throw error
        }
    }

    fun backup() = task { message.value = "备份已保存：${backupConfiguration(app.store.readConfig())}" }

    fun learnHome(target: String, port: String, expectedId: String? = null, onSaved: () -> Unit = {}) = task {
        homeError.value = ""
        try {
        check(app.store.load().connectionMode == ConnectionMode.ROOT) { "家庭网关识别目前用于 Root 模式" }
        val record = HomeDetector(app).learn(target.trim(), port.toIntOrNull() ?: error("请输入有效端口"))
        check(expectedId == null || expectedId == record.id) { "当前 Wi-Fi 与该记录不同，请先连接此家庭网络" }
        prefs.value = app.store.update { it.copy(homes = it.homes.filterNot { h -> h.id == record.id } + record) }
        message.value = "已验证并记住当前 Wi-Fi"
        withContext(Dispatchers.Main) { ConnectionService.settingsChanged(app); onSaved() }
        } catch (error: Exception) { homeError.value = error.message ?: "验证失败"; throw error }
    }

    fun importModule() = task {
        check(app.store.load().connectionMode == ConnectionMode.ROOT) { "读取模块配置需要先选择 Root 模式" }
        check(!app.store.load().requested) { "请先断开 App 连接" }
        val revision = editor.value?.revision
        val backup = app.engine.importModule()
        val source = File(app.engine.stage, "import")
        val file = File(source, "config/config.toml")
        check(file.length() <= ConfigCodec.MAX_BYTES) { "模块配置超过大小限制" }
        val text = file.readText()
        val imported = ConfigCodec.snapshot(text)
        val old = app.store.readConfig()
        if (old != ConfigCodec.template) app.engine.backup(old)
        // Keep the complete snapshot independent of future engine asset updates.
        val archive = File(app.filesDir, "legacy/${System.currentTimeMillis()}")
        check(source.copyRecursively(archive)) { "本地迁移快照保存失败" }
        val configDir = File(source, "config")
        fun original(name: String) = File(configDir, name).takeIf { it.isFile }?.readText().orEmpty()
        val detection = LegacyImport.fields(original("home-detection.conf"))
        val hasArgs = File(configDir, "command_args").length() > 0
        val review = buildString {
            append("已备份原 TOML、参数、路由与热点偏好、家庭网络和停止状态。原模块未停用。\n")
            append("App 使用独立的 IPv4 目标路由、tiernest0 和本机 RPC；原路由策略与热点功能不会自动转换。\n")
            if (hasArgs) append("原模块使用 command_args：参数原文已保留，请先在配置页手动转换成等效 TOML，再确认。\n")
            append("请先在原模块中停止服务，再到 Root 管理器停用模块。确认后只改变 App 的运行选择，备份原件保留。")
        }
        // A tile can issue a new request while the snapshot is being copied.
        // Reassert stop through the service before committing imported state.
        withContext(Dispatchers.Main) { ConnectionService.request(app, false) }
        val oldPrefs = app.store.load()
        val importedPrefs = oldPrefs.copy(
            requested = false,
            automatic = original("service-mode.state").trim() == "auto",
            detection = if (detection["mode"] == "event") DetectionMode.EVENT else DetectionMode.HTTP,
            interval = detection["interval"]?.toIntOrNull()?.takeIf { n -> n > 0 } ?: 30,
            homes = LegacyImport.homes(original("home-network.conf")),
            migrationReview = review,
        )
        try {
            ModuleImportCommit.commit(
                oldConfig = old,
                newConfig = text,
                oldPrefs = oldPrefs,
                newPrefs = importedPrefs,
                writeConfig = app.store::writeConfig,
                writePrefs = app.store::update,
            )
            prefs.value = app.store.load()
            editor.update { current ->
                if (current == null || revision == null) ConfigDraft.from(imported)
                else current.acknowledge(imported, revision)
            }
            message.value = "已导入并保持断开。备份：$backup；请在设置中检查迁移说明。"
        } catch (error: Throwable) {
            prefs.value = app.store.load()
            throw error
        }
    }
}

object LegacyImport {
    fun fields(text: String) = text.lines().filter { '=' in it && !it.trimStart().startsWith('#') }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

    fun homes(text: String): List<HomeNetwork> {
        val rows = text.lines().filter { it.startsWith("network=") }.map { it.substringAfter('=') }
        val values = fields(text)
        val records = rows.ifEmpty {
            if (listOf("interface", "gateway", "mac", "target", "port").all { it in values })
                listOf(listOf("interface", "gateway", "mac", "target", "port").joinToString("|") { values[it].orEmpty() })
            else emptyList()
        }
        return records.mapNotNull {
            val p = it.split('|')
            if (p.size != 5 || !WifiIdentity.iface.matches(p[0]) || RoutePlanner.cidr(p[1]) == null ||
                !WifiIdentity.mac.matches(p[2]) || RoutePlanner.cidr(p[3]) == null ||
                (p[4].toIntOrNull() ?: 0) !in 1..65535) null
            else HomeNetwork(p[0], p[1], p[2], p[3], p[4].toInt())
        }
    }
}
