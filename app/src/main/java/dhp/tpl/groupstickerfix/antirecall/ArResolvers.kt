package dhp.tpl.groupstickerfix

import android.net.Uri
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Pure-DexKit resolvers for Messenger Anti-Recall message list getters, models, adapter, poison metadata, and deleted flags.
 */
// ------------------------------------------------------------------------------------------
// Pure-DexKit Resolution
// ------------------------------------------------------------------------------------------

internal fun MessengerAntiRecall.findFallbackBuilder(bridge: org.luckypray.dexkit.DexKitBridge): MethodData? {
    return bridge.findMethod(
        FindMethod.create().matcher(
            MethodMatcher.create().usingStrings(
                "Got unknown message in prod build",
                "isUnsent",
                "messageContentType",
                "messageContentSubtype",
            )
        )
    ).firstOrNull { md ->
        md.paramCount == 8 && md.paramTypeNames.size == 8
    }
}

internal fun MessengerAntiRecall.findAttachmentDispatcher(
    bridge: org.luckypray.dexkit.DexKitBridge,
    attachmentListIface: String,
    messageListIface: String,
    msgBuilderBase: String,
): MethodData? {
    return bridge.findMethod(
        FindMethod.create().matcher(
            MethodMatcher.create()
                .paramCount(8)
                .returnType(msgBuilderBase)
        )
    ).firstOrNull { md ->
        val p = md.paramTypeNames
        p.size == 8 &&
            p[0] == attachmentListIface &&
            p[1] == messageListIface &&
            md.invokes.any { inv ->
                val ip = inv.paramTypeNames
                ip.size == 8 &&
                    ip[0] == attachmentListIface &&
                    ip[1] == messageListIface &&
                    inv.returnTypeName == msgBuilderBase
            }
    }
}

internal fun MessengerAntiRecall.findAdapterMethodData(bridge: org.luckypray.dexkit.DexKitBridge): MethodData? {
    val adapterCls = bridge.findClass(
        FindClass.create().matcher(
            ClassMatcher.create().usingStrings("MailboxMessagesAdapter", "MailboxMessageListAdapter.adapt")
        )
    ).firstOrNull() ?: return null
    return bridge.findMethod(
        FindMethod.create().matcher(
            MethodMatcher.create()
                .declaredClass(adapterCls.name)
                .paramCount(8)
        )
    ).firstOrNull { md ->
        val p = md.paramTypeNames
        Modifier.isStatic(md.modifiers) &&
            p.size == 8 &&
            p[1] == CAPABILITIES &&
            p[2] == adapterCls.name &&
            p[6] == "int" &&
            p[7] == "int"
    }
}

internal fun MessengerAntiRecall.resolveIsUnsentMethods(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
): List<Method>? {
    return try {
        Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_ar_is_unsent_v1") { bridge ->
            val fallback = findFallbackBuilder(bridge) ?: return@resolve null
            val attachmentListIface = fallback.paramTypeNames[0]
            val messageListIface = fallback.paramTypeNames[1]
            val msgBuilderBase = fallback.returnTypeName
            val dispatcher = findAttachmentDispatcher(bridge, attachmentListIface, messageListIface, msgBuilderBase)
                ?: return@resolve null

            val fallbackBools = fallback.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "boolean" }
                .map { it.name }.toSet()
            val dispatchBools = dispatcher.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "boolean" }
                .map { it.name }.toSet()
            val isUnsentName = (fallbackBools intersect dispatchBools).singleOrNull() ?: return@resolve null

            val implClasses = bridge.findClass(
                FindClass.create().matcher(
                    ClassMatcher.create().addInterface(messageListIface)
                )
            )
            val out = mutableListOf<MethodData>()
            for (cls in implClasses) {
                val m = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .declaredClass(cls.name)
                            .name(isUnsentName)
                            .paramTypes(Int::class.javaPrimitiveType!!)
                            .returnType(Boolean::class.javaPrimitiveType!!)
                    )
                )
                out.addAll(m)
            }
            out.distinctBy { it.descriptor }.ifEmpty { null }
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolveIsUnsentMethods failed: $t")
        null
    }
}

