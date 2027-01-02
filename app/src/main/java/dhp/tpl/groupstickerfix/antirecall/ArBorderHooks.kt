package dhp.tpl.groupstickerfix

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.drawable.Drawable
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * Recalled message border rendering, corner-radius matching, and Litho/DiffUtil/equals hooks.
 */
// ------------------------------------------------------------------------------------------
// Recalled Message Border Overlay (Native Litho Border + Universal Fallback Decorator)
// ------------------------------------------------------------------------------------------

internal fun MessengerAntiRecall.extractSa7Keys(sa7: Any?): Set<String> {
    if (sa7 == null) return emptySet()
    val out = LinkedHashSet<String>(2)
    val id = runCatching { getIdMethod?.invoke(sa7) as? String }.getOrNull()
    if (!id.isNullOrEmpty()) out.add(id)
    val offlineId = runCatching { offlineIdMethod?.invoke(sa7) as? String }.getOrNull()
    if (!offlineId.isNullOrEmpty()) out.add(offlineId)
    return out
}

internal fun MessengerAntiRecall.markRecalled(keys: List<String>, msg: Any?, markInstance: Boolean = true) {
    recalledKeys.addAll(keys)
    if (msg == null) return
    recalledKeys.addAll(extractSa7Keys(msg))
    if (markInstance) {
        while (true) {
            val dead = recalledMsgQueue.poll() as? WeakIdentityKey ?: break
            recalledMsgInstances.remove(dead)
        }
        recalledMsgInstances[WeakIdentityKey(msg, recalledMsgQueue)] = true
    }
}

internal fun MessengerAntiRecall.isRecalledInstance(sa7: Any?): Boolean =
    sa7 != null && recalledMsgInstances.containsKey(WeakIdentityKey(sa7))

internal fun MessengerAntiRecall.isRecalledMsg(sa7: Any?): Boolean {
    if (sa7 == null) return false
    if (tombstoneCls?.isInstance(sa7) == true) return false
    if (isRecalledInstance(sa7)) return true
    return extractSa7Keys(sa7).any { it in recalledKeys }
}

internal fun MessengerAntiRecall.shouldForceRerenderPair(sa7A: Any?, sa7B: Any?): Boolean {
    if (sa7A == null || sa7B == null) return false
    val recA = isRecalledInstance(sa7A)
    val recB = isRecalledInstance(sa7B)
    if (recA != recB) return true
    if (sa7A === sa7B && !recA && isRecalledMsg(sa7A)) return true
    if (sa7A !== sa7B && recA && recB &&
        photoModel?.msgCls?.isInstance(sa7A) == true &&
        photoModel?.msgCls?.isInstance(sa7B) == true
    ) {
        if (isAlreadyPromotedPhoto(sa7A) != isAlreadyPromotedPhoto(sa7B)) return true
    }
    return false
}

internal fun MessengerAntiRecall.hasPoisonMetadata(msg: Any?): Boolean {
    if (msg == null) return false
    val mapField = baseMsgMapField ?: return false
    val uKey = unsentMetaKey
    val dKey = deletedMetaKey
    if (uKey == null && dKey == null) return false
    val raw = runCatching { mapField.get(msg) as? Map<*, *> }.getOrNull() ?: return false
    if (raw.isEmpty()) return false
    for (k in raw.keys) {
        if (k == null) continue
        if (uKey != null && (k === uKey || k == uKey)) return true
        if (dKey != null && (k === dKey || k == dKey)) return true
    }
    return false
}

internal fun MessengerAntiRecall.isSameMessage(frame: BorderRenderFrame, sa7: Any?): Boolean {
    if (sa7 == null) return false
    if (frame.sa7 === sa7) return true
    if (frame.keys.isNotEmpty() && extractSa7Keys(sa7).any { it in frame.keys }) return true
    return false
}

internal fun MessengerAntiRecall.isBorderAlreadyApplied(sa7: Any?): Boolean {
    val frame = borderRenderStack.get()?.peekLast() ?: return false
    return frame.borderApplied && isSameMessage(frame, sa7)
}

internal fun MessengerAntiRecall.markBorderAppliedInFrame(sa7: Any?) {
    val frame = borderRenderStack.get()?.peekLast() ?: return
    if (isSameMessage(frame, sa7)) {
        frame.borderApplied = true
    }
}

internal fun MessengerAntiRecall.isBorderEnabled(): Boolean =
    HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL) && HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_BORDER)

