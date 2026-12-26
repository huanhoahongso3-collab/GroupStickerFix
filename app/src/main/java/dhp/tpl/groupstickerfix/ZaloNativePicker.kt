package dhp.tpl.groupstickerfix

import android.annotation.TargetApi
import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File
import android.view.ContentInfo
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import org.luckypray.dexkit.DexKitBridge
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Zalo: the chat's image button opens Android's photo picker instead of Zalo's gallery pane.
 *
 * Nothing here depends on obfuscated names: the button is found by its resource id name, the picker is started
 * from the hosting Activity, and the picks are handed to the chat input as content drops
 * (View.performReceiveContent), which is the entry Zalo already uses for keyboard / clipboard / drag-and-drop
 * images (see [ZaloHook]).
 */
object ZaloNativePicker {
    private const val TAG = Resolver.TAG
    private const val GALLERY_BUTTON = "new_chat_input_btn_show_gallery"
    private const val CHAT_INPUT = "chatinput_text"
    private const val REQUEST_PICK = 0x5A10

    private const val COMPOSE_PANEL = "com.zing.zalo.ui.widget.ChatComposePanelNew"
    private const val VIDEO_ITEM = "com.zing.zalo.data.mediapicker.model.VideoItem"
    private const val MEDIA_ITEM = "com.zing.zalo.data.mediapicker.model.MediaItem"

    private val hookedActivities = HashSet<Class<*>>()
    private var sendPhotos: Method? = null
    private var mediaHdField: Field? = null
    private var mediaOriginalField: Field? = null

    @Volatile
    var pickerSendAt: Long = 0L

    fun pickerSendActive(): Boolean =
        pickerSendAt != 0L && SystemClock.elapsedRealtime() - pickerSendAt < 30_000L

