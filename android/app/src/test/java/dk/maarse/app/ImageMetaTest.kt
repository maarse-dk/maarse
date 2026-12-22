package dk.maarse.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * No picture leaves the phone with hidden data. A camera JPEG carries EXIF with GPS, the phone model and a thumbnail;
 * the tests build such a JPEG (an APP1 Exif segment with a GPS IFD, XMP, a comment and a trailer after the picture) and
 * check that every route a picture takes to Node.sendFile ends without any of it, with the pixels untouched.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class ImageMetaTest {
    private fun u16be(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun u16le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
    private fun u32le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    /** An APP1 Exif segment (little endian): Make, Orientation and a GPS IFD with latitude/longitude, plus a marker text. */
    private fun exifSegment(orientation: Int): ByteArray {
        val t = ByteArrayOutputStream()
        t.write("II".toByteArray()); t.write(u16le(42)); t.write(u32le(8))
        // IFD0 at 8: Make (ascii, offset), Orientation (short), GPS pointer (long)
        val make = "SECRET-PHONE-MODEL\u0000".toByteArray()
        t.write(u16le(3))
        val ifdEnd = 8 + 2 + 3 * 12 + 4
        t.write(u16le(0x010F)); t.write(u16le(2)); t.write(u32le(make.size)); t.write(u32le(ifdEnd))
        t.write(u16le(0x0112)); t.write(u16le(3)); t.write(u32le(1)); t.write(u16le(orientation)); t.write(u16le(0))
        val gpsAt = ifdEnd + make.size
        t.write(u16le(0x8825)); t.write(u16le(4)); t.write(u32le(1)); t.write(u32le(gpsAt))
        t.write(u32le(0))
        t.write(make)
        // GPS IFD: latitude ref, latitude
        t.write(u16le(2))
        t.write(u16le(1)); t.write(u16le(2)); t.write(u32le(2)); t.write(byteArrayOf('N'.code.toByte(), 0, 0, 0))
        t.write(u16le(2)); t.write(u16le(5)); t.write(u32le(3)); t.write(u32le(gpsAt + 2 + 24 + 4))
        t.write(u32le(0))
        for (v in intArrayOf(55, 1, 40, 1, 12, 1)) t.write(u32le(v))
        val body = "Exif\u0000\u0000".toByteArray() + t.toByteArray()
        return byteArrayOf(0xFF.toByte(), 0xE1.toByte()) + u16be(body.size + 2) + body
    }

    private fun segment(marker: Int, payload: ByteArray) = byteArrayOf(0xFF.toByte(), marker.toByte()) + u16be(payload.size + 2) + payload

    /** A JPEG from the encoder with the camera's hidden data put in after the start marker, and a trailer after the end. */
    private fun cameraJpeg(w: Int = 40, h: Int = 20, orientation: Int = 1): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (x in 0 until w) for (y in 0 until h) bmp.setPixel(x, y, if (x < w / 2) Color.RED else Color.BLUE)
        val o = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 90, o)
        val j = o.toByteArray()
        return j.copyOfRange(0, 2) + exifSegment(orientation) +
            segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta>SECRET-XMP</x:xmpmeta>".toByteArray()) +
            segment(0xFE, "SECRET-COMMENT".toByteArray()) + j.copyOfRange(2, j.size) + "SECRET-TRAILER-VIDEO".toByteArray()
    }

    private fun hidden(d: ByteArray) = listOf("Exif", "SECRET", "xmpmeta", "GPS").any { String(d, Charsets.ISO_8859_1).contains(it) }

    @Test fun theTestPictureReallyCarriesTheSecrets() {
        val j = cameraJpeg()
        assertTrue(hidden(j))
        assertTrue(String(j, Charsets.ISO_8859_1).contains("SECRET-PHONE-MODEL"))
        assertEquals(1, ImageMeta.orientation(j))
        assertEquals(6, ImageMeta.orientation(cameraJpeg(orientation = 6)))
    }

    @Test fun jpegStripRemovesExifXmpCommentAndTrailerAndKeepsThePixels() {
        val j = cameraJpeg()
        val s = ImageMeta.strip(j)!!
        assertFalse(hidden(s))
        assertFalse(String(s, Charsets.ISO_8859_1).contains("SECRET-TRAILER"))
        assertTrue(s.size < j.size)
        val a = BitmapFactory.decodeByteArray(j, 0, j.size)
        val b = BitmapFactory.decodeByteArray(s, 0, s.size)
        assertNotNull(b)
        assertEquals(a.width, b.width); assertEquals(a.height, b.height)
        for (x in 0 until a.width step 5) for (y in 0 until a.height step 5) assertEquals(a.getPixel(x, y), b.getPixel(x, y))
    }

    @Test fun cleanKeepsAnUprightPhotoLosslessAndWithoutMetadata() {
        val j = cameraJpeg()
        val (d, mime) = Images.clean(j, "image/jpeg")!!
        assertEquals("image/jpeg", mime)
        assertFalse(hidden(d))
        assertArrayEquals(ImageMeta.strip(j), d)
    }

    @Test fun cleanTurnsARotatedPhotoUprightAndDropsTheTag() {
        val j = cameraJpeg(w = 40, h = 20, orientation = 6)   // stored 40x20, shown 20x40
        val (d, mime) = Images.clean(j, "image/jpeg")!!
        assertEquals("image/jpeg", mime)
        assertFalse(hidden(d))
        assertEquals(1, ImageMeta.orientation(d))
        val b = BitmapFactory.decodeByteArray(d, 0, d.size)
        assertEquals(20, b.width); assertEquals(40, b.height)
    }

    @Test fun pngTextAndExifChunksAreRemoved() {
        fun chunk(type: String, data: ByteArray): ByteArray {
            val crc = java.util.zip.CRC32().apply { update(type.toByteArray()); update(data) }.value.toInt()
            return byteArrayOf((data.size shr 24).toByte(), (data.size shr 16).toByte(), (data.size shr 8).toByte(), data.size.toByte()) +
                type.toByteArray() + data + byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte())
        }
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val o = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.PNG, 100, o)
        val png = o.toByteArray()
        val iend = png.size - 12
        val dirty = png.copyOfRange(0, iend) + chunk("eXIf", "SECRET-GPS".toByteArray()) + chunk("tEXt", "Comment\u0000SECRET".toByteArray()) + png.copyOfRange(iend, png.size)
        assertTrue(hidden(dirty))
        val (d, mime) = Images.clean(dirty, "image/png")!!
        assertEquals("image/png", mime)
        assertFalse(hidden(d))
        assertNotNull(BitmapFactory.decodeByteArray(d, 0, d.size))
    }

    @Test fun webpExifAndXmpChunksAreRemovedAndTheSizeStaysRight() {
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val o = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, o)
        val w = o.toByteArray()
        fun chunk(tag: String, data: ByteArray) = tag.toByteArray() + u32le(data.size) + data + (if (data.size % 2 == 1) byteArrayOf(0) else byteArrayOf())
        val body = w.copyOfRange(12, w.size) + chunk("EXIF", "SECRET-GPS".toByteArray()) + chunk("XMP ", "SECRET-XMP!".toByteArray())
        val dirty = "RIFF".toByteArray() + u32le(4 + body.size) + "WEBP".toByteArray() + body
        assertTrue(hidden(dirty))
        val d = ImageMeta.strip(dirty)!!
        assertFalse(hidden(d))
        assertEquals(d.size - 8, (d[4].toInt() and 0xff) or ((d[5].toInt() and 0xff) shl 8) or ((d[6].toInt() and 0xff) shl 16) or ((d[7].toInt() and 0xff) shl 24))
        assertNotNull(BitmapFactory.decodeByteArray(d, 0, d.size))
    }

    @Test fun shrinkAndTheLoraVersionsNeverCarryTheHiddenData() {
        val (clean, _) = Images.clean(cameraJpeg(w = 200, h = 150), "image/jpeg")!!
        for (out in listOfNotNull(Images.shrink(clean, 8192), Images.grey(clean), Images.dots(clean))) assertFalse(hidden(out))
    }

    @Test fun anUnreadablePictureIsNotSent() {
        assertEquals(null, Images.clean(ByteArray(64) { 7 }, "image/jpeg"))
    }
}
