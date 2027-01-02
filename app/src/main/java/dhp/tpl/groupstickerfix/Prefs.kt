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
    const val METHOD_REPORT_SEEDS = "report_seeds"
    const val METHOD_SET_AUTO_DELETE = "set_auto_delete"
    const val ACTION_SYNC_PREFS = "dhp.tpl.groupstickerfix.ACTION_SYNC_PREFS"
    const val ACTION_QUERY_SEEDS = "dhp.tpl.groupstickerfix.ACTION_QUERY_SEEDS"
    const val KEY_AR_SEED_STATUS = "ar_seed_status_json"

    const val MESSENGER_STICKER = "messenger_sticker"
    const val MESSENGER_GPHOTOS_MULTI = "messenger_gphotos_multi"
    const val MESSENGER_NATIVE_PICKER = "messenger_native_picker"
    const val MESSENGER_INSTANTS_DOWNLOAD = "messenger_instants_download"
    const val MESSENGER_INSTANTS_UPLOAD = "messenger_instants_upload"
    const val MESSENGER_INSTANTS_VIDEO_UPLOAD = "messenger_instants_video_upload"
    const val MESSENGER_INSTANTS_FILTERS = "messenger_instants_filters"
    const val MESSENGER_INSTANTS_VAULT = "messenger_instants_vault"
    const val MESSENGER_VIEW_ONCE_DOWNLOAD = "messenger_view_once_download"
    const val MESSENGER_VIEW_ONCE_INFINITE = "messenger_view_once_infinite"
    const val MESSENGER_NOTES_DOWNLOAD = "messenger_notes_download"
    const val MESSENGER_UNLOCK_APP_ICONS = "messenger_unlock_app_icons"
    const val MESSENGER_ANTI_RECALL = "messenger_anti_recall"
    const val MESSENGER_ANTI_RECALL_BORDER = "messenger_anti_recall_border"
    const val MESSENGER_ANTI_RECALL_BG_PUMP = "messenger_anti_recall_bg_pump"
    const val MESSENGER_ANTI_RECALL_NOTIFY = "messenger_anti_recall_notify"
    const val MESSENGER_ANTI_RECALL_EDITS = "messenger_anti_recall_edits"
    const val MESSENGER_ANTI_RECALL_SKIP_OWN = "messenger_anti_recall_skip_own"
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

    // Auto-delete retention settings (0 = Off / keep forever, >0 = delete older than N days)
    const val MESSENGER_INSTANTS_AUTO_DELETE_DAYS = "messenger_instants_auto_delete_days"
    const val INSTAGRAM_INSTANTS_AUTO_DELETE_DAYS = "instagram_instants_auto_delete_days"
    const val MESSENGER_ANTI_RECALL_AUTO_DELETE_DAYS = "messenger_anti_recall_auto_delete_days"
    val AUTO_DELETE_PRESET_DAYS = listOf(1, 3, 7, 14, 30, 90)
    const val AUTO_DELETE_MAX_DAYS = 3650
    val AUTO_DELETE_KEYS = setOf(
        MESSENGER_INSTANTS_AUTO_DELETE_DAYS,
        INSTAGRAM_INSTANTS_AUTO_DELETE_DAYS,
        MESSENGER_ANTI_RECALL_AUTO_DELETE_DAYS,
    )

    // App updater configuration
    const val UPDATE_CHANNEL = "update_channel"
    const val UPDATE_CHANNEL_RELEASE = "release"
    const val UPDATE_CHANNEL_BETA = "beta"
    const val UPDATE_AUTO_CHECK = "update_auto_check"
    const val KEY_MODULE_VERSION = "module_version_name"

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

    class Tweak(val key: String, val targetPkg: String)

    val TWEAKS = listOf(
        Tweak(FACEBOOK_UNLOCK_APP_ICONS, PKG_FACEBOOK),
        Tweak(MESSENGER_STICKER, PKG_MESSENGER),
        Tweak(MESSENGER_GPHOTOS_MULTI, PKG_MESSENGER),
        Tweak(MESSENGER_NATIVE_PICKER, PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_DOWNLOAD, PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_UPLOAD, PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_VIDEO_UPLOAD, PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_FILTERS, PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_VAULT, PKG_MESSENGER),
        Tweak(MESSENGER_VIEW_ONCE_DOWNLOAD, PKG_MESSENGER),
        Tweak(MESSENGER_VIEW_ONCE_INFINITE, PKG_MESSENGER),
        Tweak(MESSENGER_NOTES_DOWNLOAD, PKG_MESSENGER),
        Tweak(MESSENGER_UNLOCK_APP_ICONS, PKG_MESSENGER),
        Tweak(MESSENGER_ANTI_RECALL, PKG_MESSENGER),
        Tweak(MESSENGER_ANTI_RECALL_BORDER, PKG_MESSENGER),
        Tweak(MESSENGER_ANTI_RECALL_BG_PUMP, PKG_MESSENGER),
        Tweak(MESSENGER_ANTI_RECALL_NOTIFY, PKG_MESSENGER),
        Tweak(MESSENGER_ANTI_RECALL_EDITS, PKG_MESSENGER),
        Tweak(MESSENGER_ANTI_RECALL_SKIP_OWN, PKG_MESSENGER),
        Tweak(INSTAGRAM_INSTANTS_DOWNLOAD, PKG_INSTAGRAM),
        Tweak(INSTAGRAM_INSTANTS_UPLOAD, PKG_INSTAGRAM),
        Tweak(INSTAGRAM_INSTANTS_VAULT, PKG_INSTAGRAM),
        Tweak(INSTAGRAM_UNLOCK_APP_ICONS, PKG_INSTAGRAM),
        Tweak(ZALO_STICKER, PKG_ZALO),
        Tweak(ZALO_NATIVE_PICKER, PKG_ZALO),
        Tweak(ZALO_ORIGINAL_QUALITY, PKG_ZALO),
        Tweak(ZALO_PICKER_ORIGINAL, PKG_ZALO),
        Tweak(ZALO_CUSTOM_REACTION, PKG_ZALO),
    )
    fun defaultValue(key: String): Boolean =
        key != MESSENGER_INSTANTS_VIDEO_UPLOAD &&
            key != MESSENGER_ANTI_RECALL &&
            key != MESSENGER_ANTI_RECALL_BORDER &&
            key != MESSENGER_ANTI_RECALL_NOTIFY

    fun requiredParent(key: String): String? = when (key) {
        MESSENGER_ANTI_RECALL_BORDER,
        MESSENGER_ANTI_RECALL_BG_PUMP,
        MESSENGER_ANTI_RECALL_NOTIFY,
        MESSENGER_ANTI_RECALL_EDITS,
        MESSENGER_ANTI_RECALL_SKIP_OWN -> MESSENGER_ANTI_RECALL
        MESSENGER_INSTANTS_VIDEO_UPLOAD -> MESSENGER_INSTANTS_UPLOAD
        ZALO_PICKER_ORIGINAL -> ZALO_NATIVE_PICKER
        else -> null
    }

    fun defaultUpdateChannel(installedVer: String?): String =
        if (!installedVer.isNullOrBlank() && installedVer.contains("-")) UPDATE_CHANNEL_BETA else UPDATE_CHANNEL_RELEASE
}

