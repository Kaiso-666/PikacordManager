package app.pikacord.manager

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * File bridge with the Pikacord bundle (no root: both apps can use Android/media/com.discord).
 *  - Manager writes pikacord-control.json   (settings + plugin actions + unique id)
 *  - Pikacord polls it, applies, then writes pikacord-state.json (appliedCommandId, settings, plugins)
 *  - Manager reads pikacord-state.json / pikacord.log.
 * Needs "All files access" (MANAGE_EXTERNAL_STORAGE) on Android 11+.
 */
object Bridge {
    private const val DIR = "/storage/emulated/0/Android/media/com.discord"
    private val controlFile = File(DIR, "pikacord-control.json")
    private val controlTmp = File(DIR, "pikacord-control.tmp")
    private val stateFile = File(DIR, "pikacord-state.json")
    private val logFile = File(DIR, "pikacord.log")

    data class PluginInfo(
        val kind: String,
        val id: String,
        val name: String,
        val description: String,
        val authors: String,
        val enabled: Boolean,
        val installed: Boolean,
        val hasSettings: Boolean,
    )

    data class State(
        val bundle: String,
        val updatedAt: Long,
        val appliedCommandId: String,
        val errors: List<String>,
        val settings: JSONObject,
        val plugins: List<PluginInfo>,
    )

    fun hasAccess(context: Context): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    fun readState(): State? {
        val obj = runCatching {
            if (stateFile.isFile) JSONObject(stateFile.readText()) else null
        }.getOrNull() ?: return null

        val plugins = ArrayList<PluginInfo>()
        obj.optJSONArray("plugins")?.let { arr ->
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                plugins.add(
                    PluginInfo(
                        kind = p.optString("kind", "vendetta"),
                        id = p.optString("id"),
                        name = p.optString("name", p.optString("id")),
                        description = p.optString("description"),
                        authors = p.optString("authors"),
                        enabled = p.optBoolean("enabled", false),
                        installed = p.optBoolean("installed", true),
                        hasSettings = p.optBoolean("hasSettings", false),
                    )
                )
            }
        }
        val errors = ArrayList<String>()
        obj.optJSONArray("errors")?.let { arr -> for (i in 0 until arr.length()) errors.add(arr.optString(i)) }

        return State(
            bundle = obj.optString("bundle"),
            updatedAt = obj.optLong("updatedAt"),
            appliedCommandId = obj.optString("appliedCommandId"),
            errors = errors,
            settings = obj.optJSONObject("settings") ?: JSONObject(),
            plugins = plugins,
        )
    }

    fun readLogTail(maxLines: Int = 160): String = runCatching {
        if (!logFile.isFile) return@runCatching ""
        logFile.readLines().takeLast(maxLines).joinToString("\n")
    }.getOrDefault("")

    fun sendSettings(settings: JSONObject): String? {
        val root = JSONObject()
        root.put("settings", settings)
        return write(root)
    }

    fun setPluginEnabled(plugin: PluginInfo, enabled: Boolean): String? {
        val section = JSONObject().put(if (enabled) "enable" else "disable", JSONArray().put(plugin.id))
        return write(JSONObject().put(sectionKey(plugin), section))
    }

    fun updatePlugin(plugin: PluginInfo): String? {
        val section = JSONObject().put("update", JSONArray().put(plugin.id))
        return write(JSONObject().put(sectionKey(plugin), section))
    }

    fun removePlugin(plugin: PluginInfo): String? {
        return if (plugin.kind == "bunny") {
            write(JSONObject().put("bunny", JSONObject().put("uninstall", JSONArray().put(plugin.id))))
        } else {
            write(JSONObject().put("vendetta", JSONObject().put("remove", JSONArray().put(plugin.id))))
        }
    }

    fun installBunny(plugin: PluginInfo): String? =
        write(JSONObject().put("bunny", JSONObject().put("install", JSONArray().put(plugin.id))))

    fun installVendetta(url: String): String? =
        write(
            JSONObject().put(
                "vendetta",
                JSONObject().put(
                    "install",
                    JSONArray().put(JSONObject().put("url", url).put("enabled", true))
                )
            )
        )

    private fun sectionKey(plugin: PluginInfo) = if (plugin.kind == "bunny") "bunny" else "vendetta"

    private fun write(root: JSONObject): String? = runCatching {
        val id = UUID.randomUUID().toString()
        root.put("schema", 1)
        root.put("id", id)
        val text = root.toString()
        controlTmp.writeText(text)
        if (!controlTmp.renameTo(controlFile)) {
            controlFile.writeText(text)
            controlTmp.delete()
        }
        id
    }.getOrNull()
}