internal fun MessengerAntiRecall.resolveCoreGetters(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
    try {
        val methods = Resolver.resolve(lp, modulePath, 4, "msgr_ar_core_getters_v1") { bridge ->
            val fallback = findFallbackBuilder(bridge) ?: return@resolve null
            val attachmentListIface = fallback.paramTypeNames[0]
            val messageListIface = fallback.paramTypeNames[1]
            val msgBuilderBase = fallback.returnTypeName
            val dispatcher = findAttachmentDispatcher(bridge, attachmentListIface, messageListIface, msgBuilderBase)
                ?: return@resolve null

            val fallbackBools = fallback.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "boolean" }
                .map { it.name }.toSet()
            val dispatchBools = dispatcher.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "boolean" }
                .map { it.name }.toSet()
            val isUnsentName = (fallbackBools intersect dispatchBools).singleOrNull() ?: return@resolve null
            val hasAttachName = (dispatchBools - isUnsentName).firstOrNull() ?: return@resolve null

            // text(int) -> String from TextMessage builder (4-arg method returning TextBuilder)
            val textMsgCls = bridge.findClass(
                FindClass.create().matcher(ClassMatcher.create().usingStrings("[TextMessage text="))
            ).firstOrNull() ?: return@resolve null
            val textCtor = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().declaredClass(textMsgCls.name).name("<init>").paramCount(1)
                )
            ).firstOrNull() ?: return@resolve null
            val textBuilderName = textCtor.paramTypeNames.firstOrNull() ?: return@resolve null
            val textHelper = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().returnType(textBuilderName).paramCount(4)
                )
            ).firstOrNull { it.paramTypeNames.firstOrNull() == messageListIface } ?: return@resolve null
            val textName = textHelper.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "java.lang.String" }
                .map { it.name }.distinct().singleOrNull() ?: return@resolve null

            val stickerIdName = fallback.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "java.lang.Long" }
                .map { it.name }.distinct().singleOrNull() ?: return@resolve null
            val senderIdName = fallback.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "long" }
                .map { it.name }.distinct().singleOrNull() ?: return@resolve null

            fun ifaceMethod(name: String, ret: String): MethodData? = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(messageListIface)
                        .name(name)
                        .paramTypes(Int::class.javaPrimitiveType!!)
                        .returnType(ret)
                )
            ).firstOrNull()

            val mText = ifaceMethod(textName, "java.lang.String") ?: return@resolve null
            val mAttach = ifaceMethod(hasAttachName, "boolean") ?: return@resolve null
            val mSticker = ifaceMethod(stickerIdName, "java.lang.Long") ?: return@resolve null
            val mSender = ifaceMethod(senderIdName, "long") ?: return@resolve null
            listOf(mText, mAttach, mSticker, mSender)
        }
        if (methods != null && methods.size == 4) {
            textMethod = methods[0]
            hasAttachmentsMethod = methods[1]
            stickerIdMethod = methods[2]
            senderIdMethod = methods[3]
            XposedBridge.log("$TAG: [msgr-ar] core getters resolved (text=${methods[0].name}, attach=${methods[1].name}, sticker=${methods[2].name}, sender=${methods[3].name})")
        } else {
            PatchMonitor.reportFailure("Messenger Anti-Recall (row getters)", Prefs.MESSENGER_ANTI_RECALL)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolveCoreGetters failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (row getters)", Prefs.MESSENGER_ANTI_RECALL)
    }
}

internal fun MessengerAntiRecall.resolveContentTypeGetters(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
    try {
        val methods = Resolver.resolve(lp, modulePath, 2, "msgr_ar_ctype_v1") { bridge ->
            val fallback = findFallbackBuilder(bridge) ?: return@resolve null
            val messageListIface = fallback.paramTypeNames[1]
            val msgBuilderBase = fallback.returnTypeName

            val cTypeCaller = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .paramCount(8)
                        .returnType(msgBuilderBase)
                        .usingStrings("Could not find learn more CTA in String")
                )
            ).firstOrNull { it.paramTypeNames.getOrNull(1) == messageListIface } ?: return@resolve null
            val cTypeName = cTypeCaller.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "int" }
                .map { it.name }.distinct().singleOrNull() ?: return@resolve null

            val cSubCaller = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .paramCount(8)
                        .returnType(msgBuilderBase)
                        .usingNumbers(0x2f)
                )
            ).firstOrNull { md ->
                md.paramTypeNames.getOrNull(1) == messageListIface &&
                    md.invokes.count { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "int" } == 1
            } ?: return@resolve null
            val cSubName = cSubCaller.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "int" }
                .map { it.name }.distinct().singleOrNull() ?: return@resolve null

            val mType = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(messageListIface)
                        .name(cTypeName)
                        .paramTypes(Int::class.javaPrimitiveType!!)
                        .returnType(Int::class.javaPrimitiveType!!)
                )
            ).firstOrNull() ?: return@resolve null
            val mSub = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(messageListIface)
                        .name(cSubName)
                        .paramTypes(Int::class.javaPrimitiveType!!)
                        .returnType(Int::class.javaPrimitiveType!!)
                )
            ).firstOrNull() ?: return@resolve null
            listOf(mType, mSub)
        }
        if (methods != null && methods.size == 2) {
            contentTypeMethod = methods[0]
            contentSubtypeMethod = methods[1]
            XposedBridge.log("$TAG: [msgr-ar] contentType getters resolved (${methods[0].name}/${methods[1].name})")
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolveContentTypeGetters failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (content types)", Prefs.MESSENGER_ANTI_RECALL)
    }
}

