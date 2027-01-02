package dhp.tpl.groupstickerfix

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class SettingsActivity : Activity() {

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
        for (pkg in Prefs.TARGET_APPS.keys) {
            runCatching {
                sendBroadcast(Intent(Prefs.ACTION_SYNC_PREFS).setPackage(pkg).putExtras(bundle))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val (prefs, shared) = openPrefs()
        syncPrefsToTargets(prefs)
        val themeMode = prefs.getString("theme_mode", "system") ?: "system"
        val langMode = prefs.getString("language_mode", "system") ?: "system"
        val vi = Strings.isVietnamese(this, langMode)
        val dark = M3Ui.isDark(this, themeMode)
        if (dark) {
            setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        } else {
            setTheme(android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        }
        super.onCreate(savedInstanceState)

        val pal = M3Ui.palette(this, dark)
        fun px(v: Int) = M3Ui.px(this, v)

        val maxContentWidth = minOf(resources.displayMetrics.widthPixels, px(600))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(px(16), px(20), px(16), px(28))
        }

        // Expressive Hero Status Card (single calm top region, no nested card soup)
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainerLow, px(M3Ui.Shape.EXTRA_LARGE).toFloat(), pal.outlineVariant, px(1))
            setPadding(px(20), px(20), px(20), px(18))
        }
        val (installedVer, installedCode) = AppUpdater.installedVersionInfo(this)
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = Strings.APP_NAME
            textSize = 28f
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
        headerCard.addView(titleRow)
        headerCard.addView(TextView(this).apply {
            val statusText = if (shared) {
                Strings.statusLsposedActive(vi)
            } else {
                Strings.statusLsposedInactive(vi)
            }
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

        // Calm peer utility chips for Theme & Language (same tonal role)
        val themeModes = listOf("system", "light", "dark")
        val themeLabels = listOf(
            Strings.system(vi),
            Strings.themeLight(vi),
            Strings.themeDark(vi),
        )
        val currentThemeLabel = themeLabels[themeModes.indexOf(themeMode).coerceAtLeast(0)]

        val langModes = listOf("system", "en", "vi")
        val langLabels = listOf(
            Strings.system(vi),
            Strings.LANG_ENGLISH,
            Strings.LANG_VIETNAMESE,
        )
        val currentLangLabel = langLabels[langModes.indexOf(langMode).coerceAtLeast(0)]

        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(14), 0, 0)
        }
        val themeChip = TextView(this).apply {
            text = "${Strings.themeLabel(vi)}: $currentThemeLabel ▾"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(44)
            setPadding(px(16), px(8), px(16), px(8))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant, pal.ripple)
            setOnClickListener {
                val idx = themeModes.indexOf(themeMode).coerceAtLeast(0)
                M3Ui.showExpressiveChoiceDialog(
                    ctx = this@SettingsActivity,
                    title = Strings.themeLabel(vi),
                    items = themeLabels,
                    selectedIndex = idx,
                    onSelect = { which ->
                        prefs.edit().putString("theme_mode", themeModes[which]).commit()
                        syncPrefsToTargets(prefs)
                        recreate()
                    },
                    dark = dark,
                )
            }
        }
        val langChip = TextView(this).apply {
            text = "${Strings.languageLabel(vi)}: $currentLangLabel ▾"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(44)
            setPadding(px(16), px(8), px(16), px(8))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant, pal.ripple)
            setOnClickListener {
                val idx = langModes.indexOf(langMode).coerceAtLeast(0)
                M3Ui.showExpressiveChoiceDialog(
                    ctx = this@SettingsActivity,
                    title = Strings.languageLabel(vi),
                    items = langLabels,
                    selectedIndex = idx,
                    onSelect = { which ->
                        prefs.edit().putString("language_mode", langModes[which]).commit()
                        syncPrefsToTargets(prefs)
                        recreate()
                    },
                    dark = dark,
                )
            }
        }
        val updateChip = TextView(this).apply {
            text = Strings.checkUpdate(vi)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(44)
            setPadding(px(16), px(8), px(16), px(8))
            M3Ui.pillTextStyle(this, pal.primaryContainer, pal.onPrimaryContainer, rippleColor = pal.ripple)
            setOnClickListener {
                AppUpdater.showUpdateDialog(this@SettingsActivity, dark, vi)
            }
        }
        chipRow.addView(updateChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        chipRow.addView(themeChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        chipRow.addView(langChip)
        headerCard.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
        })
        root.addView(headerCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(6)
        })

        // Grouped M3 Expressive Segmented Cards per Target App (24dp outer, 4dp inner, 3dp gap)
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
            root.addView(sectionHeader)

            val groupCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }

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
            root.addView(groupCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = px(6)
            })
        }

        val centeredWrapper = FrameLayout(this).apply {
            setBackgroundColor(pal.surface)
            addView(
                root,
                FrameLayout.LayoutParams(maxContentWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL),
            )
        }
        val scrollView = ScrollView(this).apply {
            setBackgroundColor(pal.surface)
            addView(centeredWrapper, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        scrollView.setOnApplyWindowInsetsListener { _, insets ->
            val (topInset, botInset) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars())
                sb.top to sb.bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetTop to insets.systemWindowInsetBottom
            }
            root.setPadding(px(16), px(20) + topInset, px(16), px(28) + botInset)
            insets
        }
        setContentView(scrollView)
        M3Ui.applySystemBars(window, pal.surface, dark)
    }
}