internal fun MessengerAntiRecall.isDarkTheme(ctx: Context?): Boolean {
    val uiMode = (ctx ?: resolveAppContext())?.resources?.configuration?.uiMode ?: 0
    return (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}

internal fun MessengerAntiRecall.isHotlikeSticker(sa7: Any?): Boolean {
    if (sa7 == null || stickerModel?.msgCls?.isInstance(sa7) != true) return false
    for (f in stickerMsgStrFields) {
        val s = runCatching { f.get(sa7) as? String }.getOrNull()
        if (s != null && s in HOTLIKE_STICKER_IDS) return true
    }
    return false
}

internal fun MessengerAntiRecall.isEmojiMessage(sa7: Any?, rendererName: String? = null): Boolean {
    if (rendererName == "EMOJI_MESSAGE" || rendererName == "LOCAL_HOTLIKE_MESSAGE") return true
    if (isEmojiOnlyText(sa7)) return true
    if (isHotlikeSticker(sa7)) return true
    return false
}

internal fun MessengerAntiRecall.isCurrentFrameEmoji(sa7: Any?): Boolean {
    val frame = borderRenderStack.get()?.peekLast()
    if (frame != null && isSameMessage(frame, sa7) && frame.isEmoji) return true
    return isEmojiMessage(sa7, null)
}

internal fun MessengerAntiRecall.getRendererTypeName(renderer: Any?): String? {
    if (renderer == null) return null
    val cached = rendererGetTypeMethod
    if (cached != null && cached.declaringClass.isInstance(renderer)) {
        return runCatching {
            val v = cached.invoke(renderer)
            (v as? Enum<*>)?.name ?: v?.toString()
        }.getOrNull()
    }
    var cls: Class<*>? = renderer.javaClass
    while (cls != null && cls != Any::class.java) {
        for (m in cls.declaredMethods) {
            if (Modifier.isStatic(m.modifiers) || m.parameterCount != 0) continue
            val rt = m.returnType
            if (rt.isPrimitive || rt == Void.TYPE || rt == Any::class.java || rt == String::class.java) continue
            val v = runCatching {
                m.isAccessible = true
                m.invoke(renderer)
            }.getOrNull()
            if (v is Enum<*>) {
                return v.name
            }
        }
        cls = cls.superclass
    }
    return null
}

internal fun MessengerAntiRecall.recalledBorderColor(ctx: Context?): Int =
    if (isDarkTheme(ctx)) RECALLED_BORDER_COLOR_DARK else RECALLED_BORDER_COLOR_LIGHT

internal fun MessengerAntiRecall.recalledBorderConfig(ctx: Context?): Any? =
    if (isDarkTheme(ctx)) borderConfigDark else borderConfigLight

internal fun MessengerAntiRecall.recalledEmojiBorderColor(ctx: Context?): Int =
    if (isDarkTheme(ctx)) RECALLED_EMOJI_BORDER_COLOR_DARK else RECALLED_EMOJI_BORDER_COLOR_LIGHT

internal fun MessengerAntiRecall.recalledEmojiBorderConfig(ctx: Context?): Any? =
    if (isDarkTheme(ctx)) borderConfigEmojiDark else borderConfigEmojiLight

internal fun MessengerAntiRecall.extractContextFromLitho(lithoCtx: Any?): Context? {
    if (lithoCtx == null) return null
    val cached = lithoCtxContextField
    if (cached != null && cached.declaringClass.isInstance(lithoCtx)) {
        return runCatching { cached.get(lithoCtx) as? Context }.getOrNull()
    }
    var cls: Class<*>? = lithoCtx.javaClass
    while (cls != null && cls != Any::class.java) {
        val field = cls.declaredFields.firstOrNull { f ->
            !Modifier.isStatic(f.modifiers) && Context::class.java.isAssignableFrom(f.type)
        }
        if (field != null) {
            return runCatching {
                field.isAccessible = true
                lithoCtxContextField = field
                field.get(lithoCtx) as? Context
            }.getOrNull()
        }
        cls = cls.superclass
    }
    return null
}

internal fun MessengerAntiRecall.findRepliedToDecoratorMethod(bridge: org.luckypray.dexkit.DexKitBridge): MethodData? {
    return bridge.findMethod(
        FindMethod.create().matcher(
            MethodMatcher.create()
                .paramCount(6)
                .usingStrings("CornersOutlineMessageRepliedToDecorator")
        )
    ).firstOrNull()
}

internal fun MessengerAntiRecall.findOrchestratorMethod(bridge: org.luckypray.dexkit.DexKitBridge): MethodData? {
    return bridge.findMethod(
        FindMethod.create().matcher(
            MethodMatcher.create()
                .paramCount(6)
                .usingStrings("RenderMessageOrchestrator.renderMessage", "No renderer found!")
        )
    ).firstOrNull { md -> Modifier.isStatic(md.modifiers) }
}

internal fun MessengerAntiRecall.installBorderHooks(
    lp: XC_LoadPackage.LoadPackageParam,
    modulePath: String,
    cl: ClassLoader,
) {
    // 1) Primary path: hook all border config providers used by CornersOutline decorators
    var cvhMethods: List<Method>? = null
    var cvhHooked = 0
    try {
        cvhMethods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_ar_border_providers_v1") { bridge ->
            val repliedDeco = findRepliedToDecoratorMethod(bridge) ?: return@resolve null
            val borderGetterInv = repliedDeco.invokes.firstOrNull { inv ->
                val p = inv.paramTypeNames
                p.size == 2 &&
                    p[0] == "android.content.Context" &&
                    inv.returnTypeName != "void" &&
                    inv.returnTypeName != "int" &&
                    !inv.returnTypeName.startsWith("java.")
            } ?: return@resolve null

            val sa7Iface = borderGetterInv.paramTypeNames[1]
            val borderProviderIface = borderGetterInv.declaredClassName
            val borderGetterName = borderGetterInv.name
            val borderConfigCls = borderGetterInv.returnTypeName

            val implClasses = bridge.findClass(
                FindClass.create().matcher(
                    ClassMatcher.create().addInterface(borderProviderIface)
                )
            )
            val out = mutableListOf<MethodData>()
            for (cls in implClasses) {
                val m = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .declaredClass(cls.name)
                            .name(borderGetterName)
                            .paramTypes("android.content.Context", sa7Iface)
                            .returnType(borderConfigCls)
                    )
                )
                out.addAll(m)
            }
            out.distinctBy { it.descriptor }.ifEmpty { null }
        }

        if (!cvhMethods.isNullOrEmpty()) {
            val cfgCls = cvhMethods[0].returnType
            val ctor = cfgCls.getDeclaredConstructor(
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
            ).apply { isAccessible = true }
            borderConfigCtor = ctor
            borderConfigLight = ctor.newInstance(RECALLED_BORDER_WIDTH_DP, RECALLED_BORDER_COLOR_LIGHT)
            borderConfigDark = ctor.newInstance(RECALLED_BORDER_WIDTH_DP, RECALLED_BORDER_COLOR_DARK)
            borderConfigEmojiLight = ctor.newInstance(RECALLED_BORDER_WIDTH_DP, RECALLED_EMOJI_BORDER_COLOR_LIGHT)
            borderConfigEmojiDark = ctor.newInstance(RECALLED_BORDER_WIDTH_DP, RECALLED_EMOJI_BORDER_COLOR_DARK)

            for (m in cvhMethods) {
                if (Modifier.isAbstract(m.modifiers) || Modifier.isInterface(m.declaringClass.modifiers)) continue
                try {
                    XposedBridge.hookMethod(m, borderProviderHook())
                    cvhHooked++
                } catch (t: Throwable) {
                    XposedBridge.log("$TAG: [msgr-ar] failed to hook border provider ${m.declaringClass.name}.${m.name}: $t")
                }
            }
            XposedBridge.log("$TAG: [msgr-ar] hooked border provider on $cvhHooked/${cvhMethods.size} impl(s)")
        } else {
            XposedBridge.log("$TAG: [msgr-ar] border provider methods not found")
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] border provider resolve failed: $t")
    }

    if (cvhHooked == 0) {
        PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
    }

    // 2) Fallback path metadata: CornersOutline decorator, BorderComponent, RenderMessageOrchestrator
    try {
        val metaMethods = Resolver.resolve(lp, modulePath, 3, "msgr_ar_border_meta_v1") { bridge ->
            val repliedDeco = findRepliedToDecoratorMethod(bridge) ?: return@resolve null
            val componentClsName = repliedDeco.returnTypeName
            val borderCompCtorInv = repliedDeco.invokes.firstOrNull { inv ->
                val p = inv.paramTypeNames
                inv.name == "<init>" &&
                    p.size == 4 &&
                    p[0] == componentClsName &&
                    (p[1] == "float[]" || p[1] == "[F") &&
                    p[2] == "int" &&
                    p[3] == "long"
            } ?: return@resolve null
            val borderCompRender = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(borderCompCtorInv.declaredClassName)
                        .paramCount(1)
                        .returnType(componentClsName)
                )
            ).firstOrNull() ?: return@resolve null
            val orchestrator = findOrchestratorMethod(bridge) ?: return@resolve null
            listOf(repliedDeco, borderCompRender, orchestrator)
        }

        if (metaMethods != null && metaMethods.size == 3) {
            val repliedDecoMethod = metaMethods[0]
            val borderCompRenderMethod = metaMethods[1]
            val orchestratorMethod = metaMethods[2]

            val componentCls = repliedDecoMethod.returnType
            val rowItemIface = repliedDecoMethod.parameterTypes[3]
            rowItemIfaceCls = rowItemIface
            val sa7Iface = cvhMethods?.firstOrNull()?.parameterTypes?.getOrNull(1)

            rowGetMessageMethod = rowItemIface.declaredMethods.firstOrNull { m ->
                m.parameterCount == 0 && if (sa7Iface != null) {
                    m.returnType == sa7Iface
                } else {
                    val base = baseMsgCls
                    base != null && m.returnType.isAssignableFrom(base) && m.returnType != Any::class.java
                }
            }?.apply { runCatching { isAccessible = true } }

            rowGetStateMethod = rowItemIface.declaredMethods.firstOrNull { m ->
                m.parameterCount == 0 && m.name != rowGetMessageMethod?.name
            }?.apply { runCatching { isAccessible = true } }

            borderComponentCtor = borderCompRenderMethod.declaringClass.declaredConstructors.firstOrNull { c ->
                val p = c.parameterTypes
                p.size == 4 &&
                    p[0] == componentCls &&
                    p[1] == FloatArray::class.java &&
                    p[2] == Int::class.javaPrimitiveType &&
                    p[3] == Long::class.javaPrimitiveType
            }?.apply { runCatching { isAccessible = true } }

            val am7Name = repliedDecoMethod.name
            decoratorAm7Name = am7Name

            val decoIface = repliedDecoMethod.declaringClass.interfaces.firstOrNull { iface ->
                iface.declaredMethods.any { m -> m.name == am7Name && m.parameterCount == 6 }
            }
            val keyMethod = decoIface?.declaredMethods?.firstOrNull { m ->
                m.name != am7Name && m.parameterCount == 0 && !m.returnType.isPrimitive && m.returnType != Void.TYPE
            }?.apply { runCatching { isAccessible = true } }
            decoratorBwRMethod = keyMethod

            if (keyMethod != null) {
                cornersOutlineKey = runCatching {
                    val twoArgCtor = repliedDecoMethod.declaringClass.declaredConstructors
                        .firstOrNull { it.parameterCount == 2 }
                        ?.apply { isAccessible = true }
                    if (twoArgCtor != null && twoArgCtor.parameterTypes[1].isInterface) {
                        val dummy = Proxy.newProxyInstance(
                            cl,
                            arrayOf(twoArgCtor.parameterTypes[1]),
                        ) { _, _, _ -> null }
                        val instance = twoArgCtor.newInstance(null, dummy)
                        keyMethod.invoke(instance)
                    } else {
                        null
                    }
                }.getOrNull()
            }

            if (decoIface != null && borderComponentCtor != null && rowGetMessageMethod != null) {
                fallbackBorderDecorator = Proxy.newProxyInstance(
                    cl,
                    arrayOf(decoIface),
                ) { proxy, method, args ->
                    when {
                        method.declaringClass == Any::class.java -> when (method.name) {
                            "equals" -> args?.getOrNull(0) === proxy
                            "hashCode" -> System.identityHashCode(proxy)
                            "toString" -> "GsfRecalledBorderDecorator"
                            else -> null
                        }
                        method.name == am7Name && args != null && args.size == 6 -> {
                            applyFallbackBorder(args)
                        }
                        method.parameterCount == 0 && !method.returnType.isPrimitive -> {
                            cornersOutlineKey
                        }
                        else -> null
                    }
                }

                XposedBridge.hookMethod(orchestratorMethod, orchestratorHook())
                XposedBridge.log(
                    "$TAG: [msgr-ar] border fallback ready (orchestrator=${orchestratorMethod.declaringClass.name}.${orchestratorMethod.name}, key=${cornersOutlineKey != null})"
                )
            }
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] border fallback meta resolve failed: $t")
    }

    // 3) Hook RoundedCornersDecorator (photo/GIF/video clipping) for pixel-exact borders
    try {
        val roundedMethods = Resolver.resolve(lp, modulePath, 2, "msgr_ar_border_rounded_v2") { bridge ->
            val repliedDeco = findRepliedToDecoratorMethod(bridge) ?: return@resolve null
            val componentClsName = repliedDeco.returnTypeName
            val borderGetterInv = repliedDeco.invokes.firstOrNull { inv ->
                val p = inv.paramTypeNames
                p.size == 2 &&
                    p[0] == "android.content.Context" &&
                    inv.returnTypeName != "void" &&
                    inv.returnTypeName != "int" &&
                    !inv.returnTypeName.startsWith("java.")
            } ?: return@resolve null
            val sa7IfaceName = borderGetterInv.paramTypeNames[1]
            val cornerRadiusInv = repliedDeco.invokes.firstOrNull { inv ->
                val p = inv.paramTypeNames
                p.size == 2 &&
                    p[1] == "boolean" &&
                    (inv.returnTypeName == "float[]" || inv.returnTypeName == "[F")
            } ?: return@resolve null

            val roundedDeco = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .name(repliedDeco.name)
                        .paramCount(6)
                        .returnType(componentClsName)
                        .addInvoke {
                            declaredClass(cornerRadiusInv.declaredClassName)
                            name(cornerRadiusInv.name)
                        }
                )
            ).firstOrNull { md ->
                md.declaredClassName != repliedDeco.declaredClassName &&
                    md.invokes.any { inv ->
                        val p = inv.paramTypeNames
                        inv.name == "<init>" &&
                            p.size == 5 &&
                            p[0] == componentClsName &&
                            (p[2] == "float[]" || p[2] == "[F") &&
                            p[3] == "boolean" &&
                            p[4] == "boolean"
                    }
            } ?: return@resolve null

            val isSenderInv = roundedDeco.invokes.firstOrNull { inv ->
                inv.declaredClassName == sa7IfaceName &&
                    inv.paramTypeNames.isEmpty() &&
                    inv.returnTypeName == "boolean"
            } ?: return@resolve null

            val sa7IsSender = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(sa7IfaceName)
                        .name(isSenderInv.name)
                        .paramCount(0)
                        .returnType("boolean")
                )
            ).firstOrNull() ?: return@resolve null

            listOf(roundedDeco, sa7IsSender)
        }

        if (roundedMethods != null && roundedMethods.size == 2) {
            val roundedDecoMethod = roundedMethods[0]
            sa7IsSenderMethod = roundedMethods[1].apply { runCatching { isAccessible = true } }
            val roundedDecoCls = roundedDecoMethod.declaringClass
            val oneArgCtor = roundedDecoCls.declaredConstructors
                .firstOrNull { it.parameterCount == 1 }
                ?.apply { runCatching { isAccessible = true } }
            val fNdIface = oneArgCtor?.parameterTypes?.getOrNull(0)
            if (fNdIface != null) {
                cornerRadiusProviderField = roundedDecoCls.declaredFields.firstOrNull { f ->
                    !Modifier.isStatic(f.modifiers) && f.type == fNdIface
                }?.apply { runCatching { isAccessible = true } }
                val byyM = fNdIface.declaredMethods.firstOrNull { m ->
                    m.parameterCount == 2 &&
                        m.parameterTypes[1] == Boolean::class.javaPrimitiveType &&
                        m.returnType == FloatArray::class.java
                }?.apply { runCatching { isAccessible = true } }
                cornerRadiusByyMethod = byyM
                val cornerMaskCls = byyM?.parameterTypes?.getOrNull(0)
                if (cornerMaskCls != null) {
                    stateGetCornerMaskMethod = rowGetStateMethod?.returnType?.declaredMethods?.firstOrNull { m ->
                        m.parameterCount == 0 && m.returnType == cornerMaskCls
                    }?.apply { runCatching { isAccessible = true } }
                }
                val keyMethod = decoratorBwRMethod
                if (keyMethod != null && fNdIface.isInterface) {
                    roundedCornersKey = runCatching {
                        val dummy = Proxy.newProxyInstance(cl, arrayOf(fNdIface)) { _, _, _ -> null }
                        val inst = oneArgCtor.newInstance(dummy)
                        keyMethod.invoke(inst)
                    }.getOrNull()
                }
            }
            XposedBridge.hookMethod(roundedDecoMethod, roundedCornersHook())
            XposedBridge.log(
                "$TAG: [msgr-ar] hooked RoundedCornersDecorator -> ${roundedDecoCls.name}.${roundedDecoMethod.name} (key=${roundedCornersKey != null})"
            )
        } else {
            XposedBridge.log("$TAG: [msgr-ar] RoundedCornersDecorator not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] RoundedCornersDecorator resolve failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
    }

    // 4) Hook decorator registry (BRi.B04) to insert fallback border on recalled rows
    if (fallbackBorderDecorator != null) {
        try {
            val decoRegMethods = Resolver.resolve(lp, modulePath, Resolver.ANY, "msgr_ar_border_deco_reg_v1") { bridge ->
                val orchestrator = findOrchestratorMethod(bridge) ?: return@resolve null
                val componentClsName = orchestrator.returnTypeName
                val rendererInv = orchestrator.invokes.firstOrNull { inv ->
                    inv.paramTypeNames.size == 5 && inv.returnTypeName == componentClsName
                } ?: return@resolve null
                val rendererIface = rendererInv.declaredClassName
                val decoRegInv = orchestrator.invokes.firstOrNull { inv ->
                    inv.paramTypeNames == listOf(rendererIface) && inv.returnTypeName == "java.lang.Iterable"
                } ?: return@resolve null

                val implClasses = bridge.findClass(
                    FindClass.create().matcher(
                        ClassMatcher.create().addInterface(decoRegInv.declaredClassName)
                    )
                )
                val out = mutableListOf<MethodData>()
                for (cls in implClasses) {
                    val m = bridge.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create()
                                .declaredClass(cls.name)
                                .name(decoRegInv.name)
                                .paramTypes(rendererIface)
                                .returnType("java.lang.Iterable")
                        )
                    )
                    out.addAll(m)
                }
                out.distinctBy { it.descriptor }.ifEmpty { null }
            }

            if (!decoRegMethods.isNullOrEmpty()) {
                val rendererIface = decoRegMethods[0].parameterTypes.firstOrNull()
                if (rendererIface != null && rendererGetTypeMethod == null) {
                    rendererGetTypeMethod = rendererIface.declaredMethods.firstOrNull { m ->
                        !Modifier.isStatic(m.modifiers) &&
                            m.parameterCount == 0 &&
                            !m.returnType.isPrimitive &&
                            m.returnType != Void.TYPE &&
                            m.returnType != Any::class.java &&
                            m.returnType != String::class.java
                    }?.apply { runCatching { isAccessible = true } }
                }
                var regHooked = 0
                for (m in decoRegMethods) {
                    if (Modifier.isAbstract(m.modifiers) || Modifier.isInterface(m.declaringClass.modifiers)) continue
                    try {
                        XposedBridge.hookMethod(m, decoRegistryHook())
                        regHooked++
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG: [msgr-ar] failed to hook deco registry ${m.declaringClass.name}.${m.name}: $t")
                    }
                }
                XposedBridge.log("$TAG: [msgr-ar] hooked decorator registry on $regHooked/${decoRegMethods.size} impl(s)")
                if (regHooked == 0) {
                    PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-ar] decorator registry resolve failed: $t")
            PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
        }
    }

    // 5) Hook DataDiffSection OnCheckIsSameContent + KComponent.isEquivalentProps so live recalls always re-render
    try {
        val diffMethods = Resolver.resolve(lp, modulePath, 2, "msgr_ar_border_diff_v1") { bridge ->
            val orchestrator = findOrchestratorMethod(bridge) ?: return@resolve null
            val sectionEvent = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .paramCount(2)
                        .returnType("java.lang.Object")
                        .usingStrings("ThreadViewGroupSection", "skip_layout_before_insert")
                )
            ).firstOrNull() ?: return@resolve null
            val rowCompRender = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .paramCount(1)
                        .returnType(orchestrator.returnTypeName)
                        .addInvoke {
                            declaredClass(orchestrator.declaredClassName)
                            name(orchestrator.name)
                        }
                )
            ).firstOrNull() ?: return@resolve null
            listOf(sectionEvent, rowCompRender)
        }

        if (diffMethods != null && diffMethods.size == 2) {
            val sectionEventMethod = diffMethods[0]
            val rowCompRenderMethod = diffMethods[1]
            XposedBridge.hookMethod(sectionEventMethod, sectionDiffHook())
            XposedBridge.log(
                "$TAG: [msgr-ar] hooked section diff -> ${sectionEventMethod.declaringClass.name}.${sectionEventMethod.name}"
            )

            val rowCompCls = rowCompRenderMethod.declaringClass
            messageRowCompCls = rowCompCls
            val rowIface = rowItemIfaceCls
            if (rowIface != null) {
                messageRowVcIField = rowCompCls.declaredFields.firstOrNull { f ->
                    !Modifier.isStatic(f.modifiers) && f.type == rowIface
                }?.apply { runCatching { isAccessible = true } }
            }
            val equivMethod = rowCompCls.superclass?.declaredMethods?.firstOrNull { m ->
                m.name == "isEquivalentProps" && m.parameterCount == 1
            }
            if (equivMethod != null && messageRowVcIField != null) {
                XposedBridge.hookMethod(equivMethod, equivPropsHook())
                XposedBridge.log(
                    "$TAG: [msgr-ar] hooked isEquivalentProps -> ${equivMethod.declaringClass.name}.${equivMethod.name} (target=${rowCompCls.name})"
                )
            } else {
                XposedBridge.log("$TAG: [msgr-ar] isEquivalentProps not hooked (method=${equivMethod != null}, field=${messageRowVcIField != null})")
            }
        } else {
            XposedBridge.log("$TAG: [msgr-ar] section diff / row component methods not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] section diff resolve failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
    }

    // 5b) Hook baseMsg.equals(Object) and DataDiffSection DiffUtil.Callback.areContentsTheSame(int, int)
    // so live recalls of equals()-identical or same-ref items (voice, files, etc.) re-render immediately.
    baseMsgCls?.let { bCls ->
        runCatching {
            val eqMethod = bCls.getDeclaredMethod("equals", Any::class.java)
            XposedBridge.hookMethod(eqMethod, baseMsgEqualsHook())
            XposedBridge.log("$TAG: [msgr-ar] hooked baseMsg equals -> ${bCls.name}.${eqMethod.name}")
        }.onFailure { t ->
            XposedBridge.log("$TAG: [msgr-ar] failed to hook baseMsg equals: $t")
        }
    }

    try {
        val diffCbMethods = Resolver.resolve(lp, modulePath, 1, "msgr_ar_diff_cb_v1") { bridge ->
            val dataDiffCls = bridge.findClass(
                FindClass.create().matcher(
                    ClassMatcher.create().usingStrings("DataDiffSection", "DataDiffSection:RenderInfoNull")
                )
            ).firstOrNull() ?: return@resolve null
            val ddMethods = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().declaredClass(dataDiffCls.name)
                )
            )
            var cbClsName: String? = null
            for (dm in ddMethods) {
                val initInv = dm.invokes.firstOrNull { inv ->
                    val p = inv.paramTypeNames
                    inv.name == "<init>" &&
                        p.size == 3 &&
                        p[1] == "java.util.List" &&
                        p[2] == "java.util.List"
                }
                if (initInv != null) {
                    cbClsName = initInv.declaredClassName
                    break
                }
            }
            val resolvedCbName = cbClsName ?: return@resolve null
            val cbCls = bridge.findClass(
                FindClass.create().matcher(ClassMatcher.create().className(resolvedCbName))
            ).firstOrNull() ?: return@resolve null
            val superClsName = cbCls.superClass?.name ?: return@resolve null
            val areContentsSame = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(superClsName)
                        .paramTypes(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
                        .returnType(Boolean::class.javaPrimitiveType!!)
                )
            ).firstOrNull { md ->
                md.invokes.any { inv -> inv.declaredClassName == "java.lang.Object" && inv.name == "equals" }
            } ?: return@resolve null
            listOf(areContentsSame)
        }
        diffCbMethods?.firstOrNull()?.let { m ->
            XposedBridge.hookMethod(m, diffCallbackContentsHook())
            XposedBridge.log("$TAG: [msgr-ar] hooked diff callback -> ${m.declaringClass.name}.${m.name}")
        } ?: run {
            XposedBridge.log("$TAG: [msgr-ar] diff callback method not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] diff callback resolve failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
    }

    // 6) Resolve and hook native border Drawable for distinct dashed pill emoji border
    try {
        val drawableMethods = Resolver.resolve(lp, modulePath, 1, "msgr_ar_border_drawable_v1") { bridge ->
            val repliedDeco = findRepliedToDecoratorMethod(bridge) ?: return@resolve null
            val componentClsName = repliedDeco.returnTypeName
            val borderCompCtorInv = repliedDeco.invokes.firstOrNull { inv ->
                val p = inv.paramTypeNames
                inv.name == "<init>" &&
                    p.size == 4 &&
                    p[0] == componentClsName &&
                    (p[1] == "float[]" || p[1] == "[F") &&
                    p[2] == "int" &&
                    p[3] == "long"
            } ?: return@resolve null
            val borderCompRender = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(borderCompCtorInv.declaredClassName)
                        .paramCount(1)
                        .returnType(componentClsName)
                )
            ).firstOrNull() ?: return@resolve null
            val skcCtorInv = borderCompRender.invokes.firstOrNull { inv ->
                val p = inv.paramTypeNames
                inv.name == "<init>" &&
                    p.size == 4 &&
                    (p[1] == "float[]" || p[1] == "[F") &&
                    p[2] == "float" &&
                    p[3] == "int"
            } ?: return@resolve null
            val skcMethods = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().declaredClass(skcCtorInv.declaredClassName)
                )
            )
            var targetDrawableClsName: String? = null
            for (sm in skcMethods) {
                if (sm.name == "<init>") continue
                for (uf in sm.usingFields) {
                    val f = uf.field
                    if (f.declaredClassName == skcCtorInv.declaredClassName) continue
                    if (f.typeName != f.declaredClassName) continue
                    val allocMethods = bridge.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create()
                                .declaredClass(f.declaredClassName)
                                .paramTypes("android.content.Context")
                        )
                    )
                    for (am in allocMethods) {
                        val ctorInv = am.invokes.firstOrNull { it.name == "<init>" && it.paramTypeNames.isEmpty() }
                            ?: continue
                        val candCls = bridge.findClass(
                            FindClass.create().matcher(ClassMatcher.create().className(ctorInv.declaredClassName))
                        ).firstOrNull()
                        if (candCls?.superClass?.name == "android.graphics.drawable.Drawable") {
                            targetDrawableClsName = candCls.name
                            break
                        }
                    }
                    if (targetDrawableClsName != null) break
                }
                if (targetDrawableClsName != null) break
            }
            val drawClsName = targetDrawableClsName ?: return@resolve null
            val drawM = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .declaredClass(drawClsName)
                        .name("draw")
                        .paramTypes("android.graphics.Canvas")
                        .returnType("void")
                )
            ).firstOrNull() ?: return@resolve null
            listOf(drawM)
        }

        drawableMethods?.firstOrNull()?.let { drawMethod ->
            val slqCls = drawMethod.declaringClass
            borderDrawableCls = slqCls
            borderDrawablePaintField = firstField(slqCls) { it.type == Paint::class.java }
            runCatching {
                val setColorInt = Drawable::class.java.getDeclaredMethod(
                    "setColorFilter",
                    Int::class.javaPrimitiveType!!,
                    PorterDuff.Mode::class.java,
                )
                XposedBridge.hookMethod(setColorInt, borderDrawableSetColorIntHook())
            }
            runCatching {
                val setColorFilter = slqCls.getDeclaredMethod("setColorFilter", ColorFilter::class.java)
                XposedBridge.hookMethod(setColorFilter, borderDrawableSetColorFilterHook())
            }
            XposedBridge.hookMethod(drawMethod, borderDrawableDrawHook())
            XposedBridge.log("$TAG: [msgr-ar] hooked emoji border drawable -> ${slqCls.name}.${drawMethod.name}")
        } ?: run {
            XposedBridge.log("$TAG: [msgr-ar] emoji border drawable not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
        }
    } catch (t: Throwable) {
        XposedBridge.log("$TAG: [msgr-ar] emoji border drawable resolve failed: $t")
        PatchMonitor.reportFailure("Messenger Anti-Recall (recalled border)", Prefs.MESSENGER_ANTI_RECALL_BORDER)
    }
}

