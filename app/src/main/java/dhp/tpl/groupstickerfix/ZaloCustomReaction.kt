package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.WeakHashMap

/**
 * Zalo custom Unicode emoji reactions (ported from huanhoahongso3-collab/zalo-patch `custom-reaction`).
 *
 * Uses stable Zalo reaction bar boundaries (`ReactionPickerView#getListener()`,
 * `ReactionPickerInContextMenuView`) plus DexKit (`Resolver.resolve`) to locate the obfuscated
 * reaction callback, reaction model class, and `(int, String) -> Reaction` companion factory.
 */
object ZaloCustomReaction {
    private const val TAG = Resolver.TAG
    private const val PICKER_CLASS = "com.zing.zalo.ui.widget.reaction.ReactionPickerView"
    private const val PICKER_CONTEXT_CLASS = "com.zing.zalo.ui.widget.reaction.ReactionPickerInContextMenuView"
    private const val LISTENER_GETTER = "getListener"
    private const val COMPANION_FIELD = "Companion"
    private const val UNKNOWN_EMOJI_TYPE = 100
    private const val CUSTOM_ROW_RESERVE_DP = 44
    private const val CUSTOM_BUTTON_DP = 36
    private const val CATALOG_ASSET = "emoji_by_cate.json"
    private const val MAX_CATALOG_BYTES = 1 shl 20

    private data class EmojiBindings(
        val listenerType: Class<*>,
        val listenerGetter: Method,
        val callback: Method,
        val reactionType: Class<*>,
        val companionInstance: Any?,
        val factory: Method,
        val barWidth: Method?,
        val expand: Method?,
    ) {
        fun newReaction(emoji: String): Any? {
            val receiver = if (Modifier.isStatic(factory.modifiers)) null else companionInstance
            return factory.invoke(receiver, UNKNOWN_EMOJI_TYPE, emoji)
        }

        fun listenerOf(picker: Any): Any? = listenerGetter.invoke(picker)

        fun invokeCallback(listener: Any, reaction: Any?, entryPoint: String) {
            callback.invoke(listener, reaction, entryPoint)
        }

        fun barWidthOf(picker: Any): Int = try {
            (barWidth?.invoke(picker) as? Int) ?: 0
        } catch (_: Throwable) {
            0
        }
    }

    private data class Category(val title: String, val emojis: List<String>)
    private class EmojiButtonMarker

    private val pickerEntryPoints = Collections.synchronizedMap(WeakHashMap<ViewGroup, String>())
    private val pickerByListener = Collections.synchronizedMap(WeakHashMap<Any, ViewGroup>())
    private val expandHookedClasses = Collections.synchronizedSet(HashSet<Class<*>>())

    @Volatile private var bindings: EmojiBindings? = null
    @Volatile private var cachedCatalogEn: List<Category>? = null
    @Volatile private var cachedCatalogVi: List<Category>? = null

