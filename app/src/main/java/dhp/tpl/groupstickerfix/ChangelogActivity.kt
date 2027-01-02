package dhp.tpl.groupstickerfix

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen Material 3 Expressive release changelog screen (zero clipping / height cap).
 * Only displays the Download & Install dock when [EXTRA_IS_LATEST] is true AND the release tag
 * is strictly newer than the local device's installed versionName.
 */
class ChangelogActivity : Activity() {
    companion object {
        const val EXTRA_TAG = "tag"
        const val EXTRA_DATE = "date"
        const val EXTRA_NOTES_HTML = "notes_html"
        const val EXTRA_APK_URL = "apk_url"
        const val EXTRA_PAGE_URL = "page_url"
        const val EXTRA_IS_PRE = "is_pre"
        const val EXTRA_IS_LATEST = "is_latest"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val dlCancelled = AtomicBoolean(false)
    private val dlInFlight = AtomicBoolean(false)

    @SuppressLint("WorldReadableFiles")
    private fun openPrefs() = try {
        @Suppress("DEPRECATION")
        getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE)
    } catch (_: SecurityException) {
        getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
    }

    override fun onDestroy() {
        dlCancelled.set(true)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = openPrefs()
        val themeMode = prefs.getString("theme_mode", "system") ?: "system"
        val langMode = prefs.getString("language_mode", "system") ?: "system"
        val vi = Strings.isVietnamese(this, langMode)
        val dark = M3Ui.isDark(this, themeMode)
        setTheme(
            if (dark) android.R.style.Theme_DeviceDefault_NoActionBar
            else android.R.style.Theme_DeviceDefault_Light_NoActionBar,
        )
        super.onCreate(savedInstanceState)

        val pal = M3Ui.palette(this, dark)
        fun px(v: Int) = M3Ui.px(this, v)

        val tag = intent?.getStringExtra(EXTRA_TAG).orEmpty()
        val date = intent?.getStringExtra(EXTRA_DATE).orEmpty()
        val notesHtml = intent?.getStringExtra(EXTRA_NOTES_HTML).orEmpty()
        val apkUrl = intent?.getStringExtra(EXTRA_APK_URL).orEmpty()
        val pageUrl = intent?.getStringExtra(EXTRA_PAGE_URL).orEmpty().ifEmpty { AppUpdater.RELEASES_URL }
        val isPre = intent?.getBooleanExtra(EXTRA_IS_PRE, false) == true
        val isLatest = intent?.getBooleanExtra(EXTRA_IS_LATEST, false) == true

        val (installedVer, _) = AppUpdater.installedVersionInfo(this)
        val cmp = AppUpdater.compareVersions(tag, installedVer)
        val canInstall = isLatest && cmp > 0 && apkUrl.isNotEmpty()

        val maxContentWidth = minOf(resources.displayMetrics.widthPixels, px(600))

        // Top App Bar
        val topBarInner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64)
            setPadding(px(8), px(8), px(16), px(8))
        }
        val backBtn = FrameLayout(this).apply {
            background = M3Ui.roundedBg(android.graphics.Color.TRANSPARENT, px(M3Ui.Shape.FULL).toFloat(), rippleColor = pal.ripple)
            isClickable = true
            isFocusable = true
            contentDescription = Strings.close(vi)
            M3Ui.applyExpressivePress(this)
            setOnClickListener { finish() }
            addView(
                ImageView(this@ChangelogActivity).apply {
                    setImageDrawable(M3Ui.createIconDrawable(this@ChangelogActivity, M3Ui.IconKind.ARROW_BACK, pal.onSurface, 24))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER),
            )
        }
        topBarInner.addView(backBtn, LinearLayout.LayoutParams(px(48), px(48)).apply { marginEnd = px(4) })
        topBarInner.addView(TextView(this).apply {
            text = tag.ifEmpty { Strings.updateChangelogTitle(vi) }
            textSize = 22f
            typeface = M3Ui.fontBold
            setTextColor(pal.onSurface)
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = px(8)
            }
        })
        val ghPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(40)
            setPadding(px(14), px(6), px(14), px(6))
            background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(M3Ui.Shape.FULL).toFloat(), rippleColor = pal.ripple)
            M3Ui.applyExpressivePress(this)
            setOnClickListener {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl))) }
            }
            addView(TextView(this@ChangelogActivity).apply {
                text = Strings.updateOpenGithub(vi)
                textSize = 13f
                typeface = M3Ui.fontBold
                setTextColor(pal.onSurface)
            })
            addView(
                ImageView(this@ChangelogActivity).apply {
                    setImageDrawable(M3Ui.createIconDrawable(this@ChangelogActivity, M3Ui.IconKind.OPEN_EXTERNAL, pal.onSurface, 16))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(px(16), px(16)).apply { marginStart = px(6) },
            )
        }
        topBarInner.addView(ghPill)

        // Scrollable full-screen body
        val bodyCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(6), px(16), px(28))
        }
        val metaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(2), px(6), px(14))
        }
        if (date.isNotEmpty()) {
            metaRow.addView(TextView(this).apply {
                text = date
                textSize = 13f
                setTextColor(pal.onSurfaceVariant)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = px(10)
            })
        }
        val badgeText = when {
            cmp == 0 -> Strings.updateInstalledBadge(vi)
            isLatest -> Strings.updateLatestBadge(vi)
            isPre -> Strings.updatePreReleaseBadge(vi)
            else -> Strings.updateChannelRelease(vi)
        }
        metaRow.addView(TextView(this).apply {
            text = badgeText
            textSize = 11.5f
            typeface = M3Ui.fontBold
            setTextColor(if (cmp == 0) pal.onTertiaryContainer else pal.onSecondaryContainer)
            setPadding(px(10), px(4), px(10), px(4))
            background = M3Ui.roundedBg(
                if (cmp == 0) pal.tertiaryContainer else pal.secondaryContainer,
                px(M3Ui.Shape.FULL).toFloat(),
            )
        })
        bodyCol.addView(metaRow)

        val notesCard = TextView(this).apply {
            text = if (notesHtml.isNotEmpty()) {
                Html.fromHtml(notesHtml, Html.FROM_HTML_MODE_COMPACT)
            } else {
                Strings.updateNoChangelog(vi)
            }
            textSize = 14.5f
            setTextColor(pal.onSurface)
            setLinkTextColor(pal.primary)
            movementMethod = LinkMovementMethod.getInstance()
            setLineSpacing(px(4).toFloat(), 1f)
            setPadding(px(20), px(18), px(20), px(18))
            background = M3Ui.roundedBg(pal.surfaceContainer, px(M3Ui.Shape.EXTRA_LARGE).toFloat())
        }
        bodyCol.addView(notesCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val bodyWrapper = FrameLayout(this).apply {
            setBackgroundColor(pal.surface)
            addView(bodyCol, FrameLayout.LayoutParams(maxContentWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }
        val scrollView = ScrollView(this).apply {
            setBackgroundColor(pal.surface)
            isVerticalScrollBarEnabled = true
            addView(bodyWrapper, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        // Optional Bottom Install Dock — ONLY when this release is BOTH latest AND strictly newer!
        val bottomDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surfaceContainer)
            setPadding(px(16), px(12), px(16), px(14))
            visibility = if (canInstall) View.VISIBLE else View.GONE
        }
        val dlBar = M3Ui.createExpressiveProgressBar(this, pal).apply { visibility = View.GONE }
        val dlText = TextView(this).apply {
            textSize = 12f
            setTextColor(pal.onSurfaceVariant)
            visibility = View.GONE
            setPadding(0, px(6), 0, px(8))
        }
        val dockBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val installBtn = TextView(this).apply {
            text = Strings.updateDownloadInstallFull(vi)
            textSize = 14f
            typeface = M3Ui.fontBold
            minimumHeight = px(48)
            setPadding(px(20), px(10), px(20), px(10))
            M3Ui.pillTextStyle(this, pal.primary, pal.onPrimary, rippleColor = pal.ripple)
        }
        val cancelBtn = TextView(this).apply {
            text = Strings.cancel(vi)
            textSize = 13.5f
            typeface = M3Ui.fontBold
            minimumHeight = px(48)
            setPadding(px(18), px(10), px(18), px(10))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
            visibility = View.GONE
        }
        dockBtnRow.addView(installBtn, LinearLayout.LayoutParams(0, px(48), 1f))
        dockBtnRow.addView(cancelBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(48)).apply {
            marginStart = px(8)
        })
        bottomDock.addView(dlBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bottomDock.addView(dlText)
        bottomDock.addView(dockBtnRow)

        installBtn.setOnClickListener {
            if (!canInstall || !dlInFlight.compareAndSet(false, true)) return@setOnClickListener
            dlCancelled.set(false)
            installBtn.isEnabled = false
            installBtn.alpha = 0.6f
            cancelBtn.visibility = View.VISIBLE
            cancelBtn.setOnClickListener {
                dlCancelled.set(true)
                dlInFlight.set(false)
                cancelBtn.visibility = View.GONE
                dlBar.visibility = View.GONE
                dlText.visibility = View.GONE
                installBtn.isEnabled = true
                installBtn.alpha = 1f
            }
            dlBar.visibility = View.VISIBLE
            dlBar.setIndeterminate(false)
            dlBar.setProgress(0)
            dlText.visibility = View.VISIBLE
            dlText.text = Strings.updateDownloading(vi, 0, "0.0", "?")

            Thread {
                try {
                    AppUpdater.downloadApk(applicationContext, apkUrl, dlCancelled) { dl, total ->
                        mainHandler.post {
                            if (dlCancelled.get() || isFinishing) return@post
                            val pct = if (total > 0L) ((dl * 100L) / total).toInt().coerceIn(0, 100) else 0
                            val dlMb = String.format(Locale.US, "%.1f", dl / (1024.0 * 1024.0))
                            val totMb = if (total > 0L) String.format(Locale.US, "%.1f", total / (1024.0 * 1024.0)) else "?"
                            dlBar.setIndeterminate(total <= 0L)
                            dlBar.setProgress(pct)
                            dlText.text = Strings.updateDownloading(vi, pct, dlMb, totMb)
                        }
                    }
                    mainHandler.post {
                        dlInFlight.set(false)
                        if (dlCancelled.get() || isFinishing) return@post
                        cancelBtn.visibility = View.GONE
                        dlBar.visibility = View.GONE
                        dlText.visibility = View.GONE
                        installBtn.isEnabled = true
                        installBtn.alpha = 1f
                        AppUpdater.installApk(this@ChangelogActivity, vi)
                    }
                } catch (_: InterruptedException) {
                    dlInFlight.set(false)
                } catch (t: Throwable) {
                    dlInFlight.set(false)
                    mainHandler.post {
                        if (dlCancelled.get() || isFinishing) return@post
                        cancelBtn.visibility = View.GONE
                        dlBar.visibility = View.GONE
                        dlText.text = Strings.updateDownloadFailed(vi, t.message)
                        installBtn.isEnabled = true
                        installBtn.alpha = 1f
                        installBtn.text = Strings.retry(vi)
                    }
                }
            }.start()
        }

        val topBarHost = FrameLayout(this).apply {
            setBackgroundColor(pal.surface)
            addView(topBarInner, FrameLayout.LayoutParams(maxContentWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            addView(topBarHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            if (canInstall) {
                addView(bottomDock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val (topInset, botInset) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars())
                sb.top to sb.bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetTop to insets.systemWindowInsetBottom
            }
            topBarHost.setPadding(0, topInset, 0, 0)
            if (canInstall) {
                bottomDock.setPadding(px(16), px(12), px(16), px(14) + botInset)
            } else {
                bodyCol.setPadding(px(16), px(6), px(16), px(28) + botInset)
            }
            insets
        }
        setContentView(root)
        M3Ui.applySystemBars(window, pal.surface, dark)
    }
}
