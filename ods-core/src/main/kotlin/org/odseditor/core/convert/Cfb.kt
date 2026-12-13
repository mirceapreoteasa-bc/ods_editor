package org.odseditor.core.convert

import org.odseditor.core.OdsFormatException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The OLE "compound file" that old Office files (.xls, .doc) are stored in: a little file
 * system of streams inside one file. Reading finds a stream by name; writing makes a file
 * with the given streams at the top level (version 3, 512-byte sectors).
 */
object Cfb {
    private val MAGIC = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
    private const val FREE = -1
    private const val END = -2
    private const val FATSECT = -3
    private const val NOSTREAM = -1

    fun isCfb(b: ByteArray) = b.size >= 512 && (0 until 8).all { b[it] == MAGIC[it] }

    class Reader(private val b: ByteArray) {
        private val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        private val sectorSize: Int
        private val miniSize: Int
        private val cutoff: Int
        private val fat: IntArray
        private val miniFat: IntArray
        private val entries = ArrayList<Entry>()
        private var miniStream: ByteArray = ByteArray(0)

        class Entry(val name: String, val type: Int, val start: Int, val size: Long)

        init {
            if (!isCfb(b)) throw OdsFormatException("Not an old-style Office file")
            sectorSize = 1 shl (bb.getShort(0x1E).toInt() and 0xFFFF).coerceIn(7, 16)
            miniSize = 1 shl (bb.getShort(0x20).toInt() and 0xFFFF).coerceIn(2, 12)
            cutoff = bb.getInt(0x38)
            val nFat = bb.getInt(0x2C)
            val firstDir = bb.getInt(0x30)
            val firstMiniFat = bb.getInt(0x3C)
            val nMiniFat = bb.getInt(0x40)
            var difat = bb.getInt(0x44)
            val nDifat = bb.getInt(0x48)
            if (nFat < 0 || nFat > 1_000_000) throw OdsFormatException("Damaged Office file (FAT size)")
            val fatSectors = ArrayList<Int>()
            for (i in 0 until 109) { val s = bb.getInt(0x4C + i * 4); if (s >= 0 && fatSectors.size < nFat) fatSectors.add(s) }
            var guard = 0
            while (difat >= 0 && fatSectors.size < nFat && guard++ <= nDifat + 1) {
                val off = offset(difat)
                val per = sectorSize / 4 - 1
                for (i in 0 until per) { val s = bb.getInt(off + i * 4); if (s >= 0 && fatSectors.size < nFat) fatSectors.add(s) }
                difat = bb.getInt(off + per * 4)
            }
            val per = sectorSize / 4
            fat = IntArray(fatSectors.size * per)
            for ((k, s) in fatSectors.withIndex()) {
                val off = offset(s)
                for (i in 0 until per) fat[k * per + i] = bb.getInt(off + i * 4)
            }
            val dir = chain(firstDir, -1)
            val dbb = ByteBuffer.wrap(dir).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until dir.size / 128) {
                val o = i * 128
                val nameLen = (dbb.getShort(o + 64).toInt() and 0xFFFF).coerceIn(0, 64)
                val name = if (nameLen >= 2) String(dir, o, nameLen - 2, Charsets.UTF_16LE) else ""
                val type = dir[o + 66].toInt()
                val start = dbb.getInt(o + 116)
                val size = if (sectorSize == 512) (dbb.getInt(o + 120).toLong() and 0xFFFFFFFFL) else dbb.getLong(o + 120)
                entries.add(Entry(name, type, start, size))
            }
            miniFat = if (nMiniFat > 0 && firstMiniFat >= 0) {
                val raw = chain(firstMiniFat, -1)
                IntArray(raw.size / 4) { ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getInt(it * 4) }
            } else IntArray(0)
            entries.firstOrNull { it.type == 5 }?.let { root -> if (root.start >= 0) miniStream = chain(root.start, root.size) }
        }

        private fun offset(sector: Int): Int {
            val o = (sector.toLong() + 1) * sectorSize
            if (sector < 0 || o + sectorSize > b.size + sectorSize) throw OdsFormatException("Damaged Office file (sector $sector)")
            return o.toInt()
        }

        private fun chain(start: Int, size: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var s = start
            var guard = 0
            val limit = fat.size + 1
            while (s >= 0 && guard++ < limit) {
                val off = offset(s)
                out.write(b, off, minOf(sectorSize, b.size - off).coerceAtLeast(0))
                s = fat.getOrElse(s) { END }
                if (size >= 0 && out.size() >= size) break
            }
            val all = out.toByteArray()
            return if (size in 0..all.size.toLong()) all.copyOf(size.toInt()) else all
        }

