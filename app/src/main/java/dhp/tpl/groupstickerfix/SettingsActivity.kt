package dhp.tpl.groupstickerfix

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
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
        val dark = M3Ui.isDark(this, themeMode)
        if (dark) {
            setTheme(android.R.style.Theme_DeviceDefault_NoActionBar)
        } else {
            setTheme(android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        }
        super.onCreate(savedInstanceState)

        val pal = M3Ui.palette(this, dark)
        fun px(v: Int) = M3Ui.px(this, v)

        window.statusBarColor = pal.surface
        window.navigationBarColor = pal.surface
        @Suppress("DEPRECATION")
        if (!dark) {
            window.decorView.systemUiVisibility =
                window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            setPadding(px(16), px(20), px(16), px(28))
        }

        // Expressive Hero Header
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(8), px(4), px(16))
        }
        headerCard.addView(TextView(this).apply {
            text = "Group Sticker Fix"
            textSize = 26f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = -0.01f
        })
        headerCard.addView(TextView(this).apply {
            text = if (shared) "Active in LSPosed · Live-reloaded by hooked apps"
            else "Inactive in LSPosed · Enable module and reopen"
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
                restartBtn.text = "Restart changed apps (no changes)"
                restartBtn.setTextColor(pal.onSurfaceVariant)
                restartBtn.background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(24).toFloat())
            } else {
                val names = changed.map { Prefs.TARGET_APPS[it] ?: it }
                restartBtn.isEnabled = true
                restartBtn.text = "Restart changed apps · ${names.joinToString(", ")}"
                restartBtn.setTextColor(pal.onPrimary)
                restartBtn.background = M3Ui.roundedBg(pal.primary, px(24).toFloat(), rippleColor = pal.ripple)
            }
        }

        val thumbStates = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(pal.onPrimary, pal.onSurfaceVariant),
        )
        val trackStates = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(pal.primary, pal.surfaceContainerHigh),
        )

        // Grouped M3 Expressive Cards per Target App
        val groups = Prefs.TWEAKS.groupBy { it.targetPkg }
        for ((pkg, tweaks) in groups) {
            val appName = Prefs.TARGET_APPS[pkg] ?: pkg
            root.addView(TextView(this).apply {
                text = appName
                textSize = 13f
                setTextColor(pal.primary)
                setTypeface(typeface, Typeface.BOLD)
                letterSpacing = 0.04f
                setPadding(px(8), px(10), px(8), px(6))
            })

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = M3Ui.roundedBg(
                    fillColor = pal.surfaceContainer,
                    radiusPx = px(24).toFloat(),
                    strokeColor = pal.outlineVariant,
                    strokeWidthPx = 1,
                )
                setPadding(px(16), px(4), px(16), px(4))
            }

            tweaks.forEachIndexed { idx, t ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, px(12), 0, px(12))
                }
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = px(12)
                    }
                }
                texts.addView(TextView(this).apply {
                    text = t.title.substringAfter(": ").replaceFirstChar { it.uppercase() }
                    textSize = 15f
                    setTextColor(pal.onSurface)
                    setTypeface(typeface, Typeface.BOLD)
                })
                texts.addView(TextView(this).apply {
                    text = t.summary
                    textSize = 12.5f
                    setTextColor(pal.onSurfaceVariant)
                    setPadding(0, px(2), 0, 0)
                })
                val sw = Switch(this).apply {
                    isChecked = prefs.getBoolean(t.key, Prefs.defaultValue(t.key))
                    thumbTintList = thumbStates
                    trackTintList = trackStates
                    setOnCheckedChangeListener { _, on ->
                        prefs.edit().putBoolean(t.key, on).commit()
                        updateRestartButton()
                    }
                }
                row.addView(texts)
                row.addView(sw)
                card.addView(row)

                if (idx < tweaks.lastIndex) {
                    card.addView(View(this).apply {
                        setBackgroundColor(pal.outlineVariant)
                        alpha = 0.35f
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
                }
            }
            root.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = px(8)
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
                            if (restarted.isNotEmpty()) append("Restarted: ${restarted.joinToString(", ")}")
                            if (needManual.isNotEmpty()) {
                                if (isNotEmpty()) append("\n")
                                append("Root unavailable — force-stop manually: ${needManual.joinToString(", ")}")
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
            topMargin = px(12)
        })

        // Expressive Segmented Theme Control
        val themeCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainer, px(24).toFloat(), pal.outlineVariant, 1)
            setPadding(px(14), px(8), px(8), px(8))
        }
        themeCard.addView(TextView(this).apply {
            text = "Theme"
            textSize = 14f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val segGroup = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(999).toFloat())
            setPadding(px(3), px(3), px(3), px(3))
        }
        for ((mode, label) in listOf("system" to "System", "light" to "Light", "dark" to "Dark")) {
            val selected = themeMode == mode
            segGroup.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) pal.onPrimaryContainer else pal.onSurfaceVariant)
                setPadding(px(12), px(7), px(12), px(7))
                background = if (selected) {
                    M3Ui.roundedBg(pal.primaryContainer, px(999).toFloat())
                } else {
                    M3Ui.roundedBg(0, px(999).toFloat(), rippleColor = pal.ripple)
                }
                isClickable = !selected
                setOnClickListener {
                    if (!selected) {
                        prefs.edit().putString("theme_mode", mode).commit()
                        recreate()
                    }
                }
            })
        }
        themeCard.addView(segGroup)
        root.addView(themeCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(12)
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
