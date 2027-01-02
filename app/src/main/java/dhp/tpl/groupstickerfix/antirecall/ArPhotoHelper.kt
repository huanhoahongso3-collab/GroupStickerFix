package dhp.tpl.groupstickerfix

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import de.robv.android.xposed.XposedBridge
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * Photo quality ranking, TAM SharedPreferences resolution/backfill, and promoteThumbnailToFullRes().
 */
private val photoWaitTimedOutKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

internal fun MessengerAntiRecall.uriQualityScore(uri: String): Int = when {
    uri.contains("content_type=1") -> 2
    uri.contains("content_type=0") -> 0
    else -> 1
}

internal fun MessengerAntiRecall.resolveLocalPhotoCandidate(
    ctx: Context?,
    keys: List<String>,
    rawUri: String,
    allowAnyMediaFallback: Boolean = true,
): Pair<String, Int>? {
    val rawScore = uriQualityScore(rawUri)
    var bestUri: String? = null
    var bestScore = -1
    var bestSize = -1L

    fun consider(file: File, score: Int) {
        if (!file.isFile) return
        val len = file.length()
        if (len <= 0L) return
        if (score > bestScore || (score == bestScore && len > bestSize)) {
            bestUri = Uri.fromFile(file).toString()
            bestScore = score
            bestSize = len
        }
    }

    if (rawUri.startsWith("file://")) {
        val p = extractLocalFilePath(rawUri)
        if (p != null) {
            val f = File(p)
            if (f.isFile && f.length() > 0L) {
                bestUri = rawUri
                bestScore = rawScore
                bestSize = f.length()
                if (rawScore >= 2) return bestUri!! to bestScore
            }
        }
    }
    if (ctx == null) return bestUri?.let { it to bestScore }
    val mediaDir = File(File(ctx.filesDir, VAULT_DIR), MEDIA_DIR)
    // 0) Fast in-memory cache populated immediately on mirror (avoids JSON flush race)
    mirroredUriPathCache[rawUri]?.let { cachedPath ->
        val cf = File(cachedPath)
        if (cf.isFile && cf.length() > 0L) {
            consider(cf, rawScore)
            if (bestScore >= 2) return bestUri!! to bestScore
        }
    }
    // 1) Fast path: check TAM mapping -> prefer mirrored vault copy if present, else bank file
    if (rawUri.startsWith("msys://")) {
        val tam = resolveTamMapping(ctx, rawUri)
        if (tam != null) {
            val safeName = File(tam.localPath).name.replace(Regex("[^a-zA-Z0-9._-]"), "_").takeLast(48)
            val vaultFile = File(mediaDir, "${hashKey(tam.localPath).take(24)}_$safeName")
            if (vaultFile.isFile && vaultFile.length() > 0L) {
                consider(vaultFile, rawScore)
            } else {
                consider(File(tam.localPath), rawScore)
            }
            if (bestScore >= 2) return bestUri!! to bestScore
        }
    }
    // 2) Vault record JSON lookup: prefer content_type=1 over content_type=0, then largest non-empty file
    if (keys.isNotEmpty()) {
        val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
        val tamPkPrefix = if (rawUri.contains(".tam-attachment/")) {
            val rest = rawUri.substringAfter(".tam-attachment/")
            val pk = rest.substringBefore('/')
            if (pk.isNotEmpty() && pk.all { it in '0'..'9' }) ".tam-attachment/$pk/" else null
        } else null
        for (k in keys) {
            val rf = File(recDir, "${hashKey(k)}.json")
            if (!rf.isFile) continue
            val mediaMap = runCatching { JSONObject(rf.readText(Charsets.UTF_8)).optJSONObject("media") }.getOrNull() ?: continue
            var matchedInRecord = false
            val exactFileName = mediaMap.optString(rawUri)
            if (exactFileName.isNotEmpty()) {
                val vf = File(mediaDir, exactFileName)
                if (vf.isFile && vf.length() > 0L) {
                    consider(vf, rawScore)
                    matchedInRecord = true
                }
            }
            if (tamPkPrefix != null) {
                val it = mediaMap.keys()
                while (it.hasNext()) {
                    val mk = it.next()
                    if (!mk.contains(tamPkPrefix)) continue
                    val fileName = mediaMap.optString(mk)
                    if (fileName.isEmpty()) continue
                    val vf = File(mediaDir, fileName)
                    if (vf.isFile && vf.length() > 0L) {
                        consider(vf, uriQualityScore(mk))
                        matchedInRecord = true
                    }
                }
            }
            if (!matchedInRecord && allowAnyMediaFallback) {
                val it = mediaMap.keys()
                while (it.hasNext()) {
                    val mk = it.next()
                    val fileName = mediaMap.optString(mk)
                    if (fileName.isEmpty()) continue
                    val vf = File(mediaDir, fileName)
                    if (vf.isFile && vf.length() > 0L) {
                        consider(vf, uriQualityScore(mk))
                    }
                }
            }
        }
    }
    return bestUri?.let { it to bestScore }
}

