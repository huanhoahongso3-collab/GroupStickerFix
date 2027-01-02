package dhp.tpl.groupstickerfix

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Looper
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.json.JSONArray
import org.json.JSONObject
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import org.luckypray.dexkit.result.MethodData
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Notification hooks, recall alerts, and passive headless MailboxThreadDataSource pump for Messenger Anti-Recall.
 */
internal fun MessengerAntiRecall.extractThreadIdFromAndroidNotification(
    tag: String?,
    notif: android.app.Notification?,
): Long? {
    fun parseDigits(raw: String?): Long? {
        if (raw.isNullOrEmpty()) return null
        val m = Regex("(\\d{8,})").find(raw) ?: return null
        return m.groupValues[1].toLongOrNull()
    }
    parseDigits(tag)?.let { return it }
    if (notif == null) return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        runCatching { notif.shortcutId }.getOrNull()?.let { parseDigits(it) }?.let { return it }
        runCatching { notif.channelId }.getOrNull()?.let { parseDigits(it) }?.let { return it }
    }
    notif.extras?.let { extras ->
        for (k in arrayOf("thread_id", "thread_key", "android.shortcutId")) {
            val v = runCatching {
                @Suppress("DEPRECATION")
                extras.get(k)
            }.getOrNull() ?: continue
            when (v) {
                is Long -> if (v > 0L) return v
                is String -> parseDigits(v)?.let { return it }
                else -> parseDigits(v.toString())?.let { return it }
            }
        }
    }
    return null
}

// ------------------------------------------------------------------------------------------
// Notification Hooks (Pre-Open Capture & Anti-Retraction)
// ------------------------------------------------------------------------------------------

internal fun MessengerAntiRecall.installNotificationHooks(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
    cl: ClassLoader,
) {
    try {
        // Resolve Message text & snippet SecretString getters + id field
        val msgTextMethods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_ar_msg_text_v1") { bridge ->
            val out = mutableListOf<MethodData>()
            bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(MSG_MODEL)
                        .paramCount(0)
                        .returnType(SECRET_STRING)
                        .usingStrings(listOf("text"), StringMatchType.Equals)
                )
            ).firstOrNull()?.let(out::add)
            bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(MSG_MODEL)
                        .paramCount(0)
                        .returnType(SECRET_STRING)
                        .usingStrings(listOf("snippet"), StringMatchType.Equals)
                )
            ).firstOrNull()?.let(out::add)
            out.ifEmpty { null }
        }
        notifMsgTextGetter = msgTextMethods?.getOrNull(0)?.apply { runCatching { isAccessible = true } }
        notifMsgSnippetGetter = msgTextMethods?.getOrNull(1)?.apply { runCatching { isAccessible = true } }

        val notifMethods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_ar_notif_v1") { bridge ->
            val out = mutableListOf<MethodData>()

            // 1) NotificationRecaller.A00
            bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().usingStrings(
                        "NotificationRecaller",
                        "Original notification has no small icon, cannot repost",
                    )
                )
            ).firstOrNull()?.let(out::add)

            // 2) MessagesNotificationManager.A0E (handles NewMessageNotification & UnsendMessage)
            val onNewMsg = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(MSG_NOTIF_MGR)
                        .usingStrings("messenger_android_unsend_notificaiton_retraction", "UnsendMessage")
                )
            ).firstOrNull()
            if (onNewMsg != null) {
                out.add(onNewMsg)
                // 3) MessagesNotificationManager.A0B (clears tray notifications for "UnsendMessage")
                val clearInv = onNewMsg.invokes.firstOrNull { inv ->
                    inv.declaredClassName == MSG_NOTIF_MGR &&
                        inv.returnTypeName == "void" &&
                        inv.paramTypeNames == listOf(FB_USER_SESSION, THREAD_KEY, "java.lang.String")
                }
                if (clearInv != null) {
                    bridge.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create()
                                .declaredClass(MSG_NOTIF_MGR)
                                .name(clearInv.name)
                                .paramTypes(FB_USER_SESSION, THREAD_KEY, "java.lang.String")
                                .returnType(Void.TYPE)
                        )
                    ).firstOrNull()?.let(out::add)
                }
            }
            out.distinctBy { it.descriptor }.ifEmpty { null }
        }

        if (notifMethods.isNullOrEmpty()) {
            XposedBridge.log("$TAG: [msgr-ar] notification hooks not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (notifications)", Prefs.MESSENGER_ANTI_RECALL)
            return
        }

        var hooked = 0
        for (m in notifMethods) {
            when {
                m.declaringClass.name == MSG_NOTIF_MGR && m.parameterCount == 3 -> {
                    // clearNotifications(FbUserSession, ThreadKey, String reason)
                    XposedBridge.hookMethod(
                        m,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
                                param.args.getOrNull(0)?.let {
                                    lastFbUserSession = it
                                    updateSelfUserIdsFromSession(it)
                                }
                                val tk = param.args.getOrNull(1)
                                val tid = extractThreadIdFromThreadKey(tk)
                                if (tid != null && tk != null) lastThreadKeyById[tid] = tk
                                if (param.args.getOrNull(2) == "UnsendMessage") {
                                    param.result = null
                                    notifyRecalledMessage(tid)
                                    XposedBridge.log("$TAG: [msgr-ar] blocked UnsendMessage notification clear")
                                }
                            }
                        },
                    )
                    hooked++
                }
                m.declaringClass.name == MSG_NOTIF_MGR && m.parameterCount == 2 -> {
                    // onNewMessageNotification(FbUserSession, NewMessageNotification)
                    XposedBridge.hookMethod(
                        m,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
                                param.args.getOrNull(0)?.let {
                                    lastFbUserSession = it
                                    updateSelfUserIdsFromSession(it)
                                }
                                val notif = param.args.getOrNull(1)
                                captureFromNewMessageNotification(notif)
                                val tid = extractThreadIdFromNotification(notif)
                                if (tid != null) {
                                    extractThreadKeyObjectFromNotification(notif)?.let { lastThreadKeyById[tid] = it }
                                    pumpThread(tid)
                                } else {
                                    XposedBridge.log("$TAG: [msgr-ar] notif had no threadId (${notif?.javaClass?.simpleName})")
                                }
                            }
                        },
                    )
                    hooked++
                }
                m.returnType == Boolean::class.javaPrimitiveType -> {
                    // NotificationRecaller.A00(...) -> boolean
                    XposedBridge.hookMethod(
                        m,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
                                param.result = false
                                notifyRecalledMessage(null)
                                XposedBridge.log("$TAG: [msgr-ar] blocked notification retraction")
                            }
                        },
                    )
                    hooked++
                }
            }
        }
        XposedBridge.log("$TAG: [msgr-ar] hooked $hooked notification method(s)")
        if (hooked == 0) {
            PatchMonitor.reportFailure("Messenger Anti-Recall (notifications)", Prefs.MESSENGER_ANTI_RECALL)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] notification hook install failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (notifications)", Prefs.MESSENGER_ANTI_RECALL)
    }
}

