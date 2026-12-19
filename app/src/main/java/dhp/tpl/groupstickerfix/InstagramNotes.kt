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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Instagram Notes: adds an overlay top button on IgNotesCreationFragment to pick a custom GIF
 * or video (auto-converted to GIF), uploads it to `rupload_igphoto`, and injects `NoteStyle.GIF`
 * + `Gif(gifMediaId)` into `GraphqlOptimisticPostOperation` when posting.
 */
object InstagramNotes {
    private const val TAG = Resolver.TAG
    private const val USER_SESSION = "com.instagram.common.session.UserSession"
    private const val NOTE_STYLE = "com.instagram.direct.inbox.notes.models.domain.NoteStyle"
    private const val POST_OP = "com.instagram.direct.inbox.notes.data.repository.GraphqlOptimisticPostOperation"
    private const val TIGON_BUILDER = "com.facebook.tigon.iface.TigonRequestBuilder"
    private const val REQ_CUSTOM_GIF = 0x7E42
    private const val BTN_TAG = "gsf_ig_notes_gif_btn"

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var activeUserSession: Any? = null

    @Volatile
    private var cachedAuthHeader: String? = null

    @Volatile
    private var activeFragmentRef: WeakReference<Any>? = null

    @Volatile
    private var activeButtonRef: WeakReference<TextView>? = null

    @Volatile
    private var activeRootRef: WeakReference<ViewGroup>? = null

    @Volatile
    private var pendingGifMediaId: String? = null

