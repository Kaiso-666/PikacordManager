package app.pikacord.axml

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class AxmlException(message: String) : Exception(message)

/**
 * Minimal editor for Android binary XML (AXML). It parses the string pool and start-element
 * chunks, mutates attribute values (appending any new strings to the pool so existing string
 * indices never move) and re-serialises the document. Only what the Pikacord patcher needs:
 * renaming the package, swapping the Application class, changing the label, rewriting
 * authority/permission strings and absolutising relative component class names.
 */
class AxmlEditor(source: ByteArray) {
    private val bytes: ByteArray = source.copyOf()

    private var poolOffset = -1
    private var poolSize = 0
    private var poolFlags = 0
    private var poolStyleCount = 0
    private var poolStyleOffsets = IntArray(0)
    private var poolStyles: ByteArray? = null
    private val strings = ArrayList<String>()

    init {
        if (bytes.size < 8) throw AxmlException("file too small")
        if (u16(0) != CHUNK_XML) throw AxmlException("not AXML (type=0x${u16(0).toString(16)})")
        val total = u32(4)
        if (total > bytes.size) throw AxmlException("declared size $total > actual ${bytes.size}")
        var off = 8
        while (off + 8 <= total) {
            val type = u16(off)
            val csize = u32(off + 4)
            if (csize <= 0) throw AxmlException("bad chunk size at $off")
            if (type == CHUNK_STRING_POOL) {
                poolOffset = off
                poolSize = csize
                break
            }
            off += csize
        }
        if (poolOffset < 0) throw AxmlException("no string pool chunk")
        parsePool()
    }

    // ---- public API -------------------------------------------------------

    /** Value of the first attribute named [attrName] on the first element named [elemName]. */
    fun attrValue(elemName: String, attrName: String): String? {
        for (el in elements()) {
            if (strings.getOrNull(el.nameIdx) != elemName) continue
            for (a in el.attrs) {
                if (strings.getOrNull(a.nameIdx) == attrName) return attrString(a)
            }
        }
        return null
    }

    fun hasElement(elemName: String): Boolean = elements().any { strings.getOrNull(it.nameIdx) == elemName }

    /** All string values of attribute [attrName] across every element named [elemName]. */
    fun attrValues(elemName: String, attrName: String): List<String> {
        val out = ArrayList<String>()
        for (el in elements()) {
            if (strings.getOrNull(el.nameIdx) != elemName) continue
            for (a in el.attrs) {
                if (strings.getOrNull(a.nameIdx) == attrName) attrString(a)?.let { out.add(it) }
            }
        }
        return out
    }

    /** Typed value type of the first attribute [attrName] on the first element [elemName], or null. */
    fun attrType(elemName: String, attrName: String): Int? {
        val a = findAttr(elemName, attrName) ?: return null
        return bytes[a.offset + 15].toInt() and 0xFF
    }

    /** Typed value data of the first attribute [attrName] on the first element [elemName], or null. */
    fun attrData(elemName: String, attrName: String): Int? {
        val a = findAttr(elemName, attrName) ?: return null
        return u32(a.offset + 16)
    }

    /** Overwrites the attribute [attrName] on the first element [elemName] with a resource reference. */
    fun setAttrRef(elemName: String, attrName: String, ref: Int): Boolean {
        val a = findAttr(elemName, attrName) ?: return false
        putU32(bytes, a.offset + 8, -1) // rawValue
        putU16(bytes, a.offset + 12, 8) // Res_value.size
        bytes[a.offset + 14] = 0 // res0
        bytes[a.offset + 15] = TYPE_REFERENCE.toByte()
        putU32(bytes, a.offset + 16, ref)
        return true
    }

    private fun findAttr(elemName: String, attrName: String): AttrRef? {
        for (el in elements()) {
            if (strings.getOrNull(el.nameIdx) != elemName) continue
            for (a in el.attrs) {
                if (strings.getOrNull(a.nameIdx) == attrName) return a
            }
        }
        return null
    }

    /**
     * Renames the manifest package and everything that has to follow it so the patched app
     * installs next to the original:
     *  - manifest `package`
     *  - `<application android:name>` -> [wrapperApplication] (if given) and `android:label` -> [newLabel]
     *  - authority / process / taskAffinity / targetPackage / permission* strings under the old package
     *  - declared permission names under the old package
     *  - relative component class names (".Foo") are absolutised against [oldPkg]
     */
    fun renameManifest(oldPkg: String, newPkg: String, wrapperApplication: String?, newLabel: String?) {
        val hasAndroidNs = strings.indexOf(ANDROID_NS) >= 0
        for (el in elements()) {
            val elName = strings.getOrNull(el.nameIdx) ?: continue
            for (a in el.attrs) {
                val name = strings.getOrNull(a.nameIdx) ?: continue
                val ns = if (a.nsIdx == -1) null else strings.getOrNull(a.nsIdx)
                // Renamed without consulting the old value (these attrs are often resource references,
                // e.g. android:label=@string/app_name, where attrString() is null).
                if (elName == "manifest" && name == "package" && ns == null) {
                    setAttrString(a, newPkg)
                    continue
                }
                if (elName == "application" && ns == ANDROID_NS && name == "name") {
                    if (wrapperApplication != null) setAttrString(a, wrapperApplication)
                    continue
                }
                if (elName == "application" && ns == ANDROID_NS && name == "label") {
                    if (newLabel != null) setAttrString(a, newLabel)
                    continue
                }

                val value = attrString(a) ?: continue
                val isAndroidAttr = hasAndroidNs && ns == ANDROID_NS

                if (name == "authorities" || name == "process" || name == "taskAffinity" ||
                    name == "targetPackage" || name == "permission" || name == "readPermission" ||
                    name == "writePermission"
                ) {
                    val renamed = renamePackageString(value, oldPkg, newPkg)
                    if (renamed != null) setAttrString(a, renamed)
                } else if (elName in PERMISSION_ELEMENTS && isAndroidAttr && name == "name") {
                    // Declared permissions AND <uses-permission> requests must move together.
                    val renamed = renamePackageString(value, oldPkg, newPkg)
                    if (renamed != null) setAttrString(a, renamed)
                } else if (elName == "meta-data" && isAndroidAttr && name == "value" && value == oldPkg) {
                    // e.g. android.telephony.PROPERTY_SATELLITE_DATA_OPTIMIZED = own package name.
                    setAttrString(a, newPkg)
                } else if (elName in COMPONENT_ELEMENTS && isAndroidAttr && (name == "name" || name == "targetActivity")) {
                    // Relative class names resolve against the (new) manifest package, so make them absolute.
                    if (value.startsWith(".")) setAttrString(a, oldPkg + value)
                    else if (!value.contains(".")) setAttrString(a, "$oldPkg.$value")
                }
            }
        }
    }

    /** Serialised document with the (possibly extended) string pool. */
    fun toByteArray(): ByteArray {
        val pool = buildPool()
        val out = ByteArrayOutputStream(bytes.size + 1024)
        out.write(bytes, 0, poolOffset)
        out.write(pool)
        if (poolOffset + poolSize < bytes.size) {
            out.write(bytes, poolOffset + poolSize, bytes.size - (poolOffset + poolSize))
        }
        val result = out.toByteArray()
        putU32(result, 4, result.size)
        return result
    }

    // ---- string pool ------------------------------------------------------

    private fun parsePool() {
        val count = u32(poolOffset + 8)
        poolStyleCount = u32(poolOffset + 12)
        poolFlags = u32(poolOffset + 16)
        val stringsStart = u32(poolOffset + 20)
        val stylesStart = u32(poolOffset + 24)
        val utf8 = (poolFlags and FLAG_UTF8) != 0
        for (i in 0 until count) {
            val rel = u32(poolOffset + 28 + i * 4)
            strings.add(readPoolString(poolOffset + stringsStart + rel, utf8))
        }
        if (poolStyleCount > 0 && stylesStart != 0) {
            poolStyleOffsets = IntArray(poolStyleCount) { u32(poolOffset + 28 + count * 4 + it * 4) }
            val end = minOf(poolOffset + poolSize, bytes.size)
            poolStyles = bytes.copyOfRange(poolOffset + stylesStart, end)
        }
    }

    private fun readPoolString(start: Int, utf8: Boolean): String {
        if (utf8) {
            var p = start
            var len = bytes[p].toInt() and 0xFF
            p++
            if (len and 0x80 != 0) {
                len = ((len and 0x7F) shl 8) or (bytes[p].toInt() and 0xFF)
                p++
            }
            var byteLen = bytes[p].toInt() and 0xFF
            p++
            if (byteLen and 0x80 != 0) {
                byteLen = ((byteLen and 0x7F) shl 8) or (bytes[p].toInt() and 0xFF)
                p++
            }
            return String(bytes, p, byteLen, StandardCharsets.UTF_8)
        }
        var p = start
        var len = u16(p)
        p += 2
        if (len and 0x8000 != 0) {
            len = ((len and 0x7FFF) shl 16) or u16(p)
            p += 2
        }
        val chars = CharArray(len)
        for (i in 0 until len) {
            chars[i] = ((bytes[p + i * 2].toInt() and 0xFF) or ((bytes[p + i * 2 + 1].toInt() and 0xFF) shl 8)).toChar()
        }
        return String(chars)
    }

    private fun buildPool(): ByteArray {
        val utf8 = (poolFlags and FLAG_UTF8) != 0
        val data = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for ((i, s) in strings.withIndex()) {
            offsets[i] = data.size()
            if (utf8) {
                val encoded = s.toByteArray(StandardCharsets.UTF_8)
                writeLen8(data, s.length)
                writeLen8(data, encoded.size)
                data.write(encoded)
                data.write(0)
            } else {
                writeLen16(data, s.length)
                for (c in s) {
                    data.write(c.code and 0xFF)
                    data.write((c.code ushr 8) and 0xFF)
                }
                data.write(0)
                data.write(0)
            }
        }
        while (data.size() % 4 != 0) data.write(0)

        val styles = poolStyles
        val styleBytes = if (poolStyleCount > 0 && styles != null) styles else ByteArray(0)
        if (styleBytes.isNotEmpty()) {
            // keep the pool 4-byte aligned after the styles section
            val pad = (4 - (styleBytes.size % 4)) % 4
            if (pad == 0) { /* nothing */ }
        }

        val headerSize = 28
        val stringsStart = headerSize + 4 * strings.size + 4 * poolStyleCount
        val dataBytes = data.toByteArray()
        val stylesStart = if (poolStyleCount > 0 && styleBytes.isNotEmpty()) stringsStart + dataBytes.size else 0
        val chunkSize = stringsStart + dataBytes.size + styleBytes.size

        val out = ByteArrayOutputStream()
        writeU16(out, CHUNK_STRING_POOL)
        writeU16(out, headerSize)
        writeU32(out, chunkSize)
        writeU32(out, strings.size)
        writeU32(out, poolStyleCount)
        writeU32(out, poolFlags)
        writeU32(out, stringsStart)
        writeU32(out, stylesStart)
        for (o in offsets) writeU32(out, o)
        for (o in poolStyleOffsets) writeU32(out, o)
        out.write(dataBytes)
        out.write(styleBytes)
        return out.toByteArray()
    }

    private fun writeLen8(out: ByteArrayOutputStream, len: Int) {
        if (len < 0x80) {
            out.write(len)
        } else {
            out.write(0x80 or ((len ushr 8) and 0x7F))
            out.write(len and 0xFF)
        }
    }

    private fun writeLen16(out: ByteArrayOutputStream, len: Int) {
        if (len < 0x8000) {
            writeU16(out, len)
        } else {
            writeU16(out, 0x8000 or ((len ushr 16) and 0x7FFF))
            writeU16(out, len and 0xFFFF)
        }
    }

