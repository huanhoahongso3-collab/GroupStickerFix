package dhp.tpl.groupstickerfix

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tracks patch/hook mismatches or runtime failures across all target apps and surfaces a clear
 * Toast in the host app whenever an enabled patch fails to apply.
 */
object PatchMonitor {
    private val initialized = AtomicBoolean(false)
    private val flushScheduled = AtomicBoolean(false)
    private val pendingFailures = Collections.synchronizedSet(LinkedHashSet<String>())
    private val lastToastByPatch = ConcurrentHashMap<String, Long>()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var latestActivityRef: WeakReference<Activity>? = null

    fun init() {
        if (!initialized.compareAndSet(false, true)) return
        runCatching {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        latestActivityRef = WeakReference(act)
                        if (pendingFailures.isNotEmpty() && flushScheduled.compareAndSet(false, true)) {
                            mainHandler.postDelayed({ flushPending() }, 1200L)
                        }
                    }
                },
            )
        }.onFailure {
            XposedBridge.log("${Resolver.TAG}: PatchMonitor Activity.onResume hook failed: $it")
        }
    }

    fun reportFailure(patchName: String, prefKey: String? = null) {
        XposedBridge.log("${Resolver.TAG}: Patch failed to apply: $patchName")
        if (prefKey != null && !HookPrefs.enabled(prefKey)) return

        val act = latestActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
        if (act == null) {
            pendingFailures.add(patchName)
            return
        }

        val now = System.currentTimeMillis()
        val prev = lastToastByPatch[patchName] ?: 0L
        if (now - prev < 15_000L) return
        lastToastByPatch[patchName] = now

        mainHandler.post {
            val target = latestActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed } ?: return@post
            Toast.makeText(
                target,
                Strings.patchFailedSingle(Strings.isVietnamese(target), patchName),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun flushPending() {
        val act = latestActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
        if (act == null) {
            flushScheduled.set(false)
            return
        }
        val items = synchronized(pendingFailures) {
            if (pendingFailures.isEmpty()) {
                flushScheduled.set(false)
                return
            }
            pendingFailures.toList().also { pendingFailures.clear() }
        }
        flushScheduled.set(false)
        val now = System.currentTimeMillis()
        items.forEach { lastToastByPatch[it] = now }
        Toast.makeText(
            act,
            Strings.patchFailedMultiple(Strings.isVietnamese(act), items.joinToString(", ")),
            Toast.LENGTH_LONG,
        ).show()
    }
}