internal fun MessengerAntiRecall.captureFromNewMessageNotification(notif: Any?) {
    if (notif == null) return
    runCatching {
        val msgObj = findFieldByTypeName(notif, MSG_MODEL) ?: return

        val text = unwrapSecretString(notifMsgTextGetter?.invoke(msgObj))
            ?.takeIf { it.isNotEmpty() }
            ?: unwrapSecretString(notifMsgSnippetGetter?.invoke(msgObj))
                ?.takeIf { it.isNotEmpty() }
            ?: return

        val keys = LinkedHashSet<String>()
        for (f in msgObj.javaClass.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type != String::class.java) continue
            f.isAccessible = true
            val s = f.get(msgObj) as? String ?: continue
            if (s.startsWith("mid.") || s.startsWith("m_")) keys.add(s)
        }
        if (keys.isEmpty()) return

        for (k in keys) {
            if (!notifTextFallback.containsKey(k)) {
                notifTextFallback[k] = text
            }
        }
        val ctx = resolveAppContext() ?: return
        ioExecutor.execute {
            runCatching {
                val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR).apply { mkdirs() }
                val existing = keys.any { File(recDir, "${hashKey(it)}.json").exists() }
                if (existing) return@runCatching
                val obj = JSONObject().apply {
                    put("type", TYPE_TEXT)
                    put("ver", appVersionCode)
                    put("ts", System.currentTimeMillis())
                    put("text", text)
                    put("source", "notif")
                }
                val bytes = obj.toString().toByteArray(Charsets.UTF_8)
                for (k in keys) {
                    File(recDir, "${hashKey(k)}.json").writeBytes(bytes)
                }
            }
        }
    }
}

internal fun MessengerAntiRecall.unwrapSecretString(obj: Any?): String? {
    if (obj == null) return null
    if (obj is String) return obj
    return runCatching {
        val f = obj.javaClass.declaredFields.firstOrNull { !Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            ?.apply { isAccessible = true }
        f?.get(obj) as? String
    }.getOrNull()
}

// ------------------------------------------------------------------------------------------
// Headless MailboxThreadDataSource Pump (archives messages even while chat/app is closed)
// ------------------------------------------------------------------------------------------

internal fun MessengerAntiRecall.installThreadSourcePumpHooks(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
    cl: ClassLoader,
) {
    try {
        val methods = Resolver.resolve(lp, modulePath, 3, "msgr_ar_thread_source_v1") { bridge ->
            val srcCls = bridge.findClass(
                FindClass.create().matcher(
                    ClassMatcher.create().usingStrings("MailboxThreadDataSource", "addObserver: ")
                )
            ).firstOrNull() ?: return@resolve null

            val addObs = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(srcCls.name)
                        .paramCount(1)
                        .usingStrings("addObserver: ")
                )
            ).firstOrNull() ?: return@resolve null

            val removeObs = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(srcCls.name)
                        .paramCount(1)
                        .usingStrings("removeObserver: ")
                )
            ).firstOrNull() ?: return@resolve null

            val reqFetch = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(srcCls.name)
                        .paramTypes(Int::class.javaPrimitiveType!!)
                        .returnType(Void.TYPE)
                )
            ).firstOrNull() ?: return@resolve null

            listOf(addObs, removeObs, reqFetch)
        }

        if (methods == null || methods.size != 3) {
            XposedBridge.log("$TAG: [msgr-ar] thread source not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (background pump)", Prefs.MESSENGER_ANTI_RECALL_BG_PUMP)
            return
        }

        val addObs = methods[0].apply { runCatching { isAccessible = true } }
        val removeObs = methods[1].apply { runCatching { isAccessible = true } }
        val reqFetch = methods[2].apply { runCatching { isAccessible = true } }
        val srcCls = addObs.declaringClass
        val ctor = srcCls.declaredConstructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 9 && p[4] == Long::class.javaPrimitiveType
        }?.apply { runCatching { isAccessible = true } }

        if (ctor == null) {
            XposedBridge.log("$TAG: [msgr-ar] thread source ctor not found on ${srcCls.name}")
            PatchMonitor.reportFailure("Messenger Anti-Recall (background pump)", Prefs.MESSENGER_ANTI_RECALL_BG_PUMP)
            return
        }

        threadSourceCtor = ctor
        threadSourceAddObserver = addObs
        threadSourceRemoveObserver = removeObs
        threadSourceRequestFetch = reqFetch
        threadSourceObserverIface = addObs.parameterTypes.firstOrNull()

        XposedBridge.hookMethod(
            ctor,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (inPumpCtor.get() == true) return
                    val args = param.args ?: return
                    if (args.size == 9 && args[0] != null && args[1] != null && args[2] != null && args[3] != null) {
                        val prevSession = lastFbUserSession
                        if (prevSession != null && prevSession !== args[0]) {
                            perThreadTemplates.clear()
                            threadSourceTemplateE2ee = null
                            threadSourceTemplateOpen = null
                        }
                        lastFbUserSession = args[0]
                        updateSelfUserIdsFromSession(args[0])
                        val wasNull = threadSourceTemplateArgs == null
                        val cloned = args.clone()
                        threadSourceTemplateArgs = cloned
                        val tid = extractMsysThreadIdFromConfig(args[2])
                        if (tid != null && tid > 0L) {
                            // Tear down any synthetic headless pump on this thread once Messenger opens it natively
                            activePumps.remove(tid)?.let { (oldSrc, oldObs) ->
                                runCatching { removeObs.invoke(oldSrc, oldObs) }
                            }
                            findFieldByTypeName(args[1]!!, THREAD_KEY)?.let { lastThreadKeyById[tid] = it }
                            perThreadTemplates[tid] = cloned
                            if (tid < E2EE_THREAD_ID_CUTOFF) {
                                threadSourceTemplateE2ee = cloned
                            } else {
                                threadSourceTemplateOpen = cloned
                            }
                            resolveAppContext()?.let { ctx ->
                                persistPumpTemplateAsync(ctx, tid, args[2]!!, args)
                            }
                        }
                        if (wasNull) {
                            XposedBridge.log("$TAG: [msgr-ar] captured thread source template from ${srcCls.name}")
                        }
                    }
                }
            },
        )
        XposedBridge.log(
            "$TAG: [msgr-ar] thread source resolved (${srcCls.name}, add=${addObs.name}, rm=${removeObs.name}, fetch=${reqFetch.name})"
        )
        // Also resolve ChildResultSetUtils attachment wrapper via pure DexKit (works on JQLResultSet & CQLResultSetImpl)
        runCatching {
            val wrap = Resolver.resolve(lp, modulePath, 1, "msgr_ar_cold_attach_v1") { bridge ->
                bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .declaredClass(CHILD_RESULT_SET_UTILS)
                            .paramCount(2)
                            .addInvoke {
                                declaredClass(CHILD_RESULT_SET_UTILS)
                                name(COLD_ATTACH_METHOD_NAME)
                            }
                    )
                ).firstOrNull()?.let { listOf(it) }
            }?.firstOrNull()?.apply { runCatching { isAccessible = true } }
            coldAttachWrapperMethod = wrap
            XposedBridge.log("$TAG: [msgr-ar] cold-start attach wrapper -> ${wrap?.name ?: "NULL"}")
            if (wrap == null) {
                PatchMonitor.reportFailure("Messenger Anti-Recall (cold-start attach)", Prefs.MESSENGER_ANTI_RECALL_BG_PUMP)
            }
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] installThreadSourcePumpHooks failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (background pump)", Prefs.MESSENGER_ANTI_RECALL_BG_PUMP)
    }
}

