package dhp.tpl.groupstickerfix

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Parcel
import android.os.Parcelable
import android.text.Spannable
import android.util.Base64
import de.robv.android.xposed.XposedBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * XMA/link extraction, snapshot serialization, disk vault persistence, media mirroring, pruning, and message rebuilders.
 */
internal fun MessengerAntiRecall.archiveMessageAsync(
    ctx: Context,
    msg: Any,
    keys: List<String>,
    msgList: Any? = null,
    row: Int = -1,
) {
    if (keys.isEmpty()) return
    val snapRes = runCatching { buildSnapshotInMemory(msg, msgList, row) }
    val record = snapRes.getOrNull() ?: run {
        val detail = when {
            snapRes.isFailure -> "err=${snapRes.exceptionOrNull()?.javaClass?.simpleName}:${snapRes.exceptionOrNull()?.message}"
            photoModel?.msgCls?.isInstance(msg) == true -> {
                val list = runCatching { photoMsgListField?.get(msg) as? List<*> }.getOrNull()
                val first = list?.firstOrNull()
                "list=${list?.size ?: "null"} first=${first?.javaClass?.simpleName ?: "null"} parcel=${first is Parcelable}"
            }
            else -> "empty"
        }
        XposedBridge.log("$TAG: [msgr-ar] buildSnapshotInMemory null for ${msg.javaClass.name} keys=${keys.firstOrNull()} ($detail)")
        return
    }
    when (record.json.optString("type")) {
        TYPE_PHOTO -> persistPhotoTemplateIfNeeded(ctx, record.json, keys.firstOrNull())
        TYPE_VIDEO -> persistVideoTemplateIfNeeded(ctx, record.json, keys.firstOrNull())
        TYPE_DOC -> persistDocTemplateIfNeeded(ctx, record.json, keys.firstOrNull())
        TYPE_STICKER_ASSET -> persistStickerAssetTemplateIfNeeded(ctx, record.json, keys.firstOrNull())
    }
    archiveSnapshotAsync(ctx, record, keys)
}

