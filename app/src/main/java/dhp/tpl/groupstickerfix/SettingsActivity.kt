package dhp.tpl.groupstickerfix

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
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
        val requested = intent?.getStringExtra(EXTRA_OPEN_TAB)
        if (requested != null) {
            selectTab(tabIdToIndex(requested))
        }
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

        // =====================================================================
        // TAB 1: TWEAKS
        // =====================================================================
        val tweaksCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(px(16), px(18), px(16), px(24))
        }

        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainerLow, px(M3Ui.Shape.EXTRA_LARGE).toFloat(), pal.outlineVariant, px(1))
            setPadding(px(20), px(20), px(20), px(18))
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = Strings.APP_NAME
            textSize = 26f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = -0.02f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        titleRow.addView(TextView(this).apply {
            text = "v$installedVer ($installedCode)"
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.onSurfaceVariant)
            setPadding(px(10), px(4), px(10), px(4))
            background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(M3Ui.Shape.FULL).toFloat())
        })
        heroCard.addView(titleRow)
        heroCard.addView(TextView(this).apply {
            val statusText = if (shared) Strings.statusLsposedActive(vi) else Strings.statusLsposedInactive(vi)
            text = "●  $statusText"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (shared) pal.onTertiaryContainer else pal.onErrorContainer)
            setPadding(px(12), px(6), px(12), px(6))
            background = M3Ui.roundedBg(
                fillColor = if (shared) pal.tertiaryContainer else pal.errorContainer,
                radiusPx = px(M3Ui.Shape.FULL).toFloat(),
            )
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(10)
            }
        })
        tweaksCol.addView(heroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(8)
        })

        // Inline update banner (hidden until auto-check detects a newer release on selected channel)
        val bannerTextTv = TextView(this).apply {
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.onPrimaryContainer)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = px(10)
            }
        }
        val bannerViewBtn = TextView(this).apply {
            text = Strings.updateBannerAction(vi)
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(38)
            setPadding(px(16), px(6), px(16), px(6))
            M3Ui.pillTextStyle(this, pal.primary, pal.onPrimary, rippleColor = pal.ripple)
            setOnClickListener { selectTab(1) }
        }
        val updateBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = M3Ui.roundedBg(pal.primaryContainer, px(24).toFloat())
            setPadding(px(16), px(12), px(14), px(12))
            visibility = View.GONE
            addView(ImageView(this@SettingsActivity).apply {
                setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.UPDATE, pal.onPrimaryContainer, 22))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(px(22), px(22)).apply { marginEnd = px(10) })
            addView(bannerTextTv)
            addView(bannerViewBtn)
        }
        tweaksCol.addView(updateBanner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(4)
        })

        val groups = Prefs.TWEAKS.groupBy { it.targetPkg }
        for ((pkg, tweaks) in groups) {
            val appName = Prefs.TARGET_APPS[pkg] ?: pkg
            val sectionHeader = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(10), px(16), px(10), px(8))
            }
            sectionHeader.addView(TextView(this).apply {
                text = appName
                textSize = 14f
                setTextColor(pal.primary)
                setTypeface(typeface, Typeface.BOLD)
                letterSpacing = 0.02f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val countPill = TextView(this).apply {
                val activeCount = tweaks.count { prefs.getBoolean(it.key, Prefs.defaultValue(it.key)) }
                text = "$activeCount/${tweaks.size}"
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(pal.onSurfaceVariant)
                setPadding(px(10), px(3), px(10), px(3))
                background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(M3Ui.Shape.FULL).toFloat())
            }
            sectionHeader.addView(countPill)
            tweaksCol.addView(sectionHeader)

            val groupCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            tweaks.forEachIndexed { idx, t ->
                val titleStr = Strings.tweakTitle(t.key, vi)
                val summaryStr = Strings.tweakSummary(t.key, vi)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = px(64)
                    background = M3Ui.segmentedItemBg(this@SettingsActivity, idx, tweaks.size, pal.surfaceContainer, pal.ripple)
                    setPadding(px(18), px(14), px(16), px(14))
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
                    setTextColor(pal.onSurface)
                    setTypeface(typeface, Typeface.BOLD)
                })
                texts.addView(TextView(this).apply {
                    text = summaryStr
                    textSize = 12.5f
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
                    val activeCount = tweaks.count { prefs.getBoolean(it.key, Prefs.defaultValue(it.key)) }
                    countPill.text = "$activeCount/${tweaks.size}"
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
                    if (idx < tweaks.lastIndex) bottomMargin = px(3)
                })
            }
            tweaksCol.addView(groupCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = px(6)
            })
        }
        val tweaksScroll = wrapTabContent(tweaksCol)

        // =====================================================================
        // TAB 2: UPDATES
        // =====================================================================
        val updatesCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(px(16), px(18), px(16), px(24))
        }

        val updHeroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainerLow, px(M3Ui.Shape.EXTRA_LARGE).toFloat(), pal.outlineVariant, px(1))
            setPadding(px(20), px(20), px(20), px(20))
        }
        val updHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        updHeaderRow.addView(ImageView(this).apply {
            setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.UPDATE, pal.primary, 26))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(26), px(26)).apply { marginEnd = px(12) })
        val updTitleTv = TextView(this).apply {
            text = Strings.updateTitle(vi)
            textSize = 24f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = -0.02f
        }
        updHeaderRow.addView(updTitleTv)
        updHeroCard.addView(updHeaderRow)

        val updStatusTv = TextView(this).apply {
            text = Strings.updateUpToDate(vi, installedVer)
            textSize = 13.5f
            setTextColor(pal.onSurfaceVariant)
            setLineSpacing(px(3).toFloat(), 1f)
            setPadding(0, px(10), 0, px(10))
        }
        updHeroCard.addView(updStatusTv)

        val updInstalledPill = TextView(this).apply {
            text = Strings.updateInstalledVersion(vi, installedVer, installedCode)
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.onSurfaceVariant)
            setPadding(px(12), px(5), px(12), px(5))
            background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(M3Ui.Shape.FULL).toFloat())
        }
        val updLatestPill = TextView(this).apply {
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(12), px(5), px(12), px(5))
            visibility = View.GONE
        }
        updHeroCard.addView(updInstalledPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(6)
        })
        updHeroCard.addView(updLatestPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(12)
        })

        val updProgressBar = M3Ui.createExpressiveProgressBar(this, pal).apply {
            visibility = View.GONE
        }
        updHeroCard.addView(updProgressBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(6)
        })

        val updProgressTv = TextView(this).apply {
            textSize = 12f
            setTextColor(pal.onSurfaceVariant)
            visibility = View.GONE
            setPadding(0, 0, 0, px(10))
        }
        updHeroCard.addView(updProgressTv)

        val updBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(4), 0, 0)
        }
        val updPrimaryBtn = TextView(this).apply {
            text = Strings.updateCheckNow(vi)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(48)
            setPadding(px(22), px(10), px(22), px(10))
            M3Ui.pillTextStyle(this, pal.primary, pal.onPrimary, rippleColor = pal.ripple)
        }
        val updCancelBtn = TextView(this).apply {
            text = Strings.cancel(vi)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(48)
            setPadding(px(18), px(10), px(18), px(10))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant, pal.ripple)
            visibility = View.GONE
        }
        updBtnRow.addView(updPrimaryBtn, LinearLayout.LayoutParams(0, px(48), 1f))
        updBtnRow.addView(updCancelBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(48)).apply {
            marginStart = px(8)
        })
        updHeroCard.addView(updBtnRow)
        updatesCol.addView(updHeroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(8)
        })

        // Update Preferences (Channel Release/Beta + Auto-check switch)
        updatesCol.addView(TextView(this).apply {
            text = Strings.updatePrefsSection(vi)
            textSize = 14f
            setTextColor(pal.primary)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.02f
            setPadding(px(10), px(12), px(10), px(8))
        })
        val updPrefsCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val channelRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.segmentedItemBg(this@SettingsActivity, 0, 2, pal.surfaceContainer)
            setPadding(px(18), px(14), px(18), px(16))
        }
        channelRow.addView(TextView(this).apply {
            text = Strings.updateChannelTitle(vi)
            textSize = 15.5f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
        })
        channelRow.addView(TextView(this).apply {
            text = Strings.updateChannelSummary(vi)
            textSize = 12.5f
            setTextColor(pal.onSurfaceVariant)
            setLineSpacing(px(2).toFloat(), 1f)
            setPadding(0, px(3), 0, px(12))
        })

        var activeChannel = prefs.getString(Prefs.UPDATE_CHANNEL, Prefs.UPDATE_CHANNEL_RELEASE) ?: Prefs.UPDATE_CHANNEL_RELEASE
        var selectedRelease: AppUpdater.ReleaseInfo? = null
        val changelogCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainer, px(24).toFloat())
            setPadding(px(18), px(16), px(18), px(16))
            visibility = View.GONE
        }
        val changelogTitleTv = TextView(this).apply {
            textSize = 15.5f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
        }
        val changelogDateTv = TextView(this).apply {
            textSize = 12f
            setTextColor(pal.onSurfaceVariant)
            setPadding(0, px(2), 0, px(10))
        }
        val changelogBodyTv = TextView(this).apply {
            textSize = 13f
            setTextColor(pal.onSurface)
            setLinkTextColor(pal.primary)
            movementMethod = LinkMovementMethod.getInstance()
            setLineSpacing(px(3).toFloat(), 1f)
        }
        val changelogGithubPill = TextView(this).apply {
            text = Strings.updateOpenGithub(vi)
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(40)
            setPadding(px(16), px(8), px(16), px(8))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant, pal.ripple)
            setOnClickListener {
                val url = selectedRelease?.pageUrl ?: AppUpdater.RELEASES_URL
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        }
        changelogCard.addView(changelogTitleTv)
        changelogCard.addView(changelogDateTv)
        changelogCard.addView(changelogBodyTv)
        changelogCard.addView(LinearLayout(this).apply {
            gravity = Gravity.END
            setPadding(0, px(12), 0, 0)
            addView(changelogGithubPill)
        })

        val recentHeaderTv = TextView(this).apply {
            text = Strings.updateRecentReleases(vi)
            textSize = 14f
            setTextColor(pal.primary)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.02f
            setPadding(px(10), px(16), px(10), px(8))
            visibility = View.GONE
        }
        val recentListCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        lateinit var runUpdateCheck: (userInitiated: Boolean) -> Unit
        lateinit var renderReleasesForActiveChannel: (List<AppUpdater.ReleaseInfo>, String?) -> Unit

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
                        updStatusTv.text = Strings.updateDownloadFailed(vi, t.message)
                        updPrimaryBtn.text = Strings.retry(vi)
                        updPrimaryBtn.setOnClickListener { startDownload(rel) }
                    }
                }
            }.start()
        }

        fun showSelectedRelease(rel: AppUpdater.ReleaseInfo) {
            selectedRelease = rel
            val isNewer = AppUpdater.compareVersions(rel.tag, installedVer) > 0
            val badgeText = if (rel.isPreRelease) "${rel.tag} · ${Strings.updatePreReleaseBadge(vi)}" else rel.tag
            updLatestPill.text = Strings.updateLatestVersion(vi, badgeText)
            updLatestPill.setTextColor(if (isNewer) pal.onTertiaryContainer else pal.onSecondaryContainer)
            updLatestPill.background = M3Ui.roundedBg(
                if (isNewer) pal.tertiaryContainer else pal.secondaryContainer,
                px(M3Ui.Shape.FULL).toFloat(),
            )
            updLatestPill.visibility = View.VISIBLE
            updStatusTv.text = if (isNewer) {
                Strings.updateAvailable(vi, rel.tag)
            } else {
                Strings.updateUpToDate(vi, installedVer)
            }
            updPrimaryBtn.text = Strings.updateDownloadInstallFull(vi)
            updPrimaryBtn.setOnClickListener { startDownload(rel) }
            if (rel.notesHtml.isNotEmpty()) {
                changelogTitleTv.text = "${Strings.updateChangelogTitle(vi)} · ${rel.tag}"
                changelogDateTv.text = rel.updated
                changelogDateTv.visibility = if (rel.updated.isNotEmpty()) View.VISIBLE else View.GONE
                changelogBodyTv.text = Html.fromHtml(rel.notesHtml, Html.FROM_HTML_MODE_COMPACT)
                changelogCard.visibility = View.VISIBLE
            } else {
                changelogCard.visibility = View.GONE
            }
        }

        renderReleasesForActiveChannel = { filtered, preferredTag ->
            if (filtered.isEmpty()) {
                updLatestPill.visibility = View.GONE
                changelogCard.visibility = View.GONE
                recentHeaderTv.visibility = View.GONE
                recentListCol.visibility = View.GONE
                navBarHandle?.setBadge?.invoke(1, false)
                updateBanner.visibility = View.GONE
                updStatusTv.text = if (activeChannel == Prefs.UPDATE_CHANNEL_RELEASE) {
                    Strings.updateNoStableReleases(vi)
                } else {
                    Strings.updateNoReleases(vi)
                }
                updPrimaryBtn.text = Strings.updateCheckNow(vi)
                updPrimaryBtn.setOnClickListener { runUpdateCheck(true) }
            } else {
                val newest = filtered.first()
                val activeRel = preferredTag?.let { pt -> filtered.firstOrNull { it.tag == pt } } ?: newest
                val hasNewer = AppUpdater.compareVersions(newest.tag, installedVer) > 0
                navBarHandle?.setBadge?.invoke(1, hasNewer)
                if (hasNewer) {
                    bannerTextTv.text = Strings.updateAvailable(vi, newest.tag)
                    updateBanner.visibility = View.VISIBLE
                } else {
                    updateBanner.visibility = View.GONE
                }
                showSelectedRelease(activeRel)

                val slice = filtered.take(5)
                recentListCol.removeAllViews()
                slice.forEachIndexed { idx, rel ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = px(56)
                        background = M3Ui.segmentedItemBg(this@SettingsActivity, idx, slice.size, pal.surfaceContainer, pal.ripple)
                        setPadding(px(16), px(12), px(14), px(12))
                        M3Ui.applyExpressivePress(this)
                        setOnClickListener {
                            renderReleasesForActiveChannel(filtered, rel.tag)
                        }
                    }
                    row.addView(ImageView(this).apply {
                        setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.RELEASE_TAG, pal.primary, 20))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(px(20), px(20)).apply { marginEnd = px(12) })
                    val tc = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    tc.addView(TextView(this).apply {
                        text = if (rel.isPreRelease) "${rel.tag} · ${Strings.updatePreReleaseBadge(vi)}" else rel.tag
                        textSize = 14.5f
                        setTypeface(typeface, if (rel.tag == selectedRelease?.tag) Typeface.BOLD else Typeface.NORMAL)
                        setTextColor(pal.onSurface)
                    })
                    if (rel.updated.isNotEmpty()) {
                        tc.addView(TextView(this).apply {
                            text = rel.updated
                            textSize = 12f
                            setTextColor(pal.onSurfaceVariant)
                        })
                    }
                    row.addView(tc)
                    row.addView(ImageView(this).apply {
                        setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.CHEVRON_RIGHT, pal.onSurfaceVariant, 18))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(px(18), px(18)))
                    recentListCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (idx < slice.lastIndex) bottomMargin = px(3)
                    })
                }
                recentHeaderTv.visibility = View.VISIBLE
                recentListCol.visibility = View.VISIBLE
            }
        }

        runUpdateCheck = { _ ->
            updProgressBar.visibility = View.VISIBLE
            updProgressBar.setIndeterminate(true)
            updStatusTv.text = Strings.updateChecking(vi)
            updPrimaryBtn.isEnabled = false
            updPrimaryBtn.alpha = 0.6f
            val ch = activeChannel
            Thread {
                try {
                    val filtered = AppUpdater.fetchReleasesForChannel(ch)
                    if (ch == Prefs.UPDATE_CHANNEL_BETA) {
                        cachedAllReleases = filtered
                    }
                    mainHandler.post {
                        if (isFinishing) return@post
                        updProgressBar.visibility = View.GONE
                        updPrimaryBtn.isEnabled = true
                        updPrimaryBtn.alpha = 1f
                        if (ch == activeChannel) {
                            renderReleasesForActiveChannel(filtered, null)
                        }
                    }
                } catch (t: Throwable) {
                    mainHandler.post {
                        if (isFinishing) return@post
                        updProgressBar.visibility = View.GONE
                        updPrimaryBtn.isEnabled = true
                        updPrimaryBtn.alpha = 1f
                        updStatusTv.text = Strings.updateDownloadFailed(vi, t.message)
                        updPrimaryBtn.text = Strings.retry(vi)
                        updPrimaryBtn.setOnClickListener { runUpdateCheck(true) }
                    }
                }
            }.start()
        }
        updPrimaryBtn.setOnClickListener { runUpdateCheck(true) }

        val channelOptions = listOf(Strings.updateChannelRelease(vi), Strings.updateChannelBeta(vi))
        val channelIdx = if (activeChannel == Prefs.UPDATE_CHANNEL_BETA) 1 else 0
        channelRow.addView(M3Ui.createSegmentedButtons(this, pal, channelOptions, channelIdx) { which ->
            activeChannel = if (which == 1) Prefs.UPDATE_CHANNEL_BETA else Prefs.UPDATE_CHANNEL_RELEASE
            prefs.edit().putString(Prefs.UPDATE_CHANNEL, activeChannel).commit()
            syncPrefsToTargets(prefs)
            if (cachedAllReleases.isNotEmpty()) {
                val filtered = if (activeChannel == Prefs.UPDATE_CHANNEL_BETA) {
                    cachedAllReleases
                } else {
                    cachedAllReleases.filter { !it.isPreRelease }
                }
                if (filtered.isNotEmpty()) {
                    renderReleasesForActiveChannel(filtered, null)
                } else {
                    runUpdateCheck(false)
                }
            } else {
                runUpdateCheck(false)
            }
        })
        updPrefsCol.addView(channelRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(3)
        })

        val autoCheckRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(64)
            background = M3Ui.segmentedItemBg(this@SettingsActivity, 1, 2, pal.surfaceContainer, pal.ripple)
            setPadding(px(18), px(14), px(16), px(14))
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
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
        })
        autoCheckTexts.addView(TextView(this).apply {
            text = Strings.updateAutoCheckSummary(vi)
            textSize = 12.5f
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

        updatesCol.addView(updPrefsCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(12)
        })
        updatesCol.addView(changelogCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(6)
        })
        updatesCol.addView(recentHeaderTv)
        updatesCol.addView(recentListCol)
        val updatesScroll = wrapTabContent(updatesCol)

        // =====================================================================
        // TAB 3: ABOUT
        // =====================================================================
        val aboutCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(px(16), px(18), px(16), px(24))
        }

        val brandCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = M3Ui.roundedBg(pal.surfaceContainerLow, px(M3Ui.Shape.EXTRA_LARGE).toFloat(), pal.outlineVariant, px(1))
            setPadding(px(24), px(26), px(24), px(22))
        }
        val appIconIv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            runCatching { setImageDrawable(packageManager.getApplicationIcon(packageName)) }
            M3Ui.clipRounded(this, px(20).toFloat())
        }
        brandCard.addView(appIconIv, LinearLayout.LayoutParams(px(68), px(68)).apply { bottomMargin = px(12) })
        brandCard.addView(TextView(this).apply {
            text = Strings.APP_NAME
            textSize = 24f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = -0.02f
        })
        brandCard.addView(TextView(this).apply {
            text = "v$installedVer ($installedCode)"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.onSecondaryContainer)
            setPadding(px(12), px(4), px(12), px(4))
            background = M3Ui.roundedBg(pal.secondaryContainer, px(M3Ui.Shape.FULL).toFloat())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(8)
            }
        })
        brandCard.addView(TextView(this).apply {
            text = Strings.aboutTagline(vi)
            textSize = 13.5f
            setTextColor(pal.onSurfaceVariant)
            gravity = Gravity.CENTER
            setLineSpacing(px(3).toFloat(), 1f)
            setPadding(0, px(10), 0, 0)
        })
        aboutCol.addView(brandCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(8)
        })

        // Appearance (Theme + Language connected segmented buttons)
        aboutCol.addView(TextView(this).apply {
            text = Strings.aboutAppearance(vi)
            textSize = 14f
            setTextColor(pal.primary)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.02f
            setPadding(px(10), px(12), px(10), px(8))
        })
        val appearanceCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val themeModes = listOf("system", "light", "dark")
        val themeLabels = listOf(Strings.system(vi), Strings.themeLight(vi), Strings.themeDark(vi))
        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.segmentedItemBg(this@SettingsActivity, 0, 2, pal.surfaceContainer)
            setPadding(px(18), px(14), px(18), px(16))
        }
        val themeHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(10))
        }
        themeHeader.addView(ImageView(this).apply {
            setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.PALETTE, pal.primary, 20))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(20), px(20)).apply { marginEnd = px(10) })
        themeHeader.addView(TextView(this).apply {
            text = Strings.themeLabel(vi)
            textSize = 15f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
        })
        themeRow.addView(themeHeader)
        themeRow.addView(M3Ui.createSegmentedButtons(this, pal, themeLabels, themeModes.indexOf(themeMode).coerceAtLeast(0)) { which ->
            prefs.edit().putString("theme_mode", themeModes[which]).commit()
            syncPrefsToTargets(prefs)
            intent.putExtra(EXTRA_OPEN_TAB, indexToTabId(currentTabIndex))
            recreate()
        })
        appearanceCol.addView(themeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(3)
        })

        val langModes = listOf("system", "en", "vi")
        val langLabels = listOf(Strings.system(vi), Strings.LANG_ENGLISH, Strings.LANG_VIETNAMESE)
        val langRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.segmentedItemBg(this@SettingsActivity, 1, 2, pal.surfaceContainer)
            setPadding(px(18), px(14), px(18), px(16))
        }
        val langHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(10))
        }
        langHeader.addView(ImageView(this).apply {
            setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, M3Ui.IconKind.LANGUAGE, pal.primary, 20))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(20), px(20)).apply { marginEnd = px(10) })
        langHeader.addView(TextView(this).apply {
            text = Strings.languageLabel(vi)
            textSize = 15f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
        })
        langRow.addView(langHeader)
        langRow.addView(M3Ui.createSegmentedButtons(this, pal, langLabels, langModes.indexOf(langMode).coerceAtLeast(0)) { which ->
            prefs.edit().putString("language_mode", langModes[which]).commit()
            syncPrefsToTargets(prefs)
            intent.putExtra(EXTRA_OPEN_TAB, indexToTabId(currentTabIndex))
            recreate()
        })
        appearanceCol.addView(langRow)
        aboutCol.addView(appearanceCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(6)
        })

        // Project & Documentation Links
        aboutCol.addView(TextView(this).apply {
            text = Strings.aboutLinksSection(vi)
            textSize = 14f
            setTextColor(pal.primary)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.02f
            setPadding(px(10), px(14), px(10), px(8))
        })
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
                minimumHeight = px(62)
                background = M3Ui.segmentedItemBg(this@SettingsActivity, idx, links.size, pal.surfaceContainer, pal.ripple)
                setPadding(px(18), px(12), px(16), px(12))
                M3Ui.applyExpressivePress(this)
                setOnClickListener {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                }
            }
            row.addView(ImageView(this).apply {
                setImageDrawable(M3Ui.createIconDrawable(this@SettingsActivity, iconKind, pal.primary, 22))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(px(22), px(22)).apply { marginEnd = px(14) })
            val tc = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = px(10)
                }
            }
            tc.addView(TextView(this).apply {
                text = tStr
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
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
                if (idx < links.lastIndex) bottomMargin = px(3)
            })
        }
        aboutCol.addView(linksCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(6)
        })

        // Credits & Architecture Card
        aboutCol.addView(TextView(this).apply {
            text = Strings.aboutCreditsSection(vi)
            textSize = 14f
            setTextColor(pal.primary)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.02f
            setPadding(px(10), px(14), px(10), px(8))
        })
        aboutCol.addView(TextView(this).apply {
            text = Strings.aboutCreditsBody(vi)
            textSize = 13f
            setTextColor(pal.onSurfaceVariant)
            setLineSpacing(px(3).toFloat(), 1f)
            setPadding(px(18), px(16), px(18), px(16))
            background = M3Ui.roundedBg(pal.surfaceContainer, px(24).toFloat())
        })
        val aboutScroll = wrapTabContent(aboutCol)

        // =====================================================================
        // ROOT SHELL + M3 EXPRESSIVE NAVIGATION BAR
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
            tweaksCol.setPadding(px(16), px(18) + topInset, px(16), px(24))
            updatesCol.setPadding(px(16), px(18) + topInset, px(16), px(24))
            aboutCol.setPadding(px(16), px(18) + topInset, px(16), px(24))
            navHandle.view.setPadding(0, 0, 0, botInset)
            insets
        }
        setContentView(rootShell)
        selectTab(currentTabIndex)
        M3Ui.applySystemBars(window, pal.surface, dark)

        // Auto-check updates on Settings startup if enabled (default true)
        if (prefs.getBoolean(Prefs.UPDATE_AUTO_CHECK, true)) {
            runUpdateCheck(false)
        }
    }
}
