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
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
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
import java.io.FileOutputStream
import java.io.InputStream
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.net.URL
import java.util.IdentityHashMap

object MessengerInstants {
    private const val VIEWER_FRAG = "com.facebook.messaging.quicksnap.consumption.viewer.MsgrQuicksnapViewerFragment"
    private const val COMPOSER_FRAG = "com.facebook.messaging.quicksnap.creation.composer.MsgrQuicksnapComposerFragment"
    private const val UPLOAD_STEP = "com.facebook.messaging.quicksnap.creation.engine.steps.MsgrQuicksnapUploadStep"
    private const val MEDIA_MODEL = "com.facebook.messaging.quicksnap.data.model.MsgrQuicksnapMedia"
    private const val EPHEMERAL_FRAG = "com.facebook.messaging.media.ephemeralmedia.viewer.EphemeralMediaViewerFragment"
    private const val BTN_TAG = "gsf_instants_dl"
    private const val EPHEMERAL_BTN_TAG = "gsf_ephemeral_dl"
    private const val UPLOAD_BTN_TAG = "gsf_instants_ul"
    private const val REQ_PICK_INSTANT = 0x4753 // "GS"
    private const val PENDING_TTL_MS = 10 * 60 * 1000L

    @Volatile
    private var lastMediaUrl: String? = null

    @Volatile
    private var ephemeralActive = false

    /** Largest real photo bitmap drawn while the View-Once viewer is open (fallback when no URL is found). */
    @Volatile
    private var bestEphemeralBitmap: Bitmap? = null

    @Volatile
    private var bestEphemeralArea = 0L

    @Volatile
    private var pendingGalleryFile: File? = null

    @Volatile
    private var pendingSince = 0L

    @Volatile
    private var appContext: Context? = null

    fun install(lpparam: XC_LoadPackage.LoadPackageParam, @Suppress("UNUSED_PARAMETER") modulePath: String) {
        val cl = lpparam.classLoader

        installInstantsDownload(cl)
        installInstantsUpload(cl)
        installViewOnce(cl)
    }

    // ------------------------------------------------------------------------------------------
    // Instants: download
    // ------------------------------------------------------------------------------------------

    private fun installInstantsDownload(cl: ClassLoader) {
        try {
            val mediaCls = XposedHelpers.findClass(MEDIA_MODEL, cl)
            XposedBridge.hookAllConstructors(mediaCls, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_DOWNLOAD)) return
                    val url = extractUrl(param.thisObject)
                    if (url != null) lastMediaUrl = url
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapMedia hook failed: $t")
        }