internal fun MessengerAntiRecall.resolveIdGetters(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
    try {
        val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_ar_ids_v1") { bridge ->
            val fallback = findFallbackBuilder(bridge) ?: return@resolve null
            val messageListIface = fallback.paramTypeNames[1]
            val msgBuilderBase = fallback.returnTypeName
            val audioMsgCls = bridge.findClass(
                FindClass.create().matcher(ClassMatcher.create().usingStrings("[AudioMessage uri="))
            ).firstOrNull() ?: return@resolve null
            val audioCtor = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().declaredClass(audioMsgCls.name).name("<init>").paramCount(1)
                )
            ).firstOrNull() ?: return@resolve null
            val audioBuilderName = audioCtor.paramTypeNames.firstOrNull() ?: return@resolve null
            val audioBuilderMethod = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .paramCount(8)
                        .returnType(msgBuilderBase)
                        .addInvoke {
                            declaredClass(audioBuilderName)
                            name("<init>")
                        }
                )
            ).firstOrNull { it.paramTypeNames.getOrNull(1) == messageListIface } ?: return@resolve null

            val idNames = audioBuilderMethod.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "java.lang.String" }
                .map { it.name }.distinct()
            val out = mutableListOf<MethodData>()
            for (name in idNames) {
                bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .declaredClass(messageListIface)
                            .name(name)
                            .paramTypes(Int::class.javaPrimitiveType!!)
                            .returnType(String::class.java)
                    )
                ).firstOrNull()?.let(out::add)
            }
            out.ifEmpty { null }
        }
        if (!methods.isNullOrEmpty()) {
            id1Method = methods.getOrNull(0)
            id2Method = methods.getOrNull(1)
            XposedBridge.log("$TAG: [msgr-ar] id getters resolved (${methods.joinToString { it.name }})")
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolveIdGetters failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (message IDs)", Prefs.MESSENGER_ANTI_RECALL)
    }
}

internal fun MessengerAntiRecall.resolveTimestampGetter(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
    try {
        val senderName = senderIdMethod?.name
        val methods = Resolver.resolve(lp, modulePath, 1, "msgr_ar_ts_v1") { bridge ->
            val fallback = findFallbackBuilder(bridge) ?: return@resolve null
            val messageListIface = fallback.paramTypeNames[1]
            val adapter = findAdapterMethodData(bridge) ?: return@resolve null
            val helperRef = adapter.invokes.firstOrNull { inv ->
                val p = inv.paramTypeNames
                p.size == 8 && p[0] == FB_USER_SESSION && p[1] == messageListIface
            } ?: return@resolve null
            val helper = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(helperRef.declaredClassName)
                        .name(helperRef.name)
                        .paramCount(8)
                )
            ).firstOrNull() ?: return@resolve null
            val longCounts = helper.invokes
                .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "long" && it.name != senderName }
                .groupingBy { it.name }.eachCount()
            val tsName = longCounts.maxByOrNull { it.value }?.key ?: return@resolve null
            val mTs = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(messageListIface)
                        .name(tsName)
                        .paramTypes(Int::class.javaPrimitiveType!!)
                        .returnType(Long::class.javaPrimitiveType!!)
                )
            ).firstOrNull() ?: return@resolve null
            listOf(mTs)
        }
        if (!methods.isNullOrEmpty()) {
            timestampMethod = methods[0]
            XposedBridge.log("$TAG: [msgr-ar] timestamp getter resolved (${methods[0].name})")
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolveTimestampGetter failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (timestamps)", Prefs.MESSENGER_ANTI_RECALL)
    }
}

