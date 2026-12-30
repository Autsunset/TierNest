package com.tiernest.app.service

import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.tiernest.app.MainActivity
import com.tiernest.app.R
import com.tiernest.app.TierNestApp
import com.tiernest.app.data.ConfigCodec
import com.tiernest.app.data.ConnectionMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

class ConnectionTile : TileService() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var listening: Job? = null
    private var checking: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        ConnectionService.refreshFromUserAction(this)
        listening?.cancel()
        val app = application as TierNestApp
        listening = scope.launch {
            val tileIcon = Icon.createWithResource(this@ConnectionTile, R.drawable.ic_connection)
            // Traffic and topology samples don't change the quick settings tile.
            combine(app.store.requested, app.dashboard) { requested, dashboard ->
                requested to dashboard.phase
            }.distinctUntilChanged().collect { (requested, phase) ->
                qsTile?.apply {
                    icon = tileIcon
                    this.state = if (requested) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    if (Build.VERSION.SDK_INT >= 29) subtitle = phase
                    updateTile()
                }
            }
        }
    }
    override fun onStopListening() { listening?.cancel(); super.onStopListening() }
    override fun onClick() {
        super.onClick()
        if (isLocked) { unlockAndRun { toggle() }; return }
        toggle()
    }

    private fun toggle() {
        val app = application as TierNestApp
        ConnectionService.refreshFromUserAction(this)
        val prefs = app.store.load()
        if (prefs.requested || checking?.isActive == true) {
            checking?.cancel()
            ConnectionService.request(this, false)
            return
        }
        val needsPermission = prefs.connectionMode == ConnectionMode.VPN && VpnService.prepare(this) != null
        if (needsPermission || prefs.migrationReview.isNotEmpty()) {
            if (needsPermission) app.dashboard.value = app.dashboard.value.copy(detail = "首次连接请在 App 中授权系统 VPN")
            openApp()
            return
        }
        checking = scope.launch {
            val ready = withContext(Dispatchers.IO) {
                runCatching { ConfigCodec.snapshot(app.store.readConfig()).problem(prefs.connectionMode) == null }
                    .getOrDefault(false)
            }
            // Each committed preference write replaces the cached snapshot.
            // A newer stop or mode change takes precedence over this click.
            if (app.store.load() !== prefs) return@launch
            if (ready) ConnectionService.request(this@ConnectionTile, true) else openApp()
        }
    }

    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated") // PendingIntent overload only exists on API 34+.
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else { @Suppress("DEPRECATION") startActivityAndCollapse(intent) }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