        try {
            val fragCls = XposedHelpers.findClass(VIEWER_FRAG, cl)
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
                        urlProvider = { lastMediaUrl ?: extractUrlDeep(frag, 2) },
                        bitmapProvider = { null },
                    )
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapViewerFragment hook failed: $t")
        }
    }

    // ------------------------------------------------------------------------------------------
    // Instants: upload a gallery photo.
    //
    // Messenger's own pipeline writes the captured photo to <cask>/sends/<name>.jpg and then hands
    // that java.io.File (wrapped in a Function0) to MsgrQuicksnapUploadStep.A00 which uploads it.
    // We do not touch the capture at all: right before the upload starts we overwrite that file's
    // content with the picked gallery photo (cropped/scaled to the same dimensions so every piece of
    // metadata Messenger recorded for the card stays valid).
    // ------------------------------------------------------------------------------------------

    private fun installInstantsUpload(cl: ClassLoader) {
        // Button in the Instants camera/composer
        try {
            val compCls = XposedHelpers.findClass(COMPOSER_FRAG, cl)
            XposedBridge.hookAllMethods(compCls, "onViewCreated", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                    val root = getOverlayRoot(param.thisObject)
                        ?: (param.args.firstOrNull() as? ViewGroup)
                        ?: return
                    appContext = root.context.applicationContext
                    if (root.findViewWithTag<View>(UPLOAD_BTN_TAG) != null) return
                    addUploadButton(root)
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapComposerFragment hook failed: $t")
        }

        // Gallery picker result (the composer fragment does not override onActivityResult)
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
                        Toast.makeText(act, "Gallery photo selected — take the Instant as usual to send it", Toast.LENGTH_LONG).show()
                    } catch (t: Throwable) {
                        XposedBridge.log("${Resolver.TAG}: Instant gallery copy failed: $t")
                        Toast.makeText(act, "Failed to load image: ${t.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Activity.onActivityResult hook failed: $t")
        }

        // The actual upload: swap the file that is about to be uploaded
        try {
            val upCls = XposedHelpers.findClass(UPLOAD_STEP, cl)
            XposedBridge.hookAllMethods(upCls, "A00", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                    val src = pendingGalleryFile ?: return
                    if (System.currentTimeMillis() - pendingSince > PENDING_TTL_MS) {
                        pendingGalleryFile = null
                        return
                    }
                    val target = findUploadFile(param.args) ?: return
                    try {
                        if (swapUploadFile(target, src)) {
                            pendingGalleryFile = null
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
    }

    /** Finds the java.io.File under .../sends/ among the upload call arguments (or inside their wrappers). */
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

    /** Overwrites [target] (a camera JPEG Messenger is about to upload) with the gallery image [src]. */
    private fun swapUploadFile(target: File, src: File): Boolean {
        if (!target.exists()) return false

        val tb = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(target.absolutePath, tb)
        if (tb.outWidth <= 0 || tb.outHeight <= 0) return false // video or unreadable: do not touch

        // Dimensions as displayed (honour the camera file's EXIF rotation)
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

        // Center-crop to the aspect ratio of the camera photo, then scale to its exact size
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

        FileOutputStream(target, false).use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 95, out)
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
    // View-Once photos / videos in chat
    //
    // EphemeralMediaViewerFragment receives the chat Message in its arguments ("message_key").
    // The Message's Attachment list holds the real media: ImageData -> ImageUrl(width,height,url)
    // and VideoData -> Uris. We read those directly (original = largest image / the video source).
    // If the message holds no usable URL we fall back to the largest photo bitmap the viewer drew.
    // ------------------------------------------------------------------------------------------

    private fun installViewOnce(cl: ClassLoader) {
        try {
            val cls = XposedHelpers.findClass(EPHEMERAL_FRAG, cl)
            XposedBridge.hookAllMethods(cls, "onCreate", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
                    ephemeralActive = true
                    bestEphemeralBitmap = null
                    bestEphemeralArea = 0L
                }
            })
            XposedBridge.hookAllMethods(cls, "onDismiss", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    ephemeralActive = false
                }
            })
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
                        urlProvider = { pickEphemeralUrl(frag) },
                        bitmapProvider = { bestEphemeralBitmap },
                    )
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: EphemeralMediaViewerFragment hook failed: $t")
        }

        // Fallback source: the photo the viewer actually draws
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

    private fun considerBitmap(bmp: Bitmap) {
        try {
            if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
            if (bmp.isRecycled) return
            val area = bmp.width.toLong() * bmp.height.toLong()
            if (area < 160_000L || area > 40_000_000L || area <= bestEphemeralArea) return
            // ignore a full-screen composite (the "frame"): the real photo is never drawn at exact screen size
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
    private fun pickEphemeralUrl(frag: Any): String? {
        try {
            val args = XposedHelpers.callMethod(frag, "getArguments") as? Bundle ?: return null
            args.classLoader = frag.javaClass.classLoader
            val msg = args.getParcelable<android.os.Parcelable>("message_key") ?: return null
            val cands = ArrayList<Cand>()
            val seen = IdentityHashMap<Any, Boolean>()

            // Find the Attachment list inside the Message (do not walk sender/profile data)
            var attachmentsFound = false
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
                                attachmentsFound = true
                                for (a in v) walkAttachment(a, 0, false, cands, seen)
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
                c = c.superclass
            }

            XposedBridge.log(
                "${Resolver.TAG}: view-once attachments=$attachmentsFound candidates=" +
                    cands.joinToString(" | ") { "${if (it.video) "V" else "I"}:${it.score}:${it.value.take(120)}" },
            )

            cands.filter { it.video }.maxByOrNull { it.score }?.let { return it.value }
            cands.filter { !it.video }.maxByOrNull { it.score }?.let { return it.value }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: pickEphemeralUrl failed: $t")
        }
        return null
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
                if (s.startsWith("http") || s.startsWith("file:") || s.startsWith("content:")) {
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
            if (u != null && (u.startsWith("http") || u.startsWith("file:"))) {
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

    private fun intField(o: Any, name: String): Int = try {
        val f = o.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.getInt(o)
    } catch (_: Throwable) {
        0
    }

    private fun stringField(o: Any, name: String): String? = try {
        val f = o.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.get(o) as? String
    } catch (_: Throwable) {
        null
    }

    // ------------------------------------------------------------------------------------------
    // Shared helpers
    // ------------------------------------------------------------------------------------------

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

    private fun isOriginalMediaUrl(u: String): Boolean {
        if (!u.startsWith("http://") && !u.startsWith("https://") && !u.startsWith("file://") && !u.startsWith("/")) return false
        val l = u.lowercase()
        if (l.contains("profile") || l.contains("avatar") || l.contains("emoji") || l.contains("sticker")) return false
        return true
    }

    private fun extractUrlDeep(obj: Any?, depth: Int): String? {
        if (obj == null || depth < 0) return null
        extractUrl(obj)?.let { return it }
        if (depth == 0) return null
        for (f in obj.javaClass.declaredFields) {
            try {
                f.isAccessible = true
                val v = f.get(obj) ?: continue
                if (v is String || v is Number || v is Boolean || v is View || v is Context) continue
                val found = extractUrlDeep(v, depth - 1)
                if (found != null) return found
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun extractUrl(obj: Any?): String? {
        if (obj == null) return null
        val candidates = mutableListOf<String>()
        for (f in obj.javaClass.declaredFields) {
            try {
                f.isAccessible = true
                val v = f.get(obj) ?: continue
                val s = when (v) {
                    is String -> v
                    is Uri -> v.toString()
                    is File -> if (v.exists() && v.length() > 4096) v.absolutePath else null
                    else -> null
                } ?: continue
                if (isOriginalMediaUrl(s)) candidates.add(s)
            } catch (_: Throwable) {
            }
        }
        return candidates.firstOrNull { u ->
            val l = u.lowercase()
            (l.contains(".jpg") || l.contains(".jpeg") || l.contains(".mp4")) &&
                !l.contains("thumb") && !l.contains("preview") && !l.contains("frame") && !l.contains("overlay")
        } ?: candidates.firstOrNull { u ->
            val l = u.lowercase()
            !l.contains("thumb") && !l.contains("preview") && !l.contains("frame") && !l.contains("overlay") && !l.contains(".png")
        } ?: candidates.firstOrNull()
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

    private fun downloadAndSave(ctx: Context, source: String) {
        Thread {
            try {
                val isVideo = source.substringBefore('?').contains(".mp4", ignoreCase = true)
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
