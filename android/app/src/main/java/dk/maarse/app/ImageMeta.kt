package dk.maarse.app

import java.io.ByteArrayOutputStream

/**
 * Removes hidden data (such as EXIF with GPS position and phone model) from JPEG, PNG and WebP pictures without
 * touching the pixels; a GIF is copied unchanged and other formats give null. Pure Kotlin so it runs in JVM tests.
 * Pictures from a camera nearly always carry the place where they were taken: nothing leaves the phone with it.
 */
object ImageMeta {
    /** The picture formats told apart. */
    enum class Kind { JPEG, PNG, WEBP, GIF, OTHER }

    /** The format of a picture, from its first bytes. */
    fun kind(d: ByteArray): Kind = when {
        d.size >= 3 && d[0] == 0xFF.toByte() && d[1] == 0xD8.toByte() && d[2] == 0xFF.toByte() -> Kind.JPEG
        d.size >= 8 && d[0] == 0x89.toByte() && d[1] == 'P'.code.toByte() && d[2] == 'N'.code.toByte() && d[3] == 'G'.code.toByte() -> Kind.PNG
        d.size >= 12 && String(d, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(d, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> Kind.WEBP
        d.size >= 6 && String(d, 0, 3, Charsets.ISO_8859_1) == "GIF" -> Kind.GIF
        else -> Kind.OTHER
    }

    /**
     * The picture as a copy without hidden data (JPEG, PNG and WebP); a GIF is copied unchanged. Null for other
     * formats (HEIC and others: re-encode those) and for a file that cannot be parsed.
     */
    fun strip(d: ByteArray): ByteArray? = when (kind(d)) {
        Kind.JPEG -> stripJpeg(d)
        Kind.PNG -> stripPng(d)
        Kind.WEBP -> stripWebp(d)
        Kind.GIF -> d.copyOf()
        Kind.OTHER -> null
    }

    /** The big-endian 16-bit value at [p]. */
    private fun u16(d: ByteArray, p: Int) = ((d[p].toInt() and 0xff) shl 8) or (d[p + 1].toInt() and 0xff)

    /** A JPEG without EXIF, XMP, IPTC, comments and whatever follows its end. */
    private fun stripJpeg(d: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(d.size)
        out.write(0xFF); out.write(0xD8)
        var p = 2
        while (p + 1 < d.size) {
            if (d[p] != 0xFF.toByte()) return null
            val m = d[p + 1].toInt() and 0xff
            if (m == 0xFF) { p++; continue }
            if (m == 0xD9) { out.write(0xFF); out.write(0xD9); return out.toByteArray() }
            if (m == 0x01 || m in 0xD0..0xD8) { out.write(0xFF); out.write(m); p += 2; continue }
            if (p + 3 >= d.size) return null
            val len = u16(d, p + 2)
            val end = p + 2 + len
            if (len < 2 || end > d.size) return null
            val keep = when (m) {
                0xE0 -> true // JFIF
                0xE2 -> isIcc(d, p + 4, end) // colour profile yes, multi-picture index and FlashPix no
                0xEE -> true // Adobe colour transform
                in 0xE1..0xEF -> false // EXIF/XMP, other metadata, IPTC
                0xFE -> false // comment
                else -> true // tables, frame, scan
            }
            if (keep) out.write(d, p, end - p)
            p = end
            if (m == 0xDA) {
                // Entropy-coded data up to the next real marker; whatever follows the end of the picture is dropped.
                val s = p
                while (p + 1 < d.size) {
                    if (d[p] == 0xFF.toByte()) {
                        val n = d[p + 1].toInt() and 0xff
                        if (n != 0 && n !in 0xD0..0xD7 && n != 0xFF) break
                        if (n == 0xFF) { p++; continue }
                        p += 2; continue
                    }
                    p++
                }
                out.write(d, s, p - s)
            }
        }
        return null
    }

    /** True when the segment holds a colour profile. */
    private fun isIcc(d: ByteArray, from: Int, end: Int): Boolean =
        end - from >= 11 && String(d, from, 11, Charsets.ISO_8859_1) == "ICC_PROFILE"

    /** A PNG without its EXIF, text and time chunks. */
    private fun stripPng(d: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(d.size)
        out.write(d, 0, 8)
        var p = 8
        while (p + 12 <= d.size) {
            val len = ((d[p].toInt() and 0xff) shl 24) or ((d[p + 1].toInt() and 0xff) shl 16) or ((d[p + 2].toInt() and 0xff) shl 8) or (d[p + 3].toInt() and 0xff)
            val type = String(d, p + 4, 4, Charsets.ISO_8859_1)
            val end = p + 12 + len
            if (len < 0 || end > d.size) return null
            if (type !in setOf("eXIf", "tEXt", "zTXt", "iTXt", "tIME")) out.write(d, p, end - p)
            p = end
            if (type == "IEND") return out.toByteArray()
        }
        return null
    }

    /** A WebP without its EXIF and XMP chunks, with the flags cleared and the size corrected. */
    private fun stripWebp(d: ByteArray): ByteArray? {
        val body = ByteArrayOutputStream(d.size)
        var p = 12
        while (p + 8 <= d.size) {
            val tag = String(d, p, 4, Charsets.ISO_8859_1)
            val len = (d[p + 4].toInt() and 0xff) or ((d[p + 5].toInt() and 0xff) shl 8) or ((d[p + 6].toInt() and 0xff) shl 16) or ((d[p + 7].toInt() and 0xff) shl 24)
            val end = p + 8 + len + (len and 1)
            if (len < 0 || p + 8 + len > d.size) return null
            val padded = d.copyOfRange(p, minOf(end, d.size))
            when (tag) {
                "EXIF", "XMP " -> {}
                "VP8X" -> { padded[8] = (padded[8].toInt() and 0x0C.inv()).toByte(); body.write(padded) } // clear the EXIF and XMP flags
                else -> body.write(padded)
            }
            p = end
        }
        val b = body.toByteArray()
        val out = ByteArray(12 + b.size)
        "RIFF".toByteArray().copyInto(out, 0)
        val size = 4 + b.size
        for (i in 0..3) out[4 + i] = (size shr (8 * i)).toByte()
        "WEBP".toByteArray().copyInto(out, 8)
        b.copyInto(out, 12)
        return out
    }

    /** EXIF orientation of a JPEG (1 = upright), 1 when there is none. */
    fun orientation(d: ByteArray): Int {
        if (kind(d) != Kind.JPEG) return 1
        var p = 2
        while (p + 4 < d.size && d[p] == 0xFF.toByte()) {
            val m = d[p + 1].toInt() and 0xff
            if (m == 0xDA || m == 0xD9) return 1
            val len = u16(d, p + 2)
            if (m == 0xE1 && p + 10 < d.size && String(d, p + 4, 4, Charsets.ISO_8859_1) == "Exif") return tiffOrientation(d, p + 10, minOf(d.size, p + 2 + len))
            p += 2 + len
        }
        return 1
    }

    /** The orientation entry of the TIFF block inside EXIF, 1 when there is none. */
    private fun tiffOrientation(d: ByteArray, t: Int, end: Int): Int {
        if (t + 8 > end) return 1
        val le = d[t] == 'I'.code.toByte()
        /** A 16-bit value in the block's byte order. */
        fun r16(p: Int) = if (le) (d[p].toInt() and 0xff) or ((d[p + 1].toInt() and 0xff) shl 8) else u16(d, p)
        /** A 32-bit value in the block's byte order. */
        fun r32(p: Int) = if (le) r16(p) or (r16(p + 2) shl 16) else (r16(p) shl 16) or r16(p + 2)
        val ifd = t + r32(t + 4)
        if (ifd < t || ifd + 2 > end) return 1
        val n = r16(ifd)
        for (i in 0 until n) {
            val e = ifd + 2 + 12 * i
            if (e + 12 > end) return 1
            if (r16(e) == 0x0112) return r16(e + 8).takeIf { it in 1..8 } ?: 1
        }
        return 1
    }
}
