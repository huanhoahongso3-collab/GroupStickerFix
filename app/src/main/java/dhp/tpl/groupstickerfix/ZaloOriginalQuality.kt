/*
 * Ported from ElectroHeavenVN/ZaloXposed (DefaultOriginalQualityHook.java)
 * https://github.com/ElectroHeavenVN/ZaloXposed
 *
 * Original work Copyright (C) ElectroHeavenVN
 * Licensed under the GNU Affero General Public License v3.0 (AGPL-3.0).
 * See: https://github.com/ElectroHeavenVN/ZaloXposed/blob/main/LICENSE
 *
 * Adapted for GroupStickerFix (DexKit Resolver + HookPrefs + ZaloNativePicker integration).
 */
package dhp.tpl.groupstickerfix

import android.os.Bundle
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * Zalo: send photos in original quality (ported from ElectroHeavenVN/ZaloXposed).
 *
 * Hooks Zalo's media quality selector (`LAST_SELECTION_MEDIA_QUALITY_`), ShareView bundles,
 * camera input params (`CameraInputParams` / `ZaloCameraView`), camera send, and pasted/dropped
 * image send so photos are sent in Original/HD quality. Also integrates with [ZaloNativePicker]
 * when [Prefs.ZALO_PICKER_ORIGINAL] is enabled.
 */
object ZaloOriginalQuality {
    private const val TAG = Resolver.TAG
    private const val SHARE_VIEW = "com.zing.zalo.ui.zviews.share.ShareView"
    private const val CAMERA_PARAMS = "com.zing.zalo.camera.common.models.CameraInputParams"
    private const val CAMERA_VIEW = "com.zing.zalo.camera.ZaloCameraView"
    private const val QUICK_PICKER_VIEW = "com.zing.zalo.ui.picker.QuickPickerView"
    private const val MEDIA_PICKER_VIEW = "com.zing.zalo.ui.picker.mediapicker.MediaPickerView"

    @Volatile
    private var cameraInputQualityField: Field? = null

    private fun shouldForceOriginal(): Boolean =
        HookPrefs.enabled(Prefs.ZALO_ORIGINAL_QUALITY) ||
            (ZaloNativePicker.pickerSendActive() && HookPrefs.enabled(Prefs.ZALO_PICKER_ORIGINAL))

    fun install(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        try {
            val currentQualityOk = hookCurrentQuality(lp, modulePath)
            val quickPickerOk = hookQuickPickerQuality(lp, modulePath)
            val shareViewOk = hookShareView(lp, modulePath)
            val sendCamOk = hookSendImageFromCamera(lp, modulePath)
            val camParamsOk = hookCameraInputParams(lp, modulePath)
            val sendPastedOk = hookSendPastedImage(lp, modulePath)
            val hookedCount = listOf(
                currentQualityOk,
                quickPickerOk,
                shareViewOk,
                sendCamOk,
                camParamsOk,
                sendPastedOk,
            ).count { it }
            XposedBridge.log("$TAG: [zalo] original quality hooks installed ($hookedCount/6)")
            if (hookedCount == 0 || !currentQualityOk) {
                PatchMonitor.reportFailure("Zalo Original Quality", Prefs.ZALO_ORIGINAL_QUALITY)
                if (!HookPrefs.enabled(Prefs.ZALO_ORIGINAL_QUALITY)) {
                    PatchMonitor.reportFailure("Zalo Picker Original Quality", Prefs.ZALO_PICKER_ORIGINAL)
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [zalo] original quality install failed: $t")
            PatchMonitor.reportFailure("Zalo Original Quality", Prefs.ZALO_ORIGINAL_QUALITY)
            if (!HookPrefs.enabled(Prefs.ZALO_ORIGINAL_QUALITY)) {
                PatchMonitor.reportFailure("Zalo Picker Original Quality", Prefs.ZALO_PICKER_ORIGINAL)
            }
        }
    }

    private fun hookQuickPickerQuality(lp: XC_LoadPackage.LoadPackageParam, modulePath: String): Boolean {
        val getQuickPickerQuality = Resolver.resolve(lp, modulePath, 1, "zalo-orig-quickpicker") { bridge ->
            bridge.findMethod {
                matcher {
                    declaredClass(QUICK_PICKER_VIEW)
                    modifiers = Modifier.PUBLIC or Modifier.FINAL
                    returnType = "int"
                    paramCount = 0
                }
            }.filter { md ->
                md.invokes.any { inv ->
                    inv.declaredClassName == MEDIA_PICKER_VIEW &&
                        inv.returnTypeName == "int" &&
                        inv.paramTypeNames.isEmpty()
                }
            }.take(1).ifEmpty { null }
        }?.singleOrNull() ?: return false

        XposedBridge.hookMethod(getQuickPickerQuality, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (shouldForceOriginal()) {
                    param.result = 2
                }
            }
        })
        XposedBridge.log("$TAG: [zalo] hooked QuickPickerView quality (${getQuickPickerQuality.name})")
        return true
    }