internal fun MessengerAntiRecall.extractRadiiFromRoundedResult(outComp: Any): FloatArray? {
    val cachedListField = containerChildrenField
    val cachedRadiiField = roundedCornersRadiiField
    val cachedCompCls = roundedCornersCompCls
    if (cachedListField != null && cachedRadiiField != null && cachedCompCls != null &&
        cachedListField.declaringClass.isInstance(outComp)
    ) {
        val fast = runCatching {
            val children = cachedListField.get(outComp) as? List<*> ?: return@runCatching null
            val child = children.firstOrNull() ?: return@runCatching null
            if (!cachedCompCls.isInstance(child)) return@runCatching null
            val arr = cachedRadiiField.get(child) as? FloatArray ?: return@runCatching null
            when {
                arr.size == 8 -> arr
                arr.size > 8 -> arr.copyOf(8)
                else -> null
            }
        }.getOrNull()
        if (fast != null) return fast
    }

    var cls: Class<*>? = outComp.javaClass
    while (cls != null && cls != Any::class.java) {
        for (f in cls.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || !List::class.java.isAssignableFrom(f.type)) continue
            val list = runCatching {
                f.isAccessible = true
                f.get(outComp) as? List<*>
            }.getOrNull() ?: continue
            val child = list.firstOrNull() ?: continue
            val rField = child.javaClass.declaredFields.firstOrNull { rf ->
                !Modifier.isStatic(rf.modifiers) && rf.type == FloatArray::class.java
            } ?: continue
            val arr = runCatching {
                rField.isAccessible = true
                rField.get(child) as? FloatArray
            }.getOrNull() ?: continue
            if (arr.size >= 8) {
                containerChildrenField = f
                roundedCornersCompCls = child.javaClass
                roundedCornersRadiiField = rField
                return if (arr.size == 8) arr else arr.copyOf(8)
            }
        }
        cls = cls.superclass
    }
    return null
}