internal fun MessengerAntiRecall.resolveAdapterMethod(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
): List<Method>? {
    return try {
        Resolver.resolve(lp, modulePath, 1, "msgr_ar_adapter_v1") { bridge ->
            val md = findAdapterMethodData(bridge) ?: return@resolve null
            listOf(md)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolveAdapterMethod failed: $t")
        null
    }
}

internal fun MessengerAntiRecall.resolveMessageModels(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
    cl: ClassLoader,
) {
    val anchors = listOf(
        TYPE_OTHER to "[TombstoneMessage snippet=",
        TYPE_TEXT to "[TextMessage text=",
        TYPE_PHOTO to "[PhotoMessage photoCount=",
        TYPE_VIDEO to "[VideoMessage videoAttachment=",
        TYPE_AUDIO to "[AudioMessage uri=",
        TYPE_STICKER to "[StickerMessage stickerId=",
        TYPE_STICKER_ASSET to "[StickerAssetMessage photoUri=",
        TYPE_XMA to "[XmaMessage title=",
    )
    try {
        val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_ar_models_v1") { bridge ->
            val out = mutableListOf<MethodData>()
            for ((_, marker) in anchors) {
                val m = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .name("toString")
                            .paramCount(0)
                            .returnType(String::class.java)
                            .usingStrings(marker)
                    )
                ).firstOrNull()
                if (m != null) out.add(m)
            }
            out.distinctBy { it.descriptor }.ifEmpty { null }
        }.orEmpty()

        // Probe which class corresponds to which type via each class's unique toString marker?
        // Safer: map by finding which marker matches each resolved class's superclass/fields.
        for (m in methods) {
            val cls = m.declaringClass
            val info = buildModelInfo(cls)
            when {
                info != null && hasFieldOfTypeName(info.msgCls, VIDEO_CLS) -> videoModel = info
                info != null && hasFieldOfTypeName(info.msgCls, WAVEFORM_CLS) -> audioModel = info
                info != null && hasFieldOfTypeName(info.msgCls, STICKER_CLS) -> stickerModel = info
                info != null && hasFieldOfTypeName(info.msgCls, PHOTO_CLS) -> stickerAssetModel = info
                hasCharSequenceField(cls) && cls.declaredFields.any { it.type == Int::class.javaPrimitiveType } &&
                    cls.declaredFields.any { it.type == Boolean::class.javaPrimitiveType } &&
                    cls.declaredFields.count { it.type == String::class.java } == 1 -> {
                    if (textModel == null && info != null) textModel = info
                }
                cls.declaredFields.count { it.type == Boolean::class.javaPrimitiveType } == 2 &&
                    cls.declaredFields.count { it.type == String::class.java } == 1 &&
                    !hasCharSequenceField(cls) -> {
                    tombstoneCls = cls
                }
                cls.declaredFields.any { it.type.name == IMMUTABLE_LIST } -> {
                    if (photoModel == null && info != null) photoModel = info
                }
                cls.declaredFields.count { it.type == String::class.java } >= 5 -> {
                    if (xmaModel == null && info != null) xmaModel = info
                }
            }
        }

        // Refine Photo vs Doc vs Tombstone vs Text (and any missed model) via DexKit per-anchor cache if needed
        if (tombstoneCls == null || textModel == null || photoModel == null ||
            videoModel == null || audioModel == null || stickerModel == null ||
            stickerAssetModel == null || xmaModel == null
        ) {
            resolveModelAnchorsIndividually(lp, modulePath)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolveMessageModels failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (message models)", Prefs.MESSENGER_ANTI_RECALL)
    }

    // Resolve DocMessage via Doc.<init> caller
    try {
        val docMethods = Resolver.resolve(lp, modulePath, 1, "msgr_ar_doc_model_v1") { bridge ->
            val fallback = findFallbackBuilder(bridge) ?: return@resolve null
            val msgBuilderBase = fallback.returnTypeName
            val docBuilderMethod = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .paramCount(8)
                        .returnType(msgBuilderBase)
                        .addInvoke {
                            declaredClass(DOC_CLS)
                            name("<init>")
                        }
                )
            ).firstOrNull() ?: return@resolve null
            val docBuilderClsName = docBuilderMethod.invokes
                .firstOrNull { it.name == "<init>" && it.paramTypeNames.isEmpty() && it.declaredClassName != DOC_CLS }
                ?.declaredClassName ?: return@resolve null
            val docMsgCtor = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .name("<init>")
                        .paramTypes(docBuilderClsName)
                )
            ).firstOrNull() ?: return@resolve null
            val toStr = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(docMsgCtor.declaredClassName)
                        .name("toString")
                        .paramCount(0)
                )
            ).firstOrNull() ?: return@resolve null
            listOf(toStr)
        }
        docMethods?.firstOrNull()?.declaringClass?.let { cls ->
            docModel = buildModelInfo(cls, TYPE_DOC)
            XposedBridge.log("$TAG: [msgr-ar] DocMessage resolved -> ${cls.name}")
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolveDocModel failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (doc model)", Prefs.MESSENGER_ANTI_RECALL)
    }

    // Cache base message/builder reflection handles and ImmutableList.copyOf
    immutableListCopyOf = runCatching {
        val ilCls = Class.forName(IMMUTABLE_LIST, false, cl)
        ilCls.getMethod("copyOf", Collection::class.java)
    }.getOrNull()

    val sampleModel = textModel ?: photoModel ?: videoModel ?: audioModel ?: docModel
    val sampleCls = sampleModel?.msgCls ?: tombstoneCls
    if (sampleCls != null) {
        val bMsg = if (photoModel?.msgCls == sampleCls || stickerModel?.msgCls == sampleCls || stickerAssetModel?.msgCls == sampleCls) {
            sampleCls.superclass?.superclass
        } else {
            sampleCls.superclass
        }
        val actualBase = textModel?.msgCls?.superclass ?: tombstoneCls?.superclass ?: bMsg
        baseMsgCls = actualBase
        if (actualBase != null) {
            baseMsgMapField = firstField(actualBase) { Map::class.java.isAssignableFrom(it.type) }
            getIdMethod = actualBase.declaredMethods.firstOrNull { m ->
                m.name == "getId" && m.parameterCount == 0 && m.returnType == String::class.java
            }?.apply { runCatching { isAccessible = true } }
            offlineIdMethod = actualBase.declaredMethods.firstOrNull { m ->
                !Modifier.isStatic(m.modifiers) &&
                    m.parameterCount == 0 &&
                    m.returnType == String::class.java &&
                    m.name != "getId" &&
                    m.name != "getLoggingId" &&
                    m.name != "toString"
            }?.apply { runCatching { isAccessible = true } }
        }
    }
    val bBuilder = textModel?.builderCls?.superclass ?: videoModel?.builderCls?.superclass ?: audioModel?.builderCls?.superclass
    baseBuilderCls = bBuilder
    if (bBuilder != null && baseMsgCls != null) {
        toBuilderMethod = baseMsgCls!!.declaredMethods.firstOrNull { m ->
            m.parameterCount == 0 && m.returnType == bBuilder && !Modifier.isStatic(m.modifiers)
        }
        baseBuilderBuildMethod = bBuilder.declaredMethods.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.parameterCount == 0 &&
                !m.returnType.isPrimitive &&
                m.returnType != Void.TYPE &&
                m.returnType != Any::class.java &&
                m.returnType.isAssignableFrom(baseMsgCls!!)
        }?.apply { runCatching { isAccessible = true } }
        baseBuilderFields = bBuilder.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && !Modifier.isFinal(it.modifiers) }
            .onEach { runCatching { it.isAccessible = true } }
        baseBuilderMapFields = baseBuilderFields
            .filter { Map::class.java.isAssignableFrom(it.type) }
    }

    // Map structural payload fields on each model & builder
    textModel?.let { m ->
        textMsgCharField = firstField(m.msgCls) { it.type == CharSequence::class.java }
        textBuilderCharField = firstField(m.builderCls) { it.type == CharSequence::class.java }
        textMsgIntField = firstField(m.msgCls) { it.type == Int::class.javaPrimitiveType }
        textBuilderIntField = firstField(m.builderCls) { it.type == Int::class.javaPrimitiveType }
        textMsgBoolField = firstField(m.msgCls) { it.type == Boolean::class.javaPrimitiveType }
        textBuilderBoolField = firstField(m.builderCls) { it.type == Boolean::class.javaPrimitiveType }
    }
    photoModel?.let { m ->
        photoMsgListField = firstField(m.msgCls) { List::class.java.isAssignableFrom(it.type) }
        photoBuilderListField = firstField(m.builderCls) { List::class.java.isAssignableFrom(it.type) }
    }
    videoModel?.let { m ->
        videoMsgField = firstField(m.msgCls) { it.type.name == VIDEO_CLS }
        videoBuilderField = firstField(m.builderCls) { it.type.name == VIDEO_CLS }
    }
    audioModel?.let { m ->
        audioMsgUriField = firstField(m.msgCls) { it.type == Uri::class.java }
        audioMsgDurField = firstField(m.msgCls) { it.type == Long::class.javaPrimitiveType }
        audioMsgWaveField = firstField(m.msgCls) { it.type.name == WAVEFORM_CLS }
        audioBuilderUriField = firstField(m.builderCls) { it.type == Uri::class.java }
        audioBuilderDurField = firstField(m.builderCls) { it.type == Long::class.javaPrimitiveType }
        audioBuilderWaveField = firstField(m.builderCls) { it.type.name == WAVEFORM_CLS }
    }
    docModel?.let { m ->
        docMsgListField = firstField(m.msgCls) { List::class.java.isAssignableFrom(it.type) }
        docBuilderListField = firstField(m.builderCls) { List::class.java.isAssignableFrom(it.type) }
    }
    stickerModel?.let { m ->
        stickerMsgField = firstField(m.msgCls) { it.type.name == STICKER_CLS }
        stickerBuilderField = firstField(m.builderCls) { it.type.name == STICKER_CLS }
        stickerMsgStrFields = m.msgCls.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .sortedBy { it.name }
            .onEach { runCatching { it.isAccessible = true } }
        stickerBuilderStrFields = m.builderCls.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .sortedBy { it.name }
            .onEach { runCatching { it.isAccessible = true } }
        stickerMsgBoolField = firstField(m.msgCls) { it.type == Boolean::class.javaObjectType }
        stickerBuilderBoolField = firstField(m.builderCls) { it.type == Boolean::class.javaObjectType }
        stickerMsgSuperStrField = m.msgCls.superclass
            ?.takeIf { it != baseMsgCls }
            ?.let { firstField(it) { f -> f.type == String::class.java } }
        stickerBuilderSuperStrField = m.builderCls.superclass
            ?.takeIf { it != baseBuilderCls }
            ?.let { firstField(it) { f -> f.type == String::class.java } }
    }
    stickerAssetModel?.let { m ->
        stickerAssetMsgPhotoField = firstField(m.msgCls) { it.type.name == PHOTO_CLS }
        stickerAssetBuilderPhotoField = firstField(m.builderCls) { it.type.name == PHOTO_CLS }
        stickerAssetMsgStrField = firstField(m.msgCls) { it.type == String::class.java }
        stickerAssetBuilderStrField = firstField(m.builderCls) { it.type == String::class.java }
    }

    XposedBridge.log(
        "$TAG: [msgr-ar] models: tombstone=${tombstoneCls?.name} text=${textModel?.msgCls?.name} " +
            "photo=${photoModel?.msgCls?.name} video=${videoModel?.msgCls?.name} " +
            "audio=${audioModel?.msgCls?.name} doc=${docModel?.msgCls?.name} " +
            "sticker=${stickerModel?.msgCls?.name} stickerAsset=${stickerAssetModel?.msgCls?.name}"
    )
}