    private val measuredDimensionSetter: Method? by lazy {
        runCatching {
            View::class.java.getDeclaredMethod("setMeasuredDimension", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
        }.getOrNull()
    }

    fun install(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        val cl = lp.classLoader
        val resolved = resolveBindings(lp, modulePath, cl)
        if (resolved == null) {
            PatchMonitor.reportFailure("Zalo Custom Reaction", Prefs.ZALO_CUSTOM_REACTION)
            return
        }
        bindings = resolved

        try {
            val pickerCls = XposedHelpers.findClass(PICKER_CONTEXT_CLASS, cl)
            val baseCls = XposedHelpers.findClass(PICKER_CLASS, cl)

            XposedBridge.hookAllConstructors(
                pickerCls,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.ZALO_CUSTOM_REACTION)) return
                        val picker = param.thisObject as? ViewGroup ?: return
                        val entryPoint = extractEntryPoint(param.args)
                        attachEmojiButton(picker, entryPoint)
                    }
                },
            )

            val onMeasure = baseCls.getDeclaredMethod("onMeasure", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
            XposedBridge.hookMethod(
                onMeasure,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.ZALO_CUSTOM_REACTION)) return
                        val picker = param.thisObject as? ViewGroup ?: return
                        if (findEmojiButton(picker) == null) return
                        val setter = measuredDimensionSetter ?: return
                        val w = picker.measuredWidth
                        val h = picker.measuredHeight
                        if (w > 0 && h > 0) {
                            runCatching { setter.invoke(picker, w, h + dp(picker.context, CUSTOM_ROW_RESERVE_DP)) }
                        }
                    }
                },
            )

            val onLayout = baseCls.getDeclaredMethod(
                "onLayout",
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            XposedBridge.hookMethod(
                onLayout,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.ZALO_CUSTOM_REACTION)) return
                        val picker = param.thisObject as? ViewGroup ?: return
                        layoutEmojiButton(picker)
                    }
                },
            )

            XposedBridge.log("$TAG: [zalo] custom emoji reaction hooks installed (${resolved.listenerType.name}.${resolved.callback.name})")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [zalo] custom emoji reaction hook failed: $t")
            PatchMonitor.reportFailure("Zalo Custom Reaction", Prefs.ZALO_CUSTOM_REACTION)
        }
    }

    private fun resolveBindings(lp: XC_LoadPackage.LoadPackageParam, modulePath: String, cl: ClassLoader): EmojiBindings? {
        return try {
            val baseCls = XposedHelpers.findClass(PICKER_CLASS, cl)
            val listenerGetter = baseCls.getMethod(LISTENER_GETTER).apply { isAccessible = true }
            val listenerType = listenerGetter.returnType
            if (listenerType == null || listenerType.isPrimitive || listenerType == String::class.java) {
                XposedBridge.log("$TAG: [zalo] invalid reaction listener type: $listenerType")
                return null
            }

            val callback = Resolver.resolve(lp, modulePath, 1, "zalo-reaction-callback") { bridge ->
                bridge.findMethod {
                    matcher {
                        declaredClass(listenerType.name)
                        returnType("void")
                        paramCount(2)
                    }
                }.filter { m ->
                    val p = m.paramTypeNames
                    p.size == 2 && p[1] == "java.lang.String" && p[0] != "java.lang.String" && !isPrimitiveName(p[0])
                }.take(1).ifEmpty { null }
            }?.singleOrNull() ?: run {
                XposedBridge.log("$TAG: [zalo] reaction listener callback not found on ${listenerType.name}")
                return null
            }
            callback.isAccessible = true

            val reactionType = callback.parameterTypes[0]
            val companionField: Field = reactionType.getField(COMPANION_FIELD)
            val companionType = companionField.type
            val companionInstance = companionField.get(null)

            val factory = Resolver.resolve(lp, modulePath, 1, "zalo-reaction-factory") { bridge ->
                bridge.findMethod {
                    matcher {
                        declaredClass(companionType.name)
                        returnType(reactionType.name)
                        paramTypes("int", "java.lang.String")
                    }
                }.take(1).ifEmpty { null }
            }?.singleOrNull() ?: run {
                XposedBridge.log("$TAG: [zalo] reaction companion factory not found on ${companionType.name}")
                return null
            }
            factory.isAccessible = true

            val barWidth = runCatching { baseCls.getMethod("getReactionBarWidth").apply { isAccessible = true } }.getOrNull()
            val expand = listenerType.methods.filter { m ->
                !Modifier.isStatic(m.modifiers) &&
                    m.returnType == Void.TYPE &&
                    m.parameterTypes.contentEquals(arrayOf(String::class.java))
            }.singleOrNull()?.apply { isAccessible = true }

            EmojiBindings(
                listenerType = listenerType,
                listenerGetter = listenerGetter,
                callback = callback,
                reactionType = reactionType,
                companionInstance = companionInstance,
                factory = factory,
                barWidth = barWidth,
                expand = expand,
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [zalo] resolveBindings failed: $t")
            null
        }
    }

    private fun extractEntryPoint(args: Array<Any?>?): String {
        if (args == null) return ""
        if (args.size >= 5 && args[4] is String) return args[4] as String
        return args.lastOrNull { it is String } as? String ?: ""
    }

    private fun attachEmojiButton(picker: ViewGroup, entryPoint: String) {
        pickerEntryPoints[picker] = entryPoint
        registerExpandRoute(picker)
        if (findEmojiButton(picker) != null) return

        val ctx = picker.context
        val dark = M3Ui.isDark(ctx)
        val pal = M3Ui.palette(ctx, dark)
        val vi = Strings.isVietnamese(ctx)

        val btn = TextView(ctx).apply {
            tag = EmojiButtonMarker()
            text = Strings.pick(vi, "+ Emoji", "+ Emoji")
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.onSecondaryContainer)
            gravity = Gravity.CENTER
            background = M3Ui.roundedBg(pal.secondaryContainer, dp(ctx, 999).toFloat(), rippleColor = pal.ripple)
            setPadding(dp(ctx, 14), 0, dp(ctx, 14), 0)
            M3Ui.applyExpressivePress(this)
            setOnClickListener { openEmojiDialog(picker, null, detachedAllowed = false) }
        }
        val size = dp(ctx, CUSTOM_BUTTON_DP)
        picker.addView(btn, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, size))
    }

    private fun registerExpandRoute(picker: ViewGroup) {
        val b = bindings ?: return
        val expandBase = b.expand ?: return
        val listener = runCatching { b.listenerOf(picker) }.getOrNull() ?: return
        if (!b.listenerType.isInstance(listener)) return
        pickerByListener[listener] = picker

        val listenerCls = listener.javaClass
        if (!expandHookedClasses.add(listenerCls)) return

        runCatching {
            val concreteExpand = listenerCls.getMethod(expandBase.name, String::class.java).apply { isAccessible = true }
            XposedBridge.hookMethod(
                concreteExpand,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.ZALO_CUSTOM_REACTION)) return
                        val captured = param.thisObject ?: return
                        val routed = pickerByListener[captured] ?: return
                        param.result = null
                        openEmojiDialog(routed, captured, detachedAllowed = true)
                    }
                },
            )
        }
    }

    private fun layoutEmojiButton(picker: ViewGroup) {
        val btn = findEmojiButton(picker) ?: return
        val ctx = picker.context
        val minSize = dp(ctx, CUSTOM_BUTTON_DP)
        val width = picker.width
        val height = picker.height
        if (width <= 0 || height < minSize) {
            btn.visibility = View.GONE
            return
        }
        val barWidth = bindings?.barWidthOf(picker) ?: 0
        val rowWidth = if (barWidth in 1 until width) barWidth else width
        val rowLeft = ((width - rowWidth) / 2).coerceAtLeast(0)
        btn.measure(
            View.MeasureSpec.makeMeasureSpec(rowWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(minSize, View.MeasureSpec.EXACTLY),
        )
        val btnWidth = btn.measuredWidth.coerceIn(minSize, rowWidth)
        val left = rowLeft + ((rowWidth - btnWidth) / 2).coerceAtLeast(0)
        val top = height - minSize
        btn.layout(left, top, left + btnWidth, top + minSize)
        btn.visibility = View.VISIBLE
    }

    private fun findEmojiButton(picker: ViewGroup): View? {
        for (i in 0 until picker.childCount) {
            val child = picker.getChildAt(i)
            if (child?.tag is EmojiButtonMarker) return child
        }
        return null
    }

    private fun openEmojiDialog(picker: ViewGroup, capturedListener: Any?, detachedAllowed: Boolean) {
        val b = bindings ?: return
        val listener = capturedListener ?: runCatching { b.listenerOf(picker) }.getOrNull()
        if (listener == null || !b.listenerType.isInstance(listener)) return

        val ctx = picker.context
        val vi = Strings.isVietnamese(ctx)
        val catalog = loadCatalog(ctx, vi)
        if (catalog.isEmpty()) {
            Toast.makeText(ctx, Strings.pick(vi, "Emoji catalog unavailable", "Không tải được danh sách emoji"), Toast.LENGTH_SHORT).show()
            return
        }

        val dark = M3Ui.isDark(ctx)
        val pal = M3Ui.palette(ctx, dark)
        fun px(v: Int) = dp(ctx, v)

        val dlg = Dialog(ctx, if (dark) android.R.style.Theme_DeviceDefault_Dialog_NoActionBar else android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { setColor(0) })
        }

        var selectedCategory = 0
        val currentEmojis = ArrayList<String>(catalog.first().emojis)
        val widthDp = (ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density).toInt()
        val heightDp = (ctx.resources.displayMetrics.heightPixels / ctx.resources.displayMetrics.density).toInt()
        val cols = ((widthDp - 64) / 46).coerceIn(5, 8)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(28).toFloat())
            setPadding(px(16), px(18), px(16), px(14))
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), 0, px(4), px(10))
        }
        headerRow.addView(
            TextView(ctx).apply {
                text = Strings.pick(vi, "Custom Reaction", "Thả cảm xúc Emoji")
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(pal.onSurface)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        headerRow.addView(
            TextView(ctx).apply {
                text = Strings.pick(vi, "Close", "Đóng")
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(pal.primary)
                background = M3Ui.roundedBg(pal.surfaceContainer, px(999).toFloat(), rippleColor = pal.ripple)
                setPadding(px(14), px(6), px(14), px(6))
                M3Ui.applyExpressivePress(this)
                setOnClickListener { dlg.dismiss() }
            },
        )
        root.addView(headerRow)

        val chipStrip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chipViews = ArrayList<TextView>(catalog.size)
        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = currentEmojis.size
            override fun getItem(position: Int): Any = currentEmojis[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val cell = (convertView as? TextView) ?: TextView(ctx).apply {
                    gravity = Gravity.CENTER
                    textSize = 24f
                    setTextColor(pal.onSurface)
                    background = M3Ui.roundedBg(0, px(12).toFloat(), rippleColor = pal.ripple)
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(44))
                }
                cell.text = currentEmojis[position]
                return cell
            }
        }

        fun updateChips() {
            chipViews.forEachIndexed { idx, tv ->
                val sel = idx == selectedCategory
                tv.setTextColor(if (sel) pal.onSecondaryContainer else pal.onSurfaceVariant)
                tv.background = M3Ui.roundedBg(
                    if (sel) pal.secondaryContainer else pal.surfaceContainer,
                    px(999).toFloat(),
                    rippleColor = pal.ripple,
                )
            }
        }

        catalog.forEachIndexed { idx, cat ->
            val chip = TextView(ctx).apply {
                text = cat.title
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(px(12), px(7), px(12), px(7))
                M3Ui.applyExpressivePress(this)
                setOnClickListener {
                    if (selectedCategory == idx) return@setOnClickListener
                    selectedCategory = idx
                    currentEmojis.clear()
                    currentEmojis.addAll(catalog[idx].emojis)
                    adapter.notifyDataSetChanged()
                    updateChips()
                }
            }
            chipViews.add(chip)
            chipStrip.addView(
                chip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx < catalog.lastIndex) marginEnd = px(6)
                },
            )
        }
        updateChips()

        root.addView(
            HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(chipStrip)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = px(10)
            },
        )

        val gridHeight = px((heightDp * 0.42f).toInt().coerceIn(220, 380))
        val grid = GridView(ctx).apply {
            numColumns = cols
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = px(4)
            verticalSpacing = px(4)
            this.adapter = adapter
            setOnItemClickListener { _, _, position, _ ->
                val emoji = currentEmojis.getOrNull(position) ?: return@setOnItemClickListener
                dlg.dismiss()
                sendEmoji(picker, listener, emoji, detachedAllowed)
            }
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, gridHeight))

        val input = EditText(ctx).apply {
            hint = Strings.pick(vi, "Custom emoji or text", "Emoji hoặc chữ tùy chỉnh")
            setHintTextColor(pal.onSurfaceVariant)
            setTextColor(pal.onSurface)
            textSize = 15f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(px(16), 0, px(16), 0)
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(px(1), pal.outlineVariant)
                cornerRadius = px(24).toFloat()
            }
            setOnFocusChangeListener { _, focused ->
                val lp = grid.layoutParams
                lp.height = if (focused) px(96) else gridHeight
                grid.layoutParams = lp
            }
        }
        val submitCustom = {
            val text = input.text?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                dlg.dismiss()
                sendEmoji(picker, listener, text, detachedAllowed)
            }
        }
        input.setOnEditorActionListener { _, _, _ ->
            submitCustom()
            true
        }
        val sendBtn = TextView(ctx).apply {
            text = Strings.pick(vi, "Send", "Gửi")
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.onPrimary)
            gravity = Gravity.CENTER
            background = M3Ui.roundedBg(pal.primary, px(999).toFloat(), rippleColor = pal.ripple)
            setPadding(px(18), 0, px(18), 0)
            M3Ui.applyExpressivePress(this)
            setOnClickListener { submitCustom() }
        }
        val customRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(input, LinearLayout.LayoutParams(0, px(44), 1f))
            addView(
                sendBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(44)).apply {
                    marginStart = px(8)
                },
            )
        }
        root.addView(
            customRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(10)
            },
        )

        dlg.setContentView(root)
        dlg.show()
        dlg.window?.apply {
            val w = (ctx.resources.displayMetrics.widthPixels * 0.92f).toInt().coerceAtMost(px(440))
            setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            M3Ui.applySystemBars(this, pal.surfaceContainerHigh, dark)
        }
    }

    private fun sendEmoji(picker: ViewGroup, listener: Any, emoji: String, detachedAllowed: Boolean) {
        val b = bindings ?: return
        val attached = runCatching { picker.isAttachedToWindow && picker.isShown }.getOrDefault(false)
        val currentListener = runCatching { b.listenerOf(picker) }.getOrNull()
        val listenerUnchanged = currentListener != null && currentListener === listener
        if (!listenerUnchanged || (!attached && !detachedAllowed)) {
            Toast.makeText(picker.context, "Reaction picker closed", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val reaction = b.newReaction(emoji)
            val entryPoint = pickerEntryPoints[picker] ?: ""
            b.invokeCallback(listener, reaction, entryPoint)
            dismissReactionPopup(picker)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [zalo] sendEmoji failed: ${t.cause ?: t}")
        }
    }

    private fun dismissReactionPopup(picker: ViewGroup) {
        picker.postDelayed({
            val act = findActivity(picker.context) ?: return@postDelayed
            if (picker.isAttachedToWindow && picker.isShown) {
                val root = picker.rootView
                if (root != null && root !== act.window?.decorView) {
                    root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
                    root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
                }
            }
        }, 150L)
    }

    private fun findActivity(ctx: Context?): Activity? {
        var c = ctx
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return c as? Activity
    }

    private fun loadCatalog(ctx: Context, vi: Boolean): List<Category> {
        (if (vi) cachedCatalogVi else cachedCatalogEn)?.let { return it }
        val json = runCatching {
            ctx.assets.open(CATALOG_ASSET).use { inp ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var read: Int
                while (inp.read(buf).also { read = it } > 0) {
                    if (out.size() + read > MAX_CATALOG_BYTES) return@use null
                    out.write(buf, 0, read)
                }
                out.toString(StandardCharsets.UTF_8.name())
            }
        }.getOrNull() ?: return emptyList()

        val parsed = parseCatalog(json, vi)
        if (parsed.isNotEmpty()) {
            if (vi) cachedCatalogVi = parsed else cachedCatalogEn = parsed
        }
        return parsed
    }

    private fun parseCatalog(json: String, vi: Boolean): List<Category> {
        val out = ArrayList<Category>()
        var total = 0
        runCatching {
            val arr = JSONArray(json)
            val langKey = if (vi) "vi" else "en"
            val fallbackKey = if (vi) "en" else "vi"
            for (i in 0 until arr.length()) {
                if (out.size >= 16) break
                val catObj = arr.optJSONObject(i) ?: continue
                val emojisArr = catObj.optJSONArray("emojis") ?: continue
                val nameObj = catObj.optJSONObject("name")
                val title = nameObj?.optString(langKey)?.takeIf { it.isNotBlank() }
                    ?: nameObj?.optString(fallbackKey)?.takeIf { it.isNotBlank() }
                    ?: "#${i + 1}"
                val emojis = ArrayList<String>()
                for (j in 0 until emojisArr.length()) {
                    if (emojis.size >= 512 || total >= 2048) break
                    val e = emojisArr.optString(j)
                    if (isValidUnicodeEmoji(e)) {
                        emojis.add(e)
                        total++
                    }
                }
                if (emojis.isNotEmpty()) out.add(Category(title, emojis))
            }
        }
        return out
    }

    private fun isValidUnicodeEmoji(s: String?): Boolean {
        if (s.isNullOrEmpty() || s.length > 16) return false
        var hasGraphic = false
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            if (cp in 0x30..0x39 || cp in 0x41..0x5A || cp in 0x61..0x7A) return false
            if (Character.isWhitespace(cp) || Character.isISOControl(cp)) return false
            if (cp >= 0x2000) hasGraphic = true
        }
        return hasGraphic
    }

    private fun isPrimitiveName(name: String): Boolean =
        name == "boolean" || name == "byte" || name == "char" || name == "short" ||
            name == "int" || name == "long" || name == "float" || name == "double" || name == "void"

    private fun dp(ctx: Context, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), ctx.resources.displayMetrics).toInt()
}