internal fun MessengerAntiRecall.resolveLocalUriForPhoto(
    ctx: Context?,
    keys: List<String>,
    rawUri: String,
    allowAnyMediaFallback: Boolean = true,
): String? = resolveLocalPhotoCandidate(ctx, keys, rawUri, allowAnyMediaFallback)?.first

internal fun MessengerAntiRecall.cloneParcelable(p: Parcelable, cl: ClassLoader): Parcelable? {
    val parcel = Parcel.obtain()
    return try {
        p.writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        val cls = Class.forName(p.javaClass.name, false, cl)
        @Suppress("UNCHECKED_CAST")
        val creator = cls.getField("CREATOR").get(null) as Parcelable.Creator<Any>
        creator.createFromParcel(parcel) as? Parcelable
    } catch (_: Throwable) {
        null
    } finally {
        parcel.recycle()
    }
}

internal fun MessengerAntiRecall.formatPhotoItemFields(item: Any): String {
    val sb = StringBuilder()
    var c: Class<*>? = item.javaClass
    while (c != null && c != Any::class.java) {
        for (f in c.declaredFields) {
            if (Modifier.isStatic(f.modifiers)) continue
            val valStr = runCatching {
                f.isAccessible = true
                when (val v = f.get(item)) {
                    null -> "null"
                    is String -> when {
                        v.contains("://") -> "${v.substringBefore("://")}://...${v.takeLast(22)}(len=${v.length})"
                        v.length > 44 -> "${v.take(24)}...${v.takeLast(12)}(len=${v.length})"
                        else -> "\"$v\""
                    }
                    is Uri -> {
                        val s = v.toString()
                        "Uri(${s.substringBefore("://")}://...${s.takeLast(22)})"
                    }
                    is Boolean, is Number, is Char -> v.toString()
                    is Enum<*> -> "Enum(${v.name})"
                    is Collection<*> -> "Col(n=${v.size})"
                    is Map<*, *> -> "Map(n=${v.size})"
                    else -> v.javaClass.simpleName
                }
            }.getOrDefault("err")
            if (valStr != "null" && valStr != "0" && valStr != "false") {
                if (sb.isNotEmpty()) sb.append(" ")
                sb.append(f.name).append(':').append(f.type.simpleName).append('=').append(valStr)
            }
        }
        c = c.superclass
    }
    return sb.toString()
}

