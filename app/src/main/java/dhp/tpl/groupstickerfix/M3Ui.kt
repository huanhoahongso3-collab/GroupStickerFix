package dhp.tpl.groupstickerfix

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Material 3 Expressive + Monet (Material You) styling helpers using pure Android framework APIs
 * (no AndroidX Material dependency required, safe inside both module and hooked processes).
 */
object M3Ui {
    val fontMedium: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    val fontBold: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.BOLD) }

    object Shape {
        const val EXTRA_SMALL = 4
        const val SMALL = 8
        const val MEDIUM = 12
        const val LARGE = 16
        const val EXTRA_LARGE = 28
        const val FULL = 999
    }

    data class Palette(
        val dark: Boolean,
        val surface: Int,
        val surfaceContainerLow: Int,
        val surfaceContainer: Int,
        val surfaceContainerHigh: Int,
        val surfaceContainerHighest: Int,
        val onSurface: Int,
        val onSurfaceVariant: Int,
        val primary: Int,
        val onPrimary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int,
        val secondaryContainer: Int,
        val onSecondaryContainer: Int,
        val tertiaryContainer: Int,
        val onTertiaryContainer: Int,
        val error: Int,
        val onError: Int,
        val errorContainer: Int,
        val onErrorContainer: Int,
        val outline: Int,
        val outlineVariant: Int,
        val ripple: Int,
    )

    fun isReducedMotion(ctx: Context): Boolean = runCatching {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

    fun dialogWidthPx(ctx: Context, maxDp: Int = 420): Int =
        minOf((ctx.resources.displayMetrics.widthPixels * 0.90f).toInt(), px(ctx, maxDp))

    fun animateDialogEntrance(view: View, ctx: Context) {
        if (isReducedMotion(ctx)) {
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        view.alpha = 0f
        view.scaleX = 0.94f
        view.scaleY = 0.94f
        view.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200)
            .setInterpolator(OvershootInterpolator(1.08f))
            .start()
    }

    fun isDark(ctx: Context, overrideMode: String? = null): Boolean {
        val mode = overrideMode ?: try {
            HookPrefs.string("theme_mode", "system")
        } catch (_: Throwable) {
            "system"
        }
        return when (mode) {
            "dark" -> true
            "light" -> false
            else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
    }

    private fun monetColor(ctx: Context, resId: Int): Int? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try { ctx.getColor(resId) } catch (_: Throwable) { null }
        } else null

    /**
     * Builds a full 5-palette Material You (Monet) color scheme on Android 12+ (`system_accent1..3`,
     * `system_neutral1..2`), falling back to an expressive indigo/violet palette on older versions.
     */
    fun palette(ctx: Context, dark: Boolean = isDark(ctx)): Palette {
        return if (dark) {
            Palette(
                dark = true,
                surface = monetColor(ctx, android.R.color.system_neutral1_900) ?: 0xFF181114.toInt(),
                surfaceContainerLow = monetColor(ctx, android.R.color.system_neutral1_800) ?: 0xFF21191D.toInt(),
                surfaceContainer = monetColor(ctx, android.R.color.system_neutral1_800) ?: 0xFF251D21.toInt(),
                surfaceContainerHigh = monetColor(ctx, android.R.color.system_neutral1_700) ?: 0xFF30272B.toInt(),
                surfaceContainerHighest = monetColor(ctx, android.R.color.system_neutral1_600) ?: 0xFF3B3236.toInt(),
                onSurface = monetColor(ctx, android.R.color.system_neutral1_50) ?: 0xFFEDDFE4.toInt(),
                onSurfaceVariant = monetColor(ctx, android.R.color.system_neutral2_200) ?: 0xFFD4C2C8.toInt(),
                primary = monetColor(ctx, android.R.color.system_accent1_200) ?: 0xFFFFB0CD.toInt(),
                onPrimary = monetColor(ctx, android.R.color.system_accent1_800) ?: 0xFF5D1137.toInt(),
                primaryContainer = monetColor(ctx, android.R.color.system_accent1_700) ?: 0xFF7B294E.toInt(),
                onPrimaryContainer = monetColor(ctx, android.R.color.system_accent1_100) ?: 0xFFFFD8E6.toInt(),
                secondaryContainer = monetColor(ctx, android.R.color.system_accent2_700) ?: 0xFF5A3F49.toInt(),
                onSecondaryContainer = monetColor(ctx, android.R.color.system_accent2_100) ?: 0xFFFFD8E6.toInt(),
                tertiaryContainer = monetColor(ctx, android.R.color.system_accent3_700) ?: 0xFF603F21.toInt(),
                onTertiaryContainer = monetColor(ctx, android.R.color.system_accent3_100) ?: 0xFFFFDCBE.toInt(),
                error = 0xFFFFB4AB.toInt(),
                onError = 0xFF690005.toInt(),
                errorContainer = 0xFF531D23.toInt(),
                onErrorContainer = 0xFFFFB4AB.toInt(),
                outline = monetColor(ctx, android.R.color.system_neutral2_400) ?: 0xFF9D8C92.toInt(),
                outlineVariant = monetColor(ctx, android.R.color.system_neutral2_700) ?: 0xFF504348.toInt(),
                ripple = 0x33FFFFFF,
            )
        } else {
            Palette(
                dark = false,
                surface = monetColor(ctx, android.R.color.system_neutral1_10) ?: 0xFFFFF8F9.toInt(),
                surfaceContainerLow = monetColor(ctx, android.R.color.system_neutral1_50) ?: 0xFFFFF0F3.toInt(),
                surfaceContainer = monetColor(ctx, android.R.color.system_neutral1_50) ?: 0xFFFAEAEE.toInt(),
                surfaceContainerHigh = monetColor(ctx, android.R.color.system_neutral1_100) ?: 0xFFF4E4E8.toInt(),
                surfaceContainerHighest = monetColor(ctx, android.R.color.system_neutral1_200) ?: 0xFFEEDEE3.toInt(),
                onSurface = monetColor(ctx, android.R.color.system_neutral1_900) ?: 0xFF21191C.toInt(),
                onSurfaceVariant = monetColor(ctx, android.R.color.system_neutral2_700) ?: 0xFF514347.toInt(),
                primary = monetColor(ctx, android.R.color.system_accent1_600) ?: 0xFF984065.toInt(),
                onPrimary = Color.WHITE,
                primaryContainer = monetColor(ctx, android.R.color.system_accent1_100) ?: 0xFFFFD8E6.toInt(),
                onPrimaryContainer = monetColor(ctx, android.R.color.system_accent1_900) ?: 0xFF3E0020.toInt(),
                secondaryContainer = monetColor(ctx, android.R.color.system_accent2_100) ?: 0xFFFED9E5.toInt(),
                onSecondaryContainer = monetColor(ctx, android.R.color.system_accent2_900) ?: 0xFF2A151D.toInt(),
                tertiaryContainer = monetColor(ctx, android.R.color.system_accent3_100) ?: 0xFFFFDCBE.toInt(),
                onTertiaryContainer = monetColor(ctx, android.R.color.system_accent3_900) ?: 0xFF2D1600.toInt(),
                error = 0xFFBA1A1A.toInt(),
                onError = Color.WHITE,
                errorContainer = 0xFFFFDAD6.toInt(),
                onErrorContainer = 0xFF410002.toInt(),
                outline = monetColor(ctx, android.R.color.system_neutral2_500) ?: 0xFF837378.toInt(),
                outlineVariant = monetColor(ctx, android.R.color.system_neutral2_200) ?: 0xFFD5C2C7.toInt(),
                ripple = 0x22000000,
            )
        }
    }

    fun px(ctx: Context, dp: Int): Int = (dp * ctx.resources.displayMetrics.density).toInt()

    fun roundedBg(
        fillColor: Int,
        radiusPx: Float,
        strokeColor: Int = 0,
        strokeWidthPx: Int = 0,
        rippleColor: Int? = null,
    ): Drawable {
        val shape = GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = radiusPx
            if (strokeColor != 0 && strokeWidthPx > 0) {
                setStroke(strokeWidthPx, strokeColor)
            }
        }
        return if (rippleColor != null) {
            val mask = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = radiusPx
            }
            RippleDrawable(ColorStateList.valueOf(rippleColor), shape, mask)
        } else {
            shape
        }
    }

    /**
     * Material 3 Expressive segmented list item background: outer corners `24dp`, inner corners `4dp`
     * (matching Android 16 / Pixel M3 Expressive grouped settings cards).
     */
    fun segmentedItemBg(
        ctx: Context,
        index: Int,
        count: Int,
        fillColor: Int,
        rippleColor: Int? = null,
    ): Drawable {
        val outer = px(ctx, 24).toFloat()
        val inner = px(ctx, 4).toFloat()
        val topR = if (index == 0) outer else inner
        val botR = if (index == count - 1) outer else inner
        val radii = floatArrayOf(topR, topR, topR, topR, botR, botR, botR, botR)
        val shape = GradientDrawable().apply {
            setColor(fillColor)
            cornerRadii = radii
        }
        return if (rippleColor != null) {
            val mask = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadii = radii
            }
            RippleDrawable(ColorStateList.valueOf(rippleColor), shape, mask)
        } else {
            shape
        }
    }

    /**
     * Genuine Material 3 Expressive Switch (52dp x 32dp pill track, 16dp -> 24dp morphing thumb
     * with checkmark and spring OvershootInterpolator).
     */
    fun createExpressiveSwitch(
        ctx: Context,
        pal: Palette,
        initialChecked: Boolean,
        onCheckedChange: (Boolean) -> Unit,
    ): android.widget.FrameLayout {
        var checked = initialChecked
        val w = px(ctx, 52)
        val h = px(ctx, 32)
        val thumbOff = px(ctx, 16)
        val thumbOn = px(ctx, 24)
        val padOff = px(ctx, 8)
        val padOn = w - thumbOn - px(ctx, 4)

        val track = android.widget.FrameLayout(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(w, h)
            isClickable = true
            isFocusable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Switch"
                    info.isCheckable = true
                    info.isChecked = checked
                }
            }
        }
        val thumb = TextView(ctx).apply {
            gravity = Gravity.CENTER
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        track.addView(thumb)

        fun render(animate: Boolean) {
            track.background = roundedBg(
                fillColor = if (checked) pal.primary else pal.surfaceContainerHigh,
                radiusPx = h / 2f,
                strokeColor = if (checked) 0 else pal.outlineVariant,
                strokeWidthPx = if (checked) 0 else px(ctx, 2),
            )
            val targetSize = if (checked) thumbOn else thumbOff
            val targetX = if (checked) padOn.toFloat() else padOff.toFloat()
            val targetY = (h - targetSize) / 2f
            thumb.text = if (checked) "✓" else ""
            thumb.setTextColor(pal.primary)
            thumb.background = roundedBg(
                fillColor = if (checked) pal.onPrimary else pal.onSurfaceVariant,
                radiusPx = targetSize / 2f,
            )
            val lp = thumb.layoutParams as android.widget.FrameLayout.LayoutParams
            lp.width = targetSize
            lp.height = targetSize
            thumb.layoutParams = lp
            if (animate && !isReducedMotion(ctx)) {
                thumb.animate().x(targetX).y(targetY).setDuration(200).setInterpolator(OvershootInterpolator(1.3f)).start()
            } else {
                thumb.x = targetX
                thumb.y = targetY
            }
        }

        render(animate = false)
        track.setOnClickListener {
            checked = !checked
            render(animate = true)
            track.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
            onCheckedChange(checked)
        }
        return track
    }

    fun clipRounded(view: View, radiusPx: Float) {
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, radiusPx)
            }
        }
    }

    /** Expressive M3 spring-like press feedback (scale down on touch, overshoot back; respects reduced motion). */
    fun applyExpressivePress(view: View) {
        view.setOnTouchListener { v, ev ->
            if (isReducedMotion(v.context)) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(OvershootInterpolator(1.6f)).start()
            }
            false
        }
    }

    /**
     * Expressive M3 squircle overlay icon button (16dp rounded container, Monet tonal surface,
     * subtle 1dp outline, elevation, ripple, and spring press feedback).
     */
    fun expressiveOverlayIconButton(
        ctx: Context,
        iconRes: Int,
        tagName: String? = null,
        containerColor: Int? = null,
        iconColor: Int? = null,
        strokeColor: Int? = null,
        contentDesc: String? = null,
        onClick: () -> Unit,
    ): ImageButton {
        val pal = palette(ctx, dark = true)
        val pad = px(ctx, 10)
        val radius = px(ctx, Shape.LARGE).toFloat()
        return ImageButton(ctx).apply {
            if (tagName != null) tag = tagName
            if (contentDesc != null) contentDescription = contentDesc
            minimumWidth = px(ctx, 48)
            minimumHeight = px(ctx, 48)
            setImageResource(iconRes)
            setColorFilter(iconColor ?: pal.onSurface)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = roundedBg(
                fillColor = containerColor ?: withAlpha(pal.surfaceContainer, 0xCC),
                radiusPx = radius,
                strokeColor = strokeColor ?: withAlpha(pal.outlineVariant, 0xAA),
                strokeWidthPx = px(ctx, 1),
                rippleColor = pal.ripple,
            )
            elevation = px(ctx, 6).toFloat()
            setPadding(pad, pad, pad, pad)
            applyExpressivePress(this)
            setOnClickListener { onClick() }
        }
    }

    fun pillTextStyle(
        view: TextView,
        bgColor: Int,
        textColor: Int,
        strokeColor: Int = 0,
        rippleColor: Int? = null,
    ) {
        val ctx = view.context
        val resolvedRipple = rippleColor ?: if (Color.luminance(bgColor) > 0.5f) 0x22000000 else 0x33FFFFFF
        view.setTextColor(textColor)
        view.gravity = Gravity.CENTER
        view.background = roundedBg(
            fillColor = bgColor,
            radiusPx = px(ctx, Shape.FULL).toFloat(),
            strokeColor = strokeColor,
            strokeWidthPx = if (strokeColor != 0) px(ctx, 1) else 0,
            rippleColor = resolvedRipple,
        )
        applyExpressivePress(view)
    }

    fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    /** Configures status bar and navigation bar colors + icon appearance properly on Android 9–16. */
    @Suppress("DEPRECATION")
    fun applySystemBars(window: Window?, surfaceColor: Int, dark: Boolean) {
        window ?: return
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
            window.statusBarColor = surfaceColor
            window.navigationBarColor = surfaceColor
            if (window.peekDecorView() == null) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(if (!dark) mask else 0, mask)
            } else {
                var flags = window.decorView.systemUiVisibility
                flags = if (!dark) {
                    flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                } else {
                    flags and (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR).inv()
                }
                window.decorView.systemUiVisibility = flags
            }
        } catch (_: Throwable) {}
    }

    internal fun maxHeightScrollView(ctx: Context, maxHeightPx: Int): ScrollView = object : ScrollView(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val capped = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, capped)
        }
    }.apply { isVerticalScrollBarEnabled = false }

    /** Creates a circular avatar view showing [avatarBmp] or a Monet-tinted initial fallback. */
    fun createAvatarView(
        ctx: Context,
        pal: Palette,
        sizeDp: Int,
        fallbackLabel: String,
        avatarBmp: Bitmap? = null,
    ): android.widget.FrameLayout {
        val sizePx = px(ctx, sizeDp)
        return android.widget.FrameLayout(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(sizePx, sizePx)
            background = roundedBg(pal.primaryContainer, sizePx / 2f)
            clipRounded(this, sizePx / 2f)
            if (avatarBmp != null) {
                addView(
                    ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setImageBitmap(avatarBmp)
                    },
                    android.widget.FrameLayout.LayoutParams(sizePx, sizePx),
                )
            } else {
                val ch = fallbackLabel.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                addView(
                    TextView(ctx).apply {
                        text = ch
                        textSize = (sizeDp * 0.44f).coerceAtLeast(10f)
                        setTextColor(pal.onPrimaryContainer)
                        setTypeface(typeface, Typeface.BOLD)
                        gravity = Gravity.CENTER
                    },
                    android.widget.FrameLayout.LayoutParams(sizePx, sizePx),
                )
            }
        }
    }

    data class AvatarChoiceItem(
        val title: String,
        val subtitle: String,
        val fallbackGlyph: String,
        val avatar: Bitmap? = null,
    )

    /**
     * Material 3 Expressive person-picker dialog with circular avatars, segmented pill rows,
     * and Monet selection highlights.
     */
    fun showExpressiveAvatarChoiceDialog(
        ctx: Context,
        title: String,
        items: List<AvatarChoiceItem>,
        selectedIndex: Int,
        onSelect: (Int) -> Unit,
        dark: Boolean = isDark(ctx),
    ): Dialog {
        val pal = palette(ctx, dark)
        val dialog = Dialog(ctx).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(pal.surfaceContainerHigh, px(ctx, Shape.EXTRA_LARGE).toFloat())
            elevation = px(ctx, 16).toFloat()
            setPadding(px(ctx, 20), px(ctx, 22), px(ctx, 20), px(ctx, 16))
        }

        card.addView(TextView(ctx).apply {
            text = title
            textSize = 20f
            setTextColor(pal.onSurface)
            typeface = fontBold
            setPadding(px(ctx, 4), 0, px(ctx, 4), px(ctx, 14))
        })

        val listCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var selectedRow: View? = null
        items.forEachIndexed { idx, item ->
            val selected = idx == selectedIndex
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(ctx, 12), px(ctx, 10), px(ctx, 14), px(ctx, 10))
                background = segmentedItemBg(
                    ctx = ctx,
                    index = idx,
                    count = items.size,
                    fillColor = if (selected) pal.primaryContainer else pal.surfaceContainer,
                    rippleColor = pal.ripple,
                )
                applyExpressivePress(this)
                setOnClickListener {
                    dialog.dismiss()
                    onSelect(idx)
                }
            }
            if (selected) selectedRow = row
            val av = createAvatarView(ctx, pal, 38, item.fallbackGlyph, item.avatar)
            row.addView(av, LinearLayout.LayoutParams(px(ctx, 38), px(ctx, 38)).apply {
                marginEnd = px(ctx, 12)
            })
            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(ctx).apply {
                text = item.title
                textSize = 15f
                typeface = fontBold
                setTextColor(if (selected) pal.onPrimaryContainer else pal.onSurface)
            })
            textCol.addView(TextView(ctx).apply {
                text = item.subtitle
                textSize = 12f
                typeface = fontMedium
                setTextColor(if (selected) pal.onPrimaryContainer else pal.onSurfaceVariant)
            })
            row.addView(textCol)
            if (selected) {
                row.addView(TextView(ctx).apply {
                    text = "✓"
                    textSize = 15f
                    typeface = fontBold
                    setTextColor(pal.onPrimaryContainer)
                    setPadding(px(ctx, 8), 0, 0, 0)
                })
            }
            listCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (idx < items.lastIndex) bottomMargin = px(ctx, 3)
            })
        }

        val maxH = (ctx.resources.displayMetrics.heightPixels * 0.56f).toInt()
        val scroll = maxHeightScrollView(ctx, maxH).apply { addView(listCol) }
        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val cancelBtn = TextView(ctx).apply {
            text = Strings.cancel(ctx)
            textSize = 13.5f
            typeface = fontBold
            minimumHeight = px(ctx, 44)
            setPadding(px(ctx, 18), px(ctx, 10), px(ctx, 18), px(ctx, 10))
            pillTextStyle(this, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
            setOnClickListener { dialog.dismiss() }
        }
        val footer = LinearLayout(ctx).apply {
            gravity = Gravity.END
            setPadding(0, px(ctx, 12), 0, 0)
            addView(cancelBtn)
        }
        card.addView(footer)

        dialog.setContentView(card)
        dialog.window?.setLayout(
            dialogWidthPx(ctx),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        dialog.show()
        selectedRow?.let { target ->
            scroll.post {
                scroll.scrollTo(0, (target.top - scroll.height / 3).coerceAtLeast(0))
            }
        }
        animateDialogEntrance(card, ctx)
        return dialog
    }

    /**
     * Shows a Material 3 Expressive dialog (`28dp` rounded `surfaceContainer`, Monet colors,
     * full-pill action buttons, and spring entrance animation) instead of stock `AlertDialog`.
     */
    fun showExpressiveDialog(
        ctx: Context,
        title: String,
        message: String? = null,
        positiveText: String? = null,
        destructive: Boolean = false,
        onPositive: (() -> Unit)? = null,
        negativeText: String? = Strings.cancel(ctx),
        onNegative: (() -> Unit)? = null,
        dark: Boolean = isDark(ctx),
    ): Dialog {
        val pal = palette(ctx, dark)
        val dialog = Dialog(ctx).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(pal.surfaceContainerHigh, px(ctx, Shape.EXTRA_LARGE).toFloat())
            elevation = px(ctx, 16).toFloat()
            setPadding(px(ctx, 24), px(ctx, 24), px(ctx, 24), px(ctx, 20))
        }

        card.addView(TextView(ctx).apply {
            text = title
            textSize = 20f
            setTextColor(pal.onSurface)
            typeface = fontBold
            letterSpacing = -0.01f
        })

        if (!message.isNullOrBlank()) {
            card.addView(TextView(ctx).apply {
                text = message
                textSize = 14f
                typeface = fontMedium
                setTextColor(pal.onSurfaceVariant)
                setLineSpacing(px(ctx, 3).toFloat(), 1f)
                setPadding(0, px(ctx, 10), 0, 0)
            })
        }

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, px(ctx, 22), 0, 0)
        }

        if (negativeText != null) {
            val negBtn = TextView(ctx).apply {
                text = negativeText
                textSize = 13.5f
                typeface = fontBold
                minimumHeight = px(ctx, 44)
                setPadding(px(ctx, 18), px(ctx, 10), px(ctx, 18), px(ctx, 10))
                pillTextStyle(this, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
                setOnClickListener {
                    dialog.dismiss()
                    onNegative?.invoke()
                }
            }
            btnRow.addView(negBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (positiveText != null) marginEnd = px(ctx, 10)
            })
        }

        if (positiveText != null) {
            val posBg = if (destructive) pal.errorContainer else pal.primary
            val posFg = if (destructive) pal.onErrorContainer else pal.onPrimary
            val posBtn = TextView(ctx).apply {
                text = positiveText
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                minimumHeight = px(ctx, 44)
                setPadding(px(ctx, 20), px(ctx, 10), px(ctx, 20), px(ctx, 10))
                pillTextStyle(this, posBg, posFg, rippleColor = pal.ripple)
                setOnClickListener {
                    dialog.dismiss()
                    onPositive?.invoke()
                }
            }
            btnRow.addView(posBtn)
        }

        card.addView(btnRow)
        dialog.setContentView(card)
        dialog.window?.setLayout(
            dialogWidthPx(ctx),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        dialog.show()
        animateDialogEntrance(card, ctx)
        return dialog
    }

    /**
     * Shows a Material 3 Expressive single-choice list dialog with segmented group rows (`24dp`/`4dp`)
     * and Monet selection highlights.
     */
    fun showExpressiveChoiceDialog(
        ctx: Context,
        title: String,
        items: List<String>,
        selectedIndex: Int,
        onSelect: (Int) -> Unit,
        dark: Boolean = isDark(ctx),
    ): Dialog {
        val pal = palette(ctx, dark)
        val dialog = Dialog(ctx).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(pal.surfaceContainerHigh, px(ctx, Shape.EXTRA_LARGE).toFloat())
            elevation = px(ctx, 16).toFloat()
            setPadding(px(ctx, 20), px(ctx, 22), px(ctx, 20), px(ctx, 16))
        }

        card.addView(TextView(ctx).apply {
            text = title
            textSize = 20f
            setTextColor(pal.onSurface)
            typeface = fontBold
            setPadding(px(ctx, 4), 0, px(ctx, 4), px(ctx, 12))
        })

        val listCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var selectedRow: View? = null
        items.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val row = TextView(ctx).apply {
                text = if (selected) "✓  $label" else label
                textSize = 14.5f
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(ctx, 48)
                typeface = if (selected) fontBold else fontMedium
                setTextColor(if (selected) pal.onPrimaryContainer else pal.onSurface)
                setPadding(px(ctx, 16), px(ctx, 12), px(ctx, 16), px(ctx, 12))
                background = segmentedItemBg(
                    ctx = ctx,
                    index = idx,
                    count = items.size,
                    fillColor = if (selected) pal.primaryContainer else pal.surfaceContainer,
                    rippleColor = pal.ripple,
                )
                applyExpressivePress(this)
                setOnClickListener {
                    dialog.dismiss()
                    onSelect(idx)
                }
            }
            if (selected) selectedRow = row
            listCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (idx < items.lastIndex) bottomMargin = px(ctx, 3)
            })
        }

        val maxH = (ctx.resources.displayMetrics.heightPixels * 0.55f).toInt()
        val scroll = maxHeightScrollView(ctx, maxH).apply { addView(listCol) }
        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val cancelBtn = TextView(ctx).apply {
            text = Strings.cancel(ctx)
            textSize = 13.5f
            typeface = fontBold
            minimumHeight = px(ctx, 44)
            setPadding(px(ctx, 18), px(ctx, 10), px(ctx, 18), px(ctx, 10))
            pillTextStyle(this, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
            setOnClickListener { dialog.dismiss() }
        }
        val footer = LinearLayout(ctx).apply {
            gravity = Gravity.END
            setPadding(0, px(ctx, 12), 0, 0)
            addView(cancelBtn)
        }
        card.addView(footer)

        dialog.setContentView(card)
        dialog.window?.setLayout(
            dialogWidthPx(ctx),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        dialog.show()
        selectedRow?.let { target ->
            scroll.post {
                scroll.scrollTo(0, (target.top - scroll.height / 3).coerceAtLeast(0))
            }
        }
        animateDialogEntrance(card, ctx)
        return dialog
    }

    /**
     * Shows a Material 3 Expressive numeric input dialog (1..[Prefs.AUTO_DELETE_MAX_DAYS])
     * with inline validation and pill action buttons.
     */
    fun showExpressiveNumberInputDialog(
        ctx: Context,
        title: String,
        message: String? = null,
        hint: String = "",
        initialValue: String = "",
        positiveText: String = Strings.save(Strings.isVietnamese(ctx)),
        onConfirm: (Int) -> Unit,
        dark: Boolean = isDark(ctx),
    ): Dialog {
        val vi = Strings.isVietnamese(ctx)
        val pal = palette(ctx, dark)
        val dialog = Dialog(ctx).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(pal.surfaceContainerHigh, px(ctx, Shape.EXTRA_LARGE).toFloat())
            elevation = px(ctx, 16).toFloat()
            setPadding(px(ctx, 24), px(ctx, 24), px(ctx, 24), px(ctx, 20))
        }

        card.addView(TextView(ctx).apply {
            text = title
            textSize = 20f
            setTextColor(pal.onSurface)
            typeface = fontBold
            letterSpacing = -0.01f
        })

        if (!message.isNullOrBlank()) {
            card.addView(TextView(ctx).apply {
                text = message
                textSize = 14f
                typeface = fontMedium
                setTextColor(pal.onSurfaceVariant)
                setLineSpacing(px(ctx, 3).toFloat(), 1f)
                setPadding(0, px(ctx, 8), 0, 0)
            })
        }

        val input = android.widget.EditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            setHint(hint)
            setText(initialValue)
            if (initialValue.isNotEmpty()) setSelection(initialValue.length)
            textSize = 16f
            typeface = fontMedium
            setTextColor(pal.onSurface)
            setHintTextColor(pal.onSurfaceVariant)
            setPadding(px(ctx, 16), px(ctx, 14), px(ctx, 16), px(ctx, 14))
            background = roundedBg(
                fillColor = pal.surfaceContainer,
                radiusPx = px(ctx, Shape.MEDIUM).toFloat(),
                strokeColor = pal.outlineVariant,
                strokeWidthPx = px(ctx, 1),
            )
        }
        card.addView(
            input,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = px(ctx, 16) },
        )

        val errTv = TextView(ctx).apply {
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(pal.error)
            visibility = View.GONE
            setPadding(px(ctx, 4), px(ctx, 6), px(ctx, 4), 0)
        }
        card.addView(errTv)

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, px(ctx, 20), 0, 0)
        }

        val negBtn = TextView(ctx).apply {
            text = Strings.cancel(vi)
            textSize = 13.5f
            typeface = fontBold
            minimumHeight = px(ctx, 44)
            setPadding(px(ctx, 18), px(ctx, 10), px(ctx, 18), px(ctx, 10))
            pillTextStyle(this, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
            setOnClickListener { dialog.dismiss() }
        }
        btnRow.addView(
            negBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = px(ctx, 10)
            },
        )

        val posBtn = TextView(ctx).apply {
            text = positiveText
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(ctx, 44)
            setPadding(px(ctx, 20), px(ctx, 10), px(ctx, 20), px(ctx, 10))
            pillTextStyle(this, pal.primary, pal.onPrimary, rippleColor = pal.ripple)
            setOnClickListener {
                val parsed = input.text?.toString()?.trim()?.toIntOrNull()
                if (parsed == null || parsed !in 1..Prefs.AUTO_DELETE_MAX_DAYS) {
                    errTv.text = Strings.autoDeleteInvalidDays(vi)
                    errTv.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                dialog.dismiss()
                onConfirm(parsed)
            }
        }
        btnRow.addView(posBtn)

        card.addView(btnRow)
        dialog.setContentView(card)
        dialog.window?.setLayout(dialogWidthPx(ctx), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
        animateDialogEntrance(card, ctx)
        return dialog
    }

    // =========================================================================
    // Material 3 Expressive Icons, Navigation Bar, Segmented Buttons & Progress
    // =========================================================================

    enum class IconKind {
        TUNE,
        UPDATE,
        INFO,
        CODE,
        BOOK,
        OPEN_EXTERNAL,
        CHEVRON_RIGHT,
        CHEVRON_LEFT,
        PALETTE,
        LANGUAGE,
        RELEASE_TAG,
        CHECK_CIRCLE,
        ARROW_BACK,
        CLOSE,
        FILTER,
        DOWNLOAD,
        UPLOAD,
        DELETE,
        BACKUP,
        RESTORE,
        SELECT_ALL,
        PHOTO_LIBRARY,
        PLAY,
        SCHEDULE,
    }

    /**
     * Pure-Android Canvas vector-style Material Symbol drawable (`2dp` rounded-cap stroke,
     * zero XML resource IDs — safe inside both module and hooked processes).
     */
    fun createIconDrawable(ctx: Context, kind: IconKind, color: Int, sizeDp: Int = 24): Drawable {
        val sizePx = px(ctx, sizeDp)
        return object : Drawable() {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx

            override fun draw(canvas: Canvas) {
                val b = bounds
                val w = b.width().toFloat()
                val h = b.height().toFloat()
                if (w <= 0f || h <= 0f) return
                val s = minOf(w, h)
                val ox = b.left + (w - s) / 2f
                val oy = b.top + (h - s) / 2f
                fun u(v: Float) = v * (s / 24f)
                p.strokeWidth = u(1.9f)
                canvas.save()
                canvas.translate(ox, oy)
                when (kind) {
                    IconKind.TUNE -> {
                        canvas.drawLine(u(4f), u(7f), u(8f), u(7f), p)
                        canvas.drawCircle(u(10.5f), u(7f), u(2.2f), p)
                        canvas.drawLine(u(13f), u(7f), u(20f), u(7f), p)

                        canvas.drawLine(u(4f), u(12f), u(13f), u(12f), p)
                        canvas.drawCircle(u(15.5f), u(12f), u(2.2f), p)
                        canvas.drawLine(u(18f), u(12f), u(20f), u(12f), p)

                        canvas.drawLine(u(4f), u(17f), u(6f), u(17f), p)
                        canvas.drawCircle(u(8.5f), u(17f), u(2.2f), p)
                        canvas.drawLine(u(11f), u(17f), u(20f), u(17f), p)
                    }
                    IconKind.UPDATE -> {
                        canvas.drawCircle(u(12f), u(12f), u(8.5f), p)
                        canvas.drawLine(u(12f), u(7.5f), u(12f), u(15f), p)
                        canvas.drawLine(u(8.8f), u(12.2f), u(12f), u(15.4f), p)
                        canvas.drawLine(u(15.2f), u(12.2f), u(12f), u(15.4f), p)
                    }
                    IconKind.INFO -> {
                        canvas.drawCircle(u(12f), u(12f), u(8.5f), p)
                        canvas.drawCircle(u(12f), u(8.1f), u(0.95f), fillP)
                        canvas.drawLine(u(12f), u(11.3f), u(12f), u(16.2f), p)
                    }
                    IconKind.CODE -> {
                        val path = Path().apply {
                            moveTo(u(8.2f), u(8f))
                            lineTo(u(4f), u(12f))
                            lineTo(u(8.2f), u(16f))
                            moveTo(u(15.8f), u(8f))
                            lineTo(u(20f), u(12f))
                            lineTo(u(15.8f), u(16f))
                            moveTo(u(13.2f), u(6f))
                            lineTo(u(10.8f), u(18f))
                        }
                        canvas.drawPath(path, p)
                    }
                    IconKind.BOOK -> {
                        val left = Path().apply {
                            moveTo(u(12f), u(6.5f))
                            cubicTo(u(9.5f), u(5f), u(6.5f), u(5f), u(4f), u(6.2f))
                            lineTo(u(4f), u(17.8f))
                            cubicTo(u(6.5f), u(16.6f), u(9.5f), u(16.6f), u(12f), u(18.2f))
                        }
                        val right = Path().apply {
                            moveTo(u(12f), u(6.5f))
                            cubicTo(u(14.5f), u(5f), u(17.5f), u(5f), u(20f), u(6.2f))
                            lineTo(u(20f), u(17.8f))
                            cubicTo(u(17.5f), u(16.6f), u(14.5f), u(16.6f), u(12f), u(18.2f))
                        }
                        canvas.drawPath(left, p)
                        canvas.drawPath(right, p)
                        canvas.drawLine(u(12f), u(6.5f), u(12f), u(18.2f), p)
                    }
                    IconKind.OPEN_EXTERNAL -> {
                        val box = Path().apply {
                            moveTo(u(10f), u(6.5f))
                            lineTo(u(6.5f), u(6.5f))
                            lineTo(u(6.5f), u(17.5f))
                            lineTo(u(17.5f), u(17.5f))
                            lineTo(u(17.5f), u(14f))
                        }
                        canvas.drawPath(box, p)
                        canvas.drawLine(u(11.5f), u(12.5f), u(18.5f), u(5.5f), p)
                        canvas.drawLine(u(13.5f), u(5.5f), u(18.5f), u(5.5f), p)
                        canvas.drawLine(u(18.5f), u(5.5f), u(18.5f), u(10.5f), p)
                    }
                    IconKind.CHEVRON_RIGHT -> {
                        canvas.drawLine(u(9.5f), u(6.5f), u(15f), u(12f), p)
                        canvas.drawLine(u(15f), u(12f), u(9.5f), u(17.5f), p)
                    }
                    IconKind.PALETTE -> {
                        canvas.drawCircle(u(12f), u(12f), u(8.5f), p)
                        canvas.drawCircle(u(9f), u(10.5f), u(1.1f), fillP)
                        canvas.drawCircle(u(12.5f), u(8.2f), u(1.1f), fillP)
                        canvas.drawCircle(u(15.6f), u(11f), u(1.1f), fillP)
                        canvas.drawCircle(u(11f), u(15f), u(1.1f), fillP)
                    }
                    IconKind.LANGUAGE -> {
                        canvas.drawCircle(u(12f), u(12f), u(8.5f), p)
                        canvas.drawOval(RectF(u(8.2f), u(3.5f), u(15.8f), u(20.5f)), p)
                        canvas.drawLine(u(3.8f), u(12f), u(20.2f), u(12f), p)
                        canvas.drawLine(u(5.2f), u(8f), u(18.8f), u(8f), p)
                        canvas.drawLine(u(5.2f), u(16f), u(18.8f), u(16f), p)
                    }
                    IconKind.RELEASE_TAG -> {
                        val path = Path().apply {
                            moveTo(u(4.5f), u(11.5f))
                            lineTo(u(11.5f), u(4.5f))
                            lineTo(u(18.5f), u(4.5f))
                            lineTo(u(18.5f), u(11.5f))
                            lineTo(u(11.5f), u(18.5f))
                            close()
                        }
                        canvas.drawPath(path, p)
                        canvas.drawCircle(u(15f), u(8f), u(1.2f), fillP)
                    }
                    IconKind.CHECK_CIRCLE -> {
                        canvas.drawCircle(u(12f), u(12f), u(8.5f), p)
                        canvas.drawLine(u(8.4f), u(12.2f), u(11f), u(14.8f), p)
                        canvas.drawLine(u(11f), u(14.8f), u(16f), u(9.6f), p)
                    }
                    IconKind.ARROW_BACK -> {
                        canvas.drawLine(u(19f), u(12f), u(5f), u(12f), p)
                        canvas.drawLine(u(11f), u(6f), u(5f), u(12f), p)
                        canvas.drawLine(u(11f), u(18f), u(5f), u(12f), p)
                    }
                    IconKind.CHEVRON_LEFT -> {
                        canvas.drawLine(u(14.5f), u(6.5f), u(9f), u(12f), p)
                        canvas.drawLine(u(9f), u(12f), u(14.5f), u(17.5f), p)
                    }
                    IconKind.CLOSE -> {
                        canvas.drawLine(u(6.5f), u(6.5f), u(17.5f), u(17.5f), p)
                        canvas.drawLine(u(17.5f), u(6.5f), u(6.5f), u(17.5f), p)
                    }
                    IconKind.FILTER -> {
                        val path = Path().apply {
                            moveTo(u(4f), u(5.5f))
                            lineTo(u(20f), u(5.5f))
                            lineTo(u(14f), u(12.2f))
                            lineTo(u(14f), u(18.5f))
                            lineTo(u(10f), u(16.5f))
                            lineTo(u(10f), u(12.2f))
                            close()
                        }
                        canvas.drawPath(path, p)
                    }
                    IconKind.DOWNLOAD -> {
                        canvas.drawLine(u(12f), u(4.5f), u(12f), u(14.5f), p)
                        canvas.drawLine(u(8f), u(10.8f), u(12f), u(14.8f), p)
                        canvas.drawLine(u(16f), u(10.8f), u(12f), u(14.8f), p)
                        val tray = Path().apply {
                            moveTo(u(5f), u(15.5f))
                            lineTo(u(5f), u(18.5f))
                            lineTo(u(19f), u(18.5f))
                            lineTo(u(19f), u(15.5f))
                        }
                        canvas.drawPath(tray, p)
                    }
                    IconKind.UPLOAD -> {
                        canvas.drawLine(u(12f), u(14.8f), u(12f), u(4.8f), p)
                        canvas.drawLine(u(8f), u(8.5f), u(12f), u(4.5f), p)
                        canvas.drawLine(u(16f), u(8.5f), u(12f), u(4.5f), p)
                        val tray = Path().apply {
                            moveTo(u(5f), u(15.5f))
                            lineTo(u(5f), u(18.5f))
                            lineTo(u(19f), u(18.5f))
                            lineTo(u(19f), u(15.5f))
                        }
                        canvas.drawPath(tray, p)
                    }
                    IconKind.DELETE -> {
                        canvas.drawLine(u(5f), u(7f), u(19f), u(7f), p)
                        canvas.drawLine(u(9.5f), u(4.5f), u(14.5f), u(4.5f), p)
                        val bin = Path().apply {
                            moveTo(u(7f), u(7f))
                            lineTo(u(7.8f), u(19f))
                            lineTo(u(16.2f), u(19f))
                            lineTo(u(17f), u(7f))
                        }
                        canvas.drawPath(bin, p)
                        canvas.drawLine(u(10.3f), u(10.5f), u(10.3f), u(15.8f), p)
                        canvas.drawLine(u(13.7f), u(10.5f), u(13.7f), u(15.8f), p)
                    }
                    IconKind.BACKUP -> {
                        canvas.drawRoundRect(RectF(u(4f), u(5f), u(20f), u(9f)), u(1.2f), u(1.2f), p)
                        val box = Path().apply {
                            moveTo(u(5.5f), u(9f))
                            lineTo(u(5.5f), u(19f))
                            lineTo(u(18.5f), u(19f))
                            lineTo(u(18.5f), u(9f))
                        }
                        canvas.drawPath(box, p)
                        canvas.drawLine(u(12f), u(11.5f), u(12f), u(16.2f), p)
                        canvas.drawLine(u(9.6f), u(14f), u(12f), u(16.4f), p)
                        canvas.drawLine(u(14.4f), u(14f), u(12f), u(16.4f), p)
                    }
                    IconKind.RESTORE -> {
                        canvas.drawArc(RectF(u(5f), u(5f), u(19f), u(19f)), -60f, 290f, false, p)
                        canvas.drawLine(u(5f), u(7f), u(5f), u(11.5f), p)
                        canvas.drawLine(u(5f), u(11.5f), u(9.5f), u(11.5f), p)
                    }
                    IconKind.SELECT_ALL -> {
                        canvas.drawRoundRect(RectF(u(4.5f), u(4.5f), u(19.5f), u(19.5f)), u(3f), u(3f), p)
                        canvas.drawLine(u(8.2f), u(12.2f), u(11f), u(15f), p)
                        canvas.drawLine(u(11f), u(15f), u(16f), u(9.5f), p)
                    }
                    IconKind.PHOTO_LIBRARY -> {
                        canvas.drawRoundRect(RectF(u(6.5f), u(4.5f), u(19.5f), u(17f)), u(2.2f), u(2.2f), p)
                        val back = Path().apply {
                            moveTo(u(4.5f), u(8f))
                            lineTo(u(4.5f), u(19.5f))
                            lineTo(u(16f), u(19.5f))
                        }
                        canvas.drawPath(back, p)
                        canvas.drawCircle(u(10.5f), u(8.8f), u(1.2f), fillP)
                        val mtn = Path().apply {
                            moveTo(u(7.8f), u(14.8f))
                            lineTo(u(11.2f), u(11.2f))
                            lineTo(u(13.8f), u(13.8f))
                            lineTo(u(15.6f), u(12f))
                            lineTo(u(18.2f), u(14.8f))
                        }
                        canvas.drawPath(mtn, p)
                    }
                    IconKind.PLAY -> {
                        val tri = Path().apply {
                            moveTo(u(8f), u(5.5f))
                            lineTo(u(18.5f), u(12f))
                            lineTo(u(8f), u(18.5f))
                            close()
                        }
                        canvas.drawPath(tri, fillP)
                    }
                    IconKind.SCHEDULE -> {
                        canvas.drawCircle(u(12f), u(12f), u(8.5f), p)
                        canvas.drawLine(u(12f), u(12f), u(12f), u(7.5f), p)
                        canvas.drawLine(u(12f), u(12f), u(15.5f), u(14f), p)
                    }
                }
                canvas.restore()
            }

            override fun setAlpha(alpha: Int) {
                p.alpha = alpha
                fillP.alpha = alpha
            }

            override fun setColorFilter(colorFilter: ColorFilter?) {
                p.colorFilter = colorFilter
                fillP.colorFilter = colorFilter
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    data class NavTab(val id: String, val label: String, val icon: IconKind)

    class NavBarHandle(
        val view: View,
        val setSelected: (index: Int) -> Unit,
        val setBadge: (index: Int, visible: Boolean) -> Unit,
    )

    /**
     * Genuine Material 3 Expressive Navigation Bar (`surfaceContainer`, active `64x32dp` pill
     * indicator in `secondaryContainer`, optional `8dp` error badge dot, `12sp` label).
     */
    fun createNavigationBar(
        ctx: Context,
        pal: Palette,
        tabs: List<NavTab>,
        initialIndex: Int = 0,
        onSelect: (index: Int) -> Unit,
    ): NavBarHandle {
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surfaceContainer)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(ctx, 80)
            setPadding(px(ctx, 8), px(ctx, 10), px(ctx, 8), px(ctx, 10))
        }
        outer.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val pillViews = ArrayList<android.widget.FrameLayout>()
        val iconViews = ArrayList<ImageView>()
        val labelViews = ArrayList<TextView>()
        val badgeViews = ArrayList<View>()
        val tabContainers = ArrayList<LinearLayout>()
        var currentIdx = initialIndex.coerceIn(0, tabs.lastIndex)

        fun renderTab(idx: Int, animate: Boolean) {
            val active = idx == currentIdx
            val pill = pillViews[idx]
            val icon = iconViews[idx]
            val label = labelViews[idx]
            val container = tabContainers[idx]
            container.isSelected = active
            pill.background = if (active) {
                roundedBg(pal.secondaryContainer, px(ctx, Shape.FULL).toFloat())
            } else {
                null
            }
            if (active && animate && !isReducedMotion(ctx)) {
                pill.scaleX = 0.78f
                pill.animate().scaleX(1f).setDuration(200).setInterpolator(OvershootInterpolator(1.2f)).start()
            } else {
                pill.scaleX = 1f
            }
            icon.setImageDrawable(
                createIconDrawable(
                    ctx,
                    tabs[idx].icon,
                    if (active) pal.onSecondaryContainer else pal.onSurfaceVariant,
                    22,
                ),
            )
            label.setTextColor(if (active) pal.onSurface else pal.onSurfaceVariant)
            label.typeface = if (active) fontBold else fontMedium
        }

        tabs.forEachIndexed { idx, tab ->
            val tabCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = px(ctx, 60)
                isClickable = true
                isFocusable = true
                contentDescription = tab.label
                background = roundedBg(Color.TRANSPARENT, px(ctx, Shape.LARGE).toFloat(), rippleColor = pal.ripple)
                applyExpressivePress(this)
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.isSelected = idx == currentIdx
                    }
                }
                setOnClickListener {
                    if (idx == currentIdx) return@setOnClickListener
                    val prev = currentIdx
                    currentIdx = idx
                    renderTab(prev, animate = false)
                    renderTab(idx, animate = true)
                    onSelect(idx)
                }
            }

            val indicatorFrame = android.widget.FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(px(ctx, 64), px(ctx, 32))
            }
            val pillBg = android.widget.FrameLayout(ctx)
            indicatorFrame.addView(
                pillBg,
                android.widget.FrameLayout.LayoutParams(px(ctx, 64), px(ctx, 32), Gravity.CENTER),
            )
            val iconIv = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            indicatorFrame.addView(
                iconIv,
                android.widget.FrameLayout.LayoutParams(px(ctx, 22), px(ctx, 22), Gravity.CENTER),
            )
            val badgeDot = View(ctx).apply {
                background = roundedBg(pal.error, px(ctx, Shape.FULL).toFloat())
                visibility = View.GONE
            }
            indicatorFrame.addView(
                badgeDot,
                android.widget.FrameLayout.LayoutParams(px(ctx, 8), px(ctx, 8), Gravity.TOP or Gravity.END).apply {
                    topMargin = px(ctx, 4)
                    marginEnd = px(ctx, 14)
                },
            )
            tabCol.addView(indicatorFrame)

            val labelTv = TextView(ctx).apply {
                text = tab.label
                textSize = 12f
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(0, px(ctx, 4), 0, 0)
            }
            tabCol.addView(labelTv)

            pillViews.add(pillBg)
            iconViews.add(iconIv)
            labelViews.add(labelTv)
            badgeViews.add(badgeDot)
            tabContainers.add(tabCol)
            row.addView(tabCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            renderTab(idx, animate = false)
        }

        return NavBarHandle(
            view = outer,
            setSelected = { idx ->
                val target = idx.coerceIn(0, tabs.lastIndex)
                if (target != currentIdx) {
                    val prev = currentIdx
                    currentIdx = target
                    renderTab(prev, animate = false)
                    renderTab(target, animate = true)
                }
            },
            setBadge = { idx, visible ->
                badgeViews.getOrNull(idx)?.visibility = if (visible) View.VISIBLE else View.GONE
            },
        )
    }

    /**
     * Material 3 Expressive connected segmented button group (`48dp`, outer `24dp` / inner `4dp`,
     * `3dp` gap, `secondaryContainer` + checkmark when selected).
     */
    fun createSegmentedButtons(
        ctx: Context,
        pal: Palette,
        options: List<String>,
        selectedIndex: Int,
        onSelect: (index: Int) -> Unit,
    ): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btns = ArrayList<TextView>(options.size)
        var current = selectedIndex.coerceIn(0, options.lastIndex)

        fun render() {
            val outer = px(ctx, 24).toFloat()
            val inner = px(ctx, 6).toFloat()
            btns.forEachIndexed { idx, tv ->
                val sel = idx == current
                val leftR = if (idx == 0) outer else inner
                val rightR = if (idx == btns.lastIndex) outer else inner
                val radii = floatArrayOf(leftR, leftR, rightR, rightR, rightR, rightR, leftR, leftR)
                val shape = GradientDrawable().apply {
                    setColor(if (sel) pal.secondaryContainer else pal.surfaceContainerHighest)
                    cornerRadii = radii
                }
                val mask = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadii = radii
                }
                tv.text = if (sel) "✓ ${options[idx]}" else options[idx]
                tv.isSelected = sel
                tv.setTextColor(if (sel) pal.onSecondaryContainer else pal.onSurface)
                tv.typeface = if (sel) fontBold else fontMedium
                tv.background = RippleDrawable(ColorStateList.valueOf(pal.ripple), shape, mask)
            }
        }

        options.forEachIndexed { idx, label ->
            val tv = TextView(ctx).apply {
                text = label
                textSize = 13.5f
                maxLines = 1
                gravity = Gravity.CENTER
                minimumHeight = px(ctx, 48)
                setPadding(px(ctx, 10), px(ctx, 8), px(ctx, 10), px(ctx, 8))
                applyExpressivePress(this)
                setOnClickListener {
                    if (idx == current) return@setOnClickListener
                    current = idx
                    render()
                    onSelect(idx)
                }
            }
            btns.add(tv)
            row.addView(tv, LinearLayout.LayoutParams(0, px(ctx, 48), 1f).apply {
                if (idx < options.lastIndex) marginEnd = px(ctx, 3)
            })
        }
        render()
        return row
    }

    /** Custom Material 3 Expressive `6dp` pill linear progress indicator. */
    class ExpressiveProgressBar(ctx: Context, pal: Palette) : View(ctx) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.surfaceContainerHighest
            style = Paint.Style.FILL
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.primary
            style = Paint.Style.FILL
        }
        private val rect = RectF()
        private var progressPct = 0
        private var indeterminate = false
        private var phase = 0f

        private val ticker = object : Runnable {
            override fun run() {
                if (!indeterminate || !isAttachedToWindow) return
                phase = (phase + 0.025f) % 1f
                invalidate()
                postOnAnimation(this)
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = px(context, 6)
            setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), h)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val r = h / 2f
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, r, r, trackPaint)
            if (indeterminate) {
                if (isReducedMotion(context)) {
                    rect.set(w * 0.25f, 0f, w * 0.75f, h)
                } else {
                    val segW = w * 0.34f
                    val startX = (w + segW) * phase - segW
                    rect.set(startX.coerceAtLeast(0f), 0f, (startX + segW).coerceAtMost(w), h)
                }
                if (rect.width() > 0f) canvas.drawRoundRect(rect, r, r, fillPaint)
            } else if (progressPct > 0) {
                val fillW = (w * (progressPct.coerceIn(0, 100) / 100f)).coerceAtLeast(h)
                rect.set(0f, 0f, fillW.coerceAtMost(w), h)
                canvas.drawRoundRect(rect, r, r, fillPaint)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (indeterminate && !isReducedMotion(context)) postOnAnimation(ticker)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(ticker)
            super.onDetachedFromWindow()
        }

        fun setProgress(pct: Int) {
            progressPct = pct.coerceIn(0, 100)
            invalidate()
        }

        fun setIndeterminate(value: Boolean) {
            if (indeterminate == value) return
            indeterminate = value
            removeCallbacks(ticker)
            if (value && isAttachedToWindow && !isReducedMotion(context)) {
                postOnAnimation(ticker)
            }
            invalidate()
        }
    }

    fun createExpressiveProgressBar(ctx: Context, pal: Palette): ExpressiveProgressBar =
        ExpressiveProgressBar(ctx, pal)

    /**
     * Borderless Material 3 Expressive tonal icon button rendered with crisp Canvas Material Symbol
     * icons (zero legacy `android.R.drawable` assets, zero Compose dependency).
     */
    fun createIconButton(
        ctx: Context,
        kind: IconKind,
        containerColor: Int,
        iconColor: Int,
        contentDesc: String? = null,
        sizeDp: Int = 48,
        iconDp: Int = 22,
        cornerRadiusDp: Int = Shape.FULL,
        elevationDp: Int = 0,
        tagName: String? = null,
        onClick: () -> Unit,
    ): ImageButton {
        val sizePx = px(ctx, sizeDp)
        val rippleColor = if (Color.luminance(containerColor) > 0.5f) 0x22000000 else 0x33FFFFFF
        return ImageButton(ctx).apply {
            if (tagName != null) tag = tagName
            if (contentDesc != null) contentDescription = contentDesc
            minimumWidth = sizePx
            minimumHeight = sizePx
            setImageDrawable(createIconDrawable(ctx, kind, iconColor, iconDp))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = roundedBg(
                fillColor = containerColor,
                radiusPx = px(ctx, cornerRadiusDp).toFloat(),
                rippleColor = rippleColor,
            )
            if (elevationDp > 0) elevation = px(ctx, elevationDp).toFloat()
            val pad = ((sizePx - px(ctx, iconDp)) / 2).coerceAtLeast(0)
            setPadding(pad, pad, pad, pad)
            applyExpressivePress(this)
            setOnClickListener { onClick() }
        }
    }

    class TonalChipHandle(
        val view: LinearLayout,
        val labelTv: TextView,
        val iconIv: ImageView,
        val update: (text: String?, bgColor: Int?, fgColor: Int?, iconKind: IconKind?) -> Unit,
    )

    /**
     * Borderless Material 3 Expressive tonal pill chip with an optional leading Canvas Material
     * Symbol icon, luminance-aware ripple, and spring press feedback.
     */
    fun createTonalChip(
        ctx: Context,
        pal: Palette,
        text: String,
        iconKind: IconKind? = null,
        bgColor: Int = pal.surfaceContainerHigh,
        fgColor: Int = pal.onSurface,
        minHeightDp: Int = 40,
        onClick: () -> Unit,
    ): TonalChipHandle {
        var curBg = bgColor
        var curFg = fgColor
        var curIcon = iconKind

        val iconIv = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            if (iconKind != null) {
                setImageDrawable(createIconDrawable(ctx, iconKind, fgColor, 16))
                visibility = View.VISIBLE
            } else {
                visibility = View.GONE
            }
        }
        val labelTv = TextView(ctx).apply {
            this.text = text
            textSize = 13f
            typeface = fontMedium
            setTextColor(fgColor)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(ctx, minHeightDp)
            setPadding(px(ctx, 14), px(ctx, 8), px(ctx, 14), px(ctx, 8))
            isClickable = true
            isFocusable = true
            val rippleColor = if (Color.luminance(bgColor) > 0.5f) 0x22000000 else 0x33FFFFFF
            background = roundedBg(
                fillColor = bgColor,
                radiusPx = px(ctx, Shape.FULL).toFloat(),
                rippleColor = rippleColor,
            )
            addView(
                iconIv,
                LinearLayout.LayoutParams(px(ctx, 16), px(ctx, 16)).apply {
                    marginEnd = px(ctx, 6)
                },
            )
            addView(labelTv)
            applyExpressivePress(this)
            setOnClickListener { onClick() }
        }
        return TonalChipHandle(
            view = container,
            labelTv = labelTv,
            iconIv = iconIv,
            update = { newText, newBg, newFg, newIcon ->
                if (newText != null) labelTv.text = newText
                if (newBg != null) {
                    curBg = newBg
                    val ripple = if (Color.luminance(curBg) > 0.5f) 0x22000000 else 0x33FFFFFF
                    container.background = roundedBg(
                        fillColor = curBg,
                        radiusPx = px(ctx, Shape.FULL).toFloat(),
                        rippleColor = ripple,
                    )
                }
                if (newFg != null) {
                    curFg = newFg
                    labelTv.setTextColor(curFg)
                }
                if (newIcon != null || newFg != null) {
                    if (newIcon != null) curIcon = newIcon
                    val k = curIcon
                    if (k != null) {
                        iconIv.setImageDrawable(createIconDrawable(ctx, k, curFg, 16))
                        iconIv.visibility = View.VISIBLE
                    }
                }
            },
        )
    }
}
