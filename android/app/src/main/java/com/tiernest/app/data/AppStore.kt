package com.tiernest.app.data

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeStyle { MATERIAL, HYPER, CONSOLE, LIQUID }
enum class ColorMode { SYSTEM, LIGHT, DARK }
enum class DetectionMode { EVENT, HTTP }

data class HomeNetwork(val iface: String, val gateway: String, val mac: String, val target: String, val port: Int,
                       val wifiVerified: Boolean = false) {
    val id get() = "$iface|$gateway|$mac"
}

data class Preferences(
    val theme: ThemeStyle = ThemeStyle.LIQUID, val colors: ColorMode = ColorMode.SYSTEM,
    val dynamicColor: Boolean = true, val requested: Boolean = false, val boot: Boolean = false,
    val screenSuspend: Boolean = false, val automatic: Boolean = false,
    val detection: DetectionMode = DetectionMode.EVENT, val interval: Int = 30,
    val homes: List<HomeNetwork> = emptyList(), val migrationReview: String = "",
    val accent: String = "mint", val reduceMotion: Boolean = false,
    val connectionMode: ConnectionMode = ConnectionMode.VPN,
    val lastConnectionError: String = "", val sessionStartedAt: Long = 0, val sessionProcessId: Int = 0,
    val hotspotAccess: Boolean = false,
)

class AppStore(context: Context) {
    private val prefs = context.getSharedPreferences("tiernest", Context.MODE_PRIVATE)
    private val config = AtomicFile(File(context.filesDir, "config.toml"))
    private fun hasConfig() = config.baseFile.exists() || File(config.baseFile.path + ".bak").exists()
    private val requestedState = MutableStateFlow(prefs.getBoolean("requested", false))
    val requested = requestedState.asStateFlow()
    // Publish only committed values. A failed SharedPreferences commit may
    // still change its in-memory values, so leave the cache empty on failure.
    @Volatile private var cached: Preferences? = null

    @Synchronized fun readConfig(): String {
        // A legacy AtomicFile backup can be the only surviving copy.
        if (!hasConfig()) return ConfigCodec.template
        return config.openRead().bufferedReader().use { it.readText() }
    }

    @Synchronized fun writeConfig(text: String) {
        try {
            ConfigurationDefaults.commit(load(), persistDefaults = { choices ->
                val editor = prefs.edit()
                choices.forEach { (key, value) -> editor.putString(key, value) }
                check(editor.commit()) { "偏好保存失败" }
            }) {
                val bytes = text.toByteArray(Charsets.UTF_8)
                val output = config.startWrite()
                try {
                    output.write(bytes)
                    // AtomicFile logs some sync/rename failures instead of throwing.
                    // Surface a failed durable write before reporting a successful save.
                    output.fd.sync()
                    config.finishWrite(output)
                    check(config.openRead().use { bytes.contentEquals(it.readBytes()) }) { "配置写入校验失败，未确认保存成功" }
                }
                catch (error: Throwable) { config.failWrite(output); throw error }
            }
        }
        catch (error: Throwable) {
            cached = null
            throw error
        }
    }

    fun load(): Preferences = cached ?: synchronized(this) { cached ?: read().also { cached = it } }

    private fun read(): Preferences {
        fun <T : Enum<T>> enum(key: String, default: T, values: Array<T>) = values.firstOrNull { it.name == prefs.getString(key, "") } ?: default
        val existingInstallation = prefs.all.isNotEmpty() || hasConfig()
        val homes = runCatching {
            val array = JSONArray(prefs.getString("homes", "[]"))
            (0 until array.length()).map {
                val h = array.getJSONObject(it)
                HomeNetwork(h.getString("iface"), h.getString("gateway"), h.getString("mac"), h.getString("target"), h.getInt("port"),
                    h.optBoolean("wifiVerified", false))
            }
        }.getOrDefault(emptyList())
        return Preferences(ThemePolicy.resolve(prefs.getString("theme", null), existingInstallation),
            enum("colors", ColorMode.SYSTEM, ColorMode.entries.toTypedArray()), prefs.getBoolean("dynamic", true),
            prefs.getBoolean("requested", false), prefs.getBoolean("boot", false), prefs.getBoolean("screen", false),
            prefs.getBoolean("automatic", false), enum("detection", DetectionMode.EVENT, DetectionMode.entries.toTypedArray()),
            prefs.getInt("interval", 30).coerceAtLeast(1), homes, prefs.getString("migrationReview", "").orEmpty(),
            prefs.getString("accent", "mint").orEmpty(), prefs.getBoolean("reduceMotion", false),
            ModePolicy.initial(prefs.getString("connectionMode", null), existingInstallation),
            prefs.getString("lastConnectionError", "").orEmpty(), prefs.getLong("sessionStartedAt", 0), prefs.getInt("sessionProcessId", 0),
            prefs.getBoolean("hotspotAccess", false))
    }

    @Synchronized fun update(change: (Preferences) -> Preferences): Preferences {
        val previous = load()
        val value = change(previous)
        val editor = prefs.edit()
        if (value.homes != previous.homes) {
            val homes = JSONArray()
            value.homes.forEach { home ->
                homes.put(JSONObject().apply {
                    put("iface", home.iface)
                    put("gateway", home.gateway)
                    put("mac", home.mac)
                    put("target", home.target)
                    put("port", home.port)
                    put("wifiVerified", home.wifiVerified)
                })
            }
            editor.putString("homes", homes.toString())
        }
        cached = null
        check(editor.putString("theme", value.theme.name).putString("colors", value.colors.name)
            .putBoolean("dynamic", value.dynamicColor).putBoolean("requested", value.requested).putBoolean("boot", value.boot)
            .putBoolean("screen", value.screenSuspend).putBoolean("automatic", value.automatic)
            .putString("detection", value.detection.name).putInt("interval", value.interval)
            .putString("migrationReview", value.migrationReview).putString("accent", value.accent)
            .putBoolean("reduceMotion", value.reduceMotion).putString("connectionMode", value.connectionMode.name)
            .putString("lastConnectionError", value.lastConnectionError)
            .putLong("sessionStartedAt", value.sessionStartedAt).putInt("sessionProcessId", value.sessionProcessId)
            .putBoolean("hotspotAccess", value.hotspotAccess)
            .commit()) { "偏好保存失败" }
        cached = value
        requestedState.value = value.requested
        return value
    }
}
