package dhp.tpl.groupstickerfix

import android.content.Context
import android.net.Uri
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.TimeUnit

/**
 * Proactive full-file downloader for E2EE TAM videos via Messenger's own
 * E2EEStreamingDataSourceInternal (resolved 100% by DexKit strings & signature).
 *
 * ExoPlayer's DefaultLoadControl stops buffering around ~50s (~4.2 MB), so if a user
 * closes a long video or force-stops Messenger before finishing playback, passive
 * .v3.exo chunk scraping only captures the buffered prefix (MSYS drops metadata on
 * restart with ErrorDomain Code=3). This helper waits until ExoPlayer stops growing
 * .v3.exo chunks, then opens a fresh DataSource at the contiguous byte cursor and
 * streams the remaining bytes straight to <hash>_video.mp4 in the vault.
 */
internal fun MessengerAntiRecall.extractTamParts(uriStr: String): Pair<String, String>? {
    if (!uriStr.contains(".tam-attachment/")) return null
    val pathPart = uriStr.substringAfter(".tam-attachment/").substringBefore('?')
    val parts = pathPart.split('/').filter { it.isNotEmpty() }
    if (parts.size < 2) return null
    val pk = parts[0].takeIf { it.all { c -> c in '0'..'9' } } ?: return null
    val uuid = parts.last().takeIf { it.length == 36 && it[8] == '-' }?.uppercase() ?: return null
    return pk to uuid
}

internal fun MessengerAntiRecall.extractTamVideoUuid(uriStr: String): String? =
    extractTamParts(uriStr)?.second

internal fun MessengerAntiRecall.canonicalTamMsysUri(uriStr: String): String? {
    val (pk, uuid) = extractTamParts(uriStr) ?: return null
    return e2eeCanonicalMsysUriByUuid[uuid] ?: "msys://com.facebook.orca.tam-attachment/$pk/$uuid"
}

