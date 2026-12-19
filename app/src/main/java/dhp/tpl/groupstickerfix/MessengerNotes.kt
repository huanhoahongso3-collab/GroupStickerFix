package dhp.tpl.groupstickerfix

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Messenger Notes: adds an overlay top button on both `StatusComposerFragment` (modern Notes UI)
 * and `NotesCreationFragment` (legacy Notes UI) to pick a custom GIF or video (auto-converted to GIF),
 * uploads it to Meta's `rupload.facebook.com/messenger_gif/`, and injects the resulting GIF into the Note.
 */
object MessengerNotes {
    private const val TAG = Resolver.TAG
    private const val NOTES_FRAGMENT = "com.facebook.presence.note.ui.creation.NotesCreationFragment"
    private const val GIF_METADATA = "com.facebook.presence.api.model.GIFMetadata"
    private const val STATUS_VM = "com.facebook.presence.status.creation.composer.viewmodel.StatusComposerViewModel"
    private const val STATUS_ELEM = "com.facebook.presence.status.data.model.StatusElementModel"
    private const val STATUS_GIF_ELEM = "com.facebook.presence.status.data.model.StatusElementModel\$StatusGifElementModel"
    private const val FB_USER_SESSION = "com.facebook.auth.usersession.FbUserSession"
    private const val VIEWER_CONTEXT = "com.facebook.auth.viewercontext.ViewerContext"
    private const val REQ_CUSTOM_GIF = 0x7E41
    private const val BTN_TAG = "gsf_msgr_notes_gif_btn"

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var activeFragmentRef: WeakReference<Any>? = null

    @Volatile
    private var activeIsStatusComposer: Boolean = false

    @Volatile
    private var activeButtonRef: WeakReference<TextView>? = null

    @Volatile
    private var activeContainerRef: WeakReference<ViewGroup>? = null

    @Volatile
    private var statusVmAddMethod: Method? = null

    fun install(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        if (!HookPrefs.enabled(Prefs.MESSENGER_NOTES_CUSTOM_GIF)) return
        val cl = lp.classLoader

        // 1. Modern Notes UI: StatusComposerFragment (obfuscated, resolved via DexKit)
        val statusFragOvc = Resolver.resolve(lp, modulePath, 1, "msgr-status-frag-ovc") { bridge ->
            bridge.findClass {
                matcher { usingStrings("StatusComposerFragment", "fbUserSession") }
            }.findMethod {
                matcher {
                    name = "onViewCreated"
                    paramTypes("android.view.View", "android.os.Bundle")
                }
            }.take(1).ifEmpty { null }
        }?.singleOrNull()

        // Find the add/set StatusElementModel method on StatusComposerViewModel (called right after StatusGifElementModel.<init>)
        statusVmAddMethod = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr-status-vm-add") { bridge ->
            bridge.findMethod {
                matcher {
                    usingStrings("status_gif_dropped", "StatusComposerViewModel")
                }
            }.flatMap { it.invokes }.filter {
                it.declaringClassName == STATUS_VM &&
                    it.returnTypeName == "void" &&
                    it.paramTypeNames == listOf(STATUS_ELEM)
            }.takeLast(1).ifEmpty { null }
        }?.singleOrNull()