internal fun MessengerAntiRecall.computeBubbleRadii(vcI: Any?, sa7: Any?, ctx: Context?): FloatArray {
    val provider = cornerRadiusProviderRef
    val byyM = cornerRadiusByyMethod
    val getState = rowGetStateMethod
    val getMask = stateGetCornerMaskMethod
    val isSenderM = sa7IsSenderMethod
    if (provider != null && byyM != null && getState != null && getMask != null &&
        isSenderM != null && vcI != null && sa7 != null
    ) {
        val nativeRadii = runCatching {
            val state = getState.invoke(vcI) ?: return@runCatching null
            val mask = getMask.invoke(state) ?: return@runCatching null
            val isSender = (isSenderM.invoke(sa7) as? Boolean) ?: false
            val arr = byyM.invoke(provider, mask, isSender) as? FloatArray ?: return@runCatching null
            when {
                arr.size == 8 -> arr
                arr.size > 8 -> arr.copyOf(8)
                else -> null
            }
        }.getOrNull()
        if (nativeRadii != null) return nativeRadii
    }
    val density = ctx?.resources?.displayMetrics?.density ?: 3f
    val dp = if (photoModel?.msgCls?.isInstance(sa7) == true) {
        RECALLED_MULTI_PHOTO_RADIUS_DP
    } else {
        RECALLED_BORDER_RADIUS_DP
    }
    val r = dp * density
    return floatArrayOf(r, r, r, r, r, r, r, r)
}

