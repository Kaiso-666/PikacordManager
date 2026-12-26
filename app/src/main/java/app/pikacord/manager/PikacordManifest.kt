package app.pikacord.manager

import org.json.JSONObject

data class PartInfo(val size: Long, val sha256: String)

data class DiscordInfo(
    val version: String,
    val versionCode: Int,
    val tracker: String,
    val path: String,
    val parts: Map<String, PartInfo>,
) {
    /** Tracker URL of one split part (parts have no file extension). */
    fun partUrl(part: String): String = "${tracker.trimEnd('/')}/${path.trim('/')}/$part"
}

data class BundleFile(val url: String, val size: Long, val sha256: String)

/** Parsed `pikacord-manifest.json` (schema 1) served from the Pikacord `builds` branch. */
data class PikacordManifest(
    val schema: Int,
    val discord: DiscordInfo,
    /** Optional: when null the manager repackages Discord without the Pikacord loader hook. */
    val hbc: BundleFile?,
    val assetUrl: String,
    /** Keep the original package name (com.discord) and leave the manifest untouched; default on. */
    val keepPackage: Boolean = true,
) {
    companion object {
        const val SCHEMA = 1

        fun parse(json: String): PikacordManifest {
            val root = JSONObject(json)
            val schema = root.getInt("schema")
            require(schema == SCHEMA) { "unsupported manifest schema $schema (expected $SCHEMA)" }

            val d = root.getJSONObject("discord")
            val partsObj = d.getJSONObject("parts")
            val parts = LinkedHashMap<String, PartInfo>()
            for (name in partsObj.keys()) {
                val o = partsObj.getJSONObject(name)
                parts[name] = PartInfo(o.getLong("size"), o.getString("sha256"))
            }

            val b = root.getJSONObject("bundle")
            val hbcObj = b.optJSONObject("hbc")?.takeIf { it.optString("url").isNotBlank() }
            return PikacordManifest(
                schema = schema,
                discord = DiscordInfo(
                    version = d.getString("version"),
                    versionCode = d.getInt("versionCode"),
                    tracker = d.getString("tracker"),
                    path = d.getString("path"),
                    parts = parts,
                ),
                hbc = hbcObj?.let {
                    BundleFile(
                        url = it.getString("url"),
                        size = it.getLong("size"),
                        sha256 = it.getString("sha256"),
                    )
                },
                assetUrl = b.optString("assetUrl", "assets://pikacord.hbc"),
                keepPackage = root.optBoolean("keepPackage", true),
            )
        }
    }
}
