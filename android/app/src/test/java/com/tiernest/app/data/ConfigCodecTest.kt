package com.tiernest.app.data

import org.junit.Assert.*
import org.junit.Test

class ConfigCodecTest {
    private fun configured() = ConfigCodec.updateForm(ConfigCodec.template,
        NetworkForm("synthetic-mesh", "synthetic-secret", "test-phone", "", true, "tcp://relay.example.com:11010"))

    @Test fun effectiveCopyPreservesIdentityAndUnknownFields() {
        val source = "# Keep this comment\n" + configured() + "custom = { nested = [1, 2, 3] }\n"
        val parsed = ConfigCodec.parse(source)
        val effective = ConfigCodec.parse(ConfigCodec.effective(source))
        assertEquals(parsed["network_identity"], effective["network_identity"])
        assertEquals(parsed["custom"], effective["custom"])
        assertTrue(source.startsWith("# Keep this comment"))
        val namedDefault = ConfigCodec.updateForm(configured(), ConfigCodec.form(configured()).copy(name = "default"))
        assertEquals("default", ConfigCodec.form(ConfigCodec.effective(namedDefault)).name)
    }

    @Test fun fieldProblemsMatchTheRuntimeAndPointToOneCorrectionAtATime() {
        val missing = NetworkForm(dhcp = false)
        assertEquals(FormProblem.NAME, missing.problem(ConnectionMode.VPN))
        val named = missing.copy(name = "fixture")
        assertEquals(FormProblem.SECRET, named.problem(ConnectionMode.VPN))
        val manual = named.copy(secret = "synthetic")
        assertEquals(FormProblem.ADDRESS, manual.problem(ConnectionMode.VPN))
        assertEquals(FormProblem.UNSAFE_ADDRESS, manual.copy(ipv4 = "127.0.0.1").problem(ConnectionMode.ROOT))
        val mtu = manual.copy(ipv4 = "10.77.0.9/24", mtu = "9999")
        assertEquals(FormProblem.MTU, mtu.problem(ConnectionMode.VPN))
        assertNull(mtu.problem(ConnectionMode.ROOT))
        assertEquals(FormProblem.MTU, mtu.problem(ConnectionMode.ROOT, mtuEdited = true))
        val valid = mtu.copy(mtu = "1400", subnets = "198.51.100.0/24")
        val prepared = ConfigCodec.prepare(ConfigCodec.updateForm(ConfigCodec.template, valid), ConnectionMode.VPN, "fixture")
        assertEquals("1400", prepared.form.mtu)
        assertEquals(valid.subnets, prepared.form.subnets)
        assertEquals("fixture", ConfigCodec.form(prepared.text).hostname)
    }

    @Test fun endpointEditorChecksProtocolHostPortAndNetworkBoundary() {
        for (scheme in EndpointKind.protocols) {
            assertNull(EndpointKind.PEER.validate("$scheme://relay.example.com:11010"))
        }
        assertNull(EndpointKind.PEER.validate("wss://[2001:db8::1]:443/relay?path=fixture"))
        assertNull(EndpointKind.LISTENER.validate("udp://0.0.0.0:11010"))
        for (bad in listOf("", "tcp://:11010", "tcp://relay.example.com", "udp://[invalid]:3",
            "tcp://relay.example.com:0", "tcp://relay.example.com:65536", "file:///fixture")) {
            assertNotNull(bad, EndpointKind.PEER.validate(bad))
        }
        assertNull(EndpointKind.SUBNET.validate("198.51.100.0/24"))
        assertNull(EndpointKind.SUBNET.validate("198.51.100.9/32"))
        assertTrue(EndpointKind.SUBNET.validate("198.51.100.9/24")!!.contains("198.51.100.0/24"))
        assertNotNull(EndpointKind.SUBNET.validate("198.51.100.0/33"))
    }

    @Test fun secretsStayDataThroughRoundTrip() {
        val secret = "quo\"te'\n\u0001\t$(touch /tmp/not-executed) `id` # [] \\ 雪"
        val value = ConfigCodec.updateForm(configured(), ConfigCodec.form(configured()).copy(secret = secret))
        assertEquals(secret, ConfigCodec.form(value).secret)
        assertEquals(secret, ConfigCodec.form(ConfigCodec.effective(value)).secret)
    }

    @Test fun invalidConfigurationAndExitNodesCannotStart() {
        assertThrows(IllegalArgumentException::class.java) { ConfigCodec.effective(ConfigCodec.template) }
        assertThrows(IllegalArgumentException::class.java) { ConfigCodec.parse("broken = [") }
        assertThrows(IllegalArgumentException::class.java) { ConfigCodec.effective(configured() + "exit_nodes = [\"10.77.0.3\"]") }
        assertThrows(IllegalArgumentException::class.java) { ConfigCodec.effective(configured() + "ipv6 = \"fd00::1\"") }
    }