internal fun MessengerAntiRecall.applyFallbackBorder(args: Array<*>): Any? {
    val content = args[0] ?: return null
    if (!isBorderEnabled()) return content
    val ctor = borderComponentCtor ?: return content
    val getMsg = rowGetMessageMethod ?: return content
    return runCatching {
        val vcI = args[3]
        val sa7 = getMsg.invoke(vcI) ?: return@runCatching content
        if (!isRecalledMsg(sa7) || isBorderAlreadyApplied(sa7)) return@runCatching content
        val ctx = extractContextFromLitho(args[1]) ?: resolveAppContext()
        val radii = if (isCurrentFrameEmoji(sa7) || stickerModel?.msgCls?.isInstance(sa7) == true) {
            val r = RECALLED_LIKE_RECT_RADIUS_DP * (ctx?.resources?.displayMetrics?.density ?: 3f)
            floatArrayOf(r, r, r, r, r, r, r, r)
        } else {
            computeBubbleRadii(vcI, sa7, ctx)
        }
        val color = recalledBorderColor(ctx)
        val widthBits = java.lang.Double.doubleToRawLongBits(RECALLED_BORDER_WIDTH_DP.toDouble())
        val wrapped = ctor.newInstance(content, radii, color, widthBits)
        if (wrapped != null) {
            markBorderAppliedInFrame(sa7)
            wrapped
        } else {
            content
        }
    }.getOrDefault(content)
}