/**
 * Hook side: reads the module's prefs from inside the target app.
 * Reads are 100% lock-free from [syncedCache] so hooks on the main thread can never block on
 * `XSharedPreferences.awaitLoadedLocked()`. Refreshing from `XSharedPreferences` (root LSPosed)
 * or `PrefsProvider` IPC (non-root LSPatch) happens strictly on the background `gsf-prefs-sync`
 * executor.
 */
object HookPrefs {
    private const val SYNC_TTL_MS = 1_500L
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
    private var lastSyncMs: Long = 0L

    @Volatile
    private var xprefsModeKnown: Boolean = false

    @Volatile
    private var xprefsUsable: Boolean = false

    @Volatile
    private var lastSavedSnapshot: Map<String, Any> = emptyMap()

    fun initForTarget(dataDir: String?) {
        if (dataDir.isNullOrEmpty()) return
        val file = File(File(dataDir, "files"), CACHE_FILE_NAME)
        cacheFile = file
        loadCacheFromFile(file)
        maybeRefreshAsync(force = true)
    }

    fun attachContext(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        appContext = app
        val file = File(app.filesDir, CACHE_FILE_NAME)
        cacheFile = file
        if (syncedCache.isEmpty()) {
            loadCacheFromFile(file)
        }
        maybeRefreshAsync(app, force = true)
    }

