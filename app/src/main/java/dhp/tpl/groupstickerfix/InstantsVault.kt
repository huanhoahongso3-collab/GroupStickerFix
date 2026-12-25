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
    private const val MIGRATED_MARKER = ".gsf_vault_migrated_v2"

    private val io = Executors.newSingleThreadExecutor()
    private val inFlight = Collections.synchronizedSet(HashSet<String>())
    private val lock = Any()

    data class Entry(
        val id: String,
        val fileName: String,
        val isVideo: Boolean,
        val savedAt: Long,
        val sizeBytes: Long,
        val sender: String = "",
    )

    fun vaultDir(ctx: Context): File = synchronized(lock) {
        val pkg = ctx.packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val oldDir = File(ctx.filesDir, DIR_NAME)
        val marker = File(ctx.filesDir, MIGRATED_MARKER)
        val base = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "GroupStickerFix/$DIR_NAME/$pkg")
        val extRoot = runCatching {
            if (base.exists() || base.mkdirs()) {
                val probe = File(base, ".write_test")
                try {
                    if (probe.createNewFile() || probe.exists()) base else null
                } finally {
                    runCatching { probe.delete() }
                }
            } else null
        }.getOrNull()
        val dir = if (extRoot != null) {
            if (!marker.exists() && oldDir.exists() && oldDir.isDirectory) {
                migrateLegacyVaultOnceLocked(oldDir, extRoot, marker)
            }
            extRoot
        } else {
            oldDir.apply { mkdirs() }
        }
        runCatching {
            val nm = File(dir, ".nomedia")
            if (!nm.exists()) nm.createNewFile()
        }
        dir
    }

    /** Merges legacy internal vault (filesDir/gsf_instants_vault) into external storage once, verifies every file & id, then cleans up oldDir. */
    private fun migrateLegacyVaultOnceLocked(oldDir: File, newDir: File, marker: File) {
        val oldIndex = File(oldDir, INDEX_NAME)
        val newIndex = File(newDir, INDEX_NAME)
        val oldFiles = oldDir.listFiles().orEmpty()
        val hasOldMedia = oldFiles.any { it.isFile && it.name != INDEX_NAME && it.name != ".nomedia" && !it.name.endsWith(".tmp") }
        val hasOldIndex = oldIndex.exists() && oldIndex.length() > 2L
        if (!hasOldMedia && !hasOldIndex) {
            runCatching {
                marker.writeText("migrated:${System.currentTimeMillis()}")
                oldDir.deleteRecursively()
            }
            return
        }
        runCatching {
            var copied = 0
            val expectedMedia = ArrayList<Triple<File, File, Boolean>>() // (src, dst, wasCopied)
            for (f in oldFiles) {
                if (f.isFile && f.name != INDEX_NAME && f.name != ".nomedia" && !f.name.endsWith(".tmp")) {
                    val dst = File(newDir, f.name)
                    if (!dst.exists()) {
                        f.copyTo(dst, overwrite = false)
                        expectedMedia.add(Triple(f, dst, true))
                        copied++
                    } else {
                        expectedMedia.add(Triple(f, dst, false))
                    }
                }
            }
            val oldAvatars = File(oldDir, "avatars")
            if (oldAvatars.exists() && oldAvatars.isDirectory) {
                val newAvatars = File(newDir, "avatars").apply { mkdirs() }
                oldAvatars.listFiles()?.forEach { f ->
                    if (f.isFile && !f.name.endsWith(".tmp")) {
                        val dst = File(newAvatars, f.name)
                        if (!dst.exists()) {
                            f.copyTo(dst, overwrite = false)
                        }
                    }
                }
            }

            // Merge index.json by id (keep all new entries + add any missing legacy entries)
            val oldIds = HashSet<String>()
            var merged = 0
            if (hasOldIndex) {
                val oldArr = JSONArray(oldIndex.readText())
                val newArr = runCatching {
                    if (newIndex.exists()) JSONArray(newIndex.readText()) else JSONArray()
                }.getOrElse { JSONArray() }
                val existingIds = HashSet<String>()
                for (i in 0 until newArr.length()) {
                    newArr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotEmpty() }?.let(existingIds::add)
                }
                for (i in 0 until oldArr.length()) {
                    val obj = oldArr.optJSONObject(i) ?: continue
                    val id = obj.optString("id")
                    if (id.isNotEmpty()) {
                        oldIds.add(id)
                        if (existingIds.add(id)) {
                            newArr.put(obj)
                            merged++
                        }
                    }
                }
                if (merged > 0 || !newIndex.exists()) {
                    val items = ArrayList<JSONObject>(newArr.length())
                    for (i in 0 until newArr.length()) {
                        newArr.optJSONObject(i)?.let(items::add)
                    }
                    items.sortByDescending { it.optLong("savedAt", 0L) }
                    val out = JSONArray()
                    items.forEach { out.put(it) }
                    val tmpIdx = File(newDir, "$INDEX_NAME.tmp")
                    tmpIdx.writeText(out.toString())
                    if (!tmpIdx.renameTo(newIndex)) {
                        tmpIdx.copyTo(newIndex, overwrite = true)
                        tmpIdx.delete()
                    }
                }
            }

            // Strict verification before creating marker or deleting oldDir
            for ((src, dst, wasCopied) in expectedMedia) {
                if (!dst.exists() || dst.length() <= 0L || (wasCopied && dst.length() != src.length())) {
                    XposedBridge.log("${Resolver.TAG}: legacy vault migration verification failed for ${src.name} (src=${src.length()}, dst=${dst.length()}, copied=$wasCopied)")
                    return
                }
            }
            if (oldIds.isNotEmpty()) {
                val verifiedArr = runCatching { JSONArray(newIndex.readText()) }.getOrNull()
                if (verifiedArr == null) {
                    XposedBridge.log("${Resolver.TAG}: legacy vault migration verification failed: unreadable new index.json")
                    return
                }
                val verifiedIds = HashSet<String>()
                for (i in 0 until verifiedArr.length()) {
                    verifiedArr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotEmpty() }?.let(verifiedIds::add)
                }
                if (!oldIds.all { it in verifiedIds }) {
                    XposedBridge.log("${Resolver.TAG}: legacy vault migration verification failed: missing index ids")
                    return
                }
            }

            // Verification passed 100%: mark migrated and delete legacy internal folder
            marker.writeText("migrated:${System.currentTimeMillis()}")
            oldDir.deleteRecursively()
            XposedBridge.log("${Resolver.TAG}: migrated & cleaned legacy vault ($copied file(s), $merged index entry(ies)) -> ${newDir.absolutePath}")
        }.onFailure { t ->
            XposedBridge.log("${Resolver.TAG}: legacy vault migration failed: $t")
        }
    }

    fun avatarsDir(ctx: Context): File = File(vaultDir(ctx), "avatars").apply { mkdirs() }

    fun fileFor(ctx: Context, entry: Entry): File = File(vaultDir(ctx), entry.fileName)

    fun avatarFileFor(ctx: Context, sender: String): File? {
        val clean = sender.trim()
        if (clean.isEmpty()) return null
        val key = stableId(null, "avatar:${clean.lowercase()}")
        return File(avatarsDir(ctx), "$key.jpg").takeIf { it.exists() && it.length() >= 256L }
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
                val dir = vaultDir(appCtx)
                val ext = if (isVideo) "mp4" else "jpg"
                val finalFile = File(dir, "$id.$ext")
                if (finalFile.exists() && finalFile.length() >= 8192L) {
                    ensureInIndex(dir, Entry(id, finalFile.name, isVideo, finalFile.lastModified(), finalFile.length(), sender))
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
                val dir = vaultDir(appCtx)
                val list = readIndexLocked(dir).toMutableList()
                val idx = list.indexOfFirst { it.id == id }
                if (idx >= 0 && list[idx].sender.isBlank()) {
                    list[idx] = list[idx].copy(sender = sender)
                    writeIndexLocked(dir, list)
                }
            }
        }
    }

    fun listEntries(ctx: Context): List<Entry> = synchronized(lock) {
        val dir = vaultDir(ctx)
        val entries = readIndexLocked(dir).filter { File(dir, it.fileName).exists() }
        entries.sortedByDescending { it.savedAt }
    }

    fun deleteEntry(ctx: Context, id: String) = deleteEntries(ctx, listOf(id))

    fun deleteEntries(ctx: Context, ids: Collection<String>) = synchronized(lock) {
        if (ids.isEmpty()) return@synchronized
        val idSet = ids.toHashSet()
        val dir = vaultDir(ctx)
        val current = readIndexLocked(dir)
        for (e in current) {
            if (e.id in idSet) {
                try { File(dir, e.fileName).delete() } catch (_: Throwable) {}
            }
        }
        writeIndexLocked(dir, current.filter { it.id !in idSet })
    }

    fun clearAll(ctx: Context) = synchronized(lock) {
        val dir = vaultDir(ctx)
        dir.listFiles()?.forEach { f ->
            if (f.name == ".nomedia") return@forEach
            try {
                if (f.isDirectory) f.deleteRecursively() else f.delete()
            } catch (_: Throwable) {}
        }
        runCatching {
            val nm = File(dir, ".nomedia")
            if (!nm.exists()) nm.createNewFile()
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
