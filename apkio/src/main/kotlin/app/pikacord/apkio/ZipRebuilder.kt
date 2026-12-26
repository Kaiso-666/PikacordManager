package app.pikacord.apkio

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Original raw-ZIP rebuilder for APKs.
 *
 * Walks the source central directory, keeps entry order, drops entries matching
 * [Options.drop], swaps entries found in [Options.replacements] and appends
 * replacements that did not exist yet. Everything is written fresh: local headers,
 * data, central directory (no old APK Signing Block, no data descriptors), with
 * STORED entries aligned so `zipalign -c -P 16` passes (`.so` -> 16 KiB, rest 4 B).
 */
class ZipRebuilder {

    data class Options(
        /** name -> new uncompressed bytes. Missing entries are appended at the end. */
        val replacements: Map<String, ByteArray> = emptyMap(),
        /** entries to drop (old META-INF signatures etc.). Replacements win over drop. */
        val drop: ((String) -> Boolean)? = null,
        val soAlignment: Int = 16384,
        val storedAlignment: Int = 4,
    )

    private data class Entry(
        val name: String,
        val nameBytes: ByteArray,
        val crc: Long,
        val compressedSize: Int,
        val uncompressedSize: Int,
        val method: Int,
        val dosTime: Int,
        val dosDate: Int,
        val localExtra: ByteArray,
        val cdExtra: ByteArray,
        val data: ByteArray,
    )

    fun rebuild(source: File, output: File, opts: Options = Options()): File {
        val src = source.readBytes()
        val entries = readEntries(src)
        val out = ArrayList<Entry>(entries.size + opts.replacements.size)
        val seen = HashSet<String>()

        for (e in entries) {
            val repl = opts.replacements[e.name]
            if (repl == null && opts.drop?.invoke(e.name) == true) continue
            seen.add(e.name)
            out.add(if (repl != null) replaced(e, repl) else e)
        }
        for ((name, bytes) in opts.replacements) {
            if (name in seen) continue
            val stored = name.startsWith("lib/") && name.endsWith(".so")
            out.add(newEntry(name, bytes, if (stored) METHOD_STORED else METHOD_DEFLATED))
        }

        if (out.size > 0xFFFF) throw ZipRebuildException("entry count ${out.size} > 65535")
        output.parentFile?.mkdirs()
        writeZip(output, out, opts)
        return output
    }

    private fun replaced(e: Entry, bytes: ByteArray): Entry {
        // STORED stays STORED (e.g. resources.arsc, native libs); DEFLATED is recompressed.
        return if (e.method == METHOD_STORED) {
            e.copy(
                crc = crc32(bytes),
                compressedSize = bytes.size,
                uncompressedSize = bytes.size,
                data = bytes,
            )
        } else {
            val comp = deflateRaw(bytes)
            e.copy(
                crc = crc32(bytes),
                compressedSize = comp.size,
                uncompressedSize = bytes.size,
                data = comp,
            )
        }
    }

    private fun newEntry(name: String, bytes: ByteArray, method: Int): Entry {
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        val data = if (method == METHOD_STORED) bytes else deflateRaw(bytes)
        return Entry(
            name = name,
            nameBytes = nameBytes,
            crc = crc32(bytes),
            compressedSize = data.size,
            uncompressedSize = bytes.size,
            method = method,
            dosTime = 0,
            dosDate = 0x0021, // 1980-01-01, deterministic
            localExtra = ByteArray(0),
            cdExtra = ByteArray(0),
            data = data,
        )
    }

    // ---- reading ----------------------------------------------------------

    private fun readEntries(data: ByteArray): List<Entry> {
        val eocd = findEocd(data) ?: throw ZipRebuildException("EOCD not found")
        val disk = u16(data, eocd + 4)
        val cdDisk = u16(data, eocd + 6)
        val total = u16(data, eocd + 8)
        val cdSize = u32(data, eocd + 12)
        val cdOffset = u32(data, eocd + 16)
        if (disk != 0 || cdDisk != 0) throw ZipRebuildException("multi-disk ZIP not supported")
        if (total == 0xFFFF || cdSize == -1 || cdOffset == -1) throw ZipRebuildException("ZIP64 not supported")
        if (cdOffset < 0 || cdSize < 0 || cdOffset.toLong() + cdSize > data.size) {
            throw ZipRebuildException("central directory out of bounds (off=$cdOffset size=$cdSize file=${data.size})")
        }

        val result = ArrayList<Entry>(total)
        var p = cdOffset
        val end = cdOffset + cdSize
        repeat(total) {
            if (p + 46 > end || u32(data, p) != SIG_CD) throw ZipRebuildException("bad central directory entry at $p")
            val flags = u16(data, p + 8)
            val method = u16(data, p + 10)
            val dosTime = u16(data, p + 12)
            val dosDate = u16(data, p + 14)
            val crc = u32(data, p + 16).toLong() and 0xFFFFFFFFL
            val csize = u32(data, p + 20)
            val usize = u32(data, p + 24)
            val nameLen = u16(data, p + 28)
            val extraLen = u16(data, p + 30)
            val commentLen = u16(data, p + 32)
            val localOff = u32(data, p + 42)
            if (csize < 0 || usize < 0) throw ZipRebuildException("ZIP64 entry not supported")
            if ((flags and 0x1) != 0) throw ZipRebuildException("encrypted entry not supported")
            if (method != METHOD_STORED && method != METHOD_DEFLATED) throw ZipRebuildException("unsupported method $method for entry at $p")

            val nameBytes = data.copyOfRange(p + 46, p + 46 + nameLen)
            val name = String(nameBytes, StandardCharsets.UTF_8)
            val cdExtra = data.copyOfRange(p + 46 + nameLen, p + 46 + nameLen + extraLen)
            p += 46 + nameLen + extraLen + commentLen

            if (localOff < 0 || localOff + 30 > data.size || u32(data, localOff) != SIG_LOCAL) {
                throw ZipRebuildException("bad local header for $name")
            }
            val lNameLen = u16(data, localOff + 26)
            val lExtraLen = u16(data, localOff + 28)
            val localExtra = data.copyOfRange(localOff + 30 + lNameLen, localOff + 30 + lNameLen + lExtraLen)
            val dataStart = localOff + 30 + lNameLen + lExtraLen
            if (dataStart.toLong() + csize > data.size) throw ZipRebuildException("entry data out of bounds: $name")
            val raw = data.copyOfRange(dataStart, dataStart + csize)

            result.add(
                Entry(
                    name = name,
                    nameBytes = nameBytes,
                    crc = crc,
                    compressedSize = csize,
                    uncompressedSize = usize,
                    method = method,
                    dosTime = dosTime,
                    dosDate = dosDate,
                    localExtra = localExtra,
                    cdExtra = cdExtra,
                    data = raw,
                )
            )
        }
        return result
    }

