package dhp.tpl.groupstickerfix

import android.app.Application
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.widget.TextView
import com.msghost.core.NativeEngine
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File
import java.lang.reflect.Modifier
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Prevents Messenger from deleting unsent/recalled messages locally by loading libshadowhook.so +
 * librecall.so and rewriting deleted message placeholder text.
 */
object MessengerRecall {
    private const val TAG = Resolver.TAG
    private val NATIVE_TRIGGER_LIB = Regex("startup|msys|mailbox|core|sqlite|chat|orca", RegexOption.IGNORE_CASE)
    private val PLACEHOLDER_REGEX = Regex(
        "^([^\\r\\n]{1,64}?)\\s+((?:has\\s+|have\\s+)?(?:deleted|unsent|removed)\\s+(?:a|an)\\s+(message|photo|video|voice message|attachment)(\\.?))$",
        RegexOption.IGNORE_CASE,
    )

    @Volatile
    private var libsLoaded = false

    @Volatile
    private var soHooked = false

    @Volatile
    private var placeholderHooked = false

    fun install(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        hookSoLoader()
        hookApplicationCreate(lp, modulePath)
        hookPlaceholders(lp.classLoader)
    }

    private fun hookApplicationCreate(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        try {
            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.thisObject as? Application ?: return
                        if (app.packageName != lp.packageName) return
                        initNative(app, modulePath)
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [recall] Application.onCreate hook failed: $t")
        }
    }

    @Synchronized
    private fun initNative(app: Application, modulePath: String) {
        val enabled = HookPrefs.enabled(Prefs.MESSENGER_RECALL)
        if (!libsLoaded) {
            try {
                val abi = Build.SUPPORTED_ABIS.firstOrNull {
                    it == "arm64-v8a" || it == "armeabi-v7a"
                } ?: "arm64-v8a"
                val outDir = File(app.codeCacheDir, "recall_libs/$abi").apply { mkdirs() }
                val shadowLib = extractLib(modulePath, abi, "libshadowhook.so", outDir)
                val recallLib = extractLib(modulePath, abi, "librecall.so", outDir)
                if (shadowLib == null || recallLib == null) {
                    XposedBridge.log("$TAG: [recall] native libs missing in module APK for abi=$abi")
                    return
                }
                System.load(shadowLib.absolutePath)
                System.load(recallLib.absolutePath)
                libsLoaded = true
                XposedBridge.log("$TAG: [recall] loaded native libs for $abi")
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: [recall] failed loading native libs: $t")
                return
            }
        }
        if (!NativeEngine.ready) {
            NativeEngine.init(enabled, debug = false)
            NativeEngine.scanNow()
        } else {
            NativeEngine.setEnabled(enabled)
        }
    }

    private fun extractLib(modulePath: String, abi: String, name: String, outDir: File): File? {
        val entryName = "lib/$abi/$name"
        val outFile = File(outDir, name)
        return try {
            ZipFile(modulePath).use { zip ->
                val entry = zip.getEntry(entryName) ?: return null
                if (!outFile.exists() || outFile.length() != entry.size) {
                    zip.getInputStream(entry).use { input ->
                        outFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                    outFile.setReadable(true, false)
                    outFile.setExecutable(true, false)
                }
                outFile
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [recall] extractLib $entryName failed: $t")
            null
        }
    }

    private fun hookSoLoader() {
        if (soHooked) return
        soHooked = true
        try {
            XposedHelpers.findAndHookMethod(
                Runtime::class.java,
                "loadLibrary0",
                Class::class.java,
                String::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val libName = param.args.getOrNull(1) as? String ?: return
                        if (!NativeEngine.ready) return
                        if (NATIVE_TRIGGER_LIB.containsMatchIn(libName)) {
                            NativeEngine.setEnabled(HookPrefs.enabled(Prefs.MESSENGER_RECALL))
                            NativeEngine.scanNow()
                        }
                    }
                },
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [recall] Runtime.loadLibrary0 hook failed: $t")
        }
    }

    private fun hookPlaceholders(cl: ClassLoader) {
        if (placeholderHooked) return
        placeholderHooked = true

        val resultHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.throwable != null || !HookPrefs.enabled(Prefs.MESSENGER_RECALL)) return
                val cs = param.result as? CharSequence ?: return
                val rewritten = rewritePlaceholder(cs) ?: return
                param.result = rewritten
            }
        }

        val argHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!HookPrefs.enabled(Prefs.MESSENGER_RECALL)) return
                val cs = param.args.getOrNull(0) as? CharSequence ?: return
                val rewritten = rewritePlaceholder(cs) ?: return
                param.args[0] = rewritten
            }
        }

        val rsClasses = listOf(
            "com.facebook.msys.mci.JQLResultSet",
            "com.facebook.msys.mci.CQLResultSetImpl",
            "com.facebook.msys.mci.CQLResultSet",
        )
        var hooked = 0
        for (name in rsClasses) {
            val cls = XposedHelpers.findClassIfExists(name, cl) ?: continue
            try {
                for (m in cls.declaredMethods) {
                    if (m.name != "getString") continue
                    if (Modifier.isAbstract(m.modifiers) || Modifier.isNative(m.modifiers) || m.isBridge) continue
                    if (!CharSequence::class.java.isAssignableFrom(m.returnType)) continue
                    XposedBridge.hookMethod(m, resultHook)
                    hooked++
                }
            } catch (_: Throwable) {
            }
        }

        try {
            XposedHelpers.findAndHookMethod(
                TextView::class.java,
                "setText",
                CharSequence::class.java,
                argHook,
            )
        } catch (_: Throwable) {
        }

        XposedBridge.log("$TAG: [recall] placeholder hooks installed ($hooked MSYS getString method(s))")
    }

    internal fun rewritePlaceholder(input: CharSequence): CharSequence? {
        val len = input.length
        if (len < 15 || len > 120) return null
        val s = input.toString()
        val lower = s.lowercase(Locale.US)
        if (!lower.contains("deleted") && !lower.contains("unsent") && !lower.contains("removed")) {
            return null
        }
        val match = PLACEHOLDER_REGEX.matchEntire(s) ?: return null
        val phraseGroup = match.groups[2] ?: return null
        val noun = (match.groups[3]?.value ?: "message").lowercase(Locale.US)
        val dot = match.groups[4]?.value ?: ""
        val replacement = "deleted the $noun above$dot"
        val start = phraseGroup.range.first
        val end = phraseGroup.range.last + 1
        return if (input is Spanned) {
            SpannableStringBuilder(input).replace(start, end, replacement)
        } else {
            s.replaceRange(start, end, replacement)
        }
    }
}
