package dhp.tpl.groupstickerfix

import android.content.Context
import android.net.Uri
import android.os.Parcel
import android.os.Parcelable
import android.util.Base64
import de.robv.android.xposed.XposedBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.URL
import java.util.Collections

/**
 * Version-tagged .bak-backed template persistence, attach_type_meta learning, and cold-start row extractors.
 */
private val lastSeedReportMs = java.util.concurrent.atomic.AtomicLong(0L)
private val seedReportInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

internal fun MessengerAntiRecall.hasReportedSeeds(): Boolean = lastSeedReportMs.get() > 0L

internal fun MessengerAntiRecall.reportSeedStatusAsync(ctx: Context?) {
    val appCtx = ctx?.applicationContext ?: ctx ?: return
    val now = System.currentTimeMillis()
    val prev = lastSeedReportMs.get()
    if (prev > 0L && now - prev < 1_000L) return
    if (!seedReportInFlight.compareAndSet(false, true)) return
    Thread({
        try {
            runCatching {
                val root = File(appCtx.filesDir, VAULT_DIR)
                val pumpDoc = readTemplateJsonWithBackup(root, PUMP_TEMPLATE_FILE)
                fun hasFile(fn: String): Boolean {
                    val p = File(root, fn)
                    if (p.isFile && p.length() > 2L) return true
                    val b = File(root, "$fn.bak")
                    return b.isFile && b.length() > 2L
                }
                val seeds = JSONObject().apply {
                    put("pump_e2ee", pumpDoc?.has("e2ee") == true)
                    put("pump_open", pumpDoc?.has("open") == true)
                    put("photo_e2ee", hasFile(PHOTO_TEMPLATE_FILE))
                    put("photo_open", hasFile(OPEN_PHOTO_TEMPLATE_FILE))
                    put("video_e2ee", hasFile(VIDEO_TEMPLATE_FILE))
                    put("video_open", hasFile(OPEN_VIDEO_TEMPLATE_FILE))
                    put("doc_e2ee", hasFile(DOC_TEMPLATE_FILE))
                    put("doc_open", hasFile(OPEN_DOC_TEMPLATE_FILE))
                    put("sticker_e2ee", hasFile(STICKER_ASSET_TEMPLATE_FILE))
                    put("sticker_open", hasFile(OPEN_STICKER_ASSET_TEMPLATE_FILE))
                    put("gif_e2ee", hasFile(GIF_TEMPLATE_FILE))
                    put("gif_open", hasFile(OPEN_GIF_TEMPLATE_FILE))
                }
                val payload = JSONObject().apply {
                    put("updatedAt", System.currentTimeMillis())
                    put("seeds", seeds)
                }
                val res = appCtx.contentResolver.call(
                    Uri.parse("content://${Prefs.PROVIDER_AUTHORITY}"),
                    Prefs.METHOD_REPORT_SEEDS,
                    payload.toString(),
                    null,
                )
                if (res != null) {
                    lastSeedReportMs.set(System.currentTimeMillis())
                }
            }
        } finally {
            seedReportInFlight.set(false)
        }
    }, "gsf-seed-report").apply { isDaemon = true }.start()
}

internal fun MessengerAntiRecall.writeFileAtomicWithBackup(root: File, fileName: String, payload: String) {
    root.mkdirs()
    val target = File(root, fileName)
    if (target.isFile && target.length() > 2L) {
        val prevValid = runCatching { JSONObject(target.readText(Charsets.UTF_8)) }.getOrNull() != null
        if (prevValid) {
            runCatching { target.copyTo(File(root, "$fileName.bak"), overwrite = true) }
        }
    }
    val tmp = File(root, "$fileName.tmp")
    tmp.writeText(payload, Charsets.UTF_8)
    if (!tmp.renameTo(target)) {
        tmp.copyTo(target, overwrite = true)
        tmp.delete()
    }
    reportSeedStatusAsync(resolveAppContext())
}

internal fun MessengerAntiRecall.readTemplateJsonWithBackup(root: File, fileName: String): JSONObject? {
    val primary = File(root, fileName)
    if (primary.isFile) {
        val o = runCatching { JSONObject(primary.readText(Charsets.UTF_8)) }.getOrNull()
        if (o != null) return o
        runCatching { primary.delete() }
        XposedBridge.log("$TAG: [msgr-ar] template-healed corrupt $fileName")
    }
    val bak = File(root, "$fileName.bak")
    if (bak.isFile) {
        val bo = runCatching { JSONObject(bak.readText(Charsets.UTF_8)) }.getOrNull()
        if (bo != null) {
            runCatching { bak.copyTo(primary, overwrite = true) }
            XposedBridge.log("$TAG: [msgr-ar] template-restored $fileName from .bak")
            return bo
        }
        runCatching { bak.delete() }
    }
    return null
}