internal fun MessengerAntiRecall.extractThreadKeyObjectFromNotification(notif: Any?): Any? {
    if (notif == null) return null
    findFieldByTypeName(notif, THREAD_KEY)?.let { return it }
    val msgObj = findFieldByTypeName(notif, MSG_MODEL) ?: return null
    return findFieldByTypeName(msgObj, THREAD_KEY)
}

internal fun MessengerAntiRecall.persistPumpTemplateAsync(ctx: Context, tid: Long, cfg: Any, args: Array<Any?>) {
    val bucket = if (tid < E2EE_THREAD_ID_CUTOFF) "e2ee" else "open"
    val now = System.currentTimeMillis()
    val last = pumpTemplateLastRenewMs[bucket] ?: 0L
    if (now - last < PUMP_TEMPLATE_RENEW_INTERVAL_MS && hasPersistedPumpTemplateBucket(ctx, bucket)) {
        return
    }
    val snapshot = runCatching {
        val fieldsObj = JSONObject()
        for (f in cfg.javaClass.declaredFields) {
            if (Modifier.isStatic(f.modifiers)) continue
            f.isAccessible = true
            val v = f.get(cfg)
            when {
                f.type == Int::class.javaPrimitiveType -> fieldsObj.put(f.name, JSONObject().put("t", "I").put("v", v as Int))
                f.type == Long::class.javaPrimitiveType -> fieldsObj.put(f.name, JSONObject().put("t", "J").put("v", v as Long))
                f.type == Boolean::class.javaPrimitiveType -> fieldsObj.put(f.name, JSONObject().put("t", "Z").put("v", v as Boolean))
                f.type == Double::class.javaPrimitiveType -> fieldsObj.put(f.name, JSONObject().put("t", "D").put("v", v as Double))
                f.type == Float::class.javaPrimitiveType -> fieldsObj.put(f.name, JSONObject().put("t", "F").put("v", (v as Float).toDouble()))
                f.type == Short::class.javaPrimitiveType -> fieldsObj.put(f.name, JSONObject().put("t", "S").put("v", (v as Short).toInt()))
                f.type == Byte::class.javaPrimitiveType -> fieldsObj.put(f.name, JSONObject().put("t", "B").put("v", (v as Byte).toInt()))
                f.type == Char::class.javaPrimitiveType -> fieldsObj.put(f.name, JSONObject().put("t", "C").put("v", (v as Char).code))
                f.type == String::class.java && v is String -> fieldsObj.put(f.name, JSONObject().put("t", "Str").put("v", v))
                f.type == java.lang.Integer::class.java && v is Int -> fieldsObj.put(f.name, JSONObject().put("t", "BI").put("v", v))
                f.type == java.lang.Long::class.java && v is Long -> fieldsObj.put(f.name, JSONObject().put("t", "BL").put("v", v))
                f.type == java.lang.Boolean::class.java && v is Boolean -> fieldsObj.put(f.name, JSONObject().put("t", "BZ").put("v", v))
            }
        }
        val bools = JSONArray()
        for (i in 5..8) bools.put(args.getOrNull(i) as? Boolean ?: false)
        JSONObject().apply {
            put("ver", appVersionCode)
            put("ts", now)
            put("cfgClass", cfg.javaClass.name)
            put("oldTid", tid)
            put("fields", fieldsObj)
            put("bools", bools)
        }
    }.getOrNull() ?: return
    pumpTemplateLastRenewMs[bucket] = now
    recordIoExecutor.execute {
        runCatching {
            val root = File(ctx.filesDir, VAULT_DIR).apply { mkdirs() }
            val doc = readTemplateJsonWithBackup(root, PUMP_TEMPLATE_FILE) ?: JSONObject()
            doc.put(bucket, snapshot)
            writeFileAtomicWithBackup(root, PUMP_TEMPLATE_FILE, doc.toString())
        }.onFailure {
            pumpTemplateLastRenewMs.remove(bucket)
        }
    }
}