internal fun MessengerAntiRecall.borderProviderHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun afterHookedMethod(param: MethodHookParam) {
        if (!isBorderEnabled()) return
        val sa7 = param.args.getOrNull(1) ?: return
        if (!isRecalledMsg(sa7) || isBorderAlreadyApplied(sa7)) return
        if (isCurrentFrameEmoji(sa7) || stickerModel?.msgCls?.isInstance(sa7) == true) return
        val ctx = param.args.getOrNull(0) as? Context
        val cfg = recalledBorderConfig(ctx) ?: return
        markBorderAppliedInFrame(sa7)
        param.result = cfg
    }
}

internal fun MessengerAntiRecall.roundedCornersHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun afterHookedMethod(param: MethodHookParam) {
        if (cornerRadiusProviderRef == null) {
            val pField = cornerRadiusProviderField
            val self = param.thisObject
            if (pField != null && self != null) {
                runCatching { pField.get(self) }.getOrNull()?.let { cornerRadiusProviderRef = it }
            }
        }
        if (roundedCornersKey == null) {
            val kMethod = decoratorBwRMethod
            val self = param.thisObject
            if (kMethod != null && self != null) {
                runCatching { kMethod.invoke(self) }.getOrNull()?.let { roundedCornersKey = it }
            }
        }
        if (!isBorderEnabled()) return
        val outComp = param.result ?: return
        if (outComp === param.args.getOrNull(0)) return
        val vcI = param.args.getOrNull(3) ?: return
        val sa7 = runCatching { rowGetMessageMethod?.invoke(vcI) }.getOrNull() ?: return
        if (!isRecalledMsg(sa7) || isBorderAlreadyApplied(sa7)) return
        val ctor = borderComponentCtor ?: return
        val ctx = extractContextFromLitho(param.args.getOrNull(1)) ?: resolveAppContext()
        val radii = if (isCurrentFrameEmoji(sa7) || stickerModel?.msgCls?.isInstance(sa7) == true) {
            val r = RECALLED_LIKE_RECT_RADIUS_DP * (ctx?.resources?.displayMetrics?.density ?: 3f)
            floatArrayOf(r, r, r, r, r, r, r, r)
        } else {
            extractRadiiFromRoundedResult(outComp) ?: computeBubbleRadii(vcI, sa7, ctx)
        }
        val color = recalledBorderColor(ctx)
        val widthBits = java.lang.Double.doubleToRawLongBits(RECALLED_BORDER_WIDTH_DP.toDouble())
        val wrapped = runCatching { ctor.newInstance(outComp, radii, color, widthBits) }.getOrNull() ?: return
        markBorderAppliedInFrame(sa7)
        param.result = wrapped
    }
}

