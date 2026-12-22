package dhp.tpl.groupstickerfix

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageButton
import android.widget.ImageView

/**
 * Lightweight Material 3 Expressive styling helpers using pure Android framework APIs
 * (no AndroidX Material dependency required, safe inside both module and hooked processes).
 */
object M3Ui {
    data class Palette(
        val dark: Boolean,
        val surface: Int,
        val surfaceContainer: Int,
        val surfaceContainerHigh: Int,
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
        val errorContainer: Int,
        val onErrorContainer: Int,
        val outlineVariant: Int,
        val ripple: Int,
    )

    fun isDark(ctx: Context, overrideMode: String = "system"): Boolean = when (overrideMode) {
        "dark" -> true
        "light" -> false
        else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    fun palette(ctx: Context, dark: Boolean = isDark(ctx)): Palette {
        val dynAccentPrimary = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                ctx.getColor(
                    if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600
                )
            } catch (_: Throwable) { null }
        } else null

        val dynPrimaryContainer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                ctx.getColor(
                    if (dark) android.R.color.system_accent1_700 else android.R.color.system_accent1_100
                )
            } catch (_: Throwable) { null }
        } else null

        return if (dark) {
            Palette(
                dark = true,
                surface = 0xFF111217.toInt(),
                surfaceContainer = 0xFF1C1E26.toInt(),
                surfaceContainerHigh = 0xFF272A35.toInt(),
                onSurface = 0xFFE6E6F0.toInt(),
                onSurfaceVariant = 0xFFA6A9BA.toInt(),
                primary = dynAccentPrimary ?: 0xFFBAC3FF.toInt(),
                onPrimary = 0xFF1D2662.toInt(),
                primaryContainer = dynPrimaryContainer ?: 0xFF35407A.toInt(),
                onPrimaryContainer = 0xFFE0E2FF.toInt(),
                secondaryContainer = 0xFF2E3344.toInt(),
                onSecondaryContainer = 0xFFD9DFF5.toInt(),
                tertiaryContainer = 0xFF1E3A2F.toInt(),
                onTertiaryContainer = 0xFFA6F0C6.toInt(),
                errorContainer = 0xFF4B1E23.toInt(),
                onErrorContainer = 0xFFFFB4AB.toInt(),
                outlineVariant = 0xFF3D404F.toInt(),
                ripple = 0x33FFFFFF,
            )
        } else {
            Palette(
                dark = false,
                surface = 0xFFFBF8FF.toInt(),
                surfaceContainer = 0xFFF0EEF8.toInt(),
                surfaceContainerHigh = 0xFFE5E2F0.toInt(),
                onSurface = 0xFF1A1B23.toInt(),
                onSurfaceVariant = 0xFF5A5D6E.toInt(),
                primary = dynAccentPrimary ?: 0xFF4655A8.toInt(),
                onPrimary = Color.WHITE,
                primaryContainer = dynPrimaryContainer ?: 0xFFDEE0FF.toInt(),
                onPrimaryContainer = 0xFF06155E.toInt(),
                secondaryContainer = 0xFFE2E3F2.toInt(),
                onSecondaryContainer = 0xFF1D1F2D.toInt(),
                tertiaryContainer = 0xFFCBEFD8.toInt(),
                onTertiaryContainer = 0xFF0B3822.toInt(),
                errorContainer = 0xFFFFDAD6.toInt(),
                onErrorContainer = 0xFF410002.toInt(),
                outlineVariant = 0xFFC8C7D4.toInt(),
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

    fun clipRounded(view: View, radiusPx: Float) {
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, radiusPx)
            }
        }
    }

    /**
     * Expressive M3 squircle overlay icon button (16dp rounded container, tonal surface,
     * subtle 1dp outline, elevation, and ripple feedback) for hooked camera/viewer overlays.
     */
    fun expressiveOverlayIconButton(
        ctx: Context,
        iconRes: Int,
        tagName: String? = null,
        containerColor: Int = 0xCC1C1E26.toInt(),
        iconColor: Int = 0xFFE6E6F0.toInt(),
        strokeColor: Int = 0x55FFFFFF,
        onClick: () -> Unit,
    ): ImageButton {
        val pad = px(ctx, 10)
        val radius = px(ctx, 16).toFloat()
        return ImageButton(ctx).apply {
            if (tagName != null) tag = tagName
            setImageResource(iconRes)
            setColorFilter(iconColor)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = roundedBg(
                fillColor = containerColor,
                radiusPx = radius,
                strokeColor = strokeColor,
                strokeWidthPx = px(ctx, 1),
                rippleColor = 0x44FFFFFF,
            )
            elevation = px(ctx, 6).toFloat()
            setPadding(pad, pad, pad, pad)
            setOnClickListener { onClick() }
        }
    }

    /** Expressive pill action label/button helper. */
    fun pillTextStyle(view: android.widget.TextView, bgColor: Int, textColor: Int, strokeColor: Int = 0) {
        val ctx = view.context
        view.setTextColor(textColor)
        view.gravity = Gravity.CENTER
        view.background = roundedBg(
            fillColor = bgColor,
            radiusPx = px(ctx, 999).toFloat(),
            strokeColor = strokeColor,
            strokeWidthPx = if (strokeColor != 0) px(ctx, 1) else 0,
            rippleColor = 0x33FFFFFF,
        )
    }
}
