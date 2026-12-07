package dhp.tpl.groupstickerfix

import android.app.Activity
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
import android.graphics.Rect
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
import android.text.TextWatcher
import android.view.Gravity
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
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
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.net.URL
import java.util.IdentityHashMap

object MessengerInstants {
    private const val VIEWER_FRAG = "com.facebook.messaging.quicksnap.consumption.viewer.MsgrQuicksnapViewerFragment"
    private const val ARCHIVE_VIEWER_FRAG = "com.facebook.messaging.quicksnap.consumption.archive.cardviewer.MsgrQuicksnapArchiveCardLazyListFragment"
    private const val COMPOSER_FRAG = "com.facebook.messaging.quicksnap.creation.composer.MsgrQuicksnapComposerFragment"
    private const val CAPTURE_PREPARER = "com.facebook.messaging.quicksnap.creation.engine.steps.MsgrQuicksnapCapturePreparerImpl"
    private const val UPLOAD_STEP = "com.facebook.messaging.quicksnap.creation.engine.steps.MsgrQuicksnapUploadStep"
    private const val PUBLISH_REMOTE = "com.facebook.messaging.quicksnap.creation.engine.datasource.MsgrQuicksnapSendPublishRemoteDataSourceImpl"
    private const val CAPTION_VIEW = "com.facebook.messaging.quicksnap.creation.ui.MsgrQuicksnapCornerArcCaptionView"
    private const val MEDIA_MODEL = "com.facebook.messaging.quicksnap.data.model.MsgrQuicksnapMedia"
    private const val EPHEMERAL_FRAG = "com.facebook.messaging.media.ephemeralmedia.viewer.EphemeralMediaViewerFragment"
    private const val MEDIA_VIEW_FRAG = "com.facebook.messaging.media.viewer.fragment.mediaview.MediaViewFragment"
    private const val BTN_TAG = "gsf_instants_dl"
    private const val EPHEMERAL_BTN_TAG = "gsf_ephemeral_dl"
    private const val UPLOAD_BTN_TAG = "gsf_instants_ul"
    private const val GALLERY_PREVIEW_TAG = "gsf_gallery_preview"
    private const val REQ_PICK_INSTANT = 0x4753 // "GS"
    private const val PENDING_TTL_MS = 10 * 60 * 1000L

    @Volatile
    private var lastQuicksnapMedia: Any? = null

    @Volatile
    private var ephemeralActive = false

    @Volatile
    private var bestEphemeralBitmap: Bitmap? = null

    @Volatile
    private var bestEphemeralArea = 0L

    @Volatile
    private var lastEphemeralVideoUrl: String? = null

    @Volatile
    private var pendingGalleryFile: File? = null

    @Volatile
    private var pendingSince = 0L

    @Volatile
    private var savedCaption: String? = null

    @Volatile
    private var savedCaptionSince = 0L

    @Volatile
    private var composerRootRef: WeakReference<ViewGroup>? = null

    @Volatile
    private var captionViewRef: WeakReference<Any>? = null

    @Volatile
    private var appContext: Context? = null

    fun install(lpparam: XC_LoadPackage.LoadPackageParam, @Suppress("UNUSED_PARAMETER") modulePath: String) {
        val cl = lpparam.classLoader

        installInstantsDownload(cl)
        installInstantsUpload(cl)
        installViewOnce(cl)
    }

    // ------------------------------------------------------------------------------------------
    // Instants: download (Viewer + Recents/Archive)
    //
    // MsgrQuicksnapMedia fields (verified in smali):
    //   A02: MsgrQuicksnapMediaType (ordinal 1 = A04 = VIDEO)
    //   A0B: original video URL
    //   A0A: original photo URL (A09 fallback; A08/A07/A05 are preview/frame/secondary)
    // ------------------------------------------------------------------------------------------

    private fun installInstantsDownload(cl: ClassLoader) {
        try {
            val mediaCls = XposedHelpers.findClass(MEDIA_MODEL, cl)
            XposedBridge.hookAllConstructors(mediaCls, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_DOWNLOAD)) return
                    lastQuicksnapMedia = param.thisObject
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapMedia hook failed: $t")
        }