        private fun miniChain(start: Int, size: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var s = start
            var guard = 0
            while (s >= 0 && guard++ <= miniFat.size && out.size() < size) {
                val off = s * miniSize
                if (off + miniSize > miniStream.size) break
                out.write(miniStream, off, miniSize)
                s = miniFat.getOrElse(s) { END }
            }
            return out.toByteArray().copyOf(size.toInt().coerceAtMost(out.size()))
        }

        val names: List<String> get() = entries.filter { it.type == 2 }.map { it.name }

        fun stream(name: String): ByteArray? {
            val e = entries.firstOrNull { it.type == 2 && it.name.equals(name, ignoreCase = true) } ?: return null
            if (e.size > 200L * 1024 * 1024) throw OdsFormatException("The file is too large to open on a phone")
            return if (e.size < cutoff) miniChain(e.start, e.size) else chain(e.start, e.size)
        }
    }

    /** A compound file holding [streams] (name -> bytes) at the top level, in that order. */
    fun write(streams: List<Pair<String, ByteArray>>): ByteArray {
        val sec = 512
        val mini = 64
        val cutoff = 4096
        fun sectors(n: Int) = (n + sec - 1) / sec
        fun minis(n: Int) = (n + mini - 1) / mini

        // small streams go into the mini stream
        val miniStarts = IntArray(streams.size) { NOSTREAM }
        var miniCount = 0
        for ((i, s) in streams.withIndex()) if (s.second.size in 1 until cutoff) { miniStarts[i] = miniCount; miniCount += minis(s.second.size) }
        val miniStreamBytes = miniCount * mini
        val miniFatSectors = sectors(miniCount * 4)
        val dirEntries = streams.size + 1
        val dirSectors = sectors(dirEntries * 128)
        val miniStreamSectors = sectors(miniStreamBytes)
        val bigSectors = streams.map { if (it.second.size >= cutoff) sectors(it.second.size) else 0 }
        val dataSectors = dirSectors + miniFatSectors + miniStreamSectors + bigSectors.sum()
        var fatSectors = 1
        while (fatSectors * (sec / 4) < dataSectors + fatSectors) fatSectors++
        if (fatSectors > 109) throw OdsFormatException("The file is too large for this old Office format (over 6 MB)")

        val total = fatSectors + dataSectors
        val fat = IntArray(fatSectors * (sec / 4)) { FREE }
        var next = 0
        for (i in 0 until fatSectors) fat[next++] = FATSECT
        fun run(count: Int): Int {
            if (count == 0) return END
            val start = next
            for (i in 0 until count) { fat[next] = if (i == count - 1) END else next + 1; next++ }
            return start
        }
        val dirStart = run(dirSectors)
        val miniFatStart = run(miniFatSectors)
        val miniStreamStart = run(miniStreamSectors)
        val bigStarts = bigSectors.map { if (it > 0) run(it) else END }

        val out = ByteBuffer.allocate((total + 1) * sec).order(ByteOrder.LITTLE_ENDIAN)
        // header
        out.put(MAGIC)
        out.position(0x18); out.putShort(0x003E); out.putShort(0x0003); out.putShort(0xFFFE.toShort())
        out.putShort(9); out.putShort(6)
        out.position(0x2C); out.putInt(fatSectors); out.putInt(dirStart); out.putInt(0)
        out.putInt(cutoff); out.putInt(if (miniFatSectors > 0) miniFatStart else END); out.putInt(miniFatSectors)
        out.putInt(END); out.putInt(0)
        for (i in 0 until 109) out.putInt(if (i < fatSectors) i else FREE)
        fun at(sector: Int) = (sector + 1) * sec
        // FAT
        for ((i, v) in fat.withIndex()) out.putInt(at(0) + i * 4, v)
        // directory: root, then the streams as a balanced tree of siblings under the root
        fun entry(index: Int, name: String, type: Int, left: Int, right: Int, child: Int, start: Int, size: Int) {
            val o = at(dirStart) + index * 128
            val chars = name.toCharArray()
            for ((k, ch) in chars.withIndex()) out.putShort(o + k * 2, ch.code.toShort())
            out.putShort(o + 64, ((chars.size + 1) * 2).toShort())
            out.put(o + 66, type.toByte())
            out.put(o + 67, 1) // black
            out.putInt(o + 68, left); out.putInt(o + 72, right); out.putInt(o + 76, child)
            out.putInt(o + 116, start); out.putInt(o + 120, size)
        }
        // siblings are ordered by name length, then by upper-case name
        val order = streams.indices.sortedWith(compareBy({ streams[it].first.length }, { streams[it].first.uppercase() }))
        val left = IntArray(streams.size) { NOSTREAM }
        val right = IntArray(streams.size) { NOSTREAM }
        fun build(lo: Int, hi: Int): Int {
            if (lo > hi) return NOSTREAM
            val mid = (lo + hi) / 2
            val i = order[mid]
            left[i] = build(lo, mid - 1).let { if (it == NOSTREAM) NOSTREAM else it + 1 }
            right[i] = build(mid + 1, hi).let { if (it == NOSTREAM) NOSTREAM else it + 1 }
            return i
        }
        val top = build(0, order.size - 1)
        entry(0, "Root Entry", 5, NOSTREAM, NOSTREAM, if (top == NOSTREAM) NOSTREAM else top + 1, if (miniStreamSectors > 0) miniStreamStart else END, miniStreamBytes)
        for ((i, s) in streams.withIndex()) {
            val size = s.second.size
            val start = when { size == 0 -> END; size < cutoff -> miniStarts[i]; else -> bigStarts[i] }
            entry(i + 1, s.first, 2, left[i], right[i], NOSTREAM, start, size)
        }
        for (k in dirEntries until dirSectors * 4) {
            val o = at(dirStart) + k * 128
            out.putInt(o + 68, NOSTREAM); out.putInt(o + 72, NOSTREAM); out.putInt(o + 76, NOSTREAM)
        }
        // mini FAT and mini stream
        if (miniFatSectors > 0) {
            for (k in 0 until miniFatSectors * (sec / 4)) out.putInt(at(miniFatStart) + k * 4, FREE)
            for ((i, s) in streams.withIndex()) {
                if (miniStarts[i] == NOSTREAM) continue
                val n = minis(s.second.size)
                for (k in 0 until n) out.putInt(at(miniFatStart) + (miniStarts[i] + k) * 4, if (k == n - 1) END else miniStarts[i] + k + 1)
                val o = at(miniStreamStart) + miniStarts[i] * mini
                for ((k, v) in s.second.withIndex()) out.put(o + k, v)
            }
        }
        for ((i, s) in streams.withIndex()) {
            if (s.second.size < cutoff) continue
            val o = at(bigStarts[i])
            for ((k, v) in s.second.withIndex()) out.put(o + k, v)
        }
        return out.array()
    }
}

