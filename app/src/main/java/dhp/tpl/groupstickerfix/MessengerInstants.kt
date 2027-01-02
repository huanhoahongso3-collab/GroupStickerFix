package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.AndroidAppHelper
import android.app.Application
import android.app.Dialog
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.text.Editable
import android.text.TextPaint
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.net.URL
import java.util.IdentityHashMap

/**
 * Messenger Instants (download + gallery upload with native corner-arc caption) and
 * View-Once photo/video download in chat.
 *
 * Uses DexKit and structural reflection (field/method types and signatures) rather than
 * hardcoded obfuscated names so hooks survive Messenger updates.
 */
object MessengerInstants {
    private const val VIEWER_FRAG = "com.facebook.messaging.quicksnap.consumption.viewer.MsgrQuicksnapViewerFragment"
    private const val ARCHIVE_VIEWER_FRAG = "com.facebook.messaging.quicksnap.consumption.archive.cardviewer.MsgrQuicksnapArchiveCardLazyListFragment"
    private const val ARCHIVE_GRID_FRAG = "com.facebook.messaging.quicksnap.consumption.archive.grid.MsgrQuicksnapArchiveGridFragment"
    private const val COMPOSER_FRAG = "com.facebook.messaging.quicksnap.creation.composer.MsgrQuicksnapComposerFragment"
    private const val SIMPLE_CAMERA_FRAG = "com.facebook.messaging.quicksnap.creation.composer.camera.SimpleCameraFragment"
    private const val CAPTURE_PREPARER = "com.facebook.messaging.quicksnap.creation.engine.steps.MsgrQuicksnapCapturePreparerImpl"
    private const val UPLOAD_STEP = "com.facebook.messaging.quicksnap.creation.engine.steps.MsgrQuicksnapUploadStep"
    private const val PUBLISH_REMOTE = "com.facebook.messaging.quicksnap.creation.engine.datasource.MsgrQuicksnapSendPublishRemoteDataSourceImpl"
    private const val CAPTION_VIEW = "com.facebook.messaging.quicksnap.creation.ui.MsgrQuicksnapCornerArcCaptionView"
    private const val MEDIA_MODEL = "com.facebook.messaging.quicksnap.data.model.MsgrQuicksnapMedia"
    private const val MEDIA_TYPE = "com.facebook.messaging.quicksnap.data.model.MsgrQuicksnapMediaType"
    private const val BUCKET_MAPPER = "com.facebook.messaging.quicksnap.repository.consumption.MsgrQuicksnapBucketMapper"
    private const val EPHEMERAL_FRAG = "com.facebook.messaging.media.ephemeralmedia.viewer.EphemeralMediaViewerFragment"
    private const val MEDIA_VIEW_FRAG = "com.facebook.messaging.media.viewer.fragment.mediaview.MediaViewFragment"
    private const val MEDIA_MSG_ITEM = "com.facebook.messaging.photos.service.MediaMessageItem"
    private const val MEDIA_RESOURCE = "com.facebook.ui.media.attachments.model.MediaResource"
    private const val MESSAGE_CLASS = "com.facebook.messaging.model.messages.Message"
    private const val BTN_TAG = "gsf_instants_dl"
    private const val VAULT_BTN_TAG = "gsf_instants_vault"
    private const val VAULT_VIEWER_BTN_TAG = "gsf_instants_vault_viewer"
    private const val VAULT_COMPOSER_BTN_TAG = "gsf_instants_vault_composer"
    private const val EPHEMERAL_BTN_TAG = "gsf_ephemeral_dl"
    private const val UPLOAD_BTN_TAG = "gsf_instants_ul"
    private const val GALLERY_PREVIEW_TAG = "gsf_gallery_preview"
    private const val REQ_PICK_INSTANT = 0x4753 // "GS"
    private const val PENDING_TTL_MS = 10 * 60 * 1000L

    @Volatile
    private var lastQuicksnapMedia: Any? = null

    @Volatile
    private var activeComposerFragRef: WeakReference<Any>? = null

    @Volatile
    private var viewerOverlayRootRef: WeakReference<ViewGroup>? = null

    @Volatile
    private var composerOverlayRootRef: WeakReference<ViewGroup>? = null

    @Volatile
    private var activeSimpleCameraFragRef: WeakReference<Any>? = null

    @Volatile
    private var vaultOpenCount: Int = 0

    @Volatile
    private var inSyntheticCameraToggle: Boolean = false

    @Volatile
    private var ephemeralActive = false

    @Volatile
    private var bestEphemeralBitmap: Bitmap? = null

    @Volatile
    private var bestEphemeralArea = 0L

    @Volatile
    private var lastEphemeralVideoUrl: String? = null

    @Volatile
    private var capturedDecryptedMp4: File? = null

    @Volatile
    private var capturedExoSourceFile: File? = null

    @Volatile
    private var pendingGalleryFile: File? = null

    @Volatile
    private var pendingIsVideo = false

    @Volatile
    private var pendingSince = 0L

    @Volatile
    private var recentVideoFile: File? = null

    @Volatile
    private var recentVideoAtMs = 0L

    @Volatile
    private var attachMediaReplacedVideo = false

    @Volatile
    private var lastOwnSendAtMs = 0L

    @Volatile
    private var savedCaption: String? = null

    @Volatile
    private var savedCaptionSince = 0L

    @Volatile
    private var composerRootRef: WeakReference<ViewGroup>? = null

    @Volatile
    private var captionViewRef: WeakReference<Any>? = null

    @Volatile
    private var captionSetterMethod: Method? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var previewMediaPlayer: MediaPlayer? = null

    @Volatile
    private var previewViewRef: WeakReference<View>? = null

    private val inMp4Check = ThreadLocal<Boolean>()

    private val inInstantsPublish = ThreadLocal<Boolean>()