internal fun MessengerAntiRecall.findRowItemMsgField(rowItem: Any, sa7: Any): java.lang.reflect.Field? {
    rowItemMsgFieldCache[rowItem.javaClass]?.let { return it }
    var cls: Class<*>? = rowItem.javaClass
    while (cls != null && cls != Any::class.java) {
        for (f in cls.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
            val v = runCatching {
                f.isAccessible = true
                f.get(rowItem)
            }.getOrNull()
            if (v === sa7) {
                rowItemMsgFieldCache[rowItem.javaClass] = f
                return f
            }
        }
        cls = cls.superclass
    }
    return null
}

internal fun MessengerAntiRecall.orchestratorHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun beforeHookedMethod(param: MethodHookParam) {
        val stack = borderRenderStack.get() ?: return
        val borderOn = isBorderEnabled()
        val editsOn = HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL) && HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_EDITS)
        if (!borderOn && !editsOn) {
            stack.addLast(BorderRenderFrame(sa7 = null, keys = emptySet(), recalled = false))
            return
        }
        val rowItem = param.args.getOrNull(2)
        val sa7 = runCatching { rowGetMessageMethod?.invoke(rowItem) }.getOrNull()
        val sa7Keys = extractSa7Keys(sa7)
        val recalled = isRecalledMsg(sa7)
        val frame = BorderRenderFrame(
            sa7 = sa7,
            keys = sa7Keys,
            recalled = recalled,
            isEmoji = if (borderOn) isEmojiMessage(sa7, null) else false,
        )
        // Render edit history purely at Litho draw time; restore the clean TextMessage in afterHookedMethod
        // so editing/replying/copying always sees Messenger's original unmodified message.
        if (editsOn && rowItem != null && sa7 != null && !recalled &&
            textModel?.msgCls?.isInstance(sa7) == true && !isEmojiOnlyText(sa7) && sa7Keys.isNotEmpty()
        ) {
            val hist = sa7Keys.firstNotNullOfOrNull { editHistoryByKey[it] }
            if (hist != null && hist.size >= 2) {
                val msgField = findRowItemMsgField(rowItem, sa7)
                if (msgField != null) {
                    val displayMsg = withEditHistory(sa7, hist)
                    if (displayMsg !== sa7) {
                        runCatching {
                            msgField.set(rowItem, displayMsg)
                            frame.editRestoreRow = rowItem
                            frame.editRestoreField = msgField
                            frame.editRestoreOrigMsg = sa7
                        }
                    }
                }
            }
        }
        stack.addLast(frame)
    }

    override fun afterHookedMethod(param: MethodHookParam) {
        val frame = borderRenderStack.get()?.pollLast() ?: return
        val row = frame.editRestoreRow
        val fld = frame.editRestoreField
        val orig = frame.editRestoreOrigMsg
        if (row != null && fld != null && orig != null) {
            runCatching { fld.set(row, orig) }
        }
    }
}

internal fun MessengerAntiRecall.decoRegistryHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun afterHookedMethod(param: MethodHookParam) {
        if (!isBorderEnabled()) return
        val frame = borderRenderStack.get()?.peekLast() ?: return
        if (!frame.recalled) return
        val rName = getRendererTypeName(param.args.getOrNull(0))
        if (rName == "EMOJI_MESSAGE" || rName == "LOCAL_HOTLIKE_MESSAGE") {
            frame.isEmoji = true
        }
        val fallback = fallbackBorderDecorator ?: return
        val orig = param.result as? Iterable<*> ?: return
        val cKey = cornersOutlineKey
        val rKey = roundedCornersKey
        val keyMethod = decoratorBwRMethod
        val list = ArrayList<Any?>()
        var lastBorderAnchorIdx = -1
        for (item in orig) {
            if (item === fallback) return
            if (keyMethod != null && item != null && (cKey != null || rKey != null)) {
                val itemKey = runCatching { keyMethod.invoke(item) }.getOrNull()
                if ((rKey != null && itemKey === rKey) || (cKey != null && itemKey === cKey)) {
                    lastBorderAnchorIdx = list.size
                }
            }
            list.add(item)
        }
        val insertIdx = if (lastBorderAnchorIdx >= 0) lastBorderAnchorIdx + 1 else 0
        val updated = ArrayList<Any?>(list.size + 1)
        updated.addAll(list.subList(0, insertIdx))
        updated.add(fallback)
        updated.addAll(list.subList(insertIdx, list.size))
        param.result = updated
    }
}

internal fun MessengerAntiRecall.sectionDiffHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun afterHookedMethod(param: MethodHookParam) {
        if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
        if (param.result != true) return
        val ev = param.args.getOrNull(1) ?: return
        val rowIface = rowItemIfaceCls ?: return
        val getMsg = rowGetMessageMethod ?: return
        val fields = diffEventFieldsCache.getOrPut(ev.javaClass) {
            val nonStatic = ev.javaClass.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
            if (nonStatic.size == 2 && nonStatic.all { !it.type.isPrimitive }) {
                nonStatic.onEach { runCatching { it.isAccessible = true } }
            } else {
                emptyList()
            }
        }
        if (fields.isEmpty()) return
        val vA = runCatching { fields[0].get(ev) }.getOrNull() ?: return
        val vB = runCatching { fields[1].get(ev) }.getOrNull() ?: return
        if (!rowIface.isInstance(vA) || !rowIface.isInstance(vB)) return
        val sa7A = runCatching { getMsg.invoke(vA) }.getOrNull() ?: return
        val sa7B = runCatching { getMsg.invoke(vB) }.getOrNull() ?: return
        if (shouldForceRerenderPair(sa7A, sa7B)) {
            param.result = false
        }
    }
}

