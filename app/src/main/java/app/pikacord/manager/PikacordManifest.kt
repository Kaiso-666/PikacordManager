package app.pikacord.manager

import org.json.JSONObject

/** Parsed `pikacord-manifest.json` served from the Pikacord `builds` branch. */
data class PikacordManifest(
    val version: Int,
    val discord: DiscordInfo,
    val bundle: BundleInfo
) {
    data class DiscordInfo(
        val version: String,
        val url: String,
        val sha256: String,
        val size: Long
    )

    data class BundleInfo(
        val url: String,
        val sha256: String
    )

    companion object {
        fun parse(json: String): PikacordManifest {
            val root = JSONObject(json)
            val discord = root.getJSONObject("discord")
            val bundle = root.getJSONObject("bundle")
            return PikacordManifest(
                version = root.getInt("version"),
                discord = DiscordInfo(
                    version = discord.getString("version"),
                    url = discord.getString("url"),
                    sha256 = discord.optString("sha256"),
                    size = discord.optLong("size", 0L)
                ),
                bundle = BundleInfo(
                    url = bundle.getString("url"),
                    sha256 = bundle.optString("sha256")
                )
            )
        }
    }
}