    fun install(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        if (!HookPrefs.enabled(Prefs.INSTAGRAM_NOTES_CUSTOM_GIF)) return
        val cl = lp.classLoader

        val fragOnViewCreated = Resolver.resolve(lp, modulePath, 1, "ig-notes-frag-ovc") { bridge ->
            bridge.findClass {
                matcher { usingStrings("notes_creation_initial_action_consumed", "noteEditText", "NotesCreationViewModel") }
            }.findMethod {
                matcher {
                    name = "onViewCreated"
                    paramTypes("android.view.View", "android.os.Bundle")
                }
            }.take(1).ifEmpty { null }
        }?.singleOrNull()

        val gifModelMethod = Resolver.resolve(lp, modulePath, 1, "ig-notes-gif-model") { bridge ->
            bridge.findClass {
                matcher { usingStrings("Gif(gifMediaId=") }
            }.findMethod {
                matcher { name = "toString" }
            }.take(1).ifEmpty { null }
        }?.singleOrNull()

        val postOpClass = XposedHelpers.findClassIfExists(POST_OP, cl)
        val noteStyleClass = XposedHelpers.findClassIfExists(NOTE_STYLE, cl)

        if (fragOnViewCreated == null || gifModelMethod == null || postOpClass == null || noteStyleClass == null) {
            XposedBridge.log(
                "$TAG: [ig-notes] missing hooks: frag=$fragOnViewCreated gif=$gifModelMethod postOp=$postOpClass style=$noteStyleClass"
            )
            PatchMonitor.reportFailure("Instagram Notes Custom GIF", Prefs.INSTAGRAM_NOTES_CUSTOM_GIF)
            return
        }

        val fragClass = fragOnViewCreated.declaringClass
        val gifModelClass = gifModelMethod.declaringClass
        val noteContentBaseClass = gifModelClass.superclass

        // Capture live Bearer IGT:2: Authorization header from Tigon requests
        val tigonCls = XposedHelpers.findClassIfExists(TIGON_BUILDER, cl)
        if (tigonCls != null) {
            XposedBridge.hookAllMethods(tigonCls, "addHeader", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.args.size >= 2) {
                        val k = param.args[0] as? String
                        val v = param.args[1] as? String
                        if (k != null && v != null && k.equals("Authorization", ignoreCase = true) && v.startsWith("Bearer IGT:2:")) {
                            cachedAuthHeader = v
                        }
                    }
                }
            })
            XposedBridge.hookAllMethods(tigonCls, "addHeaders", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val map = param.args.firstOrNull() as? Map<*, *> ?: return
                    for ((k, v) in map) {
                        val ks = k as? String ?: continue
                        val vs = v as? String ?: continue
                        if (ks.equals("Authorization", ignoreCase = true) && vs.startsWith("Bearer IGT:2:")) {
                            cachedAuthHeader = vs
                        }
                    }
                }
            })
            XposedBridge.hookAllMethods(tigonCls, "build", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val map = try {
                        XposedHelpers.getObjectField(param.thisObject, "headers") as? Map<*, *>
                    } catch (_: Throwable) { null } ?: return
                    for ((k, v) in map) {
                        val ks = k as? String ?: continue
                        val vs = v as? String ?: continue
                        if (ks.equals("Authorization", ignoreCase = true) && vs.startsWith("Bearer IGT:2:")) {
                            cachedAuthHeader = vs
                        }
                    }
                }
            })
        }

        // Capture UserSession whenever created
        val userSessionCls = XposedHelpers.findClassIfExists(USER_SESSION, cl)
        if (userSessionCls != null) {
            XposedBridge.hookAllConstructors(userSessionCls, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    activeUserSession = param.thisObject
                }
            })
        }

        XposedBridge.hookMethod(fragOnViewCreated, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!HookPrefs.enabled(Prefs.INSTAGRAM_NOTES_CUSTOM_GIF)) return
                val fragment = param.thisObject ?: return
                val root = param.args[0] as? ViewGroup ?: return
                pendingGifMediaId = null
                tryFindUserSession(fragment, userSessionCls)
                attachOverlayButton(fragment, root)
            }
        })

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
                    XposedBridge.log("$TAG: [ig-notes] onActivityResult res=$resCode uri=${data?.data}")
                    if (resCode == Activity.RESULT_OK && data?.data != null) {
                        handlePickedMedia(fragment, data.data!!)
                    }
                }
            }
        )

        // Hook GraphqlOptimisticPostOperation constructors to inject staged custom GIF
        XposedBridge.hookAllConstructors(postOpClass, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val mediaId = pendingGifMediaId ?: return
                val op = param.thisObject ?: return
                try {
                    val gifStyle = XposedHelpers.callStaticMethod(noteStyleClass, "valueOf", "GIF")
                    val gifContent = XposedHelpers.newInstance(gifModelClass, mediaId)
                    for (f in postOpClass.declaredFields) {
                        f.isAccessible = true
                        when {
                            f.type == noteStyleClass -> f.set(op, gifStyle)
                            noteContentBaseClass != null && f.type == noteContentBaseClass -> f.set(op, gifContent)
                        }
                    }
                    XposedBridge.log("$TAG: [ig-notes] injected custom gifMediaId=$mediaId into GraphqlOptimisticPostOperation")
                    pendingGifMediaId = null
                } catch (t: Throwable) {
                    XposedBridge.log("$TAG: [ig-notes] failed injecting gif into postOp: $t")
                }
            }
        })

        XposedBridge.log("$TAG: [ig-notes] hooked ${fragClass.name} & ${gifModelClass.name}")
    }

    private fun attachOverlayButton(fragment: Any, root: ViewGroup) {
        if (root.findViewWithTag<View>(BTN_TAG) != null) return
        val ctx = root.context
        val dp = { v: Float ->
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()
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
            topMargin = dp(14f)
        }

        btn.setOnClickListener {
            activeFragmentRef = WeakReference(fragment)
            activeButtonRef = WeakReference(btn)
            activeRootRef = WeakReference(root)
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/gif", "video/*"))
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            try {
                val activity = XposedHelpers.callMethod(fragment, "requireActivity") as Activity
                activity.startActivityForResult(intent, REQ_CUSTOM_GIF)
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: [ig-notes] startActivityForResult failed: $t")
                Toast.makeText(ctx, "Failed to open picker: ${t.message}", Toast.LENGTH_SHORT).show()
            }
        }

        root.addView(btn, lp)
        activeFragmentRef = WeakReference(fragment)
        activeButtonRef = WeakReference(btn)
        activeRootRef = WeakReference(root)
    }

    private fun handlePickedMedia(fragment: Any, uri: Uri) {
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
                val authHeader = resolveAuthHeader()
                    ?: throw IllegalStateException("Missing Instagram auth header (browse feed once and retry)")

                val mediaId = uploadGifToIgRupload(gif.bytes, authHeader)
                pendingGifMediaId = mediaId
                XposedBridge.log("$TAG: [ig-notes] staged custom GIF mediaId=$mediaId")

                mainHandler.post {
                    setButtonState(btn, "GIF Ready ✓ (Tap Share)", enabled = true)
                    ensureShareEnabled(activeRootRef?.get())
                }
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: [ig-notes] custom GIF failed: $t")
                mainHandler.post {
                    setButtonState(btn, "Custom GIF / Video", enabled = true)
                    Toast.makeText(ctx, "Custom GIF failed: ${t.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun ensureShareEnabled(root: ViewGroup?) {
        if (root == null) return
        val edit = findFirstEditText(root) ?: return
        if (edit.text.isNullOrEmpty()) {
            edit.setText(" ")
        }
    }

    private fun findFirstEditText(vg: ViewGroup): EditText? {
        for (i in 0 until vg.childCount) {
            val child = vg.getChildAt(i)
            if (child is EditText) return child
            if (child is ViewGroup) {
                val found = findFirstEditText(child)
                if (found != null) return found
            }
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

    private fun tryFindUserSession(fragment: Any, userSessionCls: Class<*>?) {
        if (userSessionCls == null || activeUserSession != null) return
        var c: Class<*>? = fragment.javaClass
        while (c != null) {
            for (f in c.declaredFields) {
                if (userSessionCls.isAssignableFrom(f.type)) {
                    f.isAccessible = true
                    val v = f.get(fragment)
                    if (v != null) {
                        activeUserSession = v
                        return
                    }
                }
            }
            c = c.superclass
        }
    }

    private fun resolveAuthHeader(): String? {
        cachedAuthHeader?.let { if (it.isNotEmpty()) return it }
        val us = activeUserSession ?: return null
        for (f in us.javaClass.declaredFields) {
            if (f.type == String::class.java) {
                f.isAccessible = true
                val s = f.get(us) as? String
                if (s != null && s.startsWith("Bearer IGT:2:")) return s
            }
        }
        return null
    }

    private fun uploadGifToIgRupload(bytes: ByteArray, authHeader: String): String {
        val uploadId = System.currentTimeMillis().toString()
        val entityName = "${uploadId}_0_${UUID.randomUUID()}"
        val url = URL("https://i.instagram.com/rupload_igphoto/$entityName")
        val ruploadParams = JSONObject().apply {
            put("media_type", 1)
            put("upload_id", uploadId)
            put("retry_context", """{"num_step_auto_retry":0,"num_reupload":0,"num_step_manual_retry":0}""")
        }.toString()

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("Authorization", authHeader)
            setRequestProperty("X-Entity-Type", "image/gif")
            setRequestProperty("X-Entity-Length", bytes.size.toString())
            setRequestProperty("Offset", "0")
            setRequestProperty("X-Entity-Name", entityName)
            setRequestProperty("X-Instagram-Rupload-Params", ruploadParams)
            setRequestProperty("X_FB_PHOTO_WATERFALL_ID", UUID.randomUUID().toString())
            setFixedLengthStreamingMode(bytes.size)
        }
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        val respBody = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.readText() ?: ""
        conn.disconnect()
        XposedBridge.log("$TAG: [ig-notes] rupload_igphoto HTTP $code: $respBody")
        if (code !in 200..299) {
            throw IllegalStateException("rupload_igphoto HTTP $code: $respBody")
        }
        val json = JSONObject(respBody)
        return json.optString("media_id")
            .ifEmpty { json.optString("upload_id") }
            .ifEmpty { uploadId }
    }
}
