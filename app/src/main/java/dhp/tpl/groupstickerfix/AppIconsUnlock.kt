package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Unlocks hidden/subscription-gated custom app icons in Facebook, Messenger, and Instagram.
 *
 * Uses DexKit string/structural fingerprints rather than hardcoded obfuscated names so hooks
 * survive app updates.
 */
object AppIconsUnlock {
    const val PKG_FACEBOOK = "com.facebook.katana"
    const val PREF_IG_SELECTED_ICON = "ig_selected_app_icon"

    private const val IG_DEFAULT_ALIAS = "com.instagram.android.activity.MainTabActivity"

    private val IG_ICON_LABELS: LinkedHashMap<String, String> = linkedMapOf(
        "kpop" to "K-Pop",
        "floral" to "Floral",
        "flame" to "Fire",
        "slime" to "Slime",
        "neon" to "Neon",
        "metal" to "Metal",
        "haruko" to "Haruko",
        "felipe" to "Felipe",
        "humberto" to "Humberto",
        "zipeng" to "Zipeng",
        "uzo" to "Uzo",
        "ricky" to "Ricky",
        "throwback" to "Throwback",
    )

    val IG_ICON_CHOICES: List<Pair<String, String>> =
        listOf("Default" to IG_DEFAULT_ALIAS) +
            IG_ICON_LABELS.map { (suffix, label) -> label to "$IG_DEFAULT_ALIAS.$suffix" }

    private const val CUSTOM_APP_ICON = "CUSTOM_APP_ICON"
    private const val FB_LAUNCHER = "com.facebook.katana.LoginActivity"
    private const val MSGR_DEFAULT_LAUNCHER = "com.facebook.orca.auth.StartScreenActivity"
    private const val MSGR_ALIAS_PREFIX = "com.facebook.orca.LauncherAlias"
    private const val SUBS_BENEFIT_DATA_PROVIDER = "SUBSBenefitDataProvider"
    private const val CMP_MANAGER_PERSIST_KEY = "cmp_manager.persist_state"
    private const val IG_SUBSCRIPTION_ROLLBACK = "subscription_rollback"
    private const val IG_USER_SESSION = "com.instagram.common.session.UserSession"
    private const val IG_MAIN_ACTIVITY = "com.instagram.mainactivity.InstagramMainActivity"
    private const val IG_OVERLAY_TAG = "gsf_ig_icon_overlay"
    private const val IG_LOCAL_PREFS = "gsf_ig_app_icon"

    private val cmpManagerDepth = object : ThreadLocal<Int>() {
        override fun initialValue(): Int = 0
    }
    private val hookedPmClasses = ConcurrentHashMap.newKeySet<Class<*>>()

    @Volatile
    private var activeCmpGuardPrefKey: String? = null

    @Volatile
    private var activeCmpGuardMatcher: ((String) -> Boolean)? = null

    @Volatile
    private var lastAppliedIgIcon: String? = null

    @Volatile
    private var igDialogShownAt = 0L

    @Volatile
    private var openPickerPendingAt = 0L

    private val mainHandler = Handler(Looper.getMainLooper())

