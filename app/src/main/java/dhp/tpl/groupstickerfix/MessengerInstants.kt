package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.Dialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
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
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

object MessengerInstants {
    private const val VIEWER_FRAG = "com.facebook.messaging.quicksnap.consumption.viewer.MsgrQuicksnapViewerFragment"
    private const val COMPOSER_FRAG = "com.facebook.messaging.quicksnap.creation.composer.MsgrQuicksnapComposerFragment"
    private const val MEDIA_MODEL = "com.facebook.messaging.quicksnap.data.model.MsgrQuicksnapMedia"
    private const val EPHEMERAL_FRAG = "com.facebook.messaging.media.ephemeralmedia.viewer.EphemeralMediaViewerFragment"
    private const val MEDIA_VIEW_FRAG = "com.facebook.messaging.media.viewer.fragment.mediaview.MediaViewFragment"
    private const val IMAGE_REQ_BUILDER = "com.facebook.imagepipeline.request.ImageRequestBuilder"
    private const val BTN_TAG = "gsf_instants_dl"
    private const val EPHEMERAL_BTN_TAG = "gsf_ephemeral_dl"
    private const val UPLOAD_BTN_TAG = "gsf_instants_ul"
    private const val REQ_PICK_INSTANT = 0x4753 // "GS"

    @Volatile
    private var lastMediaUrl: String? = null

    @Volatile
    private var lastEphemeralUrl: String? = null

    @Volatile
    private var ephemeralActive = false

    @Volatile
    private var pendingGalleryFile: File? = null

    fun install(lpparam: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        val cl = lpparam.classLoader

        // 1. Instants media model: capture original photo/video URL (avoiding frame/overlay/preview)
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

        // 2. Capture original View-Once image & video URLs while EphemeralMediaViewerFragment is open
        try {
            val irbCls = XposedHelpers.findClass(IMAGE_REQ_BUILDER, cl)
            XposedBridge.hookAllMethods(irbCls, "newBuilderWithSource", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ephemeralActive || !HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
                    val uri = param.args.firstOrNull() as? Uri ?: return
                    val s = uri.toString()
                    if (isOriginalMediaUrl(s)) lastEphemeralUrl = s
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: ImageRequestBuilder hook failed: $t")
        }

        try {
            XposedBridge.hookAllMethods(MediaPlayer::class.java, "setDataSource", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!ephemeralActive || !HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
                    for (arg in param.args) {
                        when (arg) {
                            is String -> if (arg.startsWith("http") || arg.startsWith("file") || arg.startsWith("/")) lastEphemeralUrl = arg
                            is Uri -> lastEphemeralUrl = arg.toString()
                        }
                    }
                }
            })
        } catch (_: Throwable) {
        }

