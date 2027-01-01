package dhp.tpl.groupstickerfix

import android.content.Context
import android.net.Uri
import android.os.Bundle
import de.robv.android.xposed.XSharedPreferences
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Tweak list shared by the settings screen (module process) and the hooks (target process). */
object Prefs {
    const val FILE = "tweaks"
    const val MODULE_PKG = "dhp.tpl.groupstickerfix"
    const val PROVIDER_AUTHORITY = "dhp.tpl.groupstickerfix.prefs"
    const val METHOD_GET_ALL = "get_all"
    const val ACTION_SYNC_PREFS = "dhp.tpl.groupstickerfix.ACTION_SYNC_PREFS"

    const val MESSENGER_STICKER = "messenger_sticker"
    const val MESSENGER_GPHOTOS_MULTI = "messenger_gphotos_multi"
    const val MESSENGER_NATIVE_PICKER = "messenger_native_picker"
    const val MESSENGER_INSTANTS_DOWNLOAD = "messenger_instants_download"
    const val MESSENGER_INSTANTS_UPLOAD = "messenger_instants_upload"
    const val MESSENGER_INSTANTS_VIDEO_UPLOAD = "messenger_instants_video_upload"
    const val MESSENGER_INSTANTS_FILTERS = "messenger_instants_filters"
    const val MESSENGER_INSTANTS_VAULT = "messenger_instants_vault"
    const val MESSENGER_VIEW_ONCE_DOWNLOAD = "messenger_view_once_download"
    const val MESSENGER_NOTES_DOWNLOAD = "messenger_notes_download"
    const val MESSENGER_UNLOCK_APP_ICONS = "messenger_unlock_app_icons"
    const val MESSENGER_ANTI_RECALL = "messenger_anti_recall"
    const val MESSENGER_ANTI_RECALL_BORDER = "messenger_anti_recall_border"
    const val MESSENGER_ANTI_RECALL_BG_PUMP = "messenger_anti_recall_bg_pump"
    const val INSTAGRAM_INSTANTS_DOWNLOAD = "instagram_instants_download"
    const val INSTAGRAM_INSTANTS_UPLOAD = "instagram_instants_upload"
    const val INSTAGRAM_INSTANTS_VAULT = "instagram_instants_vault"
    const val INSTAGRAM_UNLOCK_APP_ICONS = "instagram_unlock_app_icons"
    const val FACEBOOK_UNLOCK_APP_ICONS = "facebook_unlock_app_icons"
    const val ZALO_STICKER = "zalo_sticker"
    const val ZALO_NATIVE_PICKER = "zalo_native_picker"
    const val ZALO_ORIGINAL_QUALITY = "zalo_original_quality"
    const val ZALO_PICKER_ORIGINAL = "zalo_picker_original"
    const val ZALO_CUSTOM_REACTION = "zalo_custom_reaction"

    const val PKG_FACEBOOK = "com.facebook.katana"
    const val PKG_MESSENGER = "com.facebook.orca"
    const val PKG_INSTAGRAM = "com.instagram.android"
    const val PKG_ZALO = "com.zing.zalo"

    val TARGET_APPS = mapOf(
        PKG_FACEBOOK to "Facebook",
        PKG_MESSENGER to "Messenger",
        PKG_INSTAGRAM to "Instagram",
        PKG_ZALO to "Zalo",
    )

    class Tweak(val key: String, val title: String, val summary: String, val targetPkg: String)

