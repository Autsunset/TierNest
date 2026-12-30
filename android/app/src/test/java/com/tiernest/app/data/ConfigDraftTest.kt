package com.tiernest.app.data

import org.junit.Assert.*
import org.junit.Test

class ConfigDraftTest {
    private val original = """
        # keep comment and unknown options
        instance_name = "synthetic"
        dhcp = true
        listeners = ["udp://0.0.0.0:11010"]
        [network_identity]
        network_name = "synthetic"
        network_secret = "synthetic-test"
        [[peer]]
        uri = "tcp://relay.example.com:11010"
        custom_option = "keep"
        [flags]
        mtu = 1420
        custom_flag = "keep"
    """.trimIndent().replace("\n", "\r\n") + "\r\n"

    @Test fun browsingAllTabsPreservesOriginalBytesAndComments() {
        var draft = ConfigDraft.load(original)
        for (tab in ConfigTab.entries + ConfigTab.IDENTITY) {
            draft = draft.select(tab)
            assertFalse(draft.dirty)
            assertEquals(original, draft.payload())
        }
    }

    @Test fun firstInstallFormMatchesTheTemplateAndOnlyExactTemplateUsesDefaults() {
        val template = ConfigCodec.template
        val draft = ConfigDraft.load(template)
        assertEquals(ConfigCodec.form(template), draft.form)
        assertEquals(template, draft.payload())
        assertFalse(draft.dirty)
        val custom = template.replace("mtu = 1380", "mtu = 1280")
        assertEquals("1280", ConfigDraft.load(custom).form.mtu)
    }

    @Test fun editsSurviveSourceSwitchAndPreserveUnrelatedFields() {
        val draft = ConfigDraft.load(original).edit { it.copy(listeners = it.listeners + "tcp://0.0.0.0:11010",
            features = it.features + ("enable_kcp_proxy" to true)) }.select(ConfigTab.SOURCE).select(ConfigTab.IDENTITY)
        val data = ConfigCodec.parse(draft.payload())
        assertTrue(draft.dirty)
        assertEquals(2, (data["listeners"] as List<*>).size)
        assertEquals(ConfigCodec.parse(original)["peer"], data["peer"])
        val flags = data["flags"] as Map<*, *>
        assertEquals("keep", flags["custom_flag"])
        assertEquals(1420L, flags["mtu"])
        assertEquals(true, flags["enable_kcp_proxy"])
        assertFalse(flags.containsKey("bind_device")) // Viewing defaults doesn't rewrite them.
    }

    @Test fun malformedSourceDoesNotReplaceTheVisualDraft() {
        val draft = ConfigDraft.load(original).select(ConfigTab.SOURCE).editText("network = [")
        assertThrows(IllegalArgumentException::class.java) { draft.select(ConfigTab.IDENTITY) }
        assertEquals("network = [", draft.document)
        assertEquals(ConfigTab.SOURCE, draft.tab)
    }

    @Test fun revisitingSourceReusesTheParsedFormUntilTheTextChanges() {
        val draft = ConfigDraft.load(original)
        val source = draft.select(ConfigTab.SOURCE)
        assertSame(draft.form, source.select(ConfigTab.IDENTITY).form)
        val edited = source.editText(original.replace("mtu = 1420", "mtu = 1400")).select(ConfigTab.FEATURES)
        assertEquals("1400", edited.form.mtu)
        assertTrue(edited.dirty)
    }

    @Test fun lateSavePreservesNewerTyping() {
        val submitted = ConfigDraft.load(original).edit { it.copy(hostname = "submitted") }
        val later = submitted.edit { it.copy(hostname = "newer-input") }
        val snapshot = ConfigCodec.snapshot(submitted.payload())
        val result = later.acknowledge(snapshot, submitted.revision)
        assertSame(snapshot, result.saved)
        assertEquals("newer-input", result.form.hostname)
        assertTrue(result.dirty)
        assertEquals("newer-input", ConfigCodec.form(result.payload()).hostname)
    }

    @Test fun successfulSaveClearsDirtyButKeepsSelectedTab() {
        val draft = ConfigDraft.load(original).edit { it.copy(mtu = "1380") }.select(ConfigTab.FEATURES)
        val snapshot = ConfigCodec.snapshot(draft.payload())
        val result = draft.acknowledge(snapshot, draft.revision)
        assertSame(snapshot.form, result.form)
        assertFalse(result.dirty)
        assertEquals(ConfigTab.FEATURES, result.tab)
        assertEquals("1380", result.form.mtu)
    }

    @Test fun importedDraftDoesNotReplaceTheConnectionSourceUntilSaved() {
        val current = ConfigDraft.load(ConfigCodec.template)
        val imported = ConfigCodec.snapshot(original)
        val draft = current.withImport(imported)
        assertSame(imported.form, draft.form)
        assertTrue(draft.dirty)
        assertEquals(original, draft.payload())
        assertEquals(FormProblem.NAME.message, draft.saved.problem(ConnectionMode.VPN))
        val saved = draft.acknowledge(imported, draft.revision)
        assertNull(saved.saved.problem(ConnectionMode.VPN))
        assertFalse(saved.dirty)
        assertEquals(original, saved.saved.text)
    }

