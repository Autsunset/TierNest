package com.tiernest.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.app.Activity
import android.net.VpnService
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.core.view.WindowCompat
import com.tiernest.app.data.ColorMode
import com.tiernest.app.data.ConnectionMode
import com.tiernest.app.ui.TierNestTheme
import com.tiernest.app.ui.TierNestScreen

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()
    private var pendingStart = false
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (pendingStart) { pendingStart = false; authorizeAndConnect() }
    }
    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && model.prefs.value.connectionMode == ConnectionMode.VPN) model.startConnection()
        else model.message.value = "未授权 VPN，保持未连接"
    }
    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        model.onStoragePermissionResult(granted)
    }
    private fun requestConnection() {
        if (model.prefs.value.requested) return
        if (!model.canConnect()) return
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingStart = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else authorizeAndConnect()
    }
    private fun authorizeAndConnect() {
        if (!model.canConnect()) return
        if (model.prefs.value.connectionMode == ConnectionMode.VPN) {
            val intent = VpnService.prepare(this)
            if (intent != null) { vpnPermission.launch(intent); return }
        }
        model.startConnection()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // On API 26–28 the default navigation scrim follows the system even
        // when the user explicitly chooses a different app appearance.
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(
            android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        setContent {
            val prefs by model.prefs.collectAsStateWithLifecycle()
            val storagePermissionNeeded by model.storagePermissionNeeded.collectAsStateWithLifecycle()
            LaunchedEffect(storagePermissionNeeded) {
                if (storagePermissionNeeded && model.consumeStoragePermissionRequest()) {
                    try { storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
                    catch (_: Exception) { model.onStoragePermissionResult(false) }
                }
            }
            val pager = androidx.compose.foundation.pager.rememberPagerState(initialPage = model.selectedPage) { 4 }
            val dark = when (prefs.colors) { ColorMode.SYSTEM -> isSystemInDarkTheme(); ColorMode.DARK -> true; ColorMode.LIGHT -> false }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            TierNestTheme(prefs) { TierNestScreen(model, pager, ::requestConnection) }
        }
    }
    override fun onStart() {
        super.onStart()
        (application as TierNestApp).apply { uiVisible.value = true; diagnostics.event(com.tiernest.app.diagnostics.LogEvent.UI_ENTER) }
        model.refreshConnection()
    }
    override fun onStop() {
        (application as TierNestApp).apply { uiVisible.value = false; diagnostics.event(com.tiernest.app.diagnostics.LogEvent.UI_LEAVE) }
        super.onStop()
    }
}