internal fun MessengerAntiRecall.hasPersistedPumpTemplateBucket(ctx: Context, bucket: String): Boolean = runCatching {
    val root = File(ctx.filesDir, VAULT_DIR)
    val doc = readTemplateJsonWithBackup(root, PUMP_TEMPLATE_FILE) ?: return@runCatching false
    val o = doc.optJSONObject(bucket)
    o != null && o.optLong("ver", -1L) == appVersionCode && o.optString("cfgClass").isNotEmpty()
}.getOrDefault(false)

internal fun MessengerAntiRecall.hasPersistedPumpTemplate(ctx: Context): Boolean =
    hasPersistedPumpTemplateBucket(ctx, "e2ee") || hasPersistedPumpTemplateBucket(ctx, "open")

internal fun MessengerAntiRecall.buildColdStartTemplateArgs(ctx: Context, ctor: Constructor<*>, threadId: Long, isE2ee: Boolean): Array<Any?>? {
    val session = lastFbUserSession ?: return null
    val tk = lastThreadKeyById[threadId] ?: return null
    val pTypes = ctor.parameterTypes
    if (pTypes.size != 9) return null
    val root = File(ctx.filesDir, VAULT_DIR)
    val doc = readTemplateJsonWithBackup(root, PUMP_TEMPLATE_FILE) ?: return null
    val prefBucket = if (isE2ee) "e2ee" else "open"
    val altBucket = if (isE2ee) "open" else "e2ee"
    val usedBucket = when {
        doc.optJSONObject(prefBucket) != null -> prefBucket
        doc.optJSONObject(altBucket) != null -> altBucket
        else -> return null
    }
    val entry = doc.optJSONObject(usedBucket) ?: return null
    val savedVer = entry.optLong("ver", -1L)
    if (savedVer > 0L && appVersionCode > 0L && savedVer != appVersionCode) {
        pumpTemplateLastRenewMs.remove(usedBucket)
        return null
    }
    val cfgClassName = entry.optString("cfgClass").takeIf { it.isNotEmpty() } ?: return null
    val oldTid = entry.optLong("oldTid", -1L)
    val fieldsObj = entry.optJSONObject("fields") ?: return null
    val boolsArr = entry.optJSONArray("bools") ?: return null
    return runCatching {
        val cl = ctor.declaringClass.classLoader ?: return@runCatching null
        val arg1Ctor = pTypes[1].declaredConstructors.firstOrNull { c ->
            val cp = c.parameterTypes
            cp.size == 2 && cp[0].isAssignableFrom(session.javaClass) && cp[1].isAssignableFrom(tk.javaClass)
        }?.apply { isAccessible = true } ?: return@runCatching null
        val arg1 = arg1Ctor.newInstance(session, tk) ?: return@runCatching null

        val cfgCls = cl.loadClass(cfgClassName)
        val unsafeCls = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeCls.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val cfg = unsafeCls.getMethod("allocateInstance", Class::class.java).invoke(unsafe, cfgCls) ?: return@runCatching null
        val it = fieldsObj.keys()
        var stringSet = false
        while (it.hasNext()) {
            val fname = it.next()
            val spec = fieldsObj.optJSONObject(fname) ?: continue
            val field = runCatching { cfgCls.getDeclaredField(fname).apply { isAccessible = true } }.getOrNull() ?: continue
            when (spec.optString("t")) {
                "I" -> field.setInt(cfg, spec.optInt("v"))
                "J" -> {
                    val lv = spec.optLong("v")
                    field.setLong(cfg, if (oldTid > 0L && lv == oldTid) threadId else lv)
                }
                "Z" -> field.setBoolean(cfg, spec.optBoolean("v"))
                "D" -> field.setDouble(cfg, spec.optDouble("v"))
                "F" -> field.setFloat(cfg, spec.optDouble("v").toFloat())
                "S" -> field.setShort(cfg, spec.optInt("v").toShort())
                "B" -> field.setByte(cfg, spec.optInt("v").toByte())
                "C" -> field.setChar(cfg, spec.optInt("v").toChar())
                "Str" -> {
                    val sv = spec.optString("v")
                    if (!stringSet && oldTid > 0L && sv == oldTid.toString()) {
                        field.set(cfg, threadId.toString())
                        stringSet = true
                    } else {
                        field.set(cfg, sv)
                    }
                }
                "BI" -> field.set(cfg, Integer.valueOf(spec.optInt("v")))
                "BL" -> {
                    val lv = spec.optLong("v")
                    field.set(cfg, java.lang.Long.valueOf(if (oldTid > 0L && lv == oldTid) threadId else lv))
                }
                "BZ" -> field.set(cfg, java.lang.Boolean.valueOf(spec.optBoolean("v")))
            }
        }
        if (!stringSet) {
            cfgCls.declaredFields.firstOrNull { !Modifier.isStatic(it.modifiers) && it.type == String::class.java }
                ?.apply { isAccessible = true }
                ?.set(cfg, threadId.toString())
        }
        arrayOf<Any?>(
            session,
            arg1,
            cfg,
            threadSourceTemplateArgs?.getOrNull(3) ?: pumpBgExecutor,
            threadId,
            boolsArr.optBoolean(0, false),
            boolsArr.optBoolean(1, false),
            boolsArr.optBoolean(2, false),
            boolsArr.optBoolean(3, false),
        )
    }.onFailure { t ->
        XposedBridge.log("$TAG: [msgr-ar] cold-start template build failed ($usedBucket): $t — scheduling re-seed")
        PatchMonitor.reportFailure("Messenger Anti-Recall (pump template)", Prefs.MESSENGER_ANTI_RECALL_BG_PUMP)
        pumpTemplateLastRenewMs.remove(usedBucket)
        recordIoExecutor.execute {
            runCatching {
                doc.remove(usedBucket)
                writeFileAtomicWithBackup(root, PUMP_TEMPLATE_FILE, doc.toString())
            }
        }
    }.getOrNull()
}