    fun install(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        resolveSend(lp, modulePath)
        resolveQualityFields(lp, modulePath)
        try {
            XposedHelpers.findAndHookMethod(View::class.java, "performClick", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val v = param.thisObject as? View ?: return
                    if (!isGalleryButton(v) || !HookPrefs.enabled(Prefs.ZALO_NATIVE_PICKER)) return
                    val desc = v.contentDescription?.toString().orEmpty()
                    if (desc.contains("close", true) || desc.contains("đóng", true)) return
                    val activity = activityOf(v.context) ?: return
                    try {
                        ensureResultHook(activity.javaClass)
                        launch(activity)
                        param.result = true
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG: [zalo] native picker launch failed: ${t.cause ?: t}")
                    }
                }
            })
            XposedBridge.log("$TAG: [zalo] hooked native image picker (button $GALLERY_BUTTON)")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [zalo] native picker hook failed: $t")
            PatchMonitor.reportFailure("Zalo Native Picker", Prefs.ZALO_NATIVE_PICKER)
        }
    }

    /**
     * Zalo's gallery Send button ends in ChatComposePanelNew.g(selectedItems, Z, Z, Z), which queues the upload and
     * send of a list of MediaItems. It is found by its signature inside the (readable) panel class.
     */
    private fun resolveSend(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        try {
            val m = Resolver.resolve(lp, modulePath, 1, "send-photos") { bridge ->
                bridge.findMethod { matcher { declaredClass(COMPOSE_PANEL) } }.firstOrNull { md ->
                    md.paramTypeNames == listOf("java.util.List", "boolean", "boolean", "boolean") && md.returnTypeName == "void"
                }?.let { listOf(it) }
            }?.firstOrNull()
            if (m == null) {
                XposedBridge.log("$TAG: [zalo] send-photos method not found in this version")
                PatchMonitor.reportFailure("Zalo Native Picker", Prefs.ZALO_NATIVE_PICKER)
                return
            }
            sendPhotos = m
            XposedBridge.log("$TAG: [zalo] send-photos method hooked up (${m.declaringClass.name}.${m.name})")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [zalo] send-photos lookup failed: $t")
            PatchMonitor.reportFailure("Zalo Native Picker", Prefs.ZALO_NATIVE_PICKER)
        }
    }

    /**
     * Resolve MediaItem's `isHD` and `isOriginal` boolean fields via DexKit from `MediaItem.writeToParcel`,
     * where they are written in order right after the String/long metadata fields.
     */
    private fun resolveQualityFields(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        try {
            val itemCls = Class.forName(MEDIA_ITEM, false, lp.classLoader)
            val apk = File(lp.appInfo.sourceDir)
            val key = "${apk.length()}-${apk.lastModified()}"
            val cache = File(lp.appInfo.dataDir, "groupstickerfix.${lp.packageName}.zalo-media-qual.cache")

            fun fieldOrNull(name: String): Field? =
                name.takeIf { it.isNotEmpty() }?.let { n ->
                    itemCls.declaredFields.firstOrNull { it.name == n }?.apply { isAccessible = true }
                }

            try {
                val lines = cache.takeIf { it.exists() }?.readLines()
                if (lines != null && lines.size >= 3 && lines[0] == key) {
                    mediaHdField = fieldOrNull(lines[1])
                    mediaOriginalField = fieldOrNull(lines[2])
                    XposedBridge.log("$TAG: [zalo] MediaItem quality fields (cached): hd=${mediaHdField?.name} orig=${mediaOriginalField?.name}")
                    if (mediaHdField == null && mediaOriginalField == null) {
                        PatchMonitor.reportFailure("Zalo Picker Original Quality", Prefs.ZALO_PICKER_ORIGINAL)
                    }
                    return
                }
            } catch (_: Throwable) {}

            Resolver.ensureLoaded(modulePath)
            var hdName = ""
            var origName = ""
            DexKitBridge.create(apk.absolutePath).use { bridge ->
                val writeToParcel = bridge.findMethod {
                    matcher {
                        declaredClass(MEDIA_ITEM)
                        name("writeToParcel")
                    }
                }.firstOrNull()
                val bools = writeToParcel?.usingFields
                    ?.map { it.field }
                    ?.filter { it.declaredClassName == MEDIA_ITEM && it.typeName == "boolean" }
                    ?.map { it.name }
                    ?.distinct()
                    .orEmpty()
                if (bools.size >= 2) {
                    hdName = bools[0]
                    origName = bools[1]
                }
            }
            mediaHdField = fieldOrNull(hdName)
            mediaOriginalField = fieldOrNull(origName)
            try { cache.writeText("$key\n$hdName\n$origName\n") } catch (_: Throwable) {}
            XposedBridge.log("$TAG: [zalo] MediaItem quality fields: hd=${mediaHdField?.name} orig=${mediaOriginalField?.name}")
            if (mediaHdField == null && mediaOriginalField == null) {
                PatchMonitor.reportFailure("Zalo Picker Original Quality", Prefs.ZALO_PICKER_ORIGINAL)
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [zalo] MediaItem quality fields lookup failed: $t")
            PatchMonitor.reportFailure("Zalo Picker Original Quality", Prefs.ZALO_PICKER_ORIGINAL)
        }
    }

    private fun isGalleryButton(v: View): Boolean = try {
        v.id != View.NO_ID && v.resources.getResourceEntryName(v.id) == GALLERY_BUTTON
    } catch (_: Throwable) { false }

    private tailrec fun activityOf(c: Context?): Activity? = when (c) {
        is Activity -> c
        is ContextWrapper -> activityOf(c.baseContext)
        else -> null
    }

    @TargetApi(33)
    private fun launch(activity: Activity) {
        val intent = Intent(MediaStore.ACTION_PICK_IMAGES).apply {
            putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
        }
        activity.startActivityForResult(intent, REQUEST_PICK)
    }

    /** Hook the most-derived onActivityResult of the host activity (once per class) to catch our picker's result. */
    private fun ensureResultHook(activityCls: Class<*>) {
        synchronized(hookedActivities) { if (!hookedActivities.add(activityCls)) return }
        var k: Class<*>? = activityCls
        var target: Method? = null
        while (k != null && target == null) {
            target = try {
                k.getDeclaredMethod("onActivityResult", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java)
            } catch (_: NoSuchMethodException) { null }
            k = k.superclass
        }
        target ?: error("no onActivityResult in ${activityCls.name}")
        XposedBridge.hookMethod(target, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.args[0] != REQUEST_PICK) return
                param.result = null
                val data = param.args[2] as? Intent
                if (param.args[1] != Activity.RESULT_OK || data == null) return
                val activity = param.thisObject as? Activity ?: return
                val uris = LinkedHashSet<Uri>()
                data.data?.let(uris::add)
                data.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let(uris::add) }
                XposedBridge.log("$TAG: [zalo] picker returned ${uris.size} item(s)")
                deliverWhenResumed(activity, uris.toList())
            }
        })
    }

    /**
     * Zalo's chat only accepts dropped content while its screen is resumed, and onActivityResult runs before that,
     * so wait for the activity to resume (with a fallback timer) before handing the picks over.
     */
    private fun deliverWhenResumed(activity: Activity, uris: List<Uri>) {
        var done = false
        val handler = Handler(Looper.getMainLooper())
        val run = Runnable {
            if (done) return@Runnable
            done = true
            try {
                deliver(activity, uris)
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: [zalo] delivering picks failed: ${t.cause ?: t}")
            }
        }
        val app = activity.application
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                if (a !== activity) return
                app.unregisterActivityLifecycleCallbacks(this)
                handler.postDelayed(run, 400)
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        }
        app.registerActivityLifecycleCallbacks(callbacks)
        handler.postDelayed({ app.unregisterActivityLifecycleCallbacks(callbacks); run.run() }, 3000)
    }

    private fun idName(v: View): String = try {
        if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else "-"
    } catch (_: Throwable) { "?" }

    /** Views reachable from [v], depth first. */
    private fun allViews(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) allViews(v.getChildAt(i), out)
        return out
    }

    @TargetApi(33)
    private fun findReceiver(root: View): View? {
        val views = allViews(root)
        XposedBridge.log("$TAG: [zalo] content receivers: " + views.filter { it.receiveContentMimeTypes != null }
            .joinToString { "${it.javaClass.name}#${idName(it)}" })
        return views.firstOrNull { idName(it) == CHAT_INPUT && it.isShown }
            ?: views.firstOrNull { it.receiveContentMimeTypes != null && it.isShown && it is android.widget.EditText }
            ?: views.firstOrNull { it.receiveContentMimeTypes != null && it.isShown }
    }

    private fun extensionFor(type: String): String =
        MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: when {
            type.endsWith("png") -> "png"
            type.endsWith("webp") -> "webp"
            type.endsWith("gif") -> "gif"
            type.contains("heic") || type.contains("heif") -> "heic"
            type.startsWith("video/") -> "mp4"
            else -> "jpg"
        }

    /** Copy a picked content Uri into the app's cache and wrap it as a Zalo MediaItem (built from a local path). */
    private fun toMediaItem(activity: Activity, uri: Uri, index: Int, itemCls: Class<*>): Any {
        val type = activity.contentResolver.getType(uri) ?: "image/jpeg"
        val dir = File(activity.cacheDir, "groupstickerfix").also { it.mkdirs() }
        val file = File(dir, "pick_${System.currentTimeMillis()}_$index.${extensionFor(type)}")
        activity.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        val isVideo = type.startsWith("video/")
        val preserveOriginal = HookPrefs.enabled(Prefs.ZALO_PICKER_ORIGINAL)
        val mediaFile = if (!isVideo && !type.equals("image/gif", ignoreCase = true) &&
            (!preserveOriginal || needsNormalization(file, type))
        ) {
            normalizeImage(file, dir, index)
        } else {
            file
        }
        val item = if (isVideo) buildVideoItem(activity, itemCls, mediaFile) else
            itemCls.getConstructor(String::class.java).newInstance(mediaFile.absolutePath)
        // The send job only keeps items whose "selected" flag (the class's single boxed Boolean field) is TRUE,
        // which the gallery sets when a photo is ticked.
        for (f in itemCls.declaredFields) {
            if (f.type == Boolean::class.javaObjectType) {
                f.isAccessible = true
                f.set(item, java.lang.Boolean.TRUE)
            }
        }
        if (!isVideo && (HookPrefs.enabled(Prefs.ZALO_PICKER_ORIGINAL) || HookPrefs.enabled(Prefs.ZALO_ORIGINAL_QUALITY))) {
            try {
                mediaHdField?.setBoolean(item, true)
                mediaOriginalField?.setBoolean(item, true)
            } catch (_: Throwable) {}
        }
        return item
    }

    /** Returns true if the image needs EXIF/format normalization before Zalo's native compressor touches it. */
    private fun needsNormalization(file: File, mime: String): Boolean {
        val lower = mime.lowercase()
        if (lower != "image/jpeg" && lower != "image/jpg" && lower != "image/png") return true
        return try {
            val orientation = ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
            orientation != ExifInterface.ORIENTATION_NORMAL &&
                orientation != ExifInterface.ORIENTATION_UNDEFINED
        } catch (_: Throwable) {
            true
        }
    }

    /**
     * Re-encode non-GIF picked images into standard upright sRGB JPEG/PNG so Zalo's native image
     * processor does not glitch on EXIF-rotated, HEIC/AVIF/WebP, or 10-bit/HDR photos.
     */
    @TargetApi(28)
    private fun normalizeImage(file: File, dir: File, index: Int): File {
        return try {
            val source = ImageDecoder.createSource(file)
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val maxDim = 4096
                if (w > maxDim || h > maxDim) {
                    val scale = maxDim.toFloat() / maxOf(w, h)
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1),
                    )
                }
            }
            val hasAlpha = bitmap.hasAlpha()
            val ext = if (hasAlpha) "png" else "jpg"
            val fmt = if (hasAlpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val outFile = File(dir, "pick_${System.currentTimeMillis()}_${index}_norm.$ext")
            try {
                outFile.outputStream().use { out -> bitmap.compress(fmt, 95, out) }
            } finally {
                bitmap.recycle()
            }
            file.delete()
            outFile
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [zalo] image normalize skipped for ${file.name}: ${t.cause ?: t}")
            file
        }
    }

    private fun setField(obj: Any, name: String, value: Any?) {
        var k: Class<*>? = obj.javaClass
        while (k != null) {
            try {
                val f = k.getDeclaredField(name)
                f.isAccessible = true
                f.set(obj, value)
                return
            } catch (_: NoSuchFieldException) { k = k.superclass }
        }
        XposedBridge.log("$TAG: [zalo] no field $name on ${obj.javaClass.name}")
    }

    /**
     * Zalo's send job treats only VideoItem (a MediaItem subclass) as a video; a plain MediaItem goes out as a photo
     * and fails. Mirror what the gallery's MediaStore loader fills in: path, name, duration, size and dates.
     */
    private fun buildVideoItem(activity: Activity, itemCls: Class<*>, file: File): Any {
        val cls = Class.forName(VIDEO_ITEM, false, activity.classLoader)
        val item = cls.getDeclaredConstructor().newInstance()
        var durationMs = 0L
        var w = 0
        var h = 0
        try {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(file.absolutePath)
                fun meta(k: Int) = mmr.extractMetadata(k)?.toIntOrNull() ?: 0
                durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                w = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                h = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                val rot = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            } finally {
                mmr.release()
            }
        } catch (_: Throwable) {}
        setField(item, "c", file.absolutePath)
        setField(item, "f", file.name)
        setField(item, "s1", durationMs)
        setField(item, "g", System.currentTimeMillis() / 1000)
        setField(item, "z", w)
        setField(item, "C", h)
        setField(item, "j", false)
        XposedBridge.log("$TAG: [zalo] built VideoItem ${file.name} dur=${durationMs}ms ${w}x$h size=${file.length()}")
        return item
    }

    @TargetApi(33)
    private fun deliver(activity: Activity, uris: List<Uri>) {
        pickerSendAt = SystemClock.elapsedRealtime()
        val send = sendPhotos
        val panel = allViews(activity.window.decorView).firstOrNull { it.javaClass.name == COMPOSE_PANEL }
        if (send != null && panel != null) {
            try {
                val itemCls = Class.forName(MEDIA_ITEM, false, activity.classLoader)
                val items = ArrayList<Any>(uris.mapIndexed { i, u -> toMediaItem(activity, u, i, itemCls) })
                send.isAccessible = true
                send.invoke(panel, items, false, false, false)
                XposedBridge.log("$TAG: [zalo] sent ${items.size} photo(s) through the chat composer")
                return
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: [zalo] sending photos failed, falling back to drops: ${t.cause ?: t}")
            }
        } else {
            XposedBridge.log("$TAG: [zalo] send method=${send != null} panel=${panel != null}; falling back to drops")
        }
        deliverAsDrops(activity, uris)
    }

    @TargetApi(33)
    private fun deliverAsDrops(activity: Activity, uris: List<Uri>) {
        val receiver = findReceiver(activity.window.decorView) ?: error("chat input not found")
        for (uri in uris) {
            val type = activity.contentResolver.getType(uri) ?: "image/*"
            val label = if (type.startsWith("video/")) "video" else "image"
            val clip = ClipData(ClipDescription(label, arrayOf(type)), ClipData.Item(uri))
            val rest = receiver.performReceiveContent(ContentInfo.Builder(clip, ContentInfo.SOURCE_DRAG_AND_DROP).build())
            XposedBridge.log("$TAG: [zalo] drop type=$type uri=$uri -> remaining=${rest?.clip?.itemCount}")
        }
        XposedBridge.log("$TAG: [zalo] handed ${uris.size} item(s) to ${receiver.javaClass.name}#${idName(receiver)}")
    }
}
