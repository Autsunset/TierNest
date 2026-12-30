package com.tiernest.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tiernest.app.data.ConnectionMode

internal enum class ConnectionAction(val title: String) {
    LOADING("读取配置中"), RELOAD("重新读取配置"), CONFIGURE("配置网络"),
    CONTINUE("继续编辑"), REVIEW("检查迁移配置"), CONNECT("连接网络"),
    RETRY("重新连接"), STOP("断开并停止"), STOPPING("正在断开");

    // Material icons build their vector paths on first access.
    val icon: ImageVector get() = when (this) {
        LOADING, REVIEW -> Icons.Rounded.FolderOpen
        RELOAD, RETRY -> Icons.Rounded.Refresh
        CONFIGURE -> Icons.Rounded.Tune
        CONTINUE -> Icons.Rounded.Edit
        CONNECT -> Icons.Rounded.PlayArrow
        STOP, STOPPING -> Icons.Rounded.Stop
    }
}

@Composable
internal fun ConnectionHero(
    phase: String,
    detail: String,
    mode: ConnectionMode,
    active: Boolean,
    busy: Boolean,
    action: ConnectionAction,
    enabled: Boolean,
    onAction: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val appearance = LocalAppearance.current
    val shape = MaterialTheme.shapes.extraLarge
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val showArtwork = maxWidth >= 260.dp && LocalDensity.current.fontScale < 1.3f
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.background(colors.primary.copy(alpha = 0.09f), CircleShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.size(7.dp).background(if (active) colors.primary else colors.onSurfaceVariant, CircleShape))
                            Text(mode.label, style = MaterialTheme.typography.labelMedium, color = colors.primary)
                        }
                        Text(phase, style = if (phase.length > 5) MaterialTheme.typography.headlineSmall
                            else MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() })
                        if (detail.isNotBlank()) {
                            Text(detail, style = if (active && !busy) MaterialTheme.typography.titleMedium
                                else MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        }
                    }
                    if (showArtwork) {
                        when {
                            appearance.liquid || appearance.console -> ConnectionArtwork(active, Modifier.size(96.dp))
                            else -> Icon(if (active) Icons.Rounded.Hub else Icons.Rounded.PowerSettingsNew, null,
                                tint = colors.primary, modifier = Modifier.background(
                                    colors.primary.copy(alpha = 0.10f), CircleShape).padding(18.dp).size(38.dp))
                        }
                    }
                }
            }
            if (busy || action == ConnectionAction.LOADING) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(onClick = onAction, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                enabled = enabled && action != ConnectionAction.STOPPING,
                shape = if (appearance.hyper) RoundedCornerShape(16.dp) else CircleShape,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)) {
                Icon(action.icon, null, Modifier.size(21.dp))
                Spacer(Modifier.width(8.dp))
                Text(action.title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
    if (appearance.liquid) {
        LiquidSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(32.dp), prominent = true) { content() }
    } else {
        Surface(shape = shape, color = if (active) colors.primaryContainer else colors.surfaceContainerLow,
            border = if (appearance.console) BorderStroke(1.dp, colors.primary.copy(alpha = 0.24f)) else null,
            content = content)
    }
}

// Stationary glass beads and links. Build their brushes once per size/palette.
@Composable
private fun ConnectionArtwork(active: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalAppearance.current.dark
    Spacer(modifier.drawWithCache {
        val center = Offset(size.width / 2, size.height / 2)
        val radius = size.minDimension / 2
        val primary = colors.primary
        val edge = Color.White.copy(alpha = if (dark) 0.35f else 0.85f)
        val line = primary.copy(alpha = if (active) 0.8f else 0.42f)
        val glow = Brush.radialGradient(listOf(primary.copy(alpha = if (active) 0.28f else 0.16f),
            Color.Transparent), center, radius)
        val rim = Brush.linearGradient(listOf(edge, primary.copy(alpha = 0.18f), edge))
        val ring = Stroke(1.dp.toPx())
        val nodes = listOf(
            Offset(size.width * 0.34f, size.height * 0.16f),
            Offset(size.width * 0.88f, size.height * 0.48f),
            Offset(size.width * 0.32f, size.height * 0.84f),
        )
        val bead = Brush.radialGradient(
            listOf(lerp(primary, Color.White, 0.75f), primary, lerp(primary, colors.secondary, 0.65f)),
            center - Offset(radius * 0.13f, radius * 0.16f), radius * 0.55f)
        onDrawBehind {
            drawCircle(glow, radius, center)
            drawCircle(rim, radius * 0.93f, center, style = ring)
            drawCircle(primary.copy(alpha = 0.18f), radius * 0.76f, center, style = ring)
            for (node in nodes) {
                drawLine(line, center, node, 2.dp.toPx(), StrokeCap.Round)
                drawCircle(colors.surface, radius * 0.16f, node)
                drawCircle(primary, radius * 0.10f, node)
                drawCircle(edge, radius * 0.035f, node - Offset(1.dp.toPx(), 1.dp.toPx()))
            }
            drawCircle(rim, radius * 0.45f, center, style = ring)
            drawCircle(bead, radius * 0.34f, center)
            drawCircle(edge, radius * 0.34f, center, style = ring)
        }
    })
}
