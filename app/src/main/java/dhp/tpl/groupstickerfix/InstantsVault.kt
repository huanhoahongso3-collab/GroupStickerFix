package dhp.tpl.groupstickerfix

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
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
import java.util.zip.ZipOutputStream

/**
 * Persistent local vault for Instants (Messenger & Instagram) inside the host app's private filesDir.
 * Stores the actual photo/video bytes so Instants remain viewable forever even after
 * being watched, expired (>24h), or deleted by the sender.
 */
object InstantsVault {
    private const val DIR_NAME = "gsf_instants_vault"
    private const val INDEX_NAME = "index.json"
    private const val DUAL_SYNC_MARKER = ".gsf_dual_sync_v1"

    private val io = Executors.newSingleThreadExecutor()
    private val inFlight = Collections.synchronizedSet(HashSet<String>())
    private val lock = Any()
    @Volatile private var cachedExtDir: File? = null
    @Volatile private var extProbeDone: Boolean = false
    @Volatile private var healScheduled: Boolean = false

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

    private fun externalDirLocked(ctx: Context, forceRecheck: Boolean = false): File? {
        if (!forceRecheck && extProbeDone) {
            return cachedExtDir?.takeIf { it.exists() || it.mkdirs() }
        }
        val pkg = ctx.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val base = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "GroupStickerFix/$DIR_NAME/$pkg")
        val ok = runCatching {
            if (base.exists() || base.mkdirs()) {
                val probe = File(base, ".write_test")
                try {
                    probe.createNewFile() || probe.exists()
                } finally {
                    runCatching { probe.delete() }
                }
            } else false
        }.getOrDefault(false)
        extProbeDone = true
        cachedExtDir = if (ok) {
            ensureNoMedia(base)
            base
        } else null
        return cachedExtDir
    }

    private fun ensureNoMedia(dir: File) {
        runCatching {
            val nm = File(dir, ".nomedia")
            if (!nm.exists()) nm.createNewFile()
        }
    }

    /** Primary fast internal vault directory (ext4/f2fs, zero FUSE latency, protected from file managers). */
    fun vaultDir(ctx: Context): File = internalDir(ctx)

    fun avatarsDir(ctx: Context): File = File(internalDir(ctx), "avatars").apply { if (!exists()) mkdirs() }

    fun fileFor(ctx: Context, entry: Entry): File = File(internalDir(ctx), entry.fileName)

    fun avatarFileFor(ctx: Context, sender: String): File? {
        val clean = sender.trim()
        if (clean.isEmpty()) return null
        val key = stableId(null, "avatar:${clean.lowercase()}")
        return File(File(internalDir(ctx), "avatars"), "$key.jpg").takeIf { it.exists() && it.length() >= 256L }
    }

    /**
     * One-time bidirectional union sync on upgrade or after app-data clear (marker missing),
     * plus a one-way background heal from internal -> external on subsequent launches.
     */
    fun syncIfNeeded(ctx: Context) {
        val appCtx = ctx.applicationContext
        val marker = File(appCtx.filesDir, DUAL_SYNC_MARKER)
        if (marker.exists()) {
            if (!healScheduled) {
                healScheduled = true
                io.execute {
                    synchronized(lock) {
                        healExternalMirrorLocked(appCtx)
                    }
                }
            }
            return
        }
        synchronized(lock) {
            if (marker.exists()) return
            val intDir = internalDir(appCtx)
            val extDir = externalDirLocked(appCtx, forceRecheck = true)
            if (extDir != null) {
                mergeVaultDirsLocked(src = extDir, dst = intDir)
                mergeVaultDirsLocked(src = intDir, dst = extDir)
                ensureNoMedia(intDir)
                ensureNoMedia(extDir)
                runCatching { marker.writeText("synced:${System.currentTimeMillis()}") }
                XposedBridge.log("${Resolver.TAG}: dual-vault sync complete (internal=${intDir.absolutePath}, external=${extDir.absolutePath})")
            }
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

    /** Strictly one-way heal from internal -> external so intentionally deleted items are never resurrected. */
    private fun healExternalMirrorLocked(appCtx: Context) {
        val extDir = externalDirLocked(appCtx, forceRecheck = true) ?: return
        val intDir = internalDir(appCtx)
        runCatching {
            var restored = 0
            intDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name != INDEX_NAME && f.name != ".nomedia" && !f.name.endsWith(".tmp")) {
                    val target = File(extDir, f.name)
                    if (!target.exists() || target.length() != f.length()) {
                        copyAtomically(f, target)
                        restored++
                    }
                }
            }
            val intAv = File(intDir, "avatars")
            if (intAv.exists() && intAv.isDirectory) {
                val extAv = File(extDir, "avatars").apply { if (!exists()) mkdirs() }
                intAv.listFiles()?.forEach { f ->
                    if (f.isFile && !f.name.endsWith(".tmp")) {
                        val target = File(extAv, f.name)
                        if (!target.exists() || target.length() != f.length()) {
                            copyAtomically(f, target)
                        }
                    }
                }
            }
            val intIdx = File(intDir, INDEX_NAME)
            val extIdx = File(extDir, INDEX_NAME)
            if (intIdx.exists() && (!extIdx.exists() || extIdx.length() != intIdx.length())) {
                copyAtomically(intIdx, extIdx)
            }
            ensureNoMedia(extDir)
            if (restored > 0) {
                XposedBridge.log("${Resolver.TAG}: healed $restored external mirror file(s) -> ${extDir.absolutePath}")
            }
        }.onFailure { t ->
            XposedBridge.log("${Resolver.TAG}: external mirror heal failed: $t")
        }
    }

    private fun copyAtomically(src: File, dst: File) {
        dst.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val tmp = File(dst.parentFile, "${dst.name}.tmp")
        src.copyTo(tmp, overwrite = true)
        if (!tmp.renameTo(dst)) {
            tmp.copyTo(dst, overwrite = true)
            tmp.delete()
        }
    }

    private fun mirrorFileToExternalLocked(appCtx: Context, relPath: String, srcFile: File) {
        if (!srcFile.exists()) return
        val extDir = externalDirLocked(appCtx) ?: return
        runCatching {
            val dst = File(extDir, relPath)
            copyAtomically(srcFile, dst)
            ensureNoMedia(extDir)
        }.onFailure { t ->
            XposedBridge.log("${Resolver.TAG}: mirror to external failed ($relPath): $t")
        }
    }

    private fun mirrorIndexToExternalLocked(appCtx: Context) {
        val intIdx = File(internalDir(appCtx), INDEX_NAME)
        if (intIdx.exists()) {
            mirrorFileToExternalLocked(appCtx, INDEX_NAME, intIdx)
        }
    }

    private fun deleteFromExternalLocked(appCtx: Context, fileNames: List<String>) {
        val extDir = externalDirLocked(appCtx) ?: return
        for (name in fileNames) {
            runCatching { File(extDir, name).delete() }
        }
    }

    private fun clearExternalLocked(appCtx: Context) {
        val extDir = externalDirLocked(appCtx) ?: return
        extDir.listFiles()?.forEach { f ->
            if (f.name == ".nomedia") return@forEach
            runCatching {
                if (f.isDirectory) f.deleteRecursively() else f.delete()
            }
        }
        ensureNoMedia(extDir)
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
                synchronized(lock) {
                    mirrorFileToExternalLocked(appCtx, "avatars/$key.jpg", dst)
                    mirrorFileToExternalLocked(appCtx, "avatars/$key.url", urlFile)
                }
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
                syncIfNeeded(appCtx)
                val dir = internalDir(appCtx)
                val ext = if (isVideo) "mp4" else "jpg"
                val finalFile = File(dir, "$id.$ext")
                if (finalFile.exists() && finalFile.length() >= 8192L) {
                    ensureInIndex(dir, Entry(id, finalFile.name, isVideo, finalFile.lastModified(), finalFile.length(), sender))
                    synchronized(lock) {
                        mirrorFileToExternalLocked(appCtx, finalFile.name, finalFile)
                        mirrorIndexToExternalLocked(appCtx)
                    }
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
                if (tmpFile.length() < 8192L) {
                    tmpFile.delete()
                    return@execute
                }

                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }

                val entry = Entry(id, finalFile.name, isVideo, System.currentTimeMillis(), finalFile.length(), sender)
                ensureInIndex(dir, entry)
                synchronized(lock) {
                    mirrorFileToExternalLocked(appCtx, finalFile.name, finalFile)
                    mirrorIndexToExternalLocked(appCtx)
                }
                XposedBridge.log("${Resolver.TAG}: vaulted Instant ${finalFile.name} (${finalFile.length()}B) sender=$sender")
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
                    mirrorIndexToExternalLocked(appCtx)
                }
            }
        }
    }

    fun listEntries(ctx: Context): List<Entry> {
        syncIfNeeded(ctx)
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
        val removedFiles = synchronized(lock) {
            val idSet = ids.toHashSet()
            val dir = internalDir(appCtx)
            val current = readIndexLocked(dir)
            val removed = ArrayList<String>()
            for (e in current) {
                if (e.id in idSet) {
                    removed.add(e.fileName)
                    try { File(dir, e.fileName).delete() } catch (_: Throwable) {}
                }
            }
            writeIndexLocked(dir, current.filter { it.id !in idSet })
            removed
        }
        io.execute {
            synchronized(lock) {
                deleteFromExternalLocked(appCtx, removedFiles)
                mirrorIndexToExternalLocked(appCtx)
            }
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
        io.execute {
            synchronized(lock) {
                clearExternalLocked(appCtx)
            }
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
                    Toast.makeText(appCtx, "Saved $name", Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: Save to Gallery failed: $t")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, "Download failed: ${t.message}", Toast.LENGTH_SHORT).show()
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
                val msg = if (failed == 0) {
                    "Exported $saved item(s) to Gallery"
                } else {
                    "Exported $saved item(s) to Gallery ($failed failed)"
                }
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
                    Toast.makeText(appCtx, "Backed up $saved item(s) to Downloads/GroupStickerFix/$zipName", Toast.LENGTH_LONG).show()
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: exportBackupZip failed: $t")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, "Backup failed: ${t.message ?: t.javaClass.simpleName}", Toast.LENGTH_LONG).show()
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