internal fun MessengerAntiRecall.archiveSnapshotAsync(
    ctx: Context,
    record: MemorySnapshot,
    keys: List<String>,
    saveRecord: Boolean = true,
) {
    val root = File(ctx.filesDir, VAULT_DIR)
    val recDir = File(root, RECORDS_DIR)
    val mediaDir = File(root, MEDIA_DIR)
    val recType = record.json.optString("type")
    val isText = recType == TYPE_TEXT
    val baseJsonStr = record.json.toString()
    val mediaConcurrent = ConcurrentHashMap<String, String>()
    val tamConcurrent = ConcurrentHashMap<String, JSONObject>()
    val flushQueued = AtomicBoolean(false)

    val writeRecord: (Boolean) -> Unit = { includeMedia ->
        recDir.mkdirs()
        val mergedBase = if (includeMedia) JSONObject(baseJsonStr) else null
        for (k in keys) {
            val h = hashKey(k)
            val cachedType = vaultKeyTypes[h]
            if (isText && cachedType != null && cachedType in RICHER_RECORD_TYPES) continue
            val target = File(recDir, "$h.json")
            if (!includeMedia && cachedType == recType && target.exists()) {
                val existingTxt = runCatching { target.readText(Charsets.UTF_8) }.getOrDefault("")
                if (existingTxt.contains("\"media\":{")) continue
            }
            if (isText && target.exists()) {
                val existingObj = runCatching { JSONObject(target.readText(Charsets.UTF_8)) }.getOrNull()
                val existingType = existingObj?.optString("type").orEmpty()
                if (existingType.isNotEmpty()) vaultKeyTypes[h] = existingType
                if (existingType in RICHER_RECORD_TYPES) continue
                if (existingObj != null && existingType == TYPE_TEXT) {
                    val incomingText = record.json.optString("text")
                    val prevEdits = existingObj.optJSONArray("edits")
                    val merged = ArrayList<String>()
                    if (prevEdits != null) {
                        for (i in 0 until prevEdits.length()) {
                            val v = prevEdits.optString(i)
                            if (v.isNotBlank() && !isPlaceholderTombstoneText(v)) merged.add(v)
                        }
                    }
                    val prevText = existingObj.optString("text")
                    if (prevText.isNotBlank() && !isPlaceholderTombstoneText(prevText) &&
                        (merged.isEmpty() || merged.last() != prevText)
                    ) {
                        merged.add(prevText)
                    }
                    if (incomingText.isNotBlank() && !isPlaceholderTombstoneText(incomingText)) {
                        val cleanIn = stripEditHistoryFormat(incomingText)
                        if (merged.isEmpty() || merged.last() != cleanIn) merged.add(cleanIn)
                        if (merged.size >= 2) {
                            val trimmed = if (merged.size > 20) {
                                listOf(merged.first()) + merged.takeLast(19)
                            } else {
                                merged
                            }
                            existingObj.put("text", cleanIn)
                            existingObj.put("edits", JSONArray(trimmed))
                            existingObj.put("ver", appVersionCode)
                            existingObj.put("ts", System.currentTimeMillis())
                            target.writeBytes(existingObj.toString().toByteArray(Charsets.UTF_8))
                            for (mk in keys) editHistoryByKey[mk] = trimmed
                            vaultKeyTypes[h] = TYPE_TEXT
                            continue
                        }
                    }
                    if (prevEdits != null && prevEdits.length() >= 2) continue
                }
            }
            val bytes = if (!includeMedia || (mediaConcurrent.isEmpty() && tamConcurrent.isEmpty())) {
                baseJsonStr.toByteArray(Charsets.UTF_8)
            } else {
                val copy = JSONObject(mergedBase!!.toString())
                val existingObj = if (target.exists()) {
                    runCatching { JSONObject(target.readText(Charsets.UTF_8)) }.getOrNull()
                } else null
                val mm = JSONObject()
                existingObj?.optJSONObject("media")?.let { prev ->
                    val it = prev.keys()
                    while (it.hasNext()) {
                        val mk = it.next()
                        val mv = prev.optString(mk)
                        if (mv.isNotEmpty()) mm.put(mk, mv)
                    }
                }
                for ((mk, mv) in mediaConcurrent) mm.put(mk, mv)
                if (mm.length() > 0) copy.put("media", mm)

                val tm = JSONObject()
                existingObj?.optJSONObject("tam")?.let { prev ->
                    val it = prev.keys()
                    while (it.hasNext()) {
                        val tk = it.next()
                        prev.optJSONObject(tk)?.let { tv -> tm.put(tk, tv) }
                    }
                }
                for ((tk, tv) in tamConcurrent) tm.put(tk, tv)
                if (tm.length() > 0) copy.put("tam", tm)

                copy.toString().toByteArray(Charsets.UTF_8)
            }
            target.writeBytes(bytes)
            vaultKeyTypes[h] = recType
        }
    }
    val scheduleMediaFlush: () -> Unit = {
        if (saveRecord && flushQueued.compareAndSet(false, true)) {
            recordIoExecutor.execute {
                flushQueued.set(false)
                runCatching { writeRecord(true) }
            }
        }
    }

    // Phase 1: write JSON record immediately on dedicated single-writer recordIoExecutor
    if (saveRecord) {
        recordIoExecutor.execute { runCatching { writeRecord(false) } }
    }

    val hasMedia = record.localPaths.isNotEmpty() || record.downloadUris.isNotEmpty()
    if (!hasMedia) {
        ioExecutor.execute { runCatching { schedulePrune(root) } }
        return
    }

    acquireBriefWakeLockIfScreenOff(15_000L)
    val remaining = java.util.concurrent.atomic.AtomicInteger(record.localPaths.size + record.downloadUris.size)
    val onItemDone: () -> Unit = {
        if (remaining.decrementAndGet() <= 0) {
            runCatching { schedulePrune(root) }
        }
    }

    // Fan out every local file path and msys:// TAM copy in parallel on fast localMedia pool
    for (path in record.localPaths) {
        ioExecutor.execute {
            try {
                mediaDir.mkdirs()
                val mirroredName = mirrorLocalFile(mediaDir, path)
                if (mirroredName != null) {
                    mediaConcurrent[path] = mirroredName
                    scheduleMediaFlush()
                }
            } catch (_: Throwable) {
            } finally {
                onItemDone()
            }
        }
    }

    val tamRetryDelaysMs = when (recType) {
        TYPE_VIDEO -> longArrayOf(250L, 600L, 1200L, 2500L, 5000L, 8_000L, 12_000L, 15_000L, 20_000L, 30_000L, 30_000L)
        TYPE_PHOTO -> longArrayOf(250L, 500L, 1_000L, 1_500L, 2_000L, 3_000L, 3_000L, 3_000L, 4_000L, 4_000L, 5_000L, 8_000L, 12_000L, 15_000L, 25_000L)
        else -> longArrayOf(250L, 600L, 1200L, 2500L, 5000L, 8_000L, 12_000L)
    }

    val docExtHints = HashMap<String, String>()
    if (recType == TYPE_DOC) {
        val hintName = record.json.optString("firstFileName")
        val ext = hintName.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() && it.length <= 12 }
        if (ext != null) {
            for (u in record.downloadUris) docExtHints[u] = ext
        }
    }

    // Fan out every URI in parallel: msys:// -> fast local pool (deduplicated retries while
    // screen-off Doze finishes downloading full-res att.* over prev.*), https/http -> HTTP pool.
    for (uriStr in record.downloadUris) {
        if (uriStr.startsWith("msys://")) {
            if ((recType == TYPE_VIDEO || recType == TYPE_DOC) && uriStr.contains(".tam-attachment/")) {
                extractTamVideoUuid(uriStr)?.let { uuid ->
                    e2eeCanonicalMsysUriByUuid.putIfAbsent(uuid, uriStr)
                    if (keys.isNotEmpty()) {
                        if (e2eeUriToCacheKeys.size > 512) e2eeUriToCacheKeys.clear()
                        e2eeUriToCacheKeys.getOrPut(uuid) { ConcurrentHashMap.newKeySet() }.addAll(keys)
                    }
                }
            }
            val retryKey = "${keys.firstOrNull() ?: ""}|$uriStr"
            if (!activeTamRetries.add(retryKey)) {
                onItemDone()
                continue
            }
            var lastMirroredBankPath: String? = null
            var videoLastBytes = 0L
            var videoLastGrowMs = 0L
            val videoStartMs = System.currentTimeMillis()
            fun attemptTamMirror(attemptIdx: Int) {
                ioExecutor.execute {
                    var gotFull = false
                    var scheduledNext = false
                    try {
                        mediaDir.mkdirs()
                        val tam = resolveTamMapping(ctx, uriStr)
                        if (tam != null) {
                            val isPrev = File(tam.localPath).name.startsWith("prev.")
                            if (tam.localPath != lastMirroredBankPath) {
                                val mirroredName = mirrorLocalFile(mediaDir, tam.localPath)
                                if (mirroredName != null) {
                                    lastMirroredBankPath = tam.localPath
                                    if (mirroredUriPathCache.size > 512) mirroredUriPathCache.clear()
                                    mirroredUriPathCache[uriStr] = File(mediaDir, mirroredName).absolutePath
                                    mediaConcurrent[uriStr] = mirroredName
                                    tamConcurrent[uriStr] = JSONObject().apply {
                                        put("pref", tam.prefName)
                                        put("key", tam.key)
                                        put("bank", tam.localPath)
                                        put("file", mirroredName)
                                    }
                                    scheduleMediaFlush()
                                    if (recType == TYPE_PHOTO || recType == TYPE_STICKER_ASSET) {
                                        // Immediately invalidate stale prev/unresolved cache across ALL linked keys
                                        // (including sibling keys sharing the same .tam-attachment/<pk>/ prefix).
                                        val pkPrefix = if (uriStr.contains(".tam-attachment/")) {
                                            val pk = uriStr.substringAfter(".tam-attachment/").substringBefore('/')
                                            if (pk.isNotEmpty() && pk.all { it in '0'..'9' }) ".tam-attachment/$pk/" else null
                                        } else null
                                        val linked = LinkedHashSet<String>()
                                        photoUriToCacheKeys[uriStr]?.let(linked::addAll)
                                        if (pkPrefix != null) {
                                            for ((u, ks) in photoUriToCacheKeys) {
                                                if (u.contains(pkPrefix)) linked.addAll(ks)
                                            }
                                        }
                                        val allEvict = if (linked.isEmpty()) keys else (keys + linked).distinct()
                                        evictLiveCache(allEvict)
                                        for (ek in allEvict) {
                                            photoUpgradeLastCheckMs.remove(ek)
                                            photoPromotedMinScore.remove(ek)
                                        }
                                    }
                                    if (attemptIdx > 0) {
                                        val sz = File(mediaDir, mirroredName).length()
                                        XposedBridge.log(
                                            "$TAG: [msgr-ar] tam-retry ok k=${keys.firstOrNull()} try=$attemptIdx " +
                                                "kind=${if (isPrev) "prev" else "att"} bytes=$sz"
                                        )
                                    }
                                }
                            }
                            if (!isPrev && lastMirroredBankPath != null) {
                                gotFull = true
                                deriveFullResTamKey(tam.key)?.let { fullKey ->
                                    runCatching {
                                        val sp = ctx.getSharedPreferences(tam.prefName, Context.MODE_PRIVATE)
                                        if (sp.getString(fullKey, null).isNullOrEmpty()) {
                                            sp.edit().putString(fullKey, tam.localPath).apply()
                                            XposedBridge.log(
                                                "$TAG: [msgr-ar] tam-backfill k=${keys.firstOrNull()} 1-uuid -> ${File(tam.localPath).name.takeLast(32)}"
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (recType == TYPE_VIDEO && !gotFull && uriStr.contains(".tam-attachment/")) {
                            val prevName = mediaConcurrent[uriStr]
                            val prevLen = if (prevName != null) File(mediaDir, prevName).length() else 0L
                            val exoRes = tryAssembleExoVideoToVault(ctx, mediaDir, uriStr)
                            if (exoRes != null) {
                                val (mirroredName, isComplete) = exoRes
                                val newLen = File(mediaDir, mirroredName).length()
                                if (newLen > videoLastBytes) {
                                    videoLastBytes = newLen
                                    videoLastGrowMs = System.currentTimeMillis()
                                }
                                val changed = (prevName != mirroredName) || (newLen > prevLen)
                                if (prevName != mirroredName) {
                                    mediaConcurrent[uriStr] = mirroredName
                                    scheduleMediaFlush()
                                }
                                if (changed || isComplete) {
                                    val ageMs = latestExoChunkAgeMs(ctx, uriStr)
                                    val shouldEvict = isComplete || prevLen == 0L || ageMs == null || ageMs >= 20_000L
                                    if (shouldEvict) {
                                        evictLiveCache(keys)
                                        videoUriToCacheKeys.remove(uriStr)?.let { linked ->
                                            evictLiveCache(linked.toList())
                                        }
                                    }
                                }
                                if (isComplete) {
                                    gotFull = true
                                    extractTamVideoUuid(uriStr)?.let { e2eeFullDlDone.add(it) }
                                    updateVaultVideoRecordMedia(ctx, uriStr, mirroredName, keys)
                                    XposedBridge.log(
                                        "$TAG: [msgr-ar] exo-video ok k=${keys.firstOrNull()} try=$attemptIdx bytes=$newLen full=true"
                                    )
                                } else {
                                    scheduleE2eeFullDownload(ctx, uriStr, delayMs = 4_000L)
                                }
                            } else {
                                scheduleE2eeFullDownload(ctx, uriStr, delayMs = 4_000L)
                            }
                        }
                        if (recType == TYPE_DOC && !gotFull && uriStr.contains(".tam-attachment/")) {
                            scheduleE2eeFullDownload(ctx, uriStr, delayMs = 1_500L, isDoc = true, docExt = docExtHints[uriStr])
                        }
                    } catch (_: Throwable) {
                    } finally {
                        if (attemptIdx == 0) onItemDone()
                        val isVideoTam = recType == TYPE_VIDEO && uriStr.contains(".tam-attachment/")
                        var nextDelay = -1L
                        if (!gotFull) {
                            if (attemptIdx < tamRetryDelaysMs.size) {
                                nextDelay = tamRetryDelaysMs[attemptIdx]
                                acquireBriefWakeLockIfScreenOff(nextDelay + 5_000L)
                            } else if (isVideoTam) {
                                val nowMs = System.currentTimeMillis()
                                val elapsed = nowMs - videoStartMs
                                val idleSinceGrow = if (videoLastGrowMs > 0L) nowMs - videoLastGrowMs else elapsed
                                // Keep polling locally (10s interval, zero network) while video chunks are
                                // still growing (or during the first 90s), capped at 5 minutes total so
                                // large videos always capture 100% including the final KB tail.
                                if (elapsed < 300_000L && (elapsed < 90_000L || idleSinceGrow < 45_000L)) {
                                    nextDelay = 10_000L
                                }
                            }
                        }
                        if (nextDelay > 0L) {
                            scheduledNext = runCatching {
                                pumpExecutor.schedule(
                                    { attemptTamMirror(attemptIdx + 1) },
                                    nextDelay,
                                    TimeUnit.MILLISECONDS,
                                )
                                true
                            }.getOrDefault(false)
                        }
                        if (!scheduledNext) {
                            activeTamRetries.remove(retryKey)
                            if (recType == TYPE_PHOTO || recType == TYPE_STICKER_ASSET) {
                                photoUriToCacheKeys.remove(uriStr)
                            }
                        }
                    }
                }
            }
            attemptTamMirror(0)
        } else {
            val isVidHttp = recType == TYPE_VIDEO && isLikelyVideoCdnUrl(uriStr)
            val isDocHttp = recType == TYPE_DOC
            httpMediaExecutor.execute {
                try {
                    mediaDir.mkdirs()
                    if (!mediaConcurrent.containsKey(uriStr)) {
                        val retryDelays = if (isVidHttp || isDocHttp) longArrayOf(0L, 2_000L, 5_000L, 12_000L) else longArrayOf(0L)
                        var mirroredName: String? = null
                        for (delay in retryDelays) {
                            if (delay > 0L) Thread.sleep(delay)
                            mirroredName = mirrorUriToVault(
                                ctx,
                                mediaDir,
                                uriStr,
                                isVideo = isVidHttp || isDocHttp,
                                docExt = if (isDocHttp) docExtHints[uriStr] else null,
                            )
                            if (mirroredName != null) break
                        }
                        if (mirroredName != null) {
                            if (mirroredUriPathCache.size > 512) mirroredUriPathCache.clear()
                            mirroredUriPathCache[uriStr] = File(mediaDir, mirroredName).absolutePath
                            mediaConcurrent[uriStr] = mirroredName
                            scheduleMediaFlush()
                            if (isVidHttp) {
                                evictLiveCache(keys)
                                videoUriToCacheKeys.remove(uriStr)?.let { linked ->
                                    evictLiveCache(linked.toList())
                                }
                                XposedBridge.log(
                                    "$TAG: [msgr-ar] open-video mirrored k=${keys.firstOrNull()} bytes=${File(mediaDir, mirroredName).length()}"
                                )
                            } else if (isDocHttp) {
                                val linked = docUriToCacheKeys.remove(uriStr)?.toList().orEmpty()
                                val allEvict = if (linked.isEmpty()) keys else (keys + linked).distinct()
                                evictLiveCache(allEvict)
                                XposedBridge.log(
                                    "$TAG: [msgr-ar] open-doc mirrored k=${keys.firstOrNull()} bytes=${File(mediaDir, mirroredName).length()}"
                                )
                            } else if (recType == TYPE_PHOTO || recType == TYPE_STICKER_ASSET) {
                                val linked = photoUriToCacheKeys.remove(uriStr)?.toList().orEmpty()
                                val allEvict = if (linked.isEmpty()) keys else (keys + linked).distinct()
                                evictLiveCache(allEvict)
                                for (ek in allEvict) {
                                    photoUpgradeLastCheckMs.remove(ek)
                                    photoPromotedMinScore.remove(ek)
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    onItemDone()
                }
            }
        }
    }
}

internal class MemorySnapshot(
    val json: JSONObject,
    val localPaths: List<String>,
    val downloadUris: List<String> = emptyList(),
)

internal fun MessengerAntiRecall.unwrapFacebookRedirectUrl(rawUrl: String): String {
    val cleaned = rawUrl.trim().trimEnd('.', ',', ';', ':', ')', ']', '}')
    return runCatching {
        val uri = Uri.parse(cleaned)
        val host = uri.host?.lowercase().orEmpty()
        if ((host == "l.facebook.com" || host == "lm.facebook.com" || host == "l.messenger.com") &&
            uri.path?.startsWith("/l.php") == true
        ) {
            uri.getQueryParameter("u")?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: cleaned
        } else {
            cleaned
        }
    }.getOrDefault(cleaned)
}

internal val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

internal fun MessengerAntiRecall.isJunkXmaString(s: String): Boolean {
    if (s.isBlank()) return true
    val t = s.trim()
    if (t.length <= 1) return true
    if (t == "true" || t == "false" || t == "null" || t == "UNKNOWN" || t == "XMA_MESSAGE") return true
    if (t.startsWith("xma_")) return true
    if (t.startsWith("image/") || t.startsWith("video/") || t.startsWith("audio/")) return true
    if (UUID_REGEX.matches(t)) return true
    if (t.startsWith("ee.mid.") || t.startsWith("mid.$") || t.startsWith("m_")) return true
    if (t.startsWith("msys://") || t.startsWith("msgr_media:") || t.startsWith("content://") || t.startsWith("file://")) return true
    if (t.all { it in '0'..'9' }) return true
    if (isStaticPlaceholderUrl(t) || isMediaCdnPreviewUrl(t)) return true
    return false
}

internal fun MessengerAntiRecall.isMediaCdnPreviewUrl(url: String): Boolean {
    val low = url.lowercase()
    return low.contains("scontent") || low.contains("fbcdn.net") || low.contains("cdninstagram.com") ||
        low.contains("fbsbx.com") || low.contains("/messaging/lightspeed/media_fallback/") ||
        low.contains("access_token=")
}

internal fun MessengerAntiRecall.extractUrlsFromText(text: String): List<String> {
    val out = LinkedHashSet<String>()
    for (m in HTTP_URL_REGEX.findAll(text)) {
        val u = unwrapFacebookRedirectUrl(m.value)
        if (u.startsWith("http://") || u.startsWith("https://")) {
            if (!isStaticPlaceholderUrl(u) && !isMediaCdnPreviewUrl(u)) {
                out.add(u)
            }
        }
    }
    return out.toList()
}

internal fun MessengerAntiRecall.formatXmaFieldsSummary(msg: Any): String {
    val parts = ArrayList<String>()
    var c: Class<*>? = msg.javaClass
    var depth = 0
    while (c != null && c != Any::class.java && depth++ < 3) {
        for (f in c.declaredFields) {
            if (Modifier.isStatic(f.modifiers)) continue
            val v = runCatching {
                f.isAccessible = true
                f.get(msg)
            }.getOrNull() ?: continue
            val desc = when (v) {
                is String -> {
                    val hasHttp = v.contains("http://") || v.contains("https://")
                    if (hasHttp) "http(len=${v.length})" else "str(len=${v.length})"
                }
                is CharSequence -> {
                    val s = v.toString()
                    val hasHttp = s.contains("http://") || s.contains("https://")
                    if (hasHttp) "csHttp(len=${s.length})" else "cs(len=${s.length})"
                }
                is Uri -> "uri(${v.scheme},len=${v.toString().length})"
                is Iterable<*> -> "list(n=${runCatching { v.count() }.getOrDefault(-1)})"
                is Int, is Long, is Boolean, is Double, is Float -> "${v.javaClass.simpleName}"
                else -> {
                    val subUrls = ArrayList<String>()
                    val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                    collectXmaCandidatesRecursive(v, LinkedHashSet(), subUrls, visited, depth = 1)
                    if (subUrls.isNotEmpty()) "${v.javaClass.simpleName}(urls=${subUrls.size})" else v.javaClass.simpleName
                }
            }
            parts.add("${f.name}:$desc")
            if (parts.size >= 24) break
        }
        c = c.superclass
    }
    return parts.joinToString(" ")
}

internal fun MessengerAntiRecall.collectXmaCandidatesRecursive(
    obj: Any?,
    texts: LinkedHashSet<String>,
    urls: MutableList<String>,
    visited: MutableSet<Any>,
    depth: Int = 0,
) {
    if (obj == null || depth > 4 || !visited.add(obj)) return
    when (obj) {
        is String -> {
            if (!isJunkXmaString(obj)) {
                val found = extractUrlsFromText(obj)
                if (found.isNotEmpty()) {
                    urls.addAll(found)
                }
                if (!isMediaCdnPreviewUrl(obj)) {
                    texts.add(obj.trim())
                }
            }
            return
        }
        is CharSequence -> {
            val s = obj.toString()
            if (!isJunkXmaString(s)) {
                val found = extractUrlsFromText(s)
                if (found.isNotEmpty()) {
                    urls.addAll(found)
                }
                if (!isMediaCdnPreviewUrl(s)) {
                    texts.add(s.trim())
                }
            }
            return
        }
        is Uri -> {
            val scheme = obj.scheme?.lowercase()
            if (scheme == "http" || scheme == "https") {
                val u = unwrapFacebookRedirectUrl(obj.toString())
                if (!isStaticPlaceholderUrl(u) && !isMediaCdnPreviewUrl(u)) {
                    urls.add(u)
                }
            }
            return
        }
        is Iterable<*> -> {
            var i = 0
            for (el in obj) {
                if (i++ >= 12) break
                collectXmaCandidatesRecursive(el, texts, urls, visited, depth + 1)
            }
            return
        }
        is Array<*> -> {
            for (i in 0 until minOf(obj.size, 12)) {
                collectXmaCandidatesRecursive(obj[i], texts, urls, visited, depth + 1)
            }
            return
        }
    }
    val pkg = obj.javaClass.name
    if (obj.javaClass.isPrimitive || pkg.startsWith("java.lang.") || pkg.startsWith("android.graphics.") ||
        pkg.startsWith("android.content.") || pkg.startsWith("android.view.") || pkg.startsWith("android.os.Parcel")
    ) return
    var c: Class<*>? = obj.javaClass
    while (c != null && c != Any::class.java) {
        for (f in c.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
            val v = runCatching {
                f.isAccessible = true
                f.get(obj)
            }.getOrNull() ?: continue
            collectXmaCandidatesRecursive(v, texts, urls, visited, depth + 1)
        }
        c = c.superclass
    }
}

internal fun MessengerAntiRecall.extractFullXmaSnapshot(msg: Any, msgList: Any?, row: Int): Pair<String, List<String>>? {
    val rawTexts = LinkedHashSet<String>()
    val rawUrls = ArrayList<String>()
    val rowText = if (msgList != null && row >= 0) {
        runCatching { textMethod?.invoke(msgList, row) as? String }.getOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !isPlaceholderTombstoneText(it) }
    } else null
    if (rowText != null) {
        rawUrls.addAll(extractUrlsFromText(rowText))
        rawTexts.add(rowText)
    }
    val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    collectXmaCandidatesRecursive(msg, rawTexts, rawUrls, visited, depth = 0)

    // Deduplicate URLs: unwrap redirects, drop strict prefixes of longer kept URLs
    val distinctUrls = LinkedHashSet<String>()
    for (u in rawUrls.sortedByDescending { it.length }) {
        if (distinctUrls.none { it.startsWith(u) && it.length > u.length }) {
            distinctUrls.add(u)
        }
    }
    val urlList = distinctUrls.toList()
    val urlHosts = urlList.mapNotNull { runCatching { Uri.parse(it).host?.lowercase()?.removePrefix("www.") }.getOrNull() }.toSet()

    // Build clean ordered parts: full rowText first, then full URLs not already inside rowText,
    // then non-redundant caption/title strings (dropping bare domain labels when full URL exists).
    val outParts = ArrayList<String>()
    if (rowText != null) outParts.add(rowText)
    for (u in urlList) {
        if (outParts.none { it.contains(u) }) outParts.add(u)
    }
    val extraCap = 4
    var extras = 0
    for (t in rawTexts) {
        if (extras >= extraCap) break
        val lowHost = t.lowercase().removePrefix("www.").trimEnd('/')
        if (urlHosts.isNotEmpty() && lowHost in urlHosts) continue
        if (outParts.any { it.contains(t) }) continue
        if (isPlaceholderTombstoneText(t)) continue
        outParts.add(t)
        extras++
    }
    if (outParts.isEmpty() && urlList.isEmpty()) return null
    val finalText = outParts.joinToString("\n").ifEmpty { urlList.joinToString("\n") }
    return finalText to urlList
}

internal fun MessengerAntiRecall.buildSnapshotInMemory(msg: Any, msgList: Any? = null, row: Int = -1): MemorySnapshot? {
    val localPaths = LinkedHashSet<String>()
    val downloadUris = LinkedHashSet<String>()
    val json = JSONObject().apply {
        put("ver", appVersionCode)
        put("ts", System.currentTimeMillis())
    }

    when {
        textModel?.msgCls?.isInstance(msg) == true -> {
            val fieldText = (textMsgCharField?.get(msg) as? CharSequence)?.toString()
            val rowText = if (msgList != null && row >= 0) {
                runCatching { textMethod?.invoke(msgList, row) as? String }.getOrNull()
            } else null
            val text = when {
                rowText.isNullOrEmpty() || isPlaceholderTombstoneText(rowText) -> fieldText
                fieldText.isNullOrEmpty() || isPlaceholderTombstoneText(fieldText) -> rowText
                rowText.length > fieldText.length ||
                    (rowText.contains("http") && !fieldText.contains("http")) -> rowText
                else -> fieldText
            }
            if (text.isNullOrEmpty() || isPlaceholderTombstoneText(text)) return null
            json.put("type", TYPE_TEXT)
            json.put("text", text)
            val urls = extractUrlsFromText(text)
            if (urls.isNotEmpty()) {
                json.put("urls", JSONArray(urls))
            }
            textMsgIntField?.let { f ->
                runCatching { f.getInt(msg) }.getOrNull()?.let { json.put("styleInt", it) }
            }
            textMsgBoolField?.let { f ->
                runCatching { f.getBoolean(msg) }.getOrNull()?.let { json.put("flagBool", it) }
            }
        }
        photoModel?.msgCls?.isInstance(msg) == true -> {
            val list = photoMsgListField?.get(msg) as? List<*> ?: return null
            if (list.isEmpty()) return null
            val arr = JSONArray()
            for (item in list) {
                if (item is Parcelable) {
                    collectLocalPaths(item, localPaths)
                    collectDownloadUris(item, downloadUris)
                    marshalParcelableBase64(item)?.let(arr::put)
                }
            }
            if (arr.length() == 0) return null
            json.put("type", TYPE_PHOTO)
            json.put("items", arr)
            json.put("summary", Strings.summaryPhoto(Strings.isVietnamese(resolveAppContext()), arr.length()))
            extractViewOnceMetadataEntries(msg)?.let { json.put("voMeta", it) }
        }
        videoModel?.msgCls?.isInstance(msg) == true -> {
            val vid = videoMsgField?.get(msg) as? Parcelable ?: return null
            collectLocalPaths(vid, localPaths)
            collectDownloadUris(vid, downloadUris)
            val nestedUris = ArrayList<String>()
            val vVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
            collectTamUrisRecursive(vid, nestedUris, vVisited, includeHttp = true)
            for (u in nestedUris) {
                if (!isStaticPlaceholderUrl(u)) downloadUris.add(u)
            }
            val b64 = marshalParcelableBase64(vid) ?: return null
            json.put("type", TYPE_VIDEO)
            json.put("item", b64)
            json.put("summary", Strings.summaryVideo(Strings.isVietnamese(resolveAppContext())))
            extractViewOnceMetadataEntries(msg)?.let { json.put("voMeta", it) }
        }
        audioModel?.msgCls?.isInstance(msg) == true -> {
            val uri = audioMsgUriField?.get(msg) as? Uri
            val dur = audioMsgDurField?.getLong(msg) ?: 0L
            val wave = audioMsgWaveField?.get(msg) as? Parcelable
            if (uri != null) {
                val s = uri.toString()
                extractLocalFilePath(s)?.let(localPaths::add)
                if (isDownloadableUri(s)) downloadUris.add(s)
            }
            json.put("type", TYPE_AUDIO)
            json.put("uri", uri?.toString() ?: "")
            json.put("dur", dur)
            wave?.let { marshalParcelableBase64(it)?.let { b64 -> json.put("wave", b64) } }
            json.put("summary", Strings.summaryVoice(Strings.isVietnamese(resolveAppContext()), dur / 1000))
        }
        docModel?.msgCls?.isInstance(msg) == true -> {
            val list = docMsgListField?.get(msg) as? List<*> ?: return null
            if (list.isEmpty()) return null
            val arr = JSONArray()
            var firstName = ""
            for (item in list) {
                if (item is Parcelable) {
                    collectLocalPaths(item, localPaths)
                    collectDownloadUris(item, downloadUris)
                    if (docDumpedOnce.compareAndSet(false, true)) {
                        val summaryFields = item.javaClass.declaredFields
                            .filter { !Modifier.isStatic(it.modifiers) }
                            .joinToString(" ") { f ->
                                runCatching {
                                    f.isAccessible = true
                                    when (val v = f.get(item)) {
                                        is Uri -> "${f.name}:Uri(${v.scheme ?: "none"},len=${v.toString().length})"
                                        is String -> "${f.name}:Str(len=${v.length},ext=${v.substringAfterLast('.', "").take(8)})"
                                        is Long -> "${f.name}:L=$v"
                                        is Int -> "${f.name}:I=$v"
                                        null -> "${f.name}:null"
                                        else -> "${f.name}:${v.javaClass.simpleName}"
                                    }
                                }.getOrDefault("${f.name}:err")
                            }
                        XposedBridge.log("$TAG: [msgr-ar] doc-dump $summaryFields local=${localPaths.size} dl=${downloadUris.size}")
                    }
                    if (firstName.isEmpty()) {
                        firstName = runCatching {
                            item.javaClass.declaredFields
                                .filter { !Modifier.isStatic(it.modifiers) && it.type == String::class.java }
                                .mapNotNull { f ->
                                    f.isAccessible = true
                                    f.get(item) as? String
                                }
                                .firstOrNull { it.contains('.') && !it.contains('/') }
                                .orEmpty()
                        }.getOrDefault("")
                    }
                    marshalParcelableBase64(item)?.let(arr::put)
                }
            }
            if (arr.length() == 0) return null
            json.put("type", TYPE_DOC)
            json.put("items", arr)
            if (firstName.isNotEmpty()) json.put("firstFileName", firstName)
            json.put("summary", Strings.summaryFile(Strings.isVietnamese(resolveAppContext()), firstName, arr.length()))
        }
        stickerModel?.msgCls?.isInstance(msg) == true -> {
            val stk = stickerMsgField?.get(msg) as? Parcelable
            val strs = JSONArray()
            var hasAnyStr = false
            for (f in stickerMsgStrFields) {
                val s = f.get(msg) as? String
                if (!s.isNullOrEmpty()) hasAnyStr = true
                strs.put(s ?: JSONObject.NULL)
            }
            if (stk == null && !hasAnyStr) return null
            json.put("type", TYPE_STICKER)
            json.put("strs", strs)
            json.put("summary", Strings.summarySticker(Strings.isVietnamese(resolveAppContext())))
            if (stk != null) {
                collectLocalPaths(stk, localPaths)
                collectDownloadUris(stk, downloadUris)
                marshalParcelableBase64(stk)?.let { json.put("item", it) }
            }
            (stickerMsgBoolField?.get(msg) as? Boolean)?.let { json.put("bool", it) }
            (stickerMsgSuperStrField?.get(msg) as? String)?.let { json.put("superStr", it) }
        }
        stickerAssetModel?.msgCls?.isInstance(msg) == true -> {
            val photo = stickerAssetMsgPhotoField?.get(msg) as? Parcelable ?: return null
            collectLocalPaths(photo, localPaths)
            collectDownloadUris(photo, downloadUris)
            val b64 = marshalParcelableBase64(photo) ?: return null
            json.put("type", TYPE_STICKER_ASSET)
            json.put("item", b64)
            (stickerAssetMsgStrField?.get(msg) as? String)?.let { json.put("str", it) }
            json.put("summary", Strings.summarySticker(Strings.isVietnamese(resolveAppContext())))
        }
        xmaModel?.msgCls?.isInstance(msg) == true -> {
            if (xmaDumpedOnce.compareAndSet(false, true)) {
                XposedBridge.log("$TAG: [msgr-ar] xma-dump cls=${msg.javaClass.name} ${formatXmaFieldsSummary(msg)}")
            }
            buildOpenDocSnapshotFromXma(msg, msgList, row)?.let { return it }
            val (finalText, urlList) = extractFullXmaSnapshot(msg, msgList, row) ?: return null
            json.put("type", TYPE_XMA)
            json.put("text", finalText)
            if (urlList.isNotEmpty()) {
                json.put("urls", JSONArray(urlList))
            }
        }
        else -> return null
    }

    return MemorySnapshot(json, localPaths.toList(), downloadUris.toList())
}

internal fun MessengerAntiRecall.buildOpenDocSnapshotFromXma(
    msg: Any,
    msgList: Any?,
    row: Int,
): MemorySnapshot? {
    val ctx = resolveAppContext() ?: return null
    val docUrls = LinkedHashSet<String>()
    val docNames = LinkedHashSet<String>()
    var hasDocIcon = false
    val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())

    fun scanObj(obj: Any?, depth: Int) {
        if (obj == null || depth > 5 || !visited.add(obj)) return
        when (obj) {
            is String -> {
                if (obj.startsWith("ls://circleicon?icon=document")) {
                    hasDocIcon = true
                } else if (obj.startsWith("https://") || obj.startsWith("http://")) {
                    val unwrapped = unwrapFacebookRedirectUrl(obj)
                    val low = unwrapped.lowercase()
                    if ((low.contains("cdn.fbsbx.com") && !low.contains("rsrc.php")) ||
                        DOC_FILE_EXT_REGEX.containsMatchIn(unwrapped.substringBefore('?'))
                    ) {
                        docUrls.add(unwrapped)
                    }
                } else if (!obj.contains('/') && !obj.contains('\\') && obj.length in 3..140 && DOC_FILE_EXT_REGEX.containsMatchIn(obj)) {
                    docNames.add(obj.trim())
                }
                return
            }
            is CharSequence -> {
                val s = obj.toString()
                if (s.startsWith("ls://circleicon?icon=document")) hasDocIcon = true
                else if (!s.contains('/') && !s.contains('\\') && s.length in 3..140 && DOC_FILE_EXT_REGEX.containsMatchIn(s)) {
                    docNames.add(s.trim())
                }
                return
            }
            is Uri -> {
                val s = obj.toString()
                if (s.startsWith("ls://circleicon?icon=document")) hasDocIcon = true
                else if (s.startsWith("http://") || s.startsWith("https://")) {
                    val unwrapped = unwrapFacebookRedirectUrl(s)
                    val low = unwrapped.lowercase()
                    if ((low.contains("cdn.fbsbx.com") && !low.contains("rsrc.php")) ||
                        DOC_FILE_EXT_REGEX.containsMatchIn(unwrapped.substringBefore('?'))
                    ) {
                        docUrls.add(unwrapped)
                    }
                }
                return
            }
            is Iterable<*> -> {
                var i = 0
                for (el in obj) {
                    if (i++ >= 12) break
                    scanObj(el, depth + 1)
                }
                return
            }
            is Array<*> -> {
                for (i in 0 until minOf(obj.size, 12)) scanObj(obj[i], depth + 1)
                return
            }
        }
        val pkg = obj.javaClass.name
        if (obj.javaClass.isPrimitive || pkg.startsWith("java.lang.") || pkg.startsWith("android.graphics.") ||
            pkg.startsWith("android.content.") || pkg.startsWith("android.view.") || pkg.startsWith("android.os.Parcel")
        ) return
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val v = runCatching { f.isAccessible = true; f.get(obj) }.getOrNull() ?: continue
                scanObj(v, depth + 1)
            }
            c = c.superclass
        }
    }

    scanObj(msg, 0)
    var urlSrc = if (docUrls.isNotEmpty()) "xma" else "none"

    // Fallback: pull direct cdn.fbsbx.com URL & ls://circleicon?icon=document from attachment result set
    if ((!hasDocIcon || docUrls.isEmpty()) && msgList != null && row >= 0) {
        runCatching {
            val wrap = coldAttachWrapperMethod ?: return@runCatching
            val w = wrap.invoke(null, msgList, row) ?: return@runCatching
            val attRs = findCqlResultSet(w) ?: w
            val attCls = attRs.javaClass
            val cnt = (attCls.getMethod("getCount").invoke(attRs) as? Int) ?: 0
            if (cnt <= 0) return@runCatching
            val colLimit = runCatching {
                val f = attCls.getDeclaredField("mColumnCount").apply { isAccessible = true }
                (f.get(attRs) as? Number)?.toInt()?.coerceIn(1, 320)
            }.getOrNull() ?: 260
            val strM = attCls.getMethod("getString", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            for (col in 0 until colLimit) {
                val s = try {
                    strM.invoke(attRs, 0, col) as? String
                } catch (_: Throwable) {
                    null
                } ?: continue
                when {
                    s.startsWith("ls://circleicon?icon=document") -> hasDocIcon = true
                    s.startsWith("https://") || s.startsWith("http://") -> {
                        val unwrapped = unwrapFacebookRedirectUrl(s)
                        val low = unwrapped.lowercase()
                        if ((low.contains("cdn.fbsbx.com") && !low.contains("rsrc.php")) ||
                            DOC_FILE_EXT_REGEX.containsMatchIn(unwrapped.substringBefore('?'))
                        ) {
                            if (docUrls.add(unwrapped) && urlSrc == "none") urlSrc = "att"
                        }
                    }
                    !s.contains('/') && !s.contains('\\') && s.length in 3..140 && DOC_FILE_EXT_REGEX.containsMatchIn(s) -> {
                        docNames.add(s.trim())
                    }
                }
            }
        }
    }

    if (!hasDocIcon || docUrls.isEmpty()) return null
    val docUrl = docUrls.firstOrNull { it.lowercase().contains("cdn.fbsbx.com") } ?: docUrls.first()
    val fName = docNames.firstOrNull()
        ?: docUrl.substringAfterLast('/').substringBefore('?').takeIf { it.contains('.') && it.length <= 120 }
        ?: "file.bin"
    val fMime = guessDocMimeFromName(fName)
    val vaultRoot = File(ctx.filesDir, VAULT_DIR)
    val cl = docModel?.msgCls?.classLoader ?: return null
    val dObj = listOf(OPEN_DOC_TEMPLATE_FILE, DOC_TEMPLATE_FILE).firstNotNullOfOrNull { fn ->
        readTemplateJsonWithBackup(vaultRoot, fn)?.takeIf {
            it.optLong("ver", -1L) == appVersionCode && it.optString("item").isNotEmpty()
        }
    } ?: return null
    val dItem = unmarshalParcelableBase64(dObj.optString("item"), DOC_CLS, cl) ?: return null
    val cachedSize = mirroredUriPathCache[docUrl]
        ?.let { File(it).takeIf(File::isFile)?.length() }
        ?: 0L
    rewriteDocTemplateFields(dItem, docUrl, fName, fMime, cachedSize)
    val b64 = (dItem as? Parcelable)?.let { marshalParcelableBase64(it) } ?: return null
    val dJson = JSONObject().apply {
        put("ver", appVersionCode)
        put("ts", System.currentTimeMillis())
        put("type", TYPE_DOC)
        put("items", JSONArray().put(b64))
        put("firstFileName", fName)
        put("summary", Strings.summaryFile(Strings.isVietnamese(resolveAppContext()), fName, 1))
    }
    XposedBridge.log(
        "$TAG: [msgr-ar] open-doc-xma converted src=$urlSrc ext=${fName.substringAfterLast('.', "").take(8)} mime=$fMime"
    )
    return MemorySnapshot(dJson, emptyList(), listOf(docUrl))
}

internal fun MessengerAntiRecall.restoreFromDiskVault(ctx: Context, tombstone: Any, keys: List<String>): Any? {
    val root = File(ctx.filesDir, VAULT_DIR)
    val recDir = File(root, RECORDS_DIR)
    val mediaDir = File(root, MEDIA_DIR)
    if (!recDir.exists()) return null

    val recFile = keys.asSequence()
        .map { File(recDir, "${hashKey(it)}.json") }
        .firstOrNull { it.exists() }
        ?: run {
            // Messenger occasionally bumps a recalled tombstone's sender:epochMs key by +1..+3ms
            // relative to the archived original message. Fall back within a tight window.
            var driftHit: File? = null
            val offsets = intArrayOf(-1, -2, -3, 1, 2, 3)
            for (k in keys) {
                val colon = k.indexOf(':')
                if (colon <= 0 || colon >= k.length - 1) continue
                val sender = k.substring(0, colon)
                val tsStr = k.substring(colon + 1)
                if (tsStr.length != 13 || !tsStr.all { it in '0'..'9' }) continue
                val ts = tsStr.toLongOrNull() ?: continue
                for (dt in offsets) {
                    val f = File(recDir, "${hashKey("$sender:${ts + dt}")}.json")
                    if (f.exists()) {
                        driftHit = f
                        XposedBridge.log("$TAG: [msgr-ar] restoreFromDiskVault drift-hit k=$k dt=${dt}ms")
                        break
                    }
                }
                if (driftHit != null) break
            }
            driftHit
        }
        ?: run {
            XposedBridge.log("$TAG: [msgr-ar] restoreFromDiskVault miss for ${keys.joinToString(",")}")
            return null
        }
    runCatching { recFile.setLastModified(System.currentTimeMillis()) }

    return runCatching {
        val json = JSONObject(recFile.readText(Charsets.UTF_8))
        restoreTamEntries(ctx, mediaDir, json.optJSONObject("tam"))
        val mediaMap = json.optJSONObject("media")
        val remappedPaths = HashMap<String, String>()
        if (mediaMap != null) {
            val it = mediaMap.keys()
            while (it.hasNext()) {
                val origPath = it.next()
                val mirroredName = mediaMap.optString(origPath)
                if (mirroredName.isNotEmpty()) {
                    var mirrored = File(mediaDir, mirroredName)
                    if (!mirrored.exists() && mirroredName.endsWith("_play.mp4")) {
                        val fullSib = File(mediaDir, mirroredName.removeSuffix("_play.mp4") + "_video.mp4")
                        if (fullSib.isFile && fullSib.length() > 0L) mirrored = fullSib
                    }
                    if (mirrored.exists()) {
                        if (isDownloadableUri(origPath)) {
                            remappedPaths[origPath] = mirrored.absolutePath
                        } else {
                            val orig = File(origPath)
                            if (!orig.exists()) {
                                val copiedBack = runCatching {
                                    orig.parentFile?.mkdirs()
                                    mirrored.copyTo(orig, overwrite = true)
                                    true
                                }.getOrDefault(false)
                                if (!copiedBack) {
                                    remappedPaths[origPath] = mirrored.absolutePath
                                }
                            }
                        }
                    }
                }
            }
        }

        val savedVer = json.optLong("ver", -1L)
        val sameVersion = (savedVer <= 0L) || (savedVer == appVersionCode && appVersionCode > 0L)
        val type = json.optString("type")
        val fallbackSummary = json.optString("summary", json.optString("text", ""))

        when (type) {
            TYPE_TEXT, TYPE_XMA -> {
                val baseText = json.optString("text")
                val urlsArr = json.optJSONArray("urls")
                val missingUrls = ArrayList<String>()
                if (urlsArr != null) {
                    for (i in 0 until urlsArr.length()) {
                        val u = urlsArr.optString(i)
                        if (u.isNotEmpty() && !baseText.contains(u)) missingUrls.add(u)
                    }
                }
                val text = when {
                    missingUrls.isEmpty() -> baseText
                    baseText.isEmpty() -> missingUrls.joinToString("\n")
                    else -> baseText + "\n" + missingUrls.joinToString("\n")
                }
                val editsArr = json.optJSONArray("edits")
                if (editsArr != null && editsArr.length() >= 2) {
                    val hist = ArrayList<String>(editsArr.length())
                    for (i in 0 until editsArr.length()) {
                        val v = editsArr.optString(i)
                        if (v.isNotBlank() && !isPlaceholderTombstoneText(v)) {
                            hist.add(stripEditHistoryFormat(v))
                        }
                    }
                    if (hist.size >= 2) {
                        for (k in keys) editHistoryByKey[k] = hist
                    }
                }
                if (text.isNotEmpty() && !isPlaceholderTombstoneText(text)) buildTextMessageFromTombstone(tombstone, text, json) else null
            }
            TYPE_PHOTO -> if (sameVersion) {
                rebuildPhotoMessage(tombstone, json, remappedPaths, keys) ?: run {
                    XposedBridge.log("$TAG: [msgr-ar] restoreFromDiskVault rebuildPhotoMessage failed for ${keys.firstOrNull()}")
                    fallbackText(tombstone, fallbackSummary)
                }
            } else fallbackText(tombstone, fallbackSummary)
            TYPE_VIDEO -> if (sameVersion) {
                rebuildVideoMessage(tombstone, json, remappedPaths, keys) ?: fallbackText(tombstone, fallbackSummary)
            } else fallbackText(tombstone, fallbackSummary)
            TYPE_AUDIO -> if (sameVersion) {
                rebuildAudioMessage(tombstone, json, remappedPaths) ?: fallbackText(tombstone, fallbackSummary)
            } else fallbackText(tombstone, fallbackSummary)
            TYPE_DOC -> if (sameVersion) {
                rebuildDocMessage(tombstone, json, remappedPaths, keys) ?: fallbackText(tombstone, fallbackSummary)
            } else fallbackText(tombstone, fallbackSummary)
            TYPE_STICKER -> rebuildStickerMessage(tombstone, json, sameVersion) ?: fallbackText(tombstone, fallbackSummary)
            TYPE_STICKER_ASSET -> if (sameVersion) {
                rebuildStickerAssetMessage(tombstone, json, remappedPaths) ?: fallbackText(tombstone, fallbackSummary)
            } else fallbackText(tombstone, fallbackSummary)
            else -> fallbackText(tombstone, fallbackSummary)
        }
    }.getOrNull()
}

internal fun MessengerAntiRecall.restoreMirroredMediaIfNeeded(keys: List<String>) {
    val ctx = resolveAppContext() ?: return
    ioExecutor.execute {
        runCatching {
            val root = File(ctx.filesDir, VAULT_DIR)
            val recDir = File(root, RECORDS_DIR)
            val mediaDir = File(root, MEDIA_DIR)
            val recFile = keys.asSequence()
                .map { File(recDir, "${hashKey(it)}.json") }
                .firstOrNull { it.exists() } ?: return@runCatching
            val recObj = JSONObject(recFile.readText(Charsets.UTF_8))
            recObj.optJSONObject("media")?.let { mediaMap ->
                val it = mediaMap.keys()
                while (it.hasNext()) {
                    val origPath = it.next()
                    if (isDownloadableUri(origPath)) continue
                    val mirroredName = mediaMap.optString(origPath)
                    val orig = File(origPath)
                    val mirrored = File(mediaDir, mirroredName)
                    if (!orig.exists() && mirrored.isFile && mirrored.length() > 0L) {
                        orig.parentFile?.mkdirs()
                        mirrored.copyTo(orig, overwrite = true)
                    }
                }
            }
            restoreTamEntries(ctx, mediaDir, recObj.optJSONObject("tam"))
        }
    }
}

internal fun MessengerAntiRecall.fallbackText(tombstone: Any, summary: String): Any? =
    if (summary.isNotEmpty()) buildTextMessageFromTombstone(tombstone, summary) else null

internal fun MessengerAntiRecall.copyBaseBuilderFields(tombstone: Any, targetBuilder: Any): Boolean {
    return runCatching {
        val srcBuilder = toBuilderMethod?.invoke(tombstone) ?: return false
        for (f in baseBuilderFields) {
            runCatching { f.set(targetBuilder, f.get(srcBuilder)) }
        }
        sanitizeBuilderMetadataMaps(targetBuilder, stripSpannable = true)
        true
    }.getOrDefault(false)
}

internal fun MessengerAntiRecall.hasSpannableField(cls: Class<*>): Boolean =
    spannableClassCache.getOrPut(cls) {
        cls.declaredFields.any { f ->
            !Modifier.isStatic(f.modifiers) && Spannable::class.java.isAssignableFrom(f.type)
        }
    }

internal fun MessengerAntiRecall.sanitizeBuilderMetadataMaps(builder: Any, stripSpannable: Boolean) {
    val uKey = unsentMetaKey
    val dKey = deletedMetaKey
    for (f in baseBuilderMapFields) {
        val raw = runCatching { f.get(builder) as? Map<*, *> }.getOrNull() ?: continue
        val cleaned = HashMap<Any?, Any?>(raw.size)
        for ((k, v) in raw) {
            if (k != null && (
                    (uKey != null && (k === uKey || k == uKey)) ||
                        (dKey != null && (k === dKey || k == dKey))
                    )
            ) {
                continue
            }
            if (stripSpannable && v != null && hasSpannableField(v.javaClass)) {
                continue
            }
            cleaned[k] = v
        }
        runCatching { f.set(builder, cleaned) }
    }
}

internal fun MessengerAntiRecall.buildTextMessageFromTombstone(
    tombstone: Any,
    text: String,
    json: JSONObject? = null,
): Any? {
    val model = textModel ?: return null
    val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
    if (!copyBaseBuilderFields(tombstone, builder)) return null
    val bChar = textBuilderCharField ?: return null
    val buildM = model.buildMethod ?: return null
    return runCatching {
        val isEmojiOnly = json?.optBoolean("flagBool", false) == true
        bChar.set(builder, if (isEmojiOnly) text else applyPrefix(text))
        if (json != null && json.has("styleInt") && !json.isNull("styleInt")) {
            textBuilderIntField?.setInt(builder, json.optInt("styleInt"))
        }
        if (json != null && json.has("flagBool") && !json.isNull("flagBool")) {
            textBuilderBoolField?.setBoolean(builder, json.optBoolean("flagBool"))
        }
        buildM.invoke(builder)
    }.getOrNull()
}

internal fun MessengerAntiRecall.remapMediaUrisOnObject(obj: Any, remappedPaths: Map<String, String>) {
    if (remappedPaths.isEmpty()) return
    for (f in obj.javaClass.declaredFields) {
        if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
        runCatching {
            f.isAccessible = true
            when (val v = f.get(obj)) {
                is String -> remappedPaths[v]?.let { mirrored ->
                    f.set(obj, Uri.fromFile(File(mirrored)).toString())
                }
                is Uri -> remappedPaths[v.toString()]?.let { mirrored ->
                    f.set(obj, Uri.fromFile(File(mirrored)))
                }
                else -> Unit
            }
        }
    }
}

internal fun MessengerAntiRecall.rebuildPhotoMessage(
    tombstone: Any,
    json: JSONObject,
    remappedPaths: Map<String, String>,
    cacheKeys: List<String> = emptyList(),
): Any? {
    val model = photoModel ?: return null
    val bList = photoBuilderListField ?: return null
    val buildM = model.buildMethod ?: return null
    val copyOf = immutableListCopyOf ?: return null
    val cl = model.msgCls.classLoader ?: return null
    val arr = json.optJSONArray("items") ?: return null
    val items = ArrayList<Any>(arr.length())
    for (i in 0 until arr.length()) {
        unmarshalParcelableBase64(arr.optString(i), PHOTO_CLS, cl)?.let { item ->
            if (cacheKeys.isNotEmpty()) {
                for (f in item.javaClass.declaredFields) {
                    if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                    val s = runCatching {
                        f.isAccessible = true
                        when (val v = f.get(item)) {
                            is String -> v
                            is Uri -> v.toString()
                            else -> null
                        }
                    }.getOrNull() ?: continue
                    if (s.contains(".tam-attachment/") || s.startsWith("https://") || s.startsWith("http://")) {
                        photoUriToCacheKeys.getOrPut(s) { ConcurrentHashMap.newKeySet() }.addAll(cacheKeys)
                    }
                }
            }
            remapMediaUrisOnObject(item, remappedPaths)
            items.add(item)
        }
    }
    if (items.isEmpty()) return null
    val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
    if (!copyBaseBuilderFields(tombstone, builder)) return null
    restoreViewOnceMetadataToBuilder(builder, json, cl)
    return runCatching {
        bList.set(builder, copyOf.invoke(null, items))
        buildM.invoke(builder)
    }.getOrNull()
}

internal fun MessengerAntiRecall.rebuildVideoMessage(
    tombstone: Any,
    json: JSONObject,
    remappedPaths: Map<String, String>,
    cacheKeys: List<String> = emptyList(),
): Any? {
    val model = videoModel ?: return null
    val bField = videoBuilderField ?: return null
    val buildM = model.buildMethod ?: return null
    val cl = model.msgCls.classLoader ?: return null
    val vid = unmarshalParcelableBase64(json.optString("item"), VIDEO_CLS, cl) ?: return null
    if (cacheKeys.isNotEmpty()) {
        for (k in remappedPaths.keys) {
            if (k.contains(".tam-attachment/") || isLikelyVideoCdnUrl(k)) {
                videoUriToCacheKeys.getOrPut(k) { ConcurrentHashMap.newKeySet() }.addAll(cacheKeys)
            }
        }
    }
    val effectiveRemap = if (remappedPaths.keys.any { it.contains(".tam-attachment/") }) {
        val ctx = resolveAppContext()
        if (ctx != null) {
            val mediaDir = File(File(ctx.filesDir, VAULT_DIR), MEDIA_DIR)
            val updated = HashMap(remappedPaths)
            for (k in remappedPaths.keys) {
                if (!k.contains(".tam-attachment/")) continue
                val prevFile = File(updated[k] ?: "")
                val prevLen = prevFile.length()
                val prevWasPlay = prevFile.name.endsWith("_play.mp4")
                val exoRes = tryAssembleExoVideoToVault(ctx, mediaDir, k) ?: continue
                val (name, isComplete) = exoRes
                val f = File(mediaDir, name)
                if (!f.isFile || f.length() <= 0L) continue
                if (!isComplete) {
                    val ageMs = latestExoChunkAgeMs(ctx, k)
                    val activeWindowMs = 20_000L
                    // Keep msys:// live only while ExoPlayer is actively downloading chunks (<20s idle).
                    // After restart/idle on a recalled E2EE video, MSYS deletes the attachment metadata
                    // (MCAMailboxAdvancedCryptoTransportMediaErrorDomain Code=3), so we must fall back
                    // to the clamped local _play.mp4 instead of leaving a dead msys:// URI.
                    if (ageMs != null && ageMs < activeWindowMs) {
                        updated.remove(k)
                        if (activeExoRefreshKeys.add(k)) {
                            val waitMs = (activeWindowMs - ageMs + 1_000L).coerceIn(2_000L, activeWindowMs)
                            pumpExecutor.schedule({
                                ioExecutor.execute {
                                    try {
                                        val next = tryAssembleExoVideoToVault(ctx, mediaDir, k)
                                        if (next != null) {
                                            val nf = File(mediaDir, next.first)
                                            if (next.second || nf.length() > f.length() || (latestExoChunkAgeMs(ctx, k) ?: activeWindowMs) >= activeWindowMs) {
                                                videoUriToCacheKeys.remove(k)?.let { linked ->
                                                    evictLiveCache(linked.toList())
                                                }
                                                evictLiveCache(cacheKeys)
                                            }
                                        }
                                    } finally {
                                        activeExoRefreshKeys.remove(k)
                                    }
                                }
                            }, waitMs, TimeUnit.MILLISECONDS)
                        }
                        continue
                    }
                }
                updated[k] = f.absolutePath
                if (isComplete && (prevWasPlay || prevLen == 0L) && cacheKeys.isNotEmpty()) {
                    updateVaultVideoRecordMedia(ctx, k, name, cacheKeys)
                }
                if (f.length() > prevLen || (isComplete && prevWasPlay)) {
                    XposedBridge.log("$TAG: [msgr-ar] exo-video refresh name=$name bytes=${f.length()} prev=$prevLen full=$isComplete")
                }
            }
            updated
        } else remappedPaths
    } else remappedPaths
    val rwVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    val remappedLocalMp4 = remapMediaUrisRecursive(vid, effectiveRemap, rwVisited)
    if (remappedLocalMp4) {
        val mpdVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        stripDashManifestRecursive(vid, mpdVisited)
        val localMp4Path = effectiveRemap.values.firstOrNull { it.lowercase().endsWith(".mp4") && File(it).isFile }
        val realDurMs = localMp4Path?.let { parseMp4DurationMs(File(it)) } ?: 0L
        val prevDurMs = readParcelHeadDurationMs(vid, allowZero = true) ?: -1L
        val durRw = resetStaleVideoDuration(vid, realDurMs)
        if (durRw > 0) {
            XposedBridge.log("$TAG: [msgr-ar] video-dur-fix prev=$prevDurMs durMs=$realDurMs rw=$durRw")
        }
    }
    val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
    if (!copyBaseBuilderFields(tombstone, builder)) return null
    restoreViewOnceMetadataToBuilder(builder, json, cl)
    return runCatching {
        bField.set(builder, vid)
        buildM.invoke(builder)
    }.getOrNull()
}

internal fun MessengerAntiRecall.serializeViewOnceMetadataValue(v: Any): JSONObject? {
    var enumCls: String? = null
    var enumName: String? = null
    var intVal: Int? = null
    var boolVal = false
    for (f in v.javaClass.declaredFields) {
        if (Modifier.isStatic(f.modifiers)) continue
        f.isAccessible = true
        val fv = runCatching { f.get(v) }.getOrNull()
        when {
            f.type.isEnum -> {
                enumCls = f.type.name
                enumName = (fv as? Enum<*>)?.name
            }
            f.type == java.lang.Integer::class.java || f.type == Int::class.javaPrimitiveType -> {
                intVal = (fv as? Number)?.toInt()
            }
            f.type == Boolean::class.javaPrimitiveType || f.type == java.lang.Boolean::class.java -> {
                boolVal = (fv as? Boolean) ?: false
            }
        }
    }
    if (enumCls == null || enumName == null) return null
    val out = JSONObject().apply {
        put("valCls", v.javaClass.name)
        put("enumCls", enumCls)
        put("enumName", enumName)
        if (intVal != null) put("intVal", intVal)
        put("boolVal", boolVal)
    }
    XposedBridge.log("$TAG: [msgr-ar] captured View-Once metadata (cls=${v.javaClass.simpleName}, enum=$enumName, int=$intVal, bool=$boolVal)")
    return out
}

internal fun MessengerAntiRecall.extractViewOnceMetadataEntries(msg: Any): JSONObject? {
    val key = viewOnceMetaKey ?: return null
    val mapField = baseMsgMapField ?: return null
    val raw = runCatching { mapField.get(msg) as? Map<*, *> }.getOrNull() ?: return null
    val v = raw[key] ?: return null
    return serializeViewOnceMetadataValue(v)
}

internal fun MessengerAntiRecall.extractColdStartViewOnceMeta(
    attWrap: Any?,
    msgList: Any,
    row: Int,
    isE2ee: Boolean,
): JSONObject? {
    val m = viewOnceMetaExtractorMethod ?: return null
    val tk = lastThreadKeyById.entries.firstOrNull { (k, _) ->
        if (isE2ee) k < E2EE_THREAD_ID_CUTOFF else k >= E2EE_THREAD_ID_CUTOFF
    }?.value ?: lastThreadKeyById.values.firstOrNull() ?: return null
    return runCatching {
        val ctor = m.declaringClass.declaredConstructors.firstOrNull { c ->
            c.parameterCount == 1 && c.parameterTypes[0].isAssignableFrom(tk.javaClass)
        }?.apply { isAccessible = true } ?: return@runCatching null
        val inst = ctor.newInstance(tk)
        val res = m.invoke(inst, attWrap, msgList, null, null, null, null, null, row) ?: return@runCatching null
        serializeViewOnceMetadataValue(res)
    }.getOrNull()
}

internal fun MessengerAntiRecall.restoreViewOnceMetadataToBuilder(builder: Any, json: JSONObject, cl: ClassLoader) {
    val obj = json.optJSONObject("voMeta") ?: return
    val keyObj = viewOnceMetaKey ?: return
    val mapField = baseBuilderMapFields.firstOrNull() ?: return
    runCatching {
        val valCls = Class.forName(obj.optString("valCls"), false, cl)
        val enumCls = Class.forName(obj.optString("enumCls"), false, cl)
        val enumName = obj.optString("enumName")
        val enumConst = enumCls.enumConstants?.firstOrNull { (it as? Enum<*>)?.name == enumName } ?: return
        val intObj: Any? = if (obj.has("intVal") && !obj.isNull("intVal")) Integer.valueOf(obj.optInt("intVal")) else null
        val boolVal = obj.optBoolean("boolVal", false)
        val ctor = valCls.declaredConstructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 3 &&
                p[0].isEnum &&
                (p[1] == java.lang.Integer::class.java || p[1] == Int::class.javaPrimitiveType) &&
                (p[2] == Boolean::class.javaPrimitiveType || p[2] == java.lang.Boolean::class.java)
        }?.apply { isAccessible = true } ?: return
        val valObj = ctor.newInstance(enumConst, intObj, boolVal)
        val existing = mapField.get(builder) as? Map<*, *>
        val mutable = HashMap<Any?, Any?>()
        if (existing != null) mutable.putAll(existing)
        mutable[keyObj] = valObj
        mapField.set(builder, mutable)
        XposedBridge.log("$TAG: [msgr-ar] restored View-Once metadata (enum=$enumName, int=$intObj, bool=$boolVal)")
    }
}

internal fun MessengerAntiRecall.updateVaultVideoRecordMedia(
    ctx: Context,
    uriKey: String,
    fileName: String,
    cacheKeys: List<String>,
) {
    if (cacheKeys.isEmpty() || uriKey.isEmpty() || fileName.isEmpty()) return
    val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
    recordIoExecutor.execute {
        for (ck in cacheKeys) {
            runCatching {
                val rf = File(recDir, "${hashKey(ck)}.json")
                if (!rf.isFile) return@runCatching
                val doc = JSONObject(rf.readText(Charsets.UTF_8))
                val m = doc.optJSONObject("media") ?: JSONObject().also { doc.put("media", it) }
                if (m.optString(uriKey) != fileName) {
                    m.put(uriKey, fileName)
                    val tmp = File(recDir, "${rf.name}.tmp")
                    tmp.writeText(doc.toString(), Charsets.UTF_8)
                    if (!tmp.renameTo(rf)) {
                        tmp.copyTo(rf, overwrite = true)
                        tmp.delete()
                    }
                }
            }
        }
    }
}

internal fun MessengerAntiRecall.rebuildAudioMessage(
    tombstone: Any,
    json: JSONObject,
    remappedPaths: Map<String, String>,
): Any? {
    val model = audioModel ?: return null
    val bUri = audioBuilderUriField ?: return null
    val bDur = audioBuilderDurField
    val bWave = audioBuilderWaveField
    val buildM = model.buildMethod ?: return null
    val cl = model.msgCls.classLoader ?: return null
    var uriStr = json.optString("uri")
    if (uriStr.isEmpty()) return null
    remappedPaths[uriStr]?.let { mirrored ->
        uriStr = Uri.fromFile(File(mirrored)).toString()
    } ?: extractLocalFilePath(uriStr)?.let { origPath ->
        remappedPaths[origPath]?.let { mirrored ->
            uriStr = Uri.fromFile(File(mirrored)).toString()
        }
    }
    val uri = Uri.parse(uriStr)
    val dur = json.optLong("dur", 0L)
    val wave = json.optString("wave").takeIf { it.isNotEmpty() }?.let {
        unmarshalParcelableBase64(it, WAVEFORM_CLS, cl)
    }
    val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
    if (!copyBaseBuilderFields(tombstone, builder)) return null
    return runCatching {
        bUri.set(builder, uri)
        bDur?.setLong(builder, dur)
        if (wave != null) bWave?.set(builder, wave)
        buildM.invoke(builder)
    }.getOrNull()
}

internal fun MessengerAntiRecall.rebuildDocMessage(
    tombstone: Any,
    json: JSONObject,
    remappedPaths: Map<String, String>,
    cacheKeys: List<String> = emptyList(),
): Any? {
    val model = docModel ?: return null
    val bList = docBuilderListField ?: return null
    val buildM = model.buildMethod ?: return null
    val copyOf = immutableListCopyOf ?: return null
    val cl = model.msgCls.classLoader ?: return null
    val arr = json.optJSONArray("items") ?: return null
    resolveAppContext()?.let { ctx -> persistDocTemplateIfNeeded(ctx, json, cacheKeys.firstOrNull()) }
    val items = ArrayList<Any>(arr.length())
    val hintExt = json.optString("firstFileName")
        .substringAfterLast('.', "")
        .lowercase()
        .takeIf { it.isNotEmpty() && it.length <= 12 }
    var rwCount = 0
    var lastSize = -1L
    for (i in 0 until arr.length()) {
        unmarshalParcelableBase64(arr.optString(i), DOC_CLS, cl)?.let { item ->
            var localSize = 0L
            for (f in item.javaClass.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val s = runCatching {
                    f.isAccessible = true
                    when (val v = f.get(item)) {
                        is String -> v
                        is Uri -> v.toString()
                        else -> null
                    }
                }.getOrNull() ?: continue
                remappedPaths[s]?.let { path ->
                    val lf = File(path)
                    if (lf.isFile && lf.length() > 0L) {
                        localSize = lf.length()
                    }
                }
                if (s.contains(".tam-attachment/") || s.startsWith("https://") || s.startsWith("http://")) {
                    if (cacheKeys.isNotEmpty()) {
                        docUriToCacheKeys.getOrPut(s) { ConcurrentHashMap.newKeySet() }.addAll(cacheKeys)
                    }
                    if (s.contains(".tam-attachment/") && !remappedPaths.containsKey(s)) {
                        resolveAppContext()?.let { ctx ->
                            scheduleE2eeFullDownload(ctx, s, delayMs = 1_000L, isDoc = true, docExt = hintExt)
                        }
                    }
                }
            }
            if (remappedPaths.isNotEmpty()) {
                remapMediaUrisOnObject(item, remappedPaths)
                if (localSize > 0L) {
                    for (f in item.javaClass.declaredFields) {
                        if (!Modifier.isStatic(f.modifiers) && f.type == Long::class.javaPrimitiveType) {
                            runCatching {
                                f.isAccessible = true
                                f.setLong(item, localSize)
                                lastSize = localSize
                            }
                        }
                    }
                }
                rwCount++
            }
            items.add(item)
        }
    }
    if (rwCount > 0) {
        XposedBridge.log("$TAG: [msgr-ar] doc-fix k=${cacheKeys.firstOrNull()} remapped=$rwCount/${items.size} size=$lastSize")
    }
    if (items.isEmpty()) return null
    val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
    if (!copyBaseBuilderFields(tombstone, builder)) return null
    restoreViewOnceMetadataToBuilder(builder, json, cl)
    return runCatching {
        bList.set(builder, copyOf.invoke(null, items))
        buildM.invoke(builder)
    }.getOrNull()
}

internal fun MessengerAntiRecall.rebuildStickerMessage(
    tombstone: Any,
    json: JSONObject,
    sameVersion: Boolean,
): Any? {
    val model = stickerModel ?: return null
    val buildM = model.buildMethod ?: return null
    val cl = model.msgCls.classLoader ?: return null
    val stk = if (sameVersion) {
        json.optString("item").takeIf { it.isNotEmpty() }?.let {
            unmarshalParcelableBase64(it, STICKER_CLS, cl)
        }
    } else {
        null
    }
    val strs = json.optJSONArray("strs")
    var hasAnyStr = false
    if (strs != null) {
        for (i in 0 until strs.length()) {
            if (!strs.isNull(i) && strs.optString(i).isNotEmpty()) {
                hasAnyStr = true
                break
            }
        }
    }
    if (stk == null && !hasAnyStr) return null
    val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
    if (!copyBaseBuilderFields(tombstone, builder)) return null
    return runCatching {
        if (stk != null) {
            stickerBuilderField?.set(builder, stk)
        }
        if (strs != null) {
            for (i in 0 until minOf(strs.length(), stickerBuilderStrFields.size)) {
                if (!strs.isNull(i)) {
                    stickerBuilderStrFields[i].set(builder, strs.optString(i))
                }
            }
        }
        if (json.has("bool") && !json.isNull("bool")) {
            stickerBuilderBoolField?.set(builder, json.optBoolean("bool"))
        }
        if (json.has("superStr") && !json.isNull("superStr")) {
            stickerBuilderSuperStrField?.set(builder, json.optString("superStr"))
        }
        buildM.invoke(builder)
    }.getOrNull()
}

internal fun MessengerAntiRecall.rebuildStickerAssetMessage(
    tombstone: Any,
    json: JSONObject,
    remappedPaths: Map<String, String>,
): Any? {
    val model = stickerAssetModel ?: return null
    val bPhoto = stickerAssetBuilderPhotoField ?: return null
    val buildM = model.buildMethod ?: return null
    val cl = model.msgCls.classLoader ?: return null
    val photo = unmarshalParcelableBase64(json.optString("item"), PHOTO_CLS, cl) ?: return null
    remapMediaUrisOnObject(photo, remappedPaths)
    val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
    if (!copyBaseBuilderFields(tombstone, builder)) return null
    return runCatching {
        bPhoto.set(builder, photo)
        json.optString("str").takeIf { it.isNotEmpty() }?.let { s ->
            stickerAssetBuilderStrField?.set(builder, s)
        }
        buildM.invoke(builder)
    }.getOrNull()
}

// ------------------------------------------------------------------------------------------
// Parcel & Local Media Helpers
// ------------------------------------------------------------------------------------------

internal fun MessengerAntiRecall.marshalParcelableBase64(p: Parcelable): String? {
    val parcel = Parcel.obtain()
    return try {
        p.writeToParcel(parcel, 0)
        Base64.encodeToString(parcel.marshall(), Base64.NO_WRAP)
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] marshalParcelableBase64 failed (${p.javaClass.simpleName}): $t")
        null
    } finally {
        parcel.recycle()
    }
}

internal fun MessengerAntiRecall.unmarshalParcelableBase64(b64: String, className: String, cl: ClassLoader): Any? {
    if (b64.isEmpty()) return null
    val parcel = Parcel.obtain()
    return try {
        val bytes = Base64.decode(b64, Base64.NO_WRAP)
        parcel.unmarshall(bytes, 0, bytes.size)
        parcel.setDataPosition(0)
        val cls = Class.forName(className, false, cl)
        @Suppress("UNCHECKED_CAST")
        val creator = cls.getField("CREATOR").get(null) as Parcelable.Creator<Any>
        creator.createFromParcel(parcel)
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] unmarshalParcelableBase64 failed ($className): $t")
        null
    } finally {
        parcel.recycle()
    }
}

internal fun MessengerAntiRecall.isDownloadableUri(raw: String): Boolean =
    raw.startsWith("msys://") || raw.startsWith("content://") || raw.startsWith("https://") || raw.startsWith("http://")

internal fun MessengerAntiRecall.collectDownloadUris(obj: Any, out: MutableSet<String>) {
    for (f in obj.javaClass.declaredFields) {
        if (Modifier.isStatic(f.modifiers)) continue
        runCatching {
            f.isAccessible = true
            when (val v = f.get(obj)) {
                is Uri -> v.toString().takeIf({ isDownloadableUri(it) })?.let(out::add)
                is String -> v.takeIf({ isDownloadableUri(it) })?.let(out::add)
                else -> Unit
            }
        }
    }
}

internal fun MessengerAntiRecall.mirrorUriToVault(
    ctx: Context,
    mediaDir: File,
    uriStr: String,
    isVideo: Boolean = false,
    docExt: String? = null,
): String? {
    var httpConn: HttpURLConnection? = null
    return runCatching {
        val hash = hashKey(uriStr).take(24)
        val rawTail = uriStr.substringAfterLast('/').substringBefore('?')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_").takeLast(40).ifEmpty { "bin" }
        val safeDocExt = docExt?.lowercase()?.replace(Regex("[^a-z0-9]"), "")?.take(12)?.takeIf { it.isNotEmpty() }
        val safeTail = if (safeDocExt != null && !rawTail.contains('.')) "${rawTail}.$safeDocExt" else rawTail
        val dstName = "${hash}_$safeTail"
        val dst = File(mediaDir, dstName)
        if (dst.isFile && dst.length() > 0L) return@runCatching dstName
        val tmp = File(mediaDir, "$dstName.tmp")
        val isHttp = uriStr.startsWith("https://") || uriStr.startsWith("http://")
        val isLarge = isVideo || safeDocExt != null
        var existing = if (isHttp && isLarge && tmp.isFile) tmp.length() else 0L
        if (existing > MAX_SINGLE_MEDIA_BYTES) {
            tmp.delete()
            existing = 0L
        }
        var total = existing
        var expectedTotal = -1L
        val buf = ByteArray(if (isLarge) 64 * 1024 else 16 * 1024)
        var append = false
        val input = if (isHttp) {
            val conn = (URL(uriStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = if (isLarge) 45_000 else 20_000
                instanceFollowRedirects = true
                if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
            }
            httpConn = conn
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_PARTIAL && existing > 0L) {
                append = true
                val cr = conn.getHeaderField("Content-Range") // bytes start-end/total
                expectedTotal = cr?.substringAfter('/')?.toLongOrNull() ?: -1L
            } else if (code in 200..299) {
                existing = 0L
                total = 0L
                expectedTotal = conn.contentLengthLong
            } else if (code == 416 && existing > 0L) {
                // Range already complete
                if (tmp.renameTo(dst)) return@runCatching dstName
                return@runCatching null
            } else {
                return@runCatching null
            }
            conn.inputStream
        } else {
            existing = 0L
            total = 0L
            ctx.contentResolver.openInputStream(Uri.parse(uriStr)) ?: return@runCatching null
        }
        input.use { ins ->
            java.io.FileOutputStream(tmp, append).use { outs ->
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_SINGLE_MEDIA_BYTES) {
                        tmp.delete()
                        return@runCatching null
                    }
                    outs.write(buf, 0, n)
                }
            }
        }
        val lengthOk = expectedTotal <= 0L || total >= expectedTotal
        if (total > 0L && lengthOk && tmp.renameTo(dst)) {
            dstName
        } else {
            // Keep .tmp for Range resume on large HTTP videos/docs; remove on non-large or complete failure
            if (!isHttp || !isLarge) tmp.delete()
            null
        }
    }.also {
        runCatching { httpConn?.disconnect() }
    }.getOrNull()
}

internal fun MessengerAntiRecall.collectLocalPaths(obj: Any, out: MutableSet<String>) {
    for (f in obj.javaClass.declaredFields) {
        if (Modifier.isStatic(f.modifiers)) continue
        runCatching {
            f.isAccessible = true
            when (val v = f.get(obj)) {
                is Uri -> extractLocalFilePath(v.toString())?.let(out::add)
                is String -> extractLocalFilePath(v)?.let(out::add)
                else -> Unit
            }
        }
    }
}

internal fun MessengerAntiRecall.extractLocalFilePath(raw: String): String? {
    if (raw.isEmpty()) return null
    val path = when {
        raw.startsWith("file://") -> Uri.parse(raw).path ?: return null
        raw.startsWith("/data/") || raw.startsWith("/storage/") -> raw
        else -> return null
    }
    val f = File(path)
    return if (f.isFile && f.canRead() && f.length() in 1..MAX_SINGLE_MEDIA_BYTES) path else null
}

internal fun MessengerAntiRecall.mirrorLocalFile(mediaDir: File, origPath: String): String? {
    return runCatching {
        val src = File(origPath)
        val srcLen = src.length()
        if (!src.isFile || !src.canRead() || srcLen !in 1..MAX_SINGLE_MEDIA_BYTES) return null
        if (src.parentFile?.absolutePath == mediaDir.absolutePath) return src.name
        val safeName = src.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").takeLast(48)
        val dstName = "${hashKey(origPath).take(24)}_$safeName"
        val dst = File(mediaDir, dstName)
        if (!dst.exists() || dst.length() != srcLen) {
            val tmp = File(mediaDir, "$dstName.tmp-${Thread.currentThread().id}")
            try {
                src.copyTo(tmp, overwrite = true)
                if (!tmp.renameTo(dst)) {
                    tmp.copyTo(dst, overwrite = true)
                    tmp.delete()
                }
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
        }
        if (dst.isFile && dst.length() > 0L) dstName else null
    }.getOrNull()
}

internal fun MessengerAntiRecall.schedulePrune(root: File, force: Boolean = false) {
    val now = System.currentTimeMillis()
    if (!force && now - lastPruneMs.get() < PRUNE_INTERVAL_MS) return
    if (!pruneScheduled.compareAndSet(false, true)) return
    lastPruneMs.set(now)
    try {
        val recDir = File(root, RECORDS_DIR)
        val mediaDir = File(root, MEDIA_DIR)

        // Configurable age-based auto-delete for recalled media records and mirrored files
        val maxAgeDays = HookPrefs.int(Prefs.MESSENGER_ANTI_RECALL_AUTO_DELETE_DAYS, 0)
            .coerceIn(0, Prefs.AUTO_DELETE_MAX_DAYS)
        if (maxAgeDays > 0) {
            val cutoffMs = now - maxAgeDays * 86_400_000L
            var deletedRecordCount = 0
            var deletedMediaCount = 0
            val deletedPaths = HashSet<String>()

            fun deleteMirroredFile(name: String) {
                if (name.isEmpty()) return
                val f = File(mediaDir, name)
                if (f.isFile && runCatching { f.delete() }.getOrDefault(false)) {
                    deletedPaths.add(f.absolutePath)
                    deletedMediaCount++
                }
                if (name.endsWith("_play.mp4")) {
                    val sib = File(mediaDir, name.removeSuffix("_play.mp4") + "_video.mp4")
                    if (sib.isFile && runCatching { sib.delete() }.getOrDefault(false)) {
                        deletedPaths.add(sib.absolutePath)
                        deletedMediaCount++
                    }
                } else if (name.endsWith("_video.mp4")) {
                    val sib = File(mediaDir, name.removeSuffix("_video.mp4") + "_play.mp4")
                    if (sib.isFile && runCatching { sib.delete() }.getOrDefault(false)) {
                        deletedPaths.add(sib.absolutePath)
                        deletedMediaCount++
                    }
                }
            }

            recDir.listFiles()?.forEach { recFile ->
                if (!recFile.isFile || !recFile.name.endsWith(".json")) return@forEach
                val obj = runCatching { JSONObject(recFile.readText(Charsets.UTF_8)) }.getOrNull() ?: return@forEach
                val type = obj.optString("type")
                val mediaObj = obj.optJSONObject("media")
                val tamObj = obj.optJSONObject("tam")
                val isMedia = type in MEDIA_RECORD_TYPES ||
                    (mediaObj != null && mediaObj.length() > 0) ||
                    (tamObj != null && tamObj.length() > 0)
                if (!isMedia) return@forEach
                val ts = obj.optLong("ts", 0L).takeIf { it > 0L } ?: recFile.lastModified()
                if (ts in 1L until cutoffMs) {
                    mediaObj?.let { m ->
                        val it = m.keys()
                        while (it.hasNext()) {
                            deleteMirroredFile(m.optString(it.next()))
                        }
                    }
                    tamObj?.let { t ->
                        val it = t.keys()
                        while (it.hasNext()) {
                            t.optJSONObject(it.next())?.optString("file")?.let(::deleteMirroredFile)
                        }
                    }
                    if (runCatching { recFile.delete() }.getOrDefault(false)) {
                        vaultKeyTypes.remove(recFile.nameWithoutExtension)
                        deletedRecordCount++
                    }
                }
            }

            mediaDir.listFiles()?.forEach { f ->
                if (!f.isFile) return@forEach
                if (f.lastModified() in 1L until cutoffMs) {
                    if (runCatching { f.delete() }.getOrDefault(false)) {
                        deletedPaths.add(f.absolutePath)
                        deletedMediaCount++
                    }
                }
            }

            if (deletedPaths.isNotEmpty()) {
                mirroredUriPathCache.entries.removeIf { it.value in deletedPaths }
            }
            if (deletedRecordCount > 0 || deletedMediaCount > 0) {
                XposedBridge.log(
                    "$TAG: [msgr-ar] auto-delete (>${maxAgeDays}d): removed $deletedRecordCount media record(s) and $deletedMediaCount media file(s)"
                )
            }
        }

        val records = recDir.listFiles()?.sortedBy { it.lastModified() }.orEmpty()
        if (records.size > MAX_DISK_RECORDS) {
            for (i in 0 until (records.size - MAX_DISK_RECORDS)) {
                records[i].delete()
            }
        }
        val mediaFiles = mediaDir.listFiles()?.sortedBy { it.lastModified() }.orEmpty()
        var totalBytes = mediaFiles.sumOf { it.length() }
        var idx = 0
        while (totalBytes > MAX_TOTAL_MEDIA_BYTES && idx < mediaFiles.size) {
            val f = mediaFiles[idx++]
            totalBytes -= f.length()
            f.delete()
        }
    } finally {
        pruneScheduled.set(false)
    }
}
