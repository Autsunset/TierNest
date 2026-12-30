package com.tiernest.app.data

import org.json.JSONArray
import org.json.JSONObject

data class Peer(
    val name: String, val ipv4: String, val hops: Int?, val latency: Double?,
    val nextHop: String, val subnets: List<String>,
    val nextHopIpv4: String = "", val version: String = "", val id: String = "", val nextHopId: String = "",
    val protocols: List<String> = emptyList(),
)

/** A repeated ID is ambiguous. Keep the sheet on the selected device even
 * when two records exchange order or only their reported latency changes. */
fun List<Peer>.currentPeer(selected: Peer): Peer? {
    if (any { it === selected }) return selected
    if (selected.id.isBlank()) return singleOrNull { it.name == selected.name && it.ipv4 == selected.ipv4 }
    val unique = singleOrNull { it.id == selected.id }
    return unique ?: singleOrNull { it.id == selected.id && it.name == selected.name && it.ipv4 == selected.ipv4 }
}

object PeerCodec {
    fun decode(text: String): List<Peer> {
        val trimmed = text.trim()
        val array = if (trimmed.startsWith("[")) JSONArray(trimmed) else {
            val obj = JSONObject(trimmed)
            obj.optJSONArray("data") ?: obj.optJSONArray("routes")
                ?: error("无法识别核心的节点响应")
        }
        return decode(array)
    }

    fun decode(array: JSONArray): List<Peer> =
        List(array.length()) { index ->
            val item = array.getJSONObject(index)
            val hop = item.optString("next_hop_hostname", "")
            val length = item.opt("path_len")?.toString()?.toIntOrNull()?.takeIf { it >= 0 }
            Peer(
                name = item.optString("hostname", "未命名节点"),
                ipv4 = item.optString("ipv4", ""),
                hops = length ?: if (hop == "Local") 0 else null,
                latency = item.optDouble("next_hop_lat", Double.NaN).takeIf { it.isFinite() && it >= 0 },
                nextHop = hop,
                subnets = subnets(item.opt("proxy_cidrs")),
                nextHopIpv4 = item.optString("next_hop_ipv4", ""), version = item.optString("version", ""),
                id = item.optString("peer_id", ""), nextHopId = item.optString("next_hop_peer_id", ""),
                protocols = item.optJSONArray("protocols")?.let { list -> List(list.length()) { list.getString(it) } }.orEmpty(),
            )
        }

    private fun subnets(value: Any?): List<String> {
        if (value is JSONArray) return buildList {
            for (index in 0 until value.length()) {
                val subnet = (value.opt(index) as? String)?.trim() ?: continue
                if (subnet.isNotEmpty() && subnet != "-") add(subnet)
            }
        }
        if (value !is String) return emptyList()
        if (',' !in value) {
            val subnet = value.trim()
            return if (subnet.isEmpty() || subnet == "-") emptyList() else listOf(subnet)
        }
        return value.split(',').mapNotNull { entry -> entry.trim().takeIf { it.isNotEmpty() && it != "-" } }
    }
}