    private fun hookCurrentQuality(lp: XC_LoadPackage.LoadPackageParam, modulePath: String): Boolean {
        val getCurrentQuality = Resolver.resolve(lp, modulePath, 1, "zalo-orig-quality") { bridge ->
            val inner = bridge.findMethod {
                matcher {
                    modifiers = Modifier.PUBLIC or Modifier.STATIC
                    returnType = "int"
                    paramCount = 0
                    usingStrings(listOf("LAST_SELECTION_MEDIA_QUALITY_"), StringMatchType.Equals)
                }
            }.map { it.descriptor }.toSet()
            if (inner.isEmpty()) return@resolve null
            bridge.findMethod {
                matcher {
                    modifiers = Modifier.PUBLIC or Modifier.STATIC
                    returnType = "int"
                    paramCount = 0
                    usingNumbers(1, 2, 3, 4, 5)
                }
            }.filter { md -> md.invokes.any { it.descriptor in inner } }.take(1).ifEmpty { null }
        }?.singleOrNull() ?: return false

        XposedBridge.hookMethod(getCurrentQuality, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (shouldForceOriginal()) {
                    param.result = 2
                }
            }
        })
        return true
    }

    private fun hookShareView(lp: XC_LoadPackage.LoadPackageParam, modulePath: String): Boolean {
        var hooked = false
        val openView = Resolver.resolve(lp, modulePath, 1, "zalo-orig-openview") { bridge ->
            bridge.findMethod {
                matcher {
                    modifiers = Modifier.PUBLIC
                    returnType = "void"
                    paramTypes(
                        "java.lang.Class",
                        "android.os.Bundle",
                        "int",
                        "java.lang.String",
                        "int",
                        "boolean",
                    )
                    usingStrings(
                        listOf("Cannot show ZaloView, return. mParentZaloView.mInnerView is null"),
                        StringMatchType.Equals,
                    )
                    usingNumbers(16908290)
                }
            }.take(1).ifEmpty { null }
        }?.singleOrNull()

        if (openView != null) {
            XposedBridge.hookMethod(openView, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!HookPrefs.enabled(Prefs.ZALO_ORIGINAL_QUALITY)) return
                    val cl = param.args[0] as? Class<*> ?: return
                    if (cl.name == SHARE_VIEW) {
                        (param.args[1] as? Bundle)?.apply {
                            putBoolean("bol_extra_photo_original", true)
                            putBoolean("bol_extra_photo_hd", true)
                        }
                    }
                }
            })
            hooked = true
        }

        val shareBundles = Resolver.resolve(lp, modulePath, Resolver.ANY, "zalo-orig-share") { bridge ->
            bridge.findMethod {
                matcher {
                    declaredClass(SHARE_VIEW)
                    modifiers = Modifier.PUBLIC or Modifier.FINAL
                    returnType = "void"
                    paramTypes("android.os.Bundle")
                    usingStrings(listOf("bol_extra_photo_hd", "bol_extra_photo_original"), StringMatchType.Equals)
                }
            }.ifEmpty { null }
        }.orEmpty()

        val shareHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!HookPrefs.enabled(Prefs.ZALO_ORIGINAL_QUALITY)) return
                (param.args[0] as? Bundle)?.apply {
                    putBoolean("bol_extra_photo_original", true)
                    putBoolean("bol_extra_photo_hd", true)
                }
            }
        }
        shareBundles.forEach {
            XposedBridge.hookMethod(it, shareHook)
            hooked = true
        }
        return hooked
    }

    private fun hookSendImageFromCamera(lp: XC_LoadPackage.LoadPackageParam, modulePath: String): Boolean {
        val sendImageFromCamera = Resolver.resolve(lp, modulePath, 1, "zalo-orig-sendcam") { bridge ->
            bridge.findMethod {
                matcher {
                    modifiers = Modifier.PUBLIC or Modifier.STATIC
                    returnType = "void"
                    paramCount = 9
                    usingStrings(listOf(""), StringMatchType.Equals)
                    usingNumbers(-1, 0, 1, 3, 4)
                    declaredClass {
                        usingStrings(
                            listOf(
                                "source", "keyword", "https?://", "contentId",
                                "width", "height", "chat_forward", "fileSize",
                                "fileExt", "invalid original rich content. Must be ChatRichContentPhoto",
                            ),
                            StringMatchType.Equals,
                        )
                    }
                }
            }.filter { md ->
                val p = md.paramTypeNames
                p.size == 9 &&
                    p[0] == "java.lang.String" && p[1] == "java.lang.String" &&
                    p[2] == "boolean" && p[3] == "boolean" &&
                    p[4] == "java.lang.String" && p[5] == "java.lang.String" &&
                    p[6] == "int" && p[7] == "long"
            }.take(1).ifEmpty { null }
        }?.singleOrNull() ?: return false

        XposedBridge.hookMethod(sendImageFromCamera, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!shouldForceOriginal()) return
                if (param.args[5] == "chat_send") {
                    param.args[2] = true
                    param.args[3] = true
                }
            }
        })
        return true
    }

    private fun hookCameraInputParams(lp: XC_LoadPackage.LoadPackageParam, modulePath: String): Boolean {
        val methods = Resolver.resolve(lp, modulePath, 2, "zalo-orig-camview") { bridge ->
            val factory = bridge.findMethod {
                matcher {
                    declaredClass(CAMERA_PARAMS)
                    modifiers = Modifier.PUBLIC or Modifier.STATIC
                    returnType = CAMERA_PARAMS
                    paramTypes("java.lang.String")
                    usingNumbers(7, 3)
                }
            }.firstOrNull() ?: return@resolve null
            val load = bridge.findMethod {
                matcher {
                    declaredClass(CAMERA_VIEW)
                    modifiers = Modifier.PUBLIC or Modifier.FINAL
                    returnType = "void"
                    paramTypes(CAMERA_PARAMS)
                    usingNumbers(0, 1, 2, 3, 4, 5)
                }
            }.firstOrNull() ?: return@resolve null
            listOf(factory, load)
        } ?: return false

        val (factory, load) = methods
        try {
            val sample = factory.invoke(null, "12345678")
            if (sample != null) {
                for (f in sample.javaClass.declaredFields) {
                    if (f.type != Int::class.javaPrimitiveType || Modifier.isStatic(f.modifiers)) continue
                    f.isAccessible = true
                    if (f.getInt(sample) == 3) {
                        cameraInputQualityField = f
                        break
                    }
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [zalo] CameraInputParams field probe failed: $t")
        }

        val qualityField = cameraInputQualityField ?: return false
        XposedBridge.hookMethod(load, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!HookPrefs.enabled(Prefs.ZALO_ORIGINAL_QUALITY)) return
                val inputParams = param.args[0] ?: return
                try {
                    qualityField.setInt(inputParams, 5)
                } catch (_: Throwable) {}
            }
        })
        return true
    }

    private fun hookSendPastedImage(lp: XC_LoadPackage.LoadPackageParam, modulePath: String): Boolean {
        val sendImg = Resolver.resolve(lp, modulePath, 1, "zalo-orig-sendimg") { bridge ->
            bridge.findMethod {
                matcher {
                    modifiers = Modifier.PUBLIC
                    returnType = "void"
                    paramCount = 10
                    addInvoke {
                        declaredClass("android.text.TextUtils")
                        name("isEmpty")
                    }
                }
            }.filter { md ->
                val p = md.paramTypeNames
                p.size == 10 &&
                    p[0] == "java.lang.String" && p[1] == "java.lang.String" &&
                    p[2] == "boolean" && p[3] == "boolean" &&
                    p[4] == "java.lang.String" && p[7] == "int"
            }.take(1).ifEmpty { null }
        }?.singleOrNull() ?: return false

        XposedBridge.hookMethod(sendImg, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!shouldForceOriginal()) return
                if (param.args[7] == 50) {
                    param.args[2] = true
                    param.args[3] = true
                }
            }
        })
        return true
    }
}
