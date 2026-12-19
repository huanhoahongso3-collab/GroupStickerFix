package dhp.tpl.groupstickerfix

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.webkit.MimeTypeMap
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Converts a picked video or GIF [Uri] into an animated GIF byte array ready for upload.
 * Existing GIFs are passed through untouched; videos are sampled with [MediaMetadataRetriever]
 * and encoded into a looping GIF89a with a 256-color quantized palette.
 */
object GifConverter {
    data class GifResult(val bytes: ByteArray, val width: Int, val height: Int)

    fun convertToGif(
        context: Context,
        uri: Uri,
        maxDim: Int = 320,
        fps: Int = 10,
        maxDurationMs: Long = 5000L,
        onProgress: ((String) -> Unit)? = null
    ): GifResult? {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri)?.lowercase() ?: ""
        val ext = MimeTypeMap.getFileExtensionFromUrl(uri.toString()).lowercase()
        if (mime == "image/gif" || ext == "gif") {
            val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            if (bytes.size < 6) return null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            val w = if (opts.outWidth > 0) opts.outWidth else 320
            val h = if (opts.outHeight > 0) opts.outHeight else 320
            return GifResult(bytes, w, h)
        }

        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(100L) ?: 3000L
            val effectiveMs = min(durMs, maxDurationMs)
            val delayMs = (1000 / fps).coerceIn(50, 200)
            val frameCount = (effectiveMs / delayMs).toInt().coerceIn(2, 50)

            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 320
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 320
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val srcW = if (rot == 90 || rot == 270) rawH else rawW
            val srcH = if (rot == 90 || rot == 270) rawW else rawH

            val scale = min(1f, maxDim.toFloat() / max(srcW, srcH).coerceAtLeast(1))
            val outW = ((srcW * scale).roundToInt().coerceAtLeast(16) / 2) * 2
            val outH = ((srcH * scale).roundToInt().coerceAtLeast(16) / 2) * 2

            val out = ByteArrayOutputStream(256 * 1024)
            val encoder = AnimatedGifEncoder(out, outW, outH, delayMs / 10)
            encoder.start()

