package dhp.tpl.groupstickerfix

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Parcel
import android.os.Parcelable
import de.robv.android.xposed.XposedBridge
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.lang.reflect.Modifier
import java.util.Collections

/**
 * Streaming MP4 box parsing/clamping (clampPartialMp4), .v3.exo video assembly, and duration/DASH helpers.
 */
internal data class Mp4Box(val type: String, val pos: Long, val hdrLen: Long, val size: Long) {
    val dataPos: Long get() = pos + hdrLen
    val endPos: Long get() = pos + size
}

internal fun MessengerAntiRecall.writeU32Be(b: ByteArray, off: Int, v: Long) {
    b[off] = ((v ushr 24) and 0xFF).toByte()
    b[off + 1] = ((v ushr 16) and 0xFF).toByte()
    b[off + 2] = ((v ushr 8) and 0xFF).toByte()
    b[off + 3] = (v and 0xFF).toByte()
}

internal fun MessengerAntiRecall.writeU64Be(b: ByteArray, off: Int, v: Long) {
    for (i in 0 until 8) {
        b[off + i] = ((v ushr ((7 - i) * 8)) and 0xFF).toByte()
    }
}

internal fun MessengerAntiRecall.parseMp4BoxesInArray(b: ByteArray, start: Int, end: Int): List<Mp4Box> {
    val out = ArrayList<Mp4Box>()
    var p = start
    while (p + 8 <= end) {
        var sz = readU32Be(b, p)
        var hLen = 8L
        if (sz == 1L) {
            if (p + 16 > end) break
            sz = readU64Be(b, p + 8)
            hLen = 16L
        } else if (sz == 0L) {
            sz = (end - p).toLong()
        }
        if (sz < hLen || p.toLong() + sz > end.toLong()) break
        val typ = String(b, p + 4, 4, Charsets.ISO_8859_1)
        out.add(Mp4Box(typ, p.toLong(), hLen, sz))
        p += sz.toInt()
    }
    return out
}

internal fun MessengerAntiRecall.findMp4TopBoxes(file: File): List<Mp4Box> {
    return runCatching {
        val fileLen = file.length()
        if (fileLen < 16L) return emptyList()
        val out = ArrayList<Mp4Box>()
        val hdr = ByteArray(16)
        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            while (pos + 8L <= fileLen && out.size < 64) {
                raf.seek(pos)
                if (raf.read(hdr, 0, 8) < 8) break
                var sz = readU32Be(hdr, 0)
                val typ = String(hdr, 4, 4, Charsets.ISO_8859_1)
                var hLen = 8L
                if (sz == 1L) {
                    if (pos + 16L > fileLen || raf.read(hdr, 8, 8) < 8) break
                    sz = readU64Be(hdr, 8)
                    hLen = 16L
                }
                if (sz == 0L) {
                    out.add(Mp4Box(typ, pos, hLen, -1L))
                    break
                }
                if (sz < hLen) break
                out.add(Mp4Box(typ, pos, hLen, sz))
                if (pos > Long.MAX_VALUE - sz) break
                pos += sz
            }
        }
        out
    }.getOrDefault(emptyList())
}

internal fun MessengerAntiRecall.parseMp4ExpectedEnd(file: File): Long? {
    val boxes = findMp4TopBoxes(file)
    val mdat = boxes.firstOrNull { it.type == "mdat" } ?: return null
    return if (mdat.size > 0L) mdat.pos + mdat.size else null
}

internal fun MessengerAntiRecall.buildFullBox(type: String, verFlags: ByteArray, payload: ByteArray): ByteArray {
    val total = 8 + 4 + payload.size
    val out = ByteArray(total)
    writeU32Be(out, 0, total.toLong())
    val tb = type.toByteArray(Charsets.ISO_8859_1)
    System.arraycopy(tb, 0, out, 4, 4)
    System.arraycopy(verFlags, 0, out, 8, 4)
    System.arraycopy(payload, 0, out, 12, payload.size)
    return out
}