    val TWEAKS = listOf(
        Tweak(FACEBOOK_UNLOCK_APP_ICONS, "Facebook: unlock app icons", "Unlock hidden/subscription-gated custom app icons in Facebook", PKG_FACEBOOK),
        Tweak(MESSENGER_STICKER, "Messenger: stickers in groups", "Send keyboard / pasted stickers as stickers in group chats", PKG_MESSENGER),
        Tweak(MESSENGER_GPHOTOS_MULTI, "Messenger: multi-select Google Photos", "Pick several photos in Google Photos and send them at once, without the edit screen", PKG_MESSENGER),
        Tweak(MESSENGER_NATIVE_PICKER, "Messenger: Android photo picker", "The image button opens Android's own photo picker (photos and videos, single or multiple) and sends the picks directly", PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_DOWNLOAD, "Messenger: download Instants", "Add a download button when viewing someone's Instant", PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_UPLOAD, "Messenger: upload Instant from gallery", "Add a gallery button in the Instant camera to pick and upload a photo", PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_VIDEO_UPLOAD, "Messenger: video Instant gallery upload (Unstable)", "Unlock Messenger video Instants GUI and gallery upload/cropping (experimental: known bugs with server persistence after ~10 min and video captions)", PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_FILTERS, "Messenger: Instant camera filters", "Unlock swipeable QuickSnap camera filters (like Instagram)", PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_VAULT, "Messenger: Instants vault (keep forever)", "Automatically archive received/viewed Instants locally and add a Vault button next to Download", PKG_MESSENGER),
        Tweak(MESSENGER_VIEW_ONCE_DOWNLOAD, "Messenger: download View-Once media", "Add a download button when viewing View-Once photos and videos in chat", PKG_MESSENGER),
        Tweak(MESSENGER_NOTES_DOWNLOAD, "Messenger: download Note photos", "Add a download button when viewing someone else's Note with a photo", PKG_MESSENGER),
        Tweak(MESSENGER_UNLOCK_APP_ICONS, "Messenger: unlock app icons", "Unlock hidden/subscription-gated custom app icons and prevent auto-revert", PKG_MESSENGER),
        Tweak(MESSENGER_ANTI_RECALL, "Messenger: keep recalled messages", "Disable recalled/unsent message hiding so unsent texts, photos, videos, voice notes, files, stickers, emojis, and links stay visible in Open & E2EE chats", PKG_MESSENGER),
        Tweak(MESSENGER_ANTI_RECALL_BORDER, "Messenger: highlight recalled messages with border", "Draw a rounded border around recalled messages, media, stickers, emojis, and likes", PKG_MESSENGER),
        Tweak(MESSENGER_ANTI_RECALL_BG_PUMP, "Messenger: background chat pump (Experimental)", "Headlessly load closed chats on notification to archive unsent media before opening them (disabled by default: may trigger Messenger's native UtilityContext CPU freeze/offline stall)", PKG_MESSENGER),
        Tweak(INSTAGRAM_INSTANTS_DOWNLOAD, "Instagram: download Instants", "Add a download button when viewing someone's Instant on Instagram", PKG_INSTAGRAM),
        Tweak(INSTAGRAM_INSTANTS_UPLOAD, "Instagram: upload Instant from gallery", "Add a gallery button in Instagram's Instant camera to pick and upload a photo", PKG_INSTAGRAM),
        Tweak(INSTAGRAM_INSTANTS_VAULT, "Instagram: Instants vault (keep forever)", "Automatically archive other people's Instagram Instants locally and add a Vault button", PKG_INSTAGRAM),
        Tweak(INSTAGRAM_UNLOCK_APP_ICONS, "Instagram: unlock app icons", "Unlock hidden/subscription-gated custom app icons in Instagram", PKG_INSTAGRAM),
        Tweak(ZALO_STICKER, "Zalo: stickers", "Send keyboard, pasted and dragged stickers as stickers", PKG_ZALO),
        Tweak(ZALO_NATIVE_PICKER, "Zalo: Android photo picker", "The image button opens Android's own photo picker (photos and videos, single or multiple) instead of Zalo's gallery", PKG_ZALO),
        Tweak(ZALO_ORIGINAL_QUALITY, "Zalo: send photos in original quality", "Default to Original/HD quality when sending photos from Zalo (ported from ElectroHeavenVN/ZaloXposed)", PKG_ZALO),
        Tweak(ZALO_PICKER_ORIGINAL, "Zalo: always send original photo via photo picker", "Force Original quality and skip re-encoding upright JPEG/PNGs when sending from the Android photo picker", PKG_ZALO),
        Tweak(ZALO_CUSTOM_REACTION, "Zalo: custom emoji reactions", "Add an Emoji button to Zalo's reaction bar to react with any Unicode emoji (ported from zalo-patch)", PKG_ZALO),
    )
    fun defaultValue(key: String): Boolean =
        key != MESSENGER_INSTANTS_VIDEO_UPLOAD && key != MESSENGER_ANTI_RECALL_BG_PUMP
}

/**
 * Hook side: reads the module's prefs from inside the target app.
 * - Root (LSPosed): reads live via XSharedPreferences.
 * - Non-root (LSPatch): falls back to PrefsProvider ContentProvider IPC, ACTION_SYNC_PREFS
 *   broadcasts, and a local cold-start JSON cache inside the target app's filesDir.
 */
object HookPrefs {
    private const val PROVIDER_SYNC_TTL_MS = 3_000L
    private const val XPREFS_RELOAD_TTL_MS = 500L
    private const val XPREFS_RECHECK_FAIL_TTL_MS = 5_000L
    private const val CACHE_FILE_NAME = "gsf_prefs_cache.json"
    private val PROVIDER_URI: Uri = Uri.parse("content://${Prefs.PROVIDER_AUTHORITY}")

