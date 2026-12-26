package app.pikacord.manager

import org.json.JSONObject
import java.io.File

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
            val obj = JSONObject(json)
            val discord = JSONObject(obj.get("discord").toString())
            val bundle = JSONObject(obj.get("bundle").toString())
            return PikacordManifest(
                version = obj.getInt("version"),
                DiscordInfo(
                    version = discord.getString("version"),
                    url = discord.getString("url"),
                    sha256 = discord.getString("sha256"),
                    size = discord.getLong("size")
                ),
                BundleInfo(
                    url = bundle.getString("url"),
                    sha256 = bundle.getString("sha256")
                )
            )
        }
    }
}