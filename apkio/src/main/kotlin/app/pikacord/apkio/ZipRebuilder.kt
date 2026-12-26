package app.pikacord.apkio

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Streaming raw-ZIP rebuilder for APKs (keeps on-device memory flat: the 157 MB ABI split is
 * copied in 64 KiB chunks, never loaded whole). Walks the source central directory, keeps
 * entry order, drops [Options.drop] matches, swaps [Options.replacements] (missing names are
 * appended), and writes fresh local headers + data + central directory: no old JAR signatures,
 * no old APK Signing Block, STORED entries aligned (.so -> 16 KiB, rest 4 B) via a 0xd935 extra.
 */
class ZipRebuilder {

    data class Options(
        /** name -> new uncompressed bytes. Names not in the archive are appended at the end. */
        val replacements: Map<String, ByteArray> = emptyMap(),
        val drop: ((String) -> Boolean)? = null,
        val soAlignment: Int = 16384,
        val storedAlignment: Int = 4,
    )

    private class EntryMeta(
        val name: String,
        val nameBytes: ByteArray,
        val crc: Long,
        val csize: Long,
        val usize: Long,
        val method: Int,
        val dosTime: Int,
        val dosDate: Int,
        val localExtra: ByteArray,
        val cdExtra: ByteArray,
        val dataOffset: Long,
    )

    private class Plan(
        val meta: EntryMeta?,
        val name: String,
        val nameBytes: ByteArray,
        val method: Int,
        val crc: Long,
        val csize: Long,
        val usize: Long,
        val dosTime: Int,
        val dosDate: Int,
        val localExtra: ByteArray,
        val cdExtra: ByteArray,
        /** Pre-compressed bytes for replaced/added entries; null means copy from source. */
        val data: ByteArray?,
    )

    fun rebuild(source: File, output: File, opts: Options = Options()): File {
        RandomAccessFile(source, "r").use { raf ->
            val metas = readEntries(raf)
            val plan = ArrayList<Plan>(metas.size + opts.replacements.size)
            val seen = HashSet<String>()

            for (m in metas) {
                val repl = opts.replacements[m.name]
                if (repl == null) {
                    if (opts.drop?.invoke(m.name) == true) continue
                    plan.add(copyPlan(m))
                } else {
                    plan.add(replacePlan(m, repl))
                }
                seen.add(m.name)
            }
            for ((name, bytes) in opts.replacements) {
                if (name in seen) continue
                val stored = name.startsWith("lib/") && name.endsWith(".so")
                plan.add(newPlan(name, bytes, if (stored) METHOD_STORED else METHOD_DEFLATED))
            }
            if (plan.size > 0xFFFF) throw ZipRebuildException("entry count ${plan.size} > 65535")

            output.parentFile?.mkdirs()
            FileOutputStream(output).use { fos ->
                writeZip(raf, BufferedOutputStream(fos, 1 shl 20), plan, opts)
            }
        }
        return output
    }

    // ---- plans ------------------------------------------------------------

    private fun copyPlan(m: EntryMeta) = Plan(
        meta = m, name = m.name, nameBytes = m.nameBytes, method = m.method, crc = m.crc,
        csize = m.csize, usize = m.usize, dosTime = m.dosTime, dosDate = m.dosDate,
        localExtra = m.localExtra, cdExtra = m.cdExtra, data = null,
    )

    private fun replacePlan(m: EntryMeta, bytes: ByteArray): Plan {
        // STORED stays STORED (resources.arsc, native libs); DEFLATED is recompressed.
        val data = if (m.method == METHOD_STORED) bytes else deflateRaw(bytes)
        return Plan(
            meta = m, name = m.name, nameBytes = m.nameBytes, method = m.method, crc = crc32(bytes),
            csize = data.size.toLong(), usize = bytes.size.toLong(), dosTime = m.dosTime, dosDate = m.dosDate,
            localExtra = m.localExtra, cdExtra = m.cdExtra, data = data,
        )
    }

    private fun newPlan(name: String, bytes: ByteArray, method: Int): Plan {
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        val data = if (method == METHOD_STORED) bytes else deflateRaw(bytes)
        return Plan(
            meta = null, name = name, nameBytes = nameBytes, method = method, crc = crc32(bytes),
            csize = data.size.toLong(), usize = bytes.size.toLong(),
            dosTime = 0, dosDate = 0x0021, // 1980-01-01, deterministic
            localExtra = ByteArray(0), cdExtra = ByteArray(0), data = data,
        )
    }

    // ---- reading ----------------------------------------------------------

    private fun readEntries(raf: RandomAccessFile): List<EntryMeta> {
        val len = raf.length()
        if (len < 22) throw ZipRebuildException("file too small to be a ZIP")
        val tailLen = minOf(len, 22L + 0xFFFF).toInt()
        val tail = ByteArray(tailLen)
        raf.seek(len - tailLen)
        raf.readFully(tail)

        var eocd = -1
        for (i in tailLen - 22 downTo 0) {
            if (u32(tail, i) == SIG_EOCD && i + 22 + u16(tail, i + 20) == tailLen) {
                eocd = i
                break
            }
        }
        if (eocd < 0) throw ZipRebuildException("EOCD not found")
        val disk = u16(tail, eocd + 4)
        val cdDisk = u16(tail, eocd + 6)
        val total = u16(tail, eocd + 10)
        val cdSize = u32(tail, eocd + 12).toLong() and 0xFFFFFFFFL
        val cdOffset = u32(tail, eocd + 16).toLong() and 0xFFFFFFFFL
        if (disk != 0 || cdDisk != 0) throw ZipRebuildException("multi-disk ZIP not supported")
        if (total == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) throw ZipRebuildException("ZIP64 not supported")
        if (cdOffset + cdSize > len) throw ZipRebuildException("central directory out of bounds")

        val cd = ByteArray(cdSize.toInt())
        raf.seek(cdOffset)
        raf.readFully(cd)

        val result = ArrayList<EntryMeta>(total)
        var p = 0
        repeat(total) {
            if (p + 46 > cd.size || u32(cd, p) != SIG_CD) throw ZipRebuildException("bad central directory entry at $p")
            val flags = u16(cd, p + 8)
            val method = u16(cd, p + 10)
            val dosTime = u16(cd, p + 12)
            val dosDate = u16(cd, p + 14)
            val crc = u32(cd, p + 16).toLong() and 0xFFFFFFFFL
            val csize = u32(cd, p + 20).toLong() and 0xFFFFFFFFL
            val usize = u32(cd, p + 24).toLong() and 0xFFFFFFFFL
            val nameLen = u16(cd, p + 28)
            val extraLen = u16(cd, p + 30)
            val commentLen = u16(cd, p + 32)
            val localOff = u32(cd, p + 42).toLong() and 0xFFFFFFFFL
            if (csize == 0xFFFFFFFFL || usize == 0xFFFFFFFFL) throw ZipRebuildException("ZIP64 entry not supported")
            if ((flags and 0x1) != 0) throw ZipRebuildException("encrypted entry not supported")
            if (method != METHOD_STORED && method != METHOD_DEFLATED) throw ZipRebuildException("unsupported method $method")
            if (p + 46 + nameLen + extraLen + commentLen > cd.size) throw ZipRebuildException("truncated central directory")

            val nameBytes = cd.copyOfRange(p + 46, p + 46 + nameLen)
            val name = String(nameBytes, StandardCharsets.UTF_8)
            val cdExtra = cd.copyOfRange(p + 46 + nameLen, p + 46 + nameLen + extraLen)
            p += 46 + nameLen + extraLen + commentLen

            if (localOff + 30 > len) throw ZipRebuildException("bad local header offset for $name")
            val lh = ByteArray(30)
            raf.seek(localOff)
            raf.readFully(lh)
            if (u32(lh, 0) != SIG_LOCAL) throw ZipRebuildException("bad local header for $name")
            val lNameLen = u16(lh, 26)
            val lExtraLen = u16(lh, 28)
            val localExtra = ByteArray(lExtraLen)
            if (lExtraLen > 0) {
                raf.seek(localOff + 30 + lNameLen)
                raf.readFully(localExtra)
            }
            val dataOffset = localOff + 30 + lNameLen + lExtraLen
            if (dataOffset + csize > len) throw ZipRebuildException("entry data out of bounds: $name")

            result.add(
                EntryMeta(
                    name = name, nameBytes = nameBytes, crc = crc, csize = csize, usize = usize,
                    method = method, dosTime = dosTime, dosDate = dosDate,
                    localExtra = localExtra, cdExtra = cdExtra, dataOffset = dataOffset,
                )
            )
        }
        return result
    }

    // ---- writing ----------------------------------------------------------

    private class Counter(private val out: OutputStream) : OutputStream() {
        var pos = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            pos++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            pos += len
        }