    @Test fun parserErrorsDoNotRevealSecretText() {
        val error = assertThrows(IllegalArgumentException::class.java) { ConfigCodec.parse("network_secret = synthetic-do-not-disclose") }
        assertFalse(error.message!!.contains("synthetic-do-not-disclose"))
    }

    @Test fun unchangedPeerOptionsSurviveFormSave() {
        val config = ConfigCodec.parse(configured())
        config["peer"] = listOf(mapOf("uri" to "tcp://relay.example.com:11010", "custom" to true))
        val text = ConfigCodec.encode(config)
        val changed = ConfigCodec.parse(ConfigCodec.updateForm(text, ConfigCodec.form(text).copy(hostname = "renamed")))
        assertEquals(config["peer"], changed["peer"])
    }

    @Test fun fullTomlScalarSyntaxSurvivesRuntimeCopy() {
        val text = configured() + "time = 12:30:00\ndate = 2026-01-01T12:30:00Z\ninfinity = inf\n"
        val before = ConfigCodec.parse(text)
        val after = ConfigCodec.parse(ConfigCodec.effective(text))
        for (key in listOf("time", "date", "infinity")) assertEquals(before[key], after[key])
    }

    @Test fun bareIpv4AndInlineSubnetsParseCorrectly() {
        val inlineToml = """
            instance_name = "tiernest"
            dhcp = false
            ipv4 = "10.77.0.2"
            proxy_network = [{ cidr = "192.168.1.0/24" }, { cidr = "10.88.0.0/16" }]
            [network_identity]
            network_name = "synthetic-mesh"
            network_secret = "synthetic-secret"
        """.trimIndent() + "\n"
        val form = ConfigCodec.form(inlineToml)
        assertEquals("10.77.0.2", form.ipv4)
        assertFalse(form.dhcp)
        assertEquals("192.168.1.0/24\n10.88.0.0/16", form.subnets)
        val effective = ConfigCodec.effective(inlineToml)
        val parsed = ConfigCodec.parse(effective)
        assertEquals("10.77.0.2", parsed["ipv4"])
        assertEquals(false, parsed["dhcp"])
        val proxies = parsed["proxy_network"] as? List<*>
        assertNotNull(proxies)
        assertEquals(2, proxies!!.size)
    }

    @Test fun unusableVirtualAddressIsRejectedBeforeStartingEitherBackend() {
        for (mode in ConnectionMode.entries) for (address in listOf("0.0.0.0/0", "127.0.0.1/32", "169.254.1.1/16", "224.0.0.1/8", "10.0.0.1/7")) {
            val text = "ipv4 = \"$address\"\ndhcp = false\n[network_identity]\nnetwork_name = \"fixture\"\nnetwork_secret = \"fixture-secret\"\n"
            val error = runCatching { ConfigCodec.effective(text, mode) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            assertTrue(error!!.message!!.contains("虚拟 IPv4"))
        }
    }

    @Test fun vpnMtuCannotSilentlyDifferBetweenNativeCoreAndAndroidInterface() {
        val text = "dhcp = true\n[network_identity]\nnetwork_name = \"fixture\"\nnetwork_secret = \"fixture-secret\"\n[flags]\nmtu = 12000\n"
        assertEquals("12000", ConfigCodec.form(ConfigCodec.effective(text, ConnectionMode.ROOT)).mtu)
        val error = runCatching { ConfigCodec.effective(text, ConnectionMode.VPN) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message!!.contains("MTU"))
        assertEquals("9000", ConfigCodec.form(ConfigCodec.effective(text.replace("12000", "9000"), ConnectionMode.VPN)).mtu)
    }

    @Test fun legacyRelayFlagIsTranslatedOnlyInRuntimeCopyForBothBackends() {
        val source = """
            dhcp = true
            [network_identity]
            network_name = "synthetic-mesh"
            network_secret = "synthetic-secret"
            [flags]
            foreign_network_whitelist = "synthetic-relay-*"
            custom_option = "preserve-me"
        """.trimIndent() + "\n"
        for (mode in ConnectionMode.entries) {
            val flags = ConfigCodec.parse(ConfigCodec.effective(source, mode))["flags"] as Map<*, *>
            assertFalse(flags.containsKey("foreign_network_whitelist"))
            assertEquals("synthetic-relay-*", flags["relay_network_whitelist"])
            assertEquals("preserve-me", flags["custom_option"])
            val explicit = ConfigCodec.parse(ConfigCodec.effective(source +
                "relay_network_whitelist = \"explicit-*\"\n", mode))["flags"] as Map<*, *>
            assertEquals("explicit-*", explicit["relay_network_whitelist"])
        }
        val original = ConfigCodec.parse(source)["flags"] as Map<*, *>
        assertEquals("synthetic-relay-*", original["foreign_network_whitelist"])
        assertFalse(original.containsKey("relay_network_whitelist"))
    }
}
