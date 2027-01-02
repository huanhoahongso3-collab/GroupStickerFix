package dhp.tpl.groupstickerfix

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Messenger Notes Photo Downloader: adds a "Save Photo" overlay button when viewing
 * someone else's Note that contains one or more photos (or GIFs).
 */
object MessengerNotes {
    private const val TAG = Resolver.TAG
    private const val NOTE_CLASS = "com.facebook.presence.api.model.Note"
    private const val PHOTO_ELEM_CLASS = "com.facebook.presence.status.data.model.StatusElementModel\$StatusPhotoElementModel"
    private const val GIF_ELEM_CLASS = "com.facebook.presence.status.data.model.StatusElementModel\$StatusGifElementModel"
    private const val GIF_META_CLASS = "com.facebook.presence.api.model.GIFMetadata"
    private const val LEGACY_VIEWER_CLASS = "com.facebook.presence.note.ui.consumption.StatusViewerBottomSheet"
    private const val BTN_TAG = "gsf_msgr_note_save_btn"

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var activeContainerRef: WeakReference<ViewGroup>? = null

    fun install(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        if (!HookPrefs.enabled(Prefs.MESSENGER_NOTES_DOWNLOAD)) return
        val cl = lp.classLoader

        // Resolve modern StatusViewerBottomSheetFragment via DexKit
        val viewerOvc = Resolver.resolve(lp, modulePath, 1, "msgr-note-viewer-ovc") { bridge ->
            bridge.findClass {
                matcher { usingStrings("mode_type", "shared_audience_text", "fetch_by_id_tap_ms") }
            }.findMethod {
                matcher {
                    name = "onViewCreated"
                    paramTypes("android.view.View", "android.os.Bundle")
                }
            }.take(1).ifEmpty { null }
        }?.singleOrNull()

        var hookedAny = false
        if (viewerOvc != null) {
            val viewerCls = viewerOvc.declaringClass
            XposedBridge.hookMethod(viewerOvc, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_NOTES_DOWNLOAD)) return
                    val fragment = param.thisObject ?: return
                    val root = param.args[0] as? View ?: return
                    onViewerCreated(fragment, root)
                }
            })
            try {
                XposedHelpers.findAndHookMethod(viewerCls, "onDestroyView", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        removeOverlayButton()
                    }
                })
            } catch (_: Throwable) {}
            XposedBridge.log("$TAG: [msgr-notes-dl] hooked ${viewerCls.name}.onViewCreated")
            hookedAny = true
        }

        // Also hook legacy StatusViewerBottomSheet if present
        val legacyCls = XposedHelpers.findClassIfExists(LEGACY_VIEWER_CLASS, cl)
        if (legacyCls != null) {
            try {
                XposedHelpers.findAndHookMethod(
                    legacyCls,
                    "onViewCreated",
                    View::class.java,
                    Bundle::class.java,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!HookPrefs.enabled(Prefs.MESSENGER_NOTES_DOWNLOAD)) return
                            val fragment = param.thisObject ?: return
                            val root = param.args[0] as? View ?: return
                            onViewerCreated(fragment, root)
                        }
                    }
                )
                XposedHelpers.findAndHookMethod(legacyCls, "onDestroyView", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        removeOverlayButton()
                    }
                })
                XposedBridge.log("$TAG: [msgr-notes-dl] hooked legacy StatusViewerBottomSheet")
                hookedAny = true
            } catch (_: Throwable) {}
        }

        if (!hookedAny) {
            XposedBridge.log("$TAG: [msgr-notes-dl] no Note viewer fragment found")
            PatchMonitor.reportFailure("Messenger Note Photo Download", Prefs.MESSENGER_NOTES_DOWNLOAD)
        }
    }

    private fun onViewerCreated(fragment: Any, rootView: View) {
        val args = try {
            XposedHelpers.callMethod(fragment, "getArguments") as? Bundle
        } catch (_: Throwable) {
            null
        }
        val mode = args?.getString("mode_type")
        if (mode == "self") return

        val note = findNoteObject(fragment, args)
        if (note == null) {
            XposedBridge.log("$TAG: [msgr-notes-dl] Note object not found on viewer")
            return
        }

        val urls = extractMediaUrls(note)
        XposedBridge.log("$TAG: [msgr-notes-dl] mode=$mode found ${urls.size} media URL(s): $urls")
        if (urls.isEmpty()) return

        // Post slightly to ensure BottomSheet Dialog window is attached
        rootView.post {
            attachOverlayButton(fragment, rootView, urls)
        }
    }

    private fun findNoteObject(fragment: Any, args: Bundle?): Any? {
        @Suppress("DEPRECATION")
        val fromArgs = args?.getParcelable<android.os.Parcelable>("note")
        if (fromArgs != null && fromArgs.javaClass.name == NOTE_CLASS) return fromArgs

        var c: Class<*>? = fragment.javaClass
        while (c != null) {
            for (f in c.declaredFields) {
                try {
                    f.isAccessible = true
                    val v = f.get(fragment) ?: continue
                    if (v.javaClass.name == NOTE_CLASS) return v
                    // Check Lazy<ViewModel> (e.g. StatusViewerViewModel)
                    val getVal = v.javaClass.methods.firstOrNull { it.name == "getValue" && it.parameterTypes.isEmpty() }
                    if (getVal != null) {
                        val inner = getVal.invoke(v)
                        if (inner != null) {
                            var vc: Class<*>? = inner.javaClass
                            while (vc != null) {
                                for (vf in vc.declaredFields) {
                                    if (vf.type.name == NOTE_CLASS) {
                                        vf.isAccessible = true
                                        val n = vf.get(inner)
                                        if (n != null) return n
                                    }
                                }
                                vc = vc.superclass
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
            c = c.superclass
        }
        return null
    }

    private fun extractMediaUrls(note: Any): List<String> {
        val urls = LinkedHashSet<String>()
        var c: Class<*>? = note.javaClass
        while (c != null) {
            for (f in c.declaredFields) {
                try {
                    f.isAccessible = true
                    val v = f.get(note) ?: continue
                    if (v is List<*>) {
                        for (item in v) {
                            if (item == null) continue
                            val clsName = item.javaClass.name
                            if (clsName == PHOTO_ELEM_CLASS || clsName == GIF_ELEM_CLASS) {
                                pickBestHttpsUrl(item)?.let { urls.add(it) }
                            }
                        }
                    } else if (v.javaClass.name == GIF_META_CLASS) {
                        for (gf in v.javaClass.declaredFields) {
                            if (gf.type == Uri::class.java) {
                                gf.isAccessible = true
                                val u = (gf.get(v) as? Uri)?.toString()
                                if (u != null && u.startsWith("https://")) urls.add(u)
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
            c = c.superclass
        }
        return urls.toList()
    }

    private fun pickBestHttpsUrl(elem: Any): String? {
        val candidates = ArrayList<String>()
        var c: Class<*>? = elem.javaClass
        while (c != null) {
            for (f in c.declaredFields) {
                if (f.type == String::class.java) {
                    try {
                        f.isAccessible = true
                        val s = f.get(elem) as? String ?: continue
                        if (s.startsWith("https://")) {
                            candidates.add(s)
                        }
                    } catch (_: Throwable) {}
                }
            }
            c = c.superclass
        }
        // If multiple URLs exist (e.g. preview vs full), prefer the first non-empty https URL
        return candidates.firstOrNull()
    }

    private fun attachOverlayButton(fragment: Any, rootView: View, urls: List<String>) {
        val container: ViewGroup = try {
            val dialog = try { XposedHelpers.callMethod(fragment, "getDialog") } catch (_: Throwable) { null }
            val win = if (dialog != null) XposedHelpers.callMethod(dialog, "getWindow") as? Window else null
            (win?.decorView as? ViewGroup)
                ?: (rootView.rootView as? ViewGroup)
                ?: (XposedHelpers.callMethod(fragment, "requireActivity") as Activity).findViewById(android.R.id.content)
        } catch (_: Throwable) {
            (rootView.rootView as? ViewGroup) ?: return
        }

        container.findViewWithTag<View>(BTN_TAG)?.let { (it.parent as? ViewGroup)?.removeView(it) }

        val ctx = container.context
        val dp = { v: Float ->
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()
        }
        val statusBarHeight = run {
            val resId = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else dp(28f)
        }

        val pal = M3Ui.palette(ctx, dark = true)
        val vi = Strings.isVietnamese(ctx)
        val btn = TextView(ctx).apply {
            tag = BTN_TAG
            text = Strings.noteSavePhoto(vi, urls.size)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant)
            elevation = dp(12f).toFloat()
            isClickable = true
            isFocusable = true
        }

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = statusBarHeight + dp(12f)
        }

        btn.setOnClickListener {
            downloadAll(ctx, btn, urls)
        }

        container.addView(btn, lp)
        activeContainerRef = WeakReference(container)
        XposedBridge.log("$TAG: [msgr-notes-dl] attached Save Photo button to ${container.javaClass.simpleName}")
    }

    private fun removeOverlayButton() {
        val container = activeContainerRef?.get() ?: return
        container.findViewWithTag<View>(BTN_TAG)?.let {
            (it.parent as? ViewGroup)?.removeView(it)
        }
    }

    private fun downloadAll(ctx: Context, btn: TextView, urls: List<String>) {
        val vi = Strings.isVietnamese(ctx)
        val origText = btn.text.toString()
        btn.isEnabled = false
        btn.text = Strings.saving(vi)

        executor.execute {
            var saved = 0
            var lastErr: Throwable? = null
            for (u in urls) {
                try {
                    saveImageUrl(ctx, u)
                    saved++
                } catch (t: Throwable) {
                    lastErr = t
                    XposedBridge.log("$TAG: [msgr-notes-dl] download failed for $u: $t")
                }
            }
            mainHandler.post {
                btn.isEnabled = true
                if (saved > 0) {
                    btn.text = Strings.savedCheck(vi)
                    Toast.makeText(ctx, Strings.noteSavedCount(vi, saved), Toast.LENGTH_SHORT).show()
                    mainHandler.postDelayed({ btn.text = origText }, 2000L)
                } else {
                    btn.text = origText
                    Toast.makeText(ctx, Strings.saveFailed(vi, lastErr?.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun saveImageUrl(ctx: Context, urlStr: String) {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw IllegalStateException("HTTP $code")
        }
        val contentType = conn.contentType?.lowercase() ?: ""
        val bytes = conn.inputStream.use { it.readBytes() }
        conn.disconnect()

        val (ext, mime) = when {
            contentType.contains("gif") || urlStr.contains(".gif", ignoreCase = true) -> "gif" to "image/gif"
            contentType.contains("png") || urlStr.contains(".png", ignoreCase = true) -> "png" to "image/png"
            contentType.contains("webp") || urlStr.contains(".webp", ignoreCase = true) -> "webp" to "image/webp"
            else -> "jpg" to "image/jpeg"
        }

        val name = "msgr_note_${System.currentTimeMillis()}.$ext"
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MessengerNotes")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
            ?: throw IllegalStateException("MediaStore insert returned null")
        resolver.openOutputStream(uri)?.use { it.write(bytes) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cv.clear()
            cv.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, cv, null, null)
        }
    }
}
