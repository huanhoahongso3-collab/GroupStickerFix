package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.lang.ref.WeakReference
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Unlocks hidden/subscription-gated custom app icons in Facebook, Messenger, and Instagram.
 *
 * Uses DexKit string/structural fingerprints rather than hardcoded obfuscated names so hooks
 * survive app updates.
 */
object AppIconsUnlock {
    const val PKG_FACEBOOK = "com.facebook.katana"
    const val PREF_IG_SELECTED_ICON = "ig_selected_app_icon"

    val IG_ICON_CHOICES: List<Pair<String, String>> = listOf(
        "Default" to "com.instagram.android.activity.MainTabActivity",
        "K-Pop" to "com.instagram.android.activity.MainTabActivity.kpop",
        "Floral" to "com.instagram.android.activity.MainTabActivity.floral",
        "Fire" to "com.instagram.android.activity.MainTabActivity.flame",
        "Slime" to "com.instagram.android.activity.MainTabActivity.slime",
        "Neon" to "com.instagram.android.activity.MainTabActivity.neon",
        "Metal" to "com.instagram.android.activity.MainTabActivity.metal",
        "Haruko" to "com.instagram.android.activity.MainTabActivity.haruko",
        "Felipe" to "com.instagram.android.activity.MainTabActivity.felipe",
        "Humberto" to "com.instagram.android.activity.MainTabActivity.humberto",
        "Zipeng" to "com.instagram.android.activity.MainTabActivity.zipeng",
        "Uzo" to "com.instagram.android.activity.MainTabActivity.uzo",
        "Ricky" to "com.instagram.android.activity.MainTabActivity.ricky",
        "Throwback" to "com.instagram.android.activity.MainTabActivity.throwback",
    )

    private const val CUSTOM_APP_ICON = "CUSTOM_APP_ICON"
    private const val IG_MAIN_ACTIVITY = "com.instagram.mainactivity.InstagramMainActivity"
    private const val IG_OVERLAY_TAG = "gsf_ig_icon_overlay"
    private const val IG_LOCAL_PREFS = "gsf_ig_app_icon"
    private const val IG_SHORTCUT_ID = "gsf_change_app_icon"
    private const val IG_EXTRA_OPEN_PICKER = "gsf_open_icon_picker"

    private val SETTINGS_TITLES = setOf(
        "settings and activity",
        "cài đặt và hoạt động",
    )

    @Volatile
    private var lastAppliedIgIcon: String? = null

    @Volatile
    private var openPickerPendingAt = 0L

    private var monitoredActivityRef: WeakReference<Activity>? = null
    private var overlayCheckRunnable: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    fun installFacebook(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        if (!HookPrefs.enabled(Prefs.FACEBOOK_UNLOCK_APP_ICONS)) return
        try {
            val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, "fb_app_icons") { bridge ->
                val out = mutableListOf<org.luckypray.dexkit.result.MethodData>()

                // 1) SubsBenefitStatusChecker methods taking (String) -> boolean
                val checkerClasses = bridge.findClass(
                    FindClass.create().matcher(
                        ClassMatcher.create().usingStrings("SubsBenefitStatusChecker")
                    )
                )
                for (cls in checkerClasses) {
                    val boolMethods = bridge.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create()
                                .declaredClass(cls.name)
                                .paramTypes(String::class.java)
                                .returnType(Boolean::class.javaPrimitiveType!!)
                        )
                    )
                    out.addAll(boolMethods)
                }

