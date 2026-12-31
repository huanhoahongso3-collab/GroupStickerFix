package com.msghost.core

import de.robv.android.xposed.XposedBridge
import dhp.tpl.groupstickerfix.Resolver

/**
 * Minimal JNI bridge matching the exported symbols in librecall.so.
 */
object NativeEngine {
    const val EV_UNSENT_BLOCKED = 1
    const val EV_ATT_BLOCKED = 2
    const val EV_DEBUG = 3
    const val EV_HOOKED = 4

    @Volatile
    var ready: Boolean = false
        private set

    @JvmStatic
    private external fun nativeInit(enabled: Boolean, debug: Boolean): Int

    @JvmStatic
    private external fun nativeScanLoaded(): Int

    @JvmStatic
    private external fun nativeSetEnabled(enabled: Boolean)

    @JvmStatic
    private external fun nativeSetDebug(debug: Boolean)

    @JvmStatic
    private external fun nativeGetStatus(): String

    fun init(enabled: Boolean, debug: Boolean = false): Boolean {
        return try {
            val rc = nativeInit(enabled, debug)
            ready = rc >= 0
            XposedBridge.log("${Resolver.TAG}: [recall] nativeInit rc=$rc status=${status()}")
            ready
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: [recall] nativeInit failed: $t")
            false
        }
    }

    fun scanNow(): Int = if (!ready) 0 else try {
        nativeScanLoaded()
    } catch (_: Throwable) {
        0
    }

    fun setEnabled(enabled: Boolean) {
        if (!ready) return
        try {
            nativeSetEnabled(enabled)
        } catch (_: Throwable) {
        }
    }

    fun status(): String = if (!ready) "not ready" else try {
        nativeGetStatus()
    } catch (t: Throwable) {
        "err: $t"
    }

    @JvmStatic
    fun onNativeEvent(kind: Int, arg1: String, arg2: String) {
        when (kind) {
            EV_UNSENT_BLOCKED -> XposedBridge.log("${Resolver.TAG}: [recall] blocked unsend: $arg1 ($arg2)")
            EV_ATT_BLOCKED -> XposedBridge.log("${Resolver.TAG}: [recall] blocked attachment unsend: $arg1 ($arg2)")
            EV_HOOKED -> XposedBridge.log("${Resolver.TAG}: [recall] native hooked: $arg1 ($arg2)")
            EV_DEBUG -> XposedBridge.log("${Resolver.TAG}: [recall-native] $arg1 $arg2")
            else -> XposedBridge.log("${Resolver.TAG}: [recall] event kind=$kind $arg1 $arg2")
        }
    }
}