        for (fragName in listOf(VIEWER_FRAG, ARCHIVE_VIEWER_FRAG)) {
            try {
                val fragCls = XposedHelpers.findClass(fragName, cl)
                XposedBridge.hookAllMethods(fragCls, "onViewCreated", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_DOWNLOAD)) return
                        val frag = param.thisObject
                        val root = getOverlayRoot(frag)
                            ?: (param.args.firstOrNull() as? ViewGroup)
                            ?: return
                        if (root.findViewWithTag<View>(BTN_TAG) != null) return
                        addDownloadButton(
                            root,
                            BTN_TAG,
                            urlProvider = { pickQuicksnapOriginalUrl(frag) },
                            bitmapProvider = { null },
                        )
                    }
                })
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: $fragName hook failed: $t")
            }
        }
    }

    private fun pickQuicksnapOriginalUrl(frag: Any): String? {
        // 1. Direct path on MsgrQuicksnapViewerFragment: A0Z (X.Qll) -> A01 (X.Lc3) -> A01 (MsgrQuicksnapMedia)
        try {
            val qll = objField(frag, "A0Z")
            val lc3 = if (qll != null) objField(qll, "A01") else null
            val media = if (lc3 != null) objField(lc3, "A01") else null
            if (media != null && media.javaClass.name == MEDIA_MODEL) {
                extractOriginalFromMediaModel(media)?.let { return it }
            }
        } catch (_: Throwable) {
        }

        // 2. Walk fragment fields (covers ArchiveCardLazyListFragment and any alternate state holder)
        val found = findInstanceByClassName(frag, MEDIA_MODEL, 4, IdentityHashMap())
        if (found != null) {
            extractOriginalFromMediaModel(found)?.let { return it }
        }

        // 3. Fallback to most recently constructed MsgrQuicksnapMedia
        lastQuicksnapMedia?.let { media ->
            extractOriginalFromMediaModel(media)?.let { return it }
        }
        return null
    }

    private fun extractOriginalFromMediaModel(media: Any): String? {
        val type = objField(media, "A02") as? Enum<*>
        val isVideo = type?.ordinal == 1
        val a0b = stringField(media, "A0B")?.takeIf { it.isNotBlank() }
        val a0a = stringField(media, "A0A")?.takeIf { it.isNotBlank() }
        val a09 = stringField(media, "A09")?.takeIf { it.isNotBlank() }
        val chosen = if (isVideo && a0b != null && isUrlOrPath(a0b)) {
            a0b
        } else {
            listOfNotNull(a0a, a09, a0b).firstOrNull { isUrlOrPath(it) }
        }
        XposedBridge.log(
            "${Resolver.TAG}: quicksnap media type=${type?.name} A0A=${a0a?.take(80)} A09=${a09?.take(80)} A0B=${a0b?.take(80)} -> chosen=${chosen?.take(80)}",
        )
        return chosen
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
    // Instants: upload a gallery photo + replace camera preview for smooth animation
    // ------------------------------------------------------------------------------------------

    private fun installInstantsUpload(cl: ClassLoader) {
        try {
            val compCls = XposedHelpers.findClass(COMPOSER_FRAG, cl)
            XposedBridge.hookAllMethods(compCls, "onViewCreated", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                    val root = getOverlayRoot(param.thisObject)
                        ?: (param.args.firstOrNull() as? ViewGroup)
                        ?: return
                    appContext = root.context.applicationContext
                    composerRootRef = WeakReference(root)
                    watchComposerCaption(root)
                    if (root.findViewWithTag<View>(UPLOAD_BTN_TAG) != null) return
                    addUploadButton(root)
                }
            })
            XposedBridge.hookAllMethods(compCls, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                    restoreCaptionIfNeeded()
                }
            })
            XposedBridge.hookAllMethods(compCls, "onDestroyView", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    clearGalleryPreview()
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapComposerFragment hook failed: $t")
        }

        try {
            XposedBridge.hookAllMethods(Activity::class.java, "onActivityResult", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val req = param.args.getOrNull(0) as? Int ?: return
                    val res = param.args.getOrNull(1) as? Int ?: return
                    val data = param.args.getOrNull(2) as? Intent
                    if (req != REQ_PICK_INSTANT) return
                    param.result = null
                    if (res != Activity.RESULT_OK) return
                    val uri = data?.data ?: return
                    val act = param.thisObject as? Activity ?: return
                    try {
                        val outFile = File(act.cacheDir, "gsf_instant_pick.bin")
                        act.contentResolver.openInputStream(uri)?.use { input ->
                            outFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        pendingGalleryFile = outFile
                        pendingSince = System.currentTimeMillis()
                        showGalleryPreview(outFile)
                        restoreCaptionIfNeeded()
                        Toast.makeText(act, "Gallery photo ready — tap Capture to send", Toast.LENGTH_SHORT).show()
                    } catch (t: Throwable) {
                        XposedBridge.log("${Resolver.TAG}: Instant gallery copy failed: $t")
                        Toast.makeText(act, "Failed to load image: ${t.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Activity.onActivityResult hook failed: $t")
        }

        // Primary swap: MsgrQuicksnapCapturePreparerImpl.A00 (BEFORE Messenger renders frame + corner-arc caption!)
        try {
            val prepCls = XposedHelpers.findClass(CAPTURE_PREPARER, cl)
            XposedBridge.hookAllMethods(prepCls, "A00", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                    val src = pendingGalleryFile ?: return
                    if (System.currentTimeMillis() - pendingSince > PENDING_TTL_MS) {
                        pendingGalleryFile = null
                        clearGalleryPreview()
                        return
                    }
                    val sdA = param.args.firstOrNull() ?: return
                    try {
                        val list = XposedHelpers.callMethod(sdA, "Fz9") as? Iterable<*> ?: return
                        var swapped = false
                        for (rck in list) {
                            if (rck == null) continue
                            val uri = objField(rck, "A01") as? Uri ?: continue
                            val path = uri.path ?: continue
                            val rawFile = File(path)
                            if (swapUploadFile(rawFile, src)) {
                                swapped = true
                                XposedBridge.log("${Resolver.TAG}: replaced Instant preparer input ${rawFile.name} with gallery photo (caption & frame preserved)")
                            }
                        }
                        if (swapped) {
                            pendingGalleryFile = null
                            clearGalleryPreview()
                            toastMain("Instant prepared from gallery photo")
                        }
                    } catch (t: Throwable) {
                        XposedBridge.log("${Resolver.TAG}: preparer swap failed: $t")
                    }
                }
            })
            XposedBridge.log("${Resolver.TAG}: [messenger] hooked Instants capture preparer")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapCapturePreparerImpl hook failed: $t")
        }

        // Fallback swap: MsgrQuicksnapUploadStep.A00 (only if preparer did not consume pendingGalleryFile)
        try {
            val upCls = XposedHelpers.findClass(UPLOAD_STEP, cl)
            XposedBridge.hookAllMethods(upCls, "A00", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                    val src = pendingGalleryFile ?: return
                    if (System.currentTimeMillis() - pendingSince > PENDING_TTL_MS) {
                        pendingGalleryFile = null
                        clearGalleryPreview()
                        return
                    }
                    val target = findUploadFile(param.args) ?: return
                    try {
                        if (swapUploadFile(target, src)) {
                            pendingGalleryFile = null
                            clearGalleryPreview()
                            XposedBridge.log("${Resolver.TAG}: replaced Instant upload file ${target.name} with gallery photo")
                            toastMain("Instant sent from gallery photo")
                        } else {
                            XposedBridge.log("${Resolver.TAG}: upload file ${target.name} is not a photo, left untouched")
                        }
                    } catch (t: Throwable) {
                        XposedBridge.log("${Resolver.TAG}: replacing upload file failed: $t")
                    }
                }
            })
            XposedBridge.log("${Resolver.TAG}: [messenger] hooked Instants upload step")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapUploadStep hook failed: $t")
        }

        // Capture caption from MsgrQuicksnapCornerArcCaptionView.A08(String)
        try {
            val capCls = XposedHelpers.findClass(CAPTION_VIEW, cl)
            XposedBridge.hookAllMethods(capCls, "A08", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    captionViewRef = WeakReference(param.thisObject)
                    val s = param.args.firstOrNull() as? String ?: return
                    if (s.isNotBlank()) {
                        savedCaption = s
                        savedCaptionSince = System.currentTimeMillis()
                    }
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapCornerArcCaptionView hook failed: $t")
        }

        // Preserve caption at GraphQL publish time (X.Qkv.A01 = caption) if Messenger cleared it
        try {
            val pubCls = XposedHelpers.findClass(PUBLISH_REMOTE, cl)
            XposedBridge.hookAllMethods(pubCls, "A01", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                    val qkv = param.args.firstOrNull() ?: return
                    try {
                        val f = qkv.javaClass.getDeclaredField("A01")
                        f.isAccessible = true
                        val existing = f.get(qkv) as? String
                        val cap = savedCaption?.takeIf {
                            it.isNotBlank() && System.currentTimeMillis() - savedCaptionSince <= PENDING_TTL_MS
                        }
                        XposedBridge.log("${Resolver.TAG}: quicksnap publish existingCaption=$existing savedCaption=$cap")
                        if (existing.isNullOrBlank() && cap != null) {
                            f.set(qkv, cap)
                            XposedBridge.log("${Resolver.TAG}: restored Instant caption at publish: $cap")
                        }
                        savedCaption = null
                    } catch (_: Throwable) {
                    }
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapSendPublishRemoteDataSourceImpl hook failed: $t")
        }
    }

    private fun watchComposerCaption(root: ViewGroup) {
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                val et = findCaptionEditText(root) ?: return@postDelayed
                if (et.getTag(0x47530001) != null) return@postDelayed
                et.setTag(0x47530001, true)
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
                    captionViewRef?.get()?.let { cv ->
                        XposedHelpers.callMethod(cv, "A08", cap)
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

    private fun showGalleryPreview(file: File) {
        Handler(Looper.getMainLooper()).post {
            try {
                val root = composerRootRef?.get() ?: return@post
                val camView = findCameraPreviewView(root) ?: return@post
                val parent = camView.parent as? ViewGroup ?: return@post

                // Decode a screen-sized preview bitmap with EXIF rotation
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                val targetW = camView.width.coerceAtLeast(720)
                val targetH = camView.height.coerceAtLeast(720)
                var sample = 1
                while (opts.outWidth / (sample * 2) >= targetW && opts.outHeight / (sample * 2) >= targetH) sample *= 2
                var bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: return@post
                val rot = exifRotation(file)
                if (rot != 0f) {
                    val m = Matrix().apply { postRotate(rot) }
                    bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                }

                val existing = parent.findViewWithTag<ImageView>(GALLERY_PREVIEW_TAG)
                if (existing != null) {
                    existing.setImageBitmap(bmp)
                    existing.visibility = View.VISIBLE
                    return@post
                }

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
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: showGalleryPreview failed: $t")
            }
        }
    }

    private fun clearGalleryPreview() {
        Handler(Looper.getMainLooper()).post {
            try {
                val root = composerRootRef?.get() ?: return@post
                val preview = root.findViewWithTag<View>(GALLERY_PREVIEW_TAG) ?: return@post
                (preview.parent as? ViewGroup)?.removeView(preview)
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
        fun isSends(f: File) = f.path.contains("/sends/")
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

        // Render Messenger's native corner-arc caption drawable (MsgrQuicksnapCornerArcCaptionView.A06) onto the gallery photo
        try {
            val capView = captionViewRef?.get()
            val qqt = if (capView != null) objField(capView, "A06") as? Drawable else null
            val cap = savedCaption?.takeIf {
                it.isNotBlank() && System.currentTimeMillis() - savedCaptionSince <= PENDING_TTL_MS
            }
            if (qqt != null && cap != null) {
                val prevBounds = Rect(qqt.bounds)
                val prevText = stringField(qqt, "A06")
                val f9 = try { qqt.javaClass.getDeclaredField("A09").apply { isAccessible = true } } catch (_: Throwable) { null }
                val fA = try { qqt.javaClass.getDeclaredField("A0A").apply { isAccessible = true } } catch (_: Throwable) { null }
                val prev9 = try { f9?.getBoolean(qqt) } catch (_: Throwable) { null }
                val prevA = try { fA?.getBoolean(qqt) } catch (_: Throwable) { null }
                try { f9?.setBoolean(qqt, false) } catch (_: Throwable) {}
                try { fA?.setBoolean(qqt, false) } catch (_: Throwable) {}
                XposedHelpers.callMethod(qqt, "A0D", cap)
                val canvas = Canvas(outBmp)
                qqt.setBounds(0, 0, tw, th)
                qqt.draw(canvas)
                qqt.bounds = prevBounds
                if (prev9 != null) try { f9?.setBoolean(qqt, prev9) } catch (_: Throwable) {}
                if (prevA != null) try { fA?.setBoolean(qqt, prevA) } catch (_: Throwable) {}
                XposedHelpers.callMethod(qqt, "A0D", prevText ?: "")
                XposedBridge.log("${Resolver.TAG}: rendered clean corner-arc caption onto gallery photo: $cap")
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

    private fun installViewOnce(cl: ClassLoader) {
        for (fragName in listOf(EPHEMERAL_FRAG, MEDIA_VIEW_FRAG)) {
            try {
                val cls = XposedHelpers.findClass(fragName, cl)
                XposedBridge.hookAllMethods(cls, "onCreate", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
                        ephemeralActive = true
                        bestEphemeralBitmap = null
                        bestEphemeralArea = 0L
                        lastEphemeralVideoUrl = null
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
                        if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
                        ephemeralActive = true
                        val frag = param.thisObject
                        val root = getOverlayRoot(frag) ?: return
                        if (root.findViewWithTag<View>(EPHEMERAL_BTN_TAG) != null) return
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
            }
        }

        // Fallback: capture video data sources (HeroPlayer/ExoPlayer opens decrypted MP4 files via FileInputStream/RandomAccessFile/PFD)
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

        // Fallback: largest real photo bitmap drawn while viewer is active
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

    private val inMp4Check = ThreadLocal<Boolean>()

    private fun captureMp4IfValid(f: File) {
        if (inMp4Check.get() == true) return
        inMp4Check.set(true)
        try {
            if (f.name == "gsf_vo_video.mp4" || f.name == "gsf_instant_pick.bin") return
            if (!f.exists() || !f.isFile) return
            val len = f.length()
            if (len < 30_000L || len > 150_000_000L) return
            val hdr = ByteArray(12)
            RandomAccessFile(f, "r").use { raf ->
                if (raf.read(hdr) < 12) return
            }
            // ISO Base Media / MP4 magic: bytes 4..7 == "ftyp"
            if (hdr[4] == 'f'.code.toByte() && hdr[5] == 't'.code.toByte() && hdr[6] == 'y'.code.toByte() && hdr[7] == 'p'.code.toByte()) {
                val ctx = appContext
                if (ctx != null) {
                    val copy = File(ctx.cacheDir, "gsf_vo_video.mp4")
                    if (copy.length() != len) {
                        f.copyTo(copy, overwrite = true)
                    }
                    lastEphemeralVideoUrl = copy.absolutePath
                } else {
                    lastEphemeralVideoUrl = f.absolutePath
                }
                XposedBridge.log("${Resolver.TAG}: captured view-once MP4 (${len}B) from ${f.name}")
            }
        } catch (_: Throwable) {
        } finally {
            inMp4Check.set(false)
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
        val cands = ArrayList<Cand>()
        val seen = IdentityHashMap<Any, Boolean>()

        // 1. MediaViewFragment holds MediaMessageItem in A0j / A0i / A0h, or inside A0g (X.6iZ).A02
        val items = ArrayList<Any>()
        for (fieldName in listOf("A0j", "A0i", "A0h")) {
            objField(frag, fieldName)?.let { items.add(it) }
        }
        if (items.isEmpty()) {
            val holder = objField(frag, "A0g")
            val list = if (holder != null) objField(holder, "A02") as? Iterable<*> else null
            if (list != null) {
                for (it in list) if (it != null) items.add(it)
            }
        }
        for (item in items) {
            var itemIsVideo = false
            for (resMethod in listOf("CBW", "DOp")) {
                try {
                    val res = XposedHelpers.callMethod(item, resMethod)
                    if (res != null) {
                        if (objField(res, "A0R")?.toString()?.contains("VIDEO", ignoreCase = true) == true) {
                            itemIsVideo = true
                        }
                        walkMediaResource(res, itemIsVideo, cands)
                    }
                } catch (_: Throwable) {
                }
            }
            for (uriMethod in listOf("Bwu", "DIB")) {
                try {
                    val uri = XposedHelpers.callMethod(item, uriMethod) as? Uri
                    val s = uri?.toString()
                    if (s != null && isUrlOrPath(s)) {
                        val isVid = itemIsVideo || s.substringBefore('?').lowercase().endsWith(".mp4")
                        cands.add(Cand(s, 3_000_000L, isVid))
                    }
                } catch (_: Throwable) {
                }
            }
            try {
                val msg = XposedHelpers.callMethod(item, "CDk")
                if (msg != null) walkMessageAttachments(msg, cands, seen)
            } catch (_: Throwable) {
            }
            // Fallback: walk the MediaMessageItem implementation itself for any Uri/File/URL fields
            walkAttachment(item, 0, itemIsVideo, cands, seen)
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

        // 3. Fallback video source captured from MediaPlayer / MediaExtractor / MediaMetadataRetriever
        lastEphemeralVideoUrl?.let { v ->
            cands.add(Cand(v, 500_000L, true))
        }

        XposedBridge.log(
            "${Resolver.TAG}: view-once frag=${frag.javaClass.simpleName} items=${items.size} candidates=" +
                cands.joinToString(" | ") { "${if (it.video) "V" else "I"}:${it.score}:${it.value.take(120)}" },
        )

        cands.filter { it.video }.maxByOrNull { it.score }?.let { return "VIDEO::" + it.value }
        cands.filter { !it.video }.maxByOrNull { it.score }?.let { return it.value }
        return null
    }

    private fun walkMediaResource(res: Any, isVideoHint: Boolean, out: MutableList<Cand>) {
        // MediaResource has Uri fields A0D..A0H (A0E is typically the main media URI)
        for (fn in listOf("A0E", "A0D", "A0F", "A0G", "A0H")) {
            val u = objField(res, fn) as? Uri ?: continue
            val s = u.toString()
            if (!isUrlOrPath(s)) continue
            val isVid = isVideoHint || s.substringBefore('?').lowercase().endsWith(".mp4")
            out.add(Cand(s, if (fn == "A0E") 2_000_000L else 1_000_000L, isVid))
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
            val w = intField(o, "A00")
            val h = intField(o, "A01")
            val u = stringField(o, "A02")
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

    private fun objField(o: Any, name: String): Any? = try {
        val f = o.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.get(o)
    } catch (_: Throwable) {
        null
    }

    private fun intField(o: Any, name: String): Int = try {
        val f = o.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.getInt(o)
    } catch (_: Throwable) {
        0
    }

    private fun stringField(o: Any, name: String): String? = objField(o, name) as? String

    private fun toastMain(msg: String) {
        val ctx = appContext ?: return
        Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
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

        val btn = ImageButton(ctx).apply {
            tag = viewTag
            setImageResource(android.R.drawable.stat_sys_download)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x99000000.toInt())
            }
            setPadding(px(10), px(10), px(10), px(10))
            setOnClickListener {
                val url = try { urlProvider() } catch (_: Throwable) { null }
                val bmp = if (url == null) bitmapProvider() else null
                if (url == null && bmp == null) {
                    Toast.makeText(ctx, "No media found yet", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                Toast.makeText(ctx, "Downloading...", Toast.LENGTH_SHORT).show()
                if (url != null) {
                    downloadAndSave(ctx.applicationContext, url)
                } else if (bmp != null) {
                    saveBitmap(ctx.applicationContext, bmp)
                }
            }
        }

        val lp = FrameLayout.LayoutParams(px(44), px(44), Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = px(40)
            marginEnd = px(16)
        }
        root.addView(btn, lp)
    }

    private fun addUploadButton(root: ViewGroup) {
        val ctx = root.context
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val btn = ImageButton(ctx).apply {
            tag = UPLOAD_BTN_TAG
            setImageResource(android.R.drawable.ic_menu_gallery)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x99000000.toInt())
            }
            setPadding(px(10), px(10), px(10), px(10))
            setOnClickListener {
                try {
                    captureCurrentCaption()
                    val act = findActivity(ctx)
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "image/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                    if (act != null) {
                        act.startActivityForResult(intent, REQ_PICK_INSTANT)
                    } else {
                        Toast.makeText(ctx, "No Activity context", Toast.LENGTH_SHORT).show()
                    }
                } catch (t: Throwable) {
                    XposedBridge.log("${Resolver.TAG}: Instant gallery launch failed: $t")
                    Toast.makeText(ctx, "Failed to open gallery: ${t.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val lp = FrameLayout.LayoutParams(px(44), px(44), Gravity.BOTTOM or Gravity.START).apply {
            bottomMargin = px(40)
            marginStart = px(16)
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
                    Toast.makeText(ctx, "Saved $name", Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: Bitmap save failed: $t")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(ctx, "Save failed: ${t.message}", Toast.LENGTH_SHORT).show()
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
                    Toast.makeText(ctx, "Saved $name", Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: Download failed: $t")
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(ctx, "Download failed: ${t.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
