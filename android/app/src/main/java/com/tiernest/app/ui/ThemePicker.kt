package com.tiernest.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tiernest.app.data.ThemeStyle

private val themeRows = listOf(
    listOf(ThemeStyle.LIQUID, ThemeStyle.CONSOLE),
    listOf(ThemeStyle.MATERIAL, ThemeStyle.HYPER),
)

@Composable
fun ThemePicker(selected: ThemeStyle, accentId: String, onSelect: (ThemeStyle) -> Unit) {
    val accent = accents.firstOrNull { it.id == accentId } ?: accents.first()
    val tint = if (LocalAppearance.current.dark) accent.dark else accent.light
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        val stacked = maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.4f
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            themeRows.forEach { themes ->
                if (stacked) {
                    themes.forEach { theme ->
                        ThemeOption(theme, tint, selected == theme, { onSelect(theme) }, compact = true)
                    }
                } else {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        themes.forEach { theme ->
                            ThemeOption(theme, tint, selected == theme, { onSelect(theme) },
                                modifier = Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeOption(
    theme: ThemeStyle,
    tint: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    Column(modifier.clip(shape)
        .background(if (selected) colors.primaryContainer else colors.surfaceContainerLow)
        .border(if (selected) 1.5.dp else 1.dp,
            if (selected) colors.primary else colors.outlineVariant.copy(alpha = 0.6f), shape)
        .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
        .padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!compact) ThemePreview(theme, tint, Modifier.fillMaxWidth().height(76.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (compact) ThemePreview(theme, tint, Modifier.size(56.dp))
            Text(styleName(theme), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.onPrimaryContainer else colors.onSurface)
            if (selected) Icon(Icons.Rounded.CheckCircle, null, tint = colors.onPrimaryContainer, modifier = Modifier.size(20.dp))
        }
    }
}

// Draw small static previews without hosting four live theme trees.
@Composable private fun ThemePreview(theme: ThemeStyle, tint: Color, modifier: Modifier) {
    val dark = LocalAppearance.current.dark
    val accent = when (theme) {
        ThemeStyle.LIQUID, ThemeStyle.CONSOLE -> tint
        ThemeStyle.MATERIAL -> if (dark) Color(0xFFAAC7FF) else Color(0xFF185BCF)
        ThemeStyle.HYPER -> Color(0xFF3977E8)
    }
    val background = if (dark) Color(0xFF172632) else Color(0xFFE9EFF2)
    val panel = if (dark) Color(0xFF324452) else Color.White
    val line = if (dark) Color(0xFFBBCAD3) else Color(0xFF82949E)
    Canvas(modifier.clip(RoundedCornerShape(if (theme == ThemeStyle.LIQUID) 18.dp else 14.dp))) {
        val w = size.width
        val h = size.height
        drawRect(background)
        when (theme) {
            ThemeStyle.LIQUID -> {
                drawRect(Brush.linearGradient(listOf(
                    androidx.compose.ui.graphics.lerp(background, accent, if (dark) 0.22f else 0.28f),
                    if (dark) Color(0xFF304452) else Color(0xFFE6E3D9),
                )))
                drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.46f), Color.Transparent),
                    center = Offset(w * 0.2f, h * 0.2f), radius = w * 0.6f), w * 0.6f, Offset(w * 0.2f, h * 0.2f))
                val topLeft = Offset(w * 0.12f, h * 0.15f)
                val cardSize = Size(w * 0.76f, h * 0.7f)
                val corner = CornerRadius(h * 0.2f)
                drawRoundRect(Brush.linearGradient(listOf(panel.copy(alpha = 0.8f), panel.copy(alpha = 0.45f))),
                    topLeft, cardSize, corner)
                drawRoundRect(Color.White.copy(alpha = if (dark) 0.34f else 0.9f),
                    topLeft, cardSize, corner, style = Stroke(1.dp.toPx()))
                drawCircle(accent.copy(alpha = 0.24f), h * 0.16f, Offset(w * 0.25f, h * 0.5f))
                drawCircle(accent, h * 0.055f, Offset(w * 0.25f, h * 0.5f))
                drawRoundRect(line.copy(alpha = 0.65f), Offset(w * 0.38f, h * 0.33f),
                    Size(w * 0.26f, h * 0.065f), CornerRadius(h * 0.04f))
                drawRoundRect(line.copy(alpha = 0.32f), Offset(w * 0.38f, h * 0.46f),
                    Size(w * 0.35f, h * 0.045f), CornerRadius(h * 0.04f))
                drawRoundRect(accent.copy(alpha = 0.28f), Offset(w * 0.38f, h * 0.61f),
                    Size(w * 0.2f, h * 0.1f), CornerRadius(h * 0.08f))
            }
            ThemeStyle.CONSOLE -> {
                drawCircle(accent.copy(alpha = 0.16f), w * 0.7f, Offset(w * 0.95f, 0f))
                drawRoundRect(panel.copy(alpha = 0.85f), Offset(w * 0.14f, h * 0.16f),
                    Size(w * 0.72f, h * 0.52f), CornerRadius(h * 0.13f))
                drawRoundRect(accent.copy(alpha = 0.55f), Offset(w * 0.25f, h * 0.31f),
                    Size(w * 0.5f, h * 0.08f), CornerRadius(w * 0.04f))
                drawRoundRect(line.copy(alpha = 0.35f), Offset(w * 0.25f, h * 0.47f),
                    Size(w * 0.35f, h * 0.05f), CornerRadius(w * 0.04f))
                drawRoundRect(panel, Offset(w * 0.14f, h * 0.75f),
                    Size(w * 0.72f, h * 0.13f), CornerRadius(w * 0.1f))
            }
            ThemeStyle.MATERIAL -> {
                drawRoundRect(accent.copy(alpha = 0.22f), Offset(w * 0.12f, h * 0.12f),
                    Size(w * 0.76f, h * 0.43f), CornerRadius(w * 0.16f))
                drawCircle(accent, h * 0.1f, Offset(w * 0.34f, h * 0.34f))
                drawRoundRect(panel, Offset(w * 0.12f, h * 0.63f),
                    Size(w * 0.34f, h * 0.24f), CornerRadius(w * 0.1f))
                drawRoundRect(panel, Offset(w * 0.54f, h * 0.63f),
                    Size(w * 0.34f, h * 0.24f), CornerRadius(w * 0.1f))
            }
            ThemeStyle.HYPER -> {
                repeat(3) { row ->
                    val y = h * (0.12f + row * 0.27f)
                    drawRoundRect(panel, Offset(w * 0.12f, y),
                        Size(w * 0.76f, h * 0.22f), CornerRadius(w * 0.09f))
                    drawCircle(accent.copy(alpha = if (row == 0) 0.9f else 0.3f),
                        h * 0.055f, Offset(w * 0.26f, y + h * 0.11f))
                    drawRoundRect(line.copy(alpha = 0.45f), Offset(w * 0.4f, y + h * 0.085f),
                        Size(w * 0.3f, h * 0.05f), CornerRadius(w * 0.025f))
                }
            }
        }
    }
}
