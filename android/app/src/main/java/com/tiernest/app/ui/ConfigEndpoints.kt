package com.tiernest.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tiernest.app.AppModel
import com.tiernest.app.data.EndpointKind
import com.tiernest.app.data.NetworkForm

internal data class EndpointEdit(val kind: EndpointKind, val index: Int = -1, val value: String = "")

private val listenerPresets = listOf("tcp" to 11010, "udp" to 11010, "wg" to 11011, "wss" to 11012)

private fun NetworkForm.entries(kind: EndpointKind) = when (kind) {
    EndpointKind.PEER -> peers.lines().filter(String::isNotBlank)
    EndpointKind.LISTENER -> listeners
    EndpointKind.SUBNET -> subnets.lines().filter(String::isNotBlank)
}

private fun AppModel.changeEndpoint(edit: EndpointEdit, replacement: String?): Boolean {
    val kind = edit.kind
    if (edit.index >= 0 && kind != EndpointKind.LISTENER) {
        return editEntry(kind.group, edit.value, replacement, edit.index)
    }
    editForm { form ->
        val entries = form.entries(kind).toMutableList()
        when {
            replacement == null -> entries.removeAt(edit.index)
            edit.index < 0 -> entries.add(replacement)
            else -> entries[edit.index] = replacement
        }
        when (kind) {
            EndpointKind.PEER -> form.copy(peers = entries.joinToString("\n"))
            EndpointKind.LISTENER -> form.copy(listeners = entries)
            EndpointKind.SUBNET -> form.copy(subnets = entries.joinToString("\n"))
        }
    }
    return true
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.endpointGroups(form: NetworkForm, model: AppModel, onEdit: (EndpointEdit) -> Unit) {
    for (kind in EndpointKind.entries) {
        val entries = form.entries(kind)
        item(key = "header-$kind") {
            SettingsCard(padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val icon = when (kind) {
                        EndpointKind.PEER -> Icons.Rounded.Hub
                        EndpointKind.LISTENER -> Icons.Rounded.Sensors
                        EndpointKind.SUBNET -> Icons.Rounded.Lan
                    }
                    Box(Modifier.weight(1f)) {
                        SectionTitle(icon, if (entries.isEmpty()) kind.title else "${kind.title} · ${entries.size}")
                    }
                    FilledTonalButton(onClick = { onEdit(EndpointEdit(kind)) },
                        contentPadding = PaddingValues(horizontal = 12.dp)) {
                        Icon(Icons.Rounded.Add, "添加${kind.title}", Modifier.size(18.dp))
                        Text("添加")
                    }
                }
                if (entries.isEmpty()) SmallNote(kind.hint)
                if (kind == EndpointKind.LISTENER) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((protocol, port) in listenerPresets) {
                            val uri = "$protocol://0.0.0.0:$port"
                            AssistChip(enabled = uri !in entries,
                                onClick = { model.changeEndpoint(EndpointEdit(kind), uri) },
                                label = { Text("+ ${protocol.uppercase()} $port") })
                        }
                    }
                }
            }
        }
        itemsIndexed(entries, key = { index, _ -> "$kind-$index" }) { index, value ->
            val entry = EndpointEdit(kind, index, value)
            SettingsCard(padding = 8.dp) {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace)
                    IconButton(onClick = { onEdit(entry) }) {
                        Icon(Icons.Rounded.Edit, "编辑${kind.title} ${index + 1}", Modifier.size(19.dp))
                    }
                    IconButton(onClick = { model.changeEndpoint(entry, null) }) {
                        Icon(Icons.Rounded.DeleteOutline, "删除${kind.title} ${index + 1}", Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun EndpointDialog(edit: EndpointEdit, form: NetworkForm, model: AppModel, onDismiss: () -> Unit) {
    val kind = edit.kind
    val subnet = kind == EndpointKind.SUBNET
    val entries = remember(form, kind) { form.entries(kind) }
    var protocol by remember(edit) { mutableStateOf(edit.value.substringBefore("://", "tcp")) }
    var input by remember(edit) { mutableStateOf(edit.value.substringAfter("://")) }
    var error by remember(edit) { mutableStateOf<String?>(null) }

    fun submit() {
        val address = input.trim()
        val value = if (subnet || address.isBlank()) address else "$protocol://$address"
        if (value == edit.value && edit.index >= 0) {
            onDismiss()
            return
        }
        error = when {
            entries.indices.any { it != edit.index && entries[it] == value } -> "该地址已存在"
            else -> kind.validate(value)
        }
        if (error == null) {
            if (model.changeEndpoint(edit, value)) onDismiss() else error = model.editorError.value
        }
    }

    AlertDialog(onDismissRequest = onDismiss, title = {
        Text(if (edit.index < 0) "添加${kind.title}" else "编辑${kind.title}")
    }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!subnet) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (scheme in EndpointKind.protocols) {
                        FilterChip(selected = protocol == scheme, onClick = { protocol = scheme; error = null },
                            label = { Text(scheme.uppercase()) })
                    }
                }
            }
            OutlinedTextField(input, { text ->
                error = null
                val pasted = text.trim()
                if (!subnet && "://" in pasted) {
                    protocol = pasted.substringBefore("://").lowercase()
                    input = pasted.substringAfter("://")
                } else input = text
            }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), singleLine = true,
                label = { Text(if (subnet) "IPv4 / CIDR" else "主机与端口") },
                prefix = if (subnet) null else ({ Text("$protocol://") }),
                placeholder = { Text(when (kind) {
                    EndpointKind.PEER -> "relay.example.com:11010"
                    EndpointKind.LISTENER -> "0.0.0.0:11010"
                    EndpointKind.SUBNET -> "192.0.2.0/24"
                }) },
                keyboardOptions = KeyboardOptions(keyboardType = if (subnet) KeyboardType.Ascii else KeyboardType.Uri,
                    imeAction = ImeAction.Done, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                isError = error != null, supportingText = {
                    Text(error ?: if (subnet) "例如 192.0.2.0/24" else "可直接粘贴含协议的完整地址")
                })
        }
    }, confirmButton = { Button(onClick = { submit() }) { Text("完成") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