internal fun MessengerAntiRecall.promoteThumbnailToFullRes(msg: Any, keys: List<String> = emptyList()) {
    val isPhotoMsg = photoModel?.msgCls?.isInstance(msg) == true
    val isStickerAssetMsg = !isPhotoMsg && stickerAssetModel?.msgCls?.isInstance(msg) == true
    val rawList: List<*>? = when {
        isPhotoMsg -> runCatching { photoMsgListField?.get(msg) as? List<*> }.getOrNull()
        isStickerAssetMsg -> runCatching { stickerAssetMsgPhotoField?.get(msg)?.let { listOf(it) } }.getOrNull()
        else -> return
    }
    if (rawList.isNullOrEmpty()) {
        XposedBridge.log(
            "$TAG: [msgr-ar] photo-fix EMPTY k=${keys.firstOrNull()} list=${if (rawList == null) "null" else "0"}"
        )
        return
    }
    val cl = msg.javaClass.classLoader
    val list = ArrayList<Any?>(rawList.size)
    var anyCloned = false
    for (orig in rawList) {
        val cloned = if (orig is Parcelable && cl != null) cloneParcelable(orig, cl) else null
        if (cloned != null) {
            list.add(cloned)
            anyCloned = true
        } else {
            list.add(orig)
        }
    }
    if (anyCloned) {
        if (isPhotoMsg) {
            runCatching {
                val copyOf = immutableListCopyOf
                val newList = if (copyOf != null) copyOf.invoke(null, list.filterNotNull()) else list.filterNotNull()
                photoMsgListField?.set(msg, newList)
            }
        } else if (isStickerAssetMsg) {
            runCatching {
                list.firstOrNull()?.let { stickerAssetMsgPhotoField?.set(msg, it) }
            }
        }
    }
    val ctx = resolveAppContext()
    // Pre-scan shared numeric photo IDs across multi-photo items so Open/Group cold-start
    // albums (where all items inherit the template's single numeric attachment ID instead of
    // E2EE's 36-char UUID) get distinct deterministic IDs per photo and every photo opens.
    val sharedNumericVals = if (isPhotoMsg && list.size > 1) {
        val counts = HashMap<String, Int>()
        for (itObj in list) {
            if (itObj == null) continue
            val perItem = HashSet<String>()
            for (f in itObj.javaClass.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type != String::class.java) continue
                val sv = runCatching { f.isAccessible = true; f.get(itObj) as? String }.getOrNull() ?: continue
                if (sv.length in 10..20 && sv.all { c -> c in '0'..'9' }) perItem.add(sv)
            }
            for (s in perItem) counts[s] = (counts[s] ?: 0) + 1
        }
        counts.filterValues { it >= 2 }.keys
    } else {
        emptySet()
    }
    for ((idx, item) in list.withIndex()) {
        if (item == null) continue
        runCatching {
            var thumbKeyField: Field? = null
            var fullKeyField: Field? = null
            val extraKeys = LinkedHashSet<String>()
            val strUriFields = ArrayList<Pair<Field, String>>()
            val uriFields = ArrayList<Pair<Field, Uri>>()
            for (f in item.javaClass.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                f.isAccessible = true
                when (val v = f.get(item)) {
                    is String -> when {
                        v.startsWith("tam-thumbnail:") -> {
                            thumbKeyField = f
                            v.removePrefix("tam-thumbnail:").substringBefore(':').takeIf { it.length >= 6 }?.let(extraKeys::add)
                        }
                        v.startsWith("tam-photo:") -> {
                            fullKeyField = f
                            v.removePrefix("tam-photo:").substringBefore(':').takeIf { it.length >= 6 }?.let(extraKeys::add)
                        }
                        v.startsWith("msys://") || v.startsWith("https://") || v.startsWith("http://") || v.startsWith("file://") ->
                            strUriFields.add(f to v)
                    }
                    is Uri -> {
                        val s = v.toString()
                        if (s.startsWith("msys://") || s.startsWith("https://") || s.startsWith("http://") || s.startsWith("file://")) {
                            uriFields.add(f to v)
                        }
                    }
                }
            }
            val itemLookupKeys = if (extraKeys.isEmpty()) keys else (keys + extraKeys).distinct()
            // Evaluate all URI candidates and pick content_type=1 over content_type=0,
            // tie-breaking by largest non-empty local file size.
            val allowAnyFallback = (list.size == 1)
            val seenUris = HashSet<String>()
            var preferredStr: String? = null
            var bestScore = -1
            var bestSize = -1L
            val candidateUris = ArrayList<String>(strUriFields.size + uriFields.size)
            for ((_, u) in strUriFields) candidateUris.add(u)
            for ((_, u) in uriFields) candidateUris.add(u.toString())
            for (u in candidateUris) {
                if (!seenUris.add(u)) continue
                val resolved = resolveLocalPhotoCandidate(ctx, itemLookupKeys, u, allowAnyFallback) ?: continue
                val size = extractLocalFilePath(resolved.first)?.let { File(it).length() } ?: 0L
                if (size <= 0L) continue
                if (resolved.second > bestScore || (resolved.second == bestScore && size > bestSize)) {
                    preferredStr = resolved.first
                    bestScore = resolved.second
                    bestSize = size
                }
            }
            if (preferredStr != null) {
                photoWaitTimedOutKeys.removeAll(keys.toSet())
            }
            // Fast-recall race: when Messenger recalls an E2EE photo right before TAM finishes writing
            // the mapping/file (usually 1-4s), waiting briefly off the UI thread resolves it on the
            // very first render instead of handing a dead msys:// spinner to Fresco.
            if (preferredStr == null && ctx != null && Looper.myLooper() != Looper.getMainLooper() &&
                seenUris.any { it.contains(".tam-attachment/") } &&
                keys.none { it in photoWaitTimedOutKeys }
            ) {
                val nowWait = System.currentTimeMillis()
                if (nowWait - (photoWaitWindowStartMs.get() ?: 0L) > 15_000L) {
                    photoWaitWindowStartMs.set(nowWait)
                    photoWaitWindowSpentMs.set(0L)
                }
                val spentBefore = photoWaitWindowSpentMs.get() ?: 0L
                val remainingBudget = (3_000L - spentBefore).coerceAtMost(1_500L)
                if (remainingBudget >= 200L) {
                    val startWait = System.currentTimeMillis()
                    val deadline = startWait + remainingBudget
                    while (preferredStr == null && System.currentTimeMillis() < deadline) {
                        try {
                            Thread.sleep(200L)
                        } catch (_: InterruptedException) {
                            break
                        }
                        for (u in seenUris) {
                            val resolved = resolveLocalPhotoCandidate(ctx, itemLookupKeys, u, allowAnyFallback) ?: continue
                            val size = extractLocalFilePath(resolved.first)?.let { File(it).length() } ?: 0L
                            if (size <= 0L) continue
                            if (resolved.second > bestScore || (resolved.second == bestScore && size > bestSize)) {
                                preferredStr = resolved.first
                                bestScore = resolved.second
                                bestSize = size
                            }
                        }
                    }
                    val waitedMs = System.currentTimeMillis() - startWait
                    photoWaitWindowSpentMs.set(spentBefore + waitedMs)
                    if (preferredStr != null) {
                        photoWaitTimedOutKeys.removeAll(keys.toSet())
                        XposedBridge.log(
                            "$TAG: [msgr-ar] photo-wait ok k=${keys.firstOrNull()} waited=${waitedMs}ms bytes=$bestSize score=$bestScore"
                        )
                    } else {
                        photoWaitTimedOutKeys.addAll(keys)
                        XposedBridge.log(
                            "$TAG: [msgr-ar] photo-wait timeout k=${keys.firstOrNull()} waited=${waitedMs}ms"
                        )
                    }
                }
            }
            var keyRw = 0
            val rewrittenCount = if (preferredStr != null) {
                var cnt = 0
                for ((f, v) in strUriFields) {
                    if (v != preferredStr) { f.set(item, preferredStr); cnt++ }
                }
                val preferredUri = Uri.parse(preferredStr)
                for ((f, v) in uriFields) {
                    if (v.toString() != preferredStr) { f.set(item, preferredUri); cnt++ }
                }
                // Clear tam-photo:/tam-thumbnail: stable cache keys when rewriting to local file://
                // (matching OPEN_PHOTO, GIF, and STICKER_ASSET) so Messenger/TAM never stalls
                // on a missing/in-flight keyed cache entry showing blur + spinner.
                if (fullKeyField != null && fullKeyField.get(item) != null) {
                    fullKeyField.set(item, null)
                    keyRw++
                }
                if (thumbKeyField != null && thumbKeyField.get(item) != null) {
                    thumbKeyField.set(item, null)
                    keyRw++
                }
                // Give each restored photo a deterministic UUID (E2EE) or numeric ID (Open/Group)
                // derived from its local file name so multi-photo cold-start items don't collide
                // on the template's shared photo ID (which makes tapping photo 2/3 open photo 1).
                val localName = extractLocalFilePath(preferredStr)?.let { File(it).name }
                if (localName != null) {
                    val nameUuid = java.util.UUID.nameUUIDFromBytes(localName.toByteArray(Charsets.UTF_8))
                    val detUuid = nameUuid.toString().uppercase()
                    val detNumId = (
                        (nameUuid.mostSignificantBits and Long.MAX_VALUE) % 8_999_999_999_999_999L +
                            1_000_000_000_000_000L
                        ).toString()
                    for (f in item.javaClass.declaredFields) {
                        if (Modifier.isStatic(f.modifiers) || f.type != String::class.java) continue
                        if (f === fullKeyField || f === thumbKeyField) continue
                        runCatching {
                            f.isAccessible = true
                            val sv = f.get(item) as? String ?: return@runCatching
                            if (sv.length == 36 && sv[8] == '-' && sv[13] == '-' && sv[18] == '-' && sv[23] == '-' &&
                                sv.all { c -> c == '-' || c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } &&
                                sv != detUuid
                            ) {
                                f.set(item, detUuid)
                            } else if (sv in sharedNumericVals && sv !in itemLookupKeys && sv != detNumId) {
                                f.set(item, detNumId)
                                keyRw++
                            }
                        }
                    }
                }
                applyRealPhotoBoundsIfTemplate(item, preferredStr)
                // Clear stale pending/loading/blur state flags inherited from an in-flight
                // E2EE Photo template (verified against clean E2EE Photo records: int flag=0,
                // boxed Integer state fields=null) so Messenger stops drawing blur + spinner
                // over a valid local file:// JPEG.
                var stateRw = 0
                if (isPhotoMsg) {
                    for (f in item.javaClass.declaredFields) {
                        if (Modifier.isStatic(f.modifiers)) continue
                        runCatching {
                            f.isAccessible = true
                            when (f.type) {
                                Int::class.javaPrimitiveType -> {
                                    if (f.getInt(item) == 1) {
                                        f.setInt(item, 0)
                                        stateRw++
                                    }
                                }
                                java.lang.Integer::class.java -> {
                                    val iv = f.get(item) as? Int
                                    if (iv != null && iv in 1..3) {
                                        f.set(item, null)
                                        stateRw++
                                    }
                                }
                            }
                        }
                    }
                }
                if (stateRw > 0) keyRw += stateRw
                if (isPhotoMsg && idx == 0 && photoDumpedRecalled.compareAndSet(false, true)) {
                    XposedBridge.log(
                        "$TAG: [msgr-ar] photo-dump[recalled] k=${keys.firstOrNull()} cls=${item.javaClass.simpleName} ${formatPhotoItemFields(item)}"
                    )
                }
                cnt
            } else {
                // Do not overwrite fullKeyField with thumbKey when unresolved (especially on multi-photo
                // albums where sibling items finish downloading at different times); only switch to an
                // already-mapped URI if present.
                if (strUriFields.size >= 2) {
                    val fallback = strUriFields.firstOrNull { (_, u) ->
                        ctx != null && resolveTamMapping(ctx, u) != null
                    }?.second
                    if (fallback != null) {
                        for ((f, v) in strUriFields) {
                            if (v != fallback) f.set(item, fallback)
                        }
                    }
                }
                if (uriFields.size >= 2) {
                    val fallback = uriFields.firstOrNull { (_, u) ->
                        ctx != null && resolveTamMapping(ctx, u.toString()) != null
                    }?.second
                    if (fallback != null) {
                        for ((f, v) in uriFields) {
                            if (v != fallback) f.set(item, fallback)
                        }
                    }
                }
                -1
            }
            if (rewrittenCount != 0 || keyRw != 0 || preferredStr == null) {
                val itemTag = if (list.size > 1) " item=${idx + 1}/${list.size}" else ""
                XposedBridge.log(
                    "$TAG: [msgr-ar] photo-fix k=${keys.firstOrNull()}$itemTag strUris=${strUriFields.size} " +
                        "pref=${preferredStr?.takeLast(40) ?: "NULL"} score=$bestScore bytes=$bestSize rw=$rewrittenCount keyRw=$keyRw"
                )
            }
            if (bestScore >= 0) {
                val pk = keys.firstOrNull()
                if (pk != null) {
                    val prev = photoPromotedMinScore[pk]
                    if (idx == 0 || prev == null || bestScore < prev) {
                        photoPromotedMinScore[pk] = bestScore
                    }
                }
            }
        }
    }
}