internal fun MessengerAntiRecall.clampPartialMp4(rawFile: File, playFile: File): Boolean {
    val fileLen = rawFile.length()
    if (fileLen < 128_000L) return false
    val top = findMp4TopBoxes(rawFile)
    val moovBox = top.firstOrNull { it.type == "moov" } ?: return false
    val mdatBox = top.firstOrNull { it.type == "mdat" } ?: return false
    if (moovBox.size !in 32L..(4L * 1024L * 1024L)) return false
    if (moovBox.endPos > mdatBox.pos || moovBox.endPos > fileLen) return false
    if (mdatBox.size <= 0L || mdatBox.pos + mdatBox.size <= fileLen) return false
    if (top.any { it.type == "moof" }) return false

    val moov = ByteArray(moovBox.size.toInt())
    val readOk = runCatching {
        RandomAccessFile(rawFile, "r").use { raf ->
            raf.seek(moovBox.pos)
            raf.readFully(moov)
        }
        true
    }.getOrDefault(false)
    if (!readOk) return false

    val moovKids = parseMp4BoxesInArray(moov, moovBox.hdrLen.toInt(), moov.size)
    if (moovKids.any { it.type == "mvex" }) return false
    val mvhd = moovKids.firstOrNull { it.type == "mvhd" } ?: return false
    val mvhdDp = mvhd.dataPos.toInt()
    val mvhdVer = moov[mvhdDp].toInt() and 0xFF
    val mvhdTs = if (mvhdVer == 0) readU32Be(moov, mvhdDp + 12) else if (mvhdVer == 1) readU32Be(moov, mvhdDp + 20) else return false
    if (mvhdTs <= 0L) return false

    val trackDursMvhd = ArrayList<Long>()
    var hasVideoTrack = false
    for (trak in moovKids) {
        if (trak.type != "trak") continue
        val tKids = parseMp4BoxesInArray(moov, trak.dataPos.toInt(), trak.endPos.toInt())
        val tkhd = tKids.firstOrNull { it.type == "tkhd" } ?: return false
        val mdia = tKids.firstOrNull { it.type == "mdia" } ?: return false
        val mKids = parseMp4BoxesInArray(moov, mdia.dataPos.toInt(), mdia.endPos.toInt())
        val mdhd = mKids.firstOrNull { it.type == "mdhd" } ?: return false
        val hdlr = mKids.firstOrNull { it.type == "hdlr" } ?: return false
        val hType = String(moov, hdlr.dataPos.toInt() + 8, 4, Charsets.ISO_8859_1)
        if (hType != "vide" && hType != "soun") continue
        if (hType == "vide") hasVideoTrack = true
        val minf = mKids.firstOrNull { it.type == "minf" } ?: return false
        val stbl = parseMp4BoxesInArray(moov, minf.dataPos.toInt(), minf.endPos.toInt())
            .firstOrNull { it.type == "stbl" } ?: return false
        val sKids = parseMp4BoxesInArray(moov, stbl.dataPos.toInt(), stbl.endPos.toInt())
        val sttsBox = sKids.firstOrNull { it.type == "stts" } ?: return false
        val stscBox = sKids.firstOrNull { it.type == "stsc" } ?: return false
        val stszBox = sKids.firstOrNull { it.type == "stsz" } ?: return false
        val stcoBox = sKids.firstOrNull { it.type == "stco" }
        val co64Box = sKids.firstOrNull { it.type == "co64" }
        if (stcoBox == null && co64Box == null) return false

        val mdhdDp = mdhd.dataPos.toInt()
        val mdhdVer = moov[mdhdDp].toInt() and 0xFF
        val mdhdTs = if (mdhdVer == 0) readU32Be(moov, mdhdDp + 12) else if (mdhdVer == 1) readU32Be(moov, mdhdDp + 20) else return false
        if (mdhdTs <= 0L) return false

        // Parse stsc
        val stscDp = stscBox.dataPos.toInt()
        val stscCnt = readU32Be(moov, stscDp + 4).toInt()
        if (stscCnt <= 0) return false
        val stscFirst = IntArray(stscCnt)
        val stscSpc = IntArray(stscCnt)
        val stscDesc = IntArray(stscCnt)
        for (i in 0 until stscCnt) {
            val base = stscDp + 8 + i * 12
            stscFirst[i] = readU32Be(moov, base).toInt()
            stscSpc[i] = readU32Be(moov, base + 4).toInt()
            stscDesc[i] = readU32Be(moov, base + 8).toInt()
        }

        // Parse stsz
        val stszDp = stszBox.dataPos.toInt()
        val defaultSz = readU32Be(moov, stszDp + 4).toInt()
        val totalSamples = readU32Be(moov, stszDp + 8).toInt()
        if (totalSamples <= 0) return false
        val sampleSizes = if (defaultSz == 0) {
            IntArray(totalSamples) { i -> readU32Be(moov, stszDp + 12 + i * 4).toInt() }
        } else null

        // Parse stco / co64
        val isCo64 = co64Box != null
        val coBox = co64Box ?: stcoBox!!
        val coDp = coBox.dataPos.toInt()
        val totalChunks = readU32Be(moov, coDp + 4).toInt()
        if (totalChunks <= 0) return false
        val chunkOffs = LongArray(totalChunks) { i ->
            if (isCo64) readU64Be(moov, coDp + 8 + i * 8) else readU32Be(moov, coDp + 8 + i * 4)
        }

        // Walk chunks & samples to find last complete sample <= fileLen
        var sIdx = 0
        var keepSamples = 0
        var keepChunks = 0
        var lastChunkOk = 0
        var lastChunkSpc = 0
        var lastChunkDesc = 1
        var runIdx = 0
        for (cIdx in 0 until totalChunks) {
            val c1 = cIdx + 1
            while (runIdx + 1 < stscCnt && stscFirst[runIdx + 1] <= c1) runIdx++
            val spc = stscSpc[runIdx]
            val desc = stscDesc[runIdx]
            var off = chunkOffs[cIdx]
            if (off >= fileLen) break
            var okInChunk = 0
            for (j in 0 until spc) {
                if (sIdx >= totalSamples) break
                val sz = (sampleSizes?.get(sIdx) ?: defaultSz).toLong()
                off += sz
                if (off <= fileLen) {
                    okInChunk++
                    sIdx++
                } else {
                    break
                }
            }
            if (okInChunk > 0) {
                keepSamples = sIdx
                keepChunks = cIdx + 1
                lastChunkOk = okInChunk
                lastChunkSpc = spc
                lastChunkDesc = desc
            }
            if (okInChunk < spc) break
        }
        if (keepSamples <= 0 || keepChunks <= 0) return false

        // Rebuild stts + compute new track duration
        val sttsDp = sttsBox.dataPos.toInt()
        val sttsCnt = readU32Be(moov, sttsDp + 4).toInt()
        val sttsOut = ArrayList<Pair<Long, Long>>()
        var remS = keepSamples.toLong()
        var newDurMdhd = 0L
        for (i in 0 until sttsCnt) {
            if (remS <= 0L) break
            val cnt = readU32Be(moov, sttsDp + 8 + i * 8)
            val delta = readU32Be(moov, sttsDp + 12 + i * 8)
            val take = minOf(remS, cnt)
            if (take > 0L) {
                sttsOut.add(take to delta)
                newDurMdhd += take * delta
                remS -= take
            }
        }
        val newDurMvhd = (newDurMdhd * mvhdTs) / mdhdTs
        trackDursMvhd.add(newDurMvhd)

        // Rebuild stsc
        val stscOut = ArrayList<Triple<Int, Int, Int>>()
        for (i in 0 until stscCnt) {
            if (stscFirst[i] > keepChunks) break
            stscOut.add(Triple(stscFirst[i], stscSpc[i], stscDesc[i]))
        }
        if (lastChunkOk < lastChunkSpc && stscOut.isNotEmpty()) {
            val last = stscOut.last()
            if (last.first == keepChunks) {
                stscOut[stscOut.size - 1] = Triple(keepChunks, lastChunkOk, lastChunkDesc)
            } else {
                stscOut.add(Triple(keepChunks, lastChunkOk, lastChunkDesc))
            }
        }

        // Rebuild stbl child boxes keeping total stbl size identical via trailing free pad
        val newStbl = ByteArrayOutputStream(stbl.size.toInt())
        for (sb in sKids) {
            val dp = sb.dataPos.toInt()
            when (sb.type) {
                "stts" -> {
                    val pl = ByteArray(4 + sttsOut.size * 8)
                    writeU32Be(pl, 0, sttsOut.size.toLong())
                    for (i in sttsOut.indices) {
                        writeU32Be(pl, 4 + i * 8, sttsOut[i].first)
                        writeU32Be(pl, 8 + i * 8, sttsOut[i].second)
                    }
                    newStbl.write(buildFullBox("stts", moov.copyOfRange(dp, dp + 4), pl))
                }
                "ctts" -> {
                    val cttsCnt = readU32Be(moov, dp + 4).toInt()
                    val kept = ArrayList<Pair<Long, Long>>()
                    var remC = keepSamples.toLong()
                    for (i in 0 until cttsCnt) {
                        if (remC <= 0L) break
                        val cnt = readU32Be(moov, dp + 8 + i * 8)
                        val cOff = readU32Be(moov, dp + 12 + i * 8)
                        val take = minOf(remC, cnt)
                        if (take > 0L) {
                            kept.add(take to cOff)
                            remC -= take
                        }
                    }
                    val pl = ByteArray(4 + kept.size * 8)
                    writeU32Be(pl, 0, kept.size.toLong())
                    for (i in kept.indices) {
                        writeU32Be(pl, 4 + i * 8, kept[i].first)
                        writeU32Be(pl, 8 + i * 8, kept[i].second)
                    }
                    newStbl.write(buildFullBox("ctts", moov.copyOfRange(dp, dp + 4), pl))
                }
                "stsc" -> {
                    val pl = ByteArray(4 + stscOut.size * 12)
                    writeU32Be(pl, 0, stscOut.size.toLong())
                    for (i in stscOut.indices) {
                        writeU32Be(pl, 4 + i * 12, stscOut[i].first.toLong())
                        writeU32Be(pl, 8 + i * 12, stscOut[i].second.toLong())
                        writeU32Be(pl, 12 + i * 12, stscOut[i].third.toLong())
                    }
                    newStbl.write(buildFullBox("stsc", moov.copyOfRange(dp, dp + 4), pl))
                }
                "stsz" -> {
                    val pl = if (defaultSz == 0) ByteArray(8 + keepSamples * 4) else ByteArray(8)
                    writeU32Be(pl, 0, defaultSz.toLong())
                    writeU32Be(pl, 4, keepSamples.toLong())
                    if (defaultSz == 0 && sampleSizes != null) {
                        for (i in 0 until keepSamples) {
                            writeU32Be(pl, 8 + i * 4, sampleSizes[i].toLong())
                        }
                    }
                    newStbl.write(buildFullBox("stsz", moov.copyOfRange(dp, dp + 4), pl))
                }
                "stco" -> {
                    val pl = ByteArray(4 + keepChunks * 4)
                    writeU32Be(pl, 0, keepChunks.toLong())
                    for (i in 0 until keepChunks) {
                        writeU32Be(pl, 4 + i * 4, chunkOffs[i])
                    }
                    newStbl.write(buildFullBox("stco", moov.copyOfRange(dp, dp + 4), pl))
                }
                "co64" -> {
                    val pl = ByteArray(4 + keepChunks * 8)
                    writeU32Be(pl, 0, keepChunks.toLong())
                    for (i in 0 until keepChunks) {
                        writeU64Be(pl, 4 + i * 8, chunkOffs[i])
                    }
                    newStbl.write(buildFullBox("co64", moov.copyOfRange(dp, dp + 4), pl))
                }
                "stss" -> {
                    val stssCnt = readU32Be(moov, dp + 4).toInt()
                    val kept = ArrayList<Long>()
                    for (i in 0 until stssCnt) {
                        val kf = readU32Be(moov, dp + 8 + i * 4)
                        if (kf <= keepSamples.toLong()) kept.add(kf) else break
                    }
                    if (kept.isNotEmpty()) {
                        val pl = ByteArray(4 + kept.size * 4)
                        writeU32Be(pl, 0, kept.size.toLong())
                        for (i in kept.indices) writeU32Be(pl, 4 + i * 4, kept[i])
                        newStbl.write(buildFullBox("stss", moov.copyOfRange(dp, dp + 4), pl))
                    }
                }
                else -> {
                    newStbl.write(moov, sb.pos.toInt(), sb.size.toInt())
                }
            }
        }
        val origPayloadLen = (stbl.size - stbl.hdrLen).toInt()
        val built = newStbl.toByteArray()
        val pad = origPayloadLen - built.size
        if (pad < 0 || pad in 1..7) return false
        System.arraycopy(built, 0, moov, stbl.dataPos.toInt(), built.size)
        if (pad >= 8) {
            val padPos = stbl.dataPos.toInt() + built.size
            writeU32Be(moov, padPos, pad.toLong())
            moov[padPos + 4] = 'f'.code.toByte()
            moov[padPos + 5] = 'r'.code.toByte()
            moov[padPos + 6] = 'e'.code.toByte()
            moov[padPos + 7] = 'e'.code.toByte()
            java.util.Arrays.fill(moov, padPos + 8, padPos + pad, 0.toByte())
        }

        // Patch mdhd, tkhd, and optional elst durations
        if (mdhdVer == 0) writeU32Be(moov, mdhdDp + 16, newDurMdhd) else writeU64Be(moov, mdhdDp + 24, newDurMdhd)
        val tkhdDp = tkhd.dataPos.toInt()
        val tkhdVer = moov[tkhdDp].toInt() and 0xFF
        if (tkhdVer == 0) writeU32Be(moov, tkhdDp + 20, newDurMvhd) else if (tkhdVer == 1) writeU64Be(moov, tkhdDp + 28, newDurMvhd)
        tKids.firstOrNull { it.type == "edts" }?.let { edts ->
            parseMp4BoxesInArray(moov, edts.dataPos.toInt(), edts.endPos.toInt())
                .firstOrNull { it.type == "elst" }?.let { elst ->
                    val eDp = elst.dataPos.toInt()
                    val eVer = moov[eDp].toInt() and 0xFF
                    val eCnt = readU32Be(moov, eDp + 4).toInt()
                    var remE = newDurMvhd
                    for (i in 0 until eCnt) {
                        if (eVer == 0) {
                            val ep = eDp + 8 + i * 12
                            val sd = readU32Be(moov, ep)
                            val mt = readU32Be(moov, ep + 4).toInt()
                            if (mt >= 0) {
                                val clamped = minOf(sd, remE)
                                writeU32Be(moov, ep, clamped)
                                remE -= clamped
                            }
                        } else if (eVer == 1) {
                            val ep = eDp + 8 + i * 20
                            val sd = readU64Be(moov, ep)
                            val mt = readU64Be(moov, ep + 8)
                            if (mt >= 0L) {
                                val clamped = minOf(sd, remE)
                                writeU64Be(moov, ep, clamped)
                                remE -= clamped
                            }
                        }
                    }
                }
        }
    }
    if (!hasVideoTrack || trackDursMvhd.isEmpty()) return false
    val clampedMvhdDur = trackDursMvhd.minOrNull() ?: return false
    if (clampedMvhdDur <= 0L) return false
    if (mvhdVer == 0) writeU32Be(moov, mvhdDp + 16, clampedMvhdDur) else writeU64Be(moov, mvhdDp + 24, clampedMvhdDur)

    val tmp = File(playFile.parentFile, "${playFile.name}.tmp-${Thread.currentThread().id}")
    return runCatching {
        val buf = ByteArray(64 * 1024)
        rawFile.inputStream().use { ins ->
            tmp.outputStream().use { outs ->
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    outs.write(buf, 0, n)
                }
            }
        }
        RandomAccessFile(tmp, "rw").use { raf ->
            raf.seek(moovBox.pos)
            raf.write(moov)
            val newMdatSz = fileLen - mdatBox.pos
            val mHdr = ByteArray(if (mdatBox.hdrLen == 16L) 16 else 8)
            if (mdatBox.hdrLen == 16L) {
                writeU32Be(mHdr, 0, 1L)
                System.arraycopy("mdat".toByteArray(Charsets.ISO_8859_1), 0, mHdr, 4, 4)
                writeU64Be(mHdr, 8, newMdatSz)
            } else {
                writeU32Be(mHdr, 0, newMdatSz)
                System.arraycopy("mdat".toByteArray(Charsets.ISO_8859_1), 0, mHdr, 4, 4)
            }
            raf.seek(mdatBox.pos)
            raf.write(mHdr)
        }
        if (!tmp.renameTo(playFile)) {
            tmp.copyTo(playFile, overwrite = true)
            tmp.delete()
        }
        true
    }.onFailure {
        tmp.delete()
    }.getOrDefault(false)
}

