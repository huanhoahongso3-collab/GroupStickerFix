package dhp.tpl.groupstickerfix

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {
    private val initialValues = LinkedHashMap<String, Boolean>()

    @SuppressLint("WorldReadableFiles")
    private fun openPrefs(): Pair<SharedPreferences, Boolean> = try {
        @Suppress("DEPRECATION")
        getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE) to true
    } catch (_: SecurityException) {
        getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE) to false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val (prefs, shared) = openPrefs()
        for (t in Prefs.TWEAKS) {
            val saved = savedInstanceState?.takeIf { it.containsKey("init_${t.key}") }?.getBoolean("init_${t.key}")
            initialValues[t.key] = saved ?: prefs.getBoolean(t.key, Prefs.defaultValue(t.key))
        }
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
        fun tr(en: String, viStr: String) = Strings.pick(vi, en, viStr)

        M3Ui.applySystemBars(window, pal.surface, dark)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(px(16), px(20), px(16), px(28))
        }

        // Expressive Hero Header
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(8), px(4), px(12))
        }
        headerCard.addView(TextView(this).apply {
            text = "Group Sticker Fix"
            textSize = 26f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = -0.01f
        })
        headerCard.addView(TextView(this).apply {
            text = if (shared) {
                tr("Active in LSPosed · Live-reloaded by hooked apps", "Đã kích hoạt trong LSPosed · Tự đồng bộ")
            } else {
                tr("Inactive in LSPosed · Enable module and reopen", "Chưa kích hoạt trong LSPosed · Bật module và mở lại")
            }
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (shared) pal.onTertiaryContainer else pal.onErrorContainer)
            setPadding(px(12), px(6), px(12), px(6))
            background = M3Ui.roundedBg(
                fillColor = if (shared) pal.tertiaryContainer else pal.errorContainer,
                radiusPx = px(999).toFloat(),
            )
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(8)
            }
        })

        // Expressive Monet Chips for Theme & Language (summon M3 Expressive choice dialogs)
        val themeModes = listOf("system", "light", "dark")
        val themeLabels = listOf(
            tr("System", "Hệ thống"),
            tr("Light", "Sáng"),
            tr("Dark", "Tối"),
        )
        val currentThemeLabel = themeLabels[themeModes.indexOf(themeMode).coerceAtLeast(0)]

        val langModes = listOf("system", "en", "vi")
        val langLabels = listOf(
            tr("System", "Hệ thống"),
            "English",
            "Tiếng Việt",
        )
        val currentLangLabel = langLabels[langModes.indexOf(langMode).coerceAtLeast(0)]

        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(12), 0, 0)
        }
        val themeChip = TextView(this).apply {
            text = "${tr("Theme", "Giao diện")}: $currentThemeLabel ▾"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(14), px(8), px(14), px(8))
            M3Ui.pillTextStyle(this, pal.secondaryContainer, pal.onSecondaryContainer)
            setOnClickListener {
                val idx = themeModes.indexOf(themeMode).coerceAtLeast(0)
                M3Ui.showExpressiveChoiceDialog(
                    ctx = this@SettingsActivity,
                    title = tr("Theme", "Giao diện"),
                    items = themeLabels,
                    selectedIndex = idx,
                    onSelect = { which ->
                        prefs.edit().putString("theme_mode", themeModes[which]).commit()
                        recreate()
                    },
                    dark = dark,
                )
            }
        }
        val langChip = TextView(this).apply {
            text = "${tr("Language", "Ngôn ngữ")}: $currentLangLabel ▾"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(14), px(8), px(14), px(8))
            M3Ui.pillTextStyle(this, pal.primaryContainer, pal.onPrimaryContainer)
            setOnClickListener {
                val idx = langModes.indexOf(langMode).coerceAtLeast(0)
                M3Ui.showExpressiveChoiceDialog(
                    ctx = this@SettingsActivity,
                    title = tr("Language", "Ngôn ngữ"),
                    items = langLabels,
                    selectedIndex = idx,
                    onSelect = { which ->
                        prefs.edit().putString("language_mode", langModes[which]).commit()
                        recreate()
                    },
                    dark = dark,
                )
            }
        }
        chipRow.addView(themeChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        chipRow.addView(langChip)
        headerCard.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
        })
        root.addView(headerCard)

        lateinit var restartBtn: TextView

        fun changedTargetApps(): List<String> = Prefs.TWEAKS
            .filter { prefs.getBoolean(it.key, Prefs.defaultValue(it.key)) != initialValues[it.key] }
            .map { it.targetPkg }
            .distinct()

        fun updateRestartButton() {
            val changed = changedTargetApps()
            if (changed.isEmpty()) {
                restartBtn.isEnabled = false
                restartBtn.text = tr("Restart changed apps (no changes)", "Khởi động lại app đã đổi (chưa thay đổi)")
                restartBtn.setTextColor(pal.onSurfaceVariant)
                restartBtn.background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(24).toFloat())
            } else {
                val names = changed.map { Prefs.TARGET_APPS[it] ?: it }
                restartBtn.isEnabled = true
                restartBtn.text = "${tr("Restart changed apps", "Khởi động lại")} · ${names.joinToString(", ")}"
                restartBtn.setTextColor(pal.onPrimary)
                restartBtn.background = M3Ui.roundedBg(pal.primary, px(24).toFloat(), rippleColor = pal.ripple)
                M3Ui.applyExpressivePress(restartBtn)
            }
        }

        // Grouped M3 Expressive Segmented Cards per Target App (24dp outer, 4dp inner, 3dp gap)
        val groups = Prefs.TWEAKS.groupBy { it.targetPkg }
        for ((pkg, tweaks) in groups) {
            val appName = Prefs.TARGET_APPS[pkg] ?: pkg
            root.addView(TextView(this).apply {
                text = appName
                textSize = 14f
                setTextColor(pal.primary)
                setTypeface(typeface, Typeface.BOLD)
                letterSpacing = 0.02f
                setPadding(px(10), px(14), px(10), px(8))
            })

            val groupCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }

            tweaks.forEachIndexed { idx, t ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = M3Ui.segmentedItemBg(this@SettingsActivity, idx, tweaks.size, pal.surfaceContainer, pal.ripple)
                    setPadding(px(18), px(14), px(16), px(14))
                }
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = px(14)
                    }
                }
                texts.addView(TextView(this).apply {
                    text = Strings.tweakTitle(t.key, vi)
                    textSize = 15.5f
                    setTextColor(pal.onSurface)
                    setTypeface(typeface, Typeface.BOLD)
                })
                texts.addView(TextView(this).apply {
                    text = Strings.tweakSummary(t.key, vi)
                    textSize = 12.5f
                    setTextColor(pal.onSurfaceVariant)
                    setPadding(0, px(3), 0, 0)
                })
                val sw = M3Ui.createExpressiveSwitch(
                    ctx = this,
                    pal = pal,
                    initialChecked = prefs.getBoolean(t.key, Prefs.defaultValue(t.key)),
                ) { on ->
                    prefs.edit().putBoolean(t.key, on).commit()
                    updateRestartButton()
                }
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

        // Expressive Restart Button
        restartBtn = TextView(this).apply {
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(px(20), px(14), px(20), px(14))
            setOnClickListener {
                val targets = changedTargetApps()
                if (targets.isEmpty()) return@setOnClickListener
                isEnabled = false
                Thread {
                    val restarted = ArrayList<String>()
                    val needManual = ArrayList<String>()
                    var openedSettings = false
                    for (pkg in targets) {
                        val label = Prefs.TARGET_APPS[pkg] ?: pkg
                        if (forceStopPackage(pkg)) {
                            restarted.add(label)
                            for (t in Prefs.TWEAKS) {
                                if (t.targetPkg == pkg) {
                                    initialValues[t.key] = prefs.getBoolean(t.key, Prefs.defaultValue(t.key))
                                }
                            }
                            runOnUiThread {
                                try {
                                    packageManager.getLaunchIntentForPackage(pkg)?.apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }?.let { startActivity(it) }
                                } catch (_: Throwable) {}
                            }
                        } else {
                            needManual.add(label)
                            if (!openedSettings) {
                                openedSettings = true
                                runOnUiThread {
                                    try {
                                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
                                    } catch (_: Throwable) {}
                                }
                            }
                        }
                    }
                    runOnUiThread {
                        val msg = buildString {
                            if (restarted.isNotEmpty()) append("${tr("Restarted", "Đã khởi động lại")}: ${restarted.joinToString(", ")}")
                            if (needManual.isNotEmpty()) {
                                if (isNotEmpty()) append("\n")
                                append("${tr("Root unavailable — force-stop manually", "Không có Root — hãy buộc dừng thủ công")}: ${needManual.joinToString(", ")}")
                            }
                        }
                        if (msg.isNotEmpty()) Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
                        updateRestartButton()
                    }
                }.start()
            }
        }
        updateRestartButton()
        root.addView(restartBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(14)
        })

        lateinit var forceStopAllBtn: TextView
        forceStopAllBtn = TextView(this).apply {
            text = tr("Force-stop all scoped apps", "Buộc dừng tất cả app đã hook")
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(pal.onErrorContainer)
            background = M3Ui.roundedBg(pal.errorContainer, px(24).toFloat(), rippleColor = pal.ripple)
            setPadding(px(20), px(14), px(20), px(14))
            M3Ui.applyExpressivePress(this)
            setOnClickListener {
                isEnabled = false
                Thread {
                    val stopped = ArrayList<String>()
                    val needManual = ArrayList<String>()
                    var openedSettings = false
                    for ((pkg, label) in Prefs.TARGET_APPS) {
                        if (forceStopPackage(pkg)) {
                            stopped.add(label)
                            for (t in Prefs.TWEAKS) {
                                if (t.targetPkg == pkg) {
                                    initialValues[t.key] = prefs.getBoolean(t.key, Prefs.defaultValue(t.key))
                                }
                            }
                        } else {
                            needManual.add(label)
                            if (!openedSettings) {
                                openedSettings = true
                                runOnUiThread {
                                    try {
                                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
                                    } catch (_: Throwable) {}
                                }
                            }
                        }
                    }
                    runOnUiThread {
                        val msg = buildString {
                            if (stopped.isNotEmpty()) append("${tr("Force-stopped", "Đã buộc dừng")}: ${stopped.joinToString(", ")}")
                            if (needManual.isNotEmpty()) {
                                if (isNotEmpty()) append("\n")
                                append("${tr("Root unavailable — force-stop manually", "Không có Root — hãy buộc dừng thủ công")}: ${needManual.joinToString(", ")}")
                            }
                        }
                        if (msg.isNotEmpty()) Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
                        isEnabled = true
                        updateRestartButton()
                    }
                }.start()
            }
        }
        root.addView(forceStopAllBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(8)
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(pal.surface)
            addView(root)
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        for ((k, v) in initialValues) {
            outState.putBoolean("init_$k", v)
        }
    }

    private fun forceStopPackage(pkg: String): Boolean = try {
        val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", "am force-stop $pkg"))
        proc.waitFor() == 0
    } catch (_: Throwable) {
        false
    }
}
