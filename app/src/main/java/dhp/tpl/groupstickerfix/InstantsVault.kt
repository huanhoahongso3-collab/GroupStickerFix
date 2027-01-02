package dhp.tpl.groupstickerfix

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import de.robv.android.xposed.XposedBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Persistent local vault for Instants (Messenger & Instagram) inside the host app's private filesDir.
 * Stores the actual photo/video bytes so Instants remain viewable forever even after
 * being watched, expired (>24h), or deleted by the sender.
 */
object InstantsVault {
    private const val DIR_NAME = "gsf_instants_vault"
    private const val INDEX_NAME = "index.json"
    private const val REIMPORT_MARKER = ".gsf_reimported_internal_v1"
    private const val PRUNE_INTERVAL_MS = 10L * 60L * 1000L
    const val REQ_RESTORE_VAULT_ZIP = 0x4755

    private val io = Executors.newSingleThreadExecutor()
    private val inFlight = Collections.synchronizedSet(HashSet<String>())
    private val lock = Any()
    private val lastPruneMs = java.util.concurrent.atomic.AtomicLong(0L)

    data class Entry(
        val id: String,
        val fileName: String,
        val isVideo: Boolean,
        val savedAt: Long,
        val sizeBytes: Long,
        val sender: String = "",
    )

    private fun internalDir(ctx: Context): File =
        File(ctx.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun ensureNoMedia(dir: File) {
        runCatching {
            val nm = File(dir, ".nomedia")
            if (!nm.exists()) nm.createNewFile()
        }
    }

    /** Strictly private internal vault directory (filesDir/gsf_instants_vault). Zero automatic external writes. */
    fun vaultDir(ctx: Context): File = internalDir(ctx)

    fun avatarsDir(ctx: Context): File = File(internalDir(ctx), "avatars").apply { if (!exists()) mkdirs() }

    fun fileFor(ctx: Context, entry: Entry): File = File(internalDir(ctx), entry.fileName)

    fun avatarFileFor(ctx: Context, sender: String): File? {
        val clean = sender.trim()
        if (clean.isEmpty()) return null
        val key = stableId(null, "avatar:${clean.lowercase()}")
        return File(File(internalDir(ctx), "avatars"), "$key.jpg").takeIf { it.exists() && it.length() >= 256L }
    }

    fun autoDeletePrefKey(ctx: Context): String =
        if (ctx.packageName == Prefs.PKG_INSTAGRAM) {
            Prefs.INSTAGRAM_INSTANTS_AUTO_DELETE_DAYS
        } else {
            Prefs.MESSENGER_INSTANTS_AUTO_DELETE_DAYS
        }

    fun getAutoDeleteDays(ctx: Context): Int =
        HookPrefs.int(autoDeletePrefKey(ctx), 0).coerceIn(0, Prefs.AUTO_DELETE_MAX_DAYS)

    fun setAutoDeleteDays(ctx: Context, days: Int) {
        val clamped = days.coerceIn(0, Prefs.AUTO_DELETE_MAX_DAYS)
        val appCtx = ctx.applicationContext
        val key = autoDeletePrefKey(appCtx)
        HookPrefs.setLocalInt(key, clamped)
        io.execute {
            runCatching {
                appCtx.contentResolver.call(
                    Uri.parse("content://${Prefs.PROVIDER_AUTHORITY}"),
                    Prefs.METHOD_SET_AUTO_DELETE,
                    key,
                    Bundle().apply { putInt("days", clamped) },
                )
            }
        }
    }

    fun pruneExpired(ctx: Context, force: Boolean = false): Int {
        val appCtx = ctx.applicationContext
        val days = getAutoDeleteDays(appCtx)
        if (days <= 0) return 0
        val now = System.currentTimeMillis()
        if (!force && now - lastPruneMs.get() < PRUNE_INTERVAL_MS) return 0
        lastPruneMs.set(now)
        val cutoffMs = now - days * 86_400_000L
        return synchronized(lock) {
            val dir = internalDir(appCtx)
            val current = readIndexLocked(dir)
            val expired = ArrayList<Entry>()
            val kept = ArrayList<Entry>(current.size)
            for (e in current) {
                val f = File(dir, e.fileName)
                val ts = if (e.savedAt > 0L) e.savedAt else f.lastModified()
                if (ts > 0L && ts < cutoffMs) {
                    expired.add(e)
                } else {
                    kept.add(e)
                }
            }
            val keptNames = kept.map { it.fileName }.toHashSet()
            var removedOrphans = 0
            for (e in expired) {
                runCatching { File(dir, e.fileName).delete() }
            }
            dir.listFiles()?.forEach { f ->
                if (!f.isFile) return@forEach
                val n = f.name
                if (n == INDEX_NAME || n == ".nomedia" || n.endsWith(".tmp")) return@forEach
                if (n !in keptNames && f.lastModified() in 1L until cutoffMs) {
                    if (runCatching { f.delete() }.getOrDefault(false)) removedOrphans++
                }
            }
            if (expired.isNotEmpty()) {
                writeIndexLocked(dir, kept)
                XposedBridge.log("${Resolver.TAG}: auto-deleted ${expired.size} expired Instant(s) (>${days}d) and $removedOrphans orphan(s)")
            } else if (removedOrphans > 0) {
                XposedBridge.log("${Resolver.TAG}: auto-deleted $removedOrphans orphan Instant file(s) (>${days}d)")
            }
            expired.size
        }
    }

    fun pruneExpiredAsync(ctx: Context, force: Boolean = false) {
        val appCtx = ctx.applicationContext
        io.execute {
            runCatching { pruneExpired(appCtx, force = force) }
        }
    }

    /** One-time read-only import from legacy Documents/GroupStickerFix folder into private internal storage. */
    private fun importLegacyExternalOnce(ctx: Context) {
        val appCtx = ctx.applicationContext
        val marker = File(appCtx.filesDir, REIMPORT_MARKER)
        if (marker.exists()) return
        synchronized(lock) {
            if (marker.exists()) return
            val pkg = appCtx.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val oldExt = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "GroupStickerFix/$DIR_NAME/$pkg")
            if (oldExt.exists() && oldExt.isDirectory) {
                mergeVaultDirsLocked(src = oldExt, dst = internalDir(appCtx))
                XposedBridge.log("${Resolver.TAG}: imported legacy external vault into private storage (${oldExt.absolutePath} -> ${internalDir(appCtx).absolutePath})")
            }
            runCatching { marker.writeText("done:${System.currentTimeMillis()}") }
        }
    }

