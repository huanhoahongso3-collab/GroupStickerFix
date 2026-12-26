package dhp.tpl.groupstickerfix

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.Toast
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
    const val PREF_OPEN_IG_PICKER_AT = "open_ig_icon_picker_at"

    private const val CUSTOM_APP_ICON = "CUSTOM_APP_ICON"
    private const val IG_USER_SESSION = "com.instagram.common.session.UserSession"
    private const val IG_MAIN_ACTIVITY = "com.instagram.mainactivity.InstagramMainActivity"

    @Volatile
    private var lastHandledIgPickerAt = 0L

    @Volatile
    private var igLauncherMethod: Method? = null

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

            // Resolve the AuraAppIconPickerFragment launcher (Activity, UserSession, String) -> void
            igLauncherMethod = Resolver.resolve(lp, modulePath, 1, "ig_app_icons_launcher") { bridge ->
                val pickerCls = bridge.findClass(
                    FindClass.create().matcher(
                        ClassMatcher.create().usingStrings("AuraAppIconPickerFragment")
                    )
                ).firstOrNull() ?: return@resolve null

                bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .paramTypes(Activity::class.java.name, IG_USER_SESSION, String::class.java.name)
                            .returnType(Void.TYPE)
                            .addInvoke {
                                declaredClass(pickerCls.name)
                                name("<init>")
                            }
                    )
                )
            }?.firstOrNull()

            if (igLauncherMethod != null) {
                XposedBridge.log("${Resolver.TAG}: IG icon picker launcher -> ${igLauncherMethod!!.declaringClass.name}.${igLauncherMethod!!.name}")
            } else {
                XposedBridge.log("${Resolver.TAG}: IG icon picker launcher not found")
            }

            // Listen for the "Open icon picker" signal from GroupStickerFix SettingsActivity
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        if (act.javaClass.name != IG_MAIN_ACTIVITY) return
                        val requestedAt = HookPrefs.long(PREF_OPEN_IG_PICKER_AT, 0L)
                        if (requestedAt <= 0L || requestedAt <= lastHandledIgPickerAt) return
                        if (System.currentTimeMillis() - requestedAt > 60_000L) return
                        lastHandledIgPickerAt = requestedAt

                        val launcher = igLauncherMethod ?: run {
                            Toast.makeText(act, "GroupStickerFix: icon picker launcher not found", Toast.LENGTH_SHORT).show()
                            return
                        }
                        Handler(Looper.getMainLooper()).postDelayed({
                            if (act.isFinishing || act.isDestroyed) return@postDelayed
                            try {
                                val session = findUserSession(act)
                                if (session == null) {
                                    XposedBridge.log("${Resolver.TAG}: could not resolve UserSession from ${act.javaClass.name}")
                                    Toast.makeText(act, "GroupStickerFix: UserSession not ready", Toast.LENGTH_SHORT).show()
                                    return@postDelayed
                                }
                                val target = if (Modifier.isStatic(launcher.modifiers)) {
                                    null
                                } else {
                                    val singleton = launcher.declaringClass.declaredFields.firstOrNull {
                                        Modifier.isStatic(it.modifiers) && it.type == launcher.declaringClass
                                    }?.apply { isAccessible = true }?.get(null)
                                    singleton ?: launcher.declaringClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                                }
                                launcher.isAccessible = true
                                launcher.invoke(target, act, session, "settings")
                                XposedBridge.log("${Resolver.TAG}: opened AuraAppIconPickerFragment")
                            } catch (t: Throwable) {
                                XposedBridge.log("${Resolver.TAG}: open AuraAppIconPickerFragment failed: $t")
                                Toast.makeText(act, "GroupStickerFix: ${t.message}", Toast.LENGTH_SHORT).show()
                            }
                        }, 450L)
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instagram unlock app icons failed: $t")
            PatchMonitor.reportFailure("Instagram: unlock app icons", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
        }
    }

    private fun findUserSession(activity: Activity): Any? {
        var cls: Class<*>? = activity.javaClass
        while (cls != null && cls != Any::class.java) {
            for (f in cls.declaredFields) {
                if (f.type.name == IG_USER_SESSION) {
                    return runCatching {
                        f.isAccessible = true
                        f.get(activity)
                    }.getOrNull()
                }
            }
            for (m in cls.declaredMethods) {
                if (m.parameterCount == 0 && m.returnType.name == IG_USER_SESSION) {
                    return runCatching {
                        m.isAccessible = true
                        m.invoke(activity)
                    }.getOrNull()
                }
            }
            cls = cls.superclass
        }
        return null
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
