package dhp.tpl.groupstickerfix

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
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
                surface = monetColor(ctx, android.R.color.system_neutral1_900) ?: 0xFF111217.toInt(),
                surfaceContainerLow = monetColor(ctx, android.R.color.system_neutral1_800) ?: 0xFF181A21.toInt(),
                surfaceContainer = monetColor(ctx, android.R.color.system_neutral1_800) ?: 0xFF1C1E26.toInt(),
                surfaceContainerHigh = monetColor(ctx, android.R.color.system_neutral1_700) ?: 0xFF272A35.toInt(),
                surfaceContainerHighest = monetColor(ctx, android.R.color.system_neutral1_600) ?: 0xFF323643.toInt(),
                onSurface = monetColor(ctx, android.R.color.system_neutral1_50) ?: 0xFFE6E6F0.toInt(),
                onSurfaceVariant = monetColor(ctx, android.R.color.system_neutral2_200) ?: 0xFFA6A9BA.toInt(),
                primary = monetColor(ctx, android.R.color.system_accent1_200) ?: 0xFFBAC3FF.toInt(),
                onPrimary = monetColor(ctx, android.R.color.system_accent1_800) ?: 0xFF1D2662.toInt(),
                primaryContainer = monetColor(ctx, android.R.color.system_accent1_700) ?: 0xFF35407A.toInt(),
                onPrimaryContainer = monetColor(ctx, android.R.color.system_accent1_100) ?: 0xFFE0E2FF.toInt(),
                secondaryContainer = monetColor(ctx, android.R.color.system_accent2_700) ?: 0xFF2E3344.toInt(),
                onSecondaryContainer = monetColor(ctx, android.R.color.system_accent2_100) ?: 0xFFD9DFF5.toInt(),
                tertiaryContainer = monetColor(ctx, android.R.color.system_accent3_700) ?: 0xFF1E3A2F.toInt(),
                onTertiaryContainer = monetColor(ctx, android.R.color.system_accent3_100) ?: 0xFFA6F0C6.toInt(),
                error = 0xFFFFB4AB.toInt(),
                onError = 0xFF690005.toInt(),
                errorContainer = 0xFF531D23.toInt(),
                onErrorContainer = 0xFFFFB4AB.toInt(),
                outline = monetColor(ctx, android.R.color.system_neutral2_400) ?: 0xFF8E909F.toInt(),
                outlineVariant = monetColor(ctx, android.R.color.system_neutral2_700) ?: 0xFF3D404F.toInt(),
                ripple = 0x33FFFFFF,
            )
        } else {
            Palette(
                dark = false,
                surface = monetColor(ctx, android.R.color.system_neutral1_10) ?: 0xFFFBF8FF.toInt(),
                surfaceContainerLow = monetColor(ctx, android.R.color.system_neutral1_50) ?: 0xFFF5F2FC.toInt(),
                surfaceContainer = monetColor(ctx, android.R.color.system_neutral1_50) ?: 0xFFF0EEF8.toInt(),
                surfaceContainerHigh = monetColor(ctx, android.R.color.system_neutral1_100) ?: 0xFFE5E2F0.toInt(),
                surfaceContainerHighest = monetColor(ctx, android.R.color.system_neutral1_200) ?: 0xFFDAD6E8.toInt(),
                onSurface = monetColor(ctx, android.R.color.system_neutral1_900) ?: 0xFF1A1B23.toInt(),
                onSurfaceVariant = monetColor(ctx, android.R.color.system_neutral2_700) ?: 0xFF5A5D6E.toInt(),
                primary = monetColor(ctx, android.R.color.system_accent1_600) ?: 0xFF4655A8.toInt(),
                onPrimary = Color.WHITE,
                primaryContainer = monetColor(ctx, android.R.color.system_accent1_100) ?: 0xFFDEE0FF.toInt(),
                onPrimaryContainer = monetColor(ctx, android.R.color.system_accent1_900) ?: 0xFF06155E.toInt(),
                secondaryContainer = monetColor(ctx, android.R.color.system_accent2_100) ?: 0xFFE2E3F2.toInt(),
                onSecondaryContainer = monetColor(ctx, android.R.color.system_accent2_900) ?: 0xFF1D1F2D.toInt(),
                tertiaryContainer = monetColor(ctx, android.R.color.system_accent3_100) ?: 0xFFCBEFD8.toInt(),
                onTertiaryContainer = monetColor(ctx, android.R.color.system_accent3_900) ?: 0xFF0B3822.toInt(),
                error = 0xFFBA1A1A.toInt(),
                onError = Color.WHITE,
                errorContainer = 0xFFFFDAD6.toInt(),
                onErrorContainer = 0xFF410002.toInt(),
                outline = monetColor(ctx, android.R.color.system_neutral2_500) ?: 0xFF747686.toInt(),
                outlineVariant = monetColor(ctx, android.R.color.system_neutral2_200) ?: 0xFFC8C7D4.toInt(),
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
            background = roundedBg(pal.surfaceContainer, px(ctx, 28).toFloat(), pal.outlineVariant, 1)
            elevation = px(ctx, 12).toFloat()
            setPadding(px(ctx, 20), px(ctx, 22), px(ctx, 20), px(ctx, 16))
        }

        card.addView(TextView(ctx).apply {
            text = title
            textSize = 20f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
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
                    fillColor = if (selected) pal.primaryContainer else pal.surfaceContainerHigh,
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
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (selected) pal.onPrimaryContainer else pal.onSurface)
            })
            textCol.addView(TextView(ctx).apply {
                text = item.subtitle
                textSize = 12f
                setTextColor(if (selected) pal.onPrimaryContainer else pal.onSurfaceVariant)
            })
            row.addView(textCol)
            if (selected) {
                row.addView(TextView(ctx).apply {
                    text = "✓"
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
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
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(ctx, 44)
            setPadding(px(ctx, 18), px(ctx, 10), px(ctx, 18), px(ctx, 10))
            pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant, pal.ripple)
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
            background = roundedBg(pal.surfaceContainer, px(ctx, Shape.EXTRA_LARGE).toFloat(), pal.outlineVariant, 1)
            elevation = px(ctx, 12).toFloat()
            setPadding(px(ctx, 24), px(ctx, 24), px(ctx, 24), px(ctx, 20))
        }

        card.addView(TextView(ctx).apply {
            text = title
            textSize = 20f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = -0.01f
        })

        if (!message.isNullOrBlank()) {
            card.addView(TextView(ctx).apply {
                text = message
                textSize = 14f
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
                setTypeface(typeface, Typeface.BOLD)
                minimumHeight = px(ctx, 44)
                setPadding(px(ctx, 18), px(ctx, 10), px(ctx, 18), px(ctx, 10))
                pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant, pal.ripple)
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
            background = roundedBg(pal.surfaceContainer, px(ctx, Shape.EXTRA_LARGE).toFloat(), pal.outlineVariant, 1)
            elevation = px(ctx, 12).toFloat()
            setPadding(px(ctx, 20), px(ctx, 22), px(ctx, 20), px(ctx, 16))
        }

        card.addView(TextView(ctx).apply {
            text = title
            textSize = 20f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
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
                setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) pal.onPrimaryContainer else pal.onSurface)
                setPadding(px(ctx, 16), px(ctx, 12), px(ctx, 16), px(ctx, 12))
                background = segmentedItemBg(
                    ctx = ctx,
                    index = idx,
                    count = items.size,
                    fillColor = if (selected) pal.primaryContainer else pal.surfaceContainerHigh,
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
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(ctx, 44)
            setPadding(px(ctx, 18), px(ctx, 10), px(ctx, 18), px(ctx, 10))
            pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant, pal.ripple)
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
}