                // 2) shouldShowChangeAppIconBookmark$... if present
                val bookmarkMethods = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .name("shouldShowChangeAppIconBookmark\$fbandroid_java_com_facebook_bookmark_settings_settings")
                            .returnType(Boolean::class.javaPrimitiveType!!)
                    )
                )
                out.addAll(bookmarkMethods)

                out.distinctBy { it.descriptor }
            }

            // 3) Also hook ChangeAppIconFragment's benefitsListener (Set<String> -> void) so it never flips unlocked back to false
            val listenerMethods = Resolver.resolve(lp, modulePath, Resolver.ANY, "fb_app_icons_listener") { bridge ->
                bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .paramTypes(Set::class.java)
                            .returnType(Void.TYPE)
                            .usingStrings("fb_app_icon_selection_screen", CUSTOM_APP_ICON)
                    )
                )
            }

            var hooked = 0
            if (!methods.isNullOrEmpty()) {
                for (m in methods) {
                    val matchArg = m.parameterCount == 1 && m.parameterTypes[0] == String::class.java
                    hookReturnTrueForIcon(m, Prefs.FACEBOOK_UNLOCK_APP_ICONS, matchArg = matchArg)
                    XposedBridge.log("${Resolver.TAG}: FB app icon hook -> ${m.declaringClass.name}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                    hooked++
                }
            }
            if (!listenerMethods.isNullOrEmpty()) {
                for (m in listenerMethods) {
                    XposedBridge.hookMethod(
                        m,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (!HookPrefs.enabled(Prefs.FACEBOOK_UNLOCK_APP_ICONS)) return
                                @Suppress("UNCHECKED_CAST")
                                val orig = param.args.getOrNull(0) as? Set<String> ?: return
                                if (!orig.contains(CUSTOM_APP_ICON)) {
                                    param.args[0] = LinkedHashSet(orig).apply { add(CUSTOM_APP_ICON) }
                                }
                            }
                        },
                    )
                    XposedBridge.log("${Resolver.TAG}: FB app icon listener hook -> ${m.declaringClass.name}.${m.name}")
                    hooked++
                }
            }

            if (hooked == 0) {
                PatchMonitor.reportFailure("Facebook: unlock app icons", Prefs.FACEBOOK_UNLOCK_APP_ICONS)
                return
            }
            XposedBridge.log("${Resolver.TAG}: Facebook unlock app icons hooked $hooked method(s)")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Facebook unlock app icons failed: $t")
            PatchMonitor.reportFailure("Facebook: unlock app icons", Prefs.FACEBOOK_UNLOCK_APP_ICONS)
        }
    }

    fun installMessenger(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        if (!HookPrefs.enabled(Prefs.MESSENGER_UNLOCK_APP_ICONS)) return
        try {
            val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_app_icons") { bridge ->
                val out = mutableListOf<org.luckypray.dexkit.result.MethodData>()

                // AppIconManager class identified by unique launcher alias string
                val managerClasses = bridge.findClass(
                    FindClass.create().matcher(
                        ClassMatcher.create().usingStrings("com.facebook.orca.LauncherAliasClassicBlue")
                    )
                )
                for (cls in managerClasses) {
                    // Static (FbUserSession) -> boolean and instance (Context, FbUserSession) -> boolean
                    val allBool = bridge.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create()
                                .declaredClass(cls.name)
                                .returnType(Boolean::class.javaPrimitiveType!!)
                                .usingStrings(CUSTOM_APP_ICON)
                        )
                    )
                    out.addAll(allBool)
                }

                out.distinctBy { it.descriptor }
            }

            if (methods.isNullOrEmpty()) {
                PatchMonitor.reportFailure("Messenger: unlock app icons", Prefs.MESSENGER_UNLOCK_APP_ICONS)
                return
            }

            var hooked = 0
            for (m in methods) {
                hookReturnTrueForIcon(m, Prefs.MESSENGER_UNLOCK_APP_ICONS, matchArg = false)
                XposedBridge.log("${Resolver.TAG}: MSGR app icon hook -> ${m.declaringClass.name}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                hooked++
            }
            XposedBridge.log("${Resolver.TAG}: Messenger unlock app icons hooked $hooked method(s)")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Messenger unlock app icons failed: $t")
            PatchMonitor.reportFailure("Messenger: unlock app icons", Prefs.MESSENGER_UNLOCK_APP_ICONS)
        }
    }

    fun installInstagram(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return
        try {
            val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, "ig_app_icons_v2") { bridge ->
                val out = mutableListOf<org.luckypray.dexkit.result.MethodData>()

                // Find AuraAppIconPickerFragment and its benefit-check callees
                val pickerClasses = bridge.findClass(
                    FindClass.create().matcher(
                        ClassMatcher.create().usingStrings("AuraAppIconPickerFragment")
                    )
                )
                for (cls in pickerClasses) {
                    val onViewCreated = bridge.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create()
                                .declaredClass(cls.name)
                                .name("onViewCreated")
                        )
                    ).firstOrNull() ?: continue

                    for (invoke in onViewCreated.invokes) {
                        if (invoke.returnTypeName == "boolean" &&
                            invoke.paramCount == 1 &&
                            invoke.paramTypeNames.firstOrNull() == "com.instagram.common.session.UserSession"
                        ) {
                            out.add(invoke)
                        }
                    }
                }

                out.distinctBy { it.descriptor }
            }

            if (methods.isNullOrEmpty()) {
                PatchMonitor.reportFailure("Instagram: unlock app icons", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
                return
            }

            var hooked = 0
            for (m in methods) {
                if (!Modifier.isStatic(m.modifiers)) continue
                hookReturnTrueForIcon(m, Prefs.INSTAGRAM_UNLOCK_APP_ICONS, matchArg = false)
                XposedBridge.log("${Resolver.TAG}: IG app icon hook -> ${m.declaringClass.name}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                hooked++
            }
            if (hooked == 0) {
                PatchMonitor.reportFailure("Instagram: unlock app icons", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
                return
            }
            XposedBridge.log("${Resolver.TAG}: Instagram unlock app icons hooked $hooked method(s)")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instagram unlock app icons failed: $t")
            PatchMonitor.reportFailure("Instagram: unlock app icons", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
        }

        // Apply remembered icon + show top-right overlay button only at root of "Settings and activity"
        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return

                        // Capture shortcut tap even on transient URL handler activities
                        val isCustomIconIntent = act.intent?.getBooleanExtra(IG_EXTRA_OPEN_PICKER, false) == true ||
                            act.intent?.data?.host == "custom_app_icon"
                        if (isCustomIconIntent) {
                            act.intent?.removeExtra(IG_EXTRA_OPEN_PICKER)
                            act.intent?.data = null
                            openPickerPendingAt = System.currentTimeMillis()
                        }

                        // Open dialog on the real main activity once the URL handler finishes
                        if (openPickerPendingAt > 0L && System.currentTimeMillis() - openPickerPendingAt < 10_000L && !act.isFinishing && !act.isDestroyed && act.javaClass.name == IG_MAIN_ACTIVITY) {
                            openPickerPendingAt = 0L
                            mainHandler.postDelayed({
                                if (!act.isFinishing && !act.isDestroyed) showIgIconPickerDialog(act)
                            }, 250L)
                        }

                        // Re-apply saved icon + register launcher shortcut
                        if (act.javaClass.name == IG_MAIN_ACTIVITY) {
                            registerIgLauncherShortcut(act)
                            val saved = act.getSharedPreferences(IG_LOCAL_PREFS, Context.MODE_PRIVATE)
                                .getString(PREF_IG_SELECTED_ICON, "") ?: ""
                            if (saved.isNotEmpty() && saved != lastAppliedIgIcon && IG_ICON_CHOICES.any { it.second == saved }) {
                                applyIgIcon(act, saved)
                            }
                        }

                        startOverlayMonitor(act)
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onNewIntent",
                Intent::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        val intent = param.args.getOrNull(0) as? Intent ?: return
                        if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return
                        if (intent.getBooleanExtra(IG_EXTRA_OPEN_PICKER, false)) {
                            intent.removeExtra(IG_EXTRA_OPEN_PICKER)
                            mainHandler.postDelayed({
                                if (!act.isFinishing && !act.isDestroyed) showIgIconPickerDialog(act)
                            }, 200L)
                        }
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onPause",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        if (monitoredActivityRef?.get() === act) {
                            stopOverlayMonitor()
                        }
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instagram icon overlay hook failed: $t")
        }
    }

    private fun registerIgLauncherShortcut(act: Activity) {
        try {
            val sm = act.getSystemService(ShortcutManager::class.java) ?: return
            val vi = Strings.isVietnamese(act)
            val launchIntent = act.packageManager.getLaunchIntentForPackage(act.packageName) ?: return
            val intent = Intent(launchIntent).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(IG_EXTRA_OPEN_PICKER, true)
            }
            val iconRes = act.applicationInfo.icon
            val shortcut = ShortcutInfo.Builder(act, IG_SHORTCUT_ID)
                .setShortLabel(Strings.pick(vi, "App Icon", "Đổi biểu tượng"))
                .setLongLabel(Strings.pick(vi, "Change App Icon", "Đổi biểu tượng Instagram"))
                .setIcon(if (iconRes != 0) Icon.createWithResource(act, iconRes) else Icon.createWithResource(act, android.R.drawable.ic_menu_gallery))
                .setIntent(intent)
                .build()
            sm.addDynamicShortcuts(listOf(shortcut))
            XposedBridge.log("${Resolver.TAG}: registered IG launcher shortcut via ${launchIntent.component}")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: registerIgLauncherShortcut failed: $t")
        }
    }

    private fun startOverlayMonitor(act: Activity) {
        stopOverlayMonitor()
        monitoredActivityRef = WeakReference(act)
        val runnable = object : Runnable {
            override fun run() {
                val target = monitoredActivityRef?.get() ?: return
                if (target.isFinishing || target.isDestroyed) return
                try {
                    updateSettingsOverlay(target)
                } catch (_: Throwable) {}
                mainHandler.postDelayed(this, 500L)
            }
        }
        overlayCheckRunnable = runnable
        mainHandler.postDelayed(runnable, 200L)
    }

    private fun stopOverlayMonitor() {
        overlayCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        overlayCheckRunnable = null
        monitoredActivityRef = null
    }

    private fun updateSettingsOverlay(act: Activity) {
        val content = act.findViewById<ViewGroup>(android.R.id.content) ?: return
        val enabled = HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
        val atSettingsRoot = enabled && hasVisibleSettingsTitle(content)
        val existing = content.findViewWithTag<View>(IG_OVERLAY_TAG)

        if (!atSettingsRoot) {
            if (existing != null) existing.visibility = View.GONE
            return
        }

        if (existing != null) {
            existing.visibility = View.VISIBLE
            existing.bringToFront()
            return
        }

        val vi = Strings.isVietnamese(act)
        val dark = M3Ui.isDark(act, "system")
        val pal = M3Ui.palette(act, dark)
        fun px(v: Int) = M3Ui.px(act, v)

        val btn = TextView(act).apply {
            tag = IG_OVERLAY_TAG
            text = Strings.pick(vi, "App Icon", "Biểu tượng")
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(14), px(7), px(14), px(7))
            M3Ui.pillTextStyle(this, pal.primaryContainer, pal.onPrimaryContainer)
            elevation = px(6).toFloat()
            setOnClickListener { showIgIconPickerDialog(act) }
        }
        val statusBarH = act.resources.getIdentifier("status_bar_height", "dimen", "android")
            .takeIf { it > 0 }?.let { act.resources.getDimensionPixelSize(it) } ?: px(24)
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END,
        ).apply {
            topMargin = statusBarH + px(8)
            marginEnd = px(14)
        }
        content.addView(btn, lp)
    }

    private fun hasVisibleSettingsTitle(view: View): Boolean {
        if (view.visibility != View.VISIBLE || view.alpha < 0.1f) return false
        if (view.tag == IG_OVERLAY_TAG) return false
        val maxY = view.resources.displayMetrics.heightPixels / 3
        val cd = view.contentDescription?.toString()?.trim()?.lowercase()
        if (cd != null && cd in SETTINGS_TITLES) {
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            if (loc[1] in 0..maxY) return true
        }
        if (view is TextView) {
            val txt = view.text?.toString()?.trim()?.lowercase()
            if (txt != null && txt in SETTINGS_TITLES) {
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                if (loc[1] in 0..maxY) return true
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (hasVisibleSettingsTitle(view.getChildAt(i))) return true
            }
        }
        return false
    }

    private fun applyIgIcon(act: Activity, desired: String) {
        try {
            val pm = act.packageManager
            val pkg = act.packageName
            pm.setComponentEnabledSetting(
                ComponentName(pkg, desired),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            for ((_, alias) in IG_ICON_CHOICES) {
                if (alias != desired) {
                    pm.setComponentEnabledSetting(
                        ComponentName(pkg, alias),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP,
                    )
                }
            }
            lastAppliedIgIcon = desired
            act.getSharedPreferences(IG_LOCAL_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_IG_SELECTED_ICON, desired)
                .apply()
            XposedBridge.log("${Resolver.TAG}: applied Instagram icon -> $desired")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: apply Instagram icon failed: $t")
        }
    }

    private fun showIgIconPickerDialog(act: Activity) {
        val vi = Strings.isVietnamese(act)
        val dark = M3Ui.isDark(act, "system")
        val pal = M3Ui.palette(act, dark)
        fun px(v: Int) = M3Ui.px(act, v)
        fun tr(en: String, viStr: String) = Strings.pick(vi, en, viStr)

        val selectedAlias = act.getSharedPreferences(IG_LOCAL_PREFS, Context.MODE_PRIVATE)
            .getString(PREF_IG_SELECTED_ICON, IG_ICON_CHOICES[0].second)

        val dialog = Dialog(act)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(28).toFloat())
            setPadding(px(18), px(20), px(18), px(14))
        }

        card.addView(TextView(act).apply {
            text = tr("Instagram app icon", "Biểu tượng Instagram")
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.onSurface)
            setPadding(px(6), 0, px(6), px(12))
        })

        val listCol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        for ((idx, pair) in IG_ICON_CHOICES.withIndex()) {
            val (label, alias) = pair
            val isSelected = alias == selectedAlias
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(12), px(10), px(14), px(10))
                background = M3Ui.segmentedItemBg(
                    act,
                    idx,
                    IG_ICON_CHOICES.size,
                    if (isSelected) pal.primaryContainer else pal.surfaceContainer,
                    pal.ripple,
                )
                setOnClickListener {
                    dialog.dismiss()
                    applyIgIcon(act, alias)
                    Toast.makeText(
                        act,
                        tr("App icon set to $label", "Đã đổi biểu tượng thành $label"),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }

            val iconView = ImageView(act).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                val drawable = runCatching {
                    act.packageManager.getActivityIcon(ComponentName(act.packageName, alias))
                }.getOrElse {
                    runCatching { act.packageManager.getApplicationIcon(act.packageName) }.getOrNull()
                }
                if (drawable != null) setImageDrawable(drawable)
                layoutParams = LinearLayout.LayoutParams(px(40), px(40)).apply { marginEnd = px(14) }
            }
            row.addView(iconView)

            row.addView(TextView(act).apply {
                text = label
                textSize = 15.5f
                setTypeface(typeface, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (isSelected) pal.onPrimaryContainer else pal.onSurface)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })

            if (isSelected) {
                row.addView(TextView(act).apply {
                    text = "✓"
                    textSize = 16f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(pal.onPrimaryContainer)
                })
            }

            listCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (idx < IG_ICON_CHOICES.lastIndex) bottomMargin = px(3)
            })
        }

        card.addView(ScrollView(act).apply {
            isVerticalScrollBarEnabled = false
            addView(listCol)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (act.resources.displayMetrics.heightPixels * 0.55f).toInt(),
            )
        })

        card.addView(TextView(act).apply {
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
            (act.resources.displayMetrics.widthPixels * 0.9f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    private fun hookReturnTrueForIcon(method: Method, prefKey: String, matchArg: Boolean) {
        XposedBridge.hookMethod(
            method,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(prefKey)) return
                    if (matchArg) {
                        val arg = param.args.getOrNull(0) as? String ?: return
                        if (arg != CUSTOM_APP_ICON) return
                    }
                    param.result = true
                }
            },
        )
    }
}