        override fun flush() = out.flush()
        override fun close() = out.close()
    }

    private fun writeZip(raf: RandomAccessFile, rawOut: OutputStream, plan: List<Plan>, opts: Options) {
        val out = Counter(rawOut)
        val cd = ByteArrayOutputStream(plan.size * 64)
        val localOffsets = LongArray(plan.size)
        val chunk = ByteArray(1 shl 16)

        for ((i, e) in plan.withIndex()) {
            localOffsets[i] = out.pos
            val align = when {
                e.method != METHOD_STORED -> 1
                e.name.startsWith("lib/") && e.name.endsWith(".so") -> opts.soAlignment
                else -> opts.storedAlignment
            }
            val fixed = out.pos + 30 + e.nameBytes.size + e.localExtra.size
            var pad = if (align <= 1) 0 else ((align - (fixed % align)) % align).toInt()
            // Padding lives in its own extra record: id(2) + len(2) + data(len); must be >= 6 bytes.
            if (pad in 1..5) pad += align
            val extraTotal = e.localExtra.size + pad
            if (e.nameBytes.size > 0xFFFF || extraTotal > 0xFFFF) throw ZipRebuildException("header too large: ${e.name}")
            if (e.csize > 0xFFFFFFFFL || e.usize > 0xFFFFFFFFL) throw ZipRebuildException("entry too large (ZIP64 unsupported): ${e.name}")

            val hdr = ByteArrayOutputStream(30 + e.nameBytes.size + extraTotal)
            writeU32(hdr, SIG_LOCAL)
            writeU16(hdr, 20)     // version needed
            writeU16(hdr, 0x0800) // UTF-8 names, no data descriptor
            writeU16(hdr, e.method)
            writeU16(hdr, e.dosTime)
            writeU16(hdr, e.dosDate)
            writeU32(hdr, e.crc.toInt())
            writeU32(hdr, e.csize.toInt())
            writeU32(hdr, e.usize.toInt())
            writeU16(hdr, e.nameBytes.size)
            writeU16(hdr, extraTotal)
            hdr.write(e.nameBytes)
            hdr.write(e.localExtra)
            if (pad > 0) {
                writeU16(hdr, ALIGN_EXTRA_ID)
                writeU16(hdr, pad - 4)
                hdr.write(ByteArray(pad - 4))
            }
            out.write(hdr.toByteArray())

            val data = e.data
            if (data != null) {
                out.write(data)
            } else {
                val m = e.meta!!
                raf.seek(m.dataOffset)
                var left = m.csize
                while (left > 0) {
                    val n = raf.read(chunk, 0, minOf(chunk.size.toLong(), left).toInt())
                    if (n <= 0) throw ZipRebuildException("unexpected EOF in ${m.name}")
                    out.write(chunk, 0, n)
                    left -= n
                }
            }

            writeU32(cd, SIG_CD)
            writeU16(cd, 20) // made by
            writeU16(cd, 20) // needed
            writeU16(cd, 0x0800)
            writeU16(cd, e.method)
            writeU16(cd, e.dosTime)
            writeU16(cd, e.dosDate)
            writeU32(cd, e.crc.toInt())
            writeU32(cd, e.csize.toInt())
            writeU32(cd, e.usize.toInt())
            writeU16(cd, e.nameBytes.size)
            writeU16(cd, e.cdExtra.size)
            writeU16(cd, 0) // comment
            writeU16(cd, 0) // disk start
            writeU16(cd, 0) // internal attrs
            writeU32(cd, 0) // external attrs
            if (localOffsets[i] > 0xFFFFFFFFL) throw ZipRebuildException("ZIP64 unsupported (>4 GiB)")
            writeU32(cd, localOffsets[i].toInt())
            cd.write(e.nameBytes)
            cd.write(e.cdExtra)
        }

        val cdStart = out.pos
        val cdBytes = cd.toByteArray()
        if (cdStart + cdBytes.size > 0xFFFFFFFFL) throw ZipRebuildException("ZIP64 unsupported (>4 GiB)")
        out.write(cdBytes)

        val eocd = ByteArrayOutputStream(22)
        writeU32(eocd, SIG_EOCD)
        writeU16(eocd, 0)
        writeU16(eocd, 0)
        writeU16(eocd, plan.size)
        writeU16(eocd, plan.size)
        writeU32(eocd, cdBytes.size)
        writeU32(eocd, cdStart.toInt())
        writeU16(eocd, 0)
        out.write(eocd.toByteArray())
        out.flush()
    }

    // ---- helpers ----------------------------------------------------------

    private fun crc32(data: ByteArray): Long {
        val crc = CRC32()
        crc.update(data)
        return crc.value and 0xFFFFFFFFL
    }

    private fun deflateRaw(data: ByteArray): ByteArray {
        val def = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            def.setInput(data)
            def.finish()
            val out = ByteArrayOutputStream(maxOf(64, data.size / 2))
            val buf = ByteArray(16384)
            while (!def.finished()) {
                val n = def.deflate(buf)
                if (n == 0 && def.needsInput()) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            def.end()
        }
    }

    private fun u16(d: ByteArray, o: Int): Int =
        (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)

    private fun u32(d: ByteArray, o: Int): Int =
        (d[o].toInt() and 0xFF) or
            ((d[o + 1].toInt() and 0xFF) shl 8) or
            ((d[o + 2].toInt() and 0xFF) shl 16) or
            ((d[o + 3].toInt() and 0xFF) shl 24)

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

    companion object {
        private const val SIG_LOCAL = 0x04034b50
        private const val SIG_CD = 0x02014b50
        private const val SIG_EOCD = 0x06054b50
        private const val METHOD_STORED = 0
        private const val METHOD_DEFLATED = 8
        private const val ALIGN_EXTRA_ID = 0xD935 // Android ZIP alignment extra field
    }
}

class ZipRebuildException(message: String) : Exception(message)