internal fun MessengerAntiRecall.isAlreadyPromotedPhoto(msg: Any): Boolean {
    if (photoModel?.msgCls?.isInstance(msg) != true) return false
    val list = runCatching { photoMsgListField?.get(msg) as? List<*> }.getOrNull() ?: return false
    if (list.isEmpty()) return false
    for (item in list) {
        if (item == null) continue
        var hasLocalFile = false
        var hasRemoteUri = false
        var hasUnrewrittenKey = false
        for (f in item.javaClass.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
            val v = runCatching {
                f.isAccessible = true
                f.get(item)
            }.getOrNull() ?: continue
            when (v) {
                is String -> when {
                    v.startsWith("tam-photo:") || v.startsWith("tam-thumbnail:") -> hasUnrewrittenKey = true
                    v.startsWith("file://") -> hasLocalFile = true
                    v.startsWith("msys://") || v.startsWith("https://") || v.startsWith("http://") -> hasRemoteUri = true
                }
                is Uri -> {
                    val s = v.toString()
                    if (s.startsWith("file://")) hasLocalFile = true
                    else if (s.startsWith("msys://") || s.startsWith("https://") || s.startsWith("http://")) hasRemoteUri = true
                }
            }
        }
        if (!hasLocalFile || hasRemoteUri || hasUnrewrittenKey) return false
    }
    return true
}

