package com.tiernest.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tiernest.app.AppModel
import com.tiernest.app.data.ConnectionMode

@Composable fun ConnectionModePicker(model: AppModel) {
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<ConnectionMode?>(null) }
    fun select(mode: ConnectionMode) {
        if (!busy && prefs.connectionMode != mode) {
            if (prefs.requested) pending = mode else model.chooseConnectionMode(mode)
        }
    }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        if (fontScale >= 1.3f || maxWidth < 300.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ConnectionMode.entries.forEach { mode ->
                    ModeOption(mode, prefs.connectionMode == mode, !busy, { select(mode) }, Modifier.fillMaxWidth())
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ConnectionMode.entries.forEach { mode ->
                    ModeOption(mode, prefs.connectionMode == mode, !busy, { select(mode) }, Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
    pending?.let { mode -> AlertDialog(onDismissRequest = { pending = null }, title = { Text("切换到${mode.label}？") },
        text = { Text("会先断开当前连接，保留配置。切换后由你重新连接。VPN 模式会使用系统 VPN 槽位。") },
        confirmButton = { TextButton(onClick = { model.chooseConnectionMode(mode); pending = null }) { Text("断开并切换") } },
        dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } }) }
}

@Composable
private fun ModeOption(mode: ConnectionMode, selected: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(selected = selected, onClick = onClick, modifier = modifier, enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        color = if (selected) colors.primaryContainer else colors.surfaceContainerLow,
        contentColor = if (selected) colors.onPrimaryContainer else colors.onSurface,
        border = BorderStroke(1.dp, if (selected) colors.primary.copy(alpha = 0.65f) else colors.outlineVariant.copy(alpha = 0.4f))) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (mode == ConnectionMode.ROOT) Icons.Rounded.Shield else Icons.Rounded.VpnKey, null,
                tint = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant, modifier = Modifier.size(21.dp))
            Column {
                Text(mode.label, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, style = MaterialTheme.typography.titleSmall)
                Text(if (mode == ConnectionMode.ROOT) "可与 VPN 共存" else "无需 Root 权限",
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }
    }
}
