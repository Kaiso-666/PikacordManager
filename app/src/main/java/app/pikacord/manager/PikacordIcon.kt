package app.pikacord.manager

import android.content.Context

/** Launcher icon baked into the patched Pikacord app on the next install / re-patch. */
enum class PikacordIcon(
    val key: String,
    val labelRes: Int,
    val assetName: String?,
) {
    Discord("discord", R.string.pikacord_icon_discord, null),
    Yellow("yellow", R.string.pikacord_icon_yellow, "yellow"),
    Neon("neon", R.string.pikacord_icon_neon, "neon"),
    Paper("paper", R.string.pikacord_icon_paper, "paper");

    companion object {
        private const val PREFS = "pikacord"
        private const val KEY_CHOSEN = "pikacord_icon"
        private const val KEY_APPLIED = "pikacord_icon_applied"

        private val DENSITIES = listOf(
            "xhdpi" to "mipmap-xhdpi-v4",
            "xxhdpi" to "mipmap-xxhdpi-v4",
            "xxxhdpi" to "mipmap-xxxhdpi-v4",
        )
        private val FILES = listOf(
            "ic_logo_foreground",
            "ic_logo_square",
            "ic_logo_round",
            "ic_launcher_foreground",
        )

        fun chosen(context: Context): PikacordIcon = parse(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CHOSEN, null))

        fun applied(context: Context): PikacordIcon = parse(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_APPLIED, null))

        fun setChosen(context: Context, icon: PikacordIcon) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CHOSEN, icon.key).apply()
        }

        fun markApplied(context: Context, icon: PikacordIcon) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_APPLIED, icon.key).apply()
        }

        private fun parse(key: String?): PikacordIcon = entries.firstOrNull { it.key == key } ?: Discord

        /** ZIP entry path -> PNG bytes for the chosen icon; empty for the stock Discord icon. */
        fun loadReplacements(context: Context, icon: PikacordIcon): Map<String, ByteArray> {
            val name = icon.assetName ?: return emptyMap()
            val out = LinkedHashMap<String, ByteArray>()
            for ((density, dir) in DENSITIES) {
                for (file in FILES) {
                    val bytes = context.assets.open("iconart/$name/${density}_$file.png").use { it.readBytes() }
                    out["res/$dir/$file.png"] = bytes
                }
            }
            return out
        }
    }
}