private data class PhotoDimFields(
    val photoHeight: Field?,
    val photoWidth: Field?,
    val thumbHeight: Field?,
    val thumbWidth: Field?,
    val aspectRatio: Field?,
)

private val photoDimFieldsCache = java.util.concurrent.ConcurrentHashMap<Class<*>, PhotoDimFields>()

private fun resolvePhotoDimFields(item: Any): PhotoDimFields {
    val cls = item.javaClass
    photoDimFieldsCache[cls]?.let { return it }

    var photoH: Field? = null
    var photoW: Field? = null
    var thumbH: Field? = null
    var thumbW: Field? = null
    val sentinel = 7654321

    for (f in cls.declaredFields) {
        if (Modifier.isStatic(f.modifiers) || f.type != Int::class.javaPrimitiveType) continue
        runCatching {
            f.isAccessible = true
            val orig = f.getInt(item)
            try {
                f.setInt(item, sentinel)
                val s = item.toString()
                when {
                    s.contains("photoHeightPx=$sentinel") -> photoH = f
                    s.contains("photoWidthPx=$sentinel") -> photoW = f
                    s.contains("thumbnailHeightPx=$sentinel") -> thumbH = f
                    s.contains("thumbnailWidthPx=$sentinel") -> thumbW = f
                    photoH == null && s.contains("height=$sentinel") -> photoH = f
                    photoW == null && s.contains("width=$sentinel") -> photoW = f
                }
            } finally {
                f.setInt(item, orig)
            }
        }
    }

    val aspectField = runCatching {
        if (!item.toString().contains("aspectRatio=")) return@runCatching null
        val floats = cls.declaredFields.filter {
            !Modifier.isStatic(it.modifiers) &&
                (it.type == java.lang.Float::class.java || it.type == Float::class.javaPrimitiveType)
        }
        floats.singleOrNull()?.apply { isAccessible = true }
    }.getOrNull()

    return PhotoDimFields(photoH, photoW, thumbH, thumbW, aspectField).also {
        photoDimFieldsCache[cls] = it
    }
}