    fun installFacebook(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        if (!HookPrefs.enabled(Prefs.FACEBOOK_UNLOCK_APP_ICONS)) return
        try {
            val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, "fb_app_icons_v2") { bridge ->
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

                // 2) shouldShowChangeAppIconBookmark* (prefix match avoids Kotlin module-mangling drift)
                val bookmarkMethods = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .name("shouldShowChangeAppIconBookmark", StringMatchType.StartsWith)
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
            } else {
                PatchMonitor.reportFailure("Facebook App Icons (benefit checker)", Prefs.FACEBOOK_UNLOCK_APP_ICONS)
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
            } else {
                PatchMonitor.reportFailure("Facebook App Icons (picker listener)", Prefs.FACEBOOK_UNLOCK_APP_ICONS)
            }

            if (installSubsBenefitProviderHook(
                    lp,
                    modulePath,
                    "fb_app_icons_provider_v1",
                    Prefs.FACEBOOK_UNLOCK_APP_ICONS,
                    "Facebook App Icons (benefit provider)",
                )
            ) {
                hooked++
            }
            installComponentManagerIconGuard(
                lp,
                modulePath,
                "fb_cmp_guard_v1",
                Prefs.FACEBOOK_UNLOCK_APP_ICONS,
                "Facebook App Icons (update guard)",
            ) { name -> name == FB_LAUNCHER || name.startsWith("$FB_LAUNCHER.") }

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

            var hooked = 0
            if (methods.isNullOrEmpty()) {
                PatchMonitor.reportFailure("Messenger App Icons (icon manager)", Prefs.MESSENGER_UNLOCK_APP_ICONS)
            } else {
                for (m in methods) {
                    hookReturnTrueForIcon(m, Prefs.MESSENGER_UNLOCK_APP_ICONS, matchArg = false)
                    XposedBridge.log("${Resolver.TAG}: MSGR app icon hook -> ${m.declaringClass.name}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                    hooked++
                }
            }

            if (installSubsBenefitProviderHook(
                    lp,
                    modulePath,
                    "msgr_app_icons_provider_v1",
                    Prefs.MESSENGER_UNLOCK_APP_ICONS,
                    "Messenger App Icons (benefit provider)",
                )
            ) {
                hooked++
            }
            installComponentManagerIconGuard(
                lp,
                modulePath,
                "msgr_cmp_guard_v1",
                Prefs.MESSENGER_UNLOCK_APP_ICONS,
                "Messenger App Icons (update guard)",
            ) { name -> name == MSGR_DEFAULT_LAUNCHER || name.startsWith(MSGR_ALIAS_PREFIX) }

            XposedBridge.log("${Resolver.TAG}: Messenger unlock app icons hooked $hooked method(s)")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Messenger unlock app icons failed: $t")
            PatchMonitor.reportFailure("Messenger: unlock app icons", Prefs.MESSENGER_UNLOCK_APP_ICONS)
        }
    }

    fun installInstagram(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return

        // Hook 1: Master Benefit Checks (LX/05dX.A00(Enum, UserSession) and AuraAppIconPickerFragment checks)
        try {
            val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, "ig_app_icons_v3") { bridge ->
                val out = mutableListOf<org.luckypray.dexkit.result.MethodData>()

                // A) From "custom_app_icon" + "os_app_shortcut" anchor (LX/00Ox.A00)
                val routerMethods = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create().usingStrings("custom_app_icon", "os_app_shortcut")
                    )
                )
                for (rm in routerMethods) {
                    for (invoke in rm.invokes) {
                        if (invoke.returnTypeName == "boolean" &&
                            invoke.paramCount == 2 &&
                            invoke.paramTypeNames.getOrNull(1) == IG_USER_SESSION
                        ) {
                            out.add(invoke)
                        }
                    }
                }