internal fun MessengerAntiRecall.resolveModelAnchorsIndividually(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
) {
    fun resolveOne(cache: String, marker: String): Class<*>? = runCatching {
        Resolver.resolve(lp, modulePath, 1, cache) { bridge ->
            val m = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .name("toString")
                        .paramCount(0)
                        .returnType(String::class.java)
                        .usingStrings(marker)
                )
            ).firstOrNull() ?: return@resolve null
            listOf(m)
        }?.firstOrNull()?.declaringClass
    }.getOrNull()

    if (tombstoneCls == null) tombstoneCls = resolveOne("msgr_ar_m_tomb_v1", "[TombstoneMessage snippet=")
    if (textModel == null) resolveOne("msgr_ar_m_text_v1", "[TextMessage text=")?.let { textModel = buildModelInfo(it, TYPE_TEXT) }
    if (photoModel == null) resolveOne("msgr_ar_m_photo_v1", "[PhotoMessage photoCount=")?.let { photoModel = buildModelInfo(it, TYPE_PHOTO) }
    if (videoModel == null) resolveOne("msgr_ar_m_video_v1", "[VideoMessage videoAttachment=")?.let { videoModel = buildModelInfo(it, TYPE_VIDEO) }
    if (audioModel == null) resolveOne("msgr_ar_m_audio_v1", "[AudioMessage uri=")?.let { audioModel = buildModelInfo(it, TYPE_AUDIO) }
    if (stickerModel == null) resolveOne("msgr_ar_m_sticker_v1", "[StickerMessage stickerId=")?.let { stickerModel = buildModelInfo(it, TYPE_STICKER) }
    if (stickerAssetModel == null) resolveOne("msgr_ar_m_stkasset_v1", "[StickerAssetMessage photoUri=")?.let { stickerAssetModel = buildModelInfo(it, TYPE_STICKER_ASSET) }
    if (xmaModel == null) resolveOne("msgr_ar_m_xma_v1", "[XmaMessage title=")?.let { xmaModel = buildModelInfo(it, TYPE_XMA) }
}

