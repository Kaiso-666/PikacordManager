package app.pikacord.apkio

import app.pikacord.axml.AxmlEditor
import java.io.File
import java.util.zip.ZipFile

/**
 * Re-skins the patched app's default launcher icon (android:icon = mipmap/ic_logo_square,
 * android:roundIcon = mipmap/ic_logo_round) with the Pikacord rabbit without touching
 * resources.arsc:
 *  - ic_logo_foreground PNGs become the rabbit silhouette (adaptive foreground + monochrome)
 *  - ic_logo_square / ic_logo_round PNGs become the legacy (API < 26) icons
 *  - ic_launcher_foreground PNGs become the solid theme colour and both adaptive-icon XMLs
 *    are repointed to it as their background layer (it is otherwise only referenced by
 *    ic_launcher_round.xml, which no launcher entry uses on Discord 358.15)
 * Returns null (and the caller keeps Discord's icon) when the APK layout is not the expected one.
 */
object AdaptiveIconPatch {
    private const val MIPMAP_V26 = "res/mipmap-anydpi-v26"
    private val ADAPTIVE_XMLS = listOf(
        "$MIPMAP_V26/ic_logo_square.xml",
        "$MIPMAP_V26/ic_logo_round.xml",
    )
    private const val FG_REFERENCE_XML = "$MIPMAP_V26/ic_launcher_round.xml"
    private const val TYPE_REFERENCE = 0x01

    fun build(baseApk: File, iconFiles: Map<String, ByteArray>): Map<String, ByteArray>? {
        if (iconFiles.isEmpty()) return null
        try {
            ZipFile(baseApk).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toHashSet()
                if (!names.containsAll(iconFiles.keys)) return null
                if (FG_REFERENCE_XML !in names) return null
                if (ADAPTIVE_XMLS.any { it !in names }) return null

                val fgProbe = AxmlEditor(readEntry(zip, FG_REFERENCE_XML) ?: return null)
                if (fgProbe.attrType("foreground", "drawable") != TYPE_REFERENCE) return null
                val bgLayerRef = fgProbe.attrData("foreground", "drawable") ?: return null

                val out = LinkedHashMap<String, ByteArray>()
                for (xmlName in ADAPTIVE_XMLS) {
                    val editor = AxmlEditor(readEntry(zip, xmlName) ?: return null)
                    if (editor.attrType("background", "drawable") != TYPE_REFERENCE) return null
                    if (editor.attrType("foreground", "drawable") != TYPE_REFERENCE) return null
                    if (!editor.setAttrRef("background", "drawable", bgLayerRef)) return null
                    out[xmlName] = editor.toByteArray()
                }
                out.putAll(iconFiles)
                return out
            }
        } catch (e: Exception) {
            return null
        }
    }

    private fun readEntry(zip: ZipFile, name: String): ByteArray? {
        val entry = zip.getEntry(name) ?: return null
        return zip.getInputStream(entry).use { it.readBytes() }
    }
}