internal fun MessengerAntiRecall.logAttachSignatureIfNeeded(
    msg: Any,
    msgList: Any,
    row: Int,
    keys: List<String>,
    cType: Int?,
    cSubType: Int?,
) {
    if (!attachTypeMetaLoaded) {
        resolveAppContext()?.let { ctx -> loadAttachTypeMetaIfNeeded(File(ctx.filesDir, VAULT_DIR)) }
    }
    if (learnedAttachTypeCol >= 0 && learnedGifTypeVal > 0) return
    if (loggedAttachSigs.size >= 32) return
    val kind = when {
        stickerAssetModel?.msgCls?.isInstance(msg) == true -> "SA"
        photoModel?.msgCls?.isInstance(msg) == true -> "PH"
        videoModel?.msgCls?.isInstance(msg) == true -> "VID"
        else -> return
    }
    val samplePhoto = (when (kind) {
        "SA" -> runCatching { stickerAssetMsgPhotoField?.get(msg) }.getOrNull()
        "VID" -> runCatching { videoMsgField?.get(msg) }.getOrNull()
        else -> runCatching { (photoMsgListField?.get(msg) as? List<*>)?.firstOrNull() }.getOrNull()
    }) ?: return
    var mime = "unknown"
    var hasTamKey = false
    var hasTamUri = false
    var hasFbcdn = false
    var hasFbsbx = false
    var hasEntity6 = false
    var hasGifHint = false
    val enumNames = LinkedHashSet<String>()
    val urlExts = LinkedHashSet<String>()
    var hasT59 = false
    runCatching {
        if (kind == "VID") {
            val uris = ArrayList<String>()
            collectTamUrisRecursive(samplePhoto, uris, Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>()), includeHttp = true)
            for (u in uris) {
                if (u.contains(".tam-attachment/")) hasTamUri = true
                if (u.contains("fbcdn.net")) hasFbcdn = true
                if (u.contains("fbsbx.com")) hasFbsbx = true
                if (u.contains("/v/t59.2708-21/")) hasT59 = true
                if (u.contains("entity_type=6")) hasEntity6 = true
                urlExts.add(u.substringBefore('?').substringAfterLast('.').take(6))
            }
            for (f in samplePhoto.javaClass.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                f.isAccessible = true
                when (val v = f.get(samplePhoto)) {
                    is Enum<*> -> enumNames.add(v.name)
                    is String -> {
                        if (v.startsWith("video/") && mime == "unknown") mime = v
                        if (v.contains("GIF", ignoreCase = true)) hasGifHint = true
                    }
                    else -> Unit
                }
            }
        } else {
            for (f in samplePhoto.javaClass.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                f.isAccessible = true
                when (val v = f.get(samplePhoto)) {
                    is String -> when {
                        v.startsWith("image/") && mime == "unknown" -> {
                            mime = v
                            if (v.equals("image/gif", ignoreCase = true)) hasGifHint = true
                        }
                        v.startsWith("tam-photo:") || v.startsWith("tam-thumbnail:") -> hasTamKey = true
                        v.contains(".tam-attachment/") -> hasTamUri = true
                        v.contains("fbcdn.net") -> hasFbcdn = true
                        v.contains("fbsbx.com") -> hasFbsbx = true
                        v.contains("/v/t59.2708-21/") -> hasT59 = true
                        v.contains("entity_type=6") -> hasEntity6 = true
                        v.contains("GIPHY", ignoreCase = true) || v.contains("Tenor", ignoreCase = true) -> hasGifHint = true
                    }
                    is Uri -> {
                        val s = v.toString()
                        if (s.contains(".tam-attachment/")) hasTamUri = true
                        if (s.contains("fbcdn.net")) hasFbcdn = true
                        if (s.contains("fbsbx.com")) hasFbsbx = true
                        if (s.contains("/v/t59.2708-21/")) hasT59 = true
                        if (s.contains("entity_type=6")) hasEntity6 = true
                    }
                    else -> Unit
                }
            }
        }
    }
    val effectiveKind = if (
        kind == "PH" && (
            hasGifHint ||
                hasEntity6 ||
                (mime == "image/webp" && hasFbsbx) ||
                (mime == "image/webp" && hasTamUri && !hasTamKey)
            )
    ) "GIF" else kind
    val mode = if (hasTamUri) "e2ee" else "open"
    val sigKey = "$effectiveKind:$mode:$mime:$hasFbsbx:$hasFbcdn:$hasT59"
    if (!loggedAttachSigs.add(sigKey)) return

    runCatching {
        val wrap = coldAttachWrapperMethod
        val msgRs = findCqlResultSet(msgList)
        val attRs: Any? = run {
            val fromWrap = if (wrap != null) {
                val w = runCatching { wrap.invoke(null, msgList, row) }.getOrNull()
                if (w != null) findCqlResultSet(w) ?: w else null
            } else null
            if (fromWrap != null) fromWrap
            else if (msgRs != null && msgRs.javaClass.name == CQL_RESULT_SET_IMPL) {
                val cl = msgList.javaClass.classLoader ?: return@run null
                val attM = ensureColdAttachMethods(cl)?.first ?: return@run null
                runCatching { attM.invoke(null, msgRs, row) }.getOrNull()
            } else null
        }
        if (attRs == null) {
            XposedBridge.log("$TAG: [msgr-ar] att-sig $sigKey k=${keys.firstOrNull()} cType=$cType/$cSubType attRs=NULL")
            return
        }
        val attCls = attRs.javaClass
        val cnt = runCatching { attCls.getMethod("getCount").invoke(attRs) as? Int }.getOrNull() ?: 0
        val colLimit = runCatching {
            val f = attCls.getDeclaredField("mColumnCount").apply { isAccessible = true }
            (f.get(attRs) as? Number)?.toInt()?.coerceIn(1, 320)
        }.getOrNull() ?: 260
        val nIntM = runCatching { attCls.getMethod("getNullableInteger", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
        val intM = runCatching { attCls.getMethod("getInteger", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
        val nBoolM = runCatching { attCls.getMethod("getNullableBoolean", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
        val boolM = runCatching { attCls.getMethod("getBoolean", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
        val strM = runCatching { attCls.getMethod("getString", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
        val nLongM = runCatching { attCls.getMethod("getNullableLong", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
        val longM = runCatching { attCls.getMethod("getLong", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
        val ints = ArrayList<String>()
        val bools = ArrayList<String>()
        val longs = ArrayList<String>()
        val strs = ArrayList<String>()
        val smallIntSnapshot = HashMap<Int, Int>()
        if (cnt > 0) {
            for (col in 0 until colLimit) {
                val iv = nIntM?.let { try { it.invoke(attRs, 0, col) as? Int } catch (_: Throwable) { null } }
                    ?: intM?.let { try { it.invoke(attRs, 0, col) as? Int } catch (_: Throwable) { null } }
                if (iv != null && iv != 0 && ints.size < 40) ints.add("c$col=$iv")
                if (iv != null && iv in 1..20) smallIntSnapshot[col] = iv
                val bv = nBoolM?.let { try { it.invoke(attRs, 0, col) as? Boolean } catch (_: Throwable) { null } }
                    ?: boolM?.let { try { it.invoke(attRs, 0, col) as? Boolean } catch (_: Throwable) { null } }
                if (bv == true && bools.size < 40) bools.add("c$col")
                val lv = nLongM?.let { try { it.invoke(attRs, 0, col) as? Long } catch (_: Throwable) { null } }
                    ?: longM?.let { try { it.invoke(attRs, 0, col) as? Long } catch (_: Throwable) { null } }
                if (lv != null && lv in 1L..999L && longs.size < 30) longs.add("c$col=$lv")
                val sv = strM?.let {
                    try { it.invoke(attRs, 0, col) as? String } catch (_: Throwable) { null }
                }
                if (!sv.isNullOrEmpty() && sv.length <= 48 && strs.size < 20) {
                    val low = sv.lowercase()
                    if (low.startsWith("image/") || low.startsWith("video/") || low.startsWith("audio/") ||
                        low.contains("sticker") || low.contains("gif") || low.contains("webp") ||
                        low.contains("png") || low.contains("jpeg") || low.contains("photo") ||
                        low.contains("entity") || low.contains("attachment")
                    ) {
                        strs.add("c$col=$sv")
                    }
                }
            }
            resolveAppContext()?.let { ctx ->
                recordAndLearnAttachTypeCol(ctx, effectiveKind, colLimit, smallIntSnapshot)
            }
        }
        val msgStrLen = if (kind == "SA") {
            runCatching { (stickerAssetMsgStrField?.get(msg) as? String)?.length }.getOrNull() ?: -1
        } else -1
        XposedBridge.log(
            "$TAG: [msgr-ar] att-sig $sigKey k=${keys.firstOrNull()} cType=$cType/$cSubType " +
                "cnt=$cnt cols=$colLimit rs=${attCls.simpleName} hasTamKey=$hasTamKey saStrLen=$msgStrLen " +
                "enums=$enumNames exts=$urlExts ints=$ints boolsT=$bools longs=$longs strs=$strs"
        )
    }
}

internal fun MessengerAntiRecall.findCqlResultSet(obj: Any): Any? {
    var c: Class<*>? = obj.javaClass
    var namedFallback: Any? = null
    while (c != null && c != Any::class.java) {
        for (f in c.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
            val v = runCatching {
                f.isAccessible = true
                f.get(obj)
            }.getOrNull() ?: continue
            val vn = v.javaClass.name
            if (vn == CQL_RESULT_SET_IMPL || vn == JQL_RESULT_SET_CLS) return v
            if (f.name == "mResultSet" && namedFallback == null) namedFallback = v
        }
        c = c.superclass
    }
    return namedFallback
}

internal fun MessengerAntiRecall.ensureColdAttachMethods(cl: ClassLoader): Triple<Method, Method, Method>? {
    val m1 = coldAttachMethod
    val m2 = cqlGetCountMethod
    val m3 = cqlGetStringMethod
    if (m1 != null && m2 != null && m3 != null) return Triple(m1, m2, m3)
    return runCatching {
        val cqlCls = cl.loadClass(CQL_RESULT_SET_IMPL)
        val utilsCls = cl.loadClass(CHILD_RESULT_SET_UTILS)
        val attM = utilsCls.getDeclaredMethod(COLD_ATTACH_METHOD_NAME, cqlCls, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val cntM = cqlCls.getMethod("getCount").apply { isAccessible = true }
        val strM = cqlCls.getMethod("getString", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        coldAttachMethod = attM
        cqlGetCountMethod = cntM
        cqlGetStringMethod = strM
        Triple(attM, cntM, strM)
    }.onFailure { t ->
        XposedBridge.log("$TAG: [msgr-ar] cold-start attach resolver failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (cold-start attach)", Prefs.MESSENGER_ANTI_RECALL_BG_PUMP)
    }.getOrNull()
}

internal fun MessengerAntiRecall.isGifPhotoAscii(ascii: String): Boolean =
    ascii.contains("image/gif", ignoreCase = true) ||
        ascii.contains("entity_type=6") ||
        ascii.contains("GIPHY", ignoreCase = true) ||
        ascii.contains("Tenor", ignoreCase = true) ||
        (ascii.contains("image/webp", ignoreCase = true) && ascii.contains("/v/t59.2708-21/")) ||
        (ascii.contains("image/webp", ignoreCase = true) &&
            ascii.contains(".tam-attachment/") &&
            !ascii.contains("tam-photo:") &&
            !ascii.contains("tam-thumbnail:"))

internal fun MessengerAntiRecall.saveMediaTemplateIfNeeded(
    ctx: Context,
    targetFile: String,
    b64: String,
    msgId: String?,
    label: String? = null,
    forceUpgrade: Boolean = false,
) {
    val now = System.currentTimeMillis()
    val lastMem = templateLastRenewMs[targetFile] ?: 0L
    if (!forceUpgrade && lastMem > 0L && now - lastMem < TEMPLATE_RENEW_INTERVAL_MS) return
    val root = File(ctx.filesDir, VAULT_DIR)
    if (!forceUpgrade && lastMem == 0L) {
        val existing = readTemplateJsonWithBackup(root, targetFile)
        if (existing != null && existing.optLong("ver", -1L) == appVersionCode && existing.optString("item").isNotEmpty()) {
            val existingTs = existing.optLong("ts", 0L)
            val existingAge = if (existingTs > 0L) now - existingTs else TEMPLATE_RENEW_INTERVAL_MS
            if (existingAge < TEMPLATE_RENEW_INTERVAL_MS) {
                templateLastRenewMs[targetFile] = existingTs
                return
            }
        }
    }
    templateLastRenewMs[targetFile] = now
    val payload = JSONObject().apply {
        put("ver", appVersionCode)
        put("ts", now)
        put("item", b64)
        if (!msgId.isNullOrEmpty()) put("msgId", msgId)
    }.toString()
    recordIoExecutor.execute {
        runCatching {
            writeFileAtomicWithBackup(root, targetFile, payload)
            if (label != null) {
                XposedBridge.log("$TAG: [msgr-ar] saved $targetFile ($label)")
            }
        }.onFailure {
            templateLastRenewMs.remove(targetFile)
        }
    }
}

internal fun MessengerAntiRecall.persistPhotoTemplateIfNeeded(ctx: Context, json: JSONObject, msgId: String?) {
    val items = json.optJSONArray("items") ?: return
    if (items.length() == 0) return
    val b64 = items.optString(0).takeIf { it.isNotEmpty() } ?: return
    val raw = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
    val ascii = raw.replace(0.toByte()).decodeToString()
    if (ascii.contains("file://")) return
    val isGif = isGifPhotoAscii(ascii)
    val isTam = ascii.contains("tam-photo:") && ascii.contains("tam-thumbnail:")
    val isOpen = !isTam && !ascii.contains(".tam-attachment/") && (ascii.contains("https://") || ascii.contains("http://"))
    // Skip E2EE Photo templates carrying in-flight/pending/blur state ints at parcel header slots 5..6
    // (clean E2EE Photo parcels have ints[5]=0, ints[6]=0, ints[7]=36 UUID length).
    if (!isGif && isTam && raw.size >= 32) {
        val h5 = java.nio.ByteBuffer.wrap(raw, 20, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        val h6 = java.nio.ByteBuffer.wrap(raw, 24, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        if (h5 != 0 || h6 != 0) return
    }
    val targetFile: String = when {
        isGif && (isTam || ascii.contains(".tam-attachment/")) -> GIF_TEMPLATE_FILE
        isGif && isOpen -> OPEN_GIF_TEMPLATE_FILE
        !isGif && isTam -> PHOTO_TEMPLATE_FILE
        !isGif && isOpen -> OPEN_PHOTO_TEMPLATE_FILE
        else -> return
    }
    // Check if existing template is missing/corrupt/stale/low-quality so we auto-heal immediately.
    val root = File(ctx.filesDir, VAULT_DIR)
    var forceUpgrade = false
    val lastMem = templateLastRenewMs[targetFile] ?: 0L
    if (lastMem == 0L || System.currentTimeMillis() - lastMem >= TEMPLATE_RENEW_INTERVAL_MS) {
        val existing = readTemplateJsonWithBackup(root, targetFile)
        if (existing == null || existing.optLong("ver", -1L) != appVersionCode) {
            forceUpgrade = true
        } else if (!isGif && isTam) {
            val exRaw = runCatching { Base64.decode(existing.optString("item"), Base64.DEFAULT) }.getOrNull()
            val exAscii = exRaw?.replace(0.toByte())?.decodeToString().orEmpty()
            val exDirty = exRaw != null && exRaw.size >= 32 && run {
                val bb = java.nio.ByteBuffer.wrap(exRaw, 20, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                bb.int != 0 || bb.int != 0
            }
            if (exDirty || !exAscii.contains("tam-photo:") || !exAscii.contains("tam-thumbnail:") || exAscii.contains("file://")) {
                forceUpgrade = true
            }
        }
    }
    saveMediaTemplateIfNeeded(
        ctx,
        targetFile,
        b64,
        msgId,
        label = if (isGif) "seed" else if (forceUpgrade) "renew" else null,
        forceUpgrade = forceUpgrade,
    )
}

internal fun MessengerAntiRecall.persistVideoTemplateIfNeeded(ctx: Context, json: JSONObject, msgId: String?) {
    val b64 = json.optString("item").takeIf { it.isNotEmpty() } ?: return
    val raw = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
    val ascii = raw.replace(0.toByte()).decodeToString()
    if (ascii.contains("file://")) return
    val isTam = ascii.contains(".tam-attachment/")
    val isOpen = !isTam && !ascii.contains("ENCRYPTED_VIDEO") && (ascii.contains("https://") || ascii.contains("http://"))
    val targetFile: String = when {
        isTam -> VIDEO_TEMPLATE_FILE
        isOpen -> OPEN_VIDEO_TEMPLATE_FILE
        else -> return
    }
    saveMediaTemplateIfNeeded(ctx, targetFile, b64, msgId)
}

internal fun MessengerAntiRecall.persistDocTemplateIfNeeded(ctx: Context, json: JSONObject, msgId: String?) {
    val arr = json.optJSONArray("items") ?: return
    val b64 = arr.optString(0).takeIf { it.isNotEmpty() } ?: return
    val raw = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
    val ascii = raw.replace(0.toByte()).decodeToString()
    if (ascii.contains("file://")) return
    val isTam = ascii.contains(".tam-attachment/")
    val isOpen = !isTam && (ascii.contains("https://") || ascii.contains("http://"))
    val targetFile: String = when {
        isTam -> DOC_TEMPLATE_FILE
        isOpen -> OPEN_DOC_TEMPLATE_FILE
        else -> return
    }
    saveMediaTemplateIfNeeded(ctx, targetFile, b64, msgId, label = "doc")
}

internal val DOC_FILE_EXT_REGEX = Regex(
    """\.(pdf|zip|rar|7z|doc|docx|xls|xlsx|ppt|pptx|txt|csv|apk|json|xml|md|rtf|odt|ods|odp|epub)$""",
    RegexOption.IGNORE_CASE,
)

internal fun MessengerAntiRecall.guessDocMimeFromName(fileName: String): String {
    return when (fileName.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        "rar" -> "application/x-rar-compressed"
        "7z" -> "application/x-7z-compressed"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "txt", "md", "log" -> "text/plain"
        "csv" -> "text/csv"
        "json" -> "application/json"
        "xml" -> "application/xml"
        "apk" -> "application/vnd.android.package-archive"
        else -> "application/octet-stream"
    }
}

internal fun MessengerAntiRecall.rewriteDocTemplateFields(
    docItem: Any,
    newUri: String,
    fileName: String,
    mimeType: String,
    fileSize: Long,
) {
    val newUuid = java.util.UUID.randomUUID().toString().uppercase()
    for (f in docItem.javaClass.declaredFields) {
        if (Modifier.isStatic(f.modifiers)) continue
        runCatching {
            f.isAccessible = true
            when {
                Uri::class.java.isAssignableFrom(f.type) -> f.set(docItem, Uri.parse(newUri))
                f.type == Long::class.javaPrimitiveType -> if (fileSize >= 0L) f.setLong(docItem, fileSize)
                f.type == String::class.java -> {
                    val cur = (f.get(docItem) as? String).orEmpty()
                    when {
                        cur.contains('/') -> f.set(docItem, mimeType)
                        UUID_REGEX.matches(cur) -> f.set(docItem, newUuid)
                        cur.contains('.') || cur.isNotEmpty() -> if (fileName.isNotEmpty()) f.set(docItem, fileName)
                    }
                }
            }
        }
    }
}

internal fun MessengerAntiRecall.persistStickerAssetTemplateIfNeeded(ctx: Context, json: JSONObject, msgId: String?) {
    val b64 = json.optString("item").takeIf { it.isNotEmpty() } ?: return
    val raw = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
    val ascii = raw.replace(0.toByte()).decodeToString()
    if (ascii.contains("file://")) return
    val isTam = ascii.contains(".tam-attachment/")
    val isOpen = !isTam && (ascii.contains("https://") || ascii.contains("http://"))
    val targetFile: String = when {
        isTam -> STICKER_ASSET_TEMPLATE_FILE
        isOpen -> OPEN_STICKER_ASSET_TEMPLATE_FILE
        else -> return
    }
    saveMediaTemplateIfNeeded(ctx, targetFile, b64, msgId, label = "seed")
}

internal fun MessengerAntiRecall.loadAttachTypeMetaIfNeeded(vaultRoot: File) {
    if (attachTypeMetaLoaded) return
    synchronized(attachTypeMetaLock) {
        if (attachTypeMetaLoaded) return
        attachTypeMetaLoaded = true
        val f = File(vaultRoot, ATTACH_TYPE_META_FILE)
        if (!f.isFile) return
        runCatching {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            if (o.optLong("ver", -1L) == appVersionCode) {
                val col = o.optInt("col", -1)
                val saVal = o.optInt("saVal", -1)
                val phVal = o.optInt("phVal", -1)
                val gifVal = o.optInt("gifVal", -1)
                if (col >= 0 && saVal > 0 && phVal > 0 && saVal != phVal) {
                    learnedAttachTypeCol = col
                    learnedStickerAssetTypeVal = saVal
                    learnedPhotoTypeVal = phVal
                    if (gifVal > 0 && gifVal != saVal && gifVal != phVal) {
                        learnedGifTypeVal = gifVal
                    }
                    XposedBridge.log("$TAG: [msgr-ar] loaded attach-type meta col=$col sa=$saVal ph=$phVal gif=$learnedGifTypeVal")
                }
            }
        }
    }
}

internal fun MessengerAntiRecall.recordAndLearnAttachTypeCol(
    ctx: Context,
    kind: String,
    colLimit: Int,
    smallIntSnapshot: Map<Int, Int>,
) {
    val vaultRoot = File(ctx.filesDir, VAULT_DIR)
    loadAttachTypeMetaIfNeeded(vaultRoot)
    if (kind == "GIF" && learnedAttachTypeCol >= 0 && learnedGifTypeVal <= 0) {
        val gv = smallIntSnapshot[learnedAttachTypeCol] ?: -1
        if (gv > 0 && gv != learnedPhotoTypeVal && gv != learnedStickerAssetTypeVal) {
            synchronized(attachTypeMetaLock) {
                if (learnedGifTypeVal <= 0) {
                    learnedGifTypeVal = gv
                    val payload = JSONObject().apply {
                        put("ver", appVersionCode)
                        put("col", learnedAttachTypeCol)
                        put("saVal", learnedStickerAssetTypeVal)
                        put("phVal", learnedPhotoTypeVal)
                        put("gifVal", gv)
                    }.toString()
                    recordIoExecutor.execute {
                        runCatching {
                            vaultRoot.mkdirs()
                            val target = File(vaultRoot, ATTACH_TYPE_META_FILE)
                            val tmp = File(vaultRoot, "$ATTACH_TYPE_META_FILE.tmp")
                            tmp.writeText(payload, Charsets.UTF_8)
                            if (!tmp.renameTo(target)) {
                                tmp.copyTo(target, overwrite = true)
                                tmp.delete()
                            }
                            XposedBridge.log("$TAG: [msgr-ar] learned gif type meta col=$learnedAttachTypeCol gif=$gv")
                        }
                    }
                }
            }
        }
        return
    }
    if (learnedAttachTypeCol >= 0) return
    val targetMap = when (kind) {
        "PH" -> photoIntColVals
        "SA" -> stickerAssetIntColVals
        else -> return
    }
    synchronized(attachTypeMetaLock) {
        if (learnedAttachTypeCol >= 0) return
        for (col in 0 until colLimit) {
            val v = smallIntSnapshot[col] ?: 0
            val set = targetMap.getOrPut(col) { HashSet() }
            set.add(v)
        }
        if (photoIntColVals.isEmpty() || stickerAssetIntColVals.isEmpty()) return
        val candidates = ArrayList<Triple<Int, Int, Int>>()
        for ((col, pSet) in photoIntColVals) {
            if (pSet.size != 1) continue
            val pVal = pSet.first()
            if (pVal <= 0) continue
            val sSet = stickerAssetIntColVals[col] ?: continue
            if (sSet.size != 1) continue
            val sVal = sSet.first()
            if (sVal <= 0 || sVal == pVal) continue
            candidates.add(Triple(col, sVal, pVal))
        }
        val best = candidates.minByOrNull { (_, sVal, pVal) ->
            (if (sVal == 1 && pVal == 2) 0 else 1)
        } ?: return
        val (col, sVal, pVal) = best
        learnedAttachTypeCol = col
        learnedStickerAssetTypeVal = sVal
        learnedPhotoTypeVal = pVal
        val payload = JSONObject().apply {
            put("ver", appVersionCode)
            put("col", col)
            put("saVal", sVal)
            put("phVal", pVal)
        }.toString()
        recordIoExecutor.execute {
            runCatching {
                vaultRoot.mkdirs()
                val target = File(vaultRoot, ATTACH_TYPE_META_FILE)
                val tmp = File(vaultRoot, "$ATTACH_TYPE_META_FILE.tmp")
                tmp.writeText(payload, Charsets.UTF_8)
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                XposedBridge.log("$TAG: [msgr-ar] learned attach-type meta col=$col sa=$sVal ph=$pVal")
            }
        }
    }
}

internal fun MessengerAntiRecall.collectTamUrisRecursive(
    obj: Any?,
    out: MutableList<String>,
    visited: MutableSet<Any>,
    depth: Int = 0,
    includeHttp: Boolean = false,
) {
    if (obj == null || depth > 4) return
    val pkg = obj.javaClass.name
    val matches: (String) -> Boolean = { s ->
        s.contains(".tam-attachment/") || (includeHttp && (s.startsWith("https://") || s.startsWith("http://")))
    }
    if (obj is String) {
        if (matches(obj) && !out.contains(obj)) out.add(obj)
        return
    }
    if (obj is Uri) {
        val s = obj.toString()
        if (matches(s) && !out.contains(s)) out.add(s)
        return
    }
    if (!visited.add(obj)) return
    if (obj is Iterable<*>) {
        for (el in obj) collectTamUrisRecursive(el, out, visited, depth + 1, includeHttp)
        return
    }
    if (pkg.startsWith("java.") || pkg.startsWith("android.")) return
    var c: Class<*>? = obj.javaClass
    while (c != null && c != Any::class.java) {
        for (f in c.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
            val v = runCatching { f.isAccessible = true; f.get(obj) }.getOrNull() ?: continue
            collectTamUrisRecursive(v, out, visited, depth + 1, includeHttp)
        }
        c = c.superclass
    }
}

internal fun MessengerAntiRecall.isOpenThumbUrl(url: String): Boolean =
    Regex("""[?&]stp=[^&]*(?:[_-]?[sp]\d+x\d+|cp0_)""").containsMatchIn(url) ||
        url.contains("/t15.3394-10/") || url.contains("preview")

internal fun MessengerAntiRecall.isLikelyVideoCdnUrl(url: String): Boolean {
    val path = url.substringBefore('?').lowercase()
    return path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mov") ||
        path.contains("/video") || url.contains("video.") || url.contains("efg=")
}

internal fun MessengerAntiRecall.isLikelyImageCdnUrl(url: String): Boolean {
    val path = url.substringBefore('?').lowercase()
    return path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".png") ||
        path.endsWith(".webp") || path.endsWith(".gif") || path.endsWith(".heic") ||
        url.contains("scontent") || url.contains("fbcdn.net") || url.contains("fbsbx.com") ||
        url.contains("cdninstagram.com")
}

internal fun MessengerAntiRecall.rewriteVideoTemplateRecursive(
    obj: Any?,
    uriMap: Map<String, String>,
    tmplMsgId: String,
    newMsgId: String,
    newUuid: String,
    visited: MutableSet<Any>,
    depth: Int = 0,
    targetVideoEnumName: String? = null,
) {
    if (obj == null || depth > 4 || !visited.add(obj)) return
    if (obj is Iterable<*>) {
        for (el in obj) rewriteVideoTemplateRecursive(el, uriMap, tmplMsgId, newMsgId, newUuid, visited, depth + 1, targetVideoEnumName)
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
                        val mapped = uriMap[v]
                        when {
                            mapped != null -> f.set(obj, mapped)
                            targetVideoEnumName != null && v == "ENCRYPTED_VIDEO" -> f.set(obj, targetVideoEnumName)
                            v.contains("<MPD") || v.startsWith("data:image/") -> f.set(obj, null)
                            tmplMsgId.length >= 4 && v == tmplMsgId -> f.set(obj, newMsgId)
                            v.length == 36 && v[8] == '-' && v[13] == '-' && v[18] == '-' && v[23] == '-' &&
                                uriMap.keys.none { it.contains(v, ignoreCase = true) } -> f.set(obj, newUuid)
                        }
                    }
                    is Enum<*> -> {
                        if (targetVideoEnumName != null && v.name == "ENCRYPTED_VIDEO") {
                            v.declaringJavaClass.enumConstants?.firstOrNull { (it as? Enum<*>)?.name == targetVideoEnumName }?.let {
                                f.set(obj, it)
                            }
                        }
                    }
                    is Uri -> {
                        val mapped = uriMap[v.toString()]
                        if (mapped != null) f.set(obj, Uri.parse(mapped))
                    }
                    null -> Unit
                    else -> rewriteVideoTemplateRecursive(v, uriMap, tmplMsgId, newMsgId, newUuid, visited, depth + 1, targetVideoEnumName)
                }
            }
        }
        c = c.superclass
    }
}

internal fun MessengerAntiRecall.isStaticPlaceholderUrl(url: String): Boolean =
    url.contains("static.xx.fbcdn.net/rsrc.php/") || url.contains("/rsrc.php/")

internal fun MessengerAntiRecall.isStrictAudioCdnUrl(url: String): Boolean {
    val low = url.lowercase()
    val path = low.substringBefore('?')
    return path.endsWith(".ogg") || path.endsWith(".m4a") || path.endsWith(".aac") ||
        path.endsWith(".wav") || path.endsWith(".opus") || path.endsWith(".mp3") ||
        path.contains("audioclip")
}

internal fun MessengerAntiRecall.isLikelyAudioCdnUrl(url: String): Boolean =
    isStrictAudioCdnUrl(url) || url.lowercase().contains("cdn.fbsbx.com")

internal fun MessengerAntiRecall.extractColdStartStickerFromRow(ctx: Context, msgList: Any, row: Int): Boolean {
    val stkId = runCatching { stickerIdMethod?.invoke(msgList, row) as? Long }.getOrNull() ?: return false
    if (stkId <= 0L) return false
    val keys = extractRowKeys(msgList, row, msg = null)
    if (keys.isEmpty()) return false
    val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
    for (k in keys) {
        val h = hashKey(k)
        val ct = vaultKeyTypes[h]
        if (ct != null && ct in RICHER_RECORD_TYPES) return false
        val rf = File(recDir, "$h.json")
        if (rf.isFile) {
            val existingType = runCatching { JSONObject(rf.readText(Charsets.UTF_8)).optString("type") }.getOrDefault("")
            if (existingType.isNotEmpty()) vaultKeyTypes[h] = existingType
            if (existingType in RICHER_RECORD_TYPES) return false
        }
    }
    val strs = JSONArray().apply {
        put(JSONObject.NULL)
        put(stkId.toString())
        put(JSONObject.NULL)
    }
    val sJson = JSONObject().apply {
        put("ver", appVersionCode)
        put("ts", System.currentTimeMillis())
        put("type", TYPE_STICKER)
        put("strs", strs)
        put("summary", Strings.summarySticker(Strings.isVietnamese(resolveAppContext())))
    }
    archiveSnapshotAsync(ctx, MemorySnapshot(sJson, emptyList(), emptyList()), keys)
    XposedBridge.log("$TAG: [msgr-ar] cold-start archived STICKER k=${keys.first()} sid=$stkId")
    return true
}

internal fun ByteArray.replace(target: Byte): ByteArray {
    val out = ByteArray(size)
    var j = 0
    for (b in this) {
        if (b != target) out[j++] = b
    }
    return out.copyOf(j)
}

internal fun MessengerAntiRecall.extractColdStartPhotosFromRow(ctx: Context, msgList: Any, row: Int): Boolean {
    val hasAttach = runCatching { hasAttachmentsMethod?.invoke(msgList, row) as? Boolean }.getOrNull() == true
    val wrapEarly = coldAttachWrapperMethod
    if (!hasAttach && wrapEarly == null) {
        return false
    }
    val keys = extractRowKeys(msgList, row, msg = null)
    if (keys.isEmpty()) {
        if (hasAttach) XposedBridge.log("$TAG: [msgr-ar] cold-start attach skip row=$row reason=noKeys")
        return false
    }
    val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
    for (k in keys) {
        val h = hashKey(k)
        val ct = vaultKeyTypes[h]
        if (ct != null && ct in RICHER_RECORD_TYPES) return false
        val rf = File(recDir, "$h.json")
        if (rf.isFile) {
            val existingType = runCatching { JSONObject(rf.readText(Charsets.UTF_8)).optString("type") }.getOrDefault("")
            if (existingType.isNotEmpty()) vaultKeyTypes[h] = existingType
            if (existingType in RICHER_RECORD_TYPES) return false
        }
    }

    val cl = msgList.javaClass.classLoader ?: return false
    val primaryKey = keys.first()
    val msgRs = findCqlResultSet(msgList)
    var attWrapObj: Any? = null
    val attRs: Any = run {
        val fromWrap = if (wrapEarly != null) {
            val w = runCatching { wrapEarly.invoke(null, msgList, row) }
                .onFailure { t ->
                    if (hasAttach) {
                        XposedBridge.log("$TAG: [msgr-ar] cold-start wrap err k=$primaryKey: $t")
                    }
                }
                .getOrNull()
            attWrapObj = w
            if (w != null) findCqlResultSet(w) ?: w else null
        } else null
        if (fromWrap != null) {
            fromWrap
        } else if (hasAttach && msgRs != null && msgRs.javaClass.name == CQL_RESULT_SET_IMPL) {
            val attM = ensureColdAttachMethods(cl)?.first ?: return false
            runCatching { attM.invoke(null, msgRs, row) }.getOrNull() ?: return false
        } else {
            if (hasAttach) {
                XposedBridge.log(
                    "$TAG: [msgr-ar] cold-start attach skip k=$primaryKey eq8=true reason=noAttRs " +
                        "msgRs=${msgRs?.javaClass?.simpleName ?: "null"} wrap=${wrapEarly?.name ?: "null"}"
                )
            }
            return false
        }
    }
    val cntM = runCatching { attRs.javaClass.getMethod("getCount") }.getOrNull()
    val strM = runCatching {
        attRs.javaClass.getMethod("getString", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    }.getOrNull()
    if (cntM == null || strM == null) {
        XposedBridge.log(
            "$TAG: [msgr-ar] cold-start attach skip k=$primaryKey eq8=$hasAttach reason=noMethods rs=${attRs.javaClass.name}"
        )
        return false
    }
    val attCount = runCatching { cntM.invoke(attRs) as? Int }.getOrNull()
    if (attCount == null || attCount <= 0) {
        if (hasAttach) {
            XposedBridge.log(
                "$TAG: [msgr-ar] cold-start attach skip k=$primaryKey eq8=true reason=zeroCount cnt=$attCount rs=${attRs.javaClass.simpleName}"
            )
        }
        return false
    }
    val colLimit = runCatching {
        val f = attRs.javaClass.getDeclaredField("mColumnCount").apply { isAccessible = true }
        (f.get(attRs) as? Number)?.toInt()?.coerceIn(1, 320)
    }.getOrNull() ?: 260
    val nullLongM = runCatching {
        attRs.javaClass.getMethod("getNullableLong", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    }.getOrNull()
    val longM = runCatching {
        attRs.javaClass.getMethod("getLong", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    }.getOrNull()
    val isUuidStr: (String) -> Boolean = { s ->
        s.length == 36 && s[8] == '-' && s[13] == '-' && s[18] == '-' && s[23] == '-' &&
            s.all { c -> c == '-' || c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' }
    }
    val readColLong: (Int, Int) -> Long? = { aRow, col ->
        val nl = nullLongM?.let {
            try { it.invoke(attRs, aRow, col) as? Long } catch (_: Throwable) { null }
        }
        if (nl != null) nl else longM?.let {
            try { it.invoke(attRs, aRow, col) as? Long } catch (_: Throwable) { null }
        }
    }

    val vaultRoot = File(ctx.filesDir, VAULT_DIR)
    loadAttachTypeMetaIfNeeded(vaultRoot)
    val nIntM = runCatching {
        attRs.javaClass.getMethod("getNullableInteger", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    }.getOrNull()
    val intM = runCatching {
        attRs.javaClass.getMethod("getInteger", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    }.getOrNull()
    val readColInt: (Int, Int) -> Int? = { aRow, col ->
        val ni = nIntM?.let {
            try { it.invoke(attRs, aRow, col) as? Int } catch (_: Throwable) { null }
        }
        if (ni != null) ni else intM?.let {
            try { it.invoke(attRs, aRow, col) as? Int } catch (_: Throwable) { null }
        }
    }
    val loadValidTemplate: (String) -> JSONObject? = { fname ->
        val expectedCls = when (fname) {
            VIDEO_TEMPLATE_FILE, OPEN_VIDEO_TEMPLATE_FILE -> VIDEO_CLS
            DOC_TEMPLATE_FILE, OPEN_DOC_TEMPLATE_FILE -> DOC_CLS
            else -> PHOTO_CLS
        }
        val o = readTemplateJsonWithBackup(vaultRoot, fname)
        if (o != null && o.optLong("ver", -1L) == appVersionCode && o.optString("item").isNotEmpty()) {
            val ok = unmarshalParcelableBase64(o.optString("item"), expectedCls, cl) != null
            if (ok) {
                o
            } else {
                // Self-heal un-unmarshalable template so the next live message immediately re-seeds it.
                runCatching { File(vaultRoot, fname).delete() }
                templateLastRenewMs.remove(fname)
                XposedBridge.log("$TAG: [msgr-ar] template-healed bad parcel $fname")
                null
            }
        } else {
            if (o != null && o.optLong("ver", -1L) != appVersionCode) {
                templateLastRenewMs.remove(fname)
            }
            null
        }
    }
    val tamPhotoTemplate = loadValidTemplate(PHOTO_TEMPLATE_FILE)
    val openPhotoTemplate = loadValidTemplate(OPEN_PHOTO_TEMPLATE_FILE)
    val tamStickerAssetTemplate = loadValidTemplate(STICKER_ASSET_TEMPLATE_FILE)
    val openStickerAssetTemplate = loadValidTemplate(OPEN_STICKER_ASSET_TEMPLATE_FILE)
    val tamGifTemplate = loadValidTemplate(GIF_TEMPLATE_FILE)
    val openGifTemplate = loadValidTemplate(OPEN_GIF_TEMPLATE_FILE)

    val allUris = LinkedHashSet<String>()
    val itemsArr = JSONArray()
    val diagTokens = ArrayList<String>()
    var archivedAsGif = false

    for (aRow in 0 until attCount) {
        var fullUri: String? = null
        var thumbUri: String? = null
        var mime: String? = null
        val rowUris = LinkedHashSet<String>()
        val rowHttpUrls = LinkedHashSet<String>()
        val rowUuids = LinkedHashSet<String>()
        val rowPks = LinkedHashSet<Long>()
        var isVideo = false
        var isAudio = false
        var isDoc = false
        var docMime: String? = null
        var docFileName: String? = null
        var docFileSize = 0L
        var skipNonPhoto = false

        for (col in 0 until colLimit) {
            val lv = readColLong(aRow, col)
            if (lv != null && lv in 65L..99_999_999L && lv > docFileSize) {
                docFileSize = lv
            }
            if (lv != null && lv in 100_000_000L..9_999_999_999L) {
                if (rowPks.add(lv) && diagTokens.size < 16) {
                    diagTokens.add("c$col:pk(len=${lv.toString().length})")
                }
            }
            val s = try {
                strM.invoke(attRs, aRow, col) as? String
            } catch (e: java.lang.reflect.InvocationTargetException) {
                val cause = e.cause
                if (cause is IndexOutOfBoundsException || cause is ArrayIndexOutOfBoundsException) break
                null
            } catch (_: IndexOutOfBoundsException) {
                break
            } catch (_: Throwable) {
                null
            } ?: continue
            if (s.startsWith("video/") || s.startsWith("audio/")) {
                if (s.startsWith("video/")) isVideo = true
                if (s.startsWith("audio/")) isAudio = true
                skipNonPhoto = true
                if (diagTokens.size < 16) diagTokens.add("c$col:$s")
            } else if (s.startsWith("ls://circleicon?icon=document")) {
                isDoc = true
                skipNonPhoto = true
                if (diagTokens.size < 16) diagTokens.add("c$col:ls://circleicon?icon=document")
            } else if (s.startsWith("application/") || s == "text/plain" || s == "text/csv") {
                isDoc = true
                if (docMime == null) docMime = s
                skipNonPhoto = true
                if (diagTokens.size < 16) diagTokens.add("c$col:$s")
            } else if (s.startsWith("image/") && mime == null) {
                mime = s
                if (diagTokens.size < 16) diagTokens.add("c$col:$s")
            } else if ((s.startsWith("msys://") || s.startsWith("https://") || s.startsWith("http://")) &&
                s.contains(".tam-attachment/")
            ) {
                val normalized = if (s.startsWith("msys://")) s else "msys://" + s.substringAfter("://")
                rowUris.add(normalized)
                val pathPart = normalized.substringAfter(".tam-attachment/").substringBefore('?')
                val segs = pathPart.split('/').size
                if (segs == 2 && fullUri == null) {
                    fullUri = normalized
                } else if (segs == 3 && thumbUri == null) {
                    thumbUri = normalized
                }
            } else if (s.startsWith("https://") || s.startsWith("http://")) {
                rowHttpUrls.add(s)
                if (diagTokens.size < 16) {
                    diagTokens.add("c$col:${s.substringBefore("://")}://${s.substringAfter("://").substringBefore('/').take(24)}")
                }
            } else if (isUuidStr(s)) {
                rowUuids.add(s.uppercase())
                if (diagTokens.size < 16) diagTokens.add("c$col:uuid")
            } else {
                if (docFileName == null && !s.contains('/') && !s.contains('\\') && s.length in 3..120 && DOC_FILE_EXT_REGEX.containsMatchIn(s)) {
                    docFileName = s
                }
                if (diagTokens.size < 16 &&
                    (s.contains("tam") || s.contains("://") || s.contains("/") || s.startsWith("att.") || s.startsWith("prev.") || s.length in 32..64)
                ) {
                    val tag = when {
                        s.contains("://") -> s.substringBefore("://") + "://" + s.substringAfter("://").substringBefore('/').take(24)
                        s.startsWith("tam-") -> s.substringBefore(':').take(20)
                        else -> "str(len=${s.length})"
                    }
                    diagTokens.add("c$col:$tag")
                }
            }
        }
        if (!isDoc && !isVideo && !isAudio && mime == null) {
            if (rowHttpUrls.any { DOC_FILE_EXT_REGEX.containsMatchIn(it.substringBefore('?')) }) {
                isDoc = true
                skipNonPhoto = true
            }
        }
        if (rowUris.isEmpty() && !skipNonPhoto && mime != null && rowPks.isNotEmpty() && rowUuids.isNotEmpty()) {
            val uList = rowUuids.toList()
            val pkList = rowPks.toList()
            val oneUuidCands = LinkedHashSet<String>()
            val twoUuidCands = LinkedHashSet<String>()
            for (pk in pkList) {
                for (u in uList) {
                    oneUuidCands.add("msys://com.facebook.orca.tam-attachment/$pk/$u?content_type=1&is_decouple_tam=true")
                }
                if (uList.size >= 2) {
                    for (i in uList.indices) {
                        for (j in uList.indices) {
                            if (i != j && twoUuidCands.size < 16) {
                                twoUuidCands.add("msys://com.facebook.orca.tam-attachment/$pk/${uList[i]}/${uList[j]}?content_type=1&is_decouple_tam=true")
                            }
                        }
                    }
                }
            }
            val candidates = LinkedHashSet<String>(oneUuidCands.size + twoUuidCands.size)
            candidates.addAll(oneUuidCands)
            candidates.addAll(twoUuidCands)
            val matched = candidates.filter { resolveTamMapping(ctx, it) != null }
            val chosen = if (matched.isNotEmpty()) {
                matched.take(2)
            } else {
                // Always keep both 1-UUID (att.*) and 2-UUID (prev.*) candidates so multi-photo
                // albums don't drop every 2-UUID preview key when uList.size >= 4.
                val merged = ArrayList<String>(16)
                merged.addAll(oneUuidCands.take(4))
                merged.addAll(twoUuidCands.take(12))
                merged
            }
            for (u in chosen) {
                rowUris.add(u)
                val segs = u.substringAfter(".tam-attachment/").substringBefore('?').split('/').size
                if (segs == 2 && fullUri == null) fullUri = u
                else if (segs == 3 && thumbUri == null) thumbUri = u
            }
            XposedBridge.log(
                "$TAG: [msgr-ar] cold-start attach synth k=$primaryKey eq8=$hasAttach pks=${pkList.size} " +
                    "uuids=${uList.size} matched=${matched.size} chosen=${chosen.size} diag=$diagTokens"
            )
        }
        val attTypeVal = if (learnedAttachTypeCol >= 0) readColInt(aRow, learnedAttachTypeCol) else null
        val isStickerByCol = attTypeVal != null && learnedStickerAssetTypeVal > 0 && attTypeVal == learnedStickerAssetTypeVal
        val isGifByCol = attTypeVal != null && learnedGifTypeVal > 0 && attTypeVal == learnedGifTypeVal
        // Some open-chat video rows report a thumbnail MIME (e.g. image/jpeg) alongside a direct .mp4 URL
        // and a static rsrc.php spinner GIF; classify by URL only when the attachment-type column isn't
        // already STICKER_ASSET or GIF (Messenger also attaches a looping .mp4 alongside animated WebP GIFs).
        if (!isVideo && !isStickerByCol && !isGifByCol && rowHttpUrls.any({ isLikelyVideoCdnUrl(it) })) {
            isVideo = true
            skipNonPhoto = true
        } else if (!isVideo && !isAudio && mime?.startsWith("image/") != true && rowHttpUrls.any({ isStrictAudioCdnUrl(it) })) {
            isAudio = true
            skipNonPhoto = true
        }
        val isOpenPhoto = rowUris.isEmpty() && !skipNonPhoto && mime?.startsWith("image/") == true && rowHttpUrls.isNotEmpty()
        if (isOpenPhoto) {
            val nonPlaceholder = rowHttpUrls.filterNot({ isStaticPlaceholderUrl(it) })
            val nonVideo = if (isGifByCol || isStickerByCol) nonPlaceholder.filterNot({ isLikelyVideoCdnUrl(it) }) else nonPlaceholder
            val basePool = nonVideo.ifEmpty { nonPlaceholder }.ifEmpty { rowHttpUrls.toList() }
            val imageUrls = basePool.filter({ isLikelyImageCdnUrl(it) }).ifEmpty { basePool }
            val chosenFull = imageUrls.firstOrNull { !isOpenThumbUrl(it) } ?: imageUrls.first()
            val chosenThumb = imageUrls.firstOrNull { it != chosenFull && isOpenThumbUrl(it) }
                ?: imageUrls.firstOrNull { it != chosenFull }
                ?: chosenFull
            fullUri = chosenFull
            thumbUri = chosenThumb
            rowUris.add(chosenFull)
            if (chosenThumb != chosenFull) rowUris.add(chosenThumb)
            if (isGifByCol) {
                for (u in imageUrls.take(4)) rowUris.add(u)
            }
            XposedBridge.log(
                "$TAG: [msgr-ar] cold-start attach open k=$primaryKey eq8=$hasAttach mime=$mime " +
                    "cTypeCol=$attTypeVal isGif=$isGifByCol isStk=$isStickerByCol " +
                    "urls=${imageUrls.size} thumbDiff=${chosenThumb != chosenFull} " +
                    "exts=${imageUrls.map { it.substringBefore('?').substringAfterLast('.').take(6) }}"
            )
        }
        if (isVideo && rowPks.isNotEmpty() && rowUuids.isNotEmpty()) {
            val vObj = loadValidTemplate(VIDEO_TEMPLATE_FILE)
            if (vObj != null) {
                val vItem = unmarshalParcelableBase64(vObj.optString("item"), VIDEO_CLS, cl)
                if (vItem != null) {
                    val tmplUris = ArrayList<String>()
                    val scanVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                    collectTamUrisRecursive(vItem, tmplUris, scanVisited)
                    val pk = rowPks.first()
                    val uList = rowUuids.toList()
                    var segThumb: String? = null
                    var segVideo: String? = null
                    for (i in uList.indices) {
                        for (j in uList.indices) {
                            if (i == j) continue
                            if (resolveTamMapping(ctx, "msys://com.facebook.orca.tam-attachment/$pk/${uList[i]}/${uList[j]}") != null) {
                                segThumb = uList[i]
                                segVideo = uList[j]
                                break
                            }
                        }
                        if (segVideo != null) break
                    }
                    val matchedOne = if (segVideo == null) {
                        uList.firstOrNull { u -> resolveTamMapping(ctx, "msys://com.facebook.orca.tam-attachment/$pk/$u") != null }
                    } else null
                    // On E2EE video rows, the 2-UUID TAM key is <pk>/<THUMB_UUID>/<VIDEO_UUID>
                    // (verified against ExoPlayer cache dirs). Prefer segment 2 when matched;
                    // fall back to uList[0] for video (slot 1) and uList[1] for thumb (slot 0).
                    val videoUuid = segVideo ?: matchedOne ?: uList[0]
                    val thumbUuid = segThumb ?: uList.firstOrNull { it != videoUuid } ?: videoUuid
                    val newVideoUri = "msys://com.facebook.orca.tam-attachment/$pk/$videoUuid"
                    val newThumbUri = "msys://com.facebook.orca.tam-attachment/$pk/$thumbUuid"
                    if (tmplUris.isNotEmpty()) {
                        val uriMap = HashMap<String, String>()
                        // Parcel slot 0 is thumbnailUri, slot 1 is videoSources.uri (matching Messenger's layout).
                        if (tmplUris.size >= 2) {
                            uriMap[tmplUris[0]] = newThumbUri
                            uriMap[tmplUris[1]] = newVideoUri
                        } else {
                            uriMap[tmplUris[0]] = newVideoUri
                        }
                        val rwVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                        rewriteVideoTemplateRecursive(
                            vItem,
                            uriMap,
                            vObj.optString("msgId"),
                            primaryKey,
                            java.util.UUID.randomUUID().toString().uppercase(),
                            rwVisited,
                        )
                        resetStaleVideoDuration(vItem, 0L)
                        val b64 = (vItem as? Parcelable)?.let { marshalParcelableBase64(it) }
                        if (b64 != null) {
                            val voMeta = extractColdStartViewOnceMeta(attWrapObj, msgList, row, isE2ee = true)
                            val vJson = JSONObject().apply {
                                put("ver", appVersionCode)
                                put("ts", System.currentTimeMillis())
                                put("type", TYPE_VIDEO)
                                put("item", b64)
                                put("summary", Strings.summaryVideo(Strings.isVietnamese(resolveAppContext())))
                                if (voMeta != null) put("voMeta", voMeta)
                            }
                            // Mirror thumbnail + assemble full .mp4 from ExoPlayer .v3.exo cache (capped at 50 MB).
                            val dlUris = LinkedHashSet<String>()
                            dlUris.add(newVideoUri)
                            dlUris.add(newThumbUri)
                            archiveSnapshotAsync(ctx, MemorySnapshot(vJson, emptyList(), dlUris.toList()), keys)
                            XposedBridge.log(
                                "$TAG: [msgr-ar] cold-start archived VIDEO k=$primaryKey eq8=$hasAttach pk=$pk " +
                                    "video=${videoUuid.take(8)} thumb=${thumbUuid.take(8)} matched=${segVideo != null || matchedOne != null} " +
                                    "all=${uList.map { it.take(8) }} localSave=true vo=${voMeta != null}"
                            )
                            return true
                        }
                    }
                }
            } else {
                XposedBridge.log(
                    "$TAG: [msgr-ar] cold-start video skip k=$primaryKey eq8=$hasAttach (no video_template yet)"
                )
            }
            continue
        }
        if (isVideo && rowHttpUrls.isNotEmpty()) {
            val vObj = loadValidTemplate(OPEN_VIDEO_TEMPLATE_FILE) ?: loadValidTemplate(VIDEO_TEMPLATE_FILE)
            if (vObj != null) {
                val vItem = unmarshalParcelableBase64(vObj.optString("item"), VIDEO_CLS, cl)
                if (vItem != null) {
                    val tmplUris = ArrayList<String>()
                    val scanVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                    collectTamUrisRecursive(vItem, tmplUris, scanVisited, includeHttp = true)
                    val videoUrl = rowHttpUrls.firstOrNull({ isLikelyVideoCdnUrl(it) }) ?: rowHttpUrls.first()
                    val realThumbs = rowHttpUrls.filter { it != videoUrl && !isStaticPlaceholderUrl(it) }
                    val thumbUrl = realThumbs.firstOrNull({ isLikelyImageCdnUrl(it) })
                        ?: realThumbs.firstOrNull()
                        ?: videoUrl
                    if (tmplUris.isNotEmpty()) {
                        val uriMap = HashMap<String, String>()
                        // On E2EE video_template fallback, parcel slot 0 is thumbnailUri and slot 1 is videoSources.uri
                        // (matching Messenger's real open VideoAttachment parcel layout [thumb, video, thumb, video]).
                        val tmplVideo = tmplUris.firstOrNull({ isLikelyVideoCdnUrl(it) }) ?: tmplUris.getOrElse(1) { tmplUris[0] }
                        val tmplThumb = tmplUris.firstOrNull { it != tmplVideo }
                        uriMap[tmplVideo] = videoUrl
                        if (tmplThumb != null) uriMap[tmplThumb] = thumbUrl
                        val rwVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                        rewriteVideoTemplateRecursive(
                            vItem,
                            uriMap,
                            vObj.optString("msgId"),
                            primaryKey,
                            java.util.UUID.randomUUID().toString().uppercase(),
                            rwVisited,
                            targetVideoEnumName = "VIDEO",
                        )
                        resetStaleVideoDuration(vItem, 0L)
                        val b64 = (vItem as? Parcelable)?.let { marshalParcelableBase64(it) }
                        if (b64 != null) {
                            val voMeta = extractColdStartViewOnceMeta(attWrapObj, msgList, row, isE2ee = false)
                            val vJson = JSONObject().apply {
                                put("ver", appVersionCode)
                                put("ts", System.currentTimeMillis())
                                put("type", TYPE_VIDEO)
                                put("item", b64)
                                put("summary", Strings.summaryVideo(Strings.isVietnamese(resolveAppContext())))
                                if (voMeta != null) put("voMeta", voMeta)
                            }
                            // Save open-chat video (.mp4, up to MAX_SINGLE_MEDIA_BYTES) and real thumbnail locally.
                            val dlUris = ArrayList<String>(2)
                            dlUris.add(videoUrl)
                            if (thumbUrl != videoUrl && isLikelyImageCdnUrl(thumbUrl) && !isStaticPlaceholderUrl(thumbUrl)) {
                                dlUris.add(thumbUrl)
                            }
                            archiveSnapshotAsync(ctx, MemorySnapshot(vJson, emptyList(), dlUris), keys)
                            XposedBridge.log(
                                "$TAG: [msgr-ar] cold-start archived VIDEO k=$primaryKey eq8=$hasAttach open=true " +
                                    "urls=${rowHttpUrls.size} vSlot=${tmplUris.indexOf(tmplVideo)} tSlot=${if (tmplThumb != null) tmplUris.indexOf(tmplThumb) else -1} " +
                                    "vExt=${videoUrl.substringBefore('?').substringAfterLast('.').take(6)} " +
                                    "tExt=${thumbUrl.substringBefore('?').substringAfterLast('.').take(6)} " +
                                    "cTypeCol=${if (learnedAttachTypeCol >= 0) readColInt(aRow, learnedAttachTypeCol) else -1} " +
                                    "mime=$mime hasT59=${rowHttpUrls.any { it.contains("/v/t59.2708-21/") }} " +
                                    "exts=${rowHttpUrls.map { it.substringBefore('?').substringAfterLast('.').take(6) }} " +
                                    "dlCount=${dlUris.size} localSave=true vo=${voMeta != null}"
                            )
                            return true
                        }
                    }
                }
            } else {
                XposedBridge.log(
                    "$TAG: [msgr-ar] cold-start open video skip k=$primaryKey eq8=$hasAttach urls=${rowHttpUrls.size} diag=$diagTokens (no video template yet)"
                )
            }
            continue
        }
        if (isAudio) {
            if (rowPks.isNotEmpty() && rowUuids.isNotEmpty()) {
                val candidates = LinkedHashSet<String>()
                for (pk in rowPks) {
                    for (u in rowUuids) {
                        candidates.add("msys://com.facebook.orca.tam-attachment/$pk/$u?content_type=1&is_decouple_tam=true")
                    }
                }
                val matched = candidates.filter { resolveTamMapping(ctx, it) != null }
                val chosen = matched.firstOrNull() ?: candidates.first()
                val aJson = JSONObject().apply {
                    put("ver", appVersionCode)
                    put("ts", System.currentTimeMillis())
                    put("type", TYPE_AUDIO)
                    put("uri", chosen)
                    put("dur", 0L)
                    put("summary", Strings.summaryVoice(Strings.isVietnamese(resolveAppContext())))
                }
                val dlList = if (matched.isNotEmpty()) matched else candidates.take(4)
                archiveSnapshotAsync(ctx, MemorySnapshot(aJson, emptyList(), dlList), keys)
                XposedBridge.log(
                    "$TAG: [msgr-ar] cold-start archived AUDIO k=$primaryKey eq8=$hasAttach pk=${rowPks.first()} " +
                        "matched=${matched.size} uris=${dlList.size}"
                )
                return true
            } else if (rowHttpUrls.isNotEmpty()) {
                val audioUrl = rowHttpUrls.firstOrNull({ isLikelyAudioCdnUrl(it) }) ?: rowHttpUrls.first()
                val aJson = JSONObject().apply {
                    put("ver", appVersionCode)
                    put("ts", System.currentTimeMillis())
                    put("type", TYPE_AUDIO)
                    put("uri", audioUrl)
                    put("dur", 0L)
                    put("summary", Strings.summaryVoice(Strings.isVietnamese(resolveAppContext())))
                }
                archiveSnapshotAsync(ctx, MemorySnapshot(aJson, emptyList(), listOf(audioUrl)), keys)
                XposedBridge.log(
                    "$TAG: [msgr-ar] cold-start archived AUDIO k=$primaryKey eq8=$hasAttach open=true urls=${rowHttpUrls.size}"
                )
                return true
            } else {
                XposedBridge.log(
                    "$TAG: [msgr-ar] cold-start audio skip k=$primaryKey eq8=$hasAttach pks=${rowPks.size} uuids=${rowUuids.size} diag=$diagTokens"
                )
                continue
            }
        }
        if (isDoc) {
            val isOpenDoc = rowHttpUrls.isNotEmpty() && rowPks.isEmpty()
            val directUrl = if (rowHttpUrls.isNotEmpty()) {
                rowHttpUrls.firstOrNull { u ->
                    val low = u.lowercase()
                    low.contains("cdn.fbsbx.com") && !low.contains("rsrc.php")
                } ?: rowHttpUrls.firstOrNull { u ->
                    val low = u.lowercase()
                    !low.contains("l.facebook.com") && !low.contains("lm.facebook.com") && !low.contains("l.messenger.com")
                } ?: unwrapFacebookRedirectUrl(rowHttpUrls.first())
            } else null
            val resolvedUri = when {
                isOpenDoc && directUrl != null -> directUrl
                rowUris.isNotEmpty() -> fullUri ?: rowUris.first()
                rowPks.isNotEmpty() && rowUuids.isNotEmpty() ->
                    "msys://com.facebook.orca.tam-attachment/${rowPks.first()}/${rowUuids.first()}?content_type=1&is_decouple_tam=true"
                directUrl != null -> directUrl
                else -> null
            }
            if (resolvedUri != null) {
                val fName = docFileName?.takeIf { it.isNotEmpty() }
                    ?: resolvedUri.substringAfterLast('/').substringBefore('?').takeIf { it.contains('.') && it.length <= 120 }
                    ?: "file.bin"
                val fMime = docMime ?: guessDocMimeFromName(fName)
                val dObj = if (resolvedUri.startsWith("msys://")) {
                    loadValidTemplate(DOC_TEMPLATE_FILE)
                } else {
                    loadValidTemplate(OPEN_DOC_TEMPLATE_FILE) ?: loadValidTemplate(DOC_TEMPLATE_FILE)
                }
                if (dObj != null) {
                    val dItem = unmarshalParcelableBase64(dObj.optString("item"), DOC_CLS, cl)
                    if (dItem != null) {
                        rewriteDocTemplateFields(dItem, resolvedUri, fName, fMime, docFileSize)
                        val b64 = (dItem as? Parcelable)?.let { marshalParcelableBase64(it) }
                        if (b64 != null) {
                            val dJson = JSONObject().apply {
                                put("ver", appVersionCode)
                                put("ts", System.currentTimeMillis())
                                put("type", TYPE_DOC)
                                put("items", JSONArray().put(b64))
                                put("firstFileName", fName)
                                put("summary", Strings.summaryFile(Strings.isVietnamese(resolveAppContext()), fName, 1))
                            }
                            archiveSnapshotAsync(ctx, MemorySnapshot(dJson, emptyList(), listOf(resolvedUri)), keys)
                            XposedBridge.log(
                                "$TAG: [msgr-ar] cold-start archived DOC k=$primaryKey open=${!resolvedUri.startsWith("msys://")} " +
                                    "ext=${fName.substringAfterLast('.', "").take(8)} mime=$fMime size=$docFileSize"
                            )
                            return true
                        }
                    }
                } else if (!resolvedUri.startsWith("msys://")) {
                    // Fallback without doc template yet: save XMA/link AND immediately download the file bytes!
                    val xJson = JSONObject().apply {
                        put("ver", appVersionCode)
                        put("ts", System.currentTimeMillis())
                        put("type", TYPE_XMA)
                        put("text", "${Strings.summaryFile(Strings.isVietnamese(resolveAppContext()), fName, 1)}\n$resolvedUri")
                        put("urls", JSONArray().put(resolvedUri))
                        put("firstFileName", fName)
                    }
                    archiveSnapshotAsync(ctx, MemorySnapshot(xJson, emptyList(), listOf(resolvedUri)), keys)
                    XposedBridge.log(
                        "$TAG: [msgr-ar] cold-start archived DOC-LINK k=$primaryKey ext=${fName.substringAfterLast('.', "").take(8)} (no doc template yet)"
                    )
                    return true
                } else {
                    XposedBridge.log("$TAG: [msgr-ar] cold-start doc skip k=$primaryKey (no doc_template yet)")
                }
            }
            continue
        }
        if (rowUris.isEmpty() || (skipNonPhoto && mime == null)) {
            XposedBridge.log(
                "$TAG: [msgr-ar] cold-start attach noUri k=$primaryKey eq8=$hasAttach aRow=$aRow/$attCount " +
                    "cols=$colLimit skipNonPhoto=$skipNonPhoto mime=$mime pks=${rowPks.size} uuids=${rowUuids.size} diag=$diagTokens"
            )
            continue
        }
        allUris.addAll(rowUris)

        val isStickerAsset = !skipNonPhoto && mime?.startsWith("image/") == true &&
            learnedAttachTypeCol >= 0 && learnedStickerAssetTypeVal > 0 &&
            readColInt(aRow, learnedAttachTypeCol) == learnedStickerAssetTypeVal
        if (isStickerAsset) {
            val saTmpl = if (isOpenPhoto) {
                openStickerAssetTemplate ?: tamStickerAssetTemplate
            } else {
                tamStickerAssetTemplate ?: openStickerAssetTemplate
            }
            val fallbackPhotoTmpl = if (isOpenPhoto) (openPhotoTemplate ?: tamPhotoTemplate) else tamPhotoTemplate
            val chosenTmpl = saTmpl ?: fallbackPhotoTmpl
            val saB64Tmpl = chosenTmpl?.optString("item").orEmpty()
            val saMsgIdTmpl = chosenTmpl?.optString("msgId").orEmpty()
            if (saB64Tmpl.isNotEmpty()) {
                val photoItem = unmarshalParcelableBase64(saB64Tmpl, PHOTO_CLS, cl)
                if (photoItem != null) {
                    val chosenFull = fullUri ?: thumbUri ?: rowUris.first()
                    for (f in photoItem.javaClass.declaredFields) {
                        if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                        runCatching {
                            f.isAccessible = true
                            when (val v = f.get(photoItem)) {
                                is String -> when {
                                    v.startsWith("tam-photo:") || v.startsWith("tam-thumbnail:") -> f.set(photoItem, null)
                                    v.startsWith("msys://") || v.startsWith("file://") || v.startsWith("https://") || v.startsWith("http://") ->
                                        f.set(photoItem, chosenFull)
                                    v.startsWith("image/") -> f.set(photoItem, mime ?: "image/webp")
                                    saMsgIdTmpl.length >= 4 && v == saMsgIdTmpl -> f.set(photoItem, primaryKey)
                                    v.startsWith("$") && v.length in 32..40 -> f.set(photoItem, java.util.UUID.randomUUID().toString())
                                }
                                is Uri -> {
                                    val vs = v.toString()
                                    if (vs.startsWith("msys://") || vs.startsWith("file://") || vs.startsWith("https://") || vs.startsWith("http://")) {
                                        f.set(photoItem, Uri.parse(chosenFull))
                                    }
                                }
                            }
                        }
                    }
                    val b64 = (photoItem as? Parcelable)?.let { marshalParcelableBase64(it) }
                    if (b64 != null) {
                        val saJson = JSONObject().apply {
                            put("ver", appVersionCode)
                            put("ts", System.currentTimeMillis())
                            put("type", TYPE_STICKER_ASSET)
                            put("item", b64)
                            put("summary", Strings.summarySticker(Strings.isVietnamese(resolveAppContext())))
                        }
                        archiveSnapshotAsync(ctx, MemorySnapshot(saJson, emptyList(), rowUris.toList()), keys)
                        XposedBridge.log(
                            "$TAG: [msgr-ar] cold-start archived STICKER_ASSET k=$primaryKey eq8=$hasAttach " +
                                "open=$isOpenPhoto mime=$mime tmpl=${if (saTmpl != null) "sticker" else "photo-fb"} uris=${rowUris.size}"
                        )
                        return true
                    }
                }
            }
        }

        val isGif = !skipNonPhoto && mime?.startsWith("image/") == true && (
            mime.equals("image/gif", ignoreCase = true) ||
                (learnedAttachTypeCol >= 0 && learnedGifTypeVal > 0 && readColInt(aRow, learnedAttachTypeCol) == learnedGifTypeVal) ||
                rowHttpUrls.any { u ->
                    val low = u.lowercase()
                    low.contains("entity_type=6") || low.contains("giphy") || low.contains("tenor")
                }
            )
        val gifTmpl = if (isGif) {
            if (isOpenPhoto) (openGifTemplate ?: tamGifTemplate) else (tamGifTemplate ?: openGifTemplate)
        } else null
        val selectedPhotoTemplate = gifTmpl ?: (if (isOpenPhoto) (openPhotoTemplate ?: tamPhotoTemplate) else tamPhotoTemplate)
        val templateB64 = selectedPhotoTemplate?.optString("item").orEmpty()
        val templateMsgId = selectedPhotoTemplate?.optString("msgId").orEmpty()
        if (isGif) archivedAsGif = true
        if (templateB64.isNotEmpty()) {
            val photoItem = unmarshalParcelableBase64(templateB64, PHOTO_CLS, cl)
            if (photoItem != null) {
                val chosenFull = fullUri ?: thumbUri ?: rowUris.first()
                val chosenThumb = thumbUri ?: fullUri ?: chosenFull
                for (f in photoItem.javaClass.declaredFields) {
                    if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                    runCatching {
                        f.isAccessible = true
                        when (val v = f.get(photoItem)) {
                            is String -> when {
                                v.startsWith("tam-photo:") -> f.set(photoItem, "tam-photo:$primaryKey:$aRow")
                                v.startsWith("tam-thumbnail:") -> f.set(photoItem, "tam-thumbnail:$primaryKey:$aRow")
                                v.startsWith("msgr_media:/") -> f.set(photoItem, chosenFull)
                                v.startsWith("msys://") || v.startsWith("file://") || v.startsWith("https://") || v.startsWith("http://") -> {
                                    val isThumb = if (v.contains(".tam-attachment/")) {
                                        v.substringAfter(".tam-attachment/").substringBefore('?').split('/').size == 3
                                    } else {
                                        isOpenThumbUrl(v)
                                    }
                                    f.set(photoItem, if (isThumb) chosenThumb else chosenFull)
                                }
                                v.startsWith("image/") -> f.set(photoItem, mime ?: if (isGif) "image/webp" else "image/jpeg")
                                templateMsgId.length >= 4 && v == templateMsgId -> f.set(photoItem, primaryKey)
                                v.length in 10..20 && v.all { c -> c in '0'..'9' } && v != primaryKey -> {
                                    val u = java.util.UUID.nameUUIDFromBytes("$primaryKey:$aRow:$chosenFull".toByteArray(Charsets.UTF_8))
                                    val detNumId = (
                                        (u.mostSignificantBits and Long.MAX_VALUE) % 8_999_999_999_999_999L +
                                            1_000_000_000_000_000L
                                        ).toString()
                                    f.set(photoItem, detNumId)
                                }
                                (v.startsWith("$") && v.length in 32..40) || isUuidStr(v) ->
                                    f.set(photoItem, java.util.UUID.randomUUID().toString().uppercase())
                            }
                            is Uri -> {
                                val vs = v.toString()
                                if (vs.startsWith("msgr_media:/")) {
                                    f.set(photoItem, Uri.parse(chosenFull))
                                } else if (vs.startsWith("msys://") || vs.startsWith("file://") || vs.startsWith("https://") || vs.startsWith("http://")) {
                                    val isThumb = if (vs.contains(".tam-attachment/")) {
                                        vs.substringAfter(".tam-attachment/").substringBefore('?').split('/').size == 3
                                    } else {
                                        isOpenThumbUrl(vs)
                                    }
                                    f.set(photoItem, Uri.parse(if (isThumb) chosenThumb else chosenFull))
                                }
                            }
                        }
                    }
                }
                (photoItem as? Parcelable)?.let { marshalParcelableBase64(it) }?.let(itemsArr::put)
            }
        }
    }

    if (allUris.isEmpty()) return false
    if (itemsArr.length() == 0) {
        // No photo template yet: still kick off TAM mirroring + 1-UUID backfill for every URI!
        val dummyJson = JSONObject().apply {
            put("ver", appVersionCode)
            put("ts", System.currentTimeMillis())
            put("type", TYPE_OTHER)
        }
        archiveSnapshotAsync(ctx, MemorySnapshot(dummyJson, emptyList(), allUris.toList()), keys, saveRecord = false)
        XposedBridge.log("$TAG: [msgr-ar] cold-start mirrored ${allUris.size} URI(s) k=$primaryKey eq8=$hasAttach (no photo_template yet)")
        return true
    }

    val isAllGif = archivedAsGif && itemsArr.length() == 1
    val voMeta = extractColdStartViewOnceMeta(
        attWrapObj,
        msgList,
        row,
        isE2ee = allUris.any { it.contains(".tam-attachment/") },
    )
    val json = JSONObject().apply {
        put("ver", appVersionCode)
        put("ts", System.currentTimeMillis())
        put("type", TYPE_PHOTO)
        put("items", itemsArr)
        put("summary", if (isAllGif) Strings.summaryGif(Strings.isVietnamese(resolveAppContext())) else Strings.summaryPhoto(Strings.isVietnamese(resolveAppContext()), itemsArr.length()))
        if (voMeta != null) put("voMeta", voMeta)
    }
    archiveSnapshotAsync(ctx, MemorySnapshot(json, emptyList(), allUris.toList()), keys)
    XposedBridge.log(
        "$TAG: [msgr-ar] cold-start archived ${if (isAllGif) "GIF" else "PHOTO"} k=$primaryKey eq8=$hasAttach items=${itemsArr.length()} uris=${allUris.size} vo=${voMeta != null}"
    )
    return true
}