internal fun MessengerAntiRecall.buildModelInfo(cls: Class<*>, forcedType: String? = null): ModelInfo? {
    val ctor = cls.declaredConstructors.firstOrNull { it.parameterCount == 1 } ?: return null
    val builderCls = ctor.parameterTypes[0]
    val noArgCtor = runCatching { builderCls.getDeclaredConstructor().apply { isAccessible = true } }.getOrNull()
    val buildMethod = builderCls.declaredMethods.firstOrNull { m ->
        m.parameterCount == 0 && !Modifier.isStatic(m.modifiers) &&
            !m.returnType.isPrimitive && m.returnType != Void.TYPE && m.returnType.isAssignableFrom(cls)
    }?.apply { runCatching { isAccessible = true } }
    val typeName = forcedType ?: when {
        hasFieldOfTypeName(cls, VIDEO_CLS) -> TYPE_VIDEO
        hasFieldOfTypeName(cls, WAVEFORM_CLS) -> TYPE_AUDIO
        hasFieldOfTypeName(cls, STICKER_CLS) -> TYPE_STICKER
        hasFieldOfTypeName(cls, PHOTO_CLS) -> TYPE_STICKER_ASSET
        hasCharSequenceField(cls) -> TYPE_TEXT
        cls.declaredFields.any { it.type.name == IMMUTABLE_LIST } -> TYPE_PHOTO
        cls.declaredFields.count { it.type == String::class.java } >= 5 -> TYPE_XMA
        else -> TYPE_OTHER
    }
    return ModelInfo(typeName, cls, builderCls, noArgCtor, buildMethod)
}

internal fun MessengerAntiRecall.hasFieldOfTypeName(cls: Class<*>, typeName: String): Boolean =
    cls.declaredFields.any { !Modifier.isStatic(it.modifiers) && it.type.name == typeName }

internal fun MessengerAntiRecall.hasCharSequenceField(cls: Class<*>): Boolean =
    cls.declaredFields.any { !Modifier.isStatic(it.modifiers) && it.type == CharSequence::class.java }

internal fun MessengerAntiRecall.firstField(cls: Class<*>, predicate: (Field) -> Boolean): Field? =
    cls.declaredFields.firstOrNull { !Modifier.isStatic(it.modifiers) && predicate(it) }
        ?.apply { runCatching { isAccessible = true } }