internal fun MessengerAntiRecall.extractMsysThreadIdFromConfig(cfg: Any?): Long? {
    if (cfg == null) return null
    return runCatching {
        val f = cfg.javaClass.declaredFields.firstOrNull {
            !Modifier.isStatic(it.modifiers) && it.type == String::class.java
        } ?: return@runCatching null
        f.isAccessible = true
        (f.get(cfg) as? String)?.toLongOrNull()?.takeIf { it > 0L }
    }.getOrNull()
}

internal fun MessengerAntiRecall.cloneConfigWithThreadId(cfg: Any, threadId: Long): Any? {
    return runCatching {
        val oldTid = extractMsysThreadIdFromConfig(cfg)
        val unsafeCls = Class.forName("sun.misc.Unsafe")
        val theUnsafeField = unsafeCls.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = theUnsafeField.get(null)
        val allocate = unsafeCls.getMethod("allocateInstance", Class::class.java)
        val copy = allocate.invoke(unsafe, cfg.javaClass) ?: return@runCatching null
        var stringSet = false
        for (f in cfg.javaClass.declaredFields) {
            if (Modifier.isStatic(f.modifiers)) continue
            f.isAccessible = true
            when {
                !stringSet && f.type == String::class.java -> {
                    f.set(copy, threadId.toString())
                    stringSet = true
                }
                f.type == Long::class.javaPrimitiveType && oldTid != null && f.getLong(cfg) == oldTid -> {
                    f.setLong(copy, threadId)
                }
                else -> {
                    f.set(copy, f.get(cfg))
                }
            }
        }
        if (!stringSet) return@runCatching null
        copy
    }.getOrNull()
}

internal fun MessengerAntiRecall.extractThreadIdFromThreadKey(tkObj: Any?): Long? {
    if (tkObj == null) return null
    return tkObj.javaClass.declaredFields
        .filter { !Modifier.isStatic(it.modifiers) && it.type == Long::class.javaPrimitiveType }
        .mapNotNull { f ->
            runCatching {
                f.isAccessible = true
                f.getLong(tkObj)
            }.getOrNull()
        }
        .filter { it > 0L }
        .maxOrNull()
}

internal fun MessengerAntiRecall.notifyRecalledMessage(threadId: Long?) {
    if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_NOTIFY)) return
    if (threadId == null) {
        mainHandler.postDelayed({
            if (System.currentTimeMillis() - lastAnyRecallAlertMs < 3_000L) return@postDelayed
            postRecallAlert(null)
        }, 350L)
        return
    }
    val now = System.currentTimeMillis()
    val prev = lastRecallAlertMs[threadId] ?: 0L
    if (now - prev < 3_000L) return
    lastRecallAlertMs[threadId] = now
    postRecallAlert(threadId)
}