        if (statusFragOvc != null) {
            val statusFragCls = statusFragOvc.declaringClass
            XposedBridge.hookMethod(statusFragOvc, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.MESSENGER_NOTES_CUSTOM_GIF)) return
                    val fragment = param.thisObject ?: return
                    XposedBridge.log("$TAG: [msgr-notes] StatusComposerFragment.onViewCreated")
                    attachOverlayButton(fragment, isStatusComposer = true)
                }
            })
            XposedHelpers.findAndHookMethod(statusFragCls, "onDestroyView", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    removeOverlayButton()
                }
            })
            XposedBridge.log("$TAG: [msgr-notes] hooked StatusComposerFragment (${statusFragCls.name}), addMethod=${statusVmAddMethod?.name}")
        } else {
            XposedBridge.log("$TAG: [msgr-notes] StatusComposerFragment not found")
        }

        // 2. Legacy Notes UI: NotesCreationFragment
        val fragClass = XposedHelpers.findClassIfExists(NOTES_FRAGMENT, cl)
        if (fragClass != null) {
            XposedHelpers.findAndHookMethod(
                fragClass,
                "onViewCreated",
                View::class.java,
                Bundle::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.MESSENGER_NOTES_CUSTOM_GIF)) return
                        val fragment = param.thisObject ?: return
                        XposedBridge.log("$TAG: [msgr-notes] NotesCreationFragment.onViewCreated")
                        attachOverlayButton(fragment, isStatusComposer = false)
                    }
                }
            )
            XposedHelpers.findAndHookMethod(fragClass, "onDestroyView", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    removeOverlayButton()
                }
            })
            XposedBridge.log("$TAG: [msgr-notes] hooked NotesCreationFragment")
        }

        if (statusFragOvc == null && fragClass == null) {
            PatchMonitor.reportFailure("Messenger Notes Custom GIF", Prefs.MESSENGER_NOTES_CUSTOM_GIF)
            return
        }

        XposedHelpers.findAndHookMethod(
            Activity::class.java,
            "onActivityResult",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Intent::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val reqCode = param.args[0] as Int
                    if ((reqCode and 0xFFFF) != REQ_CUSTOM_GIF) return
                    val fragment = activeFragmentRef?.get() ?: return
                    param.result = null
                    val resCode = param.args[1] as Int
                    val data = param.args[2] as? Intent
                    XposedBridge.log("$TAG: [msgr-notes] onActivityResult res=$resCode uri=${data?.data}")
                    if (resCode == Activity.RESULT_OK && data?.data != null) {
                        handlePickedMedia(fragment, activeIsStatusComposer, data.data!!, cl)
                    }
                }
            }
        )
    }

    private fun attachOverlayButton(fragment: Any, isStatusComposer: Boolean) {
        val activity = try {
            XposedHelpers.callMethod(fragment, "requireActivity") as Activity
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-notes] requireActivity failed: $t")
            return
        }

        val container: ViewGroup = try {
            val dialog = try { XposedHelpers.callMethod(fragment, "getDialog") } catch (_: Throwable) { null }
            val win = if (dialog != null) XposedHelpers.callMethod(dialog, "getWindow") as? android.view.Window else activity.window
            (win?.decorView as? ViewGroup) ?: activity.findViewById(android.R.id.content)
        } catch (_: Throwable) {
            activity.findViewById(android.R.id.content)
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

        val btn = TextView(ctx).apply {
            tag = BTN_TAG
            text = "Custom GIF / Video"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            background = GradientDrawable().apply {
                setColor(0xDD1C1E21.toInt())
                cornerRadius = dp(18f).toFloat()
                setStroke(dp(1f), 0x66FFFFFF)
            }
            elevation = dp(24f).toFloat()
            isClickable = true
            isFocusable = true
        }

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = statusBarHeight + dp(10f)
        }

        btn.setOnClickListener {
            activeFragmentRef = WeakReference(fragment)
            activeIsStatusComposer = isStatusComposer
            activeButtonRef = WeakReference(btn)
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/gif", "video/*"))
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            try {
                activity.startActivityForResult(intent, REQ_CUSTOM_GIF)
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: [msgr-notes] startActivityForResult failed: $t")
                Toast.makeText(ctx, "Failed to open picker: ${t.message}", Toast.LENGTH_SHORT).show()
            }
        }

        container.addView(btn, lp)
        activeFragmentRef = WeakReference(fragment)
        activeIsStatusComposer = isStatusComposer
        activeButtonRef = WeakReference(btn)
        activeContainerRef = WeakReference(container)
        XposedBridge.log("$TAG: [msgr-notes] attached overlay button (statusComposer=$isStatusComposer) to ${container.javaClass.simpleName}")
    }

    private fun removeOverlayButton() {
        val container = activeContainerRef?.get() ?: return
        container.findViewWithTag<View>(BTN_TAG)?.let {
            (it.parent as? ViewGroup)?.removeView(it)
        }
    }

    private fun handlePickedMedia(fragment: Any, isStatusComposer: Boolean, uri: Uri, cl: ClassLoader) {
        val ctx = try {
            XposedHelpers.callMethod(fragment, "requireContext") as Context
        } catch (_: Throwable) {
            return
        }
        val btn = activeButtonRef?.get()
        setButtonState(btn, "Converting...", enabled = false)

        executor.execute {
            try {
                val gif = GifConverter.convertToGif(ctx, uri) { progress ->
                    setButtonState(btn, progress, enabled = false)
                } ?: throw IllegalStateException("Could not decode GIF/video")

                setButtonState(btn, "Uploading (${gif.bytes.size / 1024}KB)...", enabled = false)
                val token = extractAuthToken(fragment, cl)
                    ?: throw IllegalStateException("Missing OAuth token")

                val cdnUrl = uploadGifToRupload(gif.bytes, token)
                XposedBridge.log("$TAG: [msgr-notes] uploaded custom GIF: $cdnUrl (${gif.width}x${gif.height})")

                mainHandler.post {
                    try {
                        if (isStatusComposer) {
                            deliverToStatusComposer(fragment, cdnUrl, gif.width, gif.height, cl)
                        } else {
                            val gifMetaCls = XposedHelpers.findClass(GIF_METADATA, cl)
                            val gifMeta = XposedHelpers.newInstance(
                                gifMetaCls,
                                Uri.parse(cdnUrl),
                                gif.width,
                                gif.height
                            ) as android.os.Parcelable
                            val activity = XposedHelpers.callMethod(fragment, "requireActivity")
                            val fm = XposedHelpers.callMethod(activity, "getSupportFragmentManager")
                            val bundle = Bundle().apply { putParcelable("result_gif", gifMeta) }
                            XposedHelpers.callMethod(fm, "setFragmentResult", "NotesGIFSearchFragment", bundle)
                        }
                        setButtonState(btn, "GIF Ready ✓", enabled = true)
                        mainHandler.postDelayed({
                            setButtonState(btn, "Custom GIF / Video", enabled = true)
                        }, 2000L)
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG: [msgr-notes] attach GIF failed: $t")
                        setButtonState(btn, "Custom GIF / Video", enabled = true)
                        Toast.makeText(ctx, "Failed to attach GIF: ${t.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: [msgr-notes] custom GIF failed: $t")
                mainHandler.post {
                    setButtonState(btn, "Custom GIF / Video", enabled = true)
                    Toast.makeText(ctx, "Custom GIF failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun deliverToStatusComposer(fragment: Any, cdnUrl: String, width: Int, height: Int, cl: ClassLoader) {
        val vmCls = XposedHelpers.findClass(STATUS_VM, cl)
        val gifElemCls = XposedHelpers.findClass(STATUS_GIF_ELEM, cl)
        val vm = findStatusComposerViewModel(fragment, vmCls)
            ?: throw IllegalStateException("StatusComposerViewModel not found on fragment")
        val gifElem = XposedHelpers.newInstance(
            gifElemCls,
            Integer.valueOf(width),
            Integer.valueOf(height),
            null,
            "giphy",
            cdnUrl,
            UUID.randomUUID().toString()
        )
        val addMethod = statusVmAddMethod
            ?: vmCls.declaredMethods.firstOrNull {
                it.returnType == Void.TYPE && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0].name == STATUS_ELEM
            }
            ?: throw IllegalStateException("Add element method not found on StatusComposerViewModel")
        addMethod.isAccessible = true
        addMethod.invoke(vm, gifElem)
        XposedBridge.log("$TAG: [msgr-notes] injected StatusGifElementModel via ${addMethod.name}")
    }

    private fun findStatusComposerViewModel(fragment: Any, vmCls: Class<*>): Any? {
        var c: Class<*>? = fragment.javaClass
        while (c != null) {
            for (f in c.declaredFields) {
                f.isAccessible = true
                val v = f.get(fragment) ?: continue
                if (vmCls.isInstance(v)) return v
                // Check Lazy / Kotlin delegate wrapper (getValue())
                try {
                    val getVal = v.javaClass.methods.firstOrNull { it.name == "getValue" && it.parameterTypes.isEmpty() }
                    if (getVal != null) {
                        val inner = getVal.invoke(v)
                        if (inner != null && vmCls.isInstance(inner)) return inner
                    }
                } catch (_: Throwable) {}
            }
            for (m in c.declaredMethods) {
                if (m.parameterTypes.size == 1 && m.parameterTypes[0] == c && vmCls.isAssignableFrom(m.returnType)) {
                    try {
                        m.isAccessible = true
                        val res = m.invoke(null, fragment)
                        if (res != null) return res
                    } catch (_: Throwable) {}
                }
            }
            c = c.superclass
        }
        return null
    }

    private fun setButtonState(btn: TextView?, label: String, enabled: Boolean) {
        if (btn == null) return
        mainHandler.post {
            btn.text = label
            btn.isEnabled = enabled
            btn.alpha = if (enabled) 1.0f else 0.7f
        }
    }

    private fun extractAuthToken(fragment: Any, cl: ClassLoader): String? {
        val fbSessionCls = XposedHelpers.findClassIfExists(FB_USER_SESSION, cl)
        val vcCls = XposedHelpers.findClassIfExists(VIEWER_CONTEXT, cl)
        var sessionObj: Any? = null

        var c: Class<*>? = fragment.javaClass
        while (c != null && sessionObj == null) {
            for (f in c.declaredFields) {
                if (fbSessionCls != null && fbSessionCls.isAssignableFrom(f.type)) {
                    f.isAccessible = true
                    sessionObj = f.get(fragment)
                    if (sessionObj != null) break
                }
            }
            c = c.superclass
        }

        if (sessionObj != null && vcCls != null) {
            var sc: Class<*>? = sessionObj.javaClass
            while (sc != null) {
                for (f in sc.declaredFields) {
                    if (vcCls.isAssignableFrom(f.type)) {
                        f.isAccessible = true
                        val vc = f.get(sessionObj)
                        val tok = vc?.let { readTokenFromVc(it) }
                        if (!tok.isNullOrEmpty()) return tok
                    }
                }
                for (m in sc.declaredMethods) {
                    if (m.parameterTypes.isEmpty() && vcCls.isAssignableFrom(m.returnType)) {
                        try {
                            m.isAccessible = true
                            val vc = m.invoke(sessionObj)
                            val tok = vc?.let { readTokenFromVc(it) }
                            if (!tok.isNullOrEmpty()) return tok
                        } catch (_: Throwable) {}
                    }
                }
                sc = sc.superclass
            }
        }

        if (vcCls != null) {
            for (f in vcCls.declaredFields) {
                if (ThreadLocal::class.java.isAssignableFrom(f.type)) {
                    try {
                        f.isAccessible = true
                        val tl = f.get(null) as? ThreadLocal<*>
                        val vc = tl?.get()
                        if (vc != null && vcCls.isInstance(vc)) {
                            val tok = readTokenFromVc(vc)
                            if (!tok.isNullOrEmpty()) return tok
                        }
                    } catch (_: Throwable) {}
                }
            }
        }
        return null
    }

    private fun readTokenFromVc(vc: Any): String? = try {
        XposedHelpers.getObjectField(vc, "mAuthToken") as? String
    } catch (_: Throwable) {
        null
    }

    private fun uploadGifToRupload(bytes: ByteArray, token: String): String {
        val uploadId = UUID.randomUUID().toString()
        val url = URL("https://rupload.facebook.com/messenger_gif/$uploadId")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "OAuth $token")
            setRequestProperty("X-Entity-Type", "image/gif")
            setRequestProperty("X-Entity-Length", bytes.size.toString())
            setRequestProperty("Offset", "0")
            setRequestProperty("X-Entity-Name", "note_$uploadId.gif")
            setRequestProperty("X_FB_VIDEO_WATERFALL_ID", uploadId)
            setFixedLengthStreamingMode(bytes.size)
        }
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        val respBody = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText() ?: ""
        conn.disconnect()
        XposedBridge.log("$TAG: [msgr-notes] rupload HTTP $code: $respBody")
        if (code !in 200..299) {
            throw IllegalStateException("rupload HTTP $code: $respBody")
        }
        val json = JSONObject(respBody)
        val uri = json.optString("uri").ifEmpty { json.optString("url") }
        if (uri.isNotEmpty()) return uri
        val mediaId = json.optString("media_id").ifEmpty { json.optString("fbid") }
        if (mediaId.isNotEmpty()) {
            throw IllegalStateException("rupload returned media_id=$mediaId without uri")
        }
        throw IllegalStateException("Unexpected rupload response: $respBody")
    }
}