internal fun MessengerAntiRecall.resolvePoisonMetadataKeys(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
    isUnsentNameHint: String?,
) {
    try {
        val cSubName = contentSubtypeMethod?.name
        val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_ar_poison_meta_v2") { bridge ->
            val fallback = findFallbackBuilder(bridge) ?: return@resolve null
            val attachmentListIface = fallback.paramTypeNames[0]
            val messageListIface = fallback.paramTypeNames[1]
            val msgBuilderBase = fallback.returnTypeName
            val isUnsentName = isUnsentNameHint ?: run {
                val dispatcher = findAttachmentDispatcher(bridge, attachmentListIface, messageListIface, msgBuilderBase)
                    ?: return@run null
                val fallbackBools = fallback.invokes
                    .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "boolean" }
                    .map { it.name }.toSet()
                val dispatchBools = dispatcher.invokes
                    .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "boolean" }
                    .map { it.name }.toSet()
                (fallbackBools intersect dispatchBools).singleOrNull()
            }

            val out = mutableListOf<MethodData>()
            var unsentMeta: MethodData? = null
            if (isUnsentName != null) {
                unsentMeta = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .paramCount(8)
                            .addInvoke {
                                declaredClass(messageListIface)
                                name(isUnsentName)
                            }
                    )
                ).firstOrNull { md ->
                    md.returnTypeName != msgBuilderBase &&
                        md.paramTypeNames.getOrNull(1) == messageListIface &&
                        md.paramTypeNames.getOrNull(6) != "int" &&
                        md.paramTypeNames.getOrNull(7) == "int" &&
                        md.invokes.count { it.declaredClassName == messageListIface } == 1
                }
                if (unsentMeta != null) out.add(unsentMeta)
            }
            if (cSubName != null) {
                val uMeta = unsentMeta
                val deletedMeta = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .paramCount(8)
                            .addInvoke {
                                declaredClass(messageListIface)
                                name(cSubName)
                            }
                    )
                ).firstOrNull { md ->
                    md.returnTypeName != msgBuilderBase &&
                        md.paramTypeNames.getOrNull(1) == messageListIface &&
                        md.paramTypeNames.getOrNull(6) != "int" &&
                        md.paramTypeNames.getOrNull(7) == "int" &&
                        (uMeta == null || (md.returnTypeName == uMeta.returnTypeName && md.name == uMeta.name)) &&
                        md.invokes.count {
                            it.declaredClassName == messageListIface &&
                                it.paramTypeNames == listOf("int") &&
                                it.returnTypeName == "boolean"
                        } == 2
                }
                if (deletedMeta != null) out.add(deletedMeta)
            }
            out.distinctBy { it.descriptor }.ifEmpty { null }
        }

        if (!methods.isNullOrEmpty()) {
            fun extractKey(m: Method): Any? = runCatching {
                val cls = m.declaringClass
                val inst = runCatching {
                    cls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                }.getOrNull() ?: cls.declaredFields.firstOrNull { f ->
                    Modifier.isStatic(f.modifiers) && f.type == cls
                }?.apply { isAccessible = true }?.get(null) ?: return@runCatching null
                val keyGetter = cls.declaredMethods.firstOrNull { km ->
                    !Modifier.isStatic(km.modifiers) &&
                        km.parameterCount == 0 &&
                        !km.returnType.isPrimitive &&
                        km.returnType != Void.TYPE &&
                        km.returnType != Any::class.java &&
                        km.returnType != Integer::class.java &&
                        km.returnType != String::class.java
                }?.apply { runCatching { isAccessible = true } } ?: return@runCatching null
                keyGetter.invoke(inst)
            }.getOrNull()

            if (methods.size >= 1) unsentMetaKey = extractKey(methods[0])
            if (methods.size >= 2) deletedMetaKey = extractKey(methods[1])
            XposedBridge.log(
                "$TAG: [msgr-ar] resolved poison metadata keys (unsent=${unsentMetaKey != null}, deleted=${deletedMetaKey != null})"
            )
        } else {
            XposedBridge.log("$TAG: [msgr-ar] poison metadata extractors not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (metadata)", Prefs.MESSENGER_ANTI_RECALL)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolvePoisonMetadataKeys failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (metadata)", Prefs.MESSENGER_ANTI_RECALL)
    }
}

internal fun MessengerAntiRecall.resolveDeletedFlagGetters(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
    isUnsentNameHint: String?,
) {
    try {
        val cSubName = contentSubtypeMethod?.name
        val methods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_ar_deleted_flags_v1") { bridge ->
            val fallback = findFallbackBuilder(bridge) ?: return@resolve null
            val attachmentListIface = fallback.paramTypeNames[0]
            val messageListIface = fallback.paramTypeNames[1]
            val msgBuilderBase = fallback.returnTypeName
            val isUnsentName = isUnsentNameHint ?: run {
                val dispatcher = findAttachmentDispatcher(bridge, attachmentListIface, messageListIface, msgBuilderBase)
                    ?: return@run null
                val fallbackBools = fallback.invokes
                    .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "boolean" }
                    .map { it.name }.toSet()
                val dispatchBools = dispatcher.invokes
                    .filter { it.declaredClassName == messageListIface && it.paramTypeNames == listOf("int") && it.returnTypeName == "boolean" }
                    .map { it.name }.toSet()
                (fallbackBools intersect dispatchBools).singleOrNull()
            }

            fun ifaceBoolMethod(name: String): MethodData? = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(messageListIface)
                        .name(name)
                        .paramTypes(Int::class.javaPrimitiveType!!)
                        .returnType(Boolean::class.javaPrimitiveType!!)
                )
            ).firstOrNull()

            val out = mutableListOf<MethodData>()
            var unsentMeta: MethodData? = null
            if (isUnsentName != null) {
                ifaceBoolMethod(isUnsentName)?.let(out::add)
                unsentMeta = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .paramCount(8)
                            .addInvoke {
                                declaredClass(messageListIface)
                                name(isUnsentName)
                            }
                    )
                ).firstOrNull { md ->
                    md.returnTypeName != msgBuilderBase &&
                        md.paramTypeNames.getOrNull(1) == messageListIface &&
                        md.paramTypeNames.getOrNull(6) != "int" &&
                        md.paramTypeNames.getOrNull(7) == "int" &&
                        md.invokes.count { it.declaredClassName == messageListIface } == 1
                }
            }
            if (cSubName != null) {
                val uMeta = unsentMeta
                val deletedMeta = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .paramCount(8)
                            .addInvoke {
                                declaredClass(messageListIface)
                                name(cSubName)
                            }
                    )
                ).firstOrNull { md ->
                    md.returnTypeName != msgBuilderBase &&
                        md.paramTypeNames.getOrNull(1) == messageListIface &&
                        md.paramTypeNames.getOrNull(6) != "int" &&
                        md.paramTypeNames.getOrNull(7) == "int" &&
                        (uMeta == null || (md.returnTypeName == uMeta.returnTypeName && md.name == uMeta.name)) &&
                        md.invokes.count {
                            it.declaredClassName == messageListIface &&
                                it.paramTypeNames == listOf("int") &&
                                it.returnTypeName == "boolean"
                        } == 2
                }
                if (deletedMeta != null) {
                    val boolNames = deletedMeta.invokes
                        .filter {
                            it.declaredClassName == messageListIface &&
                                it.paramTypeNames == listOf("int") &&
                                it.returnTypeName == "boolean"
                        }
                        .map { it.name }
                        .distinct()
                    for (name in boolNames) {
                        ifaceBoolMethod(name)?.let(out::add)
                    }
                }
            }
            out.distinctBy { it.descriptor }.ifEmpty { null }
        }

        if (!methods.isNullOrEmpty()) {
            isUnsentIfaceMethod = methods.getOrNull(0)?.apply { runCatching { isAccessible = true } }
            deletedBool1Method = methods.getOrNull(1)?.apply { runCatching { isAccessible = true } }
            deletedBool2Method = methods.getOrNull(2)?.apply { runCatching { isAccessible = true } }
            XposedBridge.log("$TAG: [msgr-ar] recall flag getters resolved (${methods.joinToString { it.name }})")
        } else {
            XposedBridge.log("$TAG: [msgr-ar] recall flag getters not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (recall flags)", Prefs.MESSENGER_ANTI_RECALL)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolveDeletedFlagGetters failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (recall flags)", Prefs.MESSENGER_ANTI_RECALL)
    }
}