internal fun MessengerAntiRecall.postRecallAlert(threadId: Long?) {
    lastAnyRecallAlertMs = System.currentTimeMillis()
    val ctx = resolveAppContext() ?: return
    runCatching {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return
        val vi = Strings.isVietnamese(ctx)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = android.app.NotificationChannel(
                RECALL_ALERT_CHANNEL_ID,
                Strings.recallAlertChannelName(vi),
                android.app.NotificationManager.IMPORTANCE_HIGH,
            )
            nm.createNotificationChannel(ch)
        }
        val chatName = when {
            threadId != null -> threadTitleCache[threadId]
                ?: if (threadTitleCache.size <= 1) lastNotifChatName else null
            threadTitleCache.size <= 1 -> lastNotifChatName
            else -> null
        }
        val title = Strings.recallAlertTitle(vi, chatName)
        val body = Strings.recallAlertBody(vi)
        mainHandler.post {
            runCatching {
                android.widget.Toast.makeText(ctx, title, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        val launchIntent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
        val pi = if (launchIntent != null) {
            android.app.PendingIntent.getActivity(
                ctx,
                (threadId?.hashCode() ?: 9911) and 0x7FFFFFFF,
                launchIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )
        } else null
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(ctx, RECALL_ALERT_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(ctx)
        }
        builder.setSmallIcon(ctx.applicationInfo.icon)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
        if (pi != null) builder.setContentIntent(pi)
        val nid = (threadId?.hashCode() ?: 9911) and 0x7FFFFFFF
        nm.notify(RECALL_ALERT_TAG, nid, builder.build())
    }
}

internal fun MessengerAntiRecall.archiveFromObserverCallback(args: Array<out Any?>?): Boolean {
    if (args.isNullOrEmpty()) return false
    val msgListCls = id1Method?.declaringClass ?: textMethod?.declaringClass ?: return false
    fun findInstanceOf(targetCls: Class<*>, obj: Any?, depth: Int, seen: MutableSet<Any>): Any? {
        if (obj == null || depth > 5) return null
        if (!seen.add(obj)) return null
        if (targetCls.isInstance(obj)) return obj
        if (obj is Iterable<*>) {
            var i = 0
            for (el in obj) {
                if (i++ >= 16) break
                findInstanceOf(targetCls, el, depth + 1, seen)?.let { return it }
            }
            return null
        }
        if (obj is Array<*>) {
            for (i in 0 until minOf(obj.size, 16)) {
                findInstanceOf(targetCls, obj[i], depth + 1, seen)?.let { return it }
            }
            return null
        }
        val cls = obj.javaClass
        if (cls.isPrimitive || cls == String::class.java || cls == Class::class.java || cls.name.startsWith("android.")) return null
        var c: Class<*>? = cls
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                val ft = f.type
                if (ft.isPrimitive || ft == String::class.java || ft == Class::class.java || ft.name.startsWith("android.")) continue
                val v = runCatching {
                    f.isAccessible = true
                    f.get(obj)
                }.getOrNull() ?: continue
                findInstanceOf(targetCls, v, depth + 1, seen)?.let { return it }
            }
            c = c.superclass
        }
        return null
    }
    val seen = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    val msgList = args.firstNotNullOfOrNull { findInstanceOf(msgListCls, it, 0, seen) } ?: run {
        XposedBridge.log("$TAG: [msgr-ar] observer callback had no msgList (args=${args.joinToString { it?.javaClass?.simpleName ?: "null" }})")
        return false
    }
    val count = runCatching {
        val m = msgList.javaClass.methods.firstOrNull { it.name == "getCount" && it.parameterCount == 0 && it.returnType == Int::class.javaPrimitiveType }
        if (m != null) {
            m.invoke(msgList) as? Int
        } else {
            val rsField = msgList.javaClass.declaredFields.firstOrNull { !Modifier.isStatic(it.modifiers) && it.name == "mResultSet" }
            val rs = rsField?.apply { isAccessible = true }?.get(msgList)
            rs?.javaClass?.methods?.firstOrNull { it.name == "getCount" && it.parameterCount == 0 && it.returnType == Int::class.javaPrimitiveType }
                ?.invoke(rs) as? Int
        }
    }.getOrNull() ?: return false
    if (count <= 0) return false

    val rows = LinkedHashSet<Int>()
    for (i in 0 until minOf(16, count)) rows.add(i)
    for (i in (count - 16).coerceAtLeast(0) until count) rows.add(i)

    val isRowRecalledOrDeleted: (Int) -> Boolean = { row ->
        val u = runCatching { isUnsentIfaceMethod?.invoke(msgList, row) as? Boolean }.getOrNull() == true
        val cType = runCatching { contentTypeMethod?.invoke(msgList, row) as? Int }.getOrNull()
        val cSubType = runCatching { contentSubtypeMethod?.invoke(msgList, row) as? Int }.getOrNull()
        val d1 = runCatching { deletedBool1Method?.invoke(msgList, row) as? Boolean }.getOrNull() == true
        val d2 = runCatching { deletedBool2Method?.invoke(msgList, row) as? Boolean }.getOrNull() == true
        u || (cType == 5 && cSubType == 1) || d1 || d2
    }

    val adapterM = lastAdapterMethod
    val adapterTmpl = lastAdapterArgs
    if (adapterM != null && adapterTmpl != null && adapterTmpl.size >= 8) {
        val callArgs = adapterTmpl.clone()
        callArgs[0] = msgList
        val pTypes = adapterM.parameterTypes
        for (i in 1..6) {
            if (i >= pTypes.size) break
            val pt = pTypes[i]
            if (pt.isPrimitive || pt == String::class.java || pt.name == CAPABILITIES) continue
            val argSeen = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
            val fresh = args.firstNotNullOfOrNull { findInstanceOf(pt, it, 0, argSeen) }
            if (fresh != null) callArgs[i] = fresh
        }
        var adapted = 0
        for (row in rows) {
            runCatching {
                if (isRowRecalledOrDeleted(row)) return@runCatching
                val sId = runCatching { senderIdMethod?.invoke(msgList, row) as? Long }.getOrNull() ?: 0L
                if (shouldSkipOwn(sId)) return@runCatching
                val rowKeys = extractRowKeys(msgList, row, msg = null)
                if (rowKeys.isNotEmpty() && rowKeys.any { vaultKeyTypes.containsKey(hashKey(it)) }) return@runCatching
                callArgs[7] = row
                adapterM.invoke(null, *callArgs)
                adapted++
            }
        }
        if (adapted > 0) {
            XposedBridge.log("$TAG: [msgr-ar] observer adapted $adapted/$count row(s)")
        }
    } else {
        val ctx = resolveAppContext()
        var coldPhotos = 0
        if (ctx != null) {
            for (row in rows) {
                try {
                    if (isRowRecalledOrDeleted(row)) continue
                    val sId = runCatching { senderIdMethod?.invoke(msgList, row) as? Long }.getOrNull() ?: 0L
                    if (shouldSkipOwn(sId)) continue
                    if (extractColdStartStickerFromRow(ctx, msgList, row)) {
                        coldPhotos++
                        continue
                    }
                    if (extractColdStartPhotosFromRow(ctx, msgList, row)) {
                        coldPhotos++
                    }
                } catch (t: Throwable) {
                    XposedBridge.log("$TAG: [msgr-ar] cold-start row=$row error: $t")
                }
            }
        }
        XposedBridge.log(
            "$TAG: [msgr-ar] cold-start observer (no adapterArgs yet) msgList=${msgList.javaClass.simpleName} count=$count " +
                "coldPhotos=$coldPhotos args=${args.joinToString { it?.javaClass?.simpleName ?: "null" }}"
        )
    }

    val toWrite = ArrayList<Pair<List<String>, String>>()
    for (row in rows) {
        runCatching {
            if (isRowRecalledOrDeleted(row)) return@runCatching
            val sId = runCatching { senderIdMethod?.invoke(msgList, row) as? Long }.getOrNull() ?: 0L
            if (shouldSkipOwn(sId)) return@runCatching
            val text = (textMethod?.invoke(msgList, row) as? String)?.takeIf { it.isNotEmpty() } ?: return@runCatching
            if (isPlaceholderTombstoneText(text)) return@runCatching
            val keys = extractRowKeys(msgList, row, msg = null)
            if (keys.isEmpty()) return@runCatching
            for (k in keys) {
                if (!notifTextFallback.containsKey(k)) {
                    notifTextFallback[k] = text
                }
            }
            toWrite.add(keys to text)
        }
    }
    if (toWrite.isEmpty()) return true
    XposedBridge.log("$TAG: [msgr-ar] observer archiving ${toWrite.size}/$count row(s)")
    val ctx = resolveAppContext() ?: return true
    val editsEnabled = HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_EDITS)
    recordIoExecutor.execute {
        runCatching {
            val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR).apply { mkdirs() }
            for ((keys, text) in toWrite) {
                val hashes = keys.map { hashKey(it) }
                val existingFile = hashes.map { File(recDir, "$it.json") }.firstOrNull { it.isFile }
                if (existingFile != null) {
                    if (!editsEnabled) continue
                    val prevObj = runCatching { JSONObject(existingFile.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
                    if (prevObj.optString("type") != TYPE_TEXT) continue
                    val clean = stripEditHistoryFormat(text)
                    val prevText = prevObj.optString("text")
                    if (clean.isBlank() || isPlaceholderTombstoneText(clean) || clean == prevText) continue
                    val merged = ArrayList<String>()
                    prevObj.optJSONArray("edits")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val v = arr.optString(i)
                            if (v.isNotBlank() && !isPlaceholderTombstoneText(v)) merged.add(stripEditHistoryFormat(v))
                        }
                    }
                    if (prevText.isNotBlank() && !isPlaceholderTombstoneText(prevText) &&
                        (merged.isEmpty() || merged.last() != stripEditHistoryFormat(prevText))
                    ) {
                        merged.add(stripEditHistoryFormat(prevText))
                    }
                    if (merged.isEmpty() || merged.last() == clean) continue
                    merged.add(clean)
                    val trimmed = if (merged.size > 20) listOf(merged.first()) + merged.takeLast(19) else merged
                    prevObj.put("text", clean)
                    prevObj.put("edits", JSONArray(trimmed))
                    prevObj.put("ver", appVersionCode)
                    prevObj.put("ts", System.currentTimeMillis())
                    val bytes = prevObj.toString().toByteArray(Charsets.UTF_8)
                    for (h in hashes) {
                        File(recDir, "$h.json").writeBytes(bytes)
                        vaultKeyTypes[h] = TYPE_TEXT
                    }
                    for (k in keys) editHistoryByKey[k] = trimmed
                    XposedBridge.log("$TAG: [msgr-ar] pump text-edit k=${keys.firstOrNull()} versions=${trimmed.size}")
                    continue
                }
                if (hashes.any { vaultKeyTypes.containsKey(it) }) continue
                val obj = JSONObject().apply {
                    put("type", TYPE_TEXT)
                    put("ver", appVersionCode)
                    put("ts", System.currentTimeMillis())
                    put("text", text)
                    put("source", "pump")
                }
                val bytes = obj.toString().toByteArray(Charsets.UTF_8)
                for (h in hashes) {
                    File(recDir, "$h.json").writeBytes(bytes)
                    vaultKeyTypes[h] = TYPE_TEXT
                }
            }
        }
    }
    return true
}