    private fun intern(s: String): Int {
        val existing = strings.indexOf(s)
        if (existing >= 0) return existing
        strings.add(s)
        return strings.size - 1
    }

    // ---- element scanning -------------------------------------------------

    private data class AttrRef(val offset: Int, val nsIdx: Int, val nameIdx: Int)
    private data class ElemRef(val nameIdx: Int, val attrs: List<AttrRef>)

    private fun elements(): List<ElemRef> {
        val result = ArrayList<ElemRef>()
        var off = 8
        val total = minOf(u32(4), bytes.size)
        while (off + 8 <= total) {
            val type = u16(off)
            val csize = u32(off + 4)
            if (csize <= 0) break
            if (type == CHUNK_START_ELEMENT) {
                val headerSize = u16(off + 2)
                val ext = off + headerSize
                val nameIdx = u32(ext + 4)
                val attrStart = u16(ext + 8)
                val attrSize = u16(ext + 10)
                val attrCount = u16(ext + 12)
                val attrsOff = ext + attrStart
                val attrs = ArrayList<AttrRef>(attrCount)
                for (i in 0 until attrCount) {
                    val a = attrsOff + i * attrSize
                    attrs.add(AttrRef(a, u32(a), u32(a + 4)))
                }
                result.add(ElemRef(nameIdx, attrs))
            }
            off += csize
        }
        return result
    }

    private fun attrString(a: AttrRef): String? {
        val type = bytes[a.offset + 15].toInt() and 0xFF
        if (type == TYPE_STRING) {
            val d = u32(a.offset + 16)
            if (d in strings.indices) return strings[d]
        }
        val raw = u32(a.offset + 8)
        if (raw != -1 && raw in strings.indices) return strings[raw]
        return null
    }

    private fun setAttrString(a: AttrRef, value: String) {
        val idx = intern(value)
        putU32(bytes, a.offset + 8, idx) // rawValue
        putU16(bytes, a.offset + 12, 8) // Res_value.size
        bytes[a.offset + 14] = 0 // res0
        bytes[a.offset + 15] = TYPE_STRING.toByte()
        putU32(bytes, a.offset + 16, idx)
    }

    private fun renamePackageString(value: String, oldPkg: String, newPkg: String): String? =
        when {
            value == oldPkg -> newPkg
            value.startsWith("$oldPkg.") -> newPkg + value.substring(oldPkg.length)
            else -> null
        }

    // ---- little-endian helpers -------------------------------------------

    private fun u16(off: Int): Int =
        (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(off: Int): Int =
        (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8) or
            ((bytes[off + 2].toInt() and 0xFF) shl 16) or
            ((bytes[off + 3].toInt() and 0xFF) shl 24)

    companion object {
        private const val CHUNK_XML = 0x0003
        private const val CHUNK_STRING_POOL = 0x0001
        private const val CHUNK_START_ELEMENT = 0x0102
        private const val FLAG_UTF8 = 0x100
        private const val TYPE_REFERENCE = 0x01
        private const val TYPE_STRING = 0x03
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private val COMPONENT_ELEMENTS = setOf("activity", "activity-alias", "service", "receiver", "provider")
        private val PERMISSION_ELEMENTS = setOf(
            "permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23"
        )

        private fun putU16(bytes: ByteArray, off: Int, v: Int) {
            bytes[off] = (v and 0xFF).toByte()
            bytes[off + 1] = ((v ushr 8) and 0xFF).toByte()
        }

        private fun putU32(bytes: ByteArray, off: Int, v: Int) {
            bytes[off] = (v and 0xFF).toByte()
            bytes[off + 1] = ((v ushr 8) and 0xFF).toByte()
            bytes[off + 2] = ((v ushr 16) and 0xFF).toByte()
            bytes[off + 3] = ((v ushr 24) and 0xFF).toByte()
        }

        private fun writeU16(out: ByteArrayOutputStream, v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        private fun writeU32(out: ByteArrayOutputStream, v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
    }
}