internal fun MessengerAntiRecall.resolveViewOnceMetadataKey(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
) {
    try {
        val metaKeyIface = unsentMetaKey?.javaClass?.interfaces?.firstOrNull()?.name
        val keyCls = Resolver.resolveClass(lp, modulePath, "msgr_ar_vo_meta_key_v1") { bridge ->
            val clickHandler = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .usingStrings("click_seen_view_once_media", "click_unseen_view_once_media")
                )
            ).firstOrNull() ?: return@resolveClass null
            for (uf in clickHandler.usingFields) {
                val f = uf.field
                if (f.declaredClassName != f.typeName) continue
                val cand = runCatching { Class.forName(f.declaredClassName, false, lp.classLoader) }.getOrNull() ?: continue
                val ifaces = cand.interfaces.map { it.name }
                if (!cand.isEnum &&
                    ifaces.isNotEmpty() &&
                    (metaKeyIface == null || metaKeyIface in ifaces)
                ) {
                    return@resolveClass cand.name
                }
            }
            null
        }
        if (keyCls != null) {
            viewOnceMetaKey = keyCls.declaredFields.firstOrNull { f ->
                Modifier.isStatic(f.modifiers) && f.type == keyCls
            }?.apply { isAccessible = true }?.get(null)
            XposedBridge.log(
                "$TAG: [msgr-ar] resolved View-Once metadata key (ok=${viewOnceMetaKey != null}, cls=${keyCls.simpleName})"
            )
            if (viewOnceMetaKey == null) {
                PatchMonitor.reportFailure("Messenger Anti-Recall (View-Once metadata)", Prefs.MESSENGER_ANTI_RECALL)
            }
            val extMethods = Resolver.resolve(lp, modulePath, 1, "msgr_ar_vo_meta_extractor_v1") { bridge ->
                val ctorMethod = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .name("<init>")
                            .paramTypes("com.facebook.messaging.model.threadkey.ThreadKey")
                            .addUsingField(
                                org.luckypray.dexkit.query.matchers.FieldMatcher.create()
                                    .declaredClass(keyCls.name)
                                    .type(keyCls.name)
                            )
                    )
                ).firstOrNull() ?: return@resolve null
                bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .declaredClass(ctorMethod.declaredClassName)
                            .paramCount(8)
                    )
                ).filter { it.paramTypeNames.getOrNull(7) == "int" }.take(1).ifEmpty { null }
            }
            viewOnceMetaExtractorMethod = extMethods?.firstOrNull()?.apply { runCatching { isAccessible = true } }
            XposedBridge.log(
                "$TAG: [msgr-ar] resolved View-Once metadata extractor " +
                    "(ok=${viewOnceMetaExtractorMethod != null}, cls=${viewOnceMetaExtractorMethod?.declaringClass?.simpleName ?: "null"})"
            )
            if (viewOnceMetaExtractorMethod == null) {
                PatchMonitor.reportFailure("Messenger Anti-Recall (View-Once extractor)", Prefs.MESSENGER_ANTI_RECALL)
            }
        } else {
            XposedBridge.log("$TAG: [msgr-ar] View-Once metadata key class not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (View-Once metadata)", Prefs.MESSENGER_ANTI_RECALL)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] resolveViewOnceMetadataKey failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (View-Once metadata)", Prefs.MESSENGER_ANTI_RECALL)
    }
}
