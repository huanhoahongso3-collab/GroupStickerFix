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
import android.view.ViewGroup
import android.widget.Button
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
        when (themeMode) {
            "light" -> setTheme(android.R.style.Theme_DeviceDefault_Light_DarkActionBar)
            "dark" -> setTheme(android.R.style.Theme_DeviceDefault)
            else -> setTheme(android.R.style.Theme_DeviceDefault_DayNight)
        }
        super.onCreate(savedInstanceState)
        title = "Group Sticker Fix"
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(8), px(16), px(24))
        }

        if (!shared) {
            list.addView(TextView(this).apply {
                text = "Module is not active in LSPosed, so settings cannot be shared with Messenger / Zalo yet. Enable the module and reopen this screen."
                setPadding(0, px(8), 0, px(16))
            })
        }

        lateinit var restartBtn: Button

        fun changedTargetApps(): List<String> = Prefs.TWEAKS
            .filter { prefs.getBoolean(it.key, Prefs.defaultValue(it.key)) != initialValues[it.key] }
            .map { it.targetPkg }
            .distinct()

        fun updateRestartButton() {
            val changed = changedTargetApps()
            if (changed.isEmpty()) {
                restartBtn.isEnabled = false
                restartBtn.text = "Restart changed apps (no changes)"
            } else {
                val names = changed.map { Prefs.TARGET_APPS[it] ?: it }
                restartBtn.isEnabled = true
                restartBtn.text = "Restart changed apps (${names.joinToString(", ")})"
            }
        }

        for (t in Prefs.TWEAKS) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, px(10), 0, px(10))
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(TextView(this).apply {
                text = t.title
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
            })
            texts.addView(TextView(this).apply {
                text = t.summary
                textSize = 13f
                alpha = 0.7f
            })
            val sw = Switch(this).apply {
                isChecked = prefs.getBoolean(t.key, Prefs.defaultValue(t.key))
                setOnCheckedChangeListener { _, on ->
                    prefs.edit().putBoolean(t.key, on).commit()
                    updateRestartButton()
                }
            }
            row.addView(texts)
            row.addView(sw)
            list.addView(row)
        }

        restartBtn = Button(this).apply {
            textSize = 13f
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
                        val ok = forceStopPackage(pkg)
                        if (ok) {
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
        list.addView(restartBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(12)
        })

        list.addView(TextView(this).apply {
            text = "Changes apply the next time the feature is used. If one does not, force-stop Messenger / Zalo."
            textSize = 12f
            alpha = 0.6f
            setPadding(0, px(16), 0, px(12))
        })

        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(8), 0, 0)
        }
        themeRow.addView(TextView(this).apply {
            text = "Theme"
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        for ((mode, label) in listOf("system" to "System", "light" to "Light", "dark" to "Dark")) {
            themeRow.addView(Button(this).apply {
                text = label
                textSize = 12f
                isEnabled = themeMode != mode
                alpha = if (themeMode == mode) 1f else 0.7f
                setOnClickListener {
                    prefs.edit().putString("theme_mode", mode).commit()
                    recreate()
                }
            })
        }
        list.addView(themeRow)

        setContentView(ScrollView(this).apply { addView(list) })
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