        // 3. View-Once viewer UI (EphemeralMediaViewerFragment is a DialogFragment -> attach to dialog decorView)
        for (fragName in listOf(EPHEMERAL_FRAG, MEDIA_VIEW_FRAG)) {
            try {
                val cls = XposedHelpers.findClass(fragName, cl)
                XposedBridge.hookAllMethods(cls, "onResume", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD)) return
                        if (fragName == EPHEMERAL_FRAG) ephemeralActive = true
                        val root = getOverlayRoot(param.thisObject) ?: return
                        if (root.findViewWithTag<View>(EPHEMERAL_BTN_TAG) != null) return
                        addDownloadButton(root, EPHEMERAL_BTN_TAG) { lastEphemeralUrl }
                    }
                })
                if (fragName == EPHEMERAL_FRAG) {
                    XposedBridge.hookAllMethods(cls, "onDismiss", object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            ephemeralActive = false
                        }
                    })
                }
            } catch (t: Throwable) {
                XposedBridge.log("${Resolver.TAG}: $fragName hook failed: $t")
            }
        }

        // 4. Instants viewer UI
        try {
            val fragCls = XposedHelpers.findClass(VIEWER_FRAG, cl)
            XposedBridge.hookAllMethods(fragCls, "onViewCreated", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_DOWNLOAD)) return
                    val root = getOverlayRoot(param.thisObject)
                        ?: (param.args.firstOrNull() as? ViewGroup)
                        ?: return
                    if (root.findViewWithTag<View>(BTN_TAG) != null) return
                    addDownloadButton(root, BTN_TAG) { lastMediaUrl }
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapViewerFragment hook failed: $t")
        }

        // 5. Instants composer: gallery upload button + BitmapFactory/DexKit capture injection
        try {
            val compCls = XposedHelpers.findClass(COMPOSER_FRAG, cl)
            XposedBridge.hookAllMethods(compCls, "onViewCreated", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                    val root = getOverlayRoot(param.thisObject)
                        ?: (param.args.firstOrNull() as? ViewGroup)
                        ?: return
                    if (root.findViewWithTag<View>(UPLOAD_BTN_TAG) != null) return
                    addUploadButton(param.thisObject, root)
                }
            })
            XposedBridge.hookAllMethods(compCls, "onActivityResult", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val req = param.args.getOrNull(0) as? Int ?: return
                    val res = param.args.getOrNull(1) as? Int ?: return
                    val data = param.args.getOrNull(2) as? Intent
                    if (req != REQ_PICK_INSTANT || res != Activity.RESULT_OK) return
                    param.result = null
                    val uri = data?.data ?: return
                    val ctx = (XposedHelpers.callMethod(param.thisObject, "getContext") as? Context) ?: return
                    try {
                        val outFile = File(ctx.cacheDir, "gsf_instant_pick.jpg")
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            outFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        pendingGalleryFile = outFile
                        Toast.makeText(ctx, "Gallery photo ready — tap Capture", Toast.LENGTH_SHORT).show()
                    } catch (t: Throwable) {
                        XposedBridge.log("${Resolver.TAG}: Instant gallery copy failed: $t")
                        Toast.makeText(ctx, "Failed to load image: ${t.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            })
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: MsgrQuicksnapComposerFragment hook failed: $t")
        }

        // Intercept BitmapFactory.decodeByteArray / decodeFile when pendingGalleryFile is armed
        try {
            XposedBridge.hookAllMethods(BitmapFactory::class.java, "decodeByteArray", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val file = pendingGalleryFile ?: return
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                    pendingGalleryFile = null
                    val bmp = BitmapFactory.decodeFile(file.absolutePath)
                    if (bmp != null) param.result = bmp
                }
            })
            XposedBridge.hookAllMethods(BitmapFactory::class.java, "decodeFile", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val file = pendingGalleryFile ?: return
                    val path = param.args.firstOrNull() as? String ?: return
                    if (path == file.absolutePath) return
                    if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                    pendingGalleryFile = null
                    param.args[0] = file.absolutePath
                }
            })
        } catch (_: Throwable) {
        }

        // Also resolve the obfuscated onPhotoCaptureFinished coroutine via DexKit to swap File/String/Uri args
        try {
            Resolver.resolve(lpparam, modulePath, Resolver.ANY, "instants_capture") { bridge ->
                bridge.findMethod {
                    matcher {
                        usingStrings("onPhotoCaptureFinished")
                    }
                }
            }?.forEach { method ->
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.MESSENGER_INSTANTS_UPLOAD)) return
                        val file = pendingGalleryFile ?: return
                        pendingGalleryFile = null
                        for (i in param.args.indices) {
                            when (param.args[i]) {
                                is File -> param.args[i] = file
                                is String -> param.args[i] = file.absolutePath
                                is Uri -> param.args[i] = Uri.fromFile(file)
                                is Bitmap -> param.args[i] = BitmapFactory.decodeFile(file.absolutePath)
                            }
                        }
                    }
                })
            }
        } catch (_: Throwable) {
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

    private fun isOriginalMediaUrl(u: String): Boolean {
        if (!u.startsWith("http://") && !u.startsWith("https://") && !u.startsWith("file://")) return false
        val l = u.lowercase()
        if (l.contains("profile") || l.contains("avatar") || l.contains("emoji") || l.contains("sticker")) return false
        return true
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
                    else -> null
                } ?: continue
                if (s.startsWith("http://") || s.startsWith("https://") || s.startsWith("file://") || s.startsWith("/")) {
                    candidates.add(s)
                }
            } catch (_: Throwable) {
            }
        }
        // Prefer original photo/video (.jpg/.mp4) over frame/overlay/preview/thumb (.png/.webp)
        return candidates.firstOrNull { u ->
            val l = u.lowercase()
            (l.contains(".jpg") || l.contains(".jpeg") || l.contains(".mp4")) &&
                !l.contains("thumb") && !l.contains("preview") && !l.contains("frame") && !l.contains("overlay")
        } ?: candidates.firstOrNull { u ->
            val l = u.lowercase()
            !l.contains("thumb") && !l.contains("preview") && !l.contains("frame") && !l.contains("overlay") && !l.contains(".png")
        } ?: candidates.firstOrNull()
    }

    private fun addDownloadButton(root: ViewGroup, viewTag: String, urlProvider: () -> String?) {
        val ctx = root.context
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
                val url = urlProvider()
                if (url == null) {
                    Toast.makeText(ctx, "No media found yet", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                Toast.makeText(ctx, "Downloading...", Toast.LENGTH_SHORT).show()
                downloadAndSave(ctx.applicationContext, url)
            }
        }

        val lp = FrameLayout.LayoutParams(px(44), px(44), Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = px(40)
            marginEnd = px(16)
        }
        root.addView(btn, lp)
    }

    private fun addUploadButton(fragment: Any, root: ViewGroup) {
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
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "image/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                    XposedHelpers.callMethod(fragment, "startActivityForResult", intent, REQ_PICK_INSTANT)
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

    private fun downloadAndSave(ctx: Context, source: String) {
        Thread {
            try {
                val isVideo = source.contains(".mp4", ignoreCase = true)
                val ext = if (isVideo) "mp4" else "jpg"
                val mime = if (isVideo) "video/mp4" else "image/jpeg"
                val name = "Media_${System.currentTimeMillis()}.$ext"

                val input: InputStream = if (source.startsWith("http://") || source.startsWith("https://")) {
                    val conn = (URL(source).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15000
                        readTimeout = 15000
                    }
                    conn.inputStream
                } else {
                    val path = if (source.startsWith("file://")) Uri.parse(source).path!! else source
                    File(path).inputStream()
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