internal fun MessengerAntiRecall.applyRealPhotoBoundsIfTemplate(item: Any, localFileUri: String) {
    val path = extractLocalFilePath(localFileUri) ?: return
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { BitmapFactory.decodeFile(path, opts) }
    var rw = opts.outWidth
    var rh = opts.outHeight
    if (rw <= 0 || rh <= 0) return

    val orientation = runCatching {
        ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    if (orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
        orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
        orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
        orientation == ExifInterface.ORIENTATION_TRANSVERSE
    ) {
        val tmp = rw; rw = rh; rh = tmp
    }

    val fields = resolvePhotoDimFields(item)
    val hasAny = fields.photoHeight != null || fields.photoWidth != null ||
        fields.thumbHeight != null || fields.thumbWidth != null
    if (!hasAny) return

    runCatching {
        var changed = false
        fields.photoHeight?.let { f -> if (f.getInt(item) != rh) { f.setInt(item, rh); changed = true } }
        fields.photoWidth?.let { f -> if (f.getInt(item) != rw) { f.setInt(item, rw); changed = true } }
        fields.thumbHeight?.let { f -> if (f.getInt(item) != rh) { f.setInt(item, rh); changed = true } }
        fields.thumbWidth?.let { f -> if (f.getInt(item) != rw) { f.setInt(item, rw); changed = true } }
        fields.aspectRatio?.let { f ->
            if (f.get(item) != null) {
                val ratio = rw.toFloat() / rh.toFloat()
                if (f.get(item) != ratio) {
                    f.set(item, ratio)
                    changed = true
                }
            }
        }
        if (changed) {
            XposedBridge.log(
                "$TAG: [msgr-ar] photo-bounds fixed ${item.javaClass.simpleName} -> ${rw}x$rh (exif=$orientation)"
            )
        }
    }
}

internal fun MessengerAntiRecall.deriveFullResTamKey(key: String): String? {
    if (!key.contains(".tam-attachment/")) return null
    val prefix = key.substringBefore(".tam-attachment/") + ".tam-attachment/"
    val rest = key.substringAfter(".tam-attachment/").substringBefore('?')
    val parts = rest.split('/')
    if (parts.size != 3) return null
    val pk = parts[0]
    if (pk.isEmpty() || !pk.all { it in '0'..'9' }) return null
    if (parts[1].isEmpty() || parts[2].isEmpty()) return null
    return "$prefix$pk/${parts[2]}"
}

internal fun MessengerAntiRecall.restoreTamEntries(ctx: Context, mediaDir: File, tamMap: JSONObject?) {
    if (tamMap == null) return
    val it = tamMap.keys()
    while (it.hasNext()) {
        val meta = tamMap.optJSONObject(it.next()) ?: continue
        val prefName = meta.optString("pref")
        val key = meta.optString("key")
        val bankPath = meta.optString("bank")
        val fileName = meta.optString("file")
        if (prefName.isEmpty() || key.isEmpty() || bankPath.isEmpty() || fileName.isEmpty()) continue
        val mirrored = File(mediaDir, fileName)
        if (!mirrored.isFile || mirrored.length() <= 0L) continue
        runCatching {
            val bankFile = File(bankPath)
            if (!bankFile.exists() || bankFile.length() == 0L) {
                bankFile.parentFile?.mkdirs()
                mirrored.copyTo(bankFile, overwrite = true)
            }
            val sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE)
            val editor = sp.edit()
            var changed = false
            if (sp.getString(key, null) != bankPath) {
                editor.putString(key, bankPath)
                changed = true
            }
            if (!bankFile.name.startsWith("prev.")) {
                deriveFullResTamKey(key)?.let { fullKey ->
                    if (sp.getString(fullKey, null).isNullOrEmpty()) {
                        editor.putString(fullKey, bankPath)
                        changed = true
                        XposedBridge.log(
                            "$TAG: [msgr-ar] tam-backfill 1-uuid -> ${bankFile.name.takeLast(32)}"
                        )
                    }
                }
            }
            if (changed) editor.apply()
        }
    }
}