    private val xprefs by lazy { XSharedPreferences(Prefs.MODULE_PKG, Prefs.FILE) }
    private val syncedCache = ConcurrentHashMap<String, Any>()
    private val syncExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gsf-prefs-sync").apply { isDaemon = true }
    }
    private val refreshInFlight = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cacheFile: File? = null

    @Volatile
    private var lastProviderSyncMs: Long = 0L

    @Volatile
    private var xprefsModeKnown: Boolean = false

    @Volatile
    private var xprefsUsable: Boolean = false

    @Volatile
    private var lastXprefsCheckMs: Long = 0L

    fun initForTarget(dataDir: String?) {
        if (dataDir.isNullOrEmpty()) return
        val file = File(File(dataDir, "files"), CACHE_FILE_NAME)
        cacheFile = file
        loadCacheFromFile(file)
    }

    fun attachContext(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        appContext = app
        val file = File(app.filesDir, CACHE_FILE_NAME)
        cacheFile = file
        if (syncedCache.isEmpty()) {
            loadCacheFromFile(file)
        }
        if (!canUseXprefs()) {
            runCatching { pullFromProvider(app) }
        }
    }

    fun maybeRefreshFromProviderAsync(ctx: Context? = null) {
        if (canUseXprefs()) return
        val now = System.currentTimeMillis()
        if (now - lastProviderSyncMs < PROVIDER_SYNC_TTL_MS) return
        val targetCtx = (ctx ?: appContext) ?: return
        if (!refreshInFlight.compareAndSet(false, true)) return
        syncExecutor.execute {
            try {
                pullFromProvider(targetCtx)
            } finally {
                refreshInFlight.set(false)
            }
        }
    }

    fun applySyncedBundle(bundle: Bundle?) {
        if (bundle == null) return
        val fresh = HashMap<String, Any>()
        for (k in bundle.keySet()) {
            @Suppress("DEPRECATION")
            val v = bundle.get(k)
            if (v is Boolean || v is String || v is Long || v is Int || v is Float) {
                fresh[k] = v
            }
        }
        syncedCache.clear()
        syncedCache.putAll(fresh)
        lastProviderSyncMs = System.currentTimeMillis()
        val snapshot = HashMap(fresh)
        syncExecutor.execute { saveCacheToFile(snapshot) }
    }

    private fun pullFromProvider(ctx: Context) {
        try {
            val bundle = ctx.contentResolver.call(PROVIDER_URI, Prefs.METHOD_GET_ALL, null, null)
            if (bundle != null) {
                applySyncedBundle(bundle)
            }
        } catch (_: Throwable) {
        } finally {
            lastProviderSyncMs = System.currentTimeMillis()
        }
    }

    private fun canUseXprefs(): Boolean {
        val now = System.currentTimeMillis()
        val ttl = if (xprefsUsable) XPREFS_RELOAD_TTL_MS else XPREFS_RECHECK_FAIL_TTL_MS
        if (xprefsModeKnown && now - lastXprefsCheckMs < ttl) {
            return xprefsUsable
        }
        val usable = try {
            xprefs.reload()
            xprefs.file.canRead() || xprefs.all.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
        xprefsUsable = usable
        xprefsModeKnown = true
        lastXprefsCheckMs = now
        return usable
    }

    private fun loadCacheFromFile(file: File) {
        runCatching {
            if (!file.isFile) return
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val loaded = HashMap<String, Any>()
            root.optJSONObject("b")?.let { b ->
                val it = b.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    loaded[k] = b.optBoolean(k)
                }
            }
            root.optJSONObject("s")?.let { s ->
                val it = s.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    if (!s.isNull(k)) loaded[k] = s.optString(k)
                }
            }
            root.optJSONObject("l")?.let { l ->
                val it = l.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    loaded[k] = l.optLong(k)
                }
            }
            if (loaded.isNotEmpty()) {
                syncedCache.clear()
                syncedCache.putAll(loaded)
            }
        }
    }

    private fun saveCacheToFile(snapshot: Map<String, Any>) {
        val file = cacheFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val b = JSONObject()
            val s = JSONObject()
            val l = JSONObject()
            for ((k, v) in snapshot) {
                when (v) {
                    is Boolean -> b.put(k, v)
                    is String -> s.put(k, v)
                    is Number -> l.put(k, v.toLong())
                    else -> Unit
                }
            }
            val root = JSONObject().apply {
                put("b", b)
                put("s", s)
                put("l", l)
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            tmp.renameTo(file)
        }
    }

    fun enabled(key: String): Boolean {
        if (canUseXprefs()) {
            return try {
                xprefs.getBoolean(key, Prefs.defaultValue(key))
            } catch (_: Throwable) {
                Prefs.defaultValue(key)
            }
        }
        maybeRefreshFromProviderAsync()
        return (syncedCache[key] as? Boolean) ?: Prefs.defaultValue(key)
    }

    fun string(key: String, def: String): String {
        if (canUseXprefs()) {
            return try {
                xprefs.getString(key, def) ?: def
            } catch (_: Throwable) {
                def
            }
        }
        maybeRefreshFromProviderAsync()
        return (syncedCache[key] as? String) ?: def
    }

    fun long(key: String, def: Long = 0L): Long {
        if (canUseXprefs()) {
            return try {
                xprefs.getLong(key, def)
            } catch (_: Throwable) {
                def
            }
        }
        maybeRefreshFromProviderAsync()
        return (syncedCache[key] as? Number)?.toLong() ?: def
    }
}