    fun maybeRefreshFromProviderAsync(ctx: Context? = null) {
        maybeRefreshAsync(ctx, force = false)
    }

    private fun maybeRefreshAsync(ctx: Context? = null, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSyncMs < SYNC_TTL_MS) return
        val targetCtx = ctx ?: appContext
        if (!refreshInFlight.compareAndSet(false, true)) return
        syncExecutor.execute {
            try {
                val refreshedFromXprefs = tryRefreshFromXprefs()
                if (!refreshedFromXprefs && targetCtx != null) {
                    pullFromProvider(targetCtx)
                }
            } finally {
                lastSyncMs = System.currentTimeMillis()
                refreshInFlight.set(false)
            }
        }
    }

    private fun tryRefreshFromXprefs(): Boolean {
        return try {
            if (!xprefsModeKnown || xprefs.hasFileChanged()) {
                xprefs.reload()
            }
            val all = xprefs.all
            val usable = xprefs.file.canRead() || all.isNotEmpty()
            xprefsUsable = usable
            xprefsModeKnown = true
            if (!usable) return false
            val fresh = HashMap<String, Any>()
            for ((k, v) in all) {
                if (v is Boolean || v is String || v is Long || v is Int || v is Float) {
                    fresh[k] = v
                }
            }
            replaceCacheInPlace(fresh)
            if (fresh != lastSavedSnapshot) {
                lastSavedSnapshot = fresh
                saveCacheToFile(fresh)
            }
            true
        } catch (_: Throwable) {
            xprefsUsable = false
            xprefsModeKnown = true
            false
        }
    }

    private fun replaceCacheInPlace(fresh: Map<String, Any>) {
        syncedCache.putAll(fresh)
        val keysToRemove = syncedCache.keys.filter { it !in fresh }
        for (k in keysToRemove) {
            syncedCache.remove(k)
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
        replaceCacheInPlace(fresh)
        lastSyncMs = System.currentTimeMillis()
        val snapshot = HashMap(fresh)
        syncExecutor.execute {
            if (snapshot != lastSavedSnapshot) {
                lastSavedSnapshot = snapshot
                saveCacheToFile(snapshot)
            }
        }
    }

    private fun pullFromProvider(ctx: Context) {
        try {
            val bundle = ctx.contentResolver.call(PROVIDER_URI, Prefs.METHOD_GET_ALL, null, null)
            if (bundle != null) {
                applySyncedBundle(bundle)
            }
        } catch (_: Throwable) {
        }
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
                replaceCacheInPlace(loaded)
                lastSavedSnapshot = loaded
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
        maybeRefreshAsync()
        return (syncedCache[key] as? Boolean) ?: Prefs.defaultValue(key)
    }

    fun string(key: String, def: String, ctx: Context? = null): String {
        maybeRefreshAsync(ctx)
        return (syncedCache[key] as? String) ?: def
    }

    fun long(key: String, def: Long = 0L): Long {
        maybeRefreshAsync()
        return (syncedCache[key] as? Number)?.toLong() ?: def
    }

    fun int(key: String, def: Int = 0): Int {
        maybeRefreshAsync()
        return (syncedCache[key] as? Number)?.toInt() ?: def
    }

    fun setLocalInt(key: String, value: Int) {
        syncedCache[key] = value
        lastSyncMs = System.currentTimeMillis()
        val snapshot = HashMap(syncedCache)
        syncExecutor.execute {
            if (snapshot != lastSavedSnapshot) {
                lastSavedSnapshot = snapshot
                saveCacheToFile(snapshot)
            }
        }
    }
}
