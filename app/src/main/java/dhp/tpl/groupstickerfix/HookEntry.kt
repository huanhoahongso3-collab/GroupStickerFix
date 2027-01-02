package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Process
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import kotlin.system.exitProcess

class HookEntry : IXposedHookZygoteInit, IXposedHookLoadPackage {
    companion object {
        const val ACTION_FORCE_STOP = "dhp.tpl.groupstickerfix.ACTION_FORCE_STOP"
    }

    private var modulePath = ""
    private val procStartMs = System.currentTimeMillis()
    @Volatile
    private var receiverRegistered = false

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        modulePath = startupParam.modulePath
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.processName != lpparam.packageName) return
        HookPrefs.initForTarget(lpparam.appInfo?.dataDir)
        registerForceStopReceiver(lpparam.packageName)
        try {
            when (lpparam.packageName) {
                AppIconsUnlock.PKG_FACEBOOK -> {
                    PatchMonitor.init()
                    AppIconsUnlock.installFacebook(lpparam, modulePath)
                }
                MessengerHook.TARGET -> {
                    PatchMonitor.init()
                    MessengerHook.install(lpparam, modulePath)
                    MessengerMedia.install(lpparam, modulePath)
                    MessengerNativePicker.install(lpparam, modulePath)
                    MessengerInstants.install(lpparam, modulePath)
                    MessengerNotes.install(lpparam, modulePath)
                    AppIconsUnlock.installMessenger(lpparam, modulePath)
                    MessengerAntiRecall.install(lpparam, modulePath)
                }
                InstagramInstants.TARGET -> {
                    PatchMonitor.init()
                    InstagramInstants.install(lpparam, modulePath)
                    AppIconsUnlock.installInstagram(lpparam, modulePath)
                }
                ZaloHook.TARGET -> {
                    PatchMonitor.init()
                    ZaloHook.install(lpparam, modulePath)
                    ZaloNativePicker.install(lpparam, modulePath)
                    ZaloOriginalQuality.install(lpparam, modulePath)
                    ZaloCustomReaction.install(lpparam, modulePath)
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: install failed for ${lpparam.packageName}: $t")
            PatchMonitor.reportFailure("Module Init (${lpparam.packageName})")
        }
    }

    private fun registerForceStopReceiver(pkg: String) {
        if (receiverRegistered) return
        receiverRegistered = true
        try {
            XposedHelpers.findAndHookMethod(
                Instrumentation::class.java,
                "callApplicationOnCreate",
                Application::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.args.getOrNull(0) as? Application ?: return
                        if (app.packageName != pkg) return
                        HookPrefs.attachContext(app)
                        AppUpdater.scheduleHookedAppAutoCheck(app, modulePath)
                        if (pkg == MessengerHook.TARGET) {
                            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                                MessengerAntiRecall.reportSeedStatusAsync(app)
                                InstantsVault.pruneExpiredAsync(app, force = true)
                                MessengerAntiRecall.pruneExpiredMediaAsync(app, force = true)
                            }, 5_000L)
                        } else if (pkg == InstagramInstants.TARGET) {
                            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                                InstantsVault.pruneExpiredAsync(app, force = true)
                            }, 5_000L)
                        }
                        try {
                            val receiver = object : BroadcastReceiver() {
                                override fun onReceive(context: Context?, intent: Intent?) {
                                    if (intent?.action == Prefs.ACTION_QUERY_SEEDS) {
                                        if (pkg == MessengerHook.TARGET) {
                                            MessengerAntiRecall.reportSeedStatusAsync(app)
                                        }
                                        return
                                    }
                                    if (intent?.action == Prefs.ACTION_SYNC_PREFS) {
                                        HookPrefs.applySyncedBundle(intent.extras)
                                        if (pkg == MessengerHook.TARGET) {
                                            InstantsVault.pruneExpiredAsync(app, force = true)
                                            MessengerAntiRecall.pruneExpiredMediaAsync(app, force = true)
                                        } else if (pkg == InstagramInstants.TARGET) {
                                            InstantsVault.pruneExpiredAsync(app, force = true)
                                        }
                                        if (HookPrefs.long("kill_at_$pkg", 0L) > procStartMs) {
                                            XposedBridge.log("${Resolver.TAG}: force-stopping $pkg via synced kill signal")
                                            Process.killProcess(Process.myPid())
                                            exitProcess(0)
                                        }
                                        return
                                    }
                                    XposedBridge.log("${Resolver.TAG}: force-stopping $pkg via hook broadcast")
                                    Process.killProcess(Process.myPid())
                                    exitProcess(0)
                                }
                            }
                            val filter = IntentFilter(ACTION_FORCE_STOP).apply {
                                addAction(Prefs.ACTION_SYNC_PREFS)
                                addAction(Prefs.ACTION_QUERY_SEEDS)
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                            } else {
                                @Suppress("UnspecifiedRegisterReceiverFlag")
                                app.registerReceiver(receiver, filter)
                            }
                        } catch (t: Throwable) {
                            XposedBridge.log("${Resolver.TAG}: registerForceStopReceiver failed: $t")
                        }
                    }
                },
            )
        } catch (_: Throwable) {}
        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity
                        HookPrefs.maybeRefreshFromProviderAsync(act)
                        if (pkg == MessengerHook.TARGET && !MessengerAntiRecall.hasReportedSeeds()) {
                            MessengerAntiRecall.reportSeedStatusAsync(act)
                        }
                        if (HookPrefs.long("kill_at_$pkg", 0L) > procStartMs) {
                            XposedBridge.log("${Resolver.TAG}: force-stopping $pkg via HookPrefs kill signal")
                            Process.killProcess(Process.myPid())
                            exitProcess(0)
                        }
                    }
                },
            )
        } catch (_: Throwable) {}
    }
}