    private fun findEocd(data: ByteArray): Int? {
        val min = maxOf(0, data.size - 22 - 0xFFFF)
        for (p in data.size - 22 downTo min) {
            if (u32(data, p) == SIG_EOCD) {
                val commentLen = u16(data, p + 20)
                if (p + 22 + commentLen == data.size) return p
            }
        }
        return null
    }

    // ---- writing ----------------------------------------------------------

    private fun writeZip(output: File, entries: List<Entry>, opts: Options) {
        FileOutputStream(output).buffered(1 shl 20).use { fos ->
            val cd = ByteArrayOutputStream(entries.size * 64)
            val localOffsets = LongArray(entries.size)
            var pos = 0L

            for ((i, e) in entries.withIndex()) {
                localOffsets[i] = pos
                val align = if (e.method == METHOD_STORED) {
                    if (e.name.startsWith("lib/") && e.name.endsWith(".so")) opts.soAlignment else opts.storedAlignment
                } else 1

                val fixed = pos + 30 + e.nameBytes.size + e.localExtra.size
                var pad = if (align <= 1) 0 else ((align - (fixed % align)) % align).toInt()
                // Alignment padding is its own extra-field record: id(2) + len(2) + data(len).
                if (pad in 1..5) pad += align

                val extraTotal = e.localExtra.size + pad
                if (e.compressedSize.toLong() > 0xFFFFFFFFL || e.uncompressedSize.toLong() > 0xFFFFFFFFL) {
                    throw ZipRebuildException("entry too large: ${e.name} (ZIP64 unsupported)")
                }
                if (extraTotal > 0xFFFF || e.nameBytes.size > 0xFFFF) throw ZipRebuildException("header too large: ${e.name}")

                val hdr = ByteArrayOutputStream(30 + e.nameBytes.size + extraTotal)
                writeU32(hdr, SIG_LOCAL)
                writeU16(hdr, 20)                  // version needed
                writeU16(hdr, 0x0800)              // UTF-8 names, no data descriptor
                writeU16(hdr, e.method)
                writeU16(hdr, e.dosTime)
                writeU16(hdr, e.dosDate)
                writeU32(hdr, e.crc.toInt())
                writeU32(hdr, e.compressedSize)
                writeU32(hdr, e.uncompressedSize)
                writeU16(hdr, e.nameBytes.size)
                writeU16(hdr, extraTotal)
                hdr.write(e.nameBytes)
                hdr.write(e.localExtra)
                if (pad > 0) {
                    writeU16(hdr, ALIGN_EXTRA_ID)
                    writeU16(hdr, pad - 4)
                    hdr.write(ByteArray(pad - 4))
                }
                fos.write(hdr.toByteArray())
                fos.write(e.data)
                pos += hdr.size().toLong() + e.data.size.toLong()
            }

            val cdStart = pos
            for ((i, e) in entries.withIndex()) {
                if (localOffsets[i] > 0xFFFFFFFFL) throw ZipRebuildException("ZIP64 unsupported (>4 GiB)")
                writeU32(cd, SIG_CD)
                writeU16(cd, 20) // made by
                writeU16(cd, 20) // needed
                writeU16(cd, 0x0800)
                writeU16(cd, e.method)
                writeU16(cd, e.dosTime)
                writeU16(cd, e.dosDate)
                writeU32(cd, e.crc.toInt())
                writeU32(cd, e.compressedSize)
                writeU32(cd, e.uncompressedSize)
                writeU16(cd, e.nameBytes.size)
                writeU16(cd, e.cdExtra.size)
                writeU16(cd, 0) // comment
                writeU16(cd, 0) // disk start
                writeU16(cd, 0) // internal attrs
                writeU32(cd, 0) // external attrs
                writeU32(cd, localOffsets[i].toInt())
                cd.write(e.nameBytes)
                cd.write(e.cdExtra)
            }
            val cdBytes = cd.toByteArray()
            if (cdStart + cdBytes.size > 0xFFFFFFFFL) throw ZipRebuildException("ZIP64 unsupported (>4 GiB)")
            fos.write(cdBytes)

            val eocd = ByteArrayOutputStream(22)
            writeU32(eocd, SIG_EOCD)
            writeU16(eocd, 0)
            writeU16(eocd, 0)
            writeU16(eocd, entries.size)
            writeU16(eocd, entries.size)
            writeU32(eocd, cdBytes.size)
            writeU32(eocd, cdStart.toInt())
            writeU16(eocd, 0)
            fos.write(eocd.toByteArray())
        }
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
        private const val ALIGN_EXTRA_ID = 0xD935 // "Android ZIP Alignment Extra Field"
    }
}

class ZipRebuildException(message: String) : Exception(message)
