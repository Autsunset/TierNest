package com.tiernest.app.data

import java.net.URI

enum class EndpointKind(val title: String, val group: String, val hint: String) {
    PEER("对等节点", "peer", "填写一台在线设备或服务器的连接地址。"),
    LISTENER("监听地址", "listeners", "允许其他节点主动连接本机。"),
    SUBNET("共享子网", "proxy_network", "通过本机共享局域网时填写。");

    fun validate(value: String): String? {
        if (value.isBlank()) return "请输入地址"
        if (this == SUBNET) {
            val network = RoutePlanner.cidr(value) ?: return "请输入有效的 IPv4 网段"
            val address = RoutePlanner.cidr(value.substringBefore('/'))
            return if (network.network != address?.network) "请使用网段起始地址 $network" else null
        }
        val uri = runCatching { URI(value) }.getOrNull() ?: return "请检查地址格式"
        if (uri.scheme !in protocols || uri.host.isNullOrBlank()) return "请检查协议和主机地址"
        if (uri.port !in 1..65535) return "请填写 1–65535 之间的端口"
        return null
    }

    companion object {
        val protocols = listOf("tcp", "udp", "wg", "ws", "wss", "quic")
    }
}
