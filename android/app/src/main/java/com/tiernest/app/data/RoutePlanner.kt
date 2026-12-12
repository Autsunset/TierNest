package com.tiernest.app.data

data class Ipv4Cidr(val network: Long, val prefix: Int) {
    override fun toString(): String = buildString {
        append((network shr 24) and 255)
        append('.').append((network shr 16) and 255)
        append('.').append((network shr 8) and 255)
        append('.').append(network and 255)
        append('/').append(prefix)
    }
    fun overlaps(other: Ipv4Cidr): Boolean {
        val mask = mask(minOf(prefix, other.prefix))
        return network and mask == other.network and mask
    }
    companion object { fun mask(prefix: Int) = if (prefix == 0) 0L else (0xffffffffL shl (32 - prefix)) and 0xffffffffL }
}

data class RoutePlan(val routes: List<String>, val excluded: List<String>)

object RoutePlanner {
    fun cidr(input: String): Ipv4Cidr? {
        var address = 0L
        var cursor = 0
        repeat(4) { index ->
            if (index > 0) {
                if (input.getOrNull(cursor) != '.') return null
                cursor++
            }
            val start = cursor
            var octet = 0
            while (cursor < input.length && input[cursor] in '0'..'9') {
                if (cursor - start == 3) return null
                octet = octet * 10 + (input[cursor] - '0')
                cursor++
            }
            if (cursor == start || octet > 255) return null
            address = (address shl 8) or octet.toLong()
        }
        if (cursor == input.length) return Ipv4Cidr(address, 32)
        if (input[cursor] != '/') return null
        val prefix = input.substring(cursor + 1).toIntOrNull() ?: return null
        if (prefix !in 0..32) return null
        return Ipv4Cidr(address and Ipv4Cidr.mask(prefix), prefix)
    }

    fun safe(value: Ipv4Cidr): Boolean {
        val first = value.network shr 24
        return value.prefix >= 8 && first != 0L && first != 127L && first < 224 &&
            !value.overlaps(Ipv4Cidr(0xa9fe0000, 16))
    }

    /** Keep exactly the same address coverage while dropping routes already
     * covered by a broader route. Never merge adjacent ranges into new space. */
    fun minimalRoutes(routes: List<String>): List<String> =
        compact(routes.map { requireNotNull(cidr(it)) { "无效 IPv4 路由" } })

    fun vpnRoutes(routes: List<String>): List<String> {
        check(routes.isNotEmpty()) { "没有可用的 VPN IPv4 路由" }
        return compact(routes.map { raw ->
            checkNotNull(cidr(raw)?.takeIf(::safe)) { "没有可用的 VPN IPv4 路由" }
        })
    }

    fun sameDestinations(previous: List<Peer>, current: List<Peer>): Boolean =
        previous.size == current.size && current.indices.all { index ->
            val before = previous[index]
            val after = current[index]
            before.ipv4 == after.ipv4 && before.subnets == after.subnets
        }

    private fun compact(routes: List<Ipv4Cidr>): List<String> {
        val kept = mutableListOf<Ipv4Cidr>()
        // Normalized CIDRs are either disjoint or nested. In address order,
        // only the last retained range can cover the next candidate.
        routes.sortedWith(compareBy<Ipv4Cidr> { it.network }.thenBy { it.prefix }).forEach { candidate ->
            if (kept.lastOrNull()?.overlaps(candidate) != true) kept.add(candidate)
        }
        return kept.map { it.toString() }.sorted()
    }

    private fun proxyDestination(input: String): Ipv4Cidr? {
        val arrow = input.indexOf("->")
        if (arrow < 0) return cidr(input)
        // EasyTier advertises real_cidr->mapped_cidr. Only the mapped side is
        // reachable through the overlay; the real side may even be loopback.
        val source = cidr(input.substring(0, arrow)) ?: return null
        val destination = cidr(input.substring(arrow + 2)) ?: return null
        return destination.takeIf { it.prefix == source.prefix }
    }

    fun plan(local: String, peers: List<Peer>, physicalNetworks: List<String>): RoutePlan {
        val physical = physicalNetworks.mapNotNull(::cidr)
        val excluded = linkedSetOf<String>()
        val routes = mutableListOf<Ipv4Cidr>()
        val seenProxies = mutableSetOf<String>()
        var localRoute: Ipv4Cidr? = null
        fun add(raw: String, proxy: Boolean = false) {
            if (raw.isBlank() || raw == "-") return
            if (proxy && !seenProxies.add(raw)) return
            val value = if (proxy) proxyDestination(raw) else cidr(raw)
            val localNetwork = localRoute
            if (value == null || !safe(value)) {
                excluded.add(raw)
                return
            }
            if (localNetwork != null && value.prefix >= localNetwork.prefix && value.overlaps(localNetwork)) return
            if (physical.any { value.overlaps(it) }) excluded.add(raw) else routes.add(value)
        }
        add(local)
        localRoute = routes.firstOrNull()
        for (peer in peers) {
            add(peer.ipv4)
            peer.subnets.forEach { add(it, proxy = true) }
        }
        // Both backends and hotspot sharing use the same minimal coverage.
        // A peer joining an already-routed subnet must not rebuild kernel rules.
        return RoutePlan(compact(routes), excluded.toList())
    }
}
