package dhp.tpl.groupstickerfix

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {

    @SuppressLint("WorldReadableFiles")
    private fun openPrefs(): Pair<SharedPreferences, Boolean> = try {
        @Suppress("DEPRECATION")
        getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE) to true
    } catch (_: SecurityException) {
        getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE) to false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val (prefs, shared) = openPrefs()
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
                if (t.key == Prefs.INSTAGRAM_UNLOCK_APP_ICONS) {
                    val choices = AppIconsUnlock.IG_ICON_CHOICES
                    val currentAlias = prefs.getString(AppIconsUnlock.PREF_IG_SELECTED_ICON, choices[0].second)
                    val currentLabel = choices.firstOrNull { it.second == currentAlias }?.first ?: choices[0].first
                    val openBtn = TextView(this).apply {
                        text = "${tr("App icon", "Biểu tượng")}: $currentLabel ▾"
                        textSize = 12f
                        setTypeface(typeface, Typeface.BOLD)
                        setPadding(px(12), px(6), px(12), px(6))
                        M3Ui.pillTextStyle(this, pal.primaryContainer, pal.onPrimaryContainer)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            topMargin = px(8)
                        }
                        setOnClickListener {
                            val selectedAlias = prefs.getString(AppIconsUnlock.PREF_IG_SELECTED_ICON, choices[0].second)
                            showIgIconPickerDialog(
                                choices = choices,
                                selectedAlias = selectedAlias,
                                dark = dark,
                                vi = vi,
                            ) { label, alias ->
                                prefs.edit().putString(AppIconsUnlock.PREF_IG_SELECTED_ICON, alias).commit()
                                text = "${tr("App icon", "Biểu tượng")}: $label ▾"
                                Toast.makeText(
                                    this@SettingsActivity,
                                    tr("Saved! Reopen Instagram to apply $label icon.", "Đã lưu! Mở lại Instagram để áp dụng biểu tượng $label."),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    }
                    texts.addView(openBtn)
                }
                val sw = M3Ui.createExpressiveSwitch(
                    ctx = this,
                    pal = pal,
                    initialChecked = prefs.getBoolean(t.key, Prefs.defaultValue(t.key)),
                ) { on ->
                    prefs.edit().putBoolean(t.key, on).commit()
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

        setContentView(ScrollView(this).apply {
            setBackgroundColor(pal.surface)
            addView(root)
        })
        M3Ui.applySystemBars(window, pal.surface, dark)
    }

    private fun showIgIconPickerDialog(
        choices: List<Pair<String, String>>,
        selectedAlias: String?,
        dark: Boolean,
        vi: Boolean,
        onSelect: (label: String, alias: String) -> Unit,
    ) {
        val pal = M3Ui.palette(this, dark)
        fun px(v: Int) = M3Ui.px(this, v)
        fun tr(en: String, viStr: String) = Strings.pick(vi, en, viStr)

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(28).toFloat())
            setPadding(px(18), px(20), px(18), px(14))
        }

        card.addView(TextView(this).apply {
            text = tr("Instagram app icon", "Biểu tượng Instagram")
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.onSurface)
            setPadding(px(6), 0, px(6), px(12))
        })

        val listCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        for ((idx, pair) in choices.withIndex()) {
            val (label, alias) = pair
            val isSelected = alias == selectedAlias
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(12), px(10), px(14), px(10))
                background = M3Ui.segmentedItemBg(
                    this@SettingsActivity,
                    idx,
                    choices.size,
                    if (isSelected) pal.primaryContainer else pal.surfaceContainer,
                    pal.ripple,
                )
                setOnClickListener {
                    dialog.dismiss()
                    onSelect(label, alias)
                }
            }

            val iconView = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                val drawable = runCatching {
                    packageManager.getActivityIcon(ComponentName(Prefs.PKG_INSTAGRAM, alias))
                }.getOrElse {
                    runCatching { packageManager.getApplicationIcon(Prefs.PKG_INSTAGRAM) }.getOrNull()
                }
                if (drawable != null) setImageDrawable(drawable)
                layoutParams = LinearLayout.LayoutParams(px(40), px(40)).apply {
                    marginEnd = px(14)
                }
            }
            row.addView(iconView)

            row.addView(TextView(this).apply {
                text = label
                textSize = 15.5f
                setTypeface(typeface, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (isSelected) pal.onPrimaryContainer else pal.onSurface)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })

            if (isSelected) {
                row.addView(TextView(this).apply {
                    text = "✓"
                    textSize = 16f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(pal.onPrimaryContainer)
                })
            }

            listCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (idx < choices.lastIndex) bottomMargin = px(3)
            })
        }

        card.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(listCol)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.55f).toInt(),
            )
        })

        card.addView(TextView(this).apply {
            text = tr("Close", "Đóng")
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.primary)
            setPadding(px(16), px(12), px(16), px(6))
            gravity = Gravity.END
            setOnClickListener { dialog.dismiss() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })

        dialog.setContentView(card)
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.9f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }
}
