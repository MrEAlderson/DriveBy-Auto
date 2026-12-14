package de.marcely.testauto.install

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipInputStream

/**
 * Minimal APK assembly for the generated car apps: read a template APK, rewrite strings in its
 * binary manifest, swap files, and write a zip whose uncompressed entries are 4-byte aligned
 * (required for resources.arsc on targetSdk 30+). Signing is done by [ApkSigner].
 */
object ApkBuilder {

    class Entry(val name: String, val data: ByteArray, val store: Boolean)

    fun readZip(bytes: ByteArray): List<Pair<String, ByteArray>> = ZipInputStream(bytes.inputStream()).use { z ->
        generateSequence { z.nextEntry }.filter { !it.isDirectory }.map { it.name to z.readBytes() }.toList()
    }

    /** Writes a zip (no signature). STORED entries are aligned to 4 bytes via the extra field. */
    fun writeZip(entries: List<Entry>): ByteArray {
        val out = ByteArrayOutputStream()
        val central = ByteArrayOutputStream()
        for (e in entries) {
            val name = e.name.toByteArray(Charsets.UTF_8)
            val crc = CRC32().apply { update(e.data) }.value
            val payload = if (e.store) e.data else deflate(e.data)
            val offset = out.size()
            val extraLen = if (e.store) (4 - (offset + 30 + name.size) % 4) % 4 else 0
            val local = le(30 + name.size + extraLen)
            local.putInt(0x04034b50).putShort(20).putShort(0).putShort(if (e.store) 0 else 8)
                .putShort(0).putShort(0x21) // time / date (1980-01-01)
                .putInt(crc.toInt()).putInt(payload.size).putInt(e.data.size)
                .putShort(name.size.toShort()).putShort(extraLen.toShort()).put(name)
            repeat(extraLen) { local.put(0) }
            out.write(local.array())
            out.write(payload)
            val c = le(46 + name.size)
            c.putInt(0x02014b50).putShort(20).putShort(20).putShort(0).putShort(if (e.store) 0 else 8)
                .putShort(0).putShort(0x21).putInt(crc.toInt()).putInt(payload.size).putInt(e.data.size)
                .putShort(name.size.toShort()).putShort(0).putShort(0).putShort(0).putShort(0).putInt(0)
                .putInt(offset).put(name)
            central.write(c.array())
        }
        val cdOffset = out.size()
        out.write(central.toByteArray())
        val eocd = le(22)
        eocd.putInt(0x06054b50).putShort(0).putShort(0)
            .putShort(entries.size.toShort()).putShort(entries.size.toShort())
            .putInt(central.size()).putInt(cdOffset).putShort(0)
        out.write(eocd.array())
        return out.toByteArray()
    }

    private fun deflate(data: ByteArray): ByteArray {
        val d = Deflater(9, true)
        d.setInput(data)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    /**
     * Replaces whole strings in a binary (AXML) manifest's string pool. Indices stay the same, so
     * every attribute that referenced a string now reads the new value.
     */
    fun rewriteManifestStrings(axml: ByteArray, replace: Map<String, String>): ByteArray {
        val buf = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)
        require(buf.getShort(0).toInt() == 0x0003) { "not a binary XML file" }
        val poolStart = 8
        require(buf.getShort(poolStart).toInt() == 0x0001) { "string pool missing" }
        val headerSize = buf.getShort(poolStart + 2).toInt()
        val chunkSize = buf.getInt(poolStart + 4)
        val count = buf.getInt(poolStart + 8)
        val styleCount = buf.getInt(poolStart + 12)
        val flags = buf.getInt(poolStart + 16)
        val stringsStart = buf.getInt(poolStart + 20)
        require(styleCount == 0) { "styled string pools are not supported" }
        val utf8 = flags and 0x100 != 0

        val strings = (0 until count).map { i ->
            val off = poolStart + stringsStart + buf.getInt(poolStart + headerSize + i * 4)
            if (utf8) readUtf8(axml, off) else readUtf16(buf, off)
        }.map { replace[it] ?: it }

        val data = ByteArrayOutputStream()
        val offsets = IntArray(count)
        strings.forEachIndexed { i, s ->
            offsets[i] = data.size()
            if (utf8) writeUtf8(data, s) else writeUtf16(data, s)
        }
        while (data.size() % 4 != 0) data.write(0)

        val newHeader = 28
        val newStringsStart = newHeader + count * 4
        val pool = le(newStringsStart + data.size())
        pool.putShort(0x0001).putShort(newHeader.toShort()).putInt(newStringsStart + data.size())
            .putInt(count).putInt(0).putInt(flags).putInt(newStringsStart).putInt(0)
        offsets.forEach { pool.putInt(it) }
        pool.put(data.toByteArray())

        val rest = axml.copyOfRange(poolStart + chunkSize, axml.size)
        val total = 8 + pool.capacity() + rest.size
        val out = le(total)
        out.putShort(0x0003).putShort(8).putInt(total).put(pool.array()).put(rest)
        return out.array()
    }

    /** All strings of a binary manifest's string pool (package name, split name, …). */
    fun manifestStrings(axml: ByteArray): List<String> {
        val buf = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)
        val poolStart = 8
        val headerSize = buf.getShort(poolStart + 2).toInt()
        val count = buf.getInt(poolStart + 8)
        val utf8 = buf.getInt(poolStart + 16) and 0x100 != 0
        val stringsStart = buf.getInt(poolStart + 20)
        return (0 until count).map { i ->
            val off = poolStart + stringsStart + buf.getInt(poolStart + headerSize + i * 4)
            if (utf8) readUtf8(axml, off) else readUtf16(buf, off)
        }
    }

    private fun readUtf8(b: ByteArray, start: Int): String {
        var p = start
        fun len(): Int {
            val first = b[p++].toInt() and 0xFF
            return if (first and 0x80 != 0) ((first and 0x7F) shl 8) or (b[p++].toInt() and 0xFF) else first
        }
        len() // UTF-16 length
        val bytes = len()
        return String(b, p, bytes, Charsets.UTF_8)
    }

    private fun readUtf16(buf: ByteBuffer, start: Int): String {
        var p = start
        var n = buf.getShort(p).toInt() and 0xFFFF
        p += 2
        if (n and 0x8000 != 0) {
            n = ((n and 0x7FFF) shl 16) or (buf.getShort(p).toInt() and 0xFFFF)
            p += 2
        }
        val chars = CharArray(n) { buf.getChar(p + it * 2) }
        return String(chars)
    }

    private fun writeUtf8(out: ByteArrayOutputStream, s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        fun len(n: Int) {
            if (n > 0x7F) { out.write(((n shr 8) and 0x7F) or 0x80); out.write(n and 0xFF) } else out.write(n)
        }
        len(s.length)
        len(bytes.size)
        out.write(bytes)
        out.write(0)
    }

    private fun writeUtf16(out: ByteArrayOutputStream, s: String) {
        val n = s.length
        if (n > 0x7FFF) {
            out.write(((n shr 16) and 0xFF)); out.write(((n shr 24) and 0x7F) or 0x80)
            out.write(n and 0xFF); out.write((n shr 8) and 0xFF)
        } else {
            out.write(n and 0xFF); out.write((n shr 8) and 0xFF)
        }
        s.forEach { c -> out.write(c.code and 0xFF); out.write((c.code shr 8) and 0xFF) }
        out.write(0); out.write(0)
    }
}
