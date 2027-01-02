package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.AndroidAppHelper
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.concurrent.Executors

/**
 * Instagram Instants (QuickSnap) tweaks:
 * 1. Download Instants from the QuickSnap viewer (Prefs.INSTAGRAM_INSTANTS_DOWNLOAD)
 * 2. Upload Instant from Gallery in the QuickSnap camera (Prefs.INSTAGRAM_INSTANTS_UPLOAD)
 * 3. Persistent Instants Vault — auto-archives received Instants in viewer & background (Prefs.INSTAGRAM_INSTANTS_VAULT)
 *
 * Uses strictly unobfuscated Instagram/Android APIs and structural reflection (zero hardcoded obfuscated names).
 */
object InstagramInstants {
    const val TARGET = "com.instagram.android"

    private const val DL_BTN_TAG = "gsf_ig_instant_dl"
    private const val VAULT_VIEWER_BTN_TAG = "gsf_ig_instant_vault_viewer"
    private const val UPLOAD_BTN_TAG = "gsf_ig_instant_upload"
    private const val VAULT_CAMERA_BTN_TAG = "gsf_ig_instant_vault_camera"
    private const val REQ_PICK_IG_INSTANT = 0x4754

    private data class QuickSnapItem(
        val mediaId: String?,
        val url: String,
        val isVideo: Boolean,
        val sender: String,
        val ownerId: String?,
        val avatarUrl: String = "",
    )

    @Volatile private var appContext: Context? = null
    @Volatile private var currentUserId: String? = null
    @Volatile private var currentItem: QuickSnapItem? = null
    @Volatile private var pendingGalleryFile: File? = null
    @Volatile private var pendingIsVideo: Boolean = false
    @Volatile private var previewBitmap: Bitmap? = null
    @Volatile private var recentSwapFile: File? = null
    @Volatile private var recentSwapAtMs: Long = 0L
    @Volatile private var photoSwappedInShutter: Boolean = false
    @Volatile private var videoSwappedInCtor: Boolean = false
    @Volatile private var lastMismatchToastMs: Long = 0L
    @Volatile private var cameraPreviewHostRef: WeakReference<ViewGroup>? = null
    @Volatile private var currentActivityRef: WeakReference<Activity>? = null
    @Volatile private var activeViewerFragRef: WeakReference<Any>? = null
    @Volatile private var viewerActive: Boolean = false
    @Volatile private var coverLayoutClass: Class<*>? = null
    @Volatile private var coverPathField: Field? = null
    @Volatile private var vaultOpenCount: Int = 0
    @Volatile private var inSyntheticCameraToggle: Boolean = false
    @Volatile private var pausedCameraFragRef: WeakReference<Any>? = null
    @Volatile private var activeCameraFragRef: WeakReference<Any>? = null
    @Volatile private var cameraFragPausedByRealLifecycle: Boolean = false

    private val seenArchivedKeys = Collections.synchronizedSet(HashSet<String>())
    private val extractedItemCache = Collections.synchronizedMap(java.util.WeakHashMap<Any, QuickSnapItem>())
    private val inHookGuard = ThreadLocal<Boolean>()
    private val captureExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    // Cached structural reflection lookups (populated once lazily)
    @Volatile private var mediaClass: Class<*>? = null
    @Volatile private var userClass: Class<*>? = null
    @Volatile private var imageUrlClass: Class<*>? = null
    @Volatile private var directShareTargetClass: Class<*>? = null
    @Volatile private var mediaExtImageMethod: Method? = null
    @Volatile private var mediaExtResolved = false
    @Volatile private var shareTargetMethod: Method? = null
    @Volatile private var shareTargetResolved = false
    @Volatile private var quickSnapItemClass: Class<*>? = null
    private val quickSnapImageMethods = java.util.concurrent.ConcurrentHashMap<Class<*>, Method?>()
    private val noMethodSentinel: Method = Any::class.java.getDeclaredMethod("toString")
    private val hookedModelClasses = Collections.synchronizedSet(HashSet<Class<*>>())

    fun install(lpparam: XC_LoadPackage.LoadPackageParam, @Suppress("UNUSED_PARAMETER") modulePath: String) {
        val cl = lpparam.classLoader
        mediaClass = findClassOrNull("com.instagram.feed.media.Media", cl)
        userClass = findClassOrNull("com.instagram.user.model.User", cl)
        imageUrlClass = findClassOrNull("com.instagram.common.typedurl.ImageUrl", cl)
        directShareTargetClass = findClassOrNull("com.instagram.model.direct.DirectShareTarget", cl)

        hookViewerUi(cl)
        hookCameraUi(cl)
        hookActivityResult()
        hookConsumptionAndRepository(cl)
        hookCameraCapture(cl)

        XposedBridge.log("${Resolver.TAG}: InstagramInstants hooks installed")
    }

    // -------------------------------------------------------------------------
    // 1. Viewer UI (QuickSnapShapeLayout -> Download + Vault buttons)
    // -------------------------------------------------------------------------

    private fun isQuickSnapViewerFragment(frag: Any): Boolean {
        val clsName = frag.javaClass.name.lowercase()
        if (clsName.contains("quicksnap") || clsName.contains("quick_snap")) {
            return !(clsName.contains("camera") && !clsName.contains("unified"))
        }
        // 1. Check unobfuscated Bundle argument keys (e.g. quick_snap_viewer_media_id, quick_snap_archive, etc.)
        val args = runCatching { XposedHelpers.callMethod(frag, "getArguments") as? android.os.Bundle }.getOrNull()
        if (args != null) {
            val keys = runCatching { args.keySet() }.getOrNull()
            if (keys != null && keys.any { k ->
                    val lk = k.lowercase()
                    (lk.contains("quicksnap") || lk.contains("quick_snap")) &&
                        !(lk.contains("camera") && !lk.contains("unified") && !lk.contains("viewer"))
                }
            ) {
                return true
            }
        }
        // 2. Check declared field types referencing com.instagram.quicksnap.* (excluding camera-only fragments)
        var hasQsViewerField = false
        var hasQsCameraOnlyField = false
        for (f in frag.javaClass.declaredFields) {
            val tn = f.type.name.lowercase()
            if (tn.contains("quicksnap")) {
                if (tn.contains("camera") && !tn.contains("unified") && !tn.contains("consumption") && !tn.contains("viewer")) {
                    hasQsCameraOnlyField = true
                } else {
                    hasQsViewerField = true
                }
            }
        }
        if (hasQsViewerField) return true
        if (hasQsCameraOnlyField) return false
        // 3. Fallback: unobfuscated getModuleName() if present
        return isQuickSnapViewerModule(getFragmentModuleName(frag))
    }

    private fun isQuickSnapViewerModule(mod: String?): Boolean {
        if (mod.isNullOrBlank()) return false
        val low = mod.lowercase()
        val isQs = low.contains("quicksnap") || low.contains("quick_snap")
        if (!isQs) return false
        if (low.contains("camera") && !low.contains("unified")) return false
        return low.contains("viewer") || low.contains("consumption") || low.contains("unified") || low.contains("archive")
    }

    private fun isQuickSnapCameraFragment(frag: Any): Boolean {
        val clsName = frag.javaClass.name.lowercase()
        if (clsName.contains("quicksnap") || clsName.contains("quick_snap")) return true
        for (f in allInstanceFields(frag.javaClass)) {
            val tn = f.type.name
            if (tn == "com.instagram.quicksnap.camera.domain.QuickSnapCameraViewModel") return true
            val low = tn.lowercase()
            if (low.contains("quicksnap") && (low.contains("camera") || low.contains("unified") || low.contains("viewer"))) {
                return true
            }
        }
        val args = runCatching { XposedHelpers.callMethod(frag, "getArguments") as? android.os.Bundle }.getOrNull()
        val keys = args?.let { runCatching { it.keySet() }.getOrNull() }
        if (keys != null && keys.any { k ->
                val lk = k.lowercase()
                lk.contains("quicksnap") || lk.contains("quick_snap")
            }
        ) {
            return true
        }
        val mod = getFragmentModuleName(frag)?.lowercase().orEmpty()
        return mod.contains("quicksnap") || mod.contains("quick_snap")
    }

    private fun getFragmentModuleName(frag: Any): String? =
        runCatching { XposedHelpers.callMethod(frag, "getModuleName") as? String }.getOrNull()