internal fun MessengerAntiRecall.hasValidatedNetwork(ctx: Context?): Boolean {
    if (ctx == null) return true
    return runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val net = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } else {
            @Suppress("DEPRECATION")
            cm.activeNetworkInfo?.isConnected == true
        }
    }.getOrDefault(true)
}

internal fun MessengerAntiRecall.findFieldByTypeName(obj: Any?, typeName: String): Any? {
    val root = obj ?: return null
    var cls: Class<*>? = root.javaClass
    while (cls != null && cls != Any::class.java) {
        val f = cls.declaredFields.firstOrNull {
            !Modifier.isStatic(it.modifiers) && it.type.name == typeName
        }
        if (f != null) {
            runCatching {
                f.isAccessible = true
                f.get(root)
            }.getOrNull()?.let { return it }
        }
        cls = cls.superclass
    }
    // Fallback: 0-arg public method returning typeName
    root.javaClass.methods.firstOrNull {
        !Modifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType.name == typeName
    }?.let { m ->
        runCatching { m.invoke(root) }.getOrNull()?.let { return it }
    }
    // Fallback: 1-level nested com.facebook.* field containing typeName
    cls = root.javaClass
    while (cls != null && cls != Any::class.java) {
        for (f in cls.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || !f.type.name.startsWith("com.facebook.")) continue
            val nested = runCatching {
                f.isAccessible = true
                f.get(root)
            }.getOrNull() ?: continue
            var nCls: Class<*>? = nested.javaClass
            while (nCls != null && nCls != Any::class.java) {
                val nf = nCls.declaredFields.firstOrNull {
                    !Modifier.isStatic(it.modifiers) && it.type.name == typeName
                }
                if (nf != null) {
                    runCatching {
                        nf.isAccessible = true
                        nf.get(nested)
                    }.getOrNull()?.let { return it }
                }
                nCls = nCls.superclass
            }
        }
        cls = cls.superclass
    }
    return null
}

internal fun MessengerAntiRecall.extractThreadIdFromNotification(notif: Any?): Long? {
    if (notif == null) return null
    fun threadKeyLong(tkObj: Any?): Long? {
        if (tkObj == null) return null
        return tkObj.javaClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && it.type == Long::class.javaPrimitiveType }
            .mapNotNull { f ->
                runCatching {
                    f.isAccessible = true
                    f.getLong(tkObj)
                }.getOrNull()
            }
            .filter { it > 0L }
            .maxOrNull()
    }
    return runCatching {
        val directTk = findFieldByTypeName(notif, THREAD_KEY)
        threadKeyLong(directTk)?.let { return@runCatching it }

        val msgObj = findFieldByTypeName(notif, MSG_MODEL) ?: return@runCatching null
        val tkObj = findFieldByTypeName(msgObj, THREAD_KEY)
        threadKeyLong(tkObj)
    }.getOrNull()
}

internal fun MessengerAntiRecall.pumpRecentThreads() {
    val ids = synchronized(recentThreadIds) { recentThreadIds.keys.toList() }
    for (tid in ids.takeLast(3)) {
        pumpThread(tid)
    }
}

internal fun MessengerAntiRecall.acquireBriefWakeLockIfScreenOff(durationMs: Long = 5_000L) {
    val ctx = resolveAppContext() ?: return
    runCatching {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return
        if (pm.isInteractive) return
        val wl = pumpWakeLock ?: pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "gsf:ar-pump").apply {
            setReferenceCounted(false)
        }.also { pumpWakeLock = it }
        wl.acquire(durationMs)
    }
}

