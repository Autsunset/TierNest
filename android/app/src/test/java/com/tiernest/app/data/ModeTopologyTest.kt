package com.tiernest.app.data

import com.tiernest.app.engine.NativeSnapshotCodec
import org.junit.Assert.*
import org.junit.Test

class ModeTopologyTest {
    @Test fun vpnAndRootDecodeTheSamePeersAndSubnets() {
        val nodes = """[
            {"hostname":"gateway","path_len":1,"proxy_cidrs":" 198.51.100.0/24, -, , 203.0.113.0/24 ","protocols":["tcp","udp"]},
            {"hostname":"single","path_len":"2","proxy_cidrs":" 192.0.2.0/24 "},
            {"hostname":"empty","proxy_cidrs":" - "},
            {"hostname":"missing"}
        ]"""
        val snapshot = NativeSnapshotCodec.decode("""{"alive":true,"peers":$nodes,"rx":1024}""")
        val peers = snapshot.peers
        assertEquals(1024L, snapshot.status.rx)
        assertEquals(PeerCodec.decode("""{"routes":$nodes}"""), peers)
        assertEquals(listOf("198.51.100.0/24", "203.0.113.0/24"), peers[0].subnets)
        assertEquals(listOf("tcp", "udp"), peers[0].protocols)
        assertEquals(listOf("192.0.2.0/24"), peers[1].subnets)
        assertTrue(peers.drop(2).all { it.subnets.isEmpty() })
        assertTrue(NativeSnapshotCodec.decode("{}").peers.isEmpty())
    }

    @Test fun legacyNextHopAndArraySubnetsKeepTheirIdentities() {
        val nodes = PeerCodec.decode("""[
            {"hostname":"device","next_hop_hostname":"Local","proxy_cidrs":null},
            {"hostname":"leaf","path_len":2,"next_hop_peer_id":"-","next_hop_ipv4":"-","next_hop_hostname":"gateway",
             "proxy_cidrs":["192.0.2.0/24"," - ",null,"198.51.100.0/24"]},
            {"hostname":"gateway","path_len":1,"ipv4":"10.77.0.2/24"}
        ]""")
        assertEquals(0, nodes.first().hops)
        assertTrue(nodes.first().subnets.isEmpty())
        assertEquals(listOf("192.0.2.0/24", "198.51.100.0/24"), nodes[1].subnets)
        val rows = TopologyBuilder.build(nodes, "").rows
        assertEquals(nodes[0], rows.first().node.peer)
        assertEquals(rows.single { it.node.peer == nodes[2] }.node.key,
            rows.single { it.node.peer == nodes[1] }.edge?.parent)
    }

    @Test fun duplicateIdsDoNotMovePeerDetailsToAnotherDevice() {
        val first = peer("first", "2", 1)
        val second = first.copy(name = "second", ipv4 = "10.77.0.3")
        val latest = second.copy(latency = 35.0)
        assertSame(latest, listOf(first, latest).currentPeer(second))
        assertNull(listOf(first, first.copy()).currentPeer(second))
        assertSame(latest, listOf(latest).currentPeer(second))
    }

    @Test fun newInstallUsesVpnAndLegacyChoicesRemainRoot() {
        assertEquals(ConnectionMode.VPN, ModePolicy.initial(null, false))
        assertEquals(ConnectionMode.ROOT, ModePolicy.initial(null, true))
        assertEquals(ConnectionMode.VPN, ModePolicy.initial("VPN", true))
        assertEquals(ConnectionMode.ROOT, ModePolicy.initial("ROOT", false))
        assertFalse(ModePolicy.automatic(ConnectionMode.VPN, true))
        assertTrue(ModePolicy.automatic(ConnectionMode.ROOT, true))
    }

    @Test fun vpnRuntimeDoesNotRewriteTheOriginalConfiguration() {
        val original = """
            hostname = "fixture-phone"
            ipv4 = "10.77.0.2/24"
            dhcp = false
            [network_identity]
            network_name = "fixture-network"
            network_secret = "fixture-only"
            [flags]
            bind_device = true
            dev_name = "customtun0"
        """.trimIndent()
        val vpn = ConfigCodec.effective(original, ConnectionMode.VPN)
        val parsed = ConfigCodec.parse(vpn)
        val flags = parsed["flags"] as Map<*, *>
        assertEquals(false, flags["bind_device"])
        assertEquals("", flags["dev_name"])
        assertTrue(original.contains("bind_device = true"))
        assertEquals("fixture-only", (parsed["network_identity"] as Map<*, *>)["network_secret"])
    }

    private fun peer(name: String, id: String, hops: Int?, next: String = "", subnets: List<String> = emptyList()) =
        Peer(name, "10.77.0.${id.toIntOrNull() ?: 9}", hops, null, "", subnets, id = id, nextHopId = next)

