package dhp.tpl.groupstickerfix

import android.os.Build
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData
import org.luckypray.dexkit.wrap.DexMethod
import java.io.File
import java.lang.reflect.Method

/**
 * Locates obfuscated methods with DexKit (structure/string fingerprints, never hardcoded names) so the
 * module keeps working across app versions. Results are cached per APK build in the app's data dir.
 */
object Resolver {
    const val TAG = "GroupStickerFix"
    const val ANY = -1
    private var loaded = false

    fun ensureLoaded(modulePath: String) {
        if (!loaded) {
            System.load("$modulePath!/lib/${Build.SUPPORTED_ABIS[0]}/libdexkit.so")
            loaded = true
        }
    }

    /** [find] returns exactly [count] methods (in a fixed order), or any non-empty list when [count] is [ANY]; null if the fingerprints don't match. */
    fun resolve(
        lp: XC_LoadPackage.LoadPackageParam,
        modulePath: String,
        count: Int,
        name: String = "",
        find: (DexKitBridge) -> List<MethodData>?,
    ): List<Method>? {
        val cl = lp.classLoader
        val apk = File(lp.appInfo.sourceDir)
        val key = "${apk.length()}-${apk.lastModified()}"
        val cache = File(lp.appInfo.dataDir, "groupstickerfix.${lp.packageName}${if (name.isEmpty()) "" else ".$name"}.cache")

        try {
            val lines = cache.takeIf { it.exists() }?.readLines()
            if (lines != null && lines[0] == key && (if (count == ANY) lines.size >= 2 else lines.size == count + 1)) {
                return lines.drop(1).map { DexMethod(it).getMethodInstance(cl) }
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: cache unusable: $t")
        }

        ensureLoaded(modulePath)
        DexKitBridge.create(apk.absolutePath).use { bridge ->
            val found = find(bridge) ?: return null
            if (found.isEmpty() || (count != ANY && found.size != count)) return null
            val methods = found.map { it.getMethodInstance(cl) }
            try { cache.writeText(key + "\n" + found.joinToString("\n") { it.descriptor } + "\n") } catch (_: Throwable) {}
            return methods
        }
    }

    /** Resolves and caches a single class name per APK build in the app's data dir. */
    fun resolveClass(
        lp: XC_LoadPackage.LoadPackageParam,
        modulePath: String,
        name: String,
        find: (DexKitBridge) -> String?,
    ): Class<*>? {
        val cl = lp.classLoader
        val apk = File(lp.appInfo.sourceDir)
        val key = "${apk.length()}-${apk.lastModified()}"
        val cache = File(lp.appInfo.dataDir, "groupstickerfix.${lp.packageName}.$name.cache")

        try {
            val lines = cache.takeIf { it.exists() }?.readLines()
            if (lines != null && lines.size >= 2 && lines[0] == key) {
                return Class.forName(lines[1], false, cl)
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: class cache unusable: $t")
        }

        ensureLoaded(modulePath)
        DexKitBridge.create(apk.absolutePath).use { bridge ->
            val clsName = find(bridge) ?: return null
            val cls = runCatching { Class.forName(clsName, false, cl) }.getOrNull() ?: return null
            try { cache.writeText("$key\n$clsName\n") } catch (_: Throwable) {}
            return cls
        }
    }
}