internal fun MessengerAntiRecall.installE2eeVideoDlHooks(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
    @Suppress("UNUSED_PARAMETER") cl: ClassLoader,
) {
    try {
        val methods = Resolver.resolve(lp, modulePath, 3, "msgr_ar_e2ee_ds_v1") { bridge ->
            val dsClsData = bridge.findClass(
                FindClass.create().matcher(
                    ClassMatcher.create().usingStrings(
                        "E2EEStreamingDataSourceInternal",
                        "toggleIsCacheOnly is not supported for E2EEStreamingDataSource",
                    )
                )
            ).firstOrNull()
                ?: bridge.findClass(
                    FindClass.create().matcher(
                        ClassMatcher.create().usingStrings(
                            "E2EEStreamingDataSourceInternal",
                            "E2EE streaming download failed",
                        )
                    )
                ).firstOrNull()
                ?: return@resolve null

            val clsMethods = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().declaredClass(dsClsData.name)
                )
            )
            val openMd = clsMethods.firstOrNull { md ->
                !Modifier.isStatic(md.modifiers) &&
                    md.returnTypeName == "long" &&
                    md.paramTypeNames.size == 1 &&
                    md.paramTypeNames[0] != "android.net.Uri" &&
                    !md.paramTypeNames[0].startsWith("java.")
            } ?: return@resolve null

            val readMd = clsMethods.firstOrNull { md ->
                !Modifier.isStatic(md.modifiers) &&
                    md.name == "read" &&
                    md.paramTypeNames == listOf("byte[]", "int", "int") &&
                    md.returnTypeName == "int"
            } ?: return@resolve null

            val closeMd = clsMethods.firstOrNull { md ->
                !Modifier.isStatic(md.modifiers) &&
                    md.name == "close" &&
                    md.paramCount == 0 &&
                    md.returnTypeName == "void"
            } ?: return@resolve null

            listOf(openMd, readMd, closeMd)
        } ?: run {
            XposedBridge.log("$TAG: [msgr-ar] e2ee-full-dl DataSource not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (E2EE media download)", Prefs.MESSENGER_ANTI_RECALL)
            return
        }

        val openM = methods[0]
        val readM = methods[1]
        val closeM = methods[2]
        val dsCls = openM.declaringClass
        val specCls = openM.parameterTypes.firstOrNull() ?: return

        val ctor = dsCls.declaredConstructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 7 &&
                !p[0].isPrimitive &&
                !p[1].isPrimitive &&
                p[2] == Int::class.javaPrimitiveType &&
                p[3] == Boolean::class.javaPrimitiveType &&
                p[4] == Boolean::class.javaPrimitiveType &&
                p[5] == Boolean::class.javaPrimitiveType &&
                p[6] == Boolean::class.javaPrimitiveType
        }?.apply { isAccessible = true } ?: run {
            XposedBridge.log("$TAG: [msgr-ar] e2ee-full-dl ctor mismatch on ${dsCls.name}")
            PatchMonitor.reportFailure("Messenger Anti-Recall (E2EE media download)", Prefs.MESSENGER_ANTI_RECALL)
            return
        }

        val specUriField = specCls.declaredFields.firstOrNull { f ->
            !Modifier.isStatic(f.modifiers) && Uri::class.java.isAssignableFrom(f.type)
        }?.apply { isAccessible = true } ?: run {
            XposedBridge.log("$TAG: [msgr-ar] e2ee-full-dl DataSpec Uri field missing on ${specCls.name}")
            PatchMonitor.reportFailure("Messenger Anti-Recall (E2EE media download)", Prefs.MESSENGER_ANTI_RECALL)
            return
        }

        val specKeyPosLenCtor = specCls.declaredConstructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 4 &&
                Uri::class.java.isAssignableFrom(p[0]) &&
                p[1] == String::class.java &&
                p[2] == Long::class.javaPrimitiveType &&
                p[3] == Long::class.javaPrimitiveType
        }?.apply { isAccessible = true }

        val specUriCtor = specCls.declaredConstructors.firstOrNull { c ->
            val p = c.parameterTypes
            p.size == 1 && Uri::class.java.isAssignableFrom(p[0])
        }?.apply { isAccessible = true }

        if (specKeyPosLenCtor == null && specUriCtor == null) {
            XposedBridge.log("$TAG: [msgr-ar] e2ee-full-dl DataSpec ctor missing on ${specCls.name}")
            PatchMonitor.reportFailure("Messenger Anti-Recall (E2EE media download)", Prefs.MESSENGER_ANTI_RECALL)
            return
        }

        e2eeDsCtor = ctor
        e2eeDsOpenMethod = openM
        e2eeDsReadMethod = readM
        e2eeDsCloseMethod = closeM
        e2eeDataSpecUriField = specUriField
        e2eeDataSpecKeyPosLenCtor = specKeyPosLenCtor
        e2eeDataSpecUriCtor = specUriCtor

        XposedBridge.hookMethod(ctor, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val args = param.args
                if (args != null && args.size == 7 && args[0] != null && args[1] != null) {
                    val wasNull = e2eeDsTemplateArgs == null
                    e2eeDsTemplateArgs = args.clone()
                    if (wasNull) {
                        XposedBridge.log("$TAG: [msgr-ar] e2ee-full-dl captured template (${dsCls.simpleName})")
                        val ctx = resolveAppContext()
                        if (ctx != null && pendingE2eeDocUris.isNotEmpty()) {
                            val queued = pendingE2eeDocUris.values.toList()
                            pendingE2eeDocUris.clear()
                            for ((qUri, qExt) in queued) {
                                scheduleE2eeFullDownload(ctx, qUri, delayMs = 1_500L, isDoc = true, docExt = qExt)
                            }
                        }
                    }
                }
            }
        })

        XposedBridge.hookMethod(openM, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (inE2eeFullDl.get() == true) return
                val spec = param.args.getOrNull(0) ?: return
                val uri = runCatching { specUriField.get(spec) as? Uri }.getOrNull() ?: return
                val uriStr = uri.toString()
                val (_, uuid) = extractTamParts(uriStr) ?: return
                val lowPath = uriStr.substringBefore('?').lowercase()
                if (lowPath.endsWith(".jpg") || lowPath.endsWith(".jpeg") || lowPath.endsWith(".png") || lowPath.endsWith(".webp")) {
                    return
                }
                if (e2eeSampleUriByUuid.size > 256) e2eeSampleUriByUuid.clear()
                e2eeSampleUriByUuid[uuid] = uri
                if (e2eeOpenLoggedOnce.compareAndSet(false, true)) {
                    XposedBridge.log("$TAG: [msgr-ar] e2ee-full-dl saw open scheme=${uri.scheme} uuid=${uuid.take(8)}")
                }
                val ctx = resolveAppContext() ?: return
                val canonical = canonicalTamMsysUri(uriStr) ?: return
                scheduleE2eeFullDownload(ctx, canonical, delayMs = 4_000L)
            }
        })

        XposedBridge.log(
            "$TAG: [msgr-ar] e2ee-full-dl hooked ${dsCls.name}.${openM.name} (spec=${specCls.name} posLen=${specKeyPosLenCtor != null})"
        )
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] installE2eeVideoDlHooks failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (E2EE media download)", Prefs.MESSENGER_ANTI_RECALL)
    }
}