internal fun MessengerAntiRecall.equivPropsHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun afterHookedMethod(param: MethodHookParam) {
        if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
        if (param.result != true) return
        val self = param.thisObject ?: return
        val rowCompCls = messageRowCompCls ?: return
        if (self.javaClass != rowCompCls) return
        val vcIField = messageRowVcIField ?: return
        val getMsg = rowGetMessageMethod ?: return
        val other = param.args.getOrNull(0) ?: return
        if (other.javaClass != rowCompCls) return
        val vcISelf = runCatching { vcIField.get(self) }.getOrNull() ?: return
        val vcIOther = runCatching { vcIField.get(other) }.getOrNull() ?: return
        val sa7Self = runCatching { getMsg.invoke(vcISelf) }.getOrNull() ?: return
        val sa7Other = runCatching { getMsg.invoke(vcIOther) }.getOrNull() ?: return
        if (shouldForceRerenderPair(sa7Self, sa7Other)) {
            param.result = false
        }
    }
}

internal fun MessengerAntiRecall.baseMsgEqualsHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun afterHookedMethod(param: MethodHookParam) {
        if (inBaseMsgEqualsHook.get() == true) return
        if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
        if (param.result != true) return
        val self = param.thisObject ?: return
        val other = param.args.getOrNull(0) ?: return
        inBaseMsgEqualsHook.set(true)
        try {
            if (shouldForceRerenderPair(self, other)) {
                param.result = false
            }
        } finally {
            inBaseMsgEqualsHook.set(false)
        }
    }
}

internal fun MessengerAntiRecall.diffCallbackContentsHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun afterHookedMethod(param: MethodHookParam) {
        if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
        if (param.result != true) return
        val self = param.thisObject ?: return
        val oldPos = param.args.getOrNull(0) as? Int ?: return
        val newPos = param.args.getOrNull(1) as? Int ?: return
        val rowIface = rowItemIfaceCls ?: return
        val getMsg = rowGetMessageMethod ?: return
        val listFields = diffCallbackListFieldsCache.getOrPut(self.javaClass) {
            self.javaClass.declaredFields
                .filter { !Modifier.isStatic(it.modifiers) && List::class.java.isAssignableFrom(it.type) }
                .onEach { runCatching { it.isAccessible = true } }
        }
        if (listFields.size < 2) return
        val list0 = runCatching { listFields[0].get(self) as? List<*> }.getOrNull() ?: return
        val list1 = runCatching { listFields[1].get(self) as? List<*> }.getOrNull() ?: return
        val pairs = arrayOf(
            Pair(list0, list1),
            Pair(list1, list0),
        )
        for ((aList, bList) in pairs) {
            if (oldPos !in 0 until aList.size || newPos !in 0 until bList.size) continue
            val itemA = aList[oldPos] ?: continue
            val itemB = bList[newPos] ?: continue
            if (!rowIface.isInstance(itemA) || !rowIface.isInstance(itemB)) continue
            val sa7A = runCatching { getMsg.invoke(itemA) }.getOrNull() ?: continue
            val sa7B = runCatching { getMsg.invoke(itemB) }.getOrNull() ?: continue
            val sameMsg = sa7A === sa7B || run {
                val keysA = extractSa7Keys(sa7A)
                keysA.isNotEmpty() && extractSa7Keys(sa7B).any { it in keysA }
            }
            if (sameMsg && shouldForceRerenderPair(sa7A, sa7B)) {
                param.result = false
                return
            }
        }
    }
}

internal fun MessengerAntiRecall.borderDrawableSetColorIntHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun beforeHookedMethod(param: MethodHookParam) {
        val self = param.thisObject ?: return
        val targetCls = borderDrawableCls ?: return
        if (self.javaClass !== targetCls) return
        val color = param.args.getOrNull(0) as? Int ?: return
        if (color == RECALLED_EMOJI_BORDER_COLOR_LIGHT || color == RECALLED_EMOJI_BORDER_COLOR_DARK) {
            slqEmojiColorMap[self] = color
        } else {
            slqEmojiColorMap.remove(self)
        }
    }
}

internal fun MessengerAntiRecall.borderDrawableSetColorFilterHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun beforeHookedMethod(param: MethodHookParam) {
        val self = param.thisObject ?: return
        if (param.args.getOrNull(0) == null) {
            slqEmojiColorMap.remove(self)
        }
    }
}

internal fun MessengerAntiRecall.borderDrawableDrawHook(): XC_MethodHook = object : XC_MethodHook() {
    override fun beforeHookedMethod(param: MethodHookParam) {
        if (!isBorderEnabled()) return
        val drawable = param.thisObject as? Drawable ?: return
        val emojiColor = synchronized(slqEmojiColorMap) { slqEmojiColorMap[drawable] } ?: return
        val canvas = param.args.getOrNull(0) as? Canvas ?: return
        val bounds = drawable.bounds
        if (bounds.isEmpty) {
            param.result = null
            return
        }
        val density = resolveAppContext()?.resources?.displayMetrics?.density ?: 3f
        val paint = runCatching { borderDrawablePaintField?.get(drawable) as? Paint }.getOrNull()
        val strokePx = paint?.strokeWidth?.takeIf { it > 0f } ?: (RECALLED_BORDER_WIDTH_DP * density)
        val alpha = paint?.alpha ?: 255
        val drawer = emojiDrawer.get() ?: EmojiBorderDrawer()
        val rect = drawer.rect
        rect.set(bounds)
        val inset = strokePx / 2f
        rect.inset(inset, inset)
        if (rect.width() <= 0f || rect.height() <= 0f) {
            param.result = null
            return
        }
        val radius = RECALLED_LIKE_RECT_RADIUS_DP * density

        val fillPaint = drawer.fillPaint
        fillPaint.color = (emojiColor and 0x00FFFFFF) or 0x1A000000
        if (alpha < 255) {
            fillPaint.alpha = (alpha * 0x1A) / 255
        }
        canvas.drawRoundRect(rect, radius, radius, fillPaint)

        val strokePaint = drawer.strokePaint
        strokePaint.color = emojiColor
        if (alpha < 255) {
            strokePaint.alpha = alpha
        }
        strokePaint.strokeWidth = strokePx
        if (drawer.lastDensity != density) {
            strokePaint.pathEffect = DashPathEffect(floatArrayOf(5f * density, 4f * density), 0f)
            drawer.lastDensity = density
        }
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
        param.result = null
    }
}
