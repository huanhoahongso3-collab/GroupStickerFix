package dhp.tpl.groupstickerfix

import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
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

    @Volatile
    private var lastAppliedIgIcon: String? = null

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

        // Apply user-selected Instagram app icon from SettingsActivity dialog inside Instagram itself
        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        if (act.javaClass.name != IG_MAIN_ACTIVITY) return
                        if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return
                        val desired = HookPrefs.string(PREF_IG_SELECTED_ICON, "")
                        if (desired.isEmpty() || desired == lastAppliedIgIcon) return
                        if (IG_ICON_CHOICES.none { it.second == desired }) return

                        try {
                            val pm = act.packageManager
                            val pkg = act.packageName
                            val targetComp = ComponentName(pkg, desired)
                            pm.setComponentEnabledSetting(
                                targetComp,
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
                            XposedBridge.log("${Resolver.TAG}: applied Instagram icon -> $desired")
                        } catch (t: Throwable) {
                            XposedBridge.log("${Resolver.TAG}: apply Instagram icon failed: $t")
                        }
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instagram icon apply hook failed: $t")
        }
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