    private fun mergeVaultDirsLocked(src: File, dst: File) {
        if (!src.exists() || !src.isDirectory) return
        runCatching {
            if (!dst.exists()) dst.mkdirs()
            src.listFiles()?.forEach { f ->
                if (f.isFile && f.name != INDEX_NAME && f.name != ".nomedia" && !f.name.endsWith(".tmp")) {
                    val target = File(dst, f.name)
                    if (!target.exists()) {
                        f.copyTo(target, overwrite = false)
                    }
                }
            }
            val srcAv = File(src, "avatars")
            if (srcAv.exists() && srcAv.isDirectory) {
                val dstAv = File(dst, "avatars").apply { if (!exists()) mkdirs() }
                srcAv.listFiles()?.forEach { f ->
                    if (f.isFile && !f.name.endsWith(".tmp")) {
                        val target = File(dstAv, f.name)
                        if (!target.exists()) {
                            f.copyTo(target, overwrite = false)
                        }
                    }
                }
            }
            val srcIdx = File(src, INDEX_NAME)
            val dstIdx = File(dst, INDEX_NAME)
            if (srcIdx.exists() && srcIdx.length() > 2L) {
                val srcArr = runCatching { JSONArray(srcIdx.readText()) }.getOrElse { JSONArray() }
                val dstArr = runCatching {
                    if (dstIdx.exists()) JSONArray(dstIdx.readText()) else JSONArray()
                }.getOrElse { JSONArray() }
                val existingIds = HashSet<String>()
                for (i in 0 until dstArr.length()) {
                    dstArr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotEmpty() }?.let(existingIds::add)
                }
                var merged = 0
                for (i in 0 until srcArr.length()) {
                    val obj = srcArr.optJSONObject(i) ?: continue
                    val id = obj.optString("id")
                    if (id.isNotEmpty() && existingIds.add(id)) {
                        dstArr.put(obj)
                        merged++
                    }
                }
                if (merged > 0 || !dstIdx.exists()) {
                    val items = ArrayList<JSONObject>(dstArr.length())
                    for (i in 0 until dstArr.length()) {
                        dstArr.optJSONObject(i)?.let(items::add)
                    }
                    items.sortByDescending { it.optLong("savedAt", 0L) }
                    val out = JSONArray()
                    items.forEach { out.put(it) }
                    val tmpIdx = File(dst, "$INDEX_NAME.tmp")
                    tmpIdx.writeText(out.toString())
                    if (!tmpIdx.renameTo(dstIdx)) {
                        tmpIdx.copyTo(dstIdx, overwrite = true)
                        tmpIdx.delete()
                    }
                }
            }
            ensureNoMedia(dst)
        }.onFailure { t ->
            XposedBridge.log("${Resolver.TAG}: mergeVaultDirs failed (${src.absolutePath} -> ${dst.absolutePath}): $t")
        }
    }

    /** Downloads and caches a sender's avatar locally for UI display only (never exported to Gallery). */
    fun saveAvatarAsync(ctx: Context, sender: String, avatarUrl: String) {
        val clean = sender.trim()
        if (clean.isEmpty() || !avatarUrl.startsWith("http", ignoreCase = true)) return
        val appCtx = ctx.applicationContext
        val key = stableId(null, "avatar:${clean.lowercase()}")
        val dst = File(avatarsDir(appCtx), "$key.jpg")
        val urlFile = File(avatarsDir(appCtx), "$key.url")
        val urlPath = avatarUrl.substringBefore('?')
        val sameUrl = runCatching { urlFile.exists() && urlFile.readText() == urlPath }.getOrDefault(false)
        if (dst.exists() && dst.length() >= 256L && sameUrl && System.currentTimeMillis() - dst.lastModified() < 24 * 3600_000L) {
            return
        }
        val flightKey = "av:$key"
        if (!inFlight.add(flightKey)) return
        io.execute {
            try {
                val tmp = File(avatarsDir(appCtx), "$key.jpg.tmp")
                val conn = (URL(avatarUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 15000
                }
                if (conn.responseCode !in 200..299) {
                    XposedBridge.log("${Resolver.TAG}: avatar download HTTP ${conn.responseCode} for $clean")
                    conn.disconnect()
                    return@execute
                }
                tmp.outputStream().use { out -> conn.inputStream.use { it.copyTo(out) } }
                if (tmp.length() < 256L) {
                    tmp.delete()
                    return@execute
                }
                if (!tmp.renameTo(dst)) {
                    tmp.copyTo(dst, overwrite = true)
                    tmp.delete()
                }
                runCatching { urlFile.writeText(urlPath) }
                XposedBridge.log("${Resolver.TAG}: vaulted avatar for $clean (${dst.length()}B)")
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: avatar download failed for $clean: $t")
            } finally {
                inFlight.remove(flightKey)
            }
        }
    }

    /** Derive a stable ID from an optional mediaId or the URL path (ignoring expiring query tokens). */
    fun stableId(mediaId: String?, sourceUrl: String): String {
        val raw = if (!mediaId.isNullOrBlank()) {
            mediaId.trim()
        } else {
            sourceUrl.substringBefore('?')
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    /** Downloads and archives an Instant asynchronously if not already in the vault. */
    fun archiveAsync(ctx: Context, mediaId: String?, sourceUrl: String, isVideo: Boolean, sender: String = "") {
        val appCtx = ctx.applicationContext
        val id = stableId(mediaId, sourceUrl)
        if (!inFlight.add(id)) {
            if (sender.isNotBlank()) updateSenderAsync(appCtx, id, sender)
            return
        }

        io.execute {
            try {
                importLegacyExternalOnce(appCtx)
                val dir = internalDir(appCtx)
                val ext = if (isVideo) "mp4" else "jpg"
                val finalFile = File(dir, "$id.$ext")
                val existingLen = if (finalFile.exists()) finalFile.length() else 0L
                val upgradingLowRes = if (!isVideo && existingLen in 8192L until 65_536L) {
                    val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    runCatching { android.graphics.BitmapFactory.decodeFile(finalFile.absolutePath, opts) }
                    opts.outWidth in 1 until 720 && opts.outHeight in 1 until 720
                } else {
                    false
                }
                if (existingLen >= 8192L && !upgradingLowRes) {
                    ensureInIndex(dir, Entry(id, finalFile.name, isVideo, finalFile.lastModified(), existingLen, sender))
                    return@execute
                }

                val tmpFile = File(dir, "$id.$ext.tmp")
                val input: InputStream = when {
                    sourceUrl.startsWith("http://") || sourceUrl.startsWith("https://") -> {
                        val conn = (URL(sourceUrl).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 15000
                            readTimeout = 30000
                        }
                        if (conn.responseCode !in 200..299) {
                            conn.disconnect()
                            return@execute
                        }
                        conn.inputStream
                    }
                    sourceUrl.startsWith("content://") -> {
                        appCtx.contentResolver.openInputStream(Uri.parse(sourceUrl)) ?: return@execute
                    }
                    else -> {
                        val path = if (sourceUrl.startsWith("file://")) Uri.parse(sourceUrl).path!! else sourceUrl
                        val f = File(path)
                        if (!f.exists()) return@execute
                        f.inputStream()
                    }
                }

                tmpFile.outputStream().use { out ->
                    input.use { it.copyTo(out) }
                }

                // Skip tiny blur/grid thumbnails (< 8 KB) so only full Instants are vaulted
                if (tmpFile.length() < 8192L || (upgradingLowRes && tmpFile.length() <= existingLen)) {
                    tmpFile.delete()
                    if (upgradingLowRes) {
                        ensureInIndex(dir, Entry(id, finalFile.name, isVideo, finalFile.lastModified(), existingLen, sender))
                    }
                    return@execute
                }

                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }

                val entry = Entry(id, finalFile.name, isVideo, System.currentTimeMillis(), finalFile.length(), sender)
                ensureInIndex(dir, entry)
                XposedBridge.log("${Resolver.TAG}: vaulted Instant ${finalFile.name} (${finalFile.length()}B) sender=$sender")
                pruneExpired(appCtx, force = false)
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: vault archive failed: $t")
            } finally {
                inFlight.remove(id)
            }
        }
    }

    fun updateSenderAsync(appCtx: Context, id: String, sender: String) {
        io.execute {
            synchronized(lock) {
                val dir = internalDir(appCtx)
                val list = readIndexLocked(dir).toMutableList()
                val idx = list.indexOfFirst { it.id == id }
                if (idx >= 0 && list[idx].sender.isBlank()) {
                    list[idx] = list[idx].copy(sender = sender)
                    writeIndexLocked(dir, list)
                }
            }
        }
    }

    fun listEntries(ctx: Context): List<Entry> {
        importLegacyExternalOnce(ctx)
        pruneExpired(ctx, force = true)
        return synchronized(lock) {
            val dir = internalDir(ctx)
            val entries = readIndexLocked(dir).filter { File(dir, it.fileName).exists() }
            entries.sortedByDescending { it.savedAt }
        }
    }

    fun deleteEntry(ctx: Context, id: String) = deleteEntries(ctx, listOf(id))

    fun deleteEntries(ctx: Context, ids: Collection<String>) {
        if (ids.isEmpty()) return
        val appCtx = ctx.applicationContext
        synchronized(lock) {
            val idSet = ids.toHashSet()
            val dir = internalDir(appCtx)
            val current = readIndexLocked(dir)
            for (e in current) {
                if (e.id in idSet) {
                    try { File(dir, e.fileName).delete() } catch (_: Throwable) {}
                }
            }
            writeIndexLocked(dir, current.filter { it.id !in idSet })
        }
    }

    fun clearAll(ctx: Context) {
        val appCtx = ctx.applicationContext
        synchronized(lock) {
            val dir = internalDir(appCtx)
            dir.listFiles()?.forEach { f ->
                if (f.name == ".nomedia") return@forEach
                try {
                    if (f.isDirectory) f.deleteRecursively() else f.delete()
                } catch (_: Throwable) {}
            }
            ensureNoMedia(dir)
        }
    }

    fun totalBytes(ctx: Context): Long = listEntries(ctx).sumOf { it.sizeBytes }

    private fun ensureInIndex(dir: File, entry: Entry) = synchronized(lock) {
        val list = readIndexLocked(dir).toMutableList()
        val existingIdx = list.indexOfFirst { it.id == entry.id }
        if (existingIdx >= 0) {
            if (list[existingIdx].sender.isBlank() && entry.sender.isNotBlank()) {
                list[existingIdx] = list[existingIdx].copy(sender = entry.sender)
                writeIndexLocked(dir, list)
            }
            return@synchronized
        }
        list.add(entry)
        writeIndexLocked(dir, list)
    }

    private fun readIndexLocked(dir: File): List<Entry> {
        val indexFile = File(dir, INDEX_NAME)
        if (!indexFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(indexFile.readText())
            val out = ArrayList<Entry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val fileName = o.optString("fileName")
                if (id.isBlank() || fileName.isBlank()) continue
                out.add(
                    Entry(
                        id = id,
                        fileName = fileName,
                        isVideo = o.optBoolean("isVideo", false),
                        savedAt = o.optLong("savedAt", 0L),
                        sizeBytes = o.optLong("sizeBytes", 0L),
                        sender = o.optString("sender", ""),
                    ),
                )
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Saves a local vault file to the device Gallery (Pictures/Movies -> GroupStickerFix). */
    fun saveLocalFileToGallery(ctx: Context, file: File, isVideo: Boolean) {
        saveToGallery(ctx, file.absolutePath, isVideo)
    }

    /** Downloads or copies a photo/video from a URL, content:// URI, or local path into Gallery. */
    fun saveToGallery(ctx: Context, source: String, isVideo: Boolean) {
        val appCtx = ctx.applicationContext
        Thread {
            try {
                val video = isVideo || source.substringBefore('?').contains(".mp4", ignoreCase = true)
                val ext = if (video) "mp4" else "jpg"
                val name = "Instant_${System.currentTimeMillis()}.$ext"

                val input: InputStream = when {
                    source.startsWith("http://") || source.startsWith("https://") -> {
                        val conn = (URL(source).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 15000
                            readTimeout = 30000
                        }
                        conn.inputStream
                    }
                    source.startsWith("content://") -> appCtx.contentResolver.openInputStream(Uri.parse(source))
                        ?: throw IllegalStateException("Cannot open $source")
                    else -> {
                        val path = if (source.startsWith("file://")) Uri.parse(source).path!! else source
                        File(path).inputStream()
                    }
                }

                insertIntoGallery(appCtx, input, video, name)

                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, Strings.savedFile(Strings.isVietnamese(appCtx), name), Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: Save to Gallery failed: $t")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, Strings.downloadFailed(Strings.isVietnamese(appCtx), t.message), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /** Exports all provided vault entries to the device Gallery on a background thread. */
    fun exportAllToGallery(ctx: Context, entries: List<Entry>) {
        val appCtx = ctx.applicationContext
        val snapshot = entries.toList()
        Thread {
            var saved = 0
            var failed = 0
            for (e in snapshot) {
                val file = fileFor(appCtx, e)
                if (!file.exists()) {
                    failed++
                    continue
                }
                val ext = if (e.isVideo) "mp4" else "jpg"
                val name = "Instant_${e.savedAt}_${e.id.take(6)}.$ext"
                try {
                    insertIntoGallery(appCtx, file.inputStream(), e.isVideo, name)
                    saved++
                } catch (t: Throwable) {
                    failed++
                    XposedBridge.log("${Resolver.TAG}: exportAll failed for ${e.id}: $t")
                }
            }
            Handler(Looper.getMainLooper()).post {
                val msg = Strings.vaultExportedResult(Strings.isVietnamese(appCtx), saved, failed)
                Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    /**
     * Exports a .zip backup (index.json + media files + avatars/) to Downloads/GroupStickerFix/.
     * Survives app uninstall / data clear and is accessible from any Files app without being indexed by Photos.
     */
    fun exportBackupZip(ctx: Context, entries: List<Entry>) {
        val appCtx = ctx.applicationContext
        val snapshot = entries.toList()
        Thread {
            val zipName = "InstantsBackup_${System.currentTimeMillis()}.zip"
            var saved = 0
            try {
                val vDir = vaultDir(appCtx)
                val avDir = avatarsDir(appCtx)
                val outStream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, zipName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/GroupStickerFix")
                    }
                    val uri = appCtx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: error("Failed to create MediaStore download entry")
                    appCtx.contentResolver.openOutputStream(uri)
                        ?: error("Failed to open download output stream")
                } else {
                    val dlDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "GroupStickerFix").apply { mkdirs() }
                    File(dlDir, zipName).outputStream()
                }

                outStream.use { rawOut ->
                    ZipOutputStream(rawOut.buffered()).use { zos ->
                        // index.json
                        val indexFile = File(vDir, INDEX_NAME)
                        if (indexFile.exists()) {
                            zos.putNextEntry(ZipEntry(INDEX_NAME))
                            indexFile.inputStream().use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                        // Media files
                        for (e in snapshot) {
                            val file = fileFor(appCtx, e)
                            if (!file.exists()) continue
                            zos.putNextEntry(ZipEntry(e.fileName))
                            file.inputStream().use { it.copyTo(zos) }
                            zos.closeEntry()
                            saved++
                        }
                        // Avatars
                        avDir.listFiles()?.forEach { f ->
                            if (f.isFile && (f.name.endsWith(".jpg") || f.name.endsWith(".url"))) {
                                zos.putNextEntry(ZipEntry("avatars/${f.name}"))
                                f.inputStream().use { it.copyTo(zos) }
                                zos.closeEntry()
                            }
                        }
                    }
                }
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, Strings.vaultBackedUp(Strings.isVietnamese(appCtx), saved, zipName), Toast.LENGTH_LONG).show()
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: exportBackupZip failed: $t")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, Strings.vaultBackupFailed(Strings.isVietnamese(appCtx), t.message ?: t.javaClass.simpleName), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Restores a .zip backup created by exportBackupZip into private internal storage (merging without overwriting). */
    fun importBackupZip(ctx: Context, zipUri: Uri, onComplete: ((Int) -> Unit)? = null) {
        val appCtx = ctx.applicationContext
        Thread {
            try {
                val input = appCtx.contentResolver.openInputStream(zipUri)
                    ?: error("Cannot open selected backup file")
                var restoredFiles = 0
                var restoredEntries = 0
                var importedIndexJson: String? = null
                input.use { rawIn ->
                    ZipInputStream(rawIn.buffered()).use { zis ->
                        synchronized(lock) {
                            val dir = internalDir(appCtx)
                            val avDir = avatarsDir(appCtx)
                            var ze = zis.nextEntry
                            while (ze != null) {
                                if (!ze.isDirectory) {
                                    val name = ze.name.replace('\\', '/').trimStart('/')
                                    if (!name.contains("..") && !name.startsWith("/")) {
                                        when {
                                            name == INDEX_NAME -> {
                                                importedIndexJson = zis.readBytes().toString(Charsets.UTF_8)
                                            }
                                            name.startsWith("avatars/") -> {
                                                val leaf = name.removePrefix("avatars/")
                                                if (leaf.isNotEmpty() && '/' !in leaf && !leaf.endsWith(".tmp") &&
                                                    (leaf.endsWith(".jpg") || leaf.endsWith(".url"))
                                                ) {
                                                    val dst = File(avDir, leaf)
                                                    if (!dst.exists()) {
                                                        val tmp = File(avDir, "$leaf.tmp")
                                                        tmp.outputStream().use { out -> zis.copyTo(out) }
                                                        if (!tmp.renameTo(dst)) {
                                                            tmp.copyTo(dst, overwrite = true)
                                                            tmp.delete()
                                                        }
                                                    }
                                                }
                                            }
                                            '/' !in name && name.isNotEmpty() && name != ".nomedia" && !name.endsWith(".tmp") -> {
                                                val dst = File(dir, name)
                                                if (!dst.exists()) {
                                                    val tmp = File(dir, "$name.tmp")
                                                    tmp.outputStream().use { out -> zis.copyTo(out) }
                                                    if (!tmp.renameTo(dst)) {
                                                        tmp.copyTo(dst, overwrite = true)
                                                        tmp.delete()
                                                    }
                                                    restoredFiles++
                                                }
                                            }
                                        }
                                    }
                                }
                                zis.closeEntry()
                                ze = zis.nextEntry
                            }

                            if (!importedIndexJson.isNullOrBlank()) {
                                val srcArr = runCatching { JSONArray(importedIndexJson) }.getOrNull()
                                if (srcArr != null) {
                                    val dstIdx = File(dir, INDEX_NAME)
                                    val dstArr = runCatching {
                                        if (dstIdx.exists()) JSONArray(dstIdx.readText()) else JSONArray()
                                    }.getOrElse { JSONArray() }
                                    val existingIds = HashSet<String>()
                                    for (i in 0 until dstArr.length()) {
                                        dstArr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotEmpty() }?.let(existingIds::add)
                                    }
                                    for (i in 0 until srcArr.length()) {
                                        val obj = srcArr.optJSONObject(i) ?: continue
                                        val id = obj.optString("id")
                                        val fn = obj.optString("fileName")
                                        if (id.isNotEmpty() && fn.isNotEmpty() && File(dir, fn).exists() && existingIds.add(id)) {
                                            dstArr.put(obj)
                                            restoredEntries++
                                        }
                                    }
                                    if (restoredEntries > 0 || !dstIdx.exists()) {
                                        val items = ArrayList<JSONObject>(dstArr.length())
                                        for (i in 0 until dstArr.length()) {
                                            dstArr.optJSONObject(i)?.let(items::add)
                                        }
                                        items.sortByDescending { it.optLong("savedAt", 0L) }
                                        val out = JSONArray()
                                        items.forEach { out.put(it) }
                                        val tmpIdx = File(dir, "$INDEX_NAME.tmp")
                                        tmpIdx.writeText(out.toString())
                                        if (!tmpIdx.renameTo(dstIdx)) {
                                            tmpIdx.copyTo(dstIdx, overwrite = true)
                                            tmpIdx.delete()
                                        }
                                    }
                                }
                            }
                            ensureNoMedia(dir)
                        }
                    }
                }
                val totalRestored = maxOf(restoredEntries, restoredFiles)
                Handler(Looper.getMainLooper()).post {
                    val msg = Strings.vaultRestoredResult(Strings.isVietnamese(appCtx), totalRestored)
                    Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show()
                    onComplete?.invoke(totalRestored)
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: importBackupZip failed: $t")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, Strings.vaultRestoreFailed(Strings.isVietnamese(appCtx), t.message ?: t.javaClass.simpleName), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun insertIntoGallery(appCtx: Context, input: InputStream, isVideo: Boolean, name: String) {
        val mime = if (isVideo) "video/mp4" else "image/jpeg"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val dir = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/GroupStickerFix")
            }
        }
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val uri = appCtx.contentResolver.insert(collection, values)
            ?: throw IllegalStateException("MediaStore insert failed")
        appCtx.contentResolver.openOutputStream(uri)?.use { out ->
            input.use { it.copyTo(out) }
        } ?: throw IllegalStateException("Cannot open output stream")
    }

    private fun writeIndexLocked(dir: File, entries: List<Entry>) {
        try {
            val arr = JSONArray()
            for (e in entries) {
                arr.put(
                    JSONObject().apply {
                        put("id", e.id)
                        put("fileName", e.fileName)
                        put("isVideo", e.isVideo)
                        put("savedAt", e.savedAt)
                        put("sizeBytes", e.sizeBytes)
                        put("sender", e.sender)
                    },
                )
            }
            val tmp = File(dir, "$INDEX_NAME.tmp")
            val dst = File(dir, INDEX_NAME)
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: vault index write failed: $t")
        }
    }
}
