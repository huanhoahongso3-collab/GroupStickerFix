package dhp.tpl.groupstickerfix

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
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

    private const val CUSTOM_APP_ICON = "CUSTOM_APP_ICON"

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

            if (methods.isNullOrEmpty()) {
                PatchMonitor.reportFailure("Facebook: unlock app icons", Prefs.FACEBOOK_UNLOCK_APP_ICONS)
                return
            }

            var hooked = 0
            for (m in methods) {
                hookReturnTrueForIcon(m, Prefs.FACEBOOK_UNLOCK_APP_ICONS, matchArg = m.parameterCount == 1 && m.parameterTypes[0] == String::class.java)
                hooked++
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
            val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, "ig_app_icons") { bridge ->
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
                        val isStaticBool = Modifier.isStatic(invoke.modifiers) &&
                            invoke.returnTypeName == "boolean" &&
                            invoke.paramCount == 1 &&
                            invoke.paramTypeNames.firstOrNull() == "com.instagram.common.session.UserSession"
                        if (isStaticBool) {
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
                hookReturnTrueForIcon(m, Prefs.INSTAGRAM_UNLOCK_APP_ICONS, matchArg = false)
                hooked++
            }
            XposedBridge.log("${Resolver.TAG}: Instagram unlock app icons hooked $hooked method(s)")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instagram unlock app icons failed: $t")
            PatchMonitor.reportFailure("Instagram: unlock app icons", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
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