internal data class TamMapping(
    val prefName: String,
    val key: String,
    val localPath: String,
)

internal fun MessengerAntiRecall.upgradePrevToAttPath(localPath: String): String {
    val f = File(localPath)
    val name = f.name
    if (!name.startsWith("prev.")) return localPath
    val parent = f.parentFile ?: return localPath
    val att = File(parent, "att." + name.removePrefix("prev."))
    return if (att.isFile && att.length() > 0L) att.absolutePath else localPath
}

internal fun MessengerAntiRecall.resolveTamMapping(ctx: Context, uriStr: String): TamMapping? {
    if (!uriStr.startsWith("msys://") && !uriStr.contains(".tam-attachment/")) return null
    val lookupKey = "https://" + uriStr.substringAfter("://").substringBefore('?')
    cachedTamPrefName?.let { prefName ->
        val path = runCatching {
            ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE).getString(lookupKey, null)
        }.getOrNull()
        if (!path.isNullOrEmpty() && File(path).isFile) {
            return TamMapping(prefName, lookupKey, upgradePrevToAttPath(path))
        }
    }
    val now = System.currentTimeMillis()
    if (cachedTamPrefName != null && now - lastTamPrefScanMs < 10_000L) return null
    lastTamPrefScanMs = now
    val prefsDir = File(ctx.applicationInfo.dataDir, "shared_prefs")
    val xmlFiles = prefsDir.listFiles { f ->
        f.isFile && f.name.startsWith("media_platform_tam_uri_local_file_mapping_") && f.name.endsWith(".xml")
    } ?: return null
    for (xml in xmlFiles) {
        val prefName = xml.name.removeSuffix(".xml")
        val path = runCatching {
            ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE).getString(lookupKey, null)
        }.getOrNull()
        if (!path.isNullOrEmpty() && File(path).isFile) {
            cachedTamPrefName = prefName
            return TamMapping(prefName, lookupKey, upgradePrevToAttPath(path))
        }
    }
    return null
}