internal fun MessengerAntiRecall.pumpThread(threadId: Long) {
    if (threadId <= 0L) return
    if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_BG_PUMP)) return
    val bootAge = android.os.SystemClock.elapsedRealtime() - moduleLoadElapsedMs
    if (threadSourceTemplateArgs == null && bootAge < PUMP_BOOT_DELAY_MS) {
        val waitMs = PUMP_BOOT_DELAY_MS - bootAge
        mainHandler.postDelayed({ pumpThread(threadId) }, waitMs)
        return
    }
    recentThreadIds[threadId] = System.currentTimeMillis()
    val ctor = threadSourceCtor ?: return
    val addObs = threadSourceAddObserver ?: return
    val rmObs = threadSourceRemoveObserver ?: return
    val reqFetch = threadSourceRequestFetch ?: return
    val obsIface = threadSourceObserverIface ?: return
    val isE2ee = threadId < E2EE_THREAD_ID_CUTOFF
    var usedColdStart = false
    val tmpl = perThreadTemplates[threadId]
        ?: (if (isE2ee) threadSourceTemplateE2ee else threadSourceTemplateOpen)
        ?: resolveAppContext()?.let { ctx ->
            buildColdStartTemplateArgs(ctx, ctor, threadId, isE2ee)?.also {
                usedColdStart = true
                val liveExec = threadSourceTemplateArgs?.getOrNull(3)
                if (liveExec != null && it.size > 3) it[3] = liveExec
            }
        }
        ?: threadSourceTemplateArgs
        ?: run {
            XposedBridge.log(
                "$TAG: [msgr-ar] pump skipped for $threadId (no template yet; sess=${lastFbUserSession != null} tk=${lastThreadKeyById.containsKey(threadId)})"
            )
            return
        }
    val now = System.currentTimeMillis()
    val prev = lastPumpMs[threadId] ?: 0L
    val hasActive = activePumps.containsKey(threadId)
    val minGap = if (hasActive) 100L else PUMP_DEBOUNCE_MS
    if (now - prev < minGap) return
    if (activePumps.size >= MAX_CONCURRENT_PUMPS && !hasActive) return
    lastPumpMs[threadId] = now
    acquireBriefWakeLockIfScreenOff(10_000L)

    mainHandler.post {
        runCatching {
            val existing = activePumps[threadId]
            if (existing != null) {
                reqFetch.invoke(existing.first, 0)
                return@runCatching
            }
            val args = tmpl.clone()
            if (!usedColdStart && perThreadTemplates[threadId] == null) {
                val baseCfg = args[2] ?: return@runCatching
                args[2] = cloneConfigWithThreadId(baseCfg, threadId) ?: return@runCatching
            }
            if (usedColdStart) {
                XposedBridge.log("$TAG: [msgr-ar] pump using cold-start template for $threadId (e2ee=$isE2ee)")
            }
            inPumpCtor.set(true)
            val src = try {
                ctor.newInstance(*args)
            } finally {
                inPumpCtor.set(false)
            } ?: return@runCatching
            val cl = obsIface.classLoader ?: return@runCatching
            val tornDown = AtomicBoolean(false)
            val obsDelivered = AtomicBoolean(false)
            var observerRef: Any? = null
            val teardown: () -> Unit = {
                if (tornDown.compareAndSet(false, true)) {
                    val run = {
                        activePumps.remove(threadId)
                        val obs = observerRef
                        if (obs != null) {
                            runCatching { rmObs.invoke(src, obs) }
                        }
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        run()
                    } else {
                        mainHandler.post(run)
                    }
                }
            }
            val noOpObserver = Proxy.newProxyInstance(cl, arrayOf(obsIface)) { proxy, method, mArgs ->
                when {
                    method.declaringClass == Any::class.java -> when (method.name) {
                        "equals" -> mArgs?.getOrNull(0) === proxy
                        "hashCode" -> System.identityHashCode(proxy)
                        "toString" -> "GsfNoOpThreadObserver"
                        else -> null
                    }
                    else -> {
                        val delivered = runCatching { archiveFromObserverCallback(mArgs) }.getOrDefault(false)
                        if (delivered) obsDelivered.set(true)
                        when (method.returnType) {
                            Boolean::class.javaPrimitiveType -> false
                            Int::class.javaPrimitiveType -> 0
                            Long::class.javaPrimitiveType -> 0L
                            Double::class.javaPrimitiveType -> 0.0
                            Float::class.javaPrimitiveType -> 0f
                            Short::class.javaPrimitiveType -> 0.toShort()
                            Byte::class.javaPrimitiveType -> 0.toByte()
                            Char::class.javaPrimitiveType -> '\u0000'
                            else -> null
                        }
                    }
                }
            }
            observerRef = noOpObserver
            addObs.invoke(src, noOpObserver)
            activePumps[threadId] = src to noOpObserver
            // Prefer passive addObserver snapshot delivery; avoid hammering remote reqFetch(src, 0)
            // on a synthetic MailboxThreadDataSource (which can trigger UtilityContext spinlocks).
            mainHandler.postDelayed({
                if (!tornDown.get() && !obsDelivered.get()) {
                    val hasNet = hasValidatedNetwork(resolveAppContext())
                    if (hasNet) {
                        runCatching {
                            reqFetch.invoke(src, 0)
                            XposedBridge.log("$TAG: [msgr-ar] pump fallback reqFetch sent for $threadId")
                        }
                    } else {
                        XposedBridge.log("$TAG: [msgr-ar] pump fallback skipped (no net) for $threadId")
                    }
                }
            }, 600L)
            XposedBridge.log(
                "$TAG: [msgr-ar] pumped thread $threadId " +
                    "(e2ee=$isE2ee cold=$usedColdStart perThread=${perThreadTemplates.containsKey(threadId)} " +
                    "realExec=${threadSourceTemplateArgs?.getOrNull(3) != null} " +
                    "e2eeTmpl=${threadSourceTemplateE2ee != null} openTmpl=${threadSourceTemplateOpen != null})"
            )

            mainHandler.postDelayed({ teardown() }, TimeUnit.SECONDS.toMillis(PUMP_TTL_SECONDS))
        }.onFailure { t ->
            XposedBridge.log("$TAG: [msgr-ar] pumpThread($threadId) failed: $t")
            PatchMonitor.reportFailure("Messenger Anti-Recall (background pump)", Prefs.MESSENGER_ANTI_RECALL_BG_PUMP)
        }
    }
}