    @Test fun routesUseIdsAndKeepUnknownMultiHopPathsDashed() {
        val peers = listOf(peer("local", "1", 0), peer("same-name", "2", 1),
            peer("same-name", "3", 1), peer("leaf", "4", 2, "2"), peer("far", "5", 4, "3"))
        val graph = TopologyBuilder.build(peers, "10.77.0.1/24")
        val leaf = graph.rows.single { it.node.peer?.id == "4" }
        assertEquals("id:2", leaf.edge!!.parent)
        assertFalse(leaf.edge.dashed)
        assertTrue(graph.rows.single { it.node.peer?.id == "5" }.edge!!.dashed)
    }

    @Test fun nextHopLookupUsesOnlyTheHighestPriorityAvailableIdentity() {
        val peers = listOf(
            peer("gateway", "2", 1).copy(ipv4 = "10.77.0.2/24"),
            peer("other", "3", 1),
            peer("by-id", "4", 2, "3").copy(nextHopIpv4 = "10.77.0.2"),
            peer("by-address", "5", 2).copy(nextHopIpv4 = "10.77.0.2/32", nextHop = "other"),
            peer("by-name", "6", 2).copy(nextHopIpv4 = "-", nextHop = "gateway"),
            peer("unknown-id", "7", 2, "99").copy(nextHopIpv4 = "10.77.0.2"),
            peer("self", "8", 2, "8"),
        )
        val rows = TopologyBuilder.build(peers, "").rows.associateBy { it.node.key }
        assertEquals("id:3", rows.getValue("id:4").edge!!.parent)
        assertEquals("id:2", rows.getValue("id:5").edge!!.parent)
        assertEquals("id:2", rows.getValue("id:6").edge!!.parent)
        assertEquals("unknown:99", rows.getValue("id:7").edge!!.parent)
        assertEquals("unknown:8", rows.getValue("id:8").edge!!.parent)
    }

    @Test fun duplicateIdsAddressesAndNamesStayAmbiguous() {
        val gateway = peer("duplicate", "2", 1)
        val peers = listOf(
            gateway, gateway.copy(ipv4 = "10.77.0.2/24"), gateway.copy(),
            peer("by-id", "3", 2, "2"),
            peer("by-address", "4", 2).copy(nextHopIpv4 = "10.77.0.2"),
            peer("by-name", "5", 2).copy(nextHop = "duplicate"),
        )
        val graph = TopologyBuilder.build(peers, "")
        assertEquals(peers.size, graph.rows.count { it.node.peer != null })
        assertEquals(3, graph.rows.count { it.node.placeholder })
        assertTrue(graph.rows.filter { it.node.peer?.hops == 2 }.all { it.edge!!.dashed })
    }

    @Test fun enteringACycleFromALeafOnlyBreaksTheCycle() {
        val peers = listOf(peer("leaf", "4", 3, "2"), peer("a", "2", 2, "3"), peer("b", "3", 2, "2"))
        val rows = TopologyBuilder.build(peers, "").rows
        assertEquals(4, rows.size)
        assertEquals("id:2", rows.single { it.node.peer?.id == "4" }.edge!!.parent)
        assertEquals(1, rows.count { it.edge?.label == "路由信息冲突" })
    }

    @Test fun branchesContinueOnlyForAncestorsWithRemainingSiblings() {
        val peers = listOf(
            peer("second", "3", 1), peer("first", "2", 1),
            peer("branch", "4", 2, "2", listOf("198.51.100.0/24")),
            peer("sibling", "5", 2, "2"), peer("leaf", "6", 2, "3"),
        )
        val rows = TopologyBuilder.build(peers, "").rows
        assertEquals(listOf("本机", "first", "branch", "发布子网", "sibling", "second", "leaf"),
            rows.map { it.node.name })
        val subnetRail = rows.single { it.node.subnet }.rail
        assertEquals(1, subnetRail?.column)
        assertEquals(0, subnetRail?.previous?.column)
        assertEquals(0, rows.single { it.node.name == "sibling" }.rail?.column)
        assertNull(rows.last().rail)
    }

    @Test fun cyclesUnknownHopsAndWithdrawalsNeverInventDirectLinks() {
        val graph = TopologyBuilder.build(listOf(peer("local", "1", 0), peer("a", "2", 2, "3"),
            peer("b", "3", 2, "2"), peer("unknown", "4", 3, "99", listOf("198.51.100.0/24"))), "")
        assertEquals(graph.rows.size, graph.rows.map { it.node.key }.toSet().size)
        assertEquals(6, graph.rows.size)
        assertTrue(graph.warnings.isNotEmpty())
        assertTrue(graph.rows.any { it.node.placeholder })
        assertTrue(graph.rows.filter { it.edge != null }.all { it.edge!!.dashed })
        assertEquals(1, TopologyBuilder.build(emptyList(), "").rows.size)
    }

    @Test fun malformedHopCountsAreUnknownInsteadOfLocal() {
        val peers = PeerCodec.decode("""[{"path_len":null},{"path_len":"bad"},{"path_len":-1},{"path_len":0}]""")
        assertTrue(peers.take(3).all { it.hops == null })
        assertEquals(0, peers.last().hops)
    }
}