    private fun hookViewerUi(cl: ClassLoader) {
        // Track currently resumed Activity
        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "onResume",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val act = param.thisObject as? Activity ?: return
                    appContext = act.applicationContext
                    currentActivityRef = WeakReference(act)
                }
            },
        )

        // Anchor Viewer Download & Vault buttons strictly to QuickSnap viewer Fragments
        val fragClass = findClassOrNull("androidx.fragment.app.Fragment", cl)
        if (fragClass != null) {
            XposedHelpers.findAndHookMethod(
                fragClass,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (inSyntheticCameraToggle) return
                        val frag = param.thisObject ?: return
                        if (vaultOpenCount > 0 && pausedCameraFragRef?.get() === frag) {
                            mainHandler.post {
                                if (vaultOpenCount <= 0 || pausedCameraFragRef?.get() !== frag) return@post
                                val act = runCatching { XposedHelpers.callMethod(frag, "getActivity") as? Activity }.getOrNull()
                                    ?: currentActivityRef?.get() ?: return@post
                                val coverView = cameraPreviewHostRef?.get()?.takeIf { it.isAttachedToWindow } ?: return@post
                                cameraFragPausedByRealLifecycle = false
                                inSyntheticCameraToggle = true
                                try {
                                    val actLifecycle = runCatching { XposedHelpers.callMethod(act, "getLifecycle") }.getOrNull()
                                    val regs = collectCameraLifecycleRegistries(frag, coverView, actLifecycle)
                                    for (reg in regs) {
                                        val ord = getLifecycleStateOrdinal(reg)
                                        if (ord >= 4 || ord < 0) dispatchLifecycleEvents(reg, "ON_PAUSE", "ON_STOP")
                                        else if (ord == 3) dispatchLifecycleEvents(reg, "ON_STOP")
                                    }
                                    runCatching { XposedHelpers.callMethod(frag, "onPause") }
                                    XposedBridge.log("${Resolver.TAG}: [ig] re-paused QuickSnap camera while Vault is open")
                                } finally {
                                    inSyntheticCameraToggle = false
                                }
                            }
                            return
                        }
                        if (isQuickSnapCameraFragment(frag)) {
                            activeCameraFragRef = WeakReference(frag)
                            cameraFragPausedByRealLifecycle = false
                        }
                        if (!isQuickSnapViewerFragment(frag)) return
                        viewerActive = true
                        activeViewerFragRef = WeakReference(frag)
                        XposedBridge.log("${Resolver.TAG}: IG QuickSnap viewer fragment resumed: ${frag.javaClass.name}")
                        hookViewerFragmentModels(frag, cl)
                        val act = runCatching { XposedHelpers.callMethod(frag, "getActivity") as? Activity }.getOrNull()
                            ?: currentActivityRef?.get() ?: return
                        appContext = act.applicationContext
                        currentActivityRef = WeakReference(act)
                        val decor = act.window?.decorView as? ViewGroup
                        if (!isCameraActiveIn(decor)) {
                            showViewerButtonsOnCurrentActivity()
                        }
                    }
                },
            )

            val hideHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (inSyntheticCameraToggle) return
                    val frag = param.thisObject ?: return
                    if (activeCameraFragRef?.get() === frag) {
                        activeCameraFragRef = null
                    }
                    if (pausedCameraFragRef?.get() === frag) {
                        cameraFragPausedByRealLifecycle = true
                    }
                    // Only hide if THIS exact fragment is the currently active viewer (never let a previous
                    // fragment's delayed onDestroyView wipe out a newly resumed viewer's buttons!)
                    if (activeViewerFragRef?.get() !== frag) return
                    viewerActive = false
                    activeViewerFragRef = null
                    currentItem = null
                    hideViewerButtonsOnCurrentActivity()
                }
            }
            XposedHelpers.findAndHookMethod(fragClass, "onPause", hideHook)
            XposedHelpers.findAndHookMethod(fragClass, "onDestroyView", hideHook)
        }
    }

    private fun showViewerButtonsOnCurrentActivity() {
        mainHandler.post {
            if (!viewerActive) return@post
            val act = currentActivityRef?.get() ?: return@post
            if (act.isFinishing || act.isDestroyed) return@post
            val decor = act.window?.decorView as? ViewGroup ?: return@post
            if (isCameraActiveIn(decor)) {
                removeTag(decor, DL_BTN_TAG)
                removeTag(decor, VAULT_VIEWER_BTN_TAG)
                return@post
            }
            attachViewerButtons(decor, act)
        }
    }

    private fun hideViewerButtonsOnCurrentActivity() {
        mainHandler.post {
            val act = currentActivityRef?.get() ?: return@post
            val decor = act.window?.decorView as? ViewGroup ?: return@post
            removeTag(decor, DL_BTN_TAG)
            removeTag(decor, VAULT_VIEWER_BTN_TAG)
        }
    }

    private fun attachViewerButtons(decor: ViewGroup, act: Activity) {
        if (isCameraActiveIn(decor)) {
            removeTag(decor, DL_BTN_TAG)
            removeTag(decor, VAULT_VIEWER_BTN_TAG)
            return
        }
        removeTag(decor, UPLOAD_BTN_TAG)
        removeTag(decor, VAULT_CAMERA_BTN_TAG)
        val ctx = decor.context
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val dlEnabled = HookPrefs.enabled(Prefs.INSTAGRAM_INSTANTS_DOWNLOAD)
        val vaultEnabled = HookPrefs.enabled(Prefs.INSTAGRAM_INSTANTS_VAULT)

        if (dlEnabled) {
            if (decor.findViewWithTag<View>(DL_BTN_TAG) == null) {
                val btn = makeCircleButton(ctx, DL_BTN_TAG, M3Ui.IconKind.DOWNLOAD) {
                    val item = currentItem
                    if (item == null || item.url.isBlank()) {
                        Toast.makeText(ctx, Strings.noInstantMediaYet(Strings.isVietnamese(ctx)), Toast.LENGTH_SHORT).show()
                        return@makeCircleButton
                    }
                    Toast.makeText(ctx, Strings.downloadingInstant(Strings.isVietnamese(ctx)), Toast.LENGTH_SHORT).show()
                    InstantsVault.saveToGallery(ctx.applicationContext, item.url, item.isVideo)
                }
                val lp = FrameLayout.LayoutParams(px(48), px(48), Gravity.BOTTOM or Gravity.START).apply {
                    bottomMargin = px(136)
                    marginStart = px(14)
                }
                decor.addView(btn, lp)
            }
        } else {
            removeTag(decor, DL_BTN_TAG)
        }

        if (vaultEnabled) {
            if (decor.findViewWithTag<View>(VAULT_VIEWER_BTN_TAG) == null) {
                val btn = makeCircleButton(ctx, VAULT_VIEWER_BTN_TAG, M3Ui.IconKind.PHOTO_LIBRARY) {
                    InstantsVaultDialog.show(act, pauseCamera = { pauseCameraForVault(act) })
                }
                val lp = FrameLayout.LayoutParams(px(48), px(48), Gravity.BOTTOM or Gravity.START).apply {
                    bottomMargin = px(if (dlEnabled) 194 else 136)
                    marginStart = px(14)
                }
                decor.addView(btn, lp)
            }
        } else {
            removeTag(decor, VAULT_VIEWER_BTN_TAG)
        }
    }

    // -------------------------------------------------------------------------
    // 2. Camera UI (QuickSnapCoverFrameLayout -> Gallery + Vault + Preview)
    // -------------------------------------------------------------------------

    private fun hookCameraUi(cl: ClassLoader) {
        val coverLayout = findClassOrNull("com.instagram.quicksnap.camera.ui.QuickSnapCoverFrameLayout", cl)
        if (coverLayout == null) {
            XposedBridge.log("${Resolver.TAG}: QuickSnapCoverFrameLayout not found")
            PatchMonitor.reportFailure("IG QuickSnap Camera UI", Prefs.INSTAGRAM_INSTANTS_UPLOAD)
            return
        }
        coverLayoutClass = coverLayout
        coverPathField = coverLayout.declaredFields.firstOrNull {
            !Modifier.isStatic(it.modifiers) && it.type == Path::class.java
        }?.apply { isAccessible = true }

        // Draw the gallery preview directly inside QuickSnapCoverFrameLayout's squircle clip Path
        // so it bypasses Jetpack Compose AndroidView layout quirks and always renders on top.
        XposedHelpers.findAndHookMethod(
            coverLayout,
            "dispatchDraw",
            Canvas::class.java,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val bmp = previewBitmap ?: return
                    if (bmp.isRecycled) return
                    val v = param.thisObject as? ViewGroup ?: return
                    val canvas = param.args[0] as? Canvas ?: return
                    val size = (runCatching { XposedHelpers.callMethod(v, "getPreviewSizePx") as? Int }.getOrNull() ?: 0)
                        .takeIf { it > 0 } ?: minOf(v.width, v.height)
                    if (size <= 0) return
                    val left = runCatching { XposedHelpers.callMethod(v, "getHorizontalMarginPx") as? Float }.getOrNull()
                        ?: ((v.width - size) / 2f)
                    val top = runCatching { XposedHelpers.callMethod(v, "getVerticalCropOffsetPx") as? Float }.getOrNull()
                        ?: ((v.height - size) / 2f)
                    val path = runCatching { coverPathField?.get(v) as? Path }.getOrNull()

                    val save = canvas.save()
                    if (path != null && !path.isEmpty) {
                        canvas.clipPath(path)
                    }
                    canvas.drawBitmap(bmp, null, RectF(left, top, left + size, top + size), null)
                    canvas.restoreToCount(save)
                }
            },
        )

        XposedHelpers.findAndHookMethod(
            View::class.java,
            "onAttachedToWindow",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val v = param.thisObject as? ViewGroup ?: return
                    if (!coverLayout.isInstance(v)) return
                    appContext = v.context.applicationContext
                    cameraPreviewHostRef = WeakReference(v)
                    val act = findActivity(v.context) ?: return
                    val decor = act.window?.decorView as? ViewGroup ?: return
                    removeTag(decor, DL_BTN_TAG)
                    removeTag(decor, VAULT_VIEWER_BTN_TAG)
                    val curDecor = currentActivityRef?.get()?.window?.decorView as? ViewGroup
                    if (curDecor != null && curDecor !== decor) {
                        removeTag(curDecor, DL_BTN_TAG)
                        removeTag(curDecor, VAULT_VIEWER_BTN_TAG)
                    }
                    decor.post {
                        if (!v.isAttachedToWindow && !isCameraActiveIn(decor)) return@post
                        removeTag(decor, DL_BTN_TAG)
                        removeTag(decor, VAULT_VIEWER_BTN_TAG)
                        attachCameraButtons(decor, act)
                        pendingGalleryFile?.takeIf { it.exists() }?.let { showCameraPreview(it) }
                    }
                }
            },
        )

        XposedHelpers.findAndHookMethod(
            View::class.java,
            "onDetachedFromWindow",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val v = param.thisObject as? ViewGroup ?: return
                    if (!coverLayout.isInstance(v)) return
                    if (cameraPreviewHostRef?.get() === v) {
                        cameraPreviewHostRef = null
                    }
                    val act = findActivity(v.context) ?: return
                    val decor = act.window?.decorView as? ViewGroup ?: return
                    decor.post {
                        if (!isCameraActiveIn(decor)) {
                            removeTag(decor, UPLOAD_BTN_TAG)
                            removeTag(decor, VAULT_CAMERA_BTN_TAG)
                            if (viewerActive) {
                                attachViewerButtons(decor, act)
                            }
                        }
                    }
                }
            },
        )
    }

    private fun attachCameraButtons(decor: ViewGroup, act: Activity) {
        removeTag(decor, DL_BTN_TAG)
        removeTag(decor, VAULT_VIEWER_BTN_TAG)
        val ctx = decor.context
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val uploadEnabled = HookPrefs.enabled(Prefs.INSTAGRAM_INSTANTS_UPLOAD)
        val vaultEnabled = HookPrefs.enabled(Prefs.INSTAGRAM_INSTANTS_VAULT)

        if (uploadEnabled) {
            if (decor.findViewWithTag<View>(UPLOAD_BTN_TAG) == null) {
                val btn = makeCircleButton(ctx, UPLOAD_BTN_TAG, M3Ui.IconKind.UPLOAD) {
                    try {
                        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                            type = "*/*"
                            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                            addCategory(Intent.CATEGORY_OPENABLE)
                        }
                        act.startActivityForResult(intent, REQ_PICK_IG_INSTANT)
                    } catch (t: Throwable) {
                        XposedBridge.log("${Resolver.TAG}: IG Instant gallery launch failed: $t")
                        Toast.makeText(ctx, Strings.failedOpenGallery(Strings.isVietnamese(ctx), t.message), Toast.LENGTH_SHORT).show()
                    }
                }
                val lp = FrameLayout.LayoutParams(px(48), px(48), Gravity.BOTTOM or Gravity.START).apply {
                    bottomMargin = px(136)
                    marginStart = px(14)
                }
                decor.addView(btn, lp)
            }
        } else {
            removeTag(decor, UPLOAD_BTN_TAG)
        }

        if (vaultEnabled) {
            if (decor.findViewWithTag<View>(VAULT_CAMERA_BTN_TAG) == null) {
                val btn = makeCircleButton(ctx, VAULT_CAMERA_BTN_TAG, M3Ui.IconKind.PHOTO_LIBRARY) {
                    InstantsVaultDialog.show(act, pauseCamera = { pauseCameraForVault(act) })
                }
                val lp = FrameLayout.LayoutParams(px(48), px(48), Gravity.BOTTOM or Gravity.START).apply {
                    bottomMargin = px(if (uploadEnabled) 194 else 136)
                    marginStart = px(14)
                }
                decor.addView(btn, lp)
            }
        } else {
            removeTag(decor, VAULT_CAMERA_BTN_TAG)
        }
    }

    private fun hookActivityResult() {
        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "onActivityResult",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Intent::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val reqCode = param.args[0] as? Int ?: return
                    if (reqCode == InstantsVault.REQ_RESTORE_VAULT_ZIP) {
                        val resultCode = param.args[1] as? Int ?: return
                        val data = param.args[2] as? Intent
                        param.result = null
                        if (resultCode == Activity.RESULT_OK) {
                            val uri = data?.data
                            val act = param.thisObject as? Activity
                            if (uri != null && act != null) {
                                InstantsVaultDialog.handleRestoreZipResult(act, uri)
                            }
                        }
                        return
                    }
                    if (reqCode != REQ_PICK_IG_INSTANT) return
                    val resultCode = param.args[1] as? Int ?: return
                    val data = param.args[2] as? Intent
                    val act = param.thisObject as? Activity ?: return

                    if (resultCode == Activity.RESULT_OK && data?.data != null) {
                        val uri = data.data!!
                        try {
                            val mime = act.contentResolver.getType(uri).orEmpty()
                            val isVid = mime.startsWith("video/", ignoreCase = true)
                            val dest = File(act.cacheDir, if (isVid) "gsf_ig_instant_pick.mp4" else "gsf_ig_instant_pick.jpg")
                            act.contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            }
                            if (dest.exists() && dest.length() > 0L) {
                                val detectedVideo = isVid || hasMp4FtypHeader(dest)
                                XposedBridge.log("${Resolver.TAG}: picked IG gallery media: isVideo=$detectedVideo mime=$mime size=${dest.length()}")
                                val queuePhoto: (File) -> Unit = { file ->
                                    pendingGalleryFile = file
                                    pendingIsVideo = false
                                    photoSwappedInShutter = false
                                    videoSwappedInCtor = false
                                    showCameraPreview(file, false)
                                    Toast.makeText(act, Strings.igInstantPhotoReady(Strings.isVietnamese(act)), Toast.LENGTH_SHORT).show()
                                }
                                val queueVideo: (File) -> Unit = { file ->
                                    VideoCropDialog.show(act, file) { croppedFile ->
                                        pendingGalleryFile = croppedFile
                                        pendingIsVideo = true
                                        photoSwappedInShutter = false
                                        videoSwappedInCtor = false
                                        showCameraPreview(croppedFile, true)
                                        Toast.makeText(act, Strings.igInstantVideoReady(Strings.isVietnamese(act)), Toast.LENGTH_SHORT).show()
                                    }
                                }
                                val liveMp4 = File(act.cacheDir, "gsf_ig_instant_live.mp4")
                                when {
                                    detectedVideo -> queueVideo(dest)
                                    LivePhotoHelper.extractEmbeddedMp4(dest, liveMp4) ->
                                        LivePhotoHelper.askPhotoOrVideo(
                                            act,
                                            onPhoto = { queuePhoto(dest) },
                                            onVideo = { queueVideo(liveMp4) },
                                        )
                                    else -> queuePhoto(dest)
                                }
                            }
                        } catch (t: Throwable) {
                            XposedBridge.log("${Resolver.TAG}: IG gallery copy failed: $t")
                            Toast.makeText(act, Strings.failedLoadMedia(Strings.isVietnamese(act), t.message), Toast.LENGTH_SHORT).show()
                        }
                    }
                    param.result = null
                }
            },
        )
    }

    private fun showCameraPreview(file: File, isVideo: Boolean = pendingIsVideo) {
        val bmp = if (isVideo) {
            extractVideoFirstFrame(file, 1080, 1080)
        } else {
            decodeCroppedBitmap(file, 1080, 1080)
        } ?: return
        previewBitmap = bmp
        mainHandler.post {
            val host = cameraPreviewHostRef?.get() ?: return@post
            setSurfaceViewsVisible(host, false)
            host.invalidate()
        }
    }

    private fun findQuickSnapCameraFragment(act: Activity, coverView: View): Any? {
        val cl = act.javaClass.classLoader
        runCatching {
            val fmCls = Class.forName("androidx.fragment.app.FragmentManager", false, cl)
            XposedHelpers.callStaticMethod(fmCls, "findFragment", coverView)
        }.getOrNull()?.let { return it }

        val rootFm = runCatching { XposedHelpers.callMethod(act, "getSupportFragmentManager") }.getOrNull() ?: return null
        val ancestors = HashSet<View>()
        var cur: View? = coverView
        while (cur != null) {
            ancestors.add(cur)
            cur = cur.parent as? View
        }

        var best: Any? = null
        var bestDepth = -1
        fun walk(fm: Any?, depth: Int) {
            val frags = runCatching { XposedHelpers.callMethod(fm, "getFragments") as? List<*> }.getOrNull() ?: return
            for (f in frags) {
                if (f == null) continue
                val resumed = runCatching { XposedHelpers.callMethod(f, "isResumed") as? Boolean }.getOrNull() == true
                val fv = runCatching { XposedHelpers.callMethod(f, "getView") as? View }.getOrNull()
                if (resumed && fv != null && fv in ancestors && depth >= bestDepth) {
                    best = f
                    bestDepth = depth
                }
                val childFm = runCatching { XposedHelpers.callMethod(f, "getChildFragmentManager") }.getOrNull()
                if (childFm != null) walk(childFm, depth + 1)
            }
        }
        walk(rootFm, 0)
        return best
    }

    private fun findHandleLifecycleEventMethod(reg: Any): Method? {
        var fallback: Method? = null
        var c: Class<*>? = reg.javaClass
        while (c != null && c != Any::class.java) {
            for (m in c.declaredMethods) {
                if (Modifier.isStatic(m.modifiers) || m.isSynthetic) continue
                if (m.returnType != Void.TYPE || m.parameterTypes.size != 1) continue
                val p0 = m.parameterTypes[0]
                if (!p0.isEnum) continue
                if (m.name == "handleLifecycleEvent") {
                    m.isAccessible = true
                    return m
                }
                val constants = p0.enumConstants
                if (constants != null && constants.size == 7) {
                    val hasPauseOrStop = constants.any {
                        val n = (it as? Enum<*>)?.name
                        n == "ON_PAUSE" || n == "ON_STOP"
                    }
                    if (hasPauseOrStop) {
                        m.isAccessible = true
                        return m
                    }
                    if (fallback == null) {
                        m.isAccessible = true
                        fallback = m
                    }
                }
            }
            c = c.superclass
        }
        return fallback
    }

    private fun getLifecycleStateOrdinal(reg: Any): Int {
        runCatching { XposedHelpers.callMethod(reg, "getCurrentState") }.getOrNull()?.let { st ->
            (st as? Enum<*>)?.ordinal?.let { return it }
        }
        var c: Class<*>? = reg.javaClass
        while (c != null && c != Any::class.java) {
            for (m in c.declaredMethods) {
                if (Modifier.isStatic(m.modifiers) || m.isSynthetic || m.parameterTypes.isNotEmpty()) continue
                val rt = m.returnType
                if (rt.isEnum && rt.enumConstants?.size == 5) {
                    val v = runCatching { m.isAccessible = true; m.invoke(reg) }.getOrNull()
                    (v as? Enum<*>)?.ordinal?.let { return it }
                }
            }
            c = c.superclass
        }
        c = reg.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                val ft = f.type
                if (ft.isEnum && ft.enumConstants?.size == 5) {
                    val v = runCatching { f.isAccessible = true; f.get(reg) }.getOrNull()
                    (v as? Enum<*>)?.ordinal?.let { return it }
                }
            }
            c = c.superclass
        }
        return -1
    }

    private fun collectCameraLifecycleRegistries(camFrag: Any?, coverView: View, actLifecycle: Any?): List<Any> {
        val out = ArrayList<Any>()
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        fun addIfRegistry(lc: Any?) {
            if (lc == null || lc === actLifecycle || seen.containsKey(lc)) return
            if (findHandleLifecycleEventMethod(lc) != null) {
                seen[lc] = true
                out.add(lc)
            }
        }
        if (camFrag != null) {
            val viewOwner = runCatching { XposedHelpers.callMethod(camFrag, "getViewLifecycleOwner") }.getOrNull()
                ?: runCatching { XposedHelpers.getObjectField(camFrag, "mViewLifecycleOwner") }.getOrNull()
            if (viewOwner != null) {
                val viewLc = runCatching { XposedHelpers.callMethod(viewOwner, "getLifecycle") }.getOrNull()
                if (viewLc != null) {
                    addIfRegistry(viewLc)
                } else {
                    for (f in allInstanceFields(viewOwner.javaClass)) {
                        val v = runCatching { f.isAccessible = true; f.get(viewOwner) }.getOrNull() ?: continue
                        addIfRegistry(v)
                    }
                }
            }
            val fragLc = runCatching { XposedHelpers.callMethod(camFrag, "getLifecycle") }.getOrNull()
                ?: runCatching { XposedHelpers.getObjectField(camFrag, "mLifecycleRegistry") }.getOrNull()
            addIfRegistry(fragLc)
        }
        runCatching {
            val vtlo = Class.forName("androidx.lifecycle.ViewTreeLifecycleOwner", false, coverView.javaClass.classLoader)
            val owner = XposedHelpers.callStaticMethod(vtlo, "get", coverView)
            if (owner != null) {
                addIfRegistry(XposedHelpers.callMethod(owner, "getLifecycle"))
            }
        }
        return out
    }

    private fun dispatchLifecycleEvents(lifecycle: Any?, vararg eventNames: String): Boolean {
        if (lifecycle == null) return false
        return runCatching {
            val method = findHandleLifecycleEventMethod(lifecycle) ?: return false
            val constants = method.parameterTypes[0].enumConstants ?: return false
            val defaultOrdinals = mapOf(
                "ON_CREATE" to 0,
                "ON_START" to 1,
                "ON_RESUME" to 2,
                "ON_PAUSE" to 3,
                "ON_STOP" to 4,
                "ON_DESTROY" to 5,
                "ON_ANY" to 6,
            )
            for (name in eventNames) {
                val ev = constants.firstOrNull { (it as? Enum<*>)?.name == name }
                    ?: defaultOrdinals[name]?.let { constants.getOrNull(it) }
                    ?: return false
                method.invoke(lifecycle, ev)
            }
            true
        }.getOrDefault(false)
    }

    private fun pauseCameraForVault(act: Activity): (() -> Unit) {
        vaultOpenCount++
        val coverView = cameraPreviewHostRef?.get()?.takeIf { it.isAttachedToWindow }
        if (coverView == null) {
            return { vaultOpenCount = (vaultOpenCount - 1).coerceAtLeast(0) }
        }
        val camFrag = activeCameraFragRef?.get()
            ?: activeViewerFragRef?.get()
            ?: findQuickSnapCameraFragment(act, coverView)
        val actLifecycle = runCatching { XposedHelpers.callMethod(act, "getLifecycle") }.getOrNull()
        val registries = collectCameraLifecycleRegistries(camFrag, coverView, actLifecycle)
        val pausedRegistries = ArrayList<Any>()
        cameraFragPausedByRealLifecycle = false
        pausedCameraFragRef = camFrag?.let(::WeakReference)
        inSyntheticCameraToggle = true
        try {
            for (reg in registries) {
                val ord = getLifecycleStateOrdinal(reg)
                if (ord >= 4 || ord < 0) {
                    if (dispatchLifecycleEvents(reg, "ON_PAUSE", "ON_STOP")) pausedRegistries.add(reg)
                } else if (ord == 3) {
                    if (dispatchLifecycleEvents(reg, "ON_STOP")) pausedRegistries.add(reg)
                }
            }
            if (camFrag != null) {
                runCatching { XposedHelpers.callMethod(camFrag, "onPause") }
            }
            XposedBridge.log("${Resolver.TAG}: [ig] paused QuickSnap camera (${camFrag?.javaClass?.name}, registries=${pausedRegistries.size}) for Vault")
        } finally {
            inSyntheticCameraToggle = false
        }
        return {
            vaultOpenCount = (vaultOpenCount - 1).coerceAtLeast(0)
            if (vaultOpenCount == 0) {
                val wasRealPaused = cameraFragPausedByRealLifecycle
                pausedCameraFragRef = null
                val f = camFrag
                val hostAct = f?.let { runCatching { XposedHelpers.callMethod(it, "getActivity") as? Activity }.getOrNull() } ?: act
                val actAlive = !hostAct.isFinishing && !hostAct.isDestroyed
                val addedOk = f == null || (runCatching { XposedHelpers.callMethod(f, "isAdded") as? Boolean }.getOrNull() != false)
                val resumedOk = f == null || (runCatching { XposedHelpers.callMethod(f, "isResumed") as? Boolean }.getOrNull() != false)
                val viewStillAttached = cameraPreviewHostRef?.get()?.isAttachedToWindow != false
                if (actAlive && !wasRealPaused && addedOk && resumedOk && viewStillAttached) {
                    inSyntheticCameraToggle = true
                    try {
                        if (f != null) {
                            runCatching { XposedHelpers.callMethod(f, "onResume") }
                        }
                        for (reg in pausedRegistries.asReversed()) {
                            val ord = getLifecycleStateOrdinal(reg)
                            if (ord == 2 || ord < 0) {
                                dispatchLifecycleEvents(reg, "ON_START", "ON_RESUME")
                            } else if (ord == 3) {
                                dispatchLifecycleEvents(reg, "ON_RESUME")
                            }
                        }
                        XposedBridge.log("${Resolver.TAG}: [ig] resumed QuickSnap camera (${f?.javaClass?.name}, registries=${pausedRegistries.size}) after Vault")
                    } finally {
                        inSyntheticCameraToggle = false
                    }
                }
            }
        }
    }

    private fun clearCameraPreview() {
        previewBitmap = null
        mainHandler.post {
            val host = cameraPreviewHostRef?.get() ?: return@post
            setSurfaceViewsVisible(host, true)
            host.invalidate()
        }
    }

    private fun setSurfaceViewsVisible(root: View, visible: Boolean) {
        if (root is SurfaceView) {
            root.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            return
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                setSurfaceViewsVisible(root.getChildAt(i), visible)
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. Camera Capture Swap (QuickSnapStillRenderer + QuickSnapCameraViewModel)
    // -------------------------------------------------------------------------

    private fun hookCameraCapture(cl: ClassLoader) {
        val filterModelClass = findClassOrNull(
            "com.facebook.cameracore.litecamera.mediapipeline.iglu.filter.model.FilterModel",
            cl,
        )

        // Hook QuickSnapCameraShutterButtonComponent$processCapturedFrame$1$job$1$1 BEFORE
        // Instagram's caption/timestamp composer burns the caption onto the photo Bitmap in-place.
        val shutterJobClass = findClassOrNull(
            "com.instagram.quicksnap.camera.ui.QuickSnapCameraShutterButtonComponent\$processCapturedFrame\$1\$job\$1\$1",
            cl,
        )
        if (shutterJobClass != null) {
            var hooked = 0
            for (ctor in shutterJobClass.declaredConstructors) {
                val p = ctor.parameterTypes
                val bmpIdx = p.indexOfFirst { it == Bitmap::class.java }
                if (bmpIdx >= 0) {
                    XposedBridge.hookMethod(
                        ctor,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (!HookPrefs.enabled(Prefs.INSTAGRAM_INSTANTS_UPLOAD)) return
                                if (pendingIsVideo && pendingGalleryFile != null) return
                                val file = pendingGalleryFile ?: return
                                if (!file.exists()) {
                                    pendingGalleryFile = null
                                    return
                                }
                                val orig = param.args.getOrNull(bmpIdx) as? Bitmap ?: return
                                val targetW = orig.width.coerceAtLeast(1080)
                                val targetH = orig.height.coerceAtLeast(1080)
                                val replacement = decodeCroppedBitmap(file, targetW, targetH) ?: return
                                param.args[bmpIdx] = replacement
                                photoSwappedInShutter = true
                                recentSwapFile = file
                                recentSwapAtMs = System.currentTimeMillis()
                                pendingGalleryFile = null
                                clearCameraPreview()
                                XposedBridge.log("${Resolver.TAG}: swapped IG Instant photo pre-caption in ShutterButton (${targetW}x$targetH)")
                            }
                        },
                    )
                    hooked++
                }
            }
            runCatching {
                XposedHelpers.findAndHookMethod(
                    shutterJobClass,
                    "invokeSuspend",
                    Any::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!HookPrefs.enabled(Prefs.INSTAGRAM_INSTANTS_UPLOAD)) return
                            if (pendingIsVideo && pendingGalleryFile != null) {
                                param.result = Unit
                                showMismatchToast("Video ready — hold shutter to send!")
                                XposedBridge.log("${Resolver.TAG}: blocked photo capture in ShutterButton while video is queued")
                            }
                        }
                    },
                )
            }
            XposedBridge.log("${Resolver.TAG}: hooked $hooked ShutterButton pre-caption constructor(s)")
            if (hooked == 0) PatchMonitor.reportFailure("IG QuickSnap Caption Hook", Prefs.INSTAGRAM_INSTANTS_UPLOAD)
        } else {
            PatchMonitor.reportFailure("IG QuickSnap Caption Hook", Prefs.INSTAGRAM_INSTANTS_UPLOAD)
        }

        // Hook QuickSnapStillRenderer: structural match on (Bitmap, FilterModel, ...)
        val rendererClass = findClassOrNull("com.instagram.quicksnap.camera.hq.QuickSnapStillRenderer", cl)
        if (rendererClass != null) {
            var hooked = 0
            for (m in rendererClass.declaredMethods) {
                if (m.isSynthetic || Modifier.isAbstract(m.modifiers)) continue
                val p = m.parameterTypes
                val bmpIdx = p.indexOfFirst { it == Bitmap::class.java }
                val hasFilter = filterModelClass != null && p.any { filterModelClass.isAssignableFrom(it) }
                if (bmpIdx >= 0 && (hasFilter || p.size >= 4)) {
                    XposedBridge.hookMethod(
                        m,
                        makeBitmapSwapHook(bmpIdx, "QuickSnapStillRenderer.${m.name}", consume = false, blockIfVideo = true, respectPreSwap = false),
                    )
                    hooked++
                }
            }
            XposedBridge.log("${Resolver.TAG}: hooked $hooked QuickSnapStillRenderer method(s)")
            if (hooked == 0) PatchMonitor.reportFailure("IG QuickSnap Still Renderer", Prefs.INSTAGRAM_INSTANTS_UPLOAD)
        } else {
            PatchMonitor.reportFailure("IG QuickSnap Still Renderer", Prefs.INSTAGRAM_INSTANTS_UPLOAD)
        }

        // Hook QuickSnapCameraViewModel: structural match on any method accepting (Context, Bitmap, ...)
        val camVmClass = findClassOrNull("com.instagram.quicksnap.camera.domain.QuickSnapCameraViewModel", cl)
        if (camVmClass != null) {
            var hooked = 0
            for (m in camVmClass.declaredMethods) {
                if (m.isSynthetic || Modifier.isAbstract(m.modifiers)) continue
                val p = m.parameterTypes
                val bmpIdx = p.indexOfFirst { it == Bitmap::class.java }
                val fileIdx = p.indexOfFirst { it == File::class.java }
                val hasContext = p.any { Context::class.java.isAssignableFrom(it) }
                if (bmpIdx >= 0 && fileIdx >= 0 && hasContext) {
                    // Video upload method (e.g. A04): takes Context, Bitmap, ..., File, ..., int, int, long
                    XposedBridge.hookMethod(
                        m,
                        makeVideoUploadHook(bmpIdx, fileIdx, p, "QuickSnapCameraViewModel.${m.name}", consume = true),
                    )
                    hooked++
                } else if (bmpIdx >= 0 && hasContext) {
                    // Void helpers (e.g. capture animation/thumbnail, also called during video upload!)
                    // must NOT consume pendingGalleryFile and must NOT block valid video uploads.
                    val isUploadMethod = m.returnType != Void.TYPE
                    XposedBridge.hookMethod(
                        m,
                        makeBitmapSwapHook(
                            bmpIdx = bmpIdx,
                            label = "QuickSnapCameraViewModel.${m.name}",
                            consume = isUploadMethod,
                            blockIfVideo = isUploadMethod,
                            respectPreSwap = true,
                        ),
                    )
                    hooked++
                }
            }
            XposedBridge.log("${Resolver.TAG}: hooked $hooked QuickSnapCameraViewModel capture method(s)")
            if (hooked == 0) PatchMonitor.reportFailure("IG QuickSnap Camera Capture", Prefs.INSTAGRAM_INSTANTS_UPLOAD)
        } else {
            PatchMonitor.reportFailure("IG QuickSnap Camera Capture", Prefs.INSTAGRAM_INSTANTS_UPLOAD)
        }

        // Hook QuickSnapCameraViewModel$onVideoRecorded$2 and $2$1 constructors so the picked gallery MP4
        // replaces the recorded video File before thumbnail extraction, animation, and upload.
        var videoCtorHooked = 0
        for (clsName in listOf(
            "com.instagram.quicksnap.camera.domain.QuickSnapCameraViewModel\$onVideoRecorded\$2",
            "com.instagram.quicksnap.camera.domain.QuickSnapCameraViewModel\$onVideoRecorded\$2\$1",
        )) {
            val videoRecClass = findClassOrNull(clsName, cl) ?: continue
            var hooked = 0
            for (ctor in videoRecClass.declaredConstructors) {
                val p = ctor.parameterTypes
                val fileIdx = p.indexOfFirst { it == File::class.java }
                if (fileIdx >= 0) {
                    XposedBridge.hookMethod(
                        ctor,
                        makeVideoUploadHook(
                            bmpIdx = -1,
                            fileIdx = fileIdx,
                            params = p,
                            label = clsName.substringAfterLast('.'),
                            consume = false,
                        ),
                    )
                    hooked++
                }
            }
            videoCtorHooked += hooked
            XposedBridge.log("${Resolver.TAG}: hooked $hooked ${clsName.substringAfterLast('.')} constructor(s)")
        }
        if (videoCtorHooked == 0) {
            PatchMonitor.reportFailure("IG QuickSnap Video Capture", Prefs.INSTAGRAM_INSTANTS_UPLOAD)
        }

        // Block video recording upload when a photo is queued (hook invokeSuspend on onVideoRecorded$2)
        val outerVideoRecClass = findClassOrNull(
            "com.instagram.quicksnap.camera.domain.QuickSnapCameraViewModel\$onVideoRecorded\$2",
            cl,
        )
        if (outerVideoRecClass != null) {
            runCatching {
                XposedHelpers.findAndHookMethod(
                    outerVideoRecClass,
                    "invokeSuspend",
                    Any::class.java,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!HookPrefs.enabled(Prefs.INSTAGRAM_INSTANTS_UPLOAD)) return
                            if (pendingGalleryFile != null && !pendingIsVideo) {
                                param.result = Unit
                                showMismatchToast("Photo ready — tap shutter to send!")
                                XposedBridge.log("${Resolver.TAG}: blocked video send while photo is queued")
                            }
                        }
                    },
                )
            }
        }
    }

    private fun makeVideoUploadHook(
        bmpIdx: Int,
        fileIdx: Int,
        params: Array<Class<*>>,
        label: String,
        consume: Boolean,
    ): XC_MethodHook {
        val longIndices = params.indices.filter { params[it] == Long::class.javaPrimitiveType }
        val floatObjIdx = params.indexOfFirst { it == java.lang.Float::class.java }
        return object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val origFile = param.args.getOrNull(fileIdx) as? File
                XposedBridge.log(
                    "${Resolver.TAG}: IG video hook hit $label orig=${origFile?.name} " +
                        "pending=${pendingGalleryFile?.name} isVideo=$pendingIsVideo",
                )
                if (!HookPrefs.enabled(Prefs.INSTAGRAM_INSTANTS_UPLOAD)) return

                // If a photo is queued and user held shutter for video, block video upload (on non-constructor)
                if (pendingGalleryFile != null && !pendingIsVideo) {
                    if (consume) {
                        param.result = Unit
                        showMismatchToast("Photo ready — tap shutter to send!")
                        XposedBridge.log("${Resolver.TAG}: blocked $label while photo is queued")
                    }
                    return
                }

                val now = System.currentTimeMillis()
                val file = pendingGalleryFile?.takeIf { pendingIsVideo }
                    ?: recentSwapFile?.takeIf { pendingIsVideo && now - recentSwapAtMs <= 3000L }
                    ?: return
                if (!file.exists()) {
                    pendingGalleryFile = null
                    pendingIsVideo = false
                    return
                }

                param.args[fileIdx] = file
                // Clear camera's vertical crop offset so Instagram's LX/0aP2 center-crops cleanly
                // into its native 1:1 square target dimensions (do NOT overwrite int target width/height!).
                if (floatObjIdx >= 0) {
                    param.args[floatObjIdx] = null
                }
                val (vw, vh, durMs) = readVideoMeta(file)
                if (durMs > 0L) {
                    for (li in longIndices) {
                        val origLong = param.args.getOrNull(li) as? Long ?: continue
                        // Only replace durationMs (< 120s), never an epoch timestamp
                        if (origLong in 1L..120_000L) {
                            param.args[li] = durMs
                        }
                    }
                }
                if (bmpIdx >= 0) {
                    // When onVideoRecorded$2/$2$1 constructors already swapped the File, Instagram's own
                    // thumbnail extractor already extracted frame 0 from our gallery MP4 AND burned the
                    // caption onto it — preserve that caption-burned cover bitmap!
                    val orig = param.args.getOrNull(bmpIdx) as? Bitmap
                    if (!videoSwappedInCtor || orig == null) {
                        val tw = (orig?.width ?: 1080).coerceAtLeast(1080)
                        val th = (orig?.height ?: 1080).coerceAtLeast(1080)
                        extractVideoFirstFrame(file, tw, th)?.let { param.args[bmpIdx] = it }
                    }
                }
                recentSwapFile = file
                recentSwapAtMs = now
                if (!consume) {
                    videoSwappedInCtor = true
                } else {
                    pendingGalleryFile = null
                    pendingIsVideo = false
                    videoSwappedInCtor = false
                    clearCameraPreview()
                }
                XposedBridge.log("${Resolver.TAG}: swapped IG Instant video in $label (src=${vw}x$vh, ${durMs}ms, consume=$consume)")
            }
        }
    }

    private fun makeBitmapSwapHook(
        bmpIdx: Int,
        label: String,
        consume: Boolean,
        blockIfVideo: Boolean,
        respectPreSwap: Boolean,
    ): XC_MethodHook =
        object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!HookPrefs.enabled(Prefs.INSTAGRAM_INSTANTS_UPLOAD)) return
                if (pendingIsVideo && pendingGalleryFile != null) {
                    if (blockIfVideo) {
                        val retType = (param.method as? Method)?.returnType
                        param.result = if (retType == Void.TYPE) null else Unit
                        showMismatchToast("Video ready — hold shutter to send!")
                        XposedBridge.log("${Resolver.TAG}: blocked photo capture ($label) while video is queued")
                    }
                    return
                }
                // If ShutterButton already swapped the photo BEFORE caption burning, do NOT overwrite
                // the caption-burned bitmap in A09/A1C!
                if (respectPreSwap && photoSwappedInShutter && pendingGalleryFile == null) {
                    if (consume) {
                        photoSwappedInShutter = false
                    }
                    XposedBridge.log("${Resolver.TAG}: preserving caption-burned gallery bitmap in $label")
                    return
                }
                val now = System.currentTimeMillis()
                val file = pendingGalleryFile
                    ?: recentSwapFile?.takeIf { now - recentSwapAtMs <= 1500L }
                    ?: return
                if (!file.exists()) {
                    pendingGalleryFile = null
                    recentSwapFile = null
                    return
                }
                val orig = param.args.getOrNull(bmpIdx) as? Bitmap ?: return
                val targetW = orig.width.coerceAtLeast(1080)
                val targetH = orig.height.coerceAtLeast(1080)
                val replacement = decodeCroppedBitmap(file, targetW, targetH)
                if (replacement != null) {
                    param.args[bmpIdx] = replacement
                    recentSwapFile = file
                    recentSwapAtMs = now
                    if (consume) {
                        pendingGalleryFile = null
                        clearCameraPreview()
                    }
                    XposedBridge.log("${Resolver.TAG}: swapped IG Instant bitmap in $label (${targetW}x$targetH, consume=$consume)")
                }
            }
        }

    // -------------------------------------------------------------------------
    // 4. Viewer & Background Data Capture (QuickSnapConsumptionViewModel + Repository)
    // -------------------------------------------------------------------------

    private fun hookViewerFragmentModels(frag: Any, cl: ClassLoader) {
        for (f in allInstanceFields(frag.javaClass)) {
            val ft = f.type
            val fn = ft.name.lowercase()
            if (ft.isPrimitive || fn.startsWith("java.") || fn.startsWith("android.") || fn.startsWith("androidx.")) continue
            if (fn.contains("quicksnap") && (fn.contains("viewmodel") || fn.contains("repository") || fn.contains("store"))) {
                hookQuickSnapModelClass(ft, cl, allowSetCurrent = true)
                val instance = runCatching { f.isAccessible = true; f.get(frag) }.getOrNull()
                if (instance != null) {
                    captureExecutor.execute {
                        if (inHookGuard.get() == true) return@execute
                        inHookGuard.set(true)
                        try {
                            inspectStateFlows(instance, setAsCurrent = true)
                        } catch (_: Throwable) {
                        } finally {
                            inHookGuard.set(false)
                        }
                    }
                }
            }
        }
    }

    private fun hookConsumptionAndRepository(cl: ClassLoader) {
        val vmClass = findClassOrNull("com.instagram.quicksnap.viewer.viewmodel.QuickSnapConsumptionViewModel", cl)
        if (vmClass != null) {
            val hooked = hookQuickSnapModelClass(vmClass, cl, allowSetCurrent = true)
            XposedBridge.log("${Resolver.TAG}: hooked $hooked QuickSnapConsumptionViewModel method(s)")
            if (hooked == 0) PatchMonitor.reportFailure("IG QuickSnap Viewer", Prefs.INSTAGRAM_INSTANTS_DOWNLOAD)
        } else {
            PatchMonitor.reportFailure("IG QuickSnap Viewer", Prefs.INSTAGRAM_INSTANTS_DOWNLOAD)
        }

        // Hook QuickSnapRepository for background prefetch archiving (before viewer is opened)
        val repoClass = findClassOrNull("com.instagram.quicksnap.data.repository.QuickSnapRepository", cl)
        if (repoClass != null) {
            val hooked = hookQuickSnapModelClass(repoClass, cl, allowSetCurrent = false)
            XposedBridge.log("${Resolver.TAG}: hooked $hooked QuickSnapRepository method(s)")
            if (hooked == 0) PatchMonitor.reportFailure("IG QuickSnap Repository", Prefs.INSTAGRAM_INSTANTS_VAULT)
        } else {
            PatchMonitor.reportFailure("IG QuickSnap Repository", Prefs.INSTAGRAM_INSTANTS_VAULT)
        }
    }

    private fun hookQuickSnapModelClass(cls: Class<*>, cl: ClassLoader, allowSetCurrent: Boolean): Int {
        if (!hookedModelClasses.add(cls)) return 0
        if (allowSetCurrent) {
            resolveShareTargetMethod(cls, cl)
        }
        for (ctor in cls.declaredConstructors) {
            XposedBridge.hookMethod(
                ctor,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        captureUserSessionId(param.args)
                    }
                },
            )
        }

        var hooked = 0
        for (m in cls.declaredMethods) {
            if (m.isSynthetic || Modifier.isAbstract(m.modifiers)) continue
            if (m == shareTargetMethod) continue
            val params = m.parameterTypes
            val rt = m.returnType
            val isSuspend = params.lastOrNull()?.name == "kotlin.coroutines.Continuation"
            val isFlow = rt.name.contains("Flow", ignoreCase = true)
            val hasCollectionOrMedia = params.any {
                List::class.java.isAssignableFrom(it) ||
                    Collection::class.java.isAssignableFrom(it) ||
                    it == mediaClass ||
                    isQuickSnapItemClass(it) ||
                    it.name.contains("quicksnap", ignoreCase = true)
            } || List::class.java.isAssignableFrom(rt) ||
                Collection::class.java.isAssignableFrom(rt) ||
                rt == mediaClass ||
                isQuickSnapItemClass(rt) ||
                rt.name.contains("quicksnap", ignoreCase = true)
            val isSimpleViewerAction = allowSetCurrent && params.size <= 2 && (rt == Void.TYPE || rt.name == "kotlin.Unit")
            if (!isSuspend && !isFlow && !hasCollectionOrMedia && !isSimpleViewerAction) continue

            XposedBridge.hookMethod(
                m,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (inHookGuard.get() == true) return
                        val selfObj = param.thisObject
                        val argsSnapshot = param.args.clone()
                        val resSnapshot = param.result
                        captureExecutor.execute {
                            if (inHookGuard.get() == true) return@execute
                            inHookGuard.set(true)
                            try {
                                for (arg in argsSnapshot) {
                                    inspectCapturedValue(arg, setAsCurrent = allowSetCurrent, depth = 0)
                                }
                                inspectCapturedValue(resSnapshot, setAsCurrent = allowSetCurrent, depth = 0)
                                if (selfObj != null) {
                                    inspectStateFlows(selfObj, setAsCurrent = allowSetCurrent)
                                }
                            } catch (_: Throwable) {
                            } finally {
                                inHookGuard.set(false)
                            }
                        }
                    }
                },
            )
            hooked++
        }
        return hooked
    }

    private fun inspectStateFlows(owner: Any, setAsCurrent: Boolean) {
        for (f in allInstanceFields(owner.javaClass)) {
            val tn = f.type.name
            if (!tn.contains("StateFlow", ignoreCase = true)) continue
            val flow = runCatching { f.isAccessible = true; f.get(owner) }.getOrNull() ?: continue
            val value = runCatching { XposedHelpers.callMethod(flow, "getValue") }.getOrNull() ?: continue
            inspectCapturedValue(value, setAsCurrent = setAsCurrent, depth = 0)
        }
    }

    private fun inspectCapturedValue(v: Any?, setAsCurrent: Boolean, depth: Int) {
        if (v == null || depth > 3) return
        when (v) {
            is List<*> -> handleCapturedList(ArrayList(v), allowSetCurrent = setAsCurrent)
            is Collection<*> -> handleCapturedList(ArrayList(v), allowSetCurrent = setAsCurrent)
            is Map<*, *> -> handleCapturedList(ArrayList(v.values), allowSetCurrent = setAsCurrent)
            else -> {
                val cls = v.javaClass
                val name = cls.name
                if (cls.isPrimitive || name.startsWith("java.") || name.startsWith("android.")) return
                if (name.contains("StateFlow", ignoreCase = true)) {
                    val stateVal = runCatching { XposedHelpers.callMethod(v, "getValue") }.getOrNull()
                    inspectCapturedValue(stateVal, setAsCurrent = setAsCurrent, depth = depth + 1)
                    return
                }
                if (userClass?.isInstance(v) == true || imageUrlClass?.isInstance(v) == true || directShareTargetClass?.isInstance(v) == true) {
                    return
                }
                val extracted = extractQuickSnapItem(v)
                if (extracted != null) {
                    if (setAsCurrent) currentItem = extracted
                    maybeArchive(extracted)
                    return
                }
                if (depth < 2 && (name.contains("quicksnap", ignoreCase = true) || name.contains("State", ignoreCase = true) || name.contains("Result", ignoreCase = true) || name.contains("Success", ignoreCase = true))) {
                    for (f in allInstanceFields(cls)) {
                        val ft = f.type
                        if (ft.isPrimitive || ft == String::class.java || ft.name.startsWith("android.")) continue
                        val fv = runCatching { f.isAccessible = true; f.get(v) }.getOrNull() ?: continue
                        inspectCapturedValue(fv, setAsCurrent = setAsCurrent, depth = depth + 1)
                    }
                }
            }
        }
    }

    private fun handleCapturedList(list: List<*>, allowSetCurrent: Boolean) {
        if (list.isEmpty()) return
        var firstValid: QuickSnapItem? = null
        for (elem in list) {
            if (elem == null) continue
            val item = extractQuickSnapItem(elem) ?: continue
            if (firstValid == null) firstValid = item
            maybeArchive(item)
        }
        if (allowSetCurrent && firstValid != null && currentItem == null) {
            currentItem = firstValid
        }
    }

    private fun handleCapturedObject(obj: Any, setAsCurrent: Boolean) {
        val item = extractQuickSnapItem(obj)
        if (item == null) {
            if (setAsCurrent && isQuickSnapItemClass(obj.javaClass)) {
                PatchMonitor.reportFailure("IG QuickSnap Media Extraction", Prefs.INSTAGRAM_INSTANTS_DOWNLOAD)
            }
            return
        }
        if (setAsCurrent) {
            currentItem = item
        }
        maybeArchive(item)
    }

    private fun maybeArchive(item: QuickSnapItem) {
        if (!HookPrefs.enabled(Prefs.INSTAGRAM_INSTANTS_VAULT)) return
        if (!item.url.startsWith("http", ignoreCase = true)) return
        if (System.currentTimeMillis() - recentSwapAtMs < 15_000L) return
        val ctx = appContext ?: AndroidAppHelper.currentApplication() ?: return
        val selfId = currentUserId
        if (!selfId.isNullOrBlank() && !item.ownerId.isNullOrBlank() && selfId == item.ownerId) {
            return // Skip user's own Instants
        }
        val key = InstantsVault.stableId(item.mediaId, item.url)
        if (item.sender.isNotBlank() && item.avatarUrl.isNotBlank()) {
            InstantsVault.saveAvatarAsync(ctx, item.sender, item.avatarUrl)
        }
        if (seenArchivedKeys.add(key)) {
            InstantsVault.archiveAsync(ctx, item.mediaId, item.url, item.isVideo, item.sender)
        } else if (item.sender.isNotBlank()) {
            InstantsVault.updateSenderAsync(ctx, key, item.sender)
        }
    }

    // -------------------------------------------------------------------------
    // 5. Structural Media / User Extraction (Zero hardcoded obfuscated names)
    // -------------------------------------------------------------------------

    private fun isQuickSnapItemClass(cls: Class<*>): Boolean {
        val name = cls.name
        if (cls.isPrimitive || name.startsWith("java.") || name.startsWith("android.") || name.startsWith("kotlin.") || name.startsWith("kotlinx.")) return false
        if (userClass?.isAssignableFrom(cls) == true || imageUrlClass?.isAssignableFrom(cls) == true || directShareTargetClass?.isAssignableFrom(cls) == true) {
            return false
        }
        quickSnapItemClass?.let { if (it.isAssignableFrom(cls)) return true }
        val mc = mediaClass
        val uc = userClass
        if (mc != null && uc != null) {
            var hasMedia = false
            var hasUser = false
            for (f in allInstanceFields(cls)) {
                if (mc.isAssignableFrom(f.type)) hasMedia = true
                if (uc.isAssignableFrom(f.type)) hasUser = true
                if (hasMedia && hasUser) return true
            }
        }
        if (name.contains("quicksnap", ignoreCase = true)) {
            val iuc = imageUrlClass
            if (iuc != null) {
                val hasImageGetter = cls.declaredMethods.any { m ->
                    !Modifier.isStatic(m.modifiers) && !m.isSynthetic &&
                        m.parameterTypes.isEmpty() && iuc.isAssignableFrom(m.returnType)
                } || allInstanceFields(cls).any { iuc.isAssignableFrom(it.type) }
                if (hasImageGetter) {
                    quickSnapItemClass = cls
                    return true
                }
            }
        }
        return false
    }

    private fun resolveQuickSnapImageMethod(cls: Class<*>): Method? {
        val cached = quickSnapImageMethods[cls]
        if (cached != null) return if (cached === noMethodSentinel) null else cached
        val iuc = imageUrlClass ?: return null
        val found = cls.declaredMethods.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) &&
                !m.isSynthetic &&
                m.parameterTypes.isEmpty() &&
                iuc.isAssignableFrom(m.returnType)
        }?.apply { isAccessible = true }
        quickSnapImageMethods[cls] = found ?: noMethodSentinel
        return found
    }

    private fun extractUserFromObject(
        target: Any?,
        depth: Int = 0,
        visited: java.util.IdentityHashMap<Any, Boolean> = java.util.IdentityHashMap(),
    ): Any? {
        if (target == null || depth > 2) return null
        val uc = userClass ?: return null
        if (uc.isInstance(target)) return target
        if (visited.put(target, true) != null) return null
        runCatching { XposedHelpers.callMethod(target, "getUser") }.getOrNull()?.let {
            if (uc.isInstance(it)) return it
        }
        for (m in target.javaClass.declaredMethods) {
            if (Modifier.isStatic(m.modifiers) || m.isSynthetic || m.parameterTypes.isNotEmpty()) continue
            if (uc.isAssignableFrom(m.returnType)) {
                val u = runCatching { m.isAccessible = true; m.invoke(target) }.getOrNull()
                if (u != null) return u
            }
        }
        for (f in allInstanceFields(target.javaClass)) {
            if (uc.isAssignableFrom(f.type)) {
                val u = runCatching { f.isAccessible = true; f.get(target) }.getOrNull()
                if (u != null) return u
            }
        }
        if (depth < 2) {
            for (f in allInstanceFields(target.javaClass)) {
                val ft = f.type
                if (ft.isPrimitive || ft == String::class.java) continue
                val tn = ft.name
                if (tn.startsWith("java.") || tn.startsWith("android.") || tn.startsWith("kotlin.") || tn.startsWith("kotlinx.")) continue
                val inner = runCatching { f.isAccessible = true; f.get(target) }.getOrNull() ?: continue
                extractUserFromObject(inner, depth + 1, visited)?.let { return it }
            }
        }
        return null
    }

    private fun extractQuickSnapItem(obj: Any): QuickSnapItem? {
        extractedItemCache[obj]?.let { return it }
        if (userClass?.isInstance(obj) == true || imageUrlClass?.isInstance(obj) == true || directShareTargetClass?.isInstance(obj) == true) {
            return null
        }
        val mc = mediaClass
        val uc = userClass

        var mediaObj: Any? = null
        var userObj: Any? = null

        if (mc != null && mc.isInstance(obj)) {
            mediaObj = obj
        } else {
            for (f in allInstanceFields(obj.javaClass)) {
                val t = f.type
                if (mediaObj == null && mc != null && mc.isAssignableFrom(t)) {
                    f.isAccessible = true
                    mediaObj = runCatching { f.get(obj) }.getOrNull()
                } else if (userObj == null && uc != null && uc.isAssignableFrom(t)) {
                    f.isAccessible = true
                    userObj = runCatching { f.get(obj) }.getOrNull()
                }
            }
        }
        if (userObj == null && mediaObj != null) {
            userObj = extractUserFromObject(mediaObj)
        }
        if (userObj == null) {
            userObj = extractUserFromObject(obj)
        }

        val urlAndType: Pair<String, Boolean>?
        val mediaId: String?
        if (mediaObj != null) {
            urlAndType = extractMediaUrl(mediaObj)
            mediaId = extractMediaId(mediaObj)
        } else if (isQuickSnapItemClass(obj.javaClass)) {
            urlAndType = extractQuickSnapModelUrl(obj)
            mediaId = extractMediaId(obj)
        } else {
            return null
        }

        val (url, isVideo) = urlAndType ?: return null
        val ownerId = mediaId?.substringAfter('_', "")?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }
            ?: userObj?.let { extractUserId(it) }
        val sender = extractSenderName(obj, userObj)
        val avatarUrl = extractAvatarUrl(obj, userObj, url)

        return QuickSnapItem(
            mediaId = mediaId,
            url = url,
            isVideo = isVideo,
            sender = sender,
            ownerId = ownerId,
            avatarUrl = avatarUrl,
        ).also {
            if (sender.isNotBlank() && avatarUrl.isNotBlank()) {
                extractedItemCache[obj] = it
            }
        }
    }

    private val dimTokenRegex = Regex("[sp_](\\d{2,4})x(\\d{2,4})")

    private fun scoreImageUrl(imgUrlObj: Any?, url: String): Long {
        if (url.contains("/t51.2885-19/") || url.contains("profile_pic", ignoreCase = true)) {
            return -1L
        }
        if (imgUrlObj != null) {
            val w = runCatching { XposedHelpers.callMethod(imgUrlObj, "getWidth") as? Int }.getOrNull() ?: 0
            val h = runCatching { XposedHelpers.callMethod(imgUrlObj, "getHeight") as? Int }.getOrNull() ?: 0
            if (w > 0 && h > 0) return w.toLong() * h.toLong()
        }
        val m = dimTokenRegex.find(url)
        if (m != null) {
            val w = m.groupValues[1].toLongOrNull() ?: 0L
            val h = m.groupValues[2].toLongOrNull() ?: 0L
            if (w > 0L && h > 0L) return w * h
        }
        return if (url.contains("stp=", ignoreCase = true)) 50_000L else 2_000_000L
    }

    private fun findBestImageUrl(root: Any): Pair<String, Long>? {
        val iuc = imageUrlClass ?: return null
        val uc = userClass
        val dstc = directShareTargetClass
        val visited = java.util.IdentityHashMap<Any, Boolean>()
        var bestUrl: String? = null
        var bestScore = -1L

        fun consider(imgUrlObj: Any?) {
            val url = extractUrlFromImageUrl(imgUrlObj) ?: return
            val low = url.lowercase()
            if (low.substringBefore('?').contains(".mp4")) return
            val score = scoreImageUrl(imgUrlObj, url)
            if (score < 0L) return
            if (score > bestScore) {
                bestScore = score
                bestUrl = url
            }
        }

        fun walk(obj: Any?, depth: Int) {
            if (obj == null || depth > 4) return
            if (uc?.isInstance(obj) == true || dstc?.isInstance(obj) == true) return
            if (iuc.isInstance(obj)) {
                consider(obj)
                return
            }
            if (visited.put(obj, true) != null) return
            when (obj) {
                is Collection<*> -> {
                    for (e in obj) walk(e, depth + 1)
                    return
                }
                is Map<*, *> -> {
                    for (v in obj.values) walk(v, depth + 1)
                    return
                }
                is Array<*> -> {
                    for (e in obj) walk(e, depth + 1)
                    return
                }
            }
            val cls = obj.javaClass
            val name = cls.name
            if (cls.isPrimitive || name.startsWith("java.") || name.startsWith("android.") || name.startsWith("kotlin.") || name.startsWith("kotlinx.")) {
                return
            }
            if (depth <= 2) {
                for (m in cls.declaredMethods) {
                    if (Modifier.isStatic(m.modifiers) || m.isSynthetic) continue
                    val mn = m.name.lowercase()
                    if (mn.contains("profile") || mn.contains("avatar")) continue
                    val p = m.parameterTypes
                    if (iuc.isAssignableFrom(m.returnType)) {
                        val v = when {
                            p.isEmpty() -> runCatching { m.isAccessible = true; m.invoke(obj) }.getOrNull()
                            p.size == 1 && p[0] == Int::class.javaPrimitiveType -> runCatching { m.isAccessible = true; m.invoke(obj, 2048) }.getOrNull()
                            else -> null
                        }
                        if (v != null) consider(v)
                    }
                }
                for (helper in arrayOf("getCandidates", "getImageInfo", "getImageVersions2")) {
                    val v = runCatching { XposedHelpers.callMethod(obj, helper) }.getOrNull()
                    if (v != null) walk(v, depth + 1)
                }
            }
            for (f in allInstanceFields(cls)) {
                val ft = f.type
                if (ft.isPrimitive || ft == String::class.java) continue
                if (uc != null && uc.isAssignableFrom(ft)) continue
                if (dstc != null && dstc.isAssignableFrom(ft)) continue
                val v = runCatching { f.isAccessible = true; f.get(obj) }.getOrNull() ?: continue
                if (iuc.isInstance(v)) {
                    consider(v)
                } else if (depth < 4) {
                    walk(v, depth + 1)
                }
            }
        }

        walk(root, 0)
        return bestUrl?.let { it to bestScore }
    }

    private fun extractQuickSnapModelUrl(item: Any): Pair<String, Boolean>? {
        findBestVideoUrl(item)?.let { return it to true }
        findBestImageUrl(item)?.first?.let { return it to false }
        resolveQuickSnapImageMethod(item.javaClass)?.let { m ->
            val imgUrlObj = runCatching { m.invoke(item) }.getOrNull()
            val url = extractUrlFromImageUrl(imgUrlObj)
            if (!url.isNullOrBlank()) return url to false
        }
        return null
    }

    private fun extractMediaUrl(media: Any): Pair<String, Boolean>? {
        val cl = media.javaClass.classLoader ?: return null

        // 1. Check for highest-res MP4 video URL inside Media's fields / VideoVersion list / inner dict
        findBestVideoUrl(media)?.let { return it to true }

        // 2. Compare MediaExtKt static helper (Media, 2048) against all ImageUrl candidates on Media
        var bestUrl: String? = null
        var bestScore = -1L
        resolveMediaExtMethod(cl)?.let { m ->
            val imgUrlObj = runCatching { m.invoke(null, media, 2048) }.getOrNull()
            val url = extractUrlFromImageUrl(imgUrlObj)
            if (!url.isNullOrBlank()) {
                bestUrl = url
                bestScore = scoreImageUrl(imgUrlObj, url)
            }
        }
        findBestImageUrl(media)?.let { (url, score) ->
            if (score > bestScore) {
                bestUrl = url
                bestScore = score
            }
        }
        return bestUrl?.let { it to false }
    }

    private fun findBestVideoUrl(root: Any): String? {
        val visited = java.util.IdentityHashMap<Any, Boolean>()
        var bestUrl: String? = null
        var bestScore = -1L

        fun consider(url: String?, score: Long) {
            if (url.isNullOrBlank() || !url.startsWith("http")) return
            if (score > bestScore) {
                bestScore = score
                bestUrl = url
            }
        }

        fun walk(obj: Any?, depth: Int) {
            if (obj == null || depth > 5) return
            if (obj is String) {
                if (obj.startsWith("http") && obj.substringBefore('?').contains(".mp4", ignoreCase = true)) {
                    consider(obj, 0L)
                }
                return
            }
            if (visited.put(obj, true) != null) return
            if (obj is Collection<*>) {
                for (e in obj) walk(e, depth + 1)
                return
            }
            if (obj is Map<*, *>) {
                for (v in obj.values) walk(v, depth + 1)
                return
            }
            val name = obj.javaClass.name
            if (name.startsWith("java.") || name.startsWith("android.") || name.startsWith("kotlin.")) return

            if (name.contains("VideoVersion", ignoreCase = true)) {
                val u = runCatching { XposedHelpers.callMethod(obj, "getUrl") as? String }.getOrNull()
                if (!u.isNullOrBlank() && u.startsWith("http")) {
                    val w = runCatching { XposedHelpers.callMethod(obj, "getWidth") as? Int }.getOrNull() ?: 0
                    val h = runCatching { XposedHelpers.callMethod(obj, "getHeight") as? Int }.getOrNull() ?: 0
                    consider(u, if (w > 0 && h > 0) w.toLong() * h.toLong() else 1L)
                }
            }

            for (f in obj.javaClass.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val ft = f.type
                val interesting = ft == String::class.java ||
                    Collection::class.java.isAssignableFrom(ft) ||
                    Map::class.java.isAssignableFrom(ft) ||
                    ft.name.contains("Video", ignoreCase = true) ||
                    (depth <= 2 && !ft.name.startsWith("java.") && !ft.name.startsWith("android."))
                if (interesting) {
                    val v = runCatching { f.isAccessible = true; f.get(obj) }.getOrNull()
                    walk(v, depth + 1)
                }
            }
        }

        walk(root, 0)
        return bestUrl
    }

    private fun extractUrlFromImageUrl(obj: Any?): String? {
        if (obj == null) return null
        val url = runCatching { XposedHelpers.callMethod(obj, "getUrl") as? String }.getOrNull()
        if (!url.isNullOrBlank() && url.startsWith("http")) return url
        for (f in allInstanceFields(obj.javaClass)) {
            if (f.type != String::class.java) continue
            val s = runCatching { f.isAccessible = true; f.get(obj) as? String }.getOrNull()
            if (!s.isNullOrBlank() && s.startsWith("http")) return s
        }
        return null
    }

    private fun resolveMediaExtMethod(cl: ClassLoader): Method? {
        if (mediaExtResolved) return mediaExtImageMethod
        mediaExtResolved = true
        val mc = mediaClass ?: return null
        val iuc = imageUrlClass ?: return null
        val extClass = findClassOrNull("com.instagram.feed.media.MediaExtKt", cl) ?: return null
        mediaExtImageMethod = extClass.declaredMethods.firstOrNull { m ->
            Modifier.isStatic(m.modifiers) &&
                !m.isSynthetic &&
                m.parameterTypes.size == 2 &&
                m.parameterTypes[0] == mc &&
                m.parameterTypes[1] == Int::class.javaPrimitiveType &&
                iuc.isAssignableFrom(m.returnType)
        }?.apply { isAccessible = true }
        return mediaExtImageMethod
    }

    private fun resolveShareTargetMethod(vmClass: Class<*>, cl: ClassLoader) {
        if (shareTargetResolved) return
        shareTargetResolved = true
        val targetClass = findClassOrNull("com.instagram.model.direct.DirectShareTarget", cl) ?: return
        shareTargetMethod = vmClass.declaredMethods.firstOrNull { m ->
            Modifier.isStatic(m.modifiers) &&
                !m.isSynthetic &&
                m.parameterTypes.size == 1 &&
                m.returnType == targetClass
        }?.apply { isAccessible = true }
        val paramType = shareTargetMethod?.parameterTypes?.firstOrNull()
        if (paramType != null && !paramType.isPrimitive && !paramType.name.startsWith("java.")) {
            quickSnapItemClass = paramType
        }
    }

    private fun extractMediaId(media: Any): String? {
        val id = runCatching { XposedHelpers.callMethod(media, "getId") as? String }.getOrNull()
        if (!id.isNullOrBlank()) return id
        for (f in allInstanceFields(media.javaClass)) {
            if (f.type != String::class.java) continue
            val s = runCatching { f.isAccessible = true; f.get(media) as? String }.getOrNull()
            if (!s.isNullOrBlank() && s.contains('_') && s.substringBefore('_').all(Char::isDigit)) {
                return s
            }
        }
        return null
    }

    private fun extractUserId(user: Any): String? {
        val id = runCatching { XposedHelpers.callMethod(user, "getId") as? String }.getOrNull()
        if (!id.isNullOrBlank()) return id
        for (f in allInstanceFields(user.javaClass)) {
            if (f.type != String::class.java) continue
            val s = runCatching { f.isAccessible = true; f.get(user) as? String }.getOrNull()
            if (!s.isNullOrBlank() && s.length in 5..20 && s.all(Char::isDigit)) return s
        }
        return null
    }

    private fun extractSenderName(container: Any, user: Any?): String {
        // 1. Standard unobfuscated User.getUsername() if present
        if (user != null) {
            val u = runCatching { XposedHelpers.callMethod(user, "getUsername") as? String }.getOrNull()
            if (!u.isNullOrBlank()) return u.trim()
        }
        // 2. QuickSnapConsumptionViewModel's unique DirectShareTarget static factory
        val stm = shareTargetMethod
        if (stm != null && stm.parameterTypes[0].isInstance(container)) {
            val dst = runCatching { stm.invoke(null, container) }.getOrNull()
            if (dst != null) {
                val name = runCatching { XposedHelpers.getObjectField(dst, "mName") as? String }.getOrNull()
                if (!name.isNullOrBlank()) return name.trim()
                for (f in dst.javaClass.declaredFields) {
                    if (Modifier.isStatic(f.modifiers) || f.type != String::class.java) continue
                    val s = runCatching { f.isAccessible = true; f.get(dst) as? String }.getOrNull()
                    if (!s.isNullOrBlank() && !s.startsWith("http") && s.length <= 64) return s.trim()
                }
            }
        }
        return ""
    }

    private fun isDifferentMediaUrl(candidate: String?, mediaUrl: String): Boolean {
        if (candidate.isNullOrBlank() || !candidate.startsWith("http", true)) return false
        return candidate != mediaUrl && candidate.substringBefore('?') != mediaUrl.substringBefore('?')
    }

    private fun isLikelyCdnImageUrl(url: String): Boolean {
        val low = url.lowercase()
        if (low.substringBefore('?').contains(".mp4")) return false
        return low.contains("cdninstagram") || low.contains("fbcdn") || low.contains("scontent")
    }

    private fun extractImageUrlFromObject(target: Any, mediaUrl: String, checkStrings: Boolean): String? {
        runCatching { XposedHelpers.callMethod(target, "getProfilePicUrl") }.getOrNull()?.let { picObj ->
            val u = (picObj as? String) ?: extractUrlFromImageUrl(picObj)
            if (isDifferentMediaUrl(u, mediaUrl)) return u
        }
        val iuc = imageUrlClass
        if (iuc != null) {
            for (m in target.javaClass.declaredMethods) {
                if (Modifier.isStatic(m.modifiers) || m.isSynthetic || m.parameterTypes.isNotEmpty()) continue
                if (iuc.isAssignableFrom(m.returnType)) {
                    val v = runCatching { m.isAccessible = true; m.invoke(target) }.getOrNull() ?: continue
                    val url = extractUrlFromImageUrl(v)
                    if (isDifferentMediaUrl(url, mediaUrl)) return url
                }
            }
            for (f in allInstanceFields(target.javaClass)) {
                if (!iuc.isAssignableFrom(f.type)) continue
                val v = runCatching { f.isAccessible = true; f.get(target) }.getOrNull() ?: continue
                val url = extractUrlFromImageUrl(v)
                if (isDifferentMediaUrl(url, mediaUrl)) return url
            }
        }
        if (checkStrings) {
            var fallbackUrl: String? = null
            for (f in allInstanceFields(target.javaClass)) {
                if (f.type != String::class.java) continue
                val s = runCatching { f.isAccessible = true; f.get(target) as? String }.getOrNull()
                if (isDifferentMediaUrl(s, mediaUrl) && !s!!.substringBefore('?').contains(".mp4", true)) {
                    if (isLikelyCdnImageUrl(s)) return s
                    if (fallbackUrl == null) fallbackUrl = s
                }
            }
            if (fallbackUrl != null) return fallbackUrl
        }
        return null
    }

    private fun extractAvatarUrl(container: Any, user: Any?, mediaUrl: String): String {
        if (user != null) {
            extractImageUrlFromObject(user, mediaUrl, checkStrings = true)?.let { return it }
            for (f in allInstanceFields(user.javaClass)) {
                if (f.type.isPrimitive) continue
                val tn = f.type.name
                if (tn.startsWith("java.") || tn.startsWith("android.") || tn.startsWith("kotlin.") || tn.startsWith("kotlinx.")) continue
                val inner = runCatching { f.isAccessible = true; f.get(user) }.getOrNull() ?: continue
                extractImageUrlFromObject(inner, mediaUrl, checkStrings = true)?.let { return it }
            }
        }
        val stm = shareTargetMethod
        if (stm != null && stm.parameterTypes[0].isInstance(container)) {
            val dst = runCatching { stm.invoke(null, container) }.getOrNull()
            if (dst != null) {
                extractImageUrlFromObject(dst, mediaUrl, checkStrings = false)?.let { return it }
                for (f in allInstanceFields(dst.javaClass)) {
                    if (!Collection::class.java.isAssignableFrom(f.type)) continue
                    val col = runCatching { f.isAccessible = true; f.get(dst) as? Collection<*> }.getOrNull() ?: continue
                    for (elem in col) {
                        if (elem == null) continue
                        extractImageUrlFromObject(elem, mediaUrl, checkStrings = true)?.let { return it }
                    }
                }
            }
        }
        if (mediaClass?.isInstance(container) != true && userClass?.isInstance(container) != true) {
            extractImageUrlFromObject(container, mediaUrl, checkStrings = false)?.let { return it }
        }
        return ""
    }

    private fun captureUserSessionId(args: Array<Any?>) {
        for (arg in args) {
            if (arg == null) continue
            if (arg.javaClass.name == "com.instagram.common.session.UserSession") {
                val uid = runCatching { XposedHelpers.getObjectField(arg, "userId") as? String }.getOrNull()
                if (!uid.isNullOrBlank()) {
                    currentUserId = uid
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 6. Bitmap & UI Helpers
    // -------------------------------------------------------------------------

    private fun decodeOrientedBitmap(file: File, maxW: Int, maxH: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null

        var sample = 1
        while (opts.outWidth / (sample * 2) >= maxW && opts.outHeight / (sample * 2) >= maxH) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        ) ?: return null

        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return decoded
        }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (rotated !== decoded) decoded.recycle()
        return rotated
    }

    private fun decodeCroppedBitmap(file: File, targetW: Int, targetH: Int): Bitmap? {
        val src = decodeOrientedBitmap(file, targetW, targetH) ?: return null
        val srcRatio = src.width.toFloat() / src.height.toFloat()
        val dstRatio = targetW.toFloat() / targetH.toFloat()

        val cropW: Int
        val cropH: Int
        val cropX: Int
        val cropY: Int
        if (srcRatio > dstRatio) {
            cropH = src.height
            cropW = (src.height * dstRatio).toInt().coerceIn(1, src.width)
            cropX = (src.width - cropW) / 2
            cropY = 0
        } else {
            cropW = src.width
            cropH = (src.width / dstRatio).toInt().coerceIn(1, src.height)
            cropX = 0
            cropY = (src.height - cropH) / 2
        }

        val cropped = Bitmap.createBitmap(src, cropX, cropY, cropW, cropH)
        if (cropped !== src) src.recycle()
        val scaled = Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
        if (scaled !== cropped) cropped.recycle()
        return if (scaled.isMutable) {
            scaled
        } else {
            scaled.copy(Bitmap.Config.ARGB_8888, true).also { scaled.recycle() }
        }
    }

    private fun hasMp4FtypHeader(file: File): Boolean = runCatching {
        val buf = ByteArray(12)
        file.inputStream().use { if (it.read(buf) < 8) return false }
        buf[4] == 'f'.code.toByte() && buf[5] == 't'.code.toByte() &&
            buf[6] == 'y'.code.toByte() && buf[7] == 'p'.code.toByte()
    }.getOrDefault(false)

    private fun extractVideoFirstFrame(file: File, targetW: Int, targetH: Int): Bitmap? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val raw = mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val srcRatio = raw.width.toFloat() / raw.height.toFloat()
            val dstRatio = targetW.toFloat() / targetH.toFloat()
            val cropW: Int
            val cropH: Int
            val cropX: Int
            val cropY: Int
            if (srcRatio > dstRatio) {
                cropH = raw.height
                cropW = (raw.height * dstRatio).toInt().coerceIn(1, raw.width)
                cropX = (raw.width - cropW) / 2
                cropY = 0
            } else {
                cropW = raw.width
                cropH = (raw.width / dstRatio).toInt().coerceIn(1, raw.height)
                cropX = 0
                cropY = (raw.height - cropH) / 2
            }
            val cropped = Bitmap.createBitmap(raw, cropX, cropY, cropW, cropH)
            if (cropped !== raw) raw.recycle()
            val scaled = Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
            if (scaled !== cropped) cropped.recycle()
            scaled
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: extractVideoFirstFrame failed: $t")
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun readVideoMeta(file: File): Triple<Int, Int, Long> {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 720
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1280
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3000L
            if (rot == 90 || rot == 270) Triple(h, w, dur) else Triple(w, h, dur)
        } catch (_: Throwable) {
            Triple(720, 1280, 3000L)
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun showMismatchToast(msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastMismatchToastMs < 1500L) return
        lastMismatchToastMs = now
        mainHandler.post {
            appContext?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun makeCircleButton(ctx: Context, tagName: String, iconKind: M3Ui.IconKind, onClick: () -> Unit): ImageButton =
        M3Ui.createIconButton(
            ctx = ctx,
            kind = iconKind,
            containerColor = 0xCC1C1E26.toInt(),
            iconColor = Color.WHITE,
            sizeDp = 48,
            iconDp = 22,
            cornerRadiusDp = M3Ui.Shape.LARGE,
            elevationDp = 6,
            tagName = tagName,
            onClick = onClick,
        )

    private fun removeTag(root: ViewGroup, tagName: String) {
        while (true) {
            val existing = root.findViewWithTag<View>(tagName) ?: return
            val parent = existing.parent as? ViewGroup ?: return
            parent.removeView(existing)
        }
    }

    private fun isCameraActiveIn(decor: ViewGroup?): Boolean {
        val host = cameraPreviewHostRef?.get()
        if (host != null && host.isAttachedToWindow) return true
        val cls = coverLayoutClass ?: return false
        return decor != null && hasAttachedDescendant(decor, cls)
    }

    private fun hasAttachedDescendant(root: View, targetClass: Class<*>): Boolean {
        if (targetClass.isInstance(root) && root.isAttachedToWindow) return true
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                if (hasAttachedDescendant(root.getChildAt(i), targetClass)) return true
            }
        }
        return false
    }

    private fun findActivity(ctx: Context?): Activity? {
        var c = ctx
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return c as? Activity
    }

    private fun findClassOrNull(name: String, cl: ClassLoader): Class<*>? =
        runCatching { Class.forName(name, false, cl) }.getOrNull()

    private fun allInstanceFields(cls: Class<*>): List<Field> {
        val out = ArrayList<Field>()
        var c: Class<*>? = cls
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (!Modifier.isStatic(f.modifiers)) out.add(f)
            }
            c = c.superclass
        }
        return out
    }
}
