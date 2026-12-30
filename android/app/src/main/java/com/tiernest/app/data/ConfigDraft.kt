package com.tiernest.app.data

enum class ConfigTab(val label: String) { IDENTITY("基本"), ENDPOINTS("节点"), FEATURES("参数"), SOURCE("TOML") }

/** ViewModel-held draft: navigation and rotation never serialize secrets into savedInstanceState. */
data class ConfigDraft(
    val saved: ConfigSnapshot, val document: String, val form: NetworkForm,
    val documentForm: NetworkForm?, val tab: ConfigTab = ConfigTab.IDENTITY, val revision: Long = 0,
) {
    val dirty get() = document != saved.text || (tab != ConfigTab.SOURCE && form != documentForm)
    fun payload(): String = if (tab == ConfigTab.SOURCE || form == documentForm) document else ConfigCodec.updateForm(document, form)
    fun edit(change: (NetworkForm) -> NetworkForm) = copy(form = change(form), revision = revision + 1)
    fun editText(text: String) = copy(document = text, documentForm = null, revision = revision + 1)
    fun editEntry(group: String, old: String, replacement: String?, index: Int = -1): ConfigDraft {
        val updated = ConfigCodec.editEntry(this, group, old, replacement, index)
        return copy(document = updated.text, form = updated.form, documentForm = updated.form, revision = revision + 1)
    }
    fun select(next: ConfigTab): ConfigDraft {
        if (next == tab) return this
        if (next == ConfigTab.SOURCE) {
            val text = payload()
            return copy(document = text, documentForm = documentForm.takeIf { text == document },
                tab = next, revision = revision + 1)
        }
        if (tab == ConfigTab.SOURCE) {
            val parsed = documentForm ?: ConfigCodec.form(document)
            return copy(form = parsed, documentForm = parsed, tab = next, revision = revision + 1)
        }
        return copy(tab = next)
    }
    fun withImport(snapshot: ConfigSnapshot): ConfigDraft =
        from(snapshot).copy(saved = saved, revision = revision + 1)

    fun acknowledge(snapshot: ConfigSnapshot, savedRevision: Long): ConfigDraft =
        if (revision == savedRevision) from(snapshot, tab).copy(revision = revision + 1)
        else copy(saved = snapshot) // A late save response cannot overwrite newer edits.

    companion object {
        fun load(text: String, tab: ConfigTab = ConfigTab.IDENTITY): ConfigDraft {
            val snapshot = try {
                ConfigCodec.snapshot(text)
            } catch (error: Exception) {
                ConfigSnapshot(text, null, error.message ?: "无法读取 TOML，请检查配置")
            }
            return from(snapshot, tab)
        }

        fun from(snapshot: ConfigSnapshot, tab: ConfigTab = ConfigTab.IDENTITY) =
            ConfigDraft(snapshot, snapshot.text, snapshot.form ?: NetworkForm(), snapshot.form,
                if (snapshot.form == null) ConfigTab.SOURCE else tab)
    }
}