    @Test fun unsupportedLegacyRowsKeepTheirRawSourceForManualRepair() {
        val text = "peer = ['legacy-row']\n" + ConfigCodec.template
        val snapshot = ConfigCodec.snapshot(text)
        val draft = ConfigDraft.from(snapshot)
        assertEquals(ConfigTab.SOURCE, draft.tab)
        assertEquals(text, draft.payload())
        assertNotNull(snapshot.problem(ConnectionMode.VPN))
        assertFalse(draft.dirty)
    }

    @Test fun acceptingAnUnchangedEndpointRetainsCommentsAndLineEndings() {
        val uri = "tcp://relay.example.com:11010"
        val draft = ConfigDraft.load(original).editEntry("peer", uri, uri, 0)
        assertFalse(draft.dirty)
        assertEquals(original, draft.payload())
    }

    @Test fun connectionPreflightMatchesRuntimeValidationForBothModesAndRawErrors() {
        val sources = listOf(original, ConfigCodec.template, "broken = [",
            original.replace("1420", "9001"), "ipv6 = '2001:db8::1'\n$original",
            "hostname = 12\n$original", "exit_nodes = ['example']\n$original",
            original + "no_tun = true\n", original + "enable_exit_node = true\n")
        for (text in sources) {
            val saved = ConfigDraft.load(text).saved
            for (mode in ConnectionMode.entries) {
                val error = runCatching { ConfigCodec.effective(text, mode) }.exceptionOrNull()
                assertEquals(error?.message, saved.problem(mode))
            }
        }
    }

    @Test fun editingAnAddressPreservesItsExtraOptionsAndOtherPendingEdits() {
        val draft = ConfigDraft.load(original).edit { it.copy(hostname = "pending-edit") }
            .editEntry("peer", "tcp://relay.example.com:11010", "udp://relay.example.com:11010")
        val document = ConfigCodec.parse(draft.payload())
        val peer = (document["peer"] as List<*>).single() as Map<*, *>
        assertEquals("udp://relay.example.com:11010", peer["uri"])
        assertEquals("keep", peer["custom_option"])
        assertEquals("pending-edit", document["hostname"])
        assertTrue(draft.dirty)
    }

    @Test fun duplicateLegacyUrisOnlyChangeTheSelectedRow() {
        val document = ConfigCodec.parse(original)
        document["peer"] = listOf(
            mapOf("uri" to "tcp://relay.example.com:11010", "custom" to "first"),
            mapOf("uri" to "tcp://relay.example.com:11010", "custom" to "second"))
        val draft = ConfigDraft.load(ConfigCodec.encode(document)).editEntry("peer",
            "tcp://relay.example.com:11010", "udp://relay.example.com:11010", index = 1)
        val peers = ConfigCodec.parse(draft.payload())["peer"] as List<*>
        assertEquals("tcp://relay.example.com:11010", (peers[0] as Map<*, *>)["uri"])
        assertEquals("udp://relay.example.com:11010", (peers[1] as Map<*, *>)["uri"])
        assertEquals("second", (peers[1] as Map<*, *>)["custom"])
    }

    @Test fun editingAnotherFieldOrAppendingKeepsRepeatedEntriesAndTheirOptions() {
        val document = ConfigCodec.parse(original)
        val uri = "tcp://relay.example.com:11010"
        val rows = listOf(mapOf("uri" to uri, "custom" to "first"), mapOf("uri" to uri, "custom" to "second"))
        document["peer"] = rows
        document["proxy_network"] = listOf(
            mapOf("cidr" to "192.0.2.0/24", "mapped_cidr" to "198.51.100.0/24"),
            mapOf("cidr" to "192.0.2.0/24", "mapped_cidr" to "203.0.113.0/24"))
        val changed = ConfigDraft.load(ConfigCodec.encode(document)).edit { it.copy(hostname = "fixture-phone") }
        val result = ConfigCodec.parse(changed.payload())
        assertEquals(rows, result["peer"])
        assertEquals(document["proxy_network"], result["proxy_network"])
        val appended = changed.edit { it.copy(peers = it.peers + "\nudp://relay.example.com:11010") }
        assertEquals(rows, (ConfigCodec.parse(appended.payload())["peer"] as List<*>).take(2))
        val removed = appended.editEntry("peer", uri, null, 0)
        val remaining = ConfigCodec.parse(removed.payload())["peer"] as List<*>
        assertEquals(2, remaining.size)
        assertEquals(rows.last(), remaining.first())
        assertEquals("fixture-phone", removed.form.hostname)
    }

    @Test fun credentialOnlyDraftDoesNotGainABlankSecretOrUnrelatedArrays() {
        val text = "dhcp = true\ncredential = 'synthetic'\n[network_identity]\nnetwork_name = 'fixture'\n"
        val changed = ConfigDraft.load(text).edit { it.copy(hostname = "fixture-phone") }
        assertNull(changed.form.problem(ConnectionMode.VPN))
        val result = ConfigCodec.parse(changed.payload())
        assertEquals(ConfigCodec.parse(text)["network_identity"], result["network_identity"])
        assertFalse("peer" in result)
        assertFalse("proxy_network" in result)
    }
}