            for (i in 0 until frameCount) {
                onProgress?.invoke("Converting ${i + 1}/$frameCount...")
                val timeUs = (i * delayMs) * 1000L
                val frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: continue
                val scaled = if (frame.width == outW && frame.height == outH) {
                    frame
                } else {
                    Bitmap.createScaledBitmap(frame, outW, outH, true).also {
                        if (it !== frame) frame.recycle()
                    }
                }
                encoder.addFrame(scaled)
                scaled.recycle()
            }
            encoder.finish()
            GifResult(out.toByteArray(), outW, outH)
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }
    }

    /**
     * Minimal, fast GIF89a encoder using a fixed 6-8-5 (240 colors) + 16-gray uniform palette
     * and standard 8-bit LZW compression. Avoids slow per-frame NeuQuant/median-cut while
     * producing clean, universally playable animated GIFs.
     */
    private class AnimatedGifEncoder(
        private val out: OutputStream,
        private val width: Int,
        private val height: Int,
        private val delayCs: Int
    ) {
        private val palette = ByteArray(256 * 3)
        private var started = false

        init {
            // 6 (R) x 8 (G) x 5 (B) = 240 colors + 16 grays = 256
            var idx = 0
            for (r in 0 until 6) {
                val rv = (r * 255 / 5).toByte()
                for (g in 0 until 8) {
                    val gv = (g * 255 / 7).toByte()
                    for (b in 0 until 5) {
                        palette[idx++] = rv
                        palette[idx++] = gv
                        palette[idx++] = (b * 255 / 4).toByte()
                    }
                }
            }
            for (k in 0 until 16) {
                val v = (k * 255 / 15).toByte()
                palette[idx++] = v
                palette[idx++] = v
                palette[idx++] = v
            }
        }

        fun start() {
            out.write("GIF89a".toByteArray(Charsets.US_ASCII))
            writeShort(width)
            writeShort(height)
            // Global Color Table Flag=1, Color Res=7, Sort=0, Size=7 (2^(7+1)=256)
            out.write(0xF7)
            out.write(0) // Background color index
            out.write(0) // Pixel aspect ratio
            out.write(palette)
            // Netscape 2.0 looping extension (infinite loop = 0)
            out.write(0x21)
            out.write(0xFF)
            out.write(11)
            out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
            out.write(3)
            out.write(1)
            writeShort(0)
            out.write(0)
            started = true
        }

        fun addFrame(bmp: Bitmap) {
            if (!started) start()
            val pixels = IntArray(width * height)
            bmp.getPixels(pixels, 0, width, 0, 0, width, height)
            val indices = ByteArray(pixels.size)
            for (i in pixels.indices) {
                val c = pixels[i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                // Check near-gray first for cleaner grayscale gradients
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                indices[i] = if (maxC - minC <= 12) {
                    val grayIdx = ((r + g + b) / 3 * 15 + 127) / 255
                    (240 + grayIdx.coerceIn(0, 15)).toByte()
                } else {
                    val ri = (r * 5 + 127) / 255
                    val gi = (g * 7 + 127) / 255
                    val bi = (b * 4 + 127) / 255
                    (ri * 40 + gi * 5 + bi).toByte()
                }
            }

            // Graphic Control Extension
            out.write(0x21)
            out.write(0xF9)
            out.write(4)
            out.write(0) // disposal=0, no transparency
            writeShort(delayCs)
            out.write(0)
            out.write(0)

            // Image Descriptor
            out.write(0x2C)
            writeShort(0)
            writeShort(0)
            writeShort(width)
            writeShort(height)
            out.write(0) // No local color table

            // LZW Image Data
            LzwEncoder(indices).encode(out)
        }

        fun finish() {
            if (started) out.write(0x3B) // GIF Trailer
        }

        private fun writeShort(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }
    }

    private class LzwEncoder(private val pixels: ByteArray) {
        private val minCodeSize = 8
        private val clearCode = 1 shl minCodeSize
        private val eofCode = clearCode + 1
        private val maxTableSize = 4096
        private val keys = IntArray(5003)
        private val codes = IntArray(5003)
        private var curBits = 0
        private var curAccum = 0
        private val block = ByteArray(256)
        private var blockPos = 0

        fun encode(out: OutputStream) {
            out.write(minCodeSize)
            var nBits = minCodeSize + 1
            var maxCode = (1 shl nBits) - 1
            var freeEnt = eofCode + 1
            keys.fill(-1)

            writeBits(clearCode, nBits, out)
            var ent = pixels[0].toInt() and 0xFF

            for (i in 1 until pixels.size) {
                val c = pixels[i].toInt() and 0xFF
                val fcode = (c shl 12) + ent
                var h = (c shl 4) xor ent
                if (h >= 5003) h %= 5003
                var found = false
                while (keys[h] != -1) {
                    if (keys[h] == fcode) {
                        ent = codes[h]
                        found = true
                        break
                    }
                    h -= 4099
                    if (h < 0) h += 5003
                }
                if (!found) {
                    writeBits(ent, nBits, out)
                    ent = c
                    if (freeEnt < maxTableSize) {
                        codes[h] = freeEnt++
                        keys[h] = fcode
                        if (freeEnt - 1 > maxCode && nBits < 12) {
                            nBits++
                            maxCode = (1 shl nBits) - 1
                        }
                    } else {
                        writeBits(clearCode, nBits, out)
                        keys.fill(-1)
                        nBits = minCodeSize + 1
                        maxCode = (1 shl nBits) - 1
                        freeEnt = eofCode + 1
                    }
                }
            }
            writeBits(ent, nBits, out)
            writeBits(eofCode, nBits, out)
            flushBits(out)
            out.write(0) // block terminator
        }

        private fun writeBits(code: Int, nBits: Int, out: OutputStream) {
            curAccum = curAccum or (code shl curBits)
            curBits += nBits
            while (curBits >= 8) {
                emitByte((curAccum and 0xFF).toByte(), out)
                curAccum = curAccum ushr 8
                curBits -= 8
            }
        }

        private fun flushBits(out: OutputStream) {
            if (curBits > 0) emitByte((curAccum and 0xFF).toByte(), out)
            if (blockPos > 0) {
                out.write(blockPos)
                out.write(block, 0, blockPos)
                blockPos = 0
            }
        }

        private fun emitByte(b: Byte, out: OutputStream) {
            block[blockPos++] = b
            if (blockPos >= 254) {
                out.write(blockPos)
                out.write(block, 0, blockPos)
                blockPos = 0
            }
        }
    }
}