/** Little-endian reading helpers for the binary formats. */
internal class LE(val b: ByteArray) {
    fun u8(o: Int) = b[o].toInt() and 0xFF
    fun u16(o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    fun i16(o: Int) = u16(o).toShort().toInt()
    fun i32(o: Int) = u16(o) or (u16(o + 2) shl 16)
    fun u32(o: Int) = i32(o).toLong() and 0xFFFFFFFFL
    fun f64(o: Int) = java.lang.Double.longBitsToDouble((u32(o)) or (u32(o + 4) shl 32))
    fun has(o: Int, n: Int) = o >= 0 && o + n <= b.size
}

/** Little-endian writing helper. */
internal class LEOut(initial: Int = 4096) {
    private var buf = ByteArray(initial)
    var size = 0; private set
    private fun room(n: Int) { if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n)) }
    fun u8(v: Int) = apply { room(1); buf[size++] = v.toByte() }
    fun u16(v: Int) = apply { room(2); buf[size++] = v.toByte(); buf[size++] = (v shr 8).toByte() }
    fun i32(v: Int) = apply { u16(v and 0xFFFF); u16((v ushr 16) and 0xFFFF) }
    fun f64(v: Double) = apply { val l = java.lang.Double.doubleToRawLongBits(v); i32(l.toInt()); i32((l ushr 32).toInt()) }
    fun bytes(b: ByteArray) = apply { room(b.size); System.arraycopy(b, 0, buf, size, b.size); size += b.size }
    fun zeros(n: Int) = apply { room(n); size += n }
    fun utf16(s: String) = apply { for (ch in s) u16(ch.code) }
    fun putU16At(o: Int, v: Int) { buf[o] = v.toByte(); buf[o + 1] = (v shr 8).toByte() }
    fun putI32At(o: Int, v: Int) { putU16At(o, v and 0xFFFF); putU16At(o + 2, (v ushr 16) and 0xFFFF) }
    fun toByteArray(): ByteArray = buf.copyOf(size)
}