internal fun MessengerAntiRecall.findExoChunkDir(ctx: Context, uriStr: String): File? {
    if (!uriStr.contains(".tam-attachment/")) return null
    val pathPart = uriStr.substringAfter(".tam-attachment/").substringBefore('?')
    val parts = pathPart.split('/')
    if (parts.size < 2) return null
    val videoUuid = parts.last().takeIf { it.length == 36 && it[8] == '-' } ?: return null
    val sanitized = videoUuid.uppercase().replace(Regex("[A-Z]"), "_")
    val acRoot = File(ctx.filesDir, "bankAndEcho/media_bank/AdvancedCrypto")
    val userDirs = acRoot.listFiles { f -> f.isDirectory } ?: return null
    for (ud in userDirs) {
        val cand = File(File(ud, "persistent"), sanitized)
        if (cand.isDirectory) return cand
    }
    return null
}

internal fun MessengerAntiRecall.latestExoChunkAgeMs(ctx: Context, uriStr: String): Long? {
    val dir = findExoChunkDir(ctx, uriStr) ?: return null
    var newest = dir.lastModified()
    for (f in dir.listFiles { c -> c.isFile && c.name.endsWith(".v3.exo") && c.length() > 0L } ?: emptyArray()) {
        val mt = f.lastModified()
        if (mt > newest) newest = mt
    }
    return if (newest > 0L) (System.currentTimeMillis() - newest).coerceAtLeast(0L) else null
}

