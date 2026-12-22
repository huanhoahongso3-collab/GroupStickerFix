package dhp.tpl.groupstickerfix

import android.app.Activity
import android.media.MediaMetadataRetriever
import de.robv.android.xposed.XposedBridge
import java.io.File
import java.io.RandomAccessFile

/**
 * Detects Android Motion Photos / Live Photos (JPEG/HEIC with an embedded MP4 stream)
 * and prompts the user to send either the still photo or the extracted video.
 */
object LivePhotoHelper {

    private val MP4_BRANDS = setOf(
        "mp42", "mp41", "isom", "iso2", "M4V ", "qt  ", "3gp4", "3gp5", "avc1"
    )

    private val XMP_OFFSET_PATTERNS = listOf(
        Regex("""MicroVideoOffset="(\d+)""""),
        Regex("""Item:Mime="video/mp4"[^>]*Item:Length="(\d+)""""),
        Regex("""Item:Length="(\d+)"[^>]*Item:Mime="video/mp4"""")
    )

    fun extractEmbeddedMp4(sourceFile: File, outMp4: File): Boolean {
        val totalLen = sourceFile.length()
        if (totalLen < 8192L) return false
        // Skip if the file itself is already a standalone MP4/QuickTime video
        if (isFtypAt(sourceFile, 0L)) return false

        val mp4Start = findOffsetFromXmp(sourceFile, totalLen)
            ?: scanForFtypBox(sourceFile, totalLen)
            ?: return false

        return try {
            RandomAccessFile(sourceFile, "r").use { raf ->
                raf.seek(mp4Start)
                outMp4.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = raf.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            if (isValidVideo(outMp4)) {
                XposedBridge.log("${Resolver.TAG}: extracted Live Photo MP4 (${outMp4.length()}B from offset $mp4Start)")
                true
            } else {
                outMp4.delete()
                false
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Live Photo extraction failed: $t")
            outMp4.delete()
            false
        }
    }

    fun askPhotoOrVideo(activity: Activity, onPhoto: () -> Unit, onVideo: () -> Unit) {
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            val vi = Strings.isVietnamese(activity)
            M3Ui.showExpressiveDialog(
                ctx = activity,
                title = Strings.pick(vi, "Live Photo Detected", "Phát hiện Live Photo"),
                message = Strings.pick(
                    vi,
                    "This photo contains a Live Photo video. How would you like to send it?",
                    "Ảnh này có chứa video Live Photo. Bạn muốn gửi dưới dạng nào?",
                ),
                positiveText = Strings.pick(vi, "Send as Video", "Gửi dạng Video"),
                onPositive = onVideo,
                negativeText = Strings.pick(vi, "Send as Photo", "Gửi dạng Ảnh"),
                onNegative = onPhoto,
                dark = M3Ui.isDark(activity),
            )
        }
    }

    private fun findOffsetFromXmp(file: File, totalLen: Long): Long? {
        val headSize = minOf(totalLen, 262_144L).toInt()
        val head = ByteArray(headSize)
        RandomAccessFile(file, "r").use { it.readFully(head) }
        val text = String(head, Charsets.ISO_8859_1)
        for (re in XMP_OFFSET_PATTERNS) {
            val tailLen = re.find(text)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: continue
            val start = totalLen - tailLen
            if (start in 512L until (totalLen - 4096L) && isFtypAt(file, start)) {
                return start
            }
        }
        return null
    }

    private fun scanForFtypBox(file: File, totalLen: Long): Long? {
        val bufSize = 65536
        val overlap = 16
        val buf = ByteArray(bufSize + overlap)
        var filePos = 512L
        RandomAccessFile(file, "r").use { raf ->
            while (filePos < totalLen - 32L) {
                raf.seek(filePos)
                val toRead = minOf(buf.size.toLong(), totalLen - filePos).toInt()
                val read = raf.read(buf, 0, toRead)
                if (read < 16) break
                for (i in 4..(read - 12)) {
                    if (buf[i] == 'f'.code.toByte() &&
                        buf[i + 1] == 't'.code.toByte() &&
                        buf[i + 2] == 'y'.code.toByte() &&
                        buf[i + 3] == 'p'.code.toByte()
                    ) {
                        val boxSize = ((buf[i - 4].toInt() and 0xFF) shl 24) or
                            ((buf[i - 3].toInt() and 0xFF) shl 16) or
                            ((buf[i - 2].toInt() and 0xFF) shl 8) or
                            (buf[i - 1].toInt() and 0xFF)
                        if (boxSize in 16..64) {
                            val brand = String(buf, i + 4, 4, Charsets.US_ASCII)
                            if (brand in MP4_BRANDS) {
                                val candidate = filePos + i - 4
                                if (totalLen - candidate >= 4096L) return candidate
                            }
                        }
                    }
                }
                if (read <= overlap) break
                filePos += read - overlap
            }
        }
        return null
    }

    private fun isFtypAt(file: File, offset: Long): Boolean {
        if (offset < 0L || offset + 12L > file.length()) return false
        val hdr = ByteArray(12)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            raf.readFully(hdr)
        }
        return hdr[4] == 'f'.code.toByte() &&
            hdr[5] == 't'.code.toByte() &&
            hdr[6] == 'y'.code.toByte() &&
            hdr[7] == 'p'.code.toByte()
    }

    private fun isValidVideo(file: File): Boolean {
        if (!file.exists() || file.length() < 4096L) return false
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val hasVideo = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            (hasVideo.equals("yes", ignoreCase = true) || hasVideo.equals("true", ignoreCase = true)) && dur > 0L
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { mmr.release() }
        }
    }
}