internal fun MessengerAntiRecall.scheduleE2eeFullDownload(
    ctx: Context,
    rawUriStr: String,
    delayMs: Long = 4_000L,
    isDoc: Boolean = false,
    docExt: String? = null,
) {
    if (e2eeDsCtor == null || e2eeDsOpenMethod == null || e2eeDsReadMethod == null || e2eeDsCloseMethod == null) return
    val (pk, uuid) = extractTamParts(rawUriStr) ?: return
    val canonicalUri = e2eeCanonicalMsysUriByUuid[uuid] ?: "msys://com.facebook.orca.tam-attachment/$pk/$uuid"
    if (rawUriStr.startsWith("msys://") && !rawUriStr.contains('?')) {
        e2eeCanonicalMsysUriByUuid.putIfAbsent(uuid, rawUriStr)
    }
    if (uuid in e2eeFullDlDone || uuid in e2eeFullDlFailed) return
    if (e2eeDsTemplateArgs == null) {
        if (isDoc && pendingE2eeDocUris.size < 32) {
            if (pendingE2eeDocUris.putIfAbsent(uuid, canonicalUri to docExt) == null) {
                XposedBridge.log("$TAG: [msgr-ar] e2ee-doc-dl queued (awaiting DataSource template) uuid=${uuid.take(8)}")
            }
        }
        return
    }
    if (!e2eeFullDlInFlight.add(uuid)) return

    pumpExecutor.schedule({
        e2eeDlExecutor.execute {
            var ds: Any? = null
            var dlFile: File? = null
            val t0 = System.currentTimeMillis()
            try {
                val mediaDir = File(File(ctx.filesDir, VAULT_DIR), MEDIA_DIR)
                mediaDir.mkdirs()

                if (isDoc) {
                    val baseHash = hashKey(canonicalUri).take(24)
                    val safeExt = docExt?.lowercase()
                        ?.replace(Regex("[^a-z0-9]"), "")
                        ?.take(12)
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { ".$it" }
                        ?: ".bin"
                    val docName = "${baseHash}_doc$safeExt"
                    val docDst = File(mediaDir, docName)
                    if (docDst.isFile && docDst.length() > 0L) {
                        e2eeFullDlDone.add(uuid)
                        val linked = collectLinkedKeysForVideo(canonicalUri, uuid)
                        updateVaultVideoRecordMedia(ctx, canonicalUri, docName, linked)
                        return@execute
                    }
                    val args = e2eeDsTemplateArgs?.clone() ?: return@execute
                    val ctor = e2eeDsCtor ?: return@execute
                    val openM = e2eeDsOpenMethod ?: return@execute
                    val readM = e2eeDsReadMethod ?: return@execute
                    val closeM = e2eeDsCloseMethod ?: return@execute
                    val posLenCtor = e2eeDataSpecKeyPosLenCtor
                    val uriCtor = e2eeDataSpecUriCtor
                    val targetUri = e2eeSampleUriByUuid[uuid] ?: Uri.parse(canonicalUri)
                    val spec = when {
                        posLenCtor != null -> posLenCtor.newInstance(targetUri, null, 0L, -1L)
                        uriCtor != null -> uriCtor.newInstance(targetUri)
                        else -> return@execute
                    }
                    val tempDl = File(mediaDir, "$docName.dl-${Thread.currentThread().id}")
                    dlFile = tempDl
                    if (tempDl.exists()) tempDl.delete()

                    inE2eeFullDl.set(true)
                    val openLen: Long
                    try {
                        ds = ctor.newInstance(*args)
                        openLen = (openM.invoke(ds, spec) as? Long) ?: -1L
                    } finally {
                        inE2eeFullDl.set(false)
                    }
                    if (openLen > MAX_SINGLE_MEDIA_BYTES) {
                        XposedBridge.log("$TAG: [msgr-ar] e2ee-doc-dl skip oversize uuid=${uuid.take(8)} expected=$openLen")
                        return@execute
                    }
                    val buf = ByteArray(64 * 1024)
                    var bytesRead = 0L
                    FileOutputStream(tempDl, false).use { outs ->
                        while (!Thread.currentThread().isInterrupted) {
                            val n = (readM.invoke(ds, buf, 0, buf.size) as? Int) ?: -1
                            if (n <= 0) break
                            if (bytesRead + n > MAX_SINGLE_MEDIA_BYTES) {
                                XposedBridge.log("$TAG: [msgr-ar] e2ee-doc-dl hit cap uuid=${uuid.take(8)} bytes=$bytesRead")
                                tempDl.delete()
                                return@execute
                            }
                            outs.write(buf, 0, n)
                            bytesRead += n
                        }
                    }
                    val finalLen = tempDl.length()
                    val lengthOk = finalLen > 0L && (openLen <= 0L || bytesRead >= openLen)
                    if (lengthOk) {
                        if (!tempDl.renameTo(docDst)) {
                            tempDl.copyTo(docDst, overwrite = true)
                            tempDl.delete()
                        }
                        dlFile = null
                        e2eeFullDlDone.add(uuid)
                        mirroredUriPathCache[canonicalUri] = docDst.absolutePath
                        val linked = collectLinkedKeysForVideo(canonicalUri, uuid)
                        updateVaultVideoRecordMedia(ctx, canonicalUri, docName, linked)
                        if (linked.isNotEmpty()) evictLiveCache(linked)
                        XposedBridge.log(
                            "$TAG: [msgr-ar] e2ee-doc-dl ok uuid=${uuid.take(8)} bytes=$finalLen ext=$safeExt ms=${System.currentTimeMillis() - t0}"
                        )
                    } else {
                        if (bytesRead == 0L) e2eeFullDlFailed.add(uuid)
                        XposedBridge.log(
                            "$TAG: [msgr-ar] e2ee-doc-dl incomplete uuid=${uuid.take(8)} openLen=$openLen read=$bytesRead"
                        )
                    }
                    return@execute
                }

                // Wait until ExoPlayer stops actively growing .v3.exo chunks so short videos
                // complete inside ExoPlayer for free without duplicate network traffic.
                var waitedMs = 0L
                while (waitedMs < 90_000L) {
                    val ageMs = latestExoChunkAgeMs(ctx, canonicalUri)
                    if (ageMs == null || ageMs >= 3_000L) break
                    Thread.sleep(1_500L)
                    waitedMs += 1_500L
                }

                // Assemble any contiguous prefix ExoPlayer already downloaded.
                val initialExo = tryAssembleExoVideoToVault(ctx, mediaDir, canonicalUri)
                val baseHash = hashKey(canonicalUri).take(24)
                val rawName = "${baseHash}_video.mp4"
                val playName = "${baseHash}_play.mp4"
                val rawDst = File(mediaDir, rawName)
                val playDst = File(mediaDir, playName)

                if (initialExo?.second == true) {
                    e2eeFullDlDone.add(uuid)
                    val linked = collectLinkedKeysForVideo(canonicalUri, uuid)
                    updateVaultVideoRecordMedia(ctx, canonicalUri, rawName, linked)
                    return@execute
                }

                val prevLen = if (rawDst.isFile) rawDst.length() else 0L
                val existingExpected = if (prevLen > 0L) parseMp4ExpectedEnd(rawDst) else null
                if (existingExpected != null && prevLen >= existingExpected) {
                    if (playDst.isFile) runCatching { playDst.delete() }
                    e2eeFullDlDone.add(uuid)
                    val linked = collectLinkedKeysForVideo(canonicalUri, uuid)
                    updateVaultVideoRecordMedia(ctx, canonicalUri, rawName, linked)
                    return@execute
                }
                if (prevLen >= MAX_SINGLE_MEDIA_BYTES) return@execute

                val args = e2eeDsTemplateArgs?.clone() ?: return@execute
                val ctor = e2eeDsCtor ?: return@execute
                val openM = e2eeDsOpenMethod ?: return@execute
                val readM = e2eeDsReadMethod ?: return@execute
                val closeM = e2eeDsCloseMethod ?: return@execute
                val posLenCtor = e2eeDataSpecKeyPosLenCtor
                val uriCtor = e2eeDataSpecUriCtor

                val sampleUri = e2eeSampleUriByUuid[uuid]
                val targetUri = sampleUri ?: Uri.parse(canonicalUri)

                // Guard against opening an unvalidated offset if no prefix or no pos/len ctor.
                val startOff = if (posLenCtor != null && prevLen >= 128_000L) prevLen else 0L
                val spec = when {
                    posLenCtor != null -> posLenCtor.newInstance(targetUri, null, startOff, -1L)
                    uriCtor != null -> uriCtor.newInstance(targetUri)
                    else -> return@execute
                }

                val tempDl = File(mediaDir, "$rawName.dl-${Thread.currentThread().id}")
                dlFile = tempDl
                if (startOff > 0L) {
                    rawDst.inputStream().use { ins ->
                        FileOutputStream(tempDl, false).use { outs ->
                            ins.copyTo(outs, 64 * 1024)
                        }
                    }
                } else {
                    if (tempDl.exists()) tempDl.delete()
                }

                inE2eeFullDl.set(true)
                val openLen: Long
                try {
                    ds = ctor.newInstance(*args)
                    openLen = (openM.invoke(ds, spec) as? Long) ?: -1L
                } finally {
                    inE2eeFullDl.set(false)
                }

                val openExpected = if (openLen > 0L) startOff + openLen else -1L
                val totalExpected = when {
                    openExpected > 0L -> openExpected
                    existingExpected != null && existingExpected > 0L -> existingExpected
                    else -> -1L
                }
                if (totalExpected > MAX_SINGLE_MEDIA_BYTES) {
                    XposedBridge.log("$TAG: [msgr-ar] e2ee-full-dl skip oversize uuid=${uuid.take(8)} expected=$totalExpected")
                    return@execute
                }

                val buf = ByteArray(64 * 1024)
                var bytesRead = 0L
                var totalWritten = startOff
                FileOutputStream(tempDl, startOff > 0L).use { outs ->
                    while (!Thread.currentThread().isInterrupted) {
                        val n = (readM.invoke(ds, buf, 0, buf.size) as? Int) ?: -1
                        if (n <= 0) break
                        if (totalWritten + n > MAX_SINGLE_MEDIA_BYTES) {
                            XposedBridge.log("$TAG: [msgr-ar] e2ee-full-dl hit cap uuid=${uuid.take(8)} bytes=$totalWritten")
                            break
                        }
                        outs.write(buf, 0, n)
                        bytesRead += n
                        totalWritten += n
                    }
                }

                val finalLen = tempDl.length()
                val parsedExpected = if (finalLen >= 128_000L) parseMp4ExpectedEnd(tempDl) else null
                val effectiveExpected = parsedExpected ?: totalExpected.takeIf { it > 0L }
                val isComplete = (effectiveExpected != null && finalLen >= effectiveExpected) ||
                    (openLen > 0L && bytesRead >= openLen)

                if (finalLen > prevLen && finalLen > 0L) {
                    val lock = exoAssemblyLocks.computeIfAbsent(baseHash) { Any() }
                    synchronized(lock) {
                        if (!tempDl.renameTo(rawDst)) {
                            tempDl.copyTo(rawDst, overwrite = true)
                            tempDl.delete()
                        }
                        exoDirLastSig.remove(canonicalUri)
                        if (isComplete) {
                            if (playDst.isFile) runCatching { playDst.delete() }
                        } else if (rawDst.length() >= 128_000L) {
                            clampPartialMp4(rawDst, playDst)
                        }
                    }
                    dlFile = null
                    val elapsed = System.currentTimeMillis() - t0
                    val linked = collectLinkedKeysForVideo(canonicalUri, uuid)
                    if (isComplete) {
                        e2eeFullDlDone.add(uuid)
                        mirroredUriPathCache[canonicalUri] = rawDst.absolutePath
                        updateVaultVideoRecordMedia(ctx, canonicalUri, rawName, linked)
                        if (linked.isNotEmpty()) evictLiveCache(linked)
                        XposedBridge.log(
                            "$TAG: [msgr-ar] e2ee-full-dl ok uuid=${uuid.take(8)} start=$startOff bytes=$finalLen/$effectiveExpected ms=$elapsed full=true"
                        )
                    } else {
                        val playExists = playDst.isFile && playDst.length() == rawDst.length()
                        val useName = if (playExists) playName else rawName
                        if (linked.isNotEmpty()) {
                            updateVaultVideoRecordMedia(ctx, canonicalUri, useName, linked)
                            evictLiveCache(linked)
                        }
                        if (bytesRead == 0L) e2eeFullDlFailed.add(uuid)
                        XposedBridge.log(
                            "$TAG: [msgr-ar] e2ee-full-dl partial uuid=${uuid.take(8)} start=$startOff read=$bytesRead bytes=$finalLen/$effectiveExpected ms=$elapsed"
                        )
                    }
                } else {
                    if (bytesRead == 0L) e2eeFullDlFailed.add(uuid)
                    XposedBridge.log(
                        "$TAG: [msgr-ar] e2ee-full-dl no-growth uuid=${uuid.take(8)} start=$startOff openLen=$openLen read=$bytesRead prev=$prevLen"
                    )
                }
            } catch (t: Throwable) {
                val cause = if (t is InvocationTargetException) (t.targetException ?: t) else t
                e2eeFullDlFailed.add(uuid)
                XposedBridge.log(
                    "$TAG: [msgr-ar] e2ee-full-dl err uuid=${uuid.take(8)} err=${cause.javaClass.simpleName}:${cause.message?.take(120)}"
                )
            } finally {
                val closeM = e2eeDsCloseMethod
                if (ds != null && closeM != null) {
                    runCatching { closeM.invoke(ds) }
                }
                dlFile?.let { if (it.exists()) runCatching { it.delete() } }
                e2eeFullDlInFlight.remove(uuid)
            }
        }
    }, delayMs, TimeUnit.MILLISECONDS)
}

internal fun MessengerAntiRecall.collectLinkedKeysForVideo(canonicalUri: String, uuid: String): List<String> {
    val out = LinkedHashSet<String>()
    videoUriToCacheKeys[canonicalUri]?.let(out::addAll)
    docUriToCacheKeys[canonicalUri]?.let(out::addAll)
    e2eeUriToCacheKeys[uuid]?.let(out::addAll)
    return out.toList()
}