internal fun MessengerAntiRecall.tryAssembleExoVideoToVault(ctx: Context, mediaDir: File, uriStr: String): Pair<String, Boolean>? {
    val dir = findExoChunkDir(ctx, uriStr) ?: return null
    val baseHash = hashKey(uriStr).take(24)
    val lock = exoAssemblyLocks.computeIfAbsent(baseHash) { Any() }
    synchronized(lock) {
        // Deduplicate chunks sharing the same start offset, preferring the largest non-empty file.
        val byOffset = java.util.TreeMap<Long, File>()
        for (f in dir.listFiles { c -> c.isFile && c.name.endsWith(".v3.exo") && c.length() > 0L } ?: return null) {
            val startOff = f.name.split('.').getOrNull(1)?.toLongOrNull() ?: continue
            val prev = byOffset[startOff]
            if (prev == null || f.length() > prev.length()) byOffset[startOff] = f
        }
        if (byOffset.isEmpty() || byOffset.firstKey() != 0L) return null

        val contiguous = ArrayList<File>()
        var cursor = 0L
        for ((startOff, file) in byOffset) {
            if (startOff > cursor) break
            if (startOff == cursor) {
                val len = file.length()
                if (cursor + len > MAX_SINGLE_MEDIA_BYTES) break
                contiguous.add(file)
                cursor += len
            }
        }
        if (contiguous.isEmpty() || cursor <= 0L) return null

        val rawName = "${baseHash}_video.mp4"
        val playName = "${baseHash}_play.mp4"
        val rawDst = File(mediaDir, rawName)
        val playDst = File(mediaDir, playName)
        val dirSig = "${dir.lastModified()}:$cursor:${contiguous.size}"
        if (rawDst.isFile && rawDst.length() >= cursor && exoDirLastSig[uriStr] == dirSig) {
            val expected = parseMp4ExpectedEnd(rawDst)
            val complete = expected != null && rawDst.length() >= expected
            if (complete) return rawName to true
            if (playDst.isFile && playDst.length() == rawDst.length()) return playName to false
            return rawName to false
        }

        if (!rawDst.isFile || rawDst.length() < cursor) {
            if (cursor < 128_000L) {
                // Still check small complete videos (< 128 KB) by assembling once
                val firstSz = contiguous[0].length()
                if (firstSz < 32L) return null
            }
            val assembled = runCatching {
                mediaDir.mkdirs()
                val tmp = File(mediaDir, "$rawName.tmp-${Thread.currentThread().id}")
                val buf = ByteArray(64 * 1024)
                tmp.outputStream().use { out ->
                    for (cf in contiguous) {
                        cf.inputStream().use { ins ->
                            while (true) {
                                val n = ins.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }
                if (!tmp.renameTo(rawDst)) {
                    tmp.copyTo(rawDst, overwrite = true)
                    tmp.delete()
                }
                true
            }.getOrDefault(false)
            if (!assembled) return null
        }

        exoDirLastSig[uriStr] = dirSig
        val expectedEnd = parseMp4ExpectedEnd(rawDst)
        val isComplete = expectedEnd != null && rawDst.length() >= expectedEnd
        if (!isComplete && rawDst.length() < 128_000L) {
            return null
        }
        if (isComplete) {
            if (playDst.isFile) runCatching { playDst.delete() }
            return rawName to true
        }
        // Build a clean, seekable clamped playback copy while keeping rawDst untouched for upgrades.
        if (playDst.isFile && playDst.length() == rawDst.length()) {
            return playName to false
        }
        return if (clampPartialMp4(rawDst, playDst)) {
            XposedBridge.log(
                "$TAG: [msgr-ar] exo-video clamped bytes=${rawDst.length()} expected=$expectedEnd durMs=${parseMp4DurationMs(playDst)}"
            )
            playName to false
        } else {
            rawName to false
        }
    }
}

internal fun MessengerAntiRecall.readU32Be(b: ByteArray, off: Int): Long =
    ((b[off].toLong() and 0xFF) shl 24) or
        ((b[off + 1].toLong() and 0xFF) shl 16) or
        ((b[off + 2].toLong() and 0xFF) shl 8) or
        (b[off + 3].toLong() and 0xFF)

internal fun MessengerAntiRecall.readU64Be(b: ByteArray, off: Int): Long {
    var out = 0L
    for (i in 0 until 8) out = (out shl 8) or (b[off + i].toLong() and 0xFF)
    return out
}

internal fun MessengerAntiRecall.parseMp4DurationMs(file: File): Long? {
    return runCatching {
        val moov = findMp4TopBoxes(file).firstOrNull { it.type == "moov" } ?: return null
        if (moov.size < 20L || moov.endPos > file.length()) return null
        val hdr = ByteArray(16)
        val mvhdBuf = ByteArray(40)
        RandomAccessFile(file, "r").use { raf ->
            var mp = moov.dataPos
            val moovEnd = moov.endPos
            while (mp + 8L <= moovEnd) {
                raf.seek(mp)
                if (raf.read(hdr, 0, 8) < 8) break
                var msz = readU32Be(hdr, 0)
                var mhdr = 8L
                if (msz == 1L) {
                    if (mp + 16L > moovEnd || raf.read(hdr, 8, 8) < 8) break
                    msz = readU64Be(hdr, 8)
                    mhdr = 16L
                }
                if (msz < mhdr || mp + msz > moovEnd) break
                val mtyp = String(hdr, 4, 4, Charsets.ISO_8859_1)
                if (mtyp == "mvhd") {
                    val toRead = minOf(mvhdBuf.size.toLong(), msz - mhdr).toInt()
                    if (toRead < 20) return null
                    raf.seek(mp + mhdr)
                    raf.readFully(mvhdBuf, 0, toRead)
                    val ver = mvhdBuf[0].toInt() and 0xFF
                    return if (ver == 0 && toRead >= 20) {
                        val ts = readU32Be(mvhdBuf, 12)
                        val dur = readU32Be(mvhdBuf, 16)
                        if (ts > 0L && dur > 0L) (dur * 1000L + ts / 2L) / ts else null
                    } else if (ver == 1 && toRead >= 32) {
                        val ts = readU32Be(mvhdBuf, 20)
                        val dur = readU64Be(mvhdBuf, 24)
                        if (ts > 0L && dur > 0L) (dur * 1000L + ts / 2L) / ts else null
                    } else null
                }
                mp += msz
            }
        }
        null
    }.getOrNull()
}

internal fun MessengerAntiRecall.readParcelHeadDurationMs(vid: Any, allowZero: Boolean = false): Long? {
    val p = vid as? Parcelable ?: return null
    val parcel = Parcel.obtain()
    return try {
        p.writeToParcel(parcel, 0)
        val raw = parcel.marshall()
        if (raw.size < 16) return null
        var v = 0L
        for (i in 0 until 8) {
            v = v or ((raw[8 + i].toLong() and 0xFF) shl (i * 8))
        }
        // Reject Unix timestamps (and optionally zero); accept plausible durations (.. 1 hour)
        val minVal = if (allowZero) 0L else 1L
        v.takeIf { it in minVal..3_600_000L }
    } catch (_: Throwable) {
        null
    } finally {
        parcel.recycle()
    }
}

internal fun MessengerAntiRecall.replaceVideoDurationRecursive(
    obj: Any?,
    oldDurMs: Long,
    newDurMs: Long,
    visited: MutableSet<Any>,
    depth: Int = 0,
    pathPrefix: List<DurFieldStep> = emptyList(),
    foundPaths: MutableList<List<DurFieldStep>>? = null,
    mutate: Boolean = true,
): Int {
    if (obj == null || depth > 4 || !visited.add(obj)) return 0
    var count = 0
    val pkg = obj.javaClass.name
    if (pkg.startsWith("java.") || pkg.startsWith("android.")) return 0
    var c: Class<*>? = obj.javaClass
    while (c != null && c != Any::class.java) {
        for (f in c.declaredFields) {
            if (Modifier.isStatic(f.modifiers)) continue
            runCatching {
                f.isAccessible = true
                when {
                    f.type == Long::class.javaPrimitiveType -> {
                        if (f.getLong(obj) == oldDurMs) {
                            foundPaths?.add(pathPrefix + DurFieldStep(f))
                            if (mutate) f.setLong(obj, newDurMs)
                            count++
                        }
                        Unit
                    }
                    f.type == Int::class.javaPrimitiveType -> {
                        if (oldDurMs in 500L..3_600_000L && f.getInt(obj).toLong() == oldDurMs) {
                            foundPaths?.add(pathPrefix + DurFieldStep(f))
                            if (mutate) f.setInt(obj, newDurMs.toInt())
                            count++
                        }
                        Unit
                    }
                    !f.type.isPrimitive -> {
                        val v = f.get(obj)
                        when {
                            v is Long && v == oldDurMs -> {
                                foundPaths?.add(pathPrefix + DurFieldStep(f))
                                if (mutate) f.set(obj, java.lang.Long.valueOf(newDurMs))
                                count++
                            }
                            v is Int && oldDurMs in 500L..3_600_000L && v.toLong() == oldDurMs -> {
                                foundPaths?.add(pathPrefix + DurFieldStep(f))
                                if (mutate) f.set(obj, Integer.valueOf(newDurMs.toInt()))
                                count++
                            }
                            v is Iterable<*> -> {
                                var idx = 0
                                for (el in v) {
                                    if (el != null) {
                                        count += replaceVideoDurationRecursive(
                                            el,
                                            oldDurMs,
                                            newDurMs,
                                            visited,
                                            depth + 1,
                                            pathPrefix + DurFieldStep(f, idx),
                                            foundPaths,
                                            mutate,
                                        )
                                    }
                                    idx++
                                }
                            }
                            v != null && v !is String && v !is Uri -> {
                                count += replaceVideoDurationRecursive(
                                    v,
                                    oldDurMs,
                                    newDurMs,
                                    visited,
                                    depth + 1,
                                    pathPrefix + DurFieldStep(f),
                                    foundPaths,
                                    mutate,
                                )
                            }
                            else -> Unit
                        }
                    }
                    else -> Unit
                }
            }
        }
        c = c.superclass
    }
    return count
}

internal fun MessengerAntiRecall.bootstrapVideoDurFieldPaths(): List<List<DurFieldStep>> {
    val cached = videoDurFieldPaths
    if (cached.isNotEmpty()) return cached
    val ctx = resolveAppContext() ?: return emptyList()
    val vaultRoot = File(ctx.filesDir, VAULT_DIR)
    val cl = videoModel?.msgCls?.classLoader ?: return emptyList()
    for (fn in arrayOf(VIDEO_TEMPLATE_FILE, OPEN_VIDEO_TEMPLATE_FILE)) {
        val tf = File(vaultRoot, fn)
        if (!tf.isFile) continue
        val tmpl = runCatching { JSONObject(tf.readText(Charsets.UTF_8)) }.getOrNull()?.takeIf {
            val ver = it.optLong("ver", -1L)
            ver <= 0L || appVersionCode <= 0L || ver == appVersionCode
        } ?: continue
        val vid = unmarshalParcelableBase64(tmpl.optString("item"), VIDEO_CLS, cl) ?: continue
        val dur = readParcelHeadDurationMs(vid, allowZero = false) ?: continue
        val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        val found = ArrayList<List<DurFieldStep>>()
        replaceVideoDurationRecursive(vid, dur, dur, visited, foundPaths = found, mutate = false)
        if (found.isNotEmpty()) {
            videoDurFieldPaths = found
            return found
        }
    }
    return emptyList()
}

internal fun MessengerAntiRecall.applyDurationPaths(root: Any, newDurMs: Long, paths: List<List<DurFieldStep>>): Int {
    var count = 0
    for (path in paths) {
        if (path.isEmpty()) continue
        runCatching {
            var cur: Any? = root
            for (i in 0 until path.size - 1) {
                val step = path[i]
                val next = step.field.apply { isAccessible = true }.get(cur ?: return@runCatching)
                cur = if (step.listIdx >= 0) {
                    (next as? Iterable<*>)?.elementAtOrNull(step.listIdx)
                } else {
                    next
                }
                if (cur == null) return@runCatching
            }
            val last = path.last()
            val f = last.field.apply { isAccessible = true }
            val target = cur ?: return@runCatching
            when {
                f.type == Long::class.javaPrimitiveType -> {
                    val curVal = f.getLong(target)
                    if (curVal in 0L..3_600_000L && curVal != newDurMs) {
                        f.setLong(target, newDurMs)
                        count++
                    }
                    Unit
                }
                f.type == Int::class.javaPrimitiveType -> {
                    val curVal = f.getInt(target).toLong()
                    if (curVal in 0L..3_600_000L && curVal != newDurMs) {
                        f.setInt(target, newDurMs.toInt())
                        count++
                    }
                    Unit
                }
                else -> when (val v = f.get(target)) {
                    is Long -> {
                        if (v in 0L..3_600_000L && v != newDurMs) {
                            f.set(target, java.lang.Long.valueOf(newDurMs))
                            count++
                        }
                        Unit
                    }
                    is Int -> {
                        if (v.toLong() in 0L..3_600_000L && v.toLong() != newDurMs) {
                            f.set(target, Integer.valueOf(newDurMs.toInt()))
                            count++
                        }
                        Unit
                    }
                    else -> Unit
                }
            }
        }
    }
    return count
}

internal fun MessengerAntiRecall.resetStaleVideoDuration(vid: Any, targetDurMs: Long): Int {
    val oldDurMs = readParcelHeadDurationMs(vid, allowZero = true) ?: return 0
    if (oldDurMs == targetDurMs) return 0
    if (oldDurMs == 0L) {
        val paths = bootstrapVideoDurFieldPaths()
        if (paths.isEmpty()) return 0
        return applyDurationPaths(vid, targetDurMs, paths)
    }
    val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    val found = if (videoDurFieldPaths.isEmpty()) ArrayList<List<DurFieldStep>>() else null
    val count = replaceVideoDurationRecursive(vid, oldDurMs, targetDurMs, visited, foundPaths = found)
    if (!found.isNullOrEmpty() && videoDurFieldPaths.isEmpty()) {
        videoDurFieldPaths = found
    }
    return count
}

internal fun MessengerAntiRecall.remapMediaUrisRecursive(
    obj: Any?,
    remappedPaths: Map<String, String>,
    visited: MutableSet<Any>,
    depth: Int = 0,
): Boolean {
    if (obj == null || remappedPaths.isEmpty() || depth > 4 || !visited.add(obj)) return false
    var remappedVideo = false
    if (obj is Iterable<*>) {
        for (el in obj) {
            if (remapMediaUrisRecursive(el, remappedPaths, visited, depth + 1)) remappedVideo = true
        }
        return remappedVideo
    }
    val pkg = obj.javaClass.name
    if (pkg.startsWith("java.") || pkg.startsWith("android.")) return false
    var c: Class<*>? = obj.javaClass
    while (c != null && c != Any::class.java) {
        for (f in c.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
            runCatching {
                f.isAccessible = true
                when (val v = f.get(obj)) {
                    is String -> {
                        val m = remappedPaths[v]
                        if (m != null) {
                            f.set(obj, Uri.fromFile(File(m)).toString())
                            if (m.lowercase().endsWith(".mp4")) remappedVideo = true
                        }
                    }
                    is Uri -> {
                        val m = remappedPaths[v.toString()]
                        if (m != null) {
                            f.set(obj, Uri.fromFile(File(m)))
                            if (m.lowercase().endsWith(".mp4")) remappedVideo = true
                        }
                    }
                    null -> Unit
                    else -> {
                        if (remapMediaUrisRecursive(v, remappedPaths, visited, depth + 1)) remappedVideo = true
                    }
                }
            }
        }
        c = c.superclass
    }
    return remappedVideo
}

internal fun MessengerAntiRecall.stripDashManifestRecursive(obj: Any?, visited: MutableSet<Any>, depth: Int = 0) {
    if (obj == null || depth > 4 || !visited.add(obj)) return
    if (obj is Iterable<*>) {
        for (el in obj) stripDashManifestRecursive(el, visited, depth + 1)
        return
    }
    val pkg = obj.javaClass.name
    if (pkg.startsWith("java.") || pkg.startsWith("android.")) return
    var c: Class<*>? = obj.javaClass
    while (c != null && c != Any::class.java) {
        for (f in c.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
            runCatching {
                f.isAccessible = true
                when (val v = f.get(obj)) {
                    is String -> if (v.contains("<MPD")) f.set(obj, null)
                    null -> Unit
                    else -> stripDashManifestRecursive(v, visited, depth + 1)
                }
            }
        }
        c = c.superclass
    }
}

internal fun MessengerAntiRecall.scanVideoUriStateRecursive(
    obj: Any?,
    visited: MutableSet<Any>,
    flags: BooleanArray,
    depth: Int = 0,
) {
    if (obj == null || depth > 4 || !visited.add(obj)) return
    if (obj is Iterable<*>) {
        for (el in obj) scanVideoUriStateRecursive(el, visited, flags, depth + 1)
        return
    }
    val pkg = obj.javaClass.name
    if (pkg.startsWith("java.") || pkg.startsWith("android.")) return
    var c: Class<*>? = obj.javaClass
    while (c != null && c != Any::class.java) {
        for (f in c.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
            runCatching {
                f.isAccessible = true
                when (val v = f.get(obj)) {
                    is String -> {
                        if (v.startsWith("file://") && v.lowercase().endsWith(".mp4")) flags[0] = true
                        else if (!v.startsWith("file://") && (v.contains(".tam-attachment/") || isLikelyVideoCdnUrl(v))) flags[1] = true
                    }
                    is Uri -> {
                        val s = v.toString()
                        if (s.startsWith("file://") && s.lowercase().endsWith(".mp4")) flags[0] = true
                        else if (!s.startsWith("file://") && (s.contains(".tam-attachment/") || isLikelyVideoCdnUrl(s))) flags[1] = true
                    }
                    null -> Unit
                    else -> scanVideoUriStateRecursive(v, visited, flags, depth + 1)
                }
            }
        }
        c = c.superclass
    }
}

internal fun MessengerAntiRecall.isPendingLocalVideo(msg: Any): Boolean {
    if (videoModel?.msgCls?.isInstance(msg) != true) return false
    val vid = runCatching { videoMsgField?.get(msg) }.getOrNull() ?: return false
    val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    val flags = BooleanArray(2) // [0]=hasLocalMp4, [1]=hasVideoSrc
    scanVideoUriStateRecursive(vid, visited, flags)
    return !flags[0] && flags[1]
}
