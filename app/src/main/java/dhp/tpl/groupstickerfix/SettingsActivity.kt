package dhp.tpl.groupstickerfix

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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

class SettingsActivity : Activity() {
    companion object {
        const val EXTRA_OPEN_TAB = "open_tab"
        const val TAB_TWEAKS = "tweaks"
        const val TAB_UPDATES = "updates"
        const val TAB_ABOUT = "about"
        private const val STATE_TAB = "state_tab"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentTabIndex = 0
    private var navBarHandle: M3Ui.NavBarHandle? = null
    private var tabViews: List<View> = emptyList()
    private val dlCancelled = AtomicBoolean(false)
    private val dlInFlight = AtomicBoolean(false)

    @Volatile
    private var cachedAllReleases: List<AppUpdater.ReleaseInfo> = emptyList()

    @SuppressLint("WorldReadableFiles")
    private fun openPrefs(): Pair<SharedPreferences, Boolean> = try {
        @Suppress("DEPRECATION")
        getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE) to true
    } catch (_: SecurityException) {
        getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE) to false
    }

    private fun syncPrefsToTargets(prefs: SharedPreferences) {
        val bundle = Bundle()
        for ((k, v) in prefs.all) {
            when (v) {
                is Boolean -> bundle.putBoolean(k, v)
                is String -> bundle.putString(k, v)
                is Long -> bundle.putLong(k, v)
                is Int -> bundle.putInt(k, v)
                is Float -> bundle.putFloat(k, v)
                else -> Unit
            }
        }
        runCatching {
            val ver = packageManager.getPackageInfo(packageName, 0).versionName
            if (!ver.isNullOrEmpty()) bundle.putString(Prefs.KEY_MODULE_VERSION, ver)
        }
        for (pkg in Prefs.TARGET_APPS.keys) {
            runCatching {
                sendBroadcast(Intent(Prefs.ACTION_SYNC_PREFS).setPackage(pkg).putExtras(bundle))
            }
        }
    }

    private fun tabIdToIndex(id: String?): Int = when (id) {
        TAB_UPDATES -> 1
        TAB_ABOUT -> 2
        else -> 0
    }

    private fun indexToTabId(idx: Int): String = when (idx) {
        1 -> TAB_UPDATES
        2 -> TAB_ABOUT
        else -> TAB_TWEAKS
    }

    private fun selectTab(idx: Int) {
        val target = idx.coerceIn(0, (tabViews.size - 1).coerceAtLeast(0))
        currentTabIndex = target
        tabViews.forEachIndexed { i, v ->
            v.visibility = if (i == target) View.VISIBLE else View.GONE
        }
        navBarHandle?.setSelected?.invoke(target)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, currentTabIndex)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent?.getStringExtra(EXTRA_OPEN_TAB)?.let { selectTab(tabIdToIndex(it)) }
    }

    override fun onDestroy() {
        dlCancelled.set(true)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val (prefs, shared) = openPrefs()
        syncPrefsToTargets(prefs)
        val themeMode = prefs.getString("theme_mode", "system") ?: "system"
        val langMode = prefs.getString("language_mode", "system") ?: "system"
        val vi = Strings.isVietnamese(this, langMode)
        val dark = M3Ui.isDark(this, themeMode)
        setTheme(
            if (dark) android.R.style.Theme_DeviceDefault_NoActionBar
            else android.R.style.Theme_DeviceDefault_Light_NoActionBar,
        )
        super.onCreate(savedInstanceState)

        currentTabIndex = savedInstanceState?.getInt(STATE_TAB)
            ?: tabIdToIndex(intent?.getStringExtra(EXTRA_OPEN_TAB))

        val pal = M3Ui.palette(this, dark)
        fun px(v: Int) = M3Ui.px(this, v)
        val (installedVer, installedCode) = AppUpdater.installedVersionInfo(this)
        val maxContentWidth = minOf(resources.displayMetrics.widthPixels, px(600))

        fun wrapTabContent(content: LinearLayout): ScrollView {
            val wrapper = FrameLayout(this).apply {
                setBackgroundColor(pal.surface)
                addView(
                    content,
                    FrameLayout.LayoutParams(maxContentWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL),
                )
            }
            return ScrollView(this).apply {
                setBackgroundColor(pal.surface)
                isVerticalScrollBarEnabled = false
                addView(wrapper, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }

        fun makeLargeTopBar(title: String): TextView = TextView(this).apply {
            text = title
            textSize = 30f
            typeface = M3Ui.fontBold
            setTextColor(pal.onSurface)
            letterSpacing = -0.025f
            setPadding(px(4), px(12), px(4), px(6))
        }

        fun makeSectionLabel(title: String, trailingText: String? = null): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(12), px(18), px(12), px(8))
            }
            row.addView(TextView(this).apply {
                text = title
                textSize = 13.5f
                typeface = M3Ui.fontMedium
                setTextColor(pal.primary)
                letterSpacing = 0.01f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (trailingText != null) {
                row.addView(TextView(this).apply {
                    text = trailingText
                    textSize = 11.5f
                    typeface = M3Ui.fontBold
                    setTextColor(pal.onSurfaceVariant)
                    setPadding(px(10), px(3), px(10), px(3))
                    background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(M3Ui.Shape.FULL).toFloat())
                })
            }
            return row
        }

        // =====================================================================
        // TAB 1: TWEAKS
        // =====================================================================
        val tweaksCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(px(16), px(16), px(16), px(28))
        }
        tweaksCol.addView(makeLargeTopBar(Strings.APP_NAME))
        tweaksCol.addView(TextView(this).apply {
            val statusText = if (shared) Strings.statusLsposedActive(vi) else Strings.statusLsposedInactive(vi)
            text = "●  $statusText"
            textSize = 12f
            typeface = M3Ui.fontBold
            setTextColor(if (shared) pal.onTertiaryContainer else pal.onErrorContainer)
            setPadding(px(12), px(5), px(12), px(5))
            background = M3Ui.roundedBg(
                fillColor = if (shared) pal.tertiaryContainer else pal.errorContainer,
                radiusPx = px(M3Ui.Shape.FULL).toFloat(),
            )
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = px(4)
                bottomMargin = px(10)
            }
        })

        // Inline update banner (shown ONLY when a newer release exists on the active channel)
        val bannerTextTv = TextView(this).apply {
            textSize = 14f
            typeface = M3Ui.fontMedium
            setTextColor(pal.onPrimaryContainer)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = px(10)
            }
        }
        val bannerViewBtn = TextView(this).apply {
            text = Strings.updateBannerAction(vi)
            textSize = 13f
            typeface = M3Ui.fontBold
            minimumHeight = px(40)
            setPadding(px(16), px(8), px(16), px(8))
            M3Ui.pillTextStyle(this, pal.primary, pal.onPrimary, rippleColor = pal.ripple)
            setOnClickListener { selectTab(1) }
        }
        val updateBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = M3Ui.roundedBg(pal.primaryContainer, px(M3Ui.Shape.EXTRA_LARGE).toFloat())
            setPadding(px(18), px(14), px(14), px(14))
            visibility = View.GONE
            addView(ImageView(this@SettingsActivity).apply {
                setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.UPDATE, pal.onPrimaryContainer, 22))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(px(22), px(22)).apply { marginEnd = px(12) })
            addView(bannerTextTv)
            addView(bannerViewBtn)
        }
        tweaksCol.addView(updateBanner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(4)
        })

        val groups = Prefs.TWEAKS.groupBy { it.targetPkg }
        for ((pkg, tweaks) in groups) {
            val appName = Prefs.TARGET_APPS[pkg] ?: pkg
            val secRow = makeSectionLabel(appName, "0/${tweaks.size}")
            val countPill = secRow.getChildAt(1) as TextView
            countPill.text = "${tweaks.count { prefs.getBoolean(it.key, Prefs.defaultValue(it.key)) }}/${tweaks.size}"
            tweaksCol.addView(secRow)

            val groupCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            tweaks.forEachIndexed { idx, t ->
                val titleStr = Strings.tweakTitle(t.key, vi)
                val summaryStr = Strings.tweakSummary(t.key, vi)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = px(64)
                    background = M3Ui.segmentedItemBg(this@SettingsActivity, idx, tweaks.size, pal.surfaceContainer, pal.ripple)
                    setPadding(px(20), px(15), px(16), px(15))
                    contentDescription = "$titleStr. $summaryStr"
                }
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = px(14)
                    }
                }
                texts.addView(TextView(this).apply {
                    text = titleStr
                    textSize = 15.5f
                    typeface = M3Ui.fontMedium
                    setTextColor(pal.onSurface)
                })
                texts.addView(TextView(this).apply {
                    text = summaryStr
                    textSize = 13f
                    setTextColor(pal.onSurfaceVariant)
                    setLineSpacing(px(2).toFloat(), 1f)
                    setPadding(0, px(3), 0, 0)
                })
                val sw = M3Ui.createExpressiveSwitch(
                    ctx = this,
                    pal = pal,
                    initialChecked = prefs.getBoolean(t.key, Prefs.defaultValue(t.key)),
                ) { on ->
                    prefs.edit().putBoolean(t.key, on).commit()
                    syncPrefsToTargets(prefs)
                    countPill.text = "${tweaks.count { prefs.getBoolean(it.key, Prefs.defaultValue(it.key)) }}/${tweaks.size}"
                    if (t.key == Prefs.MESSENGER_ANTI_RECALL && on) {
                        M3Ui.showExpressiveDialog(
                            ctx = this@SettingsActivity,
                            title = Strings.antiRecallEnableDialogTitle(vi),
                            message = Strings.antiRecallEnableDialogMessage(vi),
                            positiveText = Strings.gotIt(vi),
                            negativeText = null,
                            dark = dark,
                        )
                    }
                }
                sw.contentDescription = titleStr
                row.setOnClickListener { sw.performClick() }
                row.addView(texts)
                row.addView(sw)
                groupCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx < tweaks.lastIndex) bottomMargin = px(2)
                })
            }
            tweaksCol.addView(groupCol)
        }
        val tweaksScroll = wrapTabContent(tweaksCol)

        // =====================================================================
        // TAB 2: UPDATES (Smart Up-to-Date / Available + All Old Changelogs)
        // =====================================================================
        val updatesCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(px(16), px(16), px(16), px(28))
        }
        updatesCol.addView(makeLargeTopBar(Strings.navUpdates(vi)))

        val updHeroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainer, px(M3Ui.Shape.EXTRA_LARGE).toFloat())
            setPadding(px(20), px(20), px(20), px(20))
        }
        val updHeroTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val updIconFrame = FrameLayout(this).apply {
            background = M3Ui.roundedBg(pal.tertiaryContainer, px(M3Ui.Shape.FULL).toFloat())
        }
        val updHeroIcon = ImageView(this).apply {
            setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.CHECK_CIRCLE, pal.onTertiaryContainer, 24))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        updIconFrame.addView(updHeroIcon, FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
        updHeroTop.addView(updIconFrame, LinearLayout.LayoutParams(px(46), px(46)).apply { marginEnd = px(14) })

        val updHeroTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val updHeadlineTv = TextView(this).apply {
            text = Strings.updateChecking(vi)
            textSize = 19f
            typeface = M3Ui.fontBold
            setTextColor(pal.onSurface)
        }
        val updSubTv = TextView(this).apply {
            text = Strings.updateInstalledVersion(vi, installedVer, installedCode)
            textSize = 13f
            setTextColor(pal.onSurfaceVariant)
            setPadding(0, px(2), 0, 0)
        }
        updHeroTexts.addView(updHeadlineTv)
        updHeroTexts.addView(updSubTv)
        updHeroTop.addView(updHeroTexts)
        updHeroCard.addView(updHeroTop)

        val updProgressBar = M3Ui.createExpressiveProgressBar(this, pal).apply {
            visibility = View.GONE
        }
        updHeroCard.addView(updProgressBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(16)
        })
        val updProgressTv = TextView(this).apply {
            textSize = 12f
            setTextColor(pal.onSurfaceVariant)
            visibility = View.GONE
            setPadding(0, px(6), 0, 0)
        }
        updHeroCard.addView(updProgressTv)

        val updBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(16), 0, 0)
        }
        val updPrimaryBtn = TextView(this).apply {
            text = Strings.updateCheckAgain(vi)
            textSize = 13.5f
            typeface = M3Ui.fontBold
            minimumHeight = px(46)
            setPadding(px(20), px(10), px(20), px(10))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
        }
        val updCancelBtn = TextView(this).apply {
            text = Strings.cancel(vi)
            textSize = 13.5f
            typeface = M3Ui.fontBold
            minimumHeight = px(46)
            setPadding(px(18), px(10), px(18), px(10))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
            visibility = View.GONE
        }
        updBtnRow.addView(updPrimaryBtn, LinearLayout.LayoutParams(0, px(46), 1f))
        updBtnRow.addView(updCancelBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(46)).apply {
            marginStart = px(8)
        })
        updHeroCard.addView(updBtnRow)
        updatesCol.addView(updHeroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(4)
        })

        // Preferences segmented group
        updatesCol.addView(makeSectionLabel(Strings.updatePrefsSection(vi)))
        val updPrefsCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var activeChannel = prefs.getString(Prefs.UPDATE_CHANNEL, Prefs.UPDATE_CHANNEL_RELEASE) ?: Prefs.UPDATE_CHANNEL_RELEASE
        fun channelLabel(ch: String) =
            if (ch == Prefs.UPDATE_CHANNEL_BETA) Strings.updateChannelBeta(vi) else Strings.updateChannelRelease(vi)

        val channelRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.segmentedItemBg(this@SettingsActivity, 0, 2, pal.surfaceContainer)
            setPadding(px(20), px(15), px(20), px(18))
        }
        channelRow.addView(TextView(this).apply {
            text = Strings.updateChannelTitle(vi)
            textSize = 15.5f
            typeface = M3Ui.fontMedium
            setTextColor(pal.onSurface)
        })
        channelRow.addView(TextView(this).apply {
            text = Strings.updateChannelSummary(vi)
            textSize = 13f
            setTextColor(pal.onSurfaceVariant)
            setLineSpacing(px(2).toFloat(), 1f)
            setPadding(0, px(3), 0, px(12))
        })

        val allReleasesHeader = makeSectionLabel(Strings.updateAllReleases(vi)).apply {
            visibility = View.GONE
        }
        val allReleasesCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        lateinit var runUpdateCheck: () -> Unit
        lateinit var renderReleasesForActiveChannel: (List<AppUpdater.ReleaseInfo>) -> Unit

        fun startDownload(rel: AppUpdater.ReleaseInfo) {
            if (!dlInFlight.compareAndSet(false, true)) return
            dlCancelled.set(false)
            updPrimaryBtn.isEnabled = false
            updPrimaryBtn.alpha = 0.6f
            updCancelBtn.visibility = View.VISIBLE
            updCancelBtn.setOnClickListener {
                dlCancelled.set(true)
                dlInFlight.set(false)
                updCancelBtn.visibility = View.GONE
                updProgressBar.visibility = View.GONE
                updProgressTv.visibility = View.GONE
                updPrimaryBtn.isEnabled = true
                updPrimaryBtn.alpha = 1f
            }
            updProgressBar.visibility = View.VISIBLE
            updProgressBar.setIndeterminate(false)
            updProgressBar.setProgress(0)
            updProgressTv.visibility = View.VISIBLE
            updProgressTv.text = Strings.updateDownloading(vi, 0, "0.0", "?")

            Thread {
                try {
                    AppUpdater.downloadApk(applicationContext, rel.apkUrl, dlCancelled) { dl, total ->
                        mainHandler.post {
                            if (dlCancelled.get() || isFinishing) return@post
                            val pct = if (total > 0L) ((dl * 100L) / total).toInt().coerceIn(0, 100) else 0
                            val dlMb = String.format(Locale.US, "%.1f", dl / (1024.0 * 1024.0))
                            val totMb = if (total > 0L) String.format(Locale.US, "%.1f", total / (1024.0 * 1024.0)) else "?"
                            updProgressBar.setIndeterminate(total <= 0L)
                            updProgressBar.setProgress(pct)
                            updProgressTv.text = Strings.updateDownloading(vi, pct, dlMb, totMb)
                        }
                    }
                    mainHandler.post {
                        dlInFlight.set(false)
                        if (dlCancelled.get() || isFinishing) return@post
                        updCancelBtn.visibility = View.GONE
                        updProgressBar.visibility = View.GONE
                        updProgressTv.visibility = View.GONE
                        updPrimaryBtn.isEnabled = true
                        updPrimaryBtn.alpha = 1f
                        AppUpdater.installApk(this@SettingsActivity, vi)
                    }
                } catch (_: InterruptedException) {
                    dlInFlight.set(false)
                } catch (t: Throwable) {
                    dlInFlight.set(false)
                    mainHandler.post {
                        if (dlCancelled.get() || isFinishing) return@post
                        updCancelBtn.visibility = View.GONE
                        updProgressBar.visibility = View.GONE
                        updProgressTv.visibility = View.GONE
                        updPrimaryBtn.isEnabled = true
                        updPrimaryBtn.alpha = 1f
                        updHeadlineTv.text = Strings.updateDownloadFailed(vi, t.message)
                        updPrimaryBtn.text = Strings.retry(vi)
                        updPrimaryBtn.setOnClickListener { startDownload(rel) }
                    }
                }
            }.start()
        }

        renderReleasesForActiveChannel = { filtered ->
            allReleasesCol.removeAllViews()
            if (filtered.isEmpty()) {
                navBarHandle?.setBadge?.invoke(1, false)
                updateBanner.visibility = View.GONE
                updHeroCard.background = M3Ui.roundedBg(pal.surfaceContainer, px(M3Ui.Shape.EXTRA_LARGE).toFloat())
                updIconFrame.background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(M3Ui.Shape.FULL).toFloat())
                updHeroIcon.setImageDrawable(M3Ui.createIconDrawable(this, M3Ui.IconKind.INFO, pal.onSurfaceVariant, 24))
                updHeadlineTv.setTextColor(pal.onSurface)
                updSubTv.setTextColor(pal.onSurfaceVariant)
                updHeadlineTv.text = if (activeChannel == Prefs.UPDATE_CHANNEL_RELEASE) {
                    Strings.updateNoStableReleases(vi)
                } else {
                    Strings.updateNoReleases(vi)
                }
                updSubTv.text = Strings.updateInstalledVersion(vi, installedVer, installedCode)
                updPrimaryBtn.text = Strings.updateCheckAgain(vi)
                M3Ui.pillTextStyle(updPrimaryBtn, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
                updPrimaryBtn.setOnClickListener { runUpdateCheck() }
                allReleasesHeader.visibility = View.GONE
                allReleasesCol.visibility = View.GONE
            } else {
                val newest = filtered.first()
                val isNewer = AppUpdater.compareVersions(newest.tag, installedVer) > 0
                navBarHandle?.setBadge?.invoke(1, isNewer)
                if (isNewer) {
                    bannerTextTv.text = Strings.updateAvailable(vi, newest.tag)
                    updateBanner.visibility = View.VISIBLE
                    updHeroCard.background = M3Ui.roundedBg(pal.primaryContainer, px(M3Ui.Shape.EXTRA_LARGE).toFloat())
                    updIconFrame.background = M3Ui.roundedBg(pal.primary, px(M3Ui.Shape.FULL).toFloat())
                    updHeroIcon.setImageDrawable(M3Ui.createIconDrawable(this, M3Ui.IconKind.UPDATE, pal.onPrimary, 24))
                    updHeadlineTv.setTextColor(pal.onPrimaryContainer)
                    updSubTv.setTextColor(M3Ui.withAlpha(pal.onPrimaryContainer, 0xCC))
                    updHeadlineTv.text = Strings.updateAvailable(vi, newest.tag)
                    updSubTv.text = "v$installedVer → ${newest.tag} · ${channelLabel(activeChannel)}"
                    updPrimaryBtn.text = Strings.updateDownloadInstallFull(vi)
                    M3Ui.pillTextStyle(updPrimaryBtn, pal.primary, pal.onPrimary, rippleColor = pal.ripple)
                    updPrimaryBtn.setOnClickListener { startDownload(newest) }
                } else {
                    updateBanner.visibility = View.GONE
                    updHeroCard.background = M3Ui.roundedBg(pal.surfaceContainer, px(M3Ui.Shape.EXTRA_LARGE).toFloat())
                    updIconFrame.background = M3Ui.roundedBg(pal.tertiaryContainer, px(M3Ui.Shape.FULL).toFloat())
                    updHeroIcon.setImageDrawable(M3Ui.createIconDrawable(this, M3Ui.IconKind.CHECK_CIRCLE, pal.onTertiaryContainer, 24))
                    updHeadlineTv.setTextColor(pal.onSurface)
                    updSubTv.setTextColor(pal.onSurfaceVariant)
                    updHeadlineTv.text = Strings.updateUpToDateHeadline(vi)
                    updSubTv.text = Strings.updateUpToDateSub(vi, installedVer, channelLabel(activeChannel))
                    updPrimaryBtn.text = Strings.updateCheckAgain(vi)
                    M3Ui.pillTextStyle(updPrimaryBtn, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
                    updPrimaryBtn.setOnClickListener { runUpdateCheck() }
                }

                // ALL releases + trailing "View all older releases on GitHub" row
                val totalRows = filtered.size + 1
                filtered.forEachIndexed { idx, rel ->
                    val cmp = AppUpdater.compareVersions(rel.tag, installedVer)
                    val isLatest = idx == 0
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = px(62)
                        background = M3Ui.segmentedItemBg(this@SettingsActivity, idx, totalRows, pal.surfaceContainer, pal.ripple)
                        setPadding(px(16), px(12), px(14), px(12))
                        M3Ui.applyExpressivePress(this)
                        setOnClickListener {
                            val openCl = Intent(this@SettingsActivity, ChangelogActivity::class.java).apply {
                                putExtra(ChangelogActivity.EXTRA_TAG, rel.tag)
                                putExtra(ChangelogActivity.EXTRA_DATE, rel.updated)
                                putExtra(ChangelogActivity.EXTRA_NOTES_HTML, rel.notesHtml)
                                putExtra(ChangelogActivity.EXTRA_APK_URL, rel.apkUrl)
                                putExtra(ChangelogActivity.EXTRA_PAGE_URL, rel.pageUrl)
                                putExtra(ChangelogActivity.EXTRA_IS_PRE, rel.isPreRelease)
                                putExtra(ChangelogActivity.EXTRA_IS_LATEST, isLatest)
                            }
                            startActivity(openCl)
                        }
                    }
                    val iconCircle = FrameLayout(this).apply {
                        background = M3Ui.roundedBg(
                            if (isLatest) pal.primaryContainer else pal.surfaceContainerHigh,
                            px(M3Ui.Shape.FULL).toFloat(),
                        )
                    }
                    iconCircle.addView(
                        ImageView(this).apply {
                            setImageDrawable(
                                M3Ui.createIconDrawable(
                                    this@SettingsActivity,
                                    M3Ui.IconKind.RELEASE_TAG,
                                    if (isLatest) pal.onPrimaryContainer else pal.onSurfaceVariant,
                                    18,
                                ),
                            )
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        },
                        FrameLayout.LayoutParams(px(18), px(18), Gravity.CENTER),
                    )
                    row.addView(iconCircle, LinearLayout.LayoutParams(px(38), px(38)).apply { marginEnd = px(14) })

                    val tc = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginEnd = px(8)
                        }
                    }
                    val topLine = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    topLine.addView(TextView(this).apply {
                        text = rel.tag
                        textSize = 15.5f
                        typeface = M3Ui.fontMedium
                        setTextColor(pal.onSurface)
                    })
                    val pillText = when {
                        cmp == 0 -> Strings.updateInstalledBadge(vi)
                        isLatest -> Strings.updateLatestBadge(vi)
                        rel.isPreRelease -> Strings.updatePreReleaseBadge(vi)
                        else -> null
                    }
                    if (pillText != null) {
                        topLine.addView(TextView(this).apply {
                            text = pillText
                            textSize = 10.5f
                            typeface = M3Ui.fontBold
                            setTextColor(if (cmp == 0) pal.onTertiaryContainer else pal.onSecondaryContainer)
                            setPadding(px(8), px(2), px(8), px(2))
                            background = M3Ui.roundedBg(
                                if (cmp == 0) pal.tertiaryContainer else pal.secondaryContainer,
                                px(M3Ui.Shape.FULL).toFloat(),
                            )
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginStart = px(8)
                        })
                    }
                    tc.addView(topLine)
                    if (rel.updated.isNotEmpty()) {
                        tc.addView(TextView(this).apply {
                            text = rel.updated
                            textSize = 12.5f
                            setTextColor(pal.onSurfaceVariant)
                            setPadding(0, px(2), 0, 0)
                        })
                    }
                    row.addView(tc)
                    row.addView(ImageView(this).apply {
                        setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.CHEVRON_RIGHT, pal.onSurfaceVariant, 18))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(px(18), px(18)))
                    allReleasesCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = px(2)
                    })
                }

                // Trailing row: view all older releases on GitHub
                val olderRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = px(56)
                    background = M3Ui.segmentedItemBg(this@SettingsActivity, filtered.size, totalRows, pal.surfaceContainer, pal.ripple)
                    setPadding(px(18), px(12), px(16), px(12))
                    M3Ui.applyExpressivePress(this)
                    setOnClickListener {
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdater.RELEASES_URL))) }
                    }
                }
                olderRow.addView(TextView(this).apply {
                    text = Strings.updateViewOlderGithub(vi)
                    textSize = 14f
                    typeface = M3Ui.fontMedium
                    setTextColor(pal.primary)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                olderRow.addView(ImageView(this).apply {
                    setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.OPEN_EXTERNAL, pal.primary, 18))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(px(18), px(18)))
                allReleasesCol.addView(olderRow)

                allReleasesHeader.visibility = View.VISIBLE
                allReleasesCol.visibility = View.VISIBLE
            }
        }

        runUpdateCheck = {
            updProgressBar.visibility = View.VISIBLE
            updProgressBar.setIndeterminate(true)
            updHeadlineTv.text = Strings.updateChecking(vi)
            updPrimaryBtn.isEnabled = false
            updPrimaryBtn.alpha = 0.6f
            val ch = activeChannel
            Thread {
                try {
                    val filtered = AppUpdater.fetchReleasesForChannel(ch)
                    if (ch == Prefs.UPDATE_CHANNEL_BETA) cachedAllReleases = filtered
                    mainHandler.post {
                        if (isFinishing) return@post
                        updProgressBar.visibility = View.GONE
                        updPrimaryBtn.isEnabled = true
                        updPrimaryBtn.alpha = 1f
                        if (ch == activeChannel) renderReleasesForActiveChannel(filtered)
                    }
                } catch (t: Throwable) {
                    mainHandler.post {
                        if (isFinishing) return@post
                        updProgressBar.visibility = View.GONE
                        updPrimaryBtn.isEnabled = true
                        updPrimaryBtn.alpha = 1f
                        updHeadlineTv.text = Strings.updateDownloadFailed(vi, t.message)
                        updPrimaryBtn.text = Strings.retry(vi)
                        M3Ui.pillTextStyle(updPrimaryBtn, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
                        updPrimaryBtn.setOnClickListener { runUpdateCheck() }
                    }
                }
            }.start()
        }
        updPrimaryBtn.setOnClickListener { runUpdateCheck() }

        val channelOptions = listOf(Strings.updateChannelRelease(vi), Strings.updateChannelBeta(vi))
        val channelIdx = if (activeChannel == Prefs.UPDATE_CHANNEL_BETA) 1 else 0
        channelRow.addView(M3Ui.createSegmentedButtons(this, pal, channelOptions, channelIdx) { which ->
            activeChannel = if (which == 1) Prefs.UPDATE_CHANNEL_BETA else Prefs.UPDATE_CHANNEL_RELEASE
            prefs.edit().putString(Prefs.UPDATE_CHANNEL, activeChannel).commit()
            syncPrefsToTargets(prefs)
            val cached = cachedAllReleases
            if (cached.isNotEmpty()) {
                val filtered = if (activeChannel == Prefs.UPDATE_CHANNEL_BETA) cached else cached.filter { !it.isPreRelease }
                if (filtered.isNotEmpty()) renderReleasesForActiveChannel(filtered) else runUpdateCheck()
            } else {
                runUpdateCheck()
            }
        })
        updPrefsCol.addView(channelRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(2)
        })

        val autoCheckRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64)
            background = M3Ui.segmentedItemBg(this@SettingsActivity, 1, 2, pal.surfaceContainer, pal.ripple)
            setPadding(px(20), px(15), px(16), px(15))
        }
        val autoCheckTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = px(14)
            }
        }
        autoCheckTexts.addView(TextView(this).apply {
            text = Strings.updateAutoCheckTitle(vi)
            textSize = 15.5f
            typeface = M3Ui.fontMedium
            setTextColor(pal.onSurface)
        })
        autoCheckTexts.addView(TextView(this).apply {
            text = Strings.updateAutoCheckSummary(vi)
            textSize = 13f
            setTextColor(pal.onSurfaceVariant)
            setLineSpacing(px(2).toFloat(), 1f)
            setPadding(0, px(3), 0, 0)
        })
        val autoSw = M3Ui.createExpressiveSwitch(
            ctx = this,
            pal = pal,
            initialChecked = prefs.getBoolean(Prefs.UPDATE_AUTO_CHECK, true),
        ) { on ->
            prefs.edit().putBoolean(Prefs.UPDATE_AUTO_CHECK, on).commit()
            syncPrefsToTargets(prefs)
        }
        autoCheckRow.setOnClickListener { autoSw.performClick() }
        autoCheckRow.addView(autoCheckTexts)
        autoCheckRow.addView(autoSw)
        updPrefsCol.addView(autoCheckRow)

        updatesCol.addView(updPrefsCol)
        updatesCol.addView(allReleasesHeader)
        updatesCol.addView(allReleasesCol)
        val updatesScroll = wrapTabContent(updatesCol)

        // =====================================================================
        // TAB 3: ABOUT (Properly Centered Hero + Tonal M3 Expressive Lists)
        // =====================================================================
        val aboutCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(px(16), px(16), px(16), px(28))
        }
        aboutCol.addView(makeLargeTopBar(Strings.navAbout(vi)))

        val brandCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = M3Ui.roundedBg(pal.surfaceContainer, px(M3Ui.Shape.EXTRA_LARGE).toFloat())
            setPadding(px(24), px(28), px(24), px(24))
        }
        val appIconIv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            runCatching { setImageDrawable(packageManager.getApplicationIcon(packageName)) }
            M3Ui.clipRounded(this, px(22).toFloat())
        }
        brandCard.addView(
            appIconIv,
            LinearLayout.LayoutParams(px(72), px(72)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = px(14)
            },
        )
        brandCard.addView(
            TextView(this).apply {
                text = Strings.APP_NAME
                textSize = 22f
                typeface = M3Ui.fontBold
                setTextColor(pal.onSurface)
                gravity = Gravity.CENTER
                letterSpacing = -0.015f
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )
        val badgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        badgeRow.addView(TextView(this).apply {
            text = "v$installedVer ($installedCode)"
            textSize = 12f
            typeface = M3Ui.fontBold
            setTextColor(pal.onSecondaryContainer)
            setPadding(px(12), px(4), px(12), px(4))
            background = M3Ui.roundedBg(pal.secondaryContainer, px(M3Ui.Shape.FULL).toFloat())
        })
        badgeRow.addView(TextView(this).apply {
            text = if (shared) "● LSPosed" else "● Inactive"
            textSize = 12f
            typeface = M3Ui.fontBold
            setTextColor(if (shared) pal.onTertiaryContainer else pal.onErrorContainer)
            setPadding(px(12), px(4), px(12), px(4))
            background = M3Ui.roundedBg(
                if (shared) pal.tertiaryContainer else pal.errorContainer,
                px(M3Ui.Shape.FULL).toFloat(),
            )
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = px(8)
        })
        brandCard.addView(
            badgeRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = px(10)
            },
        )
        brandCard.addView(
            TextView(this).apply {
                text = Strings.aboutTagline(vi)
                textSize = 13.5f
                setTextColor(pal.onSurfaceVariant)
                gravity = Gravity.CENTER
                setLineSpacing(px(3).toFloat(), 1f)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(12)
            },
        )
        aboutCol.addView(brandCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(4)
        })

        // Appearance
        aboutCol.addView(makeSectionLabel(Strings.aboutAppearance(vi)))
        val appearanceCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val themeModes = listOf("system", "light", "dark")
        val themeLabels = listOf(Strings.system(vi), Strings.themeLight(vi), Strings.themeDark(vi))
        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.segmentedItemBg(this@SettingsActivity, 0, 2, pal.surfaceContainer)
            setPadding(px(20), px(15), px(20), px(18))
        }
        val themeHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(12))
        }
        themeHeader.addView(ImageView(this).apply {
            setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.PALETTE, pal.primary, 20))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(20), px(20)).apply { marginEnd = px(10) })
        themeHeader.addView(TextView(this).apply {
            text = Strings.themeLabel(vi)
            textSize = 15.5f
            typeface = M3Ui.fontMedium
            setTextColor(pal.onSurface)
        })
        themeRow.addView(themeHeader)
        themeRow.addView(M3Ui.createSegmentedButtons(this, pal, themeLabels, themeModes.indexOf(themeMode).coerceAtLeast(0)) { which ->
            prefs.edit().putString("theme_mode", themeModes[which]).commit()
            syncPrefsToTargets(prefs)
            intent.putExtra(EXTRA_OPEN_TAB, indexToTabId(currentTabIndex))
            recreate()
        })
        appearanceCol.addView(themeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(2)
        })

        val langModes = listOf("system", "en", "vi")
        val langLabels = listOf(Strings.system(vi), Strings.LANG_ENGLISH, Strings.LANG_VIETNAMESE)
        val langRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.segmentedItemBg(this@SettingsActivity, 1, 2, pal.surfaceContainer)
            setPadding(px(20), px(15), px(20), px(18))
        }
        val langHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(12))
        }
        langHeader.addView(ImageView(this).apply {
            setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.LANGUAGE, pal.primary, 20))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(20), px(20)).apply { marginEnd = px(10) })
        langHeader.addView(TextView(this).apply {
            text = Strings.languageLabel(vi)
            textSize = 15.5f
            typeface = M3Ui.fontMedium
            setTextColor(pal.onSurface)
        })
        langRow.addView(langHeader)
        langRow.addView(M3Ui.createSegmentedButtons(this, pal, langLabels, langModes.indexOf(langMode).coerceAtLeast(0)) { which ->
            prefs.edit().putString("language_mode", langModes[which]).commit()
            syncPrefsToTargets(prefs)
            intent.putExtra(EXTRA_OPEN_TAB, indexToTabId(currentTabIndex))
            recreate()
        })
        appearanceCol.addView(langRow)
        aboutCol.addView(appearanceCol)

        // Project & Documentation links
        aboutCol.addView(makeSectionLabel(Strings.aboutLinksSection(vi)))
        val links = listOf(
            Triple(M3Ui.IconKind.CODE, Strings.aboutGithubRepo(vi) to Strings.aboutGithubRepoSub(vi), AppUpdater.REPO_URL),
            Triple(M3Ui.IconKind.BOOK, Strings.aboutReadme(vi) to Strings.aboutReadmeSub(vi), AppUpdater.README_URL),
            Triple(M3Ui.IconKind.INFO, Strings.aboutTutorial(vi) to Strings.aboutTutorialSub(vi), AppUpdater.TUTORIAL_URL),
            Triple(M3Ui.IconKind.RELEASE_TAG, Strings.aboutReleases(vi) to Strings.aboutReleasesSub(vi), AppUpdater.RELEASES_URL),
        )
        val linksCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        links.forEachIndexed { idx, (iconKind, labels, url) ->
            val (tStr, sStr) = labels
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(64)
                background = M3Ui.segmentedItemBg(this@SettingsActivity, idx, links.size, pal.surfaceContainer, pal.ripple)
                setPadding(px(16), px(12), px(16), px(12))
                M3Ui.applyExpressivePress(this)
                setOnClickListener {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                }
            }
            val iconCircle = FrameLayout(this).apply {
                background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(M3Ui.Shape.FULL).toFloat())
            }
            iconCircle.addView(
                ImageView(this).apply {
                    setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, iconKind, pal.primary, 18))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(px(18), px(18), Gravity.CENTER),
            )
            row.addView(iconCircle, LinearLayout.LayoutParams(px(38), px(38)).apply { marginEnd = px(14) })
            val tc = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = px(10)
                }
            }
            tc.addView(TextView(this).apply {
                text = tStr
                textSize = 15.5f
                typeface = M3Ui.fontMedium
                setTextColor(pal.onSurface)
            })
            tc.addView(TextView(this).apply {
                text = sStr
                textSize = 12.5f
                setTextColor(pal.onSurfaceVariant)
                setPadding(0, px(2), 0, 0)
            })
            row.addView(tc)
            row.addView(ImageView(this).apply {
                setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.OPEN_EXTERNAL, pal.onSurfaceVariant, 18))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(px(18), px(18)))
            linksCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (idx < links.lastIndex) bottomMargin = px(2)
            })
        }
        aboutCol.addView(linksCol)

        // Architecture & Credits
        aboutCol.addView(makeSectionLabel(Strings.aboutCreditsSection(vi)))
        aboutCol.addView(TextView(this).apply {
            text = Strings.aboutCreditsBody(vi)
            textSize = 13.5f
            setTextColor(pal.onSurfaceVariant)
            setLineSpacing(px(3).toFloat(), 1f)
            setPadding(px(20), px(18), px(20), px(18))
            background = M3Ui.roundedBg(pal.surfaceContainer, px(M3Ui.Shape.EXTRA_LARGE).toFloat())
        })
        val aboutScroll = wrapTabContent(aboutCol)

        // =====================================================================
        // ROOT SHELL + BORDERLESS TONAL M3 EXPRESSIVE NAVIGATION BAR
        // =====================================================================
        tabViews = listOf(tweaksScroll, updatesScroll, aboutScroll)
        val contentHost = FrameLayout(this).apply {
            setBackgroundColor(pal.surface)
            tabViews.forEach { v ->
                addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
        val navHandle = M3Ui.createNavigationBar(
            ctx = this,
            pal = pal,
            tabs = listOf(
                M3Ui.NavTab(TAB_TWEAKS, Strings.navTweaks(vi), M3Ui.IconKind.TUNE),
                M3Ui.NavTab(TAB_UPDATES, Strings.navUpdates(vi), M3Ui.IconKind.UPDATE),
                M3Ui.NavTab(TAB_ABOUT, Strings.navAbout(vi), M3Ui.IconKind.INFO),
            ),
            initialIndex = currentTabIndex,
        ) { idx ->
            selectTab(idx)
        }
        navBarHandle = navHandle

        val rootShell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            addView(contentHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(navHandle.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        rootShell.setOnApplyWindowInsetsListener { _, insets ->
            val (topInset, botInset) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars())
                sb.top to sb.bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetTop to insets.systemWindowInsetBottom
            }
            tweaksCol.setPadding(px(16), px(12) + topInset, px(16), px(28))
            updatesCol.setPadding(px(16), px(12) + topInset, px(16), px(28))
            aboutCol.setPadding(px(16), px(12) + topInset, px(16), px(28))
            navHandle.view.setPadding(0, 0, 0, botInset)
            insets
        }
        setContentView(rootShell)
        selectTab(currentTabIndex)
        M3Ui.applySystemBars(window, pal.surface, dark)

        // Auto-check updates on Settings startup if enabled (default true)
        if (prefs.getBoolean(Prefs.UPDATE_AUTO_CHECK, true)) {
            runUpdateCheck()
        }
    }
}