                // B) From AuraAppIconPickerFragment.onViewCreated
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
                            invoke.paramTypeNames.firstOrNull() == IG_USER_SESSION
                        ) {
                            out.add(invoke)
                        }
                    }
                }

                out.distinctBy { it.descriptor }
            }

            if (!methods.isNullOrEmpty()) {
                var benefitHooked = 0
                for (m in methods) {
                    if (!Modifier.isStatic(m.modifiers)) continue
                    when (m.parameterCount) {
                        2 -> {
                            XposedBridge.hookMethod(
                                m,
                                object : XC_MethodHook() {
                                    override fun beforeHookedMethod(param: MethodHookParam) {
                                        if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return
                                        if (isCustomAppIconEnum(param.args.getOrNull(0))) {
                                            param.result = true
                                        }
                                    }
                                },
                            )
                            XposedBridge.log("${Resolver.TAG}: IG benefit hook (2-arg) -> ${m.declaringClass.name}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                            benefitHooked++
                        }
                        1 -> {
                            hookReturnTrueForIcon(m, Prefs.INSTAGRAM_UNLOCK_APP_ICONS, matchArg = false)
                            XposedBridge.log("${Resolver.TAG}: IG benefit hook (1-arg) -> ${m.declaringClass.name}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                            benefitHooked++
                        }
                    }
                }
                XposedBridge.log("${Resolver.TAG}: Instagram benefit checks hooked $benefitHooked method(s)")
                if (benefitHooked == 0) {
                    PatchMonitor.reportFailure("Instagram App Icons (benefit check)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
                }
            } else {
                XposedBridge.log("${Resolver.TAG}: Instagram benefit checks not found")
                PatchMonitor.reportFailure("Instagram App Icons (benefit check)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instagram benefit check hook failed: $t")
            PatchMonitor.reportFailure("Instagram App Icons (benefit check)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
        }

        // Hook 1b: SUBSBenefitDataProvider (String) -> boolean for CUSTOM_APP_ICON
        installSubsBenefitProviderHook(
            lp,
            modulePath,
            "ig_app_icons_provider_v1",
            Prefs.INSTAGRAM_UNLOCK_APP_ICONS,
            "Instagram App Icons (benefit provider)",
        )

        // Hook 1c: Block AuraAppIconSwitchManager rollback calls with entryPoint == "subscription_rollback"
        try {
            val rollbackMethods = Resolver.resolve(lp, modulePath, Resolver.ANY, "ig_app_icons_rollback_v1") { bridge ->
                val out = mutableListOf<org.luckypray.dexkit.result.MethodData>()
                val switchManagerClasses = bridge.findClass(
                    FindClass.create().matcher(
                        ClassMatcher.create().usingStrings("AuraAppIconSwitchManager")
                    )
                )
                for (cls in switchManagerClasses) {
                    val candidates = bridge.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create()
                                .declaredClass(cls.name)
                                .returnType(Void.TYPE)
                                .paramCount(5)
                        )
                    ).filter { md ->
                        md.paramTypeNames.getOrNull(0) == "android.content.Context" &&
                            md.paramTypeNames.getOrNull(2) == IG_USER_SESSION &&
                            md.paramTypeNames.getOrNull(3) == "java.lang.String" &&
                            md.paramTypeNames.getOrNull(4) == "boolean"
                    }
                    out.addAll(candidates)
                }
                out.distinctBy { it.descriptor }.ifEmpty { null }
            }

            if (!rollbackMethods.isNullOrEmpty()) {
                var rollbackHooked = 0
                for (m in rollbackMethods) {
                    XposedBridge.hookMethod(
                        m,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return
                                if (param.args.getOrNull(3) == IG_SUBSCRIPTION_ROLLBACK) {
                                    param.result = null
                                    XposedBridge.log("${Resolver.TAG}: skipped IG subscription_rollback via ${m.declaringClass.name}.${m.name}")
                                }
                            }
                        },
                    )
                    XposedBridge.log("${Resolver.TAG}: IG rollback guard hook -> ${m.declaringClass.name}.${m.name}")
                    rollbackHooked++
                }
                if (rollbackHooked == 0) {
                    PatchMonitor.reportFailure("Instagram App Icons (rollback guard)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
                }
            } else {
                XposedBridge.log("${Resolver.TAG}: Instagram rollback guard not found")
                PatchMonitor.reportFailure("Instagram App Icons (rollback guard)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instagram rollback guard hook failed: $t")
            PatchMonitor.reportFailure("Instagram App Icons (rollback guard)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
        }

        // Hook 2: Intercept Launcher "Change icon" Shortcut (LX/0ffZ.A00(Activity, UserSession, String))
        try {
            val launcherMethods = Resolver.resolve(lp, modulePath, Resolver.ANY, "ig_app_icons_launcher_v3") { bridge ->
                val out = mutableListOf<org.luckypray.dexkit.result.MethodData>()

                val routerMethods = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create().usingStrings("custom_app_icon", "os_app_shortcut")
                    )
                )
                for (rm in routerMethods) {
                    for (invoke in rm.invokes) {
                        if (invoke.returnTypeName == "void" &&
                            invoke.paramCount == 3 &&
                            invoke.paramTypeNames == listOf("android.app.Activity", IG_USER_SESSION, "java.lang.String")
                        ) {
                            out.add(invoke)
                        }
                    }
                }

                if (out.isEmpty()) {
                    val pickerCls = bridge.findClass(
                        FindClass.create().matcher(
                            ClassMatcher.create().usingStrings("AuraAppIconPickerFragment")
                        )
                    ).firstOrNull()
                    if (pickerCls != null) {
                        val fallback = bridge.findMethod(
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
                        out.addAll(fallback)
                    }
                }

                out.distinctBy { it.descriptor }
            }

            if (!launcherMethods.isNullOrEmpty()) {
                var launcherHooked = 0
                for (m in launcherMethods) {
                    XposedBridge.hookMethod(
                        m,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return
                                val act = param.args.getOrNull(0) as? Activity ?: return
                                openPickerPendingAt = 0L
                                param.result = null
                                mainHandler.post {
                                    if (!act.isFinishing && !act.isDestroyed) {
                                        showIgIconPickerDialog(act)
                                    }
                                }
                            }
                        },
                    )
                    XposedBridge.log("${Resolver.TAG}: IG shortcut launcher hook -> ${m.declaringClass.name}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                    launcherHooked++
                }
                XposedBridge.log("${Resolver.TAG}: Instagram launcher intercept hooked $launcherHooked method(s)")
                if (launcherHooked == 0) {
                    PatchMonitor.reportFailure("Instagram App Icons (launcher shortcut)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
                }
            } else {
                XposedBridge.log("${Resolver.TAG}: Instagram launcher intercept not found")
                PatchMonitor.reportFailure("Instagram App Icons (launcher shortcut)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instagram launcher intercept hook failed: $t")
            PatchMonitor.reportFailure("Instagram App Icons (launcher shortcut)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
        }

        // Belt-and-suspenders fallback on Activity lifecycle (never clears intent.data!) + saved icon re-apply
        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onCreate",
                Bundle::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return
                        val act = param.thisObject as? Activity ?: return
                        if (act.intent?.data?.host == "custom_app_icon") {
                            openPickerPendingAt = System.currentTimeMillis()
                        }
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onNewIntent",
                Intent::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return
                        val intent = param.args.getOrNull(0) as? Intent ?: return
                        if (intent.data?.host == "custom_app_icon") {
                            openPickerPendingAt = System.currentTimeMillis()
                        }
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return
                        if (act.javaClass.name != IG_MAIN_ACTIVITY) return

                        // Re-apply saved icon once per process if needed
                        val saved = act.getSharedPreferences(IG_LOCAL_PREFS, Context.MODE_PRIVATE)
                            .getString(PREF_IG_SELECTED_ICON, "") ?: ""
                        if (saved.isNotEmpty() && saved != lastAppliedIgIcon && getActiveIgIcon(act) != saved &&
                            getIgIconChoices(act).any { it.second == saved }
                        ) {
                            applyIgIcon(act, saved)
                        }

                        // Fallback if launcher method wasn't hooked
                        val pending = openPickerPendingAt
                        if (pending > 0L && System.currentTimeMillis() - pending < 8_000L) {
                            mainHandler.postDelayed({
                                if (act.isFinishing || act.isDestroyed) return@postDelayed
                                if (System.currentTimeMillis() - igDialogShownAt > 1_500L) {
                                    openPickerPendingAt = 0L
                                    showIgIconPickerDialog(act)
                                }
                            }, 500L)
                        }
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instagram fallback lifecycle hook failed: $t")
        }

        // Hook 3: Top-Right "App Icon" Overlay ONLY at Root of "Settings and activity" (SettingsScreenFragment / LX/0UXt)
        try {
            val settingsMethods = Resolver.resolve(lp, modulePath, Resolver.ANY, "ig_settings_root_v3") { bridge ->
                val out = mutableListOf<org.luckypray.dexkit.result.MethodData>()
                val settingsClasses = bridge.findClass(
                    FindClass.create().matcher(
                        ClassMatcher.create().usingStrings("screen_id", "new_settings_session")
                    )
                )
                for (cls in settingsClasses) {
                    val onCreateViews = bridge.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create()
                                .declaredClass(cls.name)
                                .name("onCreateView")
                                .paramTypes(
                                    LayoutInflater::class.java,
                                    ViewGroup::class.java,
                                    Bundle::class.java,
                                )
                                .returnType(View::class.java)
                        )
                    )
                    out.addAll(onCreateViews)
                }
                out.distinctBy { it.descriptor }
            }

            if (!settingsMethods.isNullOrEmpty()) {
                var overlayHooked = 0
                for (m in settingsMethods) {
                    XposedBridge.hookMethod(
                        m,
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                if (!HookPrefs.enabled(Prefs.INSTAGRAM_UNLOCK_APP_ICONS)) return
                                val frag = param.thisObject ?: return
                                val modName = runCatching {
                                    XposedHelpers.callMethod(frag, "getModuleName") as? String
                                }.getOrNull()
                                val screenIdName = runCatching {
                                    val args = XposedHelpers.callMethod(frag, "getArguments") as? Bundle
                                    @Suppress("DEPRECATION")
                                    (args?.getSerializable("screen_id") as? Enum<*>)?.name
                                }.getOrNull()
                                val isRoot = modName.equals("main_settings_screen", ignoreCase = true) ||
                                    screenIdName == "MAIN_SETTINGS_SCREEN"
                                if (!isRoot) return

                                val origView = param.result as? View ?: return
                                if (origView.findViewWithTag<View>(IG_OVERLAY_TAG) != null) return

                                val ctx = origView.context ?: return
                                val vi = Strings.isVietnamese(ctx)
                                val dark = M3Ui.isDark(ctx, "system")
                                val pal = M3Ui.palette(ctx, dark)
                                fun px(v: Int) = M3Ui.px(ctx, v)

                                val wrapper = FrameLayout(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    )
                                }
                                if (origView.parent != null) {
                                    (origView.parent as? ViewGroup)?.removeView(origView)
                                }
                                wrapper.addView(
                                    origView,
                                    FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    ),
                                )

                                val statusBarH = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
                                    .takeIf { it > 0 }?.let { ctx.resources.getDimensionPixelSize(it) } ?: px(24)

                                val btn = TextView(ctx).apply {
                                    tag = IG_OVERLAY_TAG
                                    text = Strings.appIconButton(vi)
                                    textSize = 12.5f
                                    setTypeface(typeface, Typeface.BOLD)
                                    setPadding(px(14), px(7), px(14), px(7))
                                    M3Ui.pillTextStyle(this, pal.primaryContainer, pal.onPrimaryContainer)
                                    elevation = px(10).toFloat()
                                    setOnClickListener { v ->
                                        val act = resolveActivity(frag, v) ?: return@setOnClickListener
                                        showIgIconPickerDialog(act)
                                    }
                                    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                                        override fun onViewAttachedToWindow(v: View) {
                                            @Suppress("DEPRECATION")
                                            val insetTop = v.rootWindowInsets?.systemWindowInsetTop ?: 0
                                            if (insetTop > 0) {
                                                val lp = v.layoutParams as? FrameLayout.LayoutParams ?: return
                                                val targetTop = insetTop + px(8)
                                                if (lp.topMargin != targetTop) {
                                                    lp.topMargin = targetTop
                                                    v.layoutParams = lp
                                                }
                                            }
                                        }

                                        override fun onViewDetachedFromWindow(v: View) {}
                                    })
                                }

                                val lp = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    Gravity.TOP or Gravity.END,
                                ).apply {
                                    topMargin = statusBarH + px(8)
                                    marginEnd = px(14)
                                }
                                wrapper.addView(btn, lp)
                                param.result = wrapper
                            }
                        },
                    )
                    XposedBridge.log("${Resolver.TAG}: IG Settings root overlay hook -> ${m.declaringClass.name}.${m.name}")
                    overlayHooked++
                }
                XposedBridge.log("${Resolver.TAG}: Instagram Settings root overlay hooked $overlayHooked method(s)")
                if (overlayHooked == 0) {
                    PatchMonitor.reportFailure("Instagram App Icons (Settings overlay)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
                }
            } else {
                XposedBridge.log("${Resolver.TAG}: Instagram Settings root overlay not found")
                PatchMonitor.reportFailure("Instagram App Icons (Settings overlay)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: Instagram Settings root overlay hook failed: $t")
            PatchMonitor.reportFailure("Instagram App Icons (Settings overlay)", Prefs.INSTAGRAM_UNLOCK_APP_ICONS)
        }

        // Hook 4: Guard AppComponentManager from resetting MainTabActivity aliases on app updates
        installComponentManagerIconGuard(
            lp,
            modulePath,
            "ig_cmp_guard_v1",
            Prefs.INSTAGRAM_UNLOCK_APP_ICONS,
            "Instagram App Icons (update guard)",
        ) { name -> name == IG_DEFAULT_ALIAS || name.startsWith("$IG_DEFAULT_ALIAS.") }
    }

    private fun installSubsBenefitProviderHook(
        lp: XC_LoadPackage.LoadPackageParam,
        modulePath: String,
        cacheName: String,
        prefKey: String,
        label: String,
    ): Boolean {
        return try {
            val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, cacheName) { bridge ->
                bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .paramTypes(String::class.java)
                            .returnType(Boolean::class.javaPrimitiveType!!)
                            .usingStrings(SUBS_BENEFIT_DATA_PROVIDER)
                    )
                ).distinctBy { it.descriptor }.ifEmpty { null }
            }
            if (methods.isNullOrEmpty()) {
                XposedBridge.log("${Resolver.TAG}: $label not found")
                PatchMonitor.reportFailure(label, prefKey)
                return false
            }
            for (m in methods) {
                hookReturnTrueForIcon(m, prefKey, matchArg = true)
                XposedBridge.log("${Resolver.TAG}: $label hook -> ${m.declaringClass.name}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
            }
            true
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: $label hook failed: $t")
            PatchMonitor.reportFailure(label, prefKey)
            false
        }
    }

    private fun ensurePackageManagerGuarded(pmClass: Class<*>) {
        if (!hookedPmClasses.add(pmClass)) return
        try {
            XposedHelpers.findAndHookMethod(
                pmClass,
                "setComponentEnabledSetting",
                ComponentName::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if ((cmpManagerDepth.get() ?: 0) <= 0) return
                        val prefKey = activeCmpGuardPrefKey ?: return
                        if (!HookPrefs.enabled(prefKey)) return
                        val matcher = activeCmpGuardMatcher ?: return
                        val cn = param.args.getOrNull(0) as? ComponentName ?: return
                        if (matcher(cn.className)) {
                            param.result = null
                            XposedBridge.log("${Resolver.TAG}: skipped AppComponentManager reset for ${cn.className}")
                        }
                    }
                },
            )
            XposedBridge.log("${Resolver.TAG}: AppComponentManager PM guard hooked on ${pmClass.name}")
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: AppComponentManager PM guard failed on ${pmClass.name}: $t")
        }
    }

    private fun installComponentManagerIconGuard(
        lp: XC_LoadPackage.LoadPackageParam,
        modulePath: String,
        cacheName: String,
        prefKey: String,
        label: String,
        isProtectedComponent: (String) -> Boolean,
    ) {
        activeCmpGuardPrefKey = prefKey
        activeCmpGuardMatcher = isProtectedComponent
        runCatching {
            Class.forName("android.app.ApplicationPackageManager", false, lp.classLoader)
        }.getOrNull()?.let(::ensurePackageManagerGuarded)
        try {
            val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, cacheName) { bridge ->
                bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create().usingStrings(CMP_MANAGER_PERSIST_KEY)
                    )
                ).distinctBy { it.descriptor }.ifEmpty { null }
            }
            if (methods.isNullOrEmpty()) {
                XposedBridge.log("${Resolver.TAG}: $label not found")
                PatchMonitor.reportFailure(label, prefKey)
                return
            }
            for (m in methods) {
                XposedBridge.hookMethod(
                    m,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            for (arg in param.args) {
                                if (arg is PackageManager) {
                                    ensurePackageManagerGuarded(arg.javaClass)
                                }
                            }
                            cmpManagerDepth.set((cmpManagerDepth.get() ?: 0) + 1)
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            val next = (cmpManagerDepth.get() ?: 0) - 1
                            cmpManagerDepth.set(if (next > 0) next else 0)
                        }
                    },
                )
                XposedBridge.log("${Resolver.TAG}: $label hook -> ${m.declaringClass.name}.${m.name}")
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: $label hook failed: $t")
            PatchMonitor.reportFailure(label, prefKey)
        }
    }

    private fun isCustomAppIconEnum(arg: Any?): Boolean {
        if (arg == null) return false
        if ((arg as? Enum<*>)?.name == CUSTOM_APP_ICON) return true
        if (arg.toString() == CUSTOM_APP_ICON) return true
        var cls: Class<*>? = arg.javaClass
        while (cls != null && cls != Any::class.java && cls != Enum::class.java) {
            for (f in cls.declaredFields) {
                if (f.type == String::class.java) {
                    val v = runCatching {
                        f.isAccessible = true
                        f.get(arg) as? String
                    }.getOrNull()
                    if (v == CUSTOM_APP_ICON) return true
                }
            }
            cls = cls.superclass
        }
        return false
    }

    private fun resolveActivity(frag: Any, view: View): Activity? {
        runCatching { XposedHelpers.callMethod(frag, "getActivity") as? Activity }.getOrNull()?.let { return it }
        var ctx: Context? = view.context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }

    private fun disabledComponentFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            PackageManager.MATCH_DISABLED_COMPONENTS
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_DISABLED_COMPONENTS
        }

    private fun formatAliasLabel(suffix: String): String =
        suffix.split('_', '-')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }

    private fun getIgIconChoices(act: Activity): List<Pair<String, String>> {
        val pm = act.packageManager
        val pkg = act.packageName
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
        val resolved = runCatching {
            pm.queryIntentActivities(launcherIntent, disabledComponentFlags())
        }.getOrNull().orEmpty()

        val prefix = "$IG_DEFAULT_ALIAS."
        var hasDefault = false
        val discoveredSuffixes = LinkedHashSet<String>()
        for (ri in resolved) {
            val name = ri.activityInfo?.name ?: continue
            if (name == IG_DEFAULT_ALIAS) {
                hasDefault = true
            } else if (name.startsWith(prefix)) {
                val suffix = name.removePrefix(prefix)
                if (suffix.isNotEmpty() && suffix != "bipSplashSmokeTest" && !suffix.startsWith("hushgram_")) {
                    discoveredSuffixes.add(suffix)
                }
            }
        }

        if (!hasDefault && discoveredSuffixes.isEmpty()) {
            return IG_ICON_CHOICES
        }

        val ordered = mutableListOf<Pair<String, String>>()
        ordered.add("Default" to IG_DEFAULT_ALIAS)
        for ((knownSuffix, label) in IG_ICON_LABELS) {
            if (discoveredSuffixes.remove(knownSuffix)) {
                ordered.add(label to "$IG_DEFAULT_ALIAS.$knownSuffix")
            }
        }
        for (extraSuffix in discoveredSuffixes.sorted()) {
            ordered.add(formatAliasLabel(extraSuffix) to "$IG_DEFAULT_ALIAS.$extraSuffix")
        }
        return ordered
    }

    private fun loadAliasIconDrawable(act: Activity, alias: String): Drawable? {
        val pm = act.packageManager
        return runCatching {
            val ai = pm.getActivityInfo(ComponentName(act.packageName, alias), disabledComponentFlags())
            ai.loadIcon(pm)
        }.getOrElse {
            runCatching { pm.getApplicationIcon(act.packageName) }.getOrNull()
        }
    }

    private fun getActiveIgIcon(act: Activity): String {
        val pm = act.packageManager
        val pkg = act.packageName
        val choices = getIgIconChoices(act)
        for (i in 1 until choices.size) {
            val alias = choices[i].second
            val state = runCatching {
                pm.getComponentEnabledSetting(ComponentName(pkg, alias))
            }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return alias
        }
        return choices[0].second
    }

    private fun applyIgIcon(act: Activity, desired: String) {
        try {
            val pm = act.packageManager
            val pkg = act.packageName
            val choices = getIgIconChoices(act)
            val targetComp = ComponentName(pkg, desired)
            if (pm.getComponentEnabledSetting(targetComp) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                pm.setComponentEnabledSetting(
                    targetComp,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            for ((_, alias) in choices) {
                if (alias != desired) {
                    val comp = ComponentName(pkg, alias)
                    if (pm.getComponentEnabledSetting(comp) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                        pm.setComponentEnabledSetting(
                            comp,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP,
                        )
                    }
                }
            }
            // Disable any other MainTabActivity.* launcher aliases to prevent duplicate home screen icons
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
            val resolved = runCatching { pm.queryIntentActivities(launcherIntent, 0) }.getOrNull().orEmpty()
            for (ri in resolved) {
                val name = ri.activityInfo?.name ?: continue
                if (name != desired && name.startsWith("$IG_DEFAULT_ALIAS.")) {
                    runCatching {
                        pm.setComponentEnabledSetting(
                            ComponentName(pkg, name),
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP,
                        )
                    }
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
        val now = System.currentTimeMillis()
        if (now - igDialogShownAt < 800L) return
        igDialogShownAt = now

        val vi = Strings.isVietnamese(act)
        val dark = M3Ui.isDark(act)
        val pal = M3Ui.palette(act, dark)
        fun px(v: Int) = M3Ui.px(act, v)

        val choices = getIgIconChoices(act)
        val selectedAlias = getActiveIgIcon(act)

        val dialog = Dialog(act)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainer, px(M3Ui.Shape.EXTRA_LARGE).toFloat(), pal.outlineVariant, px(1))
            elevation = px(12).toFloat()
            setPadding(px(18), px(20), px(18), px(14))
        }

        card.addView(TextView(act).apply {
            text = Strings.igAppIconTitle(vi)
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.onSurface)
            setPadding(px(6), 0, px(6), px(12))
        })

        val cornerRadiusPx = px(11).toFloat()
        val listCol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        for ((idx, pair) in choices.withIndex()) {
            val (label, alias) = pair
            val isSelected = alias == selectedAlias
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(56)
                setPadding(px(12), px(10), px(14), px(10))
                background = M3Ui.segmentedItemBg(
                    act,
                    idx,
                    choices.size,
                    if (isSelected) pal.primaryContainer else pal.surfaceContainerHigh,
                    pal.ripple,
                )
                M3Ui.applyExpressivePress(this)
                setOnClickListener {
                    dialog.dismiss()
                    applyIgIcon(act, alias)
                    Toast.makeText(
                        act,
                        Strings.appIconSet(vi, label),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }

            val iconView = ImageView(act).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
                    }
                }
                clipToOutline = true
                loadAliasIconDrawable(act, alias)?.let { setImageDrawable(it) }
                layoutParams = LinearLayout.LayoutParams(px(44), px(44)).apply { marginEnd = px(14) }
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
                if (idx < choices.lastIndex) bottomMargin = px(3)
            })
        }

        val maxH = (act.resources.displayMetrics.heightPixels * 0.56f).toInt()
        card.addView(M3Ui.maxHeightScrollView(act, maxH).apply {
            addView(listCol)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        val closeBtn = TextView(act).apply {
            text = Strings.close(vi)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            minimumHeight = px(44)
            setPadding(px(18), px(10), px(18), px(10))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant, pal.ripple)
            setOnClickListener { dialog.dismiss() }
        }
        card.addView(LinearLayout(act).apply {
            gravity = Gravity.END
            setPadding(0, px(12), 0, 0)
            addView(closeBtn)
        })

        dialog.setContentView(card)
        dialog.window?.setLayout(
            M3Ui.dialogWidthPx(act),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        dialog.show()
        M3Ui.animateDialogEntrance(card, act)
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