    fun install(lpparam: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        val cl = lpparam.classLoader
        try {
            XposedBridge.hookAllMethods(Application::class.java, "onCreate", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    (param.thisObject as? Context)?.applicationContext?.let { appContext = it }
                }
            })
        } catch (_: Throwable) {
        }
        installInstantsDownload(cl)
        installInstantsUpload(lpparam, modulePath)
        installFiltersUnlock(lpparam, modulePath)
        installViewOnce(cl)
        installViewOnceInfinite(lpparam, modulePath)
    }

    // ------------------------------------------------------------------------------------------
    // Instants: download (Viewer + Recents/Archive)
    // ------------------------------------------------------------------------------------------

    private fun installInstantsDownload(cl: ClassLoader) {
        try {
            val mediaCls = XposedHelpers.findClass(MEDIA_MODEL, cl)
            XposedBridge.hookAllConstructors(mediaCls, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val dlOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_DOWNLOAD)
                    val vaultOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VAULT)
                    if (!dlOn && !vaultOn) return
                    lastQuicksnapMedia = param.thisObject
                    if (vaultOn && !isOwnInstantCallStack() && System.currentTimeMillis() - lastOwnSendAtMs >= 15_000L) {
                        val ctx = appContext ?: AndroidAppHelper.currentApplication()?.applicationContext ?: return
                        appContext = ctx
                        val info = extractMediaInfo(param.thisObject) ?: return
                        if (info.url.startsWith("http", ignoreCase = true)) {
                            InstantsVault.archiveAsync(ctx, info.id, info.url, info.isVideo)
                        }
                    }
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapMedia hook failed: $t")
            PatchMonitor.reportFailure("Messenger Instants Media", Prefs.MESSENGER_INSTANTS_DOWNLOAD)
        }

        for (fragName in listOf(VIEWER_FRAG, ARCHIVE_VIEWER_FRAG)) {
            try {
                val fragCls = XposedHelpers.findClass(fragName, cl)
                XposedBridge.hookAllMethods(fragCls, "onViewCreated", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val dlOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_DOWNLOAD)
                        val vaultOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VAULT)
                        if (!dlOn && !vaultOn) return
                        val frag = param.thisObject
                        val root = getOverlayRoot(frag)
                            ?: (param.args.firstOrNull() as? ViewGroup)
                            ?: return
                        appContext = root.context.applicationContext
                        ensureViewerButtons(frag, fragName, root)
                        if (vaultOn && fragName == VIEWER_FRAG) {
                            archiveActiveViewerInstant(frag, root)
                            val h = Handler(Looper.getMainLooper())
                            h.postDelayed({ archiveActiveViewerInstant(frag, root) }, 400L)
                            h.postDelayed({ archiveActiveViewerInstant(frag, root) }, 1200L)
                        }
                    }
                })
                XposedBridge.hookAllMethods(fragCls, "onResume", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val dlOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_DOWNLOAD)
                        val vaultOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VAULT)
                        if (!dlOn && !vaultOn) return
                        val frag = param.thisObject
                        val root = getOverlayRoot(frag)
                        if (root != null) {
                            ensureViewerButtons(frag, fragName, root)
                        }
                        if (fragName == VIEWER_FRAG && vaultOn) {
                            archiveActiveViewerInstant(frag, root)
                            Handler(Looper.getMainLooper()).postDelayed({ archiveActiveViewerInstant(frag, root) }, 500L)
                        }
                    }
                })
                val clearViewerHook = object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        clearViewerOverlay(getOverlayRoot(param.thisObject))
                    }
                }
                XposedBridge.hookAllMethods(fragCls, "onPause", clearViewerHook)
                XposedBridge.hookAllMethods(fragCls, "onDestroyView", clearViewerHook)
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: $fragName hook failed: $t")
                PatchMonitor.reportFailure("Messenger Instants Viewer", Prefs.MESSENGER_INSTANTS_DOWNLOAD)
            }
        }

        // Hook MsgrQuicksnapBucketMapper so background prefetches also capture sender names even when never opened
        try {
            val mapperCls = XposedHelpers.findClass(BUCKET_MAPPER, cl)
            for (m in mapperCls.declaredMethods) {
                if (Modifier.isStatic(m.modifiers) || m.isSynthetic) continue
                if (m.parameterTypes.size >= 3 && m.returnType == Any::class.java) {
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VAULT)) return
                            val res = param.result ?: return
                            if (res.javaClass.name.contains("CoroutineSingletons")) return
                            val ctx = appContext ?: AndroidAppHelper.currentApplication()?.applicationContext ?: return
                            appContext = ctx
                            archiveBucketsFromObject(ctx, res, "", 0, IdentityHashMap())
                        }
                    })
                    XposedBridge.log("${Resolver.TAG}: [messenger] hooked Instants bucket mapper (${m.name})")
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapBucketMapper hook failed: $t")
            PatchMonitor.reportFailure("Messenger Instants Vault", Prefs.MESSENGER_INSTANTS_VAULT)
        }

        // Also show Vault button on the Instants Archive Grid screen
        try {
            val gridCls = XposedHelpers.findClass(ARCHIVE_GRID_FRAG, cl)
            XposedBridge.hookAllMethods(gridCls, "onViewCreated", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VAULT)) return
                    val root = getOverlayRoot(param.thisObject)
                        ?: (param.args.firstOrNull() as? ViewGroup)
                        ?: return
                    if (root.findViewWithTag<View>(VAULT_BTN_TAG) == null) {
                        removeTag(root, BTN_TAG)
                        removeTag(root, UPLOAD_BTN_TAG)
                        removeTag(root, VAULT_VIEWER_BTN_TAG)
                        removeTag(root, VAULT_COMPOSER_BTN_TAG)
                        addVaultButton(root, nextToDownload = false)
                    }
                }
            })
        } catch (_: Throwable) {
        }
    }

    /** Walks mapped consumption buckets structurally, pairing each bucket's sender name with its MsgrQuicksnapMedia items. */
    private fun archiveBucketsFromObject(
        ctx: Context,
        obj: Any?,
        inheritedSender: String,
        depth: Int,
        seen: IdentityHashMap<Any, Boolean>,
    ) {
        if (obj == null || depth > 5) return
        if (obj is String || obj is Number || obj is Boolean || obj is Char || obj is View || obj is Context || obj is ClassLoader) return
        val n = obj.javaClass.name
        if (n == MEDIA_MODEL) {
            val info = extractMediaInfo(obj) ?: return
            InstantsVault.archiveAsync(ctx, info.id, info.url, info.isVideo, inheritedSender)
            return
        }
        if (seen.put(obj, true) != null) return
        if (obj is Iterable<*>) {
            for (e in obj) archiveBucketsFromObject(ctx, e, inheritedSender, depth + 1, seen)
            return
        }
        if (obj is Map<*, *>) {
            for (e in obj.values) archiveBucketsFromObject(ctx, e, inheritedSender, depth + 1, seen)
            return
        }
        if (!(n.startsWith("com.facebook") || n.startsWith("X."))) return

        // Check if this object itself carries a sender display name (e.g. a bucket with ThreadKey or author name)
        var currentSender = inheritedSender
        val localNames = mutableListOf<String>()
        val localPics = mutableListOf<String>()
        var hasThreadKeyOrMedia = false
        var c0: Class<*>? = obj.javaClass
        while (c0 != null && c0 != Any::class.java) {
            for (f in c0.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                try {
                    f.isAccessible = true
                    val v = f.get(obj) ?: continue
                    when {
                        v.javaClass.name.endsWith("ThreadKey") || v.javaClass.name == MEDIA_MODEL || v is Iterable<*> -> {
                            hasThreadKeyOrMedia = true
                        }
                        currentSender.isBlank() && v is String && isLikelyDisplayName(v) -> localNames.add(v)
                        v is String && isLikelyAvatarUrl(v) -> localPics.add(v)
                    }
                } catch (_: Throwable) {
                }
            }
            c0 = c0.superclass
        }
        if (currentSender.isBlank() && hasThreadKeyOrMedia && localNames.isNotEmpty()) {
            currentSender = localNames.first()
        }
        if (currentSender.isNotBlank() && localPics.isNotEmpty()) {
            InstantsVault.saveAvatarAsync(ctx, currentSender, localPics.first())
        }

        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                try {
                    f.isAccessible = true
                    archiveBucketsFromObject(ctx, f.get(obj), currentSender, depth + 1, seen)
                } catch (_: Throwable) {
                }
            }
            c = c.superclass
        }
    }

    private fun archiveActiveViewerInstant(frag: Any, root: ViewGroup?) {
        try {
            val ctx = root?.context?.applicationContext
                ?: appContext
                ?: AndroidAppHelper.currentApplication()?.applicationContext
                ?: return
            val media = findInstanceByClassName(frag, MEDIA_MODEL, 4, IdentityHashMap()) ?: return
            val info = extractMediaInfo(media) ?: return
            val sender = extractSenderName(frag).ifBlank { extractSenderFromViews(root) }
            if (sender.isNotBlank()) {
                val avatarUrl = findAvatarInObj(frag, info.url, 3, IdentityHashMap())
                if (!avatarUrl.isNullOrBlank()) {
                    InstantsVault.saveAvatarAsync(ctx, sender, avatarUrl)
                }
            }
            InstantsVault.archiveAsync(ctx, info.id, info.url, info.isVideo, sender)
        } catch (_: Throwable) {
        }
    }

    /** Fallback: read the sender's display name from the visible top header TextViews / contentDescriptions. */
    private fun extractSenderFromViews(root: ViewGroup?): String {
        if (root == null) return ""
        val maxY = (root.resources.displayMetrics.heightPixels * 0.35f).toInt()
        val loc = IntArray(2)
        val queue = ArrayDeque<View>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val v = queue.removeFirst()
            if (v.visibility != View.VISIBLE) continue
            if (v is TextView) {
                v.getLocationOnScreen(loc)
                if (loc[1] in 1..maxY) {
                    val txt = v.text?.toString()?.trim().orEmpty()
                    if (isLikelyDisplayName(txt)) return txt
                }
            } else {
                val cd = v.contentDescription?.toString()?.trim().orEmpty()
                if (cd.isNotEmpty()) {
                    v.getLocationOnScreen(loc)
                    if (loc[1] in 1..maxY && isLikelyDisplayName(cd)) return cd
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) queue.add(v.getChildAt(i))
            }
        }
        return ""
    }

    private fun isLikelyDisplayName(s: String): Boolean {
        if (!isLikelySenderName(s)) return false
        val l = s.lowercase()
        val noise = setOf(
            "close", "back", "more", "options", "menu", "reply", "send", "share", "save",
            "just now", "instants", "recents", "archive", "loading", "add a caption",
        )
        if (noise.any { l == it || l.startsWith("$it ") }) return false
        if (Regex("^\\d+[smhdw]$").matches(l) || Regex("^\\d+\\s*(min|hr|hour|sec|day|phút|giờ|ngày).*").matches(l)) return false
        return true
    }

    /** Returns true when MsgrQuicksnapMedia is being built for the user's own archive/send cards/recap. */
    private fun isOwnInstantCallStack(): Boolean {
        val frames = Throwable().stackTrace
        for (i in 1 until minOf(frames.size, 18)) {
            val cn = frames[i].className
            if (cn.contains("Archive", ignoreCase = true) ||
                cn.contains("SendCard", ignoreCase = true) ||
                cn.contains(".creation.", ignoreCase = true) ||
                cn.contains("Recap", ignoreCase = true) ||
                cn.contains("Publish", ignoreCase = true) ||
                cn.contains("Upload", ignoreCase = true) ||
                cn.contains("Preparation", ignoreCase = true) ||
                cn.contains("SendOperation", ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    /** Structurally extracts the sender's display name from the ThreadKey-bearing Instant bucket/card wrapper. */
    private fun extractSenderName(frag: Any): String {
        val seen = IdentityHashMap<Any, Boolean>()
        return findSenderInObj(frag, 3, seen) ?: ""
    }

    private fun isLikelyAvatarUrl(s: String): Boolean {
        if (!s.startsWith("http", ignoreCase = true) || s.length < 24) return false
        val l = s.lowercase()
        return l.contains("fbcdn") || l.contains("scontent") || l.contains("profile") || l.contains("avatar")
    }

    private fun findAvatarInObj(obj: Any?, mediaUrl: String, depth: Int, seen: IdentityHashMap<Any, Boolean>): String? {
        if (obj == null || depth < 0) return null
        if (obj is String || obj is Number || obj is Boolean || obj is Char || obj is View || obj is Context || obj is ClassLoader) return null
        if (seen.put(obj, true) != null) return null
        val n = obj.javaClass.name
        if (!(n.startsWith("com.facebook") || n.startsWith("X."))) return null

        var hasThreadKey = false
        val urls = mutableListOf<String>()
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                try {
                    f.isAccessible = true
                    val v = f.get(obj) ?: continue
                    if (v.javaClass.name.endsWith("ThreadKey")) {
                        hasThreadKey = true
                    } else if (v is String && v != mediaUrl && isLikelyAvatarUrl(v)) {
                        urls.add(v)
                    } else if (v is Iterable<*>) {
                        for (e in v) {
                            if (e is String && e != mediaUrl && isLikelyAvatarUrl(e)) urls.add(e)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            c = c.superclass
        }
        if (hasThreadKey && urls.isNotEmpty()) return urls.first()
        if (depth == 0) return null
        c = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                try {
                    f.isAccessible = true
                    findAvatarInObj(f.get(obj), mediaUrl, depth - 1, seen)?.let { return it }
                } catch (_: Throwable) {
                }
            }
            c = c.superclass
        }
        return null
    }

    private fun findSenderInObj(obj: Any?, depth: Int, seen: IdentityHashMap<Any, Boolean>): String? {
        if (obj == null || depth < 0) return null
        if (obj is String || obj is Number || obj is Boolean || obj is Char || obj is View || obj is Context || obj is ClassLoader) return null
        if (seen.put(obj, true) != null) return null
        val n = obj.javaClass.name
        if (!(n.startsWith("com.facebook") || n.startsWith("X."))) return null

        var hasThreadKey = false
        val names = mutableListOf<String>()
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                try {
                    f.isAccessible = true
                    val v = f.get(obj) ?: continue
                    if (v.javaClass.name.endsWith("ThreadKey")) {
                        hasThreadKey = true
                    } else if (v is String && isLikelySenderName(v)) {
                        names.add(v)
                    }
                } catch (_: Throwable) {
                }
            }
            c = c.superclass
        }
        if (hasThreadKey && names.isNotEmpty()) {
            return names.first()
        }
        if (depth == 0) return null
        c = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                try {
                    f.isAccessible = true
                    val v = f.get(obj) ?: continue
                    findSenderInObj(v, depth - 1, seen)?.let { return it }
                } catch (_: Throwable) {
                }
            }
            c = c.superclass
        }
        return null
    }

    private fun isLikelySenderName(s: String): Boolean {
        val t = s.trim()
        if (t.length !in 2..40) return false
        if (t.startsWith("http") || t.startsWith("/") || t.startsWith("quicksnap")) return false
        if (t.all { it.isDigit() || it == '-' || it == '_' || it == ':' }) return false
        if (t.count { it == '-' } >= 3 && t.length >= 24) return false // UUID
        if (!t.any { it.isLetter() }) return false
        return true
    }

    private data class MediaInfo(val id: String?, val url: String, val isVideo: Boolean)

    private fun pickQuicksnapOriginalUrl(frag: Any): String? {
        val found = findInstanceByClassName(frag, MEDIA_MODEL, 4, IdentityHashMap())
            ?: lastQuicksnapMedia
            ?: return null
        return extractMediaInfo(found)?.url
    }

    private fun extractMediaInfo(media: Any): MediaInfo? {
        var isVideo = false
        var mediaId: String? = null
        val urls = mutableListOf<String>()
        for (f in media.javaClass.declaredFields) {
            if (Modifier.isStatic(f.modifiers)) continue
            try {
                f.isAccessible = true
                val v = f.get(media) ?: continue
                if (v is Enum<*> && v.javaClass.name == MEDIA_TYPE) {
                    isVideo = v.ordinal == 1 || v.name.contains("VIDEO", ignoreCase = true)
                } else if (v is String && v.isNotBlank()) {
                    if (isUrlOrPath(v)) {
                        urls.add(v)
                    } else if (mediaId == null && v.length in 6..64 && !v.contains(' ')) {
                        mediaId = v
                    }
                }
            } catch (_: Throwable) {
            }
        }
        val chosen = if (isVideo) {
            urls.firstOrNull { it.substringBefore('?').lowercase().endsWith(".mp4") }
                ?: urls.lastOrNull()
        } else {
            val candidates = urls.filter { u ->
                val l = u.lowercase()
                (l.contains("scontent") || l.contains("fbcdn")) &&
                    !l.contains("thumb") && !l.contains("preview") && !l.contains("frame")
            }.ifEmpty { urls }
            candidates.maxByOrNull { imageUrlResolutionScore(it) }
        } ?: return null
        return MediaInfo(mediaId, chosen, isVideo)
    }

    private val dimTokenRegex = Regex("[sp](\\d{2,4})x(\\d{2,4})")

    private fun imageUrlResolutionScore(url: String): Long {
        val m = dimTokenRegex.find(url)
        return if (m != null) {
            val w = m.groupValues[1].toLongOrNull() ?: 0L
            val h = m.groupValues[2].toLongOrNull() ?: 0L
            w * h
        } else {
            10_000_000L
        }
    }

    private fun findInstanceByClassName(obj: Any?, targetClass: String, depth: Int, seen: IdentityHashMap<Any, Boolean>): Any? {
        if (obj == null || depth < 0) return null
        if (obj.javaClass.name == targetClass) return obj
        if (depth == 0) return null
        if (obj is String || obj is Number || obj is Boolean || obj is Char || obj is View || obj is Context || obj is ClassLoader) return null
        if (seen.put(obj, true) != null) return null
        if (obj is Iterable<*>) {
            for (e in obj) findInstanceByClassName(e, targetClass, depth - 1, seen)?.let { return it }
            return null
        }
        if (obj is Map<*, *>) {
            for (e in obj.values) findInstanceByClassName(e, targetClass, depth - 1, seen)?.let { return it }
            return null
        }
        val n = obj.javaClass.name
        if (!(n.startsWith("com.facebook") || n.startsWith("X."))) return null
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                try {
                    f.isAccessible = true
                    findInstanceByClassName(f.get(obj), targetClass, depth - 1, seen)?.let { return it }
                } catch (_: Throwable) {
                }
            }
            c = c.superclass
        }
        return null
    }

    // ------------------------------------------------------------------------------------------
    // Instants: upload a gallery photo + camera preview + clean native corner-arc caption
    // ------------------------------------------------------------------------------------------

    private fun installInstantsUpload(lpparam: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        val cl = lpparam.classLoader

        // Composer UI: add gallery button + Vault button on camera screen, watch caption, restore on resume
        try {
            val compCls = XposedHelpers.findClass(COMPOSER_FRAG, cl)
            XposedBridge.hookAllMethods(compCls, "onViewCreated", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val uploadOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)
                    val vaultOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VAULT)
                    if (!uploadOn && !vaultOn) return
                    val root = getOverlayRoot(param.thisObject)
                        ?: (param.args.firstOrNull() as? ViewGroup)
                        ?: return
                    appContext = root.context.applicationContext
                    composerRootRef = WeakReference(root)
                    activeComposerFragRef = WeakReference(param.thisObject)
                    if (uploadOn) {
                        watchComposerCaption(root)
                    }
                    ensureComposerButtons(root)
                }
            })
            XposedBridge.hookAllMethods(compCls, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val uploadOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)
                    val vaultOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VAULT)
                    if (uploadOn || vaultOn) {
                        val root = getOverlayRoot(param.thisObject)
                        if (root != null) {
                            composerRootRef = WeakReference(root)
                            activeComposerFragRef = WeakReference(param.thisObject)
                            ensureComposerButtons(root)
                        }
                    }
                    if (!uploadOn) return
                    if (pendingGalleryFile == null) {
                        clearGalleryPreview()
                    } else {
                        restoreCaptionIfNeeded()
                    }
                }
            })
            XposedBridge.hookAllMethods(compCls, "onPause", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    clearComposerOverlay(getOverlayRoot(param.thisObject))
                }
            })
            XposedBridge.hookAllMethods(compCls, "onDestroyView", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val root = getOverlayRoot(param.thisObject)
                    clearComposerOverlay(root)
                    if (activeComposerFragRef?.get() === param.thisObject) {
                        activeComposerFragRef = null
                    }
                    if (root != null && composerOverlayRootRef?.get() === root) {
                        composerOverlayRootRef = null
                    }
                    clearGalleryPreview()
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapComposerFragment hook failed: $t")
            PatchMonitor.reportFailure("Messenger Instants Composer", Prefs.MESSENGER_INSTANTS_UPLOAD)
        }

        // Track SimpleCameraFragment so opening the Vault pauses/disconnects the real hardware camera
        try {
            val camFragCls = XposedHelpers.findClass(SIMPLE_CAMERA_FRAG, cl)
            XposedBridge.hookAllMethods(camFragCls, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (inSyntheticCameraToggle) return
                    val f = param.thisObject
                    activeSimpleCameraFragRef = WeakReference(f)
                    clearViewerOverlay(getOverlayRoot(f))
                    if (vaultOpenCount > 0) {
                        Handler(Looper.getMainLooper()).post {
                            if (vaultOpenCount <= 0) return@post
                            val added = runCatching { XposedHelpers.callMethod(f, "isAdded") as? Boolean }.getOrNull() == true
                            val resumed = runCatching { XposedHelpers.callMethod(f, "isResumed") as? Boolean }.getOrNull() == true
                            if (added && resumed) {
                                inSyntheticCameraToggle = true
                                try {
                                    XposedHelpers.callMethod(f, "onPause")
                                    XposedBridge.log("${Resolver.TAG}: [messenger] re-paused SimpleCameraFragment camera while Vault is open")
                                } catch (t: Throwable) {
                                    XposedBridge.log("${Resolver.TAG}: [messenger] re-pause SimpleCameraFragment failed: $t")
                                } finally {
                                    inSyntheticCameraToggle = false
                                }
                            }
                        }
                    }
                }
            })
            val clearCamRef = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (inSyntheticCameraToggle) return
                    if (activeSimpleCameraFragRef?.get() === param.thisObject) {
                        activeSimpleCameraFragRef = null
                    }
                }
            }
            XposedBridge.hookAllMethods(camFragCls, "onPause", clearCamRef)
            XposedBridge.hookAllMethods(camFragCls, "onDestroyView", clearCamRef)
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: [messenger] SimpleCameraFragment hook failed: $t")
        }

        // Guard Capture button: block tap-to-photo when video is queued, and block hold-to-video when photo is queued
        installCaptureMismatchGuards(lpparam, modulePath)

        // Gallery picker result
        try {
            XposedBridge.hookAllMethods(Activity::class.java, "onActivityResult", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val req = param.args.getOrNull(0) as? Int ?: return
                    val res = param.args.getOrNull(1) as? Int ?: return
                    val data = param.args.getOrNull(2) as? Intent
                    if (req == InstantsVault.REQ_RESTORE_VAULT_ZIP) {
                        param.result = null
                        if (res == Activity.RESULT_OK) {
                            val uri = data?.data
                            val act = param.thisObject as? Activity
                            if (uri != null && act != null) {
                                InstantsVaultDialog.handleRestoreZipResult(act, uri)
                            }
                        }
                        return
                    }
                    if (req != REQ_PICK_INSTANT) return
                    param.result = null
                    if (res != Activity.RESULT_OK) return
                    val uri = data?.data ?: return
                    val act = param.thisObject as? Activity ?: return
                    try {
                        val mime = act.contentResolver.getType(uri).orEmpty()
                        val isVidMime = mime.startsWith("video/", ignoreCase = true)
                        val outFile = File(act.cacheDir, if (isVidMime) "gsf_instant_pick.mp4" else "gsf_instant_pick.bin")
                        act.contentResolver.openInputStream(uri)?.use { input ->
                            outFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        val videoEnabled = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)
                        val detectedVideo = (isVidMime || hasMp4FtypHeader(outFile)) && videoEnabled
                        val queuePhoto: (File) -> Unit = { file ->
                            pendingGalleryFile = file
                            pendingIsVideo = false
                            pendingSince = System.currentTimeMillis()
                            showGalleryPreview(file, isVideo = false)
                            restoreCaptionIfNeeded()
                            Toast.makeText(act, Strings.msgrInstantPhotoReady(Strings.isVietnamese(act)), Toast.LENGTH_SHORT).show()
                        }
                        val queueVideo: (File) -> Unit = { file ->
                            VideoCropDialog.show(act, file) { croppedFile ->
                                pendingGalleryFile = croppedFile
                                pendingIsVideo = true
                                pendingSince = System.currentTimeMillis()
                                showGalleryPreview(croppedFile, isVideo = true)
                                restoreCaptionIfNeeded()
                                Toast.makeText(act, Strings.msgrInstantVideoReady(Strings.isVietnamese(act)), Toast.LENGTH_SHORT).show()
                            }
                        }
                        val liveMp4 = File(act.cacheDir, "gsf_instant_live.mp4")
                        when {
                            detectedVideo -> queueVideo(outFile)
                            videoEnabled && LivePhotoHelper.extractEmbeddedMp4(outFile, liveMp4) ->
                                LivePhotoHelper.askPhotoOrVideo(
                                    act,
                                    onPhoto = { queuePhoto(outFile) },
                                    onVideo = { queueVideo(liveMp4) },
                                )
                            else -> queuePhoto(outFile)
                        }
                    } catch (t: Throwable) {
                        XposedBridge.log("${Resolver.TAG}: Instant gallery copy failed: $t")
                        Toast.makeText(act, Strings.failedLoadMedia(Strings.isVietnamese(act), t.message), Toast.LENGTH_SHORT).show()
                    }
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Activity.onActivityResult hook failed: $t")
        }

        // SendOperationOwner hook: update durationMs on the send operation & media handle BEFORE VideoPreparation / CreationInfo / Archive use it
        try {
            val ownerCls = Class.forName(
                "com.facebook.messaging.quicksnap.usecase.creation.undo.MsgrQuicksnapSendOperationOwner",
                false,
                cl,
            )
            val attachOpMethod = ownerCls.declaredMethods.firstOrNull { m ->
                val p = m.parameterTypes
                !Modifier.isStatic(m.modifiers) &&
                    m.returnType == Boolean::class.javaPrimitiveType &&
                    p.size == 4 &&
                    p[2] == Long::class.javaPrimitiveType &&
                    p[3] == Long::class.javaPrimitiveType
            }
            if (attachOpMethod != null) {
                XposedBridge.hookMethod(attachOpMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        lastOwnSendAtMs = System.currentTimeMillis()
                        captureCurrentCaption()
                        if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)) return
                        val now = System.currentTimeMillis()
                        val src = pendingGalleryFile ?: return
                        if (!pendingIsVideo || now - pendingSince > PENDING_TTL_MS) return
                        val realDur = getVideoDurationMs(src)
                        if (realDur <= 0L) return
                        val origDur = param.args[3] as? Long ?: 0L
                        param.args[3] = realDur
                        // Also update matching duration field on the media handle (SwV/SGX) if present
                        val mediaHandle = param.args[1]
                        if (mediaHandle != null && origDur > 0L) {
                            var c: Class<*>? = mediaHandle.javaClass
                            while (c != null && c != Any::class.java) {
                                for (f in c.declaredFields) {
                                    if (Modifier.isStatic(f.modifiers)) continue
                                    try {
                                        f.isAccessible = true
                                        if (f.type == Long::class.javaPrimitiveType && f.getLong(mediaHandle) == origDur) {
                                            f.setLong(mediaHandle, realDur)
                                        } else if (f.type == java.lang.Long::class.java && (f.get(mediaHandle) as? Long) == origDur) {
                                            f.set(mediaHandle, java.lang.Long.valueOf(realDur))
                                        }
                                    } catch (_: Throwable) {
                                    }
                                }
                                c = c.superclass
                            }
                        }
                        XposedBridge.log("${Resolver.TAG}: updated SendOperationOwner video duration (${origDur}ms -> ${realDur}ms)")
                        clearGalleryPreview()
                    }
                })
                XposedBridge.log("${Resolver.TAG}: [messenger] hooked SendOperationOwner (${attachOpMethod.name})")
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapSendOperationOwner hook failed: $t")
        }

        // Video attach hook: replace recorded cache MP4 and durationMs BEFORE CreationEngine packages MsgrQuicksnapSendFile
        try {
            val sendActionsCls = Class.forName(
                "com.facebook.messaging.quicksnap.creation.engine.MsgrQuicksnapCaptureSendActionsImpl",
                false,
                cl,
            )
            val attachMethods = sendActionsCls.declaredMethods.filter { m ->
                val p = m.parameterTypes
                Modifier.isStatic(m.modifiers) &&
                    p.size == 11 &&
                    p[0] == android.net.Uri::class.java &&
                    p[1] == sendActionsCls &&
                    p[3] == String::class.java &&
                    p[4] == String::class.java &&
                    p[7] == Long::class.javaPrimitiveType &&
                    p[8] == Long::class.javaPrimitiveType &&
                    p[9] == Long::class.javaPrimitiveType &&
                    p[10] == Boolean::class.javaPrimitiveType
            }
            if (attachMethods.isNotEmpty()) {
                val attachHook = object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        lastOwnSendAtMs = System.currentTimeMillis()
                        captureCurrentCaption()
                        if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)) return
                        val now = System.currentTimeMillis()
                        val src = pendingGalleryFile ?: return
                        if (!pendingIsVideo) return
                        if (now - pendingSince > PENDING_TTL_MS) {
                            pendingGalleryFile = null
                            pendingIsVideo = false
                            clearGalleryPreview()
                            return
                        }
                        val uri = param.args[0] as? android.net.Uri ?: return
                        if (!uri.scheme.equals("file", ignoreCase = true)) return
                        val path = uri.path ?: return
                        val origDur = param.args[8] as? Long ?: 0L
                        if (!path.endsWith(".mp4", ignoreCase = true) && origDur <= 0L) return
                        try {
                            val target = File(path)
                            src.inputStream().use { inp -> target.outputStream().use { out -> inp.copyTo(out) } }
                            val realDur = getVideoDurationMs(src)
                            if (realDur > 0L) {
                                param.args[8] = realDur
                            }
                            recentVideoFile = src
                            recentVideoAtMs = now
                            attachMediaReplacedVideo = true
                            pendingGalleryFile = null
                            pendingIsVideo = false
                            clearGalleryPreview()
                            XposedBridge.log("${Resolver.TAG}: replaced attachMedia video ${target.name} (${origDur}ms -> ${realDur}ms)")
                            toastMain("Video Instant sent from gallery")
                        } catch (t: Throwable) {
                            XposedBridge.log("${Resolver.TAG}: replacing attachMedia video failed: $t")
                        }
                    }
                }
                for (m in attachMethods) XposedBridge.hookMethod(m, attachHook)
                XposedBridge.log("${Resolver.TAG}: [messenger] hooked attachMedia (${attachMethods.joinToString { it.name }})")
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapCaptureSendActionsImpl hook failed: $t")
        }

        // Upload step: resolve static upload method structurally by parameter types (no hardcoded obfuscated names)
        try {
            val upCls = XposedHelpers.findClass(UPLOAD_STEP, cl)
            val uploadMethod = upCls.declaredMethods.firstOrNull { m ->
                Modifier.isStatic(m.modifiers) &&
                    m.parameterTypes.any { it == upCls } &&
                    m.parameterTypes.any { it == String::class.java } &&
                    m.parameterTypes.any { it == Long::class.javaPrimitiveType } &&
                    m.parameterTypes.any { it == Boolean::class.javaPrimitiveType }
            }
            if (uploadMethod != null) {
                XposedBridge.hookMethod(uploadMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        lastOwnSendAtMs = System.currentTimeMillis()
                        if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                        val now = System.currentTimeMillis()
                        val src = pendingGalleryFile
                        val vidSrc = recentVideoFile?.takeIf { now - recentVideoAtMs <= 8_000L }
                        if (src == null && vidSrc == null) return
                        if (src != null && now - pendingSince > PENDING_TTL_MS) {
                            pendingGalleryFile = null
                            pendingIsVideo = false
                            clearGalleryPreview()
                            return
                        }
                        val target = findUploadFile(param.args) ?: return
                        try {
                            val isTargetVideo = param.args.firstOrNull()?.toString()?.equals("VIDEO", ignoreCase = true) == true ||
                                target.name.endsWith(".mp4", ignoreCase = true) ||
                                target.name.contains("video", ignoreCase = true)
                            if (pendingIsVideo && src != null) {
                                if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)) return
                                if (isTargetVideo) {
                                    src.inputStream().use { inp -> target.outputStream().use { out -> inp.copyTo(out) } }
                                    recentVideoFile = src
                                    recentVideoAtMs = now
                                    attachMediaReplacedVideo = false
                                    pendingGalleryFile = null
                                    pendingIsVideo = false
                                    clearGalleryPreview()
                                    XposedBridge.log("${Resolver.TAG}: replaced Instant video upload ${target.name}")
                                    toastMain("Video Instant sent from gallery")
                                } else {
                                    extractVideoFirstFrameToJpeg(src, target)?.let {
                                        XposedBridge.log("${Resolver.TAG}: replaced Instant video cover ${target.name}")
                                    }
                                }
                            } else if (!pendingIsVideo && src != null && !isTargetVideo) {
                                if (swapUploadFile(target, src)) {
                                    pendingGalleryFile = null
                                    clearGalleryPreview()
                                    XposedBridge.log("${Resolver.TAG}: replaced Instant upload file ${target.name} with gallery photo")
                                    toastMain("Instant sent from gallery photo")
                                }
                            } else if (vidSrc != null) {
                                if (isTargetVideo) {
                                    if (!attachMediaReplacedVideo && target.length() != vidSrc.length()) {
                                        vidSrc.inputStream().use { inp -> target.outputStream().use { out -> inp.copyTo(out) } }
                                        XposedBridge.log("${Resolver.TAG}: synced Instant video upload ${target.name}")
                                    }
                                } else {
                                    extractVideoFirstFrameToJpeg(vidSrc, target)?.let {
                                        XposedBridge.log("${Resolver.TAG}: replaced post-video Instant cover ${target.name}")
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            XposedBridge.log("${Resolver.TAG}: replacing upload file failed: $t")
                        }
                    }
                })
                XposedBridge.log("${Resolver.TAG}: [messenger] hooked Instants upload step (${uploadMethod.name})")
            } else {
                XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapUploadStep static upload method not found")
                PatchMonitor.reportFailure("Messenger Instants Upload", Prefs.MESSENGER_INSTANTS_UPLOAD)
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapUploadStep hook failed: $t")
            PatchMonitor.reportFailure("Messenger Instants Upload", Prefs.MESSENGER_INSTANTS_UPLOAD)
        }

        // Capture caption from MsgrQuicksnapCornerArcCaptionView: hook all 1-arg (String) void methods
        try {
            val capCls = XposedHelpers.findClass(CAPTION_VIEW, cl)
            for (m in capCls.declaredMethods) {
                if (Modifier.isStatic(m.modifiers) || m.isSynthetic) continue
                if (m.parameterTypes.size == 1 && m.parameterTypes[0] == String::class.java && m.returnType == Void.TYPE) {
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            captionViewRef = WeakReference(param.thisObject)
                            captionSetterMethod = m
                            val s = param.args.firstOrNull() as? String ?: return
                            if (s.isNotBlank()) {
                                savedCaption = s
                                savedCaptionSince = System.currentTimeMillis()
                            }
                        }
                    })
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapCornerArcCaptionView hook failed: $t")
        }

        // Resolve GraphQL publish method + GraphQL param setter via DexKit using stable GraphQL input key strings
        try {
            Resolver.resolve(lpparam, modulePath, 1, "instants_publish") { bridge ->
                bridge.findMethod {
                    matcher {
                        declaredClass(PUBLISH_REMOTE)
                        usingStrings("caption", "audience_id", "media_id")
                    }
                }
            }?.firstOrNull()?.let { pubMethod ->
                XposedBridge.hookMethod(pubMethod, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        lastOwnSendAtMs = System.currentTimeMillis()
                        if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                        inInstantsPublish.set(true)
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        inInstantsPublish.set(false)
                        if (HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) {
                            // Clear savedCaption only after publish has consumed it (not on coroutine resume if still active)
                            if (param.result?.javaClass?.name?.contains("CoroutineSingletons") != true) {
                                savedCaption = null
                            }
                        }
                    }
                })
                XposedBridge.log("${Resolver.TAG}: [messenger] hooked Instants publish (${pubMethod.name})")
            } ?: PatchMonitor.reportFailure("Messenger Instants Publish", Prefs.MESSENGER_INSTANTS_UPLOAD)

            Resolver.resolve(lpparam, modulePath, 1, "instants_publish_param_v2") { bridge ->
                val pub = bridge.findMethod {
                    matcher {
                        declaredClass(PUBLISH_REMOTE)
                        usingStrings("caption", "audience_id", "media_id")
                    }
                }.firstOrNull() ?: return@resolve null
                pub.invokes.filter { inv ->
                    inv.returnTypeName == "void" &&
                        inv.paramTypeNames.size == 3 &&
                        inv.paramTypeNames[1] == "java.lang.Object" &&
                        inv.paramTypeNames[2] == "java.lang.String"
                }.distinctBy { it.descriptor }.take(1).ifEmpty { null }
            }?.firstOrNull()?.let { putParam ->
                XposedBridge.hookMethod(putParam, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (param.args.getOrNull(2) as? String != "caption") return
                        val cur = param.args.getOrNull(1) as? String
                        val inPub = inInstantsPublish.get() == true
                        val recentSend = System.currentTimeMillis() - lastOwnSendAtMs <= 30_000L
                        if (!inPub && !recentSend) return
                        val cap = savedCaption?.takeIf {
                            it.isNotBlank() && System.currentTimeMillis() - savedCaptionSince <= PENDING_TTL_MS
                        }
                        if (!cur.isNullOrBlank() || cap == null) return
                        param.args[1] = cap
                        XposedBridge.log("${Resolver.TAG}: injected Instant caption into GraphQL publish: $cap")
                    }
                })
                XposedBridge.log("${Resolver.TAG}: [messenger] hooked Instants publish param (${putParam.declaringClass.name}.${putParam.name})")
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instants publish DexKit resolve failed: $t")
            PatchMonitor.reportFailure("Messenger Instants Publish", Prefs.MESSENGER_INSTANTS_UPLOAD)
        }
    }

    private fun attachCaptionWatcher(et: EditText) {
        if (et.getTag(0x47530001) != null) return
        et.setTag(0x47530001, true)
        val initial = et.text?.toString()
        if (!initial.isNullOrBlank()) {
            savedCaption = initial
            savedCaptionSince = System.currentTimeMillis()
        }
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val txt = s?.toString()
                if (!txt.isNullOrBlank()) {
                    savedCaption = txt
                    savedCaptionSince = System.currentTimeMillis()
                }
            }
        })
    }

    private fun watchComposerCaption(root: ViewGroup) {
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                findCaptionEditText(root)?.let { attachCaptionWatcher(it) }
                if (root.getTag(0x47530002) == null) {
                    root.setTag(0x47530002, true)
                    root.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
                        if (newFocus is EditText) {
                            attachCaptionWatcher(newFocus)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }, 300)
    }

    private fun captureCurrentCaption() {
        try {
            val root = composerRootRef?.get() ?: return
            val et = findCaptionEditText(root) ?: return
            val txt = et.text?.toString()
            if (!txt.isNullOrBlank()) {
                savedCaption = txt
                savedCaptionSince = System.currentTimeMillis()
            }
        } catch (_: Throwable) {
        }
    }

    private fun restoreCaptionIfNeeded() {
        val cap = savedCaption?.takeIf { it.isNotBlank() } ?: return
        if (System.currentTimeMillis() - savedCaptionSince > PENDING_TTL_MS) return
        val handler = Handler(Looper.getMainLooper())
        for (delay in longArrayOf(150L, 450L)) {
            handler.postDelayed({
                try {
                    val cv = captionViewRef?.get()
                    val setter = captionSetterMethod
                    if (cv != null && setter != null) {
                        setter.isAccessible = true
                        setter.invoke(cv, cap)
                    }
                    val root = composerRootRef?.get() ?: return@postDelayed
                    val et = findCaptionEditText(root) ?: return@postDelayed
                    if (et.text.isNullOrBlank()) {
                        et.setText(cap)
                        et.setSelection(cap.length)
                    }
                } catch (_: Throwable) {
                }
            }, delay)
        }
    }

    private fun findCaptionEditText(v: View): EditText? {
        if (v is EditText) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findCaptionEditText(v.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun showGalleryPreview(file: File, isVideo: Boolean = false) {
        Handler(Looper.getMainLooper()).post {
            try {
                val root = composerRootRef?.get() ?: return@post
                val camView = findCameraPreviewView(root) ?: return@post
                val parent = camView.parent as? ViewGroup ?: return@post

                // Always release any prior preview player/view when switching modes or files
                releasePreviewPlayer()
                val existing = parent.findViewWithTag<View>(GALLERY_PREVIEW_TAG)
                if (isVideo) {
                    if (existing != null) parent.removeView(existing)
                    val tv = TextureView(parent.context).apply {
                        tag = GALLERY_PREVIEW_TAG
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                try {
                                    val mp = MediaPlayer()
                                    previewMediaPlayer = mp
                                    mp.setSurface(Surface(st))
                                    mp.setDataSource(file.absolutePath)
                                    mp.isLooping = true
                                    mp.setVolume(0f, 0f)
                                    mp.setOnPreparedListener { readyMp ->
                                        applyCenterCropTransform(this@apply, readyMp.videoWidth, readyMp.videoHeight)
                                        readyMp.start()
                                    }
                                    mp.setOnVideoSizeChangedListener { _, vw, vh ->
                                        applyCenterCropTransform(this@apply, vw, vh)
                                    }
                                    mp.prepareAsync()
                                } catch (t: Throwable) {
                                    XposedBridge.log("${Resolver.TAG}: video preview playback failed: $t")
                                }
                            }

                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                releasePreviewPlayer()
                                return true
                            }
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                        }
                    }
                    val idx = parent.indexOfChild(camView)
                    val lp = camView.layoutParams ?: ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    parent.addView(tv, idx + 1, lp)
                    previewViewRef = WeakReference(tv)
                    return@post
                }

                val targetW = camView.width.coerceAtLeast(720)
                val targetH = camView.height.coerceAtLeast(720)
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                var sample = 1
                while (opts.outWidth / (sample * 2) >= targetW && opts.outHeight / (sample * 2) >= targetH) sample *= 2
                val bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?.let { decoded ->
                        val rot = exifRotation(file)
                        if (rot != 0f) {
                            val m = Matrix().apply { postRotate(rot) }
                            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
                        } else {
                            decoded
                        }
                    } ?: return@post

                if (existing is ImageView) {
                    existing.setImageBitmap(bmp)
                    existing.visibility = View.VISIBLE
                    previewViewRef = WeakReference(existing)
                    return@post
                }
                if (existing != null) parent.removeView(existing)

                val iv = ImageView(parent.context).apply {
                    tag = GALLERY_PREVIEW_TAG
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(bmp)
                }
                val idx = parent.indexOfChild(camView)
                val lp = camView.layoutParams ?: ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                parent.addView(iv, idx + 1, lp)
                previewViewRef = WeakReference(iv)
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: showGalleryPreview failed: $t")
            }
        }
    }

    private fun applyCenterCropTransform(tv: TextureView, videoW: Int, videoH: Int) {
        val viewW = tv.width.toFloat()
        val viewH = tv.height.toFloat()
        if (viewW <= 0f || viewH <= 0f || videoW <= 0 || videoH <= 0) return
        val scale = maxOf(viewW / videoW, viewH / videoH)
        val sx = (videoW * scale) / viewW
        val sy = (videoH * scale) / viewH
        val m = Matrix()
        m.setScale(sx, sy, viewW / 2f, viewH / 2f)
        tv.setTransform(m)
    }

    private fun releasePreviewPlayer() {
        val mp = previewMediaPlayer ?: return
        previewMediaPlayer = null
        runCatching { mp.stop() }
        runCatching { mp.release() }
    }

    private fun clearGalleryPreview() {
        Handler(Looper.getMainLooper()).post {
            try {
                releasePreviewPlayer()
                previewViewRef?.get()?.let { v ->
                    v.visibility = View.GONE
                    (v.parent as? ViewGroup)?.removeView(v)
                }
                previewViewRef = null
                val root = composerRootRef?.get() ?: return@post
                while (true) {
                    val preview = root.findViewWithTag<View>(GALLERY_PREVIEW_TAG) ?: break
                    preview.visibility = View.GONE
                    (preview.parent as? ViewGroup)?.removeView(preview)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun findCameraPreviewView(v: View): View? {
        if (v is TextureView || v is SurfaceView) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findCameraPreviewView(v.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun findUploadFile(args: Array<Any?>): File? {
        fun isSends(f: File) = f.path.contains("/sends/") || f.name.startsWith("quicksnap_", ignoreCase = true)
        for (a in args) {
            if (a == null || a is String || a is Number || a is Boolean) continue
            if (a is File) {
                if (isSends(a)) return a
                continue
            }
            var c: Class<*>? = a.javaClass
            while (c != null && c != Any::class.java) {
                for (f in c.declaredFields) {
                    if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                    try {
                        f.isAccessible = true
                        val v = f.get(a)
                        if (v is File && isSends(v)) return v
                    } catch (_: Throwable) {
                    }
                }
                c = c.superclass
            }
        }
        return null
    }

    private fun swapUploadFile(target: File, src: File): Boolean {
        if (!target.exists()) return false

        val tb = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(target.absolutePath, tb)
        if (tb.outWidth <= 0 || tb.outHeight <= 0) return false

        var tw = tb.outWidth
        var th = tb.outHeight
        val targetRot = exifRotation(target)
        if (targetRot == 90f || targetRot == 270f) {
            val t = tw; tw = th; th = t
        }

        val sb = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.absolutePath, sb)
        if (sb.outWidth <= 0 || sb.outHeight <= 0) return false

        var sample = 1
        while (sb.outWidth / (sample * 2) >= tw && sb.outHeight / (sample * 2) >= th) sample *= 2
        var bmp = BitmapFactory.decodeFile(src.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return false

        val srcRot = exifRotation(src)
        if (srcRot != 0f) {
            val m = Matrix().apply { postRotate(srcRot) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }

        val targetAspect = tw.toFloat() / th.toFloat()
        val aspect = bmp.width.toFloat() / bmp.height.toFloat()
        val cw: Int
        val ch: Int
        if (aspect > targetAspect) {
            ch = bmp.height
            cw = (ch * targetAspect).toInt().coerceAtLeast(1)
        } else {
            cw = bmp.width
            ch = (cw / targetAspect).toInt().coerceAtLeast(1)
        }
        val cropped = Bitmap.createBitmap(bmp, (bmp.width - cw) / 2, (bmp.height - ch) / 2, cw, ch)
        val scaled = Bitmap.createScaledBitmap(cropped, tw, th, true)
        val outBmp = if (scaled.isMutable) scaled else scaled.copy(Bitmap.Config.ARGB_8888, true)

        // Render clean non-editable corner-arc caption via static factory (Context, Typeface, String, int) -> Drawable
        try {
            val capView = captionViewRef?.get()
            val liveDrawable = if (capView != null) findFieldByType(capView, Drawable::class.java) else null
            val cap = savedCaption?.takeIf {
                it.isNotBlank() && System.currentTimeMillis() - savedCaptionSince <= PENDING_TTL_MS
            }
            if (liveDrawable != null && cap != null) {
                val ctx = appContext ?: (capView as? View)?.context
                val tf = findFieldByType(liveDrawable, TextPaint::class.java)?.typeface
                val factory = liveDrawable.javaClass.declaredMethods.firstOrNull { m ->
                    Modifier.isStatic(m.modifiers) &&
                        m.returnType == liveDrawable.javaClass &&
                        m.parameterTypes.contentEquals(
                            arrayOf(Context::class.java, Typeface::class.java, String::class.java, Int::class.javaPrimitiveType),
                        )
                }
                if (factory != null) {
                    factory.isAccessible = true
                    val cleanDrawable = factory.invoke(null, ctx, tf, cap, tw) as? Drawable
                    if (cleanDrawable != null) {
                        cleanDrawable.setBounds(0, 0, tw, th)
                        cleanDrawable.draw(Canvas(outBmp))
                        XposedBridge.log("${Resolver.TAG}: rendered clean static corner-arc caption (${factory.name}): $cap")
                    }
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: caption render onto gallery photo failed: $t")
        }

        FileOutputStream(target, false).use { out ->
            outBmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
            out.flush()
        }
        return true
    }

    private fun <T> findFieldByType(obj: Any, type: Class<T>): T? {
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                if (type.isAssignableFrom(f.type)) {
                    try {
                        f.isAccessible = true
                        @Suppress("UNCHECKED_CAST")
                        (f.get(obj) as? T)?.let { return it }
                    } catch (_: Throwable) {
                    }
                }
            }
            c = c.superclass
        }
        return null
    }

    private fun exifRotation(f: File): Float = try {
        when (ExifInterface(f.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    } catch (_: Throwable) {
        0f
    }

    // ------------------------------------------------------------------------------------------
    // View-Once photos / videos in chat (MediaViewFragment + EphemeralMediaViewerFragment)
    // ------------------------------------------------------------------------------------------

    private fun installViewOnceInfinite(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        val cl = lp.classLoader
        var hookedCount = 0
        var binderHooks = 0

        // 1) SDK View-Once Action Sender (SdkViewOnceActionSendBinder)
        runCatching {
            val sdkMethods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_vo_sdk_binder_v1") { bridge ->
                bridge.findMethod(
                    org.luckypray.dexkit.query.FindMethod.create().matcher(
                        org.luckypray.dexkit.query.matchers.MethodMatcher.create()
                            .usingStrings("SdkViewOnceActionSendBinder", "openedViewOnceMessage: type=VIEW_ONCE_ACTION otid=")
                            .returnType(Void.TYPE)
                    )
                ).ifEmpty { null }
            }
            if (!sdkMethods.isNullOrEmpty()) {
                for (m in sdkMethods) {
                    if (Modifier.isAbstract(m.modifiers) || m.isSynthetic) continue
                    if (runCatching { m.declaringClass.getDeclaredField("\$t") }.isSuccess) continue
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_INFINITE)) return
                            param.result = null
                            XposedBridge.log("${Resolver.TAG}: [msgr-vo-inf] blocked SdkViewOnceActionSendBinder (${m.declaringClass.simpleName}.${m.name})")
                        }
                    })
                    hookedCount++
                    binderHooks++
                }
            }
        }.onFailure {
            XposedBridge.log("${Resolver.TAG}: [msgr-vo-inf] SdkViewOnceActionSendBinder hook failed: $it")
        }

        // 2) MDCore View-Once Action Sender (MDCoreViewOnceActionSendBinder)
        runCatching {
            val mdCoreMethods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_vo_mdcore_binder_v1") { bridge ->
                bridge.findMethod(
                    org.luckypray.dexkit.query.FindMethod.create().matcher(
                        org.luckypray.dexkit.query.matchers.MethodMatcher.create()
                            .usingStrings("MDCoreViewOnceActionSendBinder", "raven_view_non_otid_target")
                            .returnType(Void.TYPE)
                    )
                ).ifEmpty { null }
            }
            if (!mdCoreMethods.isNullOrEmpty()) {
                for (m in mdCoreMethods) {
                    if (Modifier.isAbstract(m.modifiers) || m.isSynthetic) continue
                    if (runCatching { m.declaringClass.getDeclaredField("\$t") }.isSuccess) continue
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_INFINITE)) return
                            param.result = null
                            XposedBridge.log("${Resolver.TAG}: [msgr-vo-inf] blocked MDCoreViewOnceActionSendBinder (${m.declaringClass.simpleName}.${m.name})")
                        }
                    })
                    hookedCount++
                    binderHooks++
                }
            }
        }.onFailure {
            XposedBridge.log("${Resolver.TAG}: [msgr-vo-inf] MDCoreViewOnceActionSendBinder hook failed: $it")
        }

        // 3) MSYS TAM safeDispatchToDbConnectionAndResolve ("TamClientThreadUpdateEphemeralMediaStatus")
        runCatching {
            val featureCls = XposedHelpers.findClass("com.facebook.msys.mca.MailboxFeature", cl)
            val hooks = XposedBridge.hookAllMethods(
                featureCls,
                "safeDispatchToDbConnectionAndResolve",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_INFINITE)) return
                        if (param.args?.any { it == "TamClientThreadUpdateEphemeralMediaStatus" } == true) {
                            param.result = null
                            XposedBridge.log("${Resolver.TAG}: [msgr-vo-inf] blocked TAM safeDispatch (TamClientThreadUpdateEphemeralMediaStatus)")
                        }
                    }
                },
            )
            hookedCount += hooks.size
        }.onFailure {
            XposedBridge.log("${Resolver.TAG}: [msgr-vo-inf] TAM safeDispatch hook failed: $it")
        }

        // 4) Open Chat / Broadcast SDK state update remote data source & coroutine
        for (clsName in listOf(
            "com.facebook.xapp.messaging.composer.broadcast.sdk.sender.viewonce.repo.remote.UpdateEphemeralMediaStateRemoteDataSource",
            "com.facebook.xapp.messaging.composer.broadcast.sdk.sender.viewonce.repo.UpdateEphemeralMediaStateRepository\$updateEphemeralMediaState\$1",
        )) {
            runCatching {
                val cls = XposedHelpers.findClass(clsName, cl)
                val targets = if (clsName.endsWith("\$1")) {
                    cls.declaredMethods.filter { it.name == "invokeSuspend" && !it.isSynthetic }
                } else {
                    cls.declaredMethods.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic && !Modifier.isAbstract(it.modifiers) }
                }
                for (m in targets) {
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_INFINITE)) return
                            param.result = if (m.returnType == Void.TYPE) null else Unit
                            XposedBridge.log("${Resolver.TAG}: [msgr-vo-inf] blocked state update (${cls.simpleName}.${m.name})")
                        }
                    })
                    hookedCount++
                }
            }
        }

        // 3) EphemeralMediaData constructor guard: force SEEN/REPLAYED/EXPIRED back to UNSEEN
        runCatching {
            val dataCls = XposedHelpers.findClass("com.facebook.messaging.model.attachment.EphemeralMediaData", cl)
            val stateCls = XposedHelpers.findClass("com.facebook.messaging.model.attachment.EphemeralMediaState", cl)
            val unseen = stateCls.enumConstants?.firstOrNull { (it as? Enum<*>)?.name == "UNSEEN" }
            if (unseen != null) {
                XposedBridge.hookAllConstructors(dataCls, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_INFINITE)) return
                        val args = param.args ?: return
                        for (i in args.indices) {
                            val a = args[i]
                            if (a is Enum<*> && stateCls.isInstance(a)) {
                                if (a.name == "SEEN" || a.name == "REPLAYED" || a.name == "EXPIRED") {
                                    args[i] = unseen
                                }
                            }
                        }
                    }
                })
                hookedCount++
            }
        }.onFailure {
            XposedBridge.log("${Resolver.TAG}: [msgr-vo-inf] EphemeralMediaData guard failed: $it")
        }

        XposedBridge.log("${Resolver.TAG}: [msgr-vo-inf] hooked $hookedCount View-Once Infinite target(s) (binders=$binderHooks)")
        if (hookedCount == 0 || binderHooks == 0) {
            PatchMonitor.reportFailure("Messenger View-Once Infinite", Prefs.MESSENGER_VIEW_ONCE_INFINITE)
        }
    }

    private fun installViewOnce(cl: ClassLoader) {
        for (fragName in listOf(EPHEMERAL_FRAG, MEDIA_VIEW_FRAG)) {
            try {
                val cls = XposedHelpers.findClass(fragName, cl)
                val isDedicatedEphemeral = (fragName == EPHEMERAL_FRAG)
                XposedBridge.hookAllMethods(cls, "onCreate", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
                        bestEphemeralBitmap = null
                        bestEphemeralArea = 0L
                        lastEphemeralVideoUrl = null
                        capturedDecryptedMp4 = null
                        capturedExoSourceFile = null
                        // Only enable capture immediately on the dedicated ephemeral viewer;
                        // for shared MediaViewFragment, verify arguments/items first so normal
                        // photos and videos are never cached or given a View-Once save button.
                        ephemeralActive = isDedicatedEphemeral || isViewOnceMediaViewer(param.thisObject)
                    }
                })
                for (endMethod in listOf("onDismiss", "onDestroyView")) {
                    try {
                        XposedBridge.hookAllMethods(cls, endMethod, object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                ephemeralActive = false
                            }
                        })
                    } catch (_: Throwable) {
                    }
                }
                XposedBridge.hookAllMethods(cls, "onResume", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) {
                            ephemeralActive = false
                            return
                        }
                        val frag = param.thisObject
                        val isVo = isDedicatedEphemeral || isViewOnceMediaViewer(frag)
                        ephemeralActive = isVo
                        val root = getOverlayRoot(frag) ?: return
                        val existing = root.findViewWithTag<View>(EPHEMERAL_BTN_TAG)
                        if (!isVo) {
                            if (existing != null) (existing.parent as? ViewGroup)?.removeView(existing)
                            return
                        }
                        if (existing != null) return
                        addDownloadButton(
                            root,
                            EPHEMERAL_BTN_TAG,
                            urlProvider = { pickViewOnceUrl(frag) },
                            bitmapProvider = { bestEphemeralBitmap },
                        )
                    }
                })
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: $fragName hook failed: $t")
                PatchMonitor.reportFailure("Messenger View-Once Viewer", Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)
            }
        }

        // Capture decrypted View-Once MP4 files opened by HeroPlayer/ExoPlayer via ISO BMFF "ftyp" header
        val mp4FileHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!ephemeralActive || !HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
                val f = when (val arg = param.args.firstOrNull()) {
                    is File -> arg
                    is String -> File(arg)
                    else -> null
                } ?: return
                captureMp4IfValid(f)
            }
        }
        try { XposedBridge.hookAllConstructors(FileInputStream::class.java, mp4FileHook) } catch (_: Throwable) {}
        try { XposedBridge.hookAllConstructors(RandomAccessFile::class.java, mp4FileHook) } catch (_: Throwable) {}
        try { XposedBridge.hookAllMethods(ParcelFileDescriptor::class.java, "open", mp4FileHook) } catch (_: Throwable) {}

        for (cls in listOf(MediaPlayer::class.java, MediaMetadataRetriever::class.java, MediaExtractor::class.java)) {
            try {
                XposedBridge.hookAllMethods(cls, "setDataSource", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!ephemeralActive || !HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
                        for (arg in param.args) {
                            when (arg) {
                                is String -> if (isUrlOrPath(arg)) lastEphemeralVideoUrl = arg
                                is Uri -> if (isUrlOrPath(arg.toString())) lastEphemeralVideoUrl = arg.toString()
                            }
                        }
                    }
                })
            } catch (_: Throwable) {
            }
        }

        // Capture largest real photo bitmap drawn while viewer is active
        val drawHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!ephemeralActive) return
                val bmp = param.args.firstOrNull() as? Bitmap ?: return
                considerBitmap(bmp)
            }
        }
        for (name in listOf("android.graphics.BaseCanvas", "android.graphics.BaseRecordingCanvas", "android.graphics.Canvas")) {
            try {
                XposedBridge.hookAllMethods(Class.forName(name), "drawBitmap", drawHook)
            } catch (_: Throwable) {
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                XposedBridge.hookAllMethods(ImageDecoder::class.java, "decodeBitmap", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!ephemeralActive) return
                        (param.result as? Bitmap)?.let { considerBitmap(it) }
                    }
                })
            } catch (_: Throwable) {
            }
        }
    }

    private fun captureMp4IfValid(f: File) {
        if (!ephemeralActive) return
        if (Thread.currentThread().name.startsWith("gsf-")) return
        if (inMp4Check.get() == true) return
        inMp4Check.set(true)
        try {
            if (f.name == "gsf_vo_video.mp4" || f.name == "gsf_instant_pick.bin") return
            if (f.path.contains("gsf_recalled_vault")) return
            if (!f.exists() || !f.isFile) return
            val len = f.length()
            if (len < 30_000L || len > 150_000_000L) return
            val hdr = ByteArray(12)
            RandomAccessFile(f, "r").use { raf ->
                if (raf.read(hdr) < 12) return
            }
            if (hdr[4] == 'f'.code.toByte() && hdr[5] == 't'.code.toByte() && hdr[6] == 'y'.code.toByte() && hdr[7] == 'p'.code.toByte()) {
                val ctx = appContext
                if (f.name.endsWith(".v3.exo")) {
                    capturedExoSourceFile = f
                }
                val prev = capturedDecryptedMp4
                if (prev != null && prev.exists() && prev.length() >= len && !f.name.endsWith(".v3.exo")) return
                if (ctx != null) {
                    val copy = File(ctx.cacheDir, "gsf_vo_video.mp4")
                    if (f.name.endsWith(".v3.exo")) {
                        val totalExo = totalExoChunkBytes(f)
                        if (copy.exists() && totalExo > 0L && copy.length() == totalExo && capturedExoSourceFile?.absolutePath == f.absolutePath) {
                            return
                        }
                        assembleExoChunks(f, copy)
                    } else if (copy.length() != len) {
                        f.copyTo(copy, overwrite = true)
                    }
                    capturedDecryptedMp4 = copy
                    lastEphemeralVideoUrl = copy.absolutePath
                } else {
                    capturedDecryptedMp4 = f
                    lastEphemeralVideoUrl = f.absolutePath
                }
                XposedBridge.log("${Resolver.TAG}: captured view-once MP4 (${capturedDecryptedMp4?.length() ?: len}B) from ${f.name}")
            }
        } catch (_: Throwable) {
        } finally {
            inMp4Check.set(false)
        }
    }

    private fun isViewOnceMediaViewer(frag: Any?): Boolean {
        if (frag == null) return false
        if (frag.javaClass.name == EPHEMERAL_FRAG) return true
        val seen = IdentityHashMap<Any, Boolean>()
        var reason: String? = null
        // 1. Check Fragment arguments Bundle for view-once/ephemeral flags or Message attachments
        runCatching {
            val args = XposedHelpers.callMethod(frag, "getArguments") as? Bundle ?: return@runCatching
            args.classLoader = frag.javaClass.classLoader
            for (k in args.keySet()) {
                val low = k.lowercase()
                @Suppress("DEPRECATION")
                val v = runCatching { args.get(k) }.getOrNull() ?: continue
                if (low.contains("view_once") || low.contains("viewonce") || low.contains("ephemeral")) {
                    val truthy = when (v) {
                        is Boolean -> v
                        is Number -> v.toLong() != 0L
                        is String -> v.isNotBlank() && !v.equals("false", true) && v != "0" &&
                            !v.equals("NONE", true) && !v.equals("PERMANENT", true)
                        else -> isEphemeralMediaValue(v, 0, seen)
                    }
                    if (truthy) {
                        reason = "arg:$k"
                        return@runCatching
                    }
                }
                if (v is android.os.Parcelable && (k == "message_key" || v.javaClass.name == MESSAGE_CLASS)) {
                    if (isEphemeralMediaValue(v, 0, seen)) {
                        reason = "argMsg:$k"
                        return@runCatching
                    }
                } else if (v is Iterable<*> && k == "media_message_items_key") {
                    for (item in v) {
                        if (item != null && isMediaMessageItemViewOnce(item, seen)) {
                            reason = "argItem:$k"
                            return@runCatching
                        }
                    }
                }
            }
        }
        // 2. Check MediaMessageItem fields populated on MediaViewFragment
        if (reason == null) {
            var c: Class<*>? = frag.javaClass
            while (c != null && c != Any::class.java && reason == null) {
                val cur = c
                for (f in runCatching { cur.declaredFields }.getOrDefault(emptyArray())) {
                    if (Modifier.isStatic(f.modifiers)) continue
                    if (f.type.name == MEDIA_MSG_ITEM) {
                        val item = runCatching { f.isAccessible = true; f.get(frag) }.getOrNull() ?: continue
                        if (isMediaMessageItemViewOnce(item, seen)) {
                            reason = "fieldItem:${f.type.simpleName}"
                            break
                        }
                    }
                }
                c = c.superclass
            }
        }
        val isVo = reason != null
        XposedBridge.log("${Resolver.TAG}: MediaViewFragment viewOnce=$isVo${if (reason != null) " ($reason)" else ""}")
        return isVo
    }

    private fun isMediaMessageItemViewOnce(item: Any, seen: IdentityHashMap<Any, Boolean>): Boolean {
        for (m in runCatching { item.javaClass.methods }.getOrDefault(emptyArray())) {
            if (m.parameterTypes.isNotEmpty() || Modifier.isStatic(m.modifiers)) continue
            if (m.returnType.name == MESSAGE_CLASS) {
                val msg = runCatching { m.invoke(item) }.getOrNull() ?: continue
                if (isEphemeralMediaValue(msg, 0, seen)) return true
            }
        }
        return isEphemeralMediaValue(item, 0, seen)
    }

    private fun isEphemeralMediaValue(obj: Any?, depth: Int, seen: IdentityHashMap<Any, Boolean>): Boolean {
        if (obj == null || depth > 3) return false
        if (obj !is String && obj !is Enum<*> && seen.put(obj, true) != null) return false
        val clsName = obj.javaClass.name
        if (clsName == "com.facebook.messaging.model.attachment.EphemeralMediaType" ||
            clsName == "com.facebook.messaging.model.attachment.EphemeralMediaState"
        ) {
            val name = (obj as? Enum<*>)?.name ?: obj.toString()
            return name.isNotEmpty() && !name.equals("NONE", true) &&
                !name.equals("PERMANENT", true) && !name.equals("UNKNOWN", true)
        }
        if (clsName == "com.facebook.messaging.model.attachment.EphemeralMediaData") {
            for (f in runCatching { obj.javaClass.declaredFields }.getOrDefault(emptyArray())) {
                if (Modifier.isStatic(f.modifiers)) continue
                if (f.type.name == "com.facebook.messaging.model.attachment.EphemeralMediaType") {
                    val tv = runCatching { f.isAccessible = true; f.get(obj) }.getOrNull() ?: return true
                    return isEphemeralMediaValue(tv, depth + 1, seen)
                }
            }
            return true
        }
        if (obj is Iterable<*>) {
            for (el in obj) {
                if (isEphemeralMediaValue(el, depth + 1, seen)) return true
            }
            return false
        }
        if (clsName.startsWith("java.") || clsName.startsWith("android.")) return false
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            val cur = c
            for (f in runCatching { cur.declaredFields }.getOrDefault(emptyArray())) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val tName = f.type.name
                if (tName == "com.facebook.messaging.model.attachment.EphemeralMediaData" ||
                    tName == "com.facebook.messaging.model.attachment.EphemeralMediaType" ||
                    tName == "com.facebook.messaging.model.attachment.EphemeralMediaState"
                ) {
                    val v = runCatching { f.isAccessible = true; f.get(obj) }.getOrNull() ?: continue
                    if (isEphemeralMediaValue(v, depth + 1, seen)) return true
                } else if (clsName == MESSAGE_CLASS && tName.startsWith("com.google.common.collect.")) {
                    val v = runCatching { f.isAccessible = true; f.get(obj) }.getOrNull() as? Iterable<*> ?: continue
                    val first = runCatching { v.firstOrNull() }.getOrNull() ?: continue
                    if (first.javaClass.name.endsWith("model.attachment.Attachment") &&
                        isEphemeralMediaValue(v, depth + 1, seen)
                    ) return true
                }
            }
            c = c.superclass
        }
        return false
    }

    private fun totalExoChunkBytes(firstChunk: File): Long {
        val dir = firstChunk.parentFile ?: return firstChunk.length()
        val keyPrefix = firstChunk.name.substringBefore('.') + "."
        var total = 0L
        for (f in dir.listFiles { c -> c.isFile && c.name.startsWith(keyPrefix) && c.name.endsWith(".v3.exo") } ?: return firstChunk.length()) {
            total += f.length()
        }
        return total
    }

    private fun assembleExoChunks(firstChunk: File, dst: File) {
        val dir = firstChunk.parentFile ?: run {
            firstChunk.copyTo(dst, overwrite = true)
            return
        }
        val keyPrefix = firstChunk.name.substringBefore('.') + "."
        val chunks = dir.listFiles { f ->
            f.isFile && f.name.startsWith(keyPrefix) && f.name.endsWith(".v3.exo")
        }?.mapNotNull { f ->
            val parts = f.name.split('.')
            val offset = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
            offset to f
        }?.sortedBy { it.first } ?: emptyList()

        if (chunks.size <= 1) {
            firstChunk.copyTo(dst, overwrite = true)
            return
        }
        val tmp = File(dst.parentFile, "${dst.name}.tmp")
        tmp.outputStream().use { out ->
            for ((_, cf) in chunks) {
                cf.inputStream().use { it.copyTo(out) }
            }
        }
        if (!tmp.renameTo(dst)) {
            tmp.copyTo(dst, overwrite = true)
            tmp.delete()
        }
    }

    private fun considerBitmap(bmp: Bitmap) {
        try {
            if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
            if (bmp.isRecycled) return
            val area = bmp.width.toLong() * bmp.height.toLong()
            if (area < 160_000L || area > 40_000_000L || area <= bestEphemeralArea) return
            val dm = appContext?.resources?.displayMetrics
            if (dm != null && bmp.width == dm.widthPixels && bmp.height == dm.heightPixels) return
            val copy = bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return
            bestEphemeralBitmap = copy
            bestEphemeralArea = area
        } catch (_: Throwable) {
        }
    }

    private class Cand(val value: String, val score: Long, val video: Boolean)

    @Suppress("DEPRECATION")
    private fun pickViewOnceUrl(frag: Any): String? {
        // 0. Check captured decrypted local MP4 FIRST (before any reflection that could throw NoClassDefFoundError)
        val ctx = appContext
        val exoSrc = capturedExoSourceFile
        if (exoSrc != null && exoSrc.exists() && ctx != null) {
            runCatching {
                val copy = File(ctx.cacheDir, "gsf_vo_video.mp4")
                assembleExoChunks(exoSrc, copy)
                if (copy.exists() && copy.length() >= 30_000L) {
                    capturedDecryptedMp4 = copy
                }
            }
        }
        capturedDecryptedMp4?.takeIf { it.exists() && it.length() >= 30_000L }?.let { f ->
            XposedBridge.log("${Resolver.TAG}: view-once video selected (decrypted MP4, ${f.length()}B): ${f.absolutePath}")
            return "VIDEO::" + f.absolutePath
        }
        if (ctx != null) {
            val cached = File(ctx.cacheDir, "gsf_vo_video.mp4")
            if (cached.exists() && cached.length() >= 30_000L &&
                System.currentTimeMillis() - cached.lastModified() <= 60_000L
            ) {
                XposedBridge.log("${Resolver.TAG}: view-once video selected (recent cache MP4, ${cached.length()}B)")
                return "VIDEO::" + cached.absolutePath
            }
        }

        val cands = ArrayList<Cand>()
        val seen = IdentityHashMap<Any, Boolean>()

        // 1. Dynamically discover MediaMessageItem fields on MediaViewFragment (no hardcoded field/method names)
        val items = ArrayList<Any>()
        var c: Class<*>? = frag.javaClass
        while (c != null && c != Any::class.java) {
            val fields = try { c.declaredFields } catch (_: Throwable) { emptyArray() }
            for (f in fields) {
                if (Modifier.isStatic(f.modifiers)) continue
                if (f.type.name == MEDIA_MSG_ITEM) {
                    try {
                        f.isAccessible = true
                        f.get(frag)?.let { items.add(it) }
                    } catch (_: Throwable) {
                    }
                }
            }
            c = c.superclass
        }
        for (item in items) {
            val methods = try { item.javaClass.methods } catch (_: Throwable) { emptyArray() }
            for (m in methods) {
                if (m.parameterTypes.isNotEmpty() || Modifier.isStatic(m.modifiers)) continue
                try {
                    when (m.returnType.name) {
                        "android.net.Uri" -> {
                            val u = m.invoke(item) as? Uri ?: continue
                            val s = u.toString()
                            if (isUrlOrPath(s)) {
                                val isVid = s.substringBefore('?').lowercase().endsWith(".mp4")
                                cands.add(Cand(s, 3_000_000L, isVid))
                            }
                        }
                        MEDIA_RESOURCE -> {
                            val res = m.invoke(item) ?: continue
                            walkMediaResource(res, cands)
                        }
                        MESSAGE_CLASS -> {
                            val msg = m.invoke(item) ?: continue
                            walkMessageAttachments(msg, cands, seen)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }

        // 2. EphemeralMediaViewerFragment receives Message in arguments("message_key")
        try {
            val args = XposedHelpers.callMethod(frag, "getArguments") as? Bundle
            if (args != null) {
                args.classLoader = frag.javaClass.classLoader
                val msg = args.getParcelable<android.os.Parcelable>("message_key")
                if (msg != null) walkMessageAttachments(msg, cands, seen)
            }
        } catch (_: Throwable) {
        }

        // 3. Captured decrypted local MP4 (highest priority — E2EE remote/content URIs are often encrypted/unreadable)
        capturedDecryptedMp4?.takeIf { it.exists() && it.length() >= 30_000L }?.let { f ->
            cands.add(Cand(f.absolutePath, 10_000_000L, true))
        }
        lastEphemeralVideoUrl?.let { v ->
            cands.add(Cand(v, 500_000L, true))
        }

        cands.filter { it.video }.maxByOrNull { it.score }?.let {
            XposedBridge.log("${Resolver.TAG}: view-once video selected (score=${it.score}): ${it.value}")
            return "VIDEO::" + it.value
        }
        cands.filter { !it.video }.maxByOrNull { it.score }?.let { return it.value }
        return null
    }

    private fun walkMediaResource(res: Any, out: MutableList<Cand>) {
        for (f in res.javaClass.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type != Uri::class.java) continue
            try {
                f.isAccessible = true
                val s = (f.get(res) as? Uri)?.toString() ?: continue
                if (!isUrlOrPath(s)) continue
                val isVid = s.substringBefore('?').lowercase().endsWith(".mp4")
                out.add(Cand(s, 1_500_000L, isVid))
            } catch (_: Throwable) {
            }
        }
    }

    private fun walkMessageAttachments(msg: Any, cands: MutableList<Cand>, seen: IdentityHashMap<Any, Boolean>) {
        var c: Class<*>? = msg.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                try {
                    f.isAccessible = true
                    val v = f.get(msg)
                    if (v is Iterable<*>) {
                        val first = v.firstOrNull() ?: continue
                        if (first.javaClass.name.endsWith("model.attachment.Attachment")) {
                            for (a in v) walkAttachment(a, 0, false, cands, seen)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            c = c.superclass
        }
    }

    private fun isImageExt(s: String): Boolean {
        val l = s.substringBefore('?').lowercase()
        return l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") || l.endsWith(".webp") || l.endsWith(".gif")
    }

    private fun walkAttachment(o: Any?, depth: Int, inVideo: Boolean, out: MutableList<Cand>, seen: IdentityHashMap<Any, Boolean>) {
        if (o == null || depth > 6) return
        when (o) {
            is String -> {
                if (o.startsWith("http://") || o.startsWith("https://")) {
                    if (inVideo) {
                        if (!isImageExt(o)) out.add(Cand(o, 1000, true))
                    } else if (o.substringBefore('?').lowercase().endsWith(".mp4")) {
                        out.add(Cand(o, 1000, true))
                    }
                }
                return
            }
            is Uri -> {
                val s = o.toString()
                if (isUrlOrPath(s)) {
                    if (inVideo) {
                        if (!isImageExt(s)) out.add(Cand(s, 1000, true))
                    } else if (s.substringBefore('?').lowercase().endsWith(".mp4")) {
                        out.add(Cand(s, 1000, true))
                    }
                }
                return
            }
            is Number, is Boolean, is Char, is Context, is View, is ClassLoader -> return
        }
        if (seen.put(o, true) != null) return
        val cls = o.javaClass
        val n = cls.name
        if (n.endsWith("model.attachment.ImageUrl")) {
            var w = 0
            var h = 0
            var u: String? = null
            for (f in cls.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                try {
                    f.isAccessible = true
                    when (f.type) {
                        Int::class.javaPrimitiveType -> if (w == 0) w = f.getInt(o) else h = f.getInt(o)
                        String::class.java -> u = f.get(o) as? String
                    }
                } catch (_: Throwable) {
                }
            }
            if (u != null && isUrlOrPath(u)) {
                out.add(Cand(u, (w.toLong() * h.toLong()).coerceAtLeast(1L), false))
            }
            return
        }
        if (o is Iterable<*>) {
            for (e in o) walkAttachment(e, depth + 1, inVideo, out, seen)
            return
        }
        if (o is Map<*, *>) {
            for (e in o.values) walkAttachment(e, depth + 1, inVideo, out, seen)
            return
        }
        if (o is Array<*>) {
            for (e in o) walkAttachment(e, depth + 1, inVideo, out, seen)
            return
        }
        if (!(n.startsWith("com.facebook") || n.startsWith("X.") || n.startsWith("com.google.common.collect"))) return
        val nowVideo = inVideo || n.endsWith("model.attachment.VideoData")
        var c: Class<*>? = cls
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                try {
                    f.isAccessible = true
                    walkAttachment(f.get(o), depth + 1, nowVideo, out, seen)
                } catch (_: Throwable) {
                }
            }
            c = c.superclass
        }
    }

    // ------------------------------------------------------------------------------------------
    // Shared helpers
    // ------------------------------------------------------------------------------------------

    private fun isUrlOrPath(s: String): Boolean =
        s.startsWith("http://") || s.startsWith("https://") || s.startsWith("file://") || s.startsWith("content://") || s.startsWith("/")

    private fun toastMain(msg: String) {
        val ctx = appContext ?: return
        Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
    }

    private fun removeTag(root: ViewGroup?, tagName: String) {
        if (root == null) return
        while (true) {
            val existing = root.findViewWithTag<View>(tagName) ?: return
            val parent = existing.parent as? ViewGroup ?: return
            parent.removeView(existing)
        }
    }

    private fun clearViewerOverlay(extraRoot: ViewGroup? = null) {
        val roots = listOfNotNull(
            viewerOverlayRootRef?.get(),
            extraRoot,
            extraRoot?.rootView as? ViewGroup,
        )
        for (r in roots) {
            removeTag(r, BTN_TAG)
            removeTag(r, VAULT_VIEWER_BTN_TAG)
        }
    }

    private fun clearComposerOverlay(extraRoot: ViewGroup? = null) {
        val roots = listOfNotNull(
            composerOverlayRootRef?.get(),
            extraRoot,
            extraRoot?.rootView as? ViewGroup,
        )
        for (r in roots) {
            removeTag(r, UPLOAD_BTN_TAG)
            removeTag(r, VAULT_COMPOSER_BTN_TAG)
        }
    }

    private fun isComposerActive(): Boolean {
        val comp = activeComposerFragRef?.get() ?: return false
        val added = runCatching { XposedHelpers.callMethod(comp, "isAdded") as? Boolean }.getOrNull() == true
        val resumed = runCatching { XposedHelpers.callMethod(comp, "isResumed") as? Boolean }.getOrNull() == true
        val view = runCatching { XposedHelpers.callMethod(comp, "getView") as? View }.getOrNull()
        return added && resumed && view != null && view.isAttachedToWindow && view.visibility == View.VISIBLE
    }

    private fun ensureViewerButtons(frag: Any, fragName: String, root: ViewGroup) {
        if (fragName == VIEWER_FRAG && isComposerActive()) {
            clearViewerOverlay(root)
            return
        }
        val dlOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_DOWNLOAD)
        val vaultOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VAULT)
        clearComposerOverlay(root)
        removeTag(root, BTN_TAG)
        removeTag(root, VAULT_VIEWER_BTN_TAG)
        viewerOverlayRootRef = WeakReference(root)
        if (dlOn) {
            addDownloadButton(
                root,
                BTN_TAG,
                urlProvider = { pickQuicksnapOriginalUrl(frag) },
                bitmapProvider = { null },
            )
        }
        if (vaultOn) {
            addVaultButton(root, nextToDownload = dlOn, tagName = VAULT_VIEWER_BTN_TAG) {
                if (fragName == VIEWER_FRAG) archiveActiveViewerInstant(frag, root)
            }
        }
    }

    private fun ensureComposerButtons(root: ViewGroup) {
        val uploadOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)
        val vaultOn = HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VAULT)
        clearViewerOverlay(root)
        removeTag(root, UPLOAD_BTN_TAG)
        removeTag(root, VAULT_COMPOSER_BTN_TAG)
        composerOverlayRootRef = WeakReference(root)
        if (uploadOn) {
            addUploadButton(root)
        }
        if (vaultOn) {
            addVaultButton(root, nextToDownload = false, tagName = VAULT_COMPOSER_BTN_TAG)
        }
    }

    private fun getOverlayRoot(fragment: Any): ViewGroup? {
        try {
            val dialog = XposedHelpers.callMethod(fragment, "getDialog") as? Dialog
            val decor = dialog?.window?.decorView as? ViewGroup
            if (decor != null) return decor
        } catch (_: Throwable) {
        }
        return try {
            XposedHelpers.callMethod(fragment, "getView") as? ViewGroup
        } catch (_: Throwable) {
            null
        }
    }

    private fun addDownloadButton(
        root: ViewGroup,
        viewTag: String,
        urlProvider: () -> String?,
        bitmapProvider: () -> Bitmap?,
    ) {
        val ctx = root.context
        appContext = ctx.applicationContext
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val btn = M3Ui.createIconButton(
            ctx = ctx,
            kind = M3Ui.IconKind.DOWNLOAD,
            containerColor = 0xCC1C1E26.toInt(),
            iconColor = Color.WHITE,
            sizeDp = 48,
            iconDp = 22,
            cornerRadiusDp = M3Ui.Shape.LARGE,
            elevationDp = 6,
            tagName = viewTag,
        ) {
            val url = try {
                urlProvider()
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: urlProvider threw: $t")
                null
            }
            val bmp = if (url == null) bitmapProvider() else null
            if (url == null && bmp == null) {
                Toast.makeText(ctx, Strings.noMediaFoundYet(Strings.isVietnamese(ctx)), Toast.LENGTH_SHORT).show()
                return@createIconButton
            }
            Toast.makeText(ctx, Strings.downloading(Strings.isVietnamese(ctx)), Toast.LENGTH_SHORT).show()
            if (url != null) {
                downloadAndSave(ctx.applicationContext, url)
            } else if (bmp != null) {
                saveBitmap(ctx.applicationContext, bmp)
            }
        }

        val lp = FrameLayout.LayoutParams(px(48), px(48), Gravity.BOTTOM or Gravity.START).apply {
            bottomMargin = px(136)
            marginStart = px(14)
        }
        root.addView(btn, lp)
    }

    private fun addVaultButton(
        root: ViewGroup,
        nextToDownload: Boolean,
        tagName: String = VAULT_BTN_TAG,
        beforeOpen: (() -> Unit)? = null,
    ) {
        val ctx = root.context
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val btn = M3Ui.createIconButton(
            ctx = ctx,
            kind = M3Ui.IconKind.PHOTO_LIBRARY,
            containerColor = 0xCC1C1E26.toInt(),
            iconColor = Color.WHITE,
            sizeDp = 48,
            iconDp = 22,
            cornerRadiusDp = M3Ui.Shape.LARGE,
            elevationDp = 6,
            tagName = tagName,
        ) {
            try {
                beforeOpen?.invoke()
                InstantsVaultDialog.show(ctx, pauseCamera = { pauseCameraForVault() })
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: InstantsVaultDialog failed: $t")
                Toast.makeText(ctx, Strings.vaultError(Strings.isVietnamese(ctx), t.message), Toast.LENGTH_SHORT).show()
            }
        }

        val hasPrimary = nextToDownload || root.findViewWithTag<View>(UPLOAD_BTN_TAG) != null
        val lp = FrameLayout.LayoutParams(px(48), px(48), Gravity.BOTTOM or Gravity.START).apply {
            bottomMargin = px(if (hasPrimary) 194 else 136)
            marginStart = px(14)
        }
        root.addView(btn, lp)
    }

    private fun findActiveSimpleCameraFragment(): Any? {
        activeSimpleCameraFragRef?.get()?.let { f ->
            if (runCatching { XposedHelpers.callMethod(f, "isAdded") as? Boolean }.getOrNull() == true) {
                return f
            }
        }
        val comp = activeComposerFragRef?.get() ?: return null
        val childList = runCatching {
            val fm = XposedHelpers.callMethod(comp, "getChildFragmentManager")
            XposedHelpers.callMethod(fm, "getFragments") as? List<*>
        }.getOrNull()
        childList?.firstOrNull { it != null && it.javaClass.name == SIMPLE_CAMERA_FRAG }?.let { return it }
        var c: Class<*>? = comp.javaClass
        while (c != null && c != Any::class.java) {
            for (fld in c.declaredFields) {
                if (Modifier.isStatic(fld.modifiers) || fld.type.isPrimitive) continue
                val v = runCatching { fld.isAccessible = true; fld.get(comp) }.getOrNull() ?: continue
                if (v.javaClass.name == SIMPLE_CAMERA_FRAG) return v
            }
            c = c.superclass
        }
        return null
    }

    private fun pauseCameraForVault(): (() -> Unit) {
        vaultOpenCount++
        val camFrag = findActiveSimpleCameraFragment()
        var pausedFragRef: WeakReference<Any>? = null
        if (camFrag != null) {
            val added = runCatching { XposedHelpers.callMethod(camFrag, "isAdded") as? Boolean }.getOrNull() == true
            val hasView = runCatching { XposedHelpers.callMethod(camFrag, "getView") != null }.getOrNull() == true
            if (added && hasView) {
                inSyntheticCameraToggle = true
                try {
                    XposedHelpers.callMethod(camFrag, "onPause")
                    pausedFragRef = WeakReference(camFrag)
                    XposedBridge.log("${Resolver.TAG}: [messenger] paused SimpleCameraFragment camera for Vault")
                } catch (t: Throwable) {
                    XposedBridge.log("${Resolver.TAG}: [messenger] pause SimpleCameraFragment failed: $t")
                } finally {
                    inSyntheticCameraToggle = false
                }
            }
        }
        return {
            vaultOpenCount = (vaultOpenCount - 1).coerceAtLeast(0)
            if (vaultOpenCount == 0) {
                val f = pausedFragRef?.get()
                val added = f != null && (runCatching { XposedHelpers.callMethod(f, "isAdded") as? Boolean }.getOrNull() == true)
                val resumed = f != null && (runCatching { XposedHelpers.callMethod(f, "isResumed") as? Boolean }.getOrNull() == true)
                val act = f?.let { runCatching { XposedHelpers.callMethod(it, "getActivity") as? Activity }.getOrNull() }
                if (f != null && added && resumed && act != null && !act.isFinishing && !act.isDestroyed) {
                    inSyntheticCameraToggle = true
                    try {
                        XposedHelpers.callMethod(f, "onResume")
                        XposedBridge.log("${Resolver.TAG}: [messenger] resumed SimpleCameraFragment camera after Vault")
                    } catch (t: Throwable) {
                        XposedBridge.log("${Resolver.TAG}: [messenger] resume SimpleCameraFragment failed: $t")
                    } finally {
                        inSyntheticCameraToggle = false
                    }
                }
            }
        }
    }

    fun saveLocalFileToGallery(ctx: Context, file: File, isVideo: Boolean) {
        downloadAndSave(ctx, (if (isVideo) "VIDEO::" else "") + file.absolutePath)
    }

    private fun addUploadButton(root: ViewGroup) {
        val ctx = root.context
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val btn = M3Ui.createIconButton(
            ctx = ctx,
            kind = M3Ui.IconKind.UPLOAD,
            containerColor = 0xCC1C1E26.toInt(),
            iconColor = Color.WHITE,
            sizeDp = 48,
            iconDp = 22,
            cornerRadiusDp = M3Ui.Shape.LARGE,
            elevationDp = 6,
            tagName = UPLOAD_BTN_TAG,
        ) {
            try {
                captureCurrentCaption()
                val act = findActivity(ctx)
                val intent = if (HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)) {
                    Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "*/*"
                        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                } else {
                    Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "image/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                }
                if (act != null) {
                    act.startActivityForResult(intent, REQ_PICK_INSTANT)
                } else {
                    Toast.makeText(ctx, Strings.noActivityContext(Strings.isVietnamese(ctx)), Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: Instant gallery launch failed: $t")
                Toast.makeText(ctx, Strings.failedOpenGallery(Strings.isVietnamese(ctx), t.message), Toast.LENGTH_SHORT).show()
            }
        }

        val lp = FrameLayout.LayoutParams(px(48), px(48), Gravity.BOTTOM or Gravity.START).apply {
            bottomMargin = px(136)
            marginStart = px(14)
        }
        root.addView(btn, lp)
    }

    private tailrec fun findActivity(ctx: Context?): Activity? = when (ctx) {
        is Activity -> ctx
        is ContextWrapper -> findActivity(ctx.baseContext)
        else -> null
    }

    private fun saveBitmap(ctx: Context, bmp: Bitmap) {
        Thread {
            try {
                val name = "Media_${System.currentTimeMillis()}.jpg"
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/GroupStickerFix")
                    }
                }
                val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MediaStore insert failed")
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
                } ?: throw IllegalStateException("Cannot open output stream")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(ctx, Strings.savedFile(Strings.isVietnamese(ctx), name), Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: Bitmap save failed: $t")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(ctx, Strings.saveFailed(Strings.isVietnamese(ctx), t.message), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun downloadAndSave(ctx: Context, rawSource: String) {
        Thread {
            try {
                val forceVideo = rawSource.startsWith("VIDEO::")
                val source = if (forceVideo) rawSource.removePrefix("VIDEO::") else rawSource
                val isVideo = forceVideo || source.substringBefore('?').contains(".mp4", ignoreCase = true)
                val ext = if (isVideo) "mp4" else "jpg"
                val mime = if (isVideo) "video/mp4" else "image/jpeg"
                val name = "Media_${System.currentTimeMillis()}.$ext"

                val input: InputStream = when {
                    source.startsWith("http://") || source.startsWith("https://") -> {
                        val conn = (URL(source).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 15000
                            readTimeout = 30000
                        }
                        conn.inputStream
                    }
                    source.startsWith("content://") -> ctx.contentResolver.openInputStream(Uri.parse(source))
                        ?: throw IllegalStateException("Cannot open $source")
                    else -> {
                        val path = if (source.startsWith("file://")) Uri.parse(source).path!! else source
                        File(path).inputStream()
                    }
                }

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

                val uri = ctx.contentResolver.insert(collection, values)
                    ?: throw IllegalStateException("MediaStore insert failed")

                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    input.use { it.copyTo(out) }
                } ?: throw IllegalStateException("Cannot open output stream")

                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(ctx, Strings.savedFile(Strings.isVietnamese(ctx), name), Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: Download failed: $t")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(ctx, Strings.downloadFailed(Strings.isVietnamese(ctx), t.message), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun resolveQuickSnapGateClass(cl: ClassLoader): Triple<Class<*>, Class<*>, Class<*>>? {
        val compCls = runCatching { XposedHelpers.findClass(COMPOSER_FRAG, cl) }.getOrNull() ?: return null
        val fbSessionCls = runCatching {
            Class.forName("com.facebook.auth.usersession.FbUserSession", false, cl)
        }.getOrNull() ?: return null
        val gateCls = compCls.declaredMethods.firstNotNullOfOrNull { m ->
            if (m.parameterTypes.isNotEmpty() || m.isSynthetic) return@firstNotNullOfOrNull null
            val rt = m.returnType
            if (rt.isPrimitive || rt.name.startsWith("java.") || rt.name.startsWith("android.")) return@firstNotNullOfOrNull null
            val hasStaticComposerCheck = rt.declaredMethods.any { gm ->
                !gm.isSynthetic &&
                    Modifier.isStatic(gm.modifiers) &&
                    gm.returnType == Boolean::class.javaPrimitiveType &&
                    gm.parameterTypes.contentEquals(arrayOf(compCls))
            }
            val hasSessionBool = rt.declaredMethods.count { gm ->
                !gm.isSynthetic &&
                    gm.returnType == Boolean::class.javaPrimitiveType &&
                    gm.parameterTypes.any { it == fbSessionCls }
            }
            if (hasStaticComposerCheck && hasSessionBool >= 3) rt else null
        } ?: return null
        return Triple(compCls, gateCls, fbSessionCls)
    }

    private fun installFiltersUnlock(lpparam: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        var hooked = 0
        val videoGateClassName = resolveQuickSnapGateClass(lpparam.classLoader)?.second?.name
        // Pure DexKit: hook only (FbUserSession)->boolean filter gate wrappers invoked by
        // MsgrInstantsFilterDetailsSheet or callers of the "selected_swipe_filter" model class.
        // Excludes Video Instant gates and audience dial gates. No global MobileConfigUnsafeContext hooks.
        try {
            val filterGates = Resolver.resolve(lpparam, modulePath, Resolver.ANY, "instants_filters_dexkit_v2") { bridge ->
                val videoGateDescriptors = bridge.findMethod {
                    matcher {
                        usingStrings("Failed to snapshot recording capture attribution")
                    }
                }.flatMap { it.invokes }.filter { inv ->
                    inv.returnTypeName == "boolean" &&
                        inv.paramTypeNames == listOf("com.facebook.auth.usersession.FbUserSession")
                }.mapTo(HashSet()) { it.descriptor }

                val dialDescriptors = bridge.findMethod {
                    matcher {
                        declaredClass(COMPOSER_FRAG)
                        invokeMethods {
                            add {
                                declaredClass("com.facebook.messaging.quicksnap.creation.composer.MsgrQuicksnapImmersiveDialPicker")
                            }
                        }
                    }
                }.flatMap { it.invokes }.filter { inv ->
                    inv.returnTypeName == "boolean" &&
                        inv.paramTypeNames == listOf("com.facebook.auth.usersession.FbUserSession")
                }.mapTo(HashSet()) { it.descriptor }

                val filterModelClass = bridge.findMethod {
                    matcher {
                        declaredClass(COMPOSER_FRAG)
                        usingStrings("selected_swipe_filter")
                    }
                }.firstNotNullOfOrNull { m ->
                    m.returnTypeName.takeIf { it != "void" && !it.startsWith("java.") }
                }

                val filterModelCallers = if (filterModelClass != null) {
                    bridge.findMethod {
                        matcher {
                            invokeMethods {
                                add { declaredClass(filterModelClass) }
                            }
                        }
                    }
                } else {
                    emptyList()
                }

                val onCreateMethods = bridge.findMethod {
                    matcher {
                        declaredClass(COMPOSER_FRAG)
                        name = "onCreate"
                    }
                }

                val detailsSheetMethods = bridge.findMethod {
                    matcher {
                        declaredClass("com.facebook.messaging.quicksnap.consumption.viewer.uicomponents.MsgrInstantsFilterDetailsSheet")
                    }
                }

                (onCreateMethods + detailsSheetMethods + filterModelCallers).flatMap { it.invokes }.filter { inv ->
                    inv.returnTypeName == "boolean" &&
                        inv.paramTypeNames == listOf("com.facebook.auth.usersession.FbUserSession") &&
                        inv.className != videoGateClassName &&
                        inv.descriptor !in videoGateDescriptors &&
                        inv.descriptor !in dialDescriptors
                }.distinctBy { it.descriptor }.ifEmpty { null }
            }
            if (!filterGates.isNullOrEmpty()) {
                val hook = object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_FILTERS)) {
                            param.result = true
                        }
                    }
                }
                for (m in filterGates) {
                    XposedBridge.hookMethod(m, hook)
                    hooked++
                }
                XposedBridge.log("${Resolver.TAG}: [messenger] unlocked Instant Filters (${filterGates.joinToString { "${it.declaringClass.name}.${it.name}" }})")
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: [messenger] Instant Filters resolve failed: $t")
        }

        if (hooked == 0) {
            PatchMonitor.reportFailure("Messenger Instant Filters", Prefs.MESSENGER_INSTANTS_FILTERS)
        }

        // Targeted filter MobileConfig flags (resolved via DexKit usingNumbers; no ThreadLocal, no Video Instant flags).
        val filterMcIds = listOf(
            "instants_filters_mc" to 0x101043a00033aa3L,
            "instants_filters_mc_591_composer" to 0x101043700023ab4L,
            "instants_filters_mc_591_sheet" to 0x101043700033ab5L,
            "instants_filters_mc_591_swipe" to 0x1010437000b3ab8L,
            "instants_filters_mc_591_dial" to 0x101043700233ab9L,
        )
        for ((cacheName, mcId) in filterMcIds) {
            if (unlockMobileConfigFlag(
                    lpparam = lpparam,
                    modulePath = modulePath,
                    cacheName = cacheName,
                    mcId = mcId,
                    label = "Messenger Instant Filters",
                    prefKey = Prefs.MESSENGER_INSTANTS_FILTERS,
                    optional = true,
                )
            ) {
                hooked++
            }
        }
    }

    private fun unlockMobileConfigFlag(
        lpparam: XC_LoadPackage.LoadPackageParam,
        modulePath: String,
        cacheName: String,
        mcId: Long,
        label: String,
        prefKey: String,
        optional: Boolean = false,
    ): Boolean {
        try {
            val mcMethods = Resolver.resolve(lpparam, modulePath, Resolver.ANY, cacheName) { bridge ->
                val callers = bridge.findMethod {
                    matcher {
                        usingNumbers(mcId)
                    }
                }
                callers.flatMap { it.invokes }.filter { inv ->
                    inv.className == "com.facebook.mobileconfig.factory.MobileConfigUnsafeContext" &&
                        inv.returnTypeName == "boolean" &&
                        inv.paramTypeNames.lastOrNull() == "long"
                }.distinctBy { it.descriptor }.ifEmpty { null }
            }
            if (mcMethods.isNullOrEmpty()) {
                if (!optional) {
                    XposedBridge.log("${Resolver.TAG}: [messenger] $label MC method not found")
                    PatchMonitor.reportFailure(label, prefKey)
                } else {
                    XposedBridge.log("${Resolver.TAG}: [messenger] $label legacy MC id skipped (covered structurally)")
                }
                return false
            }
            val hook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(prefKey)) return
                    if (param.args.lastOrNull() == mcId) {
                        param.result = true
                    }
                }
            }
            for (m in mcMethods) XposedBridge.hookMethod(m, hook)
            XposedBridge.log("${Resolver.TAG}: [messenger] unlocked $label (${mcMethods.joinToString { it.name }})")
            return true
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: [messenger] $label unlock failed: $t")
            if (!optional) PatchMonitor.reportFailure(label, prefKey)
            return false
        }
    }

    private fun installCaptureMismatchGuards(lpparam: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        val cl = lpparam.classLoader
        val rylCls = runCatching {
            val compCls = XposedHelpers.findClass(COMPOSER_FRAG, cl)
            val ringCls = Class.forName("com.facebook.messaging.quicksnap.creation.ui.ImmersiveCenterRing", false, cl)
            compCls.declaredMethods.firstNotNullOfOrNull { m ->
                if (m.parameterTypes.isNotEmpty() || m.isSynthetic) return@firstNotNullOfOrNull null
                val rt = m.returnType
                if (rt.isPrimitive || rt.name.startsWith("java.") || rt.name.startsWith("android.")) return@firstNotNullOfOrNull null
                val hasTouchBuilder = rt.declaredMethods.any { gm ->
                    !gm.isSynthetic &&
                        !Modifier.isStatic(gm.modifiers) &&
                        gm.parameterTypes.contentEquals(arrayOf(View::class.java, ringCls, Boolean::class.javaPrimitiveType)) &&
                        View.OnTouchListener::class.java.isAssignableFrom(gm.returnType)
                }
                if (hasTouchBuilder) rt else null
            }
        }.getOrNull()

        // 1. Block hold-to-record when a gallery PHOTO is queued
        if (rylCls != null) {
            try {
                Resolver.resolve(lpparam, modulePath, 1, "instants_hold_record_v2") { bridge ->
                    bridge.findMethod {
                        matcher {
                            declaredClass(rylCls.name)
                            paramTypes(listOf(rylCls.name))
                            returnType("void")
                            invokeMethods {
                                add {
                                    declaredClass(rylCls.name)
                                    paramTypes(listOf("java.lang.Integer"))
                                }
                            }
                        }
                    }.ifEmpty { null }
                }?.firstOrNull()?.let { holdMethod ->
                    XposedBridge.hookMethod(holdMethod, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                            val now = System.currentTimeMillis()
                            val src = pendingGalleryFile ?: return
                            if (now - pendingSince > PENDING_TTL_MS || !src.exists()) return
                            if (!pendingIsVideo) {
                                param.result = null
                                toastMain("Photo ready — tap Capture to send")
                            }
                        }
                    })
                    XposedBridge.log("${Resolver.TAG}: [messenger] hooked hold-to-record guard (${holdMethod.declaringClass.name}.${holdMethod.name})")
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: [messenger] hold-to-record guard failed: $t")
            }
        }

        // 2. Block tap-to-photo when a gallery VIDEO is queued (hook ImmersiveCenterRing's attached OnTouchListener)
        try {
            val ringClsName = "com.facebook.messaging.quicksnap.creation.ui.ImmersiveCenterRing"
            val hookedTouchClasses = java.util.Collections.synchronizedSet(HashSet<String>())
            XposedHelpers.findAndHookMethod(
                View::class.java,
                "setOnTouchListener",
                View.OnTouchListener::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val v = param.thisObject as? View ?: return
                        if (v.javaClass.name != ringClsName) return
                        val listener = param.args.getOrNull(0) as? View.OnTouchListener ?: return
                        val lCls = listener.javaClass
                        if (!hookedTouchClasses.add(lCls.name)) return
                        val onTouch = runCatching {
                            lCls.getDeclaredMethod("onTouch", View::class.java, MotionEvent::class.java)
                        }.getOrNull() ?: return
                        XposedBridge.hookMethod(onTouch, object : XC_MethodHook() {
                            override fun beforeHookedMethod(p: MethodHookParam) {
                                if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)) return
                                val now = System.currentTimeMillis()
                                val src = pendingGalleryFile ?: return
                                if (now - pendingSince > PENDING_TTL_MS || !src.exists()) return
                                val ev = p.args.getOrNull(1) as? MotionEvent ?: return
                                if (ev.actionMasked == MotionEvent.ACTION_UP) {
                                    val heldMs = ev.eventTime - ev.downTime
                                    if (pendingIsVideo && heldMs < 500L) {
                                        ev.action = MotionEvent.ACTION_CANCEL
                                        toastMain("Video ready — hold Capture to send")
                                    } else if (!pendingIsVideo && heldMs >= 500L) {
                                        ev.action = MotionEvent.ACTION_CANCEL
                                        toastMain("Photo ready — tap Capture to send")
                                    }
                                }
                            }
                        })
                        XposedBridge.log("${Resolver.TAG}: [messenger] hooked tap-to-photo guard (${lCls.name}.onTouch)")
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: [messenger] tap-to-photo guard failed: $t")
        }
    }

    private fun installVideoGateUnlock(lpparam: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        val cl = lpparam.classLoader
        // 0. Unlock fetch_quicksnap_video & video prefetch GraphQL/MC flags so uploaded video Instants stay playable
        unlockMobileConfigFlag(
            lpparam = lpparam,
            modulePath = modulePath,
            cacheName = "instants_video_fetch_mc",
            mcId = 0x2101049600043e43L,
            label = "Messenger Video Instant Fetch",
            prefKey = Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD,
            optional = true,
        )
        unlockMobileConfigFlag(
            lpparam = lpparam,
            modulePath = modulePath,
            cacheName = "instants_video_prefetch_mc",
            mcId = 0x101022700c3228fL,
            label = "Messenger Video Instant Prefetch",
            prefKey = Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD,
            optional = true,
        )
        unlockMobileConfigFlag(
            lpparam = lpparam,
            modulePath = modulePath,
            cacheName = "instants_video_caption_mc",
            mcId = 0x101059100114bf0L,
            label = "Messenger Video Instant Caption",
            prefKey = Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD,
            optional = true,
        )
        // Force fetch_quicksnap_video=true at GraphQL param-set level (bypasses 0x2101049600033e42L short-circuit)
        try {
            Resolver.resolve(lpparam, modulePath, Resolver.ANY, "instants_fetch_video_param") { bridge ->
                val callers = bridge.findMethod {
                    matcher {
                        usingStrings("fetch_quicksnap_video")
                    }
                }
                callers.flatMap { it.invokes }.filter { inv ->
                    inv.returnTypeName == "void" &&
                        inv.paramTypeNames == listOf(
                            "com.facebook.graphql.query.GraphQlQueryParamSet",
                            "java.lang.String",
                            "boolean",
                        )
                }.distinctBy { it.descriptor }.ifEmpty { null }
            }?.let { setters ->
                val paramHook = object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)) return
                        if (param.args.getOrNull(1) == "fetch_quicksnap_video") {
                            param.args[2] = true
                        }
                    }
                }
                for (m in setters) XposedBridge.hookMethod(m, paramHook)
                XposedBridge.log("${Resolver.TAG}: [messenger] hooked fetch_quicksnap_video GraphQL param (${setters.joinToString { "${it.declaringClass.name}.${it.name}" }})")
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: [messenger] fetch_quicksnap_video GraphQL param hook failed: $t")
        }
        val forceTrueHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)) return
                param.result = true
            }
        }
        val forceBoxedTrueHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)) return
                param.result = java.lang.Boolean.TRUE
            }
        }

        // 1. Unlock composer hold-to-record MobileConfig gate (invoked inside video recording start method) via DexKit
        try {
            val mcGates = Resolver.resolve(lpparam, modulePath, Resolver.ANY, "instants_video_mc_gate") { bridge ->
                val startRec = bridge.findMethod {
                    matcher {
                        usingStrings("Failed to snapshot recording capture attribution")
                    }
                }.singleOrNull() ?: return@resolve null
                startRec.invokes.filter { inv ->
                    inv.returnTypeName == "boolean" &&
                        inv.paramTypeNames == listOf("com.facebook.auth.usersession.FbUserSession") &&
                        (Modifier.isStatic(inv.modifiers) || !inv.className.startsWith("com.facebook."))
                }.distinctBy { it.descriptor }.ifEmpty { null }
            }
            if (!mcGates.isNullOrEmpty()) {
                for (m in mcGates) {
                    XposedBridge.hookMethod(m, forceTrueHook)
                }
                XposedBridge.log("${Resolver.TAG}: [messenger] unlocked composer video MC gate (${mcGates.joinToString { "${it.declaringClass.name}.${it.name}" }})")
            } else {
                XposedBridge.log("${Resolver.TAG}: [messenger] composer video MC gate not found")
                PatchMonitor.reportFailure("Messenger Video Instant Composer Gate", Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: [messenger] composer video MC gate unlock failed: $t")
            PatchMonitor.reportFailure("Messenger Video Instant Composer Gate", Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)
        }

        // 1b. Unlock archive GraphQL video query flag (FBQuicksnapArchiveByNodeIdQuery -> 1tb.A0D) via DexKit
        try {
            val archiveGates = Resolver.resolve(lpparam, modulePath, 1, "instants_archive_video_mc") { bridge ->
                val queryMethod = bridge.findMethod {
                    matcher {
                        usingStrings("FBQuicksnapArchiveByNodeIdQuery", "archiveId")
                    }
                }.firstOrNull() ?: return@resolve null
                queryMethod.invokes.filter { inv ->
                    inv.returnTypeName == "boolean" &&
                        inv.paramTypeNames == listOf("com.facebook.auth.usersession.FbUserSession") &&
                        (Modifier.isStatic(inv.modifiers) || !inv.className.startsWith("com.facebook."))
                }.distinctBy { it.descriptor }.take(1).ifEmpty { null }
            }
            if (!archiveGates.isNullOrEmpty()) {
                for (m in archiveGates) XposedBridge.hookMethod(m, forceTrueHook)
                XposedBridge.log("${Resolver.TAG}: [messenger] unlocked archive video gate (${archiveGates.joinToString { "${it.declaringClass.name}.${it.name}" }})")
            } else {
                XposedBridge.log("${Resolver.TAG}: [messenger] archive video gate not found")
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: [messenger] archive video gate unlock failed: $t")
        }

        // 2. Unlock QuickSnap video feature-gate helper structurally from MsgrQuicksnapComposerFragment
        try {
            val gateInfo = resolveQuickSnapGateClass(cl)
            if (gateInfo == null) {
                XposedBridge.log("${Resolver.TAG}: [messenger] video gate helper not found on $COMPOSER_FRAG")
                PatchMonitor.reportFailure("Messenger Video Instant Gate", Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)
                return
            }
            val (compCls, gateCls, fbSessionCls) = gateInfo

            var hooked = 0
            for (m in gateCls.declaredMethods) {
                if (m.isSynthetic) continue
                val p = m.parameterTypes
                if (m.returnType == Boolean::class.javaPrimitiveType) {
                    val match = (Modifier.isStatic(m.modifiers) && (p.contentEquals(arrayOf(gateCls)) || p.contentEquals(arrayOf(compCls)))) ||
                        (!Modifier.isStatic(m.modifiers) && (p.contentEquals(arrayOf(fbSessionCls)) || p.contentEquals(arrayOf(Context::class.java, fbSessionCls))))
                    if (match) {
                        XposedBridge.hookMethod(m, forceTrueHook)
                        hooked++
                    }
                } else if (m.returnType == java.lang.Boolean::class.java &&
                    !Modifier.isStatic(m.modifiers) &&
                    p.contentEquals(arrayOf(Context::class.java, fbSessionCls))
                ) {
                    XposedBridge.hookMethod(m, forceBoxedTrueHook)
                    hooked++
                }
            }
            XposedBridge.log("${Resolver.TAG}: [messenger] unlocked video Instant gate (${gateCls.name}, $hooked methods)")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: [messenger] video gate unlock failed: $t")
            PatchMonitor.reportFailure("Messenger Video Instant Gate", Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD)
        }
    }

    private fun hasMp4FtypHeader(file: File): Boolean = runCatching {
        val buf = ByteArray(12)
        file.inputStream().use { if (it.read(buf) < 8) return false }
        buf[4] == 'f'.code.toByte() && buf[5] == 't'.code.toByte() &&
            buf[6] == 'y'.code.toByte() && buf[7] == 'p'.code.toByte()
    }.getOrDefault(false)

    private fun getVideoDurationMs(videoFile: File): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(videoFile.absolutePath)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun extractVideoFirstFrameToJpeg(videoFile: File, targetJpg: File): File? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(videoFile.absolutePath)
            val frame = mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            targetJpg.outputStream().use { out ->
                frame.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            frame.recycle()
            targetJpg
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: extractVideoFirstFrameToJpeg failed: $t")
            null
        } finally {
            runCatching { mmr.release() }
        }
    }
}
