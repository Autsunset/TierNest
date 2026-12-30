package com.tiernest.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** A single moving selection surface, with the same spring as the page dock. */
@Composable fun AccentPicker(selected: String, onSelect: (String) -> Unit) {
    val appearance = LocalAppearance.current
    val colors = MaterialTheme.colorScheme
    val selectedIndex = accents.indexOfFirst { it.id == selected }.coerceAtLeast(0)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val position by animateFloatAsState(selectedIndex.toFloat(),
        if (appearance.reduceMotion) snap() else spring(
            dampingRatio = AppMotion.DOCK_DAMPING, stiffness = AppMotion.DOCK_STIFFNESS), label = "accent-position")
    BoxWithConstraints(Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(24.dp))
        .background(colors.surfaceContainerLow).selectableGroup()) {
        val itemWidth = maxWidth / accents.size
        Box(Modifier.width(itemWidth).fillMaxHeight().graphicsLayer { translationX = position * size.width * direction }
            .padding(4.dp).clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainerHigh)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f), RoundedCornerShape(20.dp)))
        Row(Modifier.fillMaxSize()) {
            accents.forEachIndexed { index, accent ->
                val active = index == selectedIndex
                Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(20.dp))
                    .selectable(active, role = Role.RadioButton,
                    onClick = { onSelect(accent.id) }), verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(30.dp).background(if (appearance.dark) accent.dark else accent.light, CircleShape),
                        contentAlignment = Alignment.Center) {
                        if (active) Icon(Icons.Rounded.Check, null, Modifier.size(19.dp), tint = colors.onPrimary)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(accent.label, color = if (active) colors.onSurface else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
