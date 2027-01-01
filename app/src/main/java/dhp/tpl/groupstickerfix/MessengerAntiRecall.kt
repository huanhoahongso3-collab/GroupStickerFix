package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import android.text.Spannable
import android.util.Base64
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.json.JSONArray
import org.json.JSONObject
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import org.luckypray.dexkit.result.MethodData
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Messenger: keep recalled / unsent messages visible across all message and file types
 * (text, single/multi-photo, video, voice/audio with waveform, files/documents, stickers, GIFs,
 * and XMA/links) in both Open Chats and E2EE Armadillo chats.
 *
 * Uses pure DexKit structural & string fingerprints (zero hardcoded obfuscated class/method names).
 */
object MessengerAntiRecall {
    private const val TAG = Resolver.TAG
    private const val MSG_NOTIF_MGR = "com.facebook.messaging.notify.client.MessagesNotificationManager"
    private const val MSG_MODEL = "com.facebook.messaging.model.messages.Message"
    private const val SECRET_STRING = "com.facebook.secure.secrettypes.SecretString"
    private const val CAPABILITIES = "com.facebook.xapp.messaging.capability.vector.Capabilities"
    private const val FB_USER_SESSION = "com.facebook.auth.usersession.FbUserSession"
    private const val THREAD_KEY = "com.facebook.messaging.model.threadkey.ThreadKey"
    private const val DOC_CLS = "com.facebook.xapp.messaging.threadview.model.doc.Doc"
    private const val PHOTO_CLS = "com.facebook.xapp.messaging.threadview.model.photo.Photo"
    private const val VIDEO_CLS = "com.facebook.xapp.messaging.threadview.model.video.VideoAttachment"
    private const val WAVEFORM_CLS = "com.facebook.xapp.messaging.threadview.model.audio.WaveformData"
    private const val STICKER_CLS = "com.facebook.stickers.model.Sticker"
    private const val IMMUTABLE_LIST = "com.google.common.collect.ImmutableList"

    private const val VAULT_DIR = "gsf_recalled_vault"
    private const val RECORDS_DIR = "records"
    private const val MEDIA_DIR = "media"
    private const val MAX_LIVE_CACHE = 4_000
    private const val MAX_DISK_RECORDS = 15_000
    private const val MAX_SINGLE_MEDIA_BYTES = 50L * 1024L * 1024L
    private const val MAX_TOTAL_MEDIA_BYTES = 150L * 1024L * 1024L

    private const val TYPE_TEXT = "TEXT"
    private const val TYPE_PHOTO = "PHOTO"
    private const val TYPE_VIDEO = "VIDEO"
    private const val TYPE_AUDIO = "AUDIO"
    private const val TYPE_DOC = "DOC"
    private const val TYPE_STICKER = "STICKER"
    private const val TYPE_STICKER_ASSET = "STICKER_ASSET"
    private const val TYPE_XMA = "XMA"
    private const val TYPE_OTHER = "OTHER"

    private val RICHER_RECORD_TYPES = setOf(
        TYPE_PHOTO,
        TYPE_VIDEO,
        TYPE_AUDIO,
        TYPE_DOC,
        TYPE_STICKER,
        TYPE_STICKER_ASSET,
        TYPE_XMA,
    )

    private const val RECALLED_BORDER_WIDTH_DP = 2
    private const val RECALLED_BORDER_RADIUS_DP = 18f
    private const val RECALLED_MULTI_PHOTO_RADIUS_DP = 12f
    private const val RECALLED_LIKE_RECT_RADIUS_DP = 6f
    private const val RECALLED_BORDER_COLOR_LIGHT = 0xFFE53935.toInt()
    private const val RECALLED_BORDER_COLOR_DARK = 0xFFFF5252.toInt()
    private const val RECALLED_EMOJI_BORDER_COLOR_LIGHT = 0xFFFF6D00.toInt()
    private const val RECALLED_EMOJI_BORDER_COLOR_DARK = 0xFFFF9E40.toInt()
    private const val RECALLED_EMOJI_FALLBACK_RADIUS_DP = 16f
    private val HOTLIKE_STICKER_IDS = setOf("369239263222822", "369239343222814", "369239383222810")

    private class BorderRenderFrame(
        val sa7: Any?,
        val keys: Set<String>,
        val recalled: Boolean,
        var isEmoji: Boolean = false,
        var borderApplied: Boolean = false,
    )

    private class EmojiBorderDrawer {
        val rect = RectF()
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        var lastDensity = -1f
    }

    private val inHook = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }
    private val borderRenderStack = object : ThreadLocal<ArrayDeque<BorderRenderFrame>>() {
        override fun initialValue(): ArrayDeque<BorderRenderFrame> = ArrayDeque()
    }

    private val ioExecutor = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "gsf-ar-local-io").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }
    private val httpMediaExecutor = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "gsf-ar-http-io").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }
    private val recordIoExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gsf-ar-rec-io").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }
    private val vaultKeyTypes = ConcurrentHashMap<String, String>()
    private val activeTamRetries = ConcurrentHashMap.newKeySet<String>()
    private val pumpExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "gsf-anti-recall-pump").apply { isDaemon = true }
    }
    private val contextHookInstalled = AtomicBoolean(false)
    private val pruneScheduled = AtomicBoolean(false)
    private const val PRUNE_INTERVAL_MS = 10L * 60L * 1000L
    private val lastPruneMs = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
    @Volatile private var lastTamPrefScanMs = 0L

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val inPumpCtor = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }
    private val threadTitleCache = ConcurrentHashMap<Long, String>()
    @Volatile private var lastNotifChatName: String? = null
    private val lastRecallAlertMs = ConcurrentHashMap<Long, Long>()
    @Volatile private var lastAnyRecallAlertMs = 0L
    @Volatile private var pumpWakeLock: android.os.PowerManager.WakeLock? = null
    private const val RECALL_ALERT_CHANNEL_ID = "gsf_recalled_alerts"
    private const val RECALL_ALERT_TAG = "gsf_recalled_alert"
    private const val COLDSTART_TIP_TAG = "gsf_ar_coldstart"
    private val coldStartTipShown = AtomicBoolean(false)

    // Headless MailboxThreadDataSource pump state (archives messages even while chat is closed)
    private const val PUMP_DEBOUNCE_MS = 3_000L
    private const val PUMP_TTL_SECONDS = 15L
    private const val PUMP_BOOT_DELAY_MS = 1_500L
    private const val MAX_CONCURRENT_PUMPS = 4
    private val moduleLoadElapsedMs = android.os.SystemClock.elapsedRealtime()
    private val xmaDumpedOnce = AtomicBoolean(false)
    private val HTTP_URL_REGEX = Regex("""https?://[^\s<>"'\\]+""")

    @Volatile private var threadSourceCtor: Constructor<*>? = null
    @Volatile private var threadSourceAddObserver: Method? = null
    @Volatile private var threadSourceRemoveObserver: Method? = null
    @Volatile private var threadSourceRequestFetch: Method? = null
    @Volatile private var threadSourceObserverIface: Class<*>? = null
    @Volatile private var threadSourceTemplateArgs: Array<Any?>? = null
    @Volatile private var lastAdapterMethod: Method? = null
    @Volatile private var lastAdapterArgs: Array<Any?>? = null
    @Volatile private var threadSourceTemplateE2ee: Array<Any?>? = null
    @Volatile private var threadSourceTemplateOpen: Array<Any?>? = null
    @Volatile private var lastFbUserSession: Any? = null
    private val lastThreadKeyById = ConcurrentHashMap<Long, Any>()
    private const val PUMP_TEMPLATE_FILE = "pump_template.json"
    private const val PHOTO_TEMPLATE_FILE = "photo_template.json"
    private const val OPEN_PHOTO_TEMPLATE_FILE = "open_photo_template.json"
    private const val VIDEO_TEMPLATE_FILE = "video_template.json"
    private const val OPEN_VIDEO_TEMPLATE_FILE = "open_video_template.json"
    private const val STICKER_ASSET_TEMPLATE_FILE = "sticker_asset_template.json"
    private const val OPEN_STICKER_ASSET_TEMPLATE_FILE = "open_sticker_asset_template.json"
    private const val GIF_TEMPLATE_FILE = "gif_template.json"
    private const val OPEN_GIF_TEMPLATE_FILE = "open_gif_template.json"
    private const val ATTACH_TYPE_META_FILE = "attach_type_meta.json"
    private const val CHILD_RESULT_SET_UTILS = "com.facebook.messenger.orca.ChildResultSetUtils"
    private const val CQL_RESULT_SET_IMPL = "com.facebook.msys.mci.CQLResultSetImpl"
    private const val JQL_RESULT_SET_CLS = "com.facebook.msys.mci.JQLResultSet"
    private const val COLD_ATTACH_METHOD_NAME = "getOrcaTempMessageAttachmentListFromOrcaTempMessageListNative"
    private const val TEMPLATE_RENEW_INTERVAL_MS = 6L * 60L * 60L * 1000L
    private const val PUMP_TEMPLATE_RENEW_INTERVAL_MS = 30L * 60L * 1000L
    private val templateLastRenewMs = ConcurrentHashMap<String, Long>()
    private val pumpTemplateLastRenewMs = ConcurrentHashMap<String, Long>()
    @Volatile private var attachTypeMetaLoaded = false
    @Volatile private var learnedAttachTypeCol = -1
    @Volatile private var learnedStickerAssetTypeVal = -1
    @Volatile private var learnedPhotoTypeVal = -1
    @Volatile private var learnedGifTypeVal = -1
    private val photoIntColVals = ConcurrentHashMap<Int, MutableSet<Int>>()
    private val stickerAssetIntColVals = ConcurrentHashMap<Int, MutableSet<Int>>()
    private val attachTypeMetaLock = Any()
    @Volatile private var coldAttachWrapperMethod: Method? = null
    @Volatile private var coldAttachMethod: Method? = null
    @Volatile private var cqlGetCountMethod: Method? = null
    @Volatile private var cqlGetStringMethod: Method? = null
    private val pumpBgExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gsf-ar-pump-bg").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }
    private const val E2EE_THREAD_ID_CUTOFF = 1_000_000_000_000L
    private val perThreadTemplates: MutableMap<Long, Array<Any?>> = Collections.synchronizedMap(
        object : LinkedHashMap<Long, Array<Any?>>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Array<Any?>>?): Boolean =
                size > 64
        }
    )
    private val activePumps = ConcurrentHashMap<Long, Pair<Any, Any>>()
    private val lastPumpMs = ConcurrentHashMap<Long, Long>()
    private val recentThreadIds: MutableMap<Long, Long> = Collections.synchronizedMap(
        object : LinkedHashMap<Long, Long>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>?): Boolean =
                size > 64
        }
    )
    private class WeakIdentityKey(obj: Any, queue: ReferenceQueue<Any>? = null) : WeakReference<Any>(obj, queue) {
        private val hash: Int = System.identityHashCode(obj)
        override fun hashCode(): Int = hash
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is WeakIdentityKey) return false
            if (hash != other.hash) return false
            val a = get() ?: return false
            val b = other.get() ?: return false
            return a === b
        }
    }

    private val recalledKeys = ConcurrentHashMap.newKeySet<String>()
    private val recalledMsgQueue = ReferenceQueue<Any>()
    private val recalledMsgInstances = ConcurrentHashMap<WeakIdentityKey, Boolean>()
    private val inBaseMsgEqualsHook = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }
    private val diffEventFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()
    private val diffCallbackListFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()
    private val spannableClassCache = ConcurrentHashMap<Class<*>, Boolean>()
    private val slqEmojiColorMap: MutableMap<Any, Int> =
        Collections.synchronizedMap(WeakHashMap())
    private val emojiDrawer = object : ThreadLocal<EmojiBorderDrawer>() {
        override fun initialValue(): EmojiBorderDrawer = EmojiBorderDrawer()
    }
    private val notifTextFallback = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > 1_000
        }
    )
    private val liveCache: MutableMap<String, Any> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Any>(512, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any>?): Boolean =
                size > MAX_LIVE_CACHE
        }
    )

    private data class DurFieldStep(val field: Field, val listIdx: Int = -1)
    @Volatile private var videoDurFieldPaths: List<List<DurFieldStep>> = emptyList()
    private val videoUriToCacheKeys = ConcurrentHashMap<String, MutableSet<String>>()
    private val photoUriToCacheKeys = ConcurrentHashMap<String, MutableSet<String>>()
    private val mirroredUriPathCache = ConcurrentHashMap<String, String>()
    private val photoWaitWindowStartMs = object : ThreadLocal<Long>() { override fun initialValue() = 0L }
    private val photoWaitWindowSpentMs = object : ThreadLocal<Long>() { override fun initialValue() = 0L }
    private val photoDumpedRecalled = AtomicBoolean(false)
    private val photoDumpedLive = AtomicBoolean(false)
    private val exoDirLastSig = ConcurrentHashMap<String, String>()
    private val msysVideoProbedKeys = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val photoUpgradeLastCheckMs = ConcurrentHashMap<String, Long>()
    private val photoPromotedMinScore = ConcurrentHashMap<String, Int>()

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var appVersionCode: Long = 0L

    // Resolved MessageList row getters
    @Volatile private var textMethod: Method? = null
    @Volatile private var hasAttachmentsMethod: Method? = null
    @Volatile private var stickerIdMethod: Method? = null
    @Volatile private var senderIdMethod: Method? = null
    @Volatile private var contentTypeMethod: Method? = null
    @Volatile private var contentSubtypeMethod: Method? = null
    @Volatile private var id1Method: Method? = null
    @Volatile private var id2Method: Method? = null
    @Volatile private var timestampMethod: Method? = null
    @Volatile private var isUnsentIfaceMethod: Method? = null
    @Volatile private var deletedBool1Method: Method? = null
    @Volatile private var deletedBool2Method: Method? = null

    // Resolved ThreadView message model metadata
    private class ModelInfo(
        val typeName: String,
        val msgCls: Class<*>,
        val builderCls: Class<*>,
        val builderNoArgCtor: Constructor<*>?,
        val buildMethod: Method?,
    )

    @Volatile private var tombstoneCls: Class<*>? = null
    @Volatile private var textModel: ModelInfo? = null
    @Volatile private var photoModel: ModelInfo? = null
    @Volatile private var videoModel: ModelInfo? = null
    @Volatile private var audioModel: ModelInfo? = null
    @Volatile private var docModel: ModelInfo? = null
    @Volatile private var stickerModel: ModelInfo? = null
    @Volatile private var stickerAssetModel: ModelInfo? = null
    @Volatile private var xmaModel: ModelInfo? = null

    @Volatile private var baseMsgCls: Class<*>? = null
    @Volatile private var baseBuilderCls: Class<*>? = null
    @Volatile private var toBuilderMethod: Method? = null
    @Volatile private var baseBuilderBuildMethod: Method? = null
    @Volatile private var getIdMethod: Method? = null
    @Volatile private var offlineIdMethod: Method? = null
    @Volatile private var baseBuilderFields: List<Field> = emptyList()
    @Volatile private var baseBuilderMapFields: List<Field> = emptyList()
    @Volatile private var baseMsgMapField: Field? = null
    @Volatile private var unsentMetaKey: Any? = null
    @Volatile private var deletedMetaKey: Any? = null
    @Volatile private var immutableListCopyOf: Method? = null

    // Payload fields discovered structurally by type (no hardcoded field names)
    @Volatile private var textMsgCharField: Field? = null
    @Volatile private var textBuilderCharField: Field? = null
    @Volatile private var photoMsgListField: Field? = null
    @Volatile private var photoBuilderListField: Field? = null
    @Volatile private var videoMsgField: Field? = null
    @Volatile private var videoBuilderField: Field? = null
    @Volatile private var audioMsgUriField: Field? = null
    @Volatile private var audioMsgDurField: Field? = null
    @Volatile private var audioMsgWaveField: Field? = null
    @Volatile private var audioBuilderUriField: Field? = null
    @Volatile private var audioBuilderDurField: Field? = null
    @Volatile private var audioBuilderWaveField: Field? = null
    @Volatile private var docMsgListField: Field? = null
    @Volatile private var docBuilderListField: Field? = null
    @Volatile private var stickerMsgField: Field? = null
    @Volatile private var stickerBuilderField: Field? = null
    @Volatile private var stickerMsgStrFields: List<Field> = emptyList()
    @Volatile private var stickerBuilderStrFields: List<Field> = emptyList()
    @Volatile private var stickerMsgBoolField: Field? = null
    @Volatile private var stickerBuilderBoolField: Field? = null
    @Volatile private var stickerMsgSuperStrField: Field? = null
    @Volatile private var stickerBuilderSuperStrField: Field? = null
    @Volatile private var textMsgIntField: Field? = null
    @Volatile private var textBuilderIntField: Field? = null
    @Volatile private var textMsgBoolField: Field? = null
    @Volatile private var textBuilderBoolField: Field? = null
    @Volatile private var stickerAssetMsgPhotoField: Field? = null
    @Volatile private var stickerAssetBuilderPhotoField: Field? = null
    @Volatile private var stickerAssetMsgStrField: Field? = null
    @Volatile private var stickerAssetBuilderStrField: Field? = null
    private val loggedAttachSigs = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    // Notification Model getters
    @Volatile private var notifMsgTextGetter: Method? = null
    @Volatile private var notifMsgSnippetGetter: Method? = null

    // Resolved Litho recalled-border handles (pure DexKit, zero hardcoded obfuscated names)
    @Volatile private var borderConfigCtor: Constructor<*>? = null
    @Volatile private var borderConfigLight: Any? = null
    @Volatile private var borderConfigDark: Any? = null
    @Volatile private var borderConfigEmojiLight: Any? = null
    @Volatile private var borderConfigEmojiDark: Any? = null
    @Volatile private var borderComponentCtor: Constructor<*>? = null
    @Volatile private var rendererGetTypeMethod: Method? = null
    @Volatile private var borderDrawableCls: Class<*>? = null
    @Volatile private var borderDrawablePaintField: Field? = null
    @Volatile private var rowGetMessageMethod: Method? = null
    @Volatile private var rowGetStateMethod: Method? = null
    @Volatile private var stateGetCornerMaskMethod: Method? = null
    @Volatile private var sa7IsSenderMethod: Method? = null
    @Volatile private var rowItemIfaceCls: Class<*>? = null
    @Volatile private var decoratorAm7Name: String? = null
    @Volatile private var decoratorBwRMethod: Method? = null
    @Volatile private var cornersOutlineKey: Any? = null
    @Volatile private var roundedCornersKey: Any? = null
    @Volatile private var roundedCornersCompCls: Class<*>? = null
    @Volatile private var roundedCornersRadiiField: Field? = null
    @Volatile private var containerChildrenField: Field? = null
    @Volatile private var cornerRadiusProviderField: Field? = null
    @Volatile private var cornerRadiusProviderRef: Any? = null
    @Volatile private var cornerRadiusByyMethod: Method? = null
    @Volatile private var messageRowCompCls: Class<*>? = null
    @Volatile private var messageRowVcIField: Field? = null
    @Volatile private var fallbackBorderDecorator: Any? = null
    @Volatile private var lithoCtxContextField: Field? = null

    fun install(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
        if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
        ensureAppContextHook()
        val cl = lp.classLoader

        // 1) Resolve and hook isUnsent(int) -> boolean across all MessageList implementations
        val isUnsentMethods = resolveIsUnsentMethods(lp, modulePath)
        if (!isUnsentMethods.isNullOrEmpty()) {
            var hookedCount = 0
            for (m in isUnsentMethods) {
                if (Modifier.isAbstract(m.modifiers) || Modifier.isInterface(m.declaringClass.modifiers)) continue
                try {
                    XposedBridge.hookMethod(m, isUnsentHook)
                    hookedCount++
                } catch (t: Throwable) {
                    XposedBridge.log("$TAG: [msgr-ar] failed to hook ${m.declaringClass.name}.${m.name}: $t")
                }
            }
            XposedBridge.log("$TAG: [msgr-ar] hooked isUnsent on $hookedCount/${isUnsentMethods.size} MessageList impl(s)")
            if (hookedCount == 0) {
                PatchMonitor.reportFailure("Messenger Anti-Recall (isUnsent)", Prefs.MESSENGER_ANTI_RECALL)
            }
        } else {
            XposedBridge.log("$TAG: [msgr-ar] isUnsent methods not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (isUnsent)", Prefs.MESSENGER_ANTI_RECALL)
        }

        // 2) Resolve MessageList getters (independently cached)
        resolveCoreGetters(lp, modulePath)
        resolveContentTypeGetters(lp, modulePath)
        resolveIdGetters(lp, modulePath)
        resolveTimestampGetter(lp, modulePath)
        resolvePoisonMetadataKeys(lp, modulePath, isUnsentMethods?.firstOrNull()?.name)
        resolveDeletedFlagGetters(lp, modulePath, isUnsentMethods?.firstOrNull()?.name)

        // 3) Resolve ThreadView message models & structural payload fields
        resolveMessageModels(lp, modulePath, cl)

        // 4) Resolve and hook MailboxMessagesAdapter row builder
        val adapterMethods = resolveAdapterMethod(lp, modulePath)
        if (!adapterMethods.isNullOrEmpty()) {
            var hooked = 0
            for (m in adapterMethods) {
                try {
                    XposedBridge.hookMethod(m, adapterHook)
                    XposedBridge.log("$TAG: [msgr-ar] hooked adapter -> ${m.declaringClass.name}.${m.name}")
                    hooked++
                } catch (t: Throwable) {
                    XposedBridge.log("$TAG: [msgr-ar] failed to hook adapter: $t")
                }
            }
            if (hooked == 0) {
                PatchMonitor.reportFailure("Messenger Anti-Recall (message adapter)", Prefs.MESSENGER_ANTI_RECALL)
            }
        } else {
            XposedBridge.log("$TAG: [msgr-ar] adapter method not found")
            PatchMonitor.reportFailure("Messenger Anti-Recall (message adapter)", Prefs.MESSENGER_ANTI_RECALL)
        }

        // 5) Resolve and hook notification capture & anti-retraction
        installNotificationHooks(lp, modulePath, cl)

        // 5b) Resolve and hook MailboxThreadDataSource for headless background archiving
        installThreadSourcePumpHooks(lp, modulePath, cl)

        // 6) Resolve and hook native Litho border overlay around recalled messages & media
        installBorderHooks(lp, modulePath, cl)
    }

    private fun ensureAppContextHook() {
        resolveAppContext()
        if (!contextHookInstalled.compareAndSet(false, true)) return
        runCatching {
            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.thisObject as? Application ?: return
                        setAppContext(app)
                    }
                },
            )
        }
        runCatching {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        if (appContextRef == null) {
                            setAppContext(act.applicationContext ?: act)
                        }
                        if (HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL) && threadSourceTemplateArgs == null && coldStartTipShown.compareAndSet(false, true)) {
                            mainHandler.postDelayed({
                                if (threadSourceTemplateArgs != null) return@postDelayed
                                val ctx = resolveAppContext() ?: act
                                if (hasPersistedPumpTemplate(ctx)) return@postDelayed
                                runCatching {
                                    val vi = Strings.isVietnamese(ctx)
                                    val tip = Strings.pick(
                                        vi,
                                        "Anti-Recall active — open 1 chat once after fresh install",
                                        "Chống thu hồi đã bật — mở 1 chat 1 lần sau khi cài mới",
                                    )
                                    android.widget.Toast.makeText(
                                        ctx,
                                        tip,
                                        android.widget.Toast.LENGTH_LONG,
                                    ).show()
                                    val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                                    if (nm != null) {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                            nm.createNotificationChannel(
                                                android.app.NotificationChannel(
                                                    RECALL_ALERT_CHANNEL_ID,
                                                    "Recalled Message Alerts",
                                                    android.app.NotificationManager.IMPORTANCE_HIGH,
                                                )
                                            )
                                        }
                                        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                            android.app.Notification.Builder(ctx, RECALL_ALERT_CHANNEL_ID)
                                        } else {
                                            @Suppress("DEPRECATION")
                                            android.app.Notification.Builder(ctx)
                                        }
                                        b.setSmallIcon(ctx.applicationInfo.icon)
                                            .setContentTitle(Strings.pick(vi, "Anti-Recall", "Chống thu hồi"))
                                            .setContentText(
                                                Strings.pick(
                                                    vi,
                                                    "Open 1 chat once after fresh install",
                                                    "Mở 1 chat 1 lần sau khi cài mới",
                                                )
                                            )
                                            .setAutoCancel(true)
                                        nm.notify(COLDSTART_TIP_TAG, 9910, b.build())
                                    }
                                }
                            }, 1_200L)
                        }
                    }
                },
            )
        }
        runCatching {
            val handleAndroidNotif: (String?, android.app.Notification?) -> Unit = { tag, notif ->
                if (HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL) &&
                    tag != RECALL_ALERT_TAG && tag != COLDSTART_TIP_TAG &&
                    (notif == null || (notif.flags and (android.app.Notification.FLAG_ONGOING_EVENT or android.app.Notification.FLAG_FOREGROUND_SERVICE)) == 0)
                ) {
                    val tid = extractThreadIdFromAndroidNotification(tag, notif)
                    if (tid != null && tid > 0L) {
                        val title = notif?.extras?.getCharSequence(android.app.Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.takeIf { it.isNotBlank() }
                            ?: notif?.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() }
                        if (title != null) {
                            threadTitleCache[tid] = title
                            lastNotifChatName = title
                        }
                        pumpThread(tid)
                    } else if (notif != null) {
                        val sc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) notif.shortcutId else null
                        XposedBridge.log("$TAG: [msgr-ar] android notif had no threadId (tag=$tag, shortcut=$sc)")
                    }
                }
            }
            XposedHelpers.findAndHookMethod(
                android.app.NotificationManager::class.java,
                "notify",
                String::class.java,
                Int::class.javaPrimitiveType,
                android.app.Notification::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        handleAndroidNotif(param.args.getOrNull(0) as? String, param.args.getOrNull(2) as? android.app.Notification)
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                android.app.NotificationManager::class.java,
                "notify",
                Int::class.javaPrimitiveType,
                android.app.Notification::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        handleAndroidNotif(null, param.args.getOrNull(1) as? android.app.Notification)
                    }
                },
            )
        }
    }

    private fun extractThreadIdFromAndroidNotification(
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

    private fun resolveAppContext(): Context? {
        appContextRef?.let { return it }
        val app = runCatching {
            val atCls = Class.forName("android.app.ActivityThread")
            val m = atCls.getDeclaredMethod("currentApplication")
            m.invoke(null) as? Application
        }.getOrNull() ?: return null
        setAppContext(app)
        return appContextRef
    }

    private fun setAppContext(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        appContextRef = app
        if (appVersionCode == 0L) {
            appVersionCode = runCatching {
                val pi = app.packageManager.getPackageInfo(app.packageName, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode
                else @Suppress("DEPRECATION") pi.versionCode.toLong()
            }.getOrDefault(0L)
        }
    }

    // ------------------------------------------------------------------------------------------
    // Pure-DexKit Resolution
    // ------------------------------------------------------------------------------------------

    private fun findFallbackBuilder(bridge: org.luckypray.dexkit.DexKitBridge): MethodData? {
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

    private fun findAttachmentDispatcher(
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

    private fun findAdapterMethodData(bridge: org.luckypray.dexkit.DexKitBridge): MethodData? {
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

    private fun resolveIsUnsentMethods(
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

    private fun resolveCoreGetters(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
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

    private fun resolveContentTypeGetters(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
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
        }
    }

    private fun resolveIdGetters(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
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
        }
    }

    private fun resolveTimestampGetter(lp: XC_LoadPackage.LoadPackageParam, modulePath: String) {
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
        }
    }

    private fun resolveAdapterMethod(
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

    private fun resolveMessageModels(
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

    private fun resolveModelAnchorsIndividually(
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

    private fun buildModelInfo(cls: Class<*>, forcedType: String? = null): ModelInfo? {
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

    private fun hasFieldOfTypeName(cls: Class<*>, typeName: String): Boolean =
        cls.declaredFields.any { !Modifier.isStatic(it.modifiers) && it.type.name == typeName }

    private fun hasCharSequenceField(cls: Class<*>): Boolean =
        cls.declaredFields.any { !Modifier.isStatic(it.modifiers) && it.type == CharSequence::class.java }

    private fun firstField(cls: Class<*>, predicate: (Field) -> Boolean): Field? =
        cls.declaredFields.firstOrNull { !Modifier.isStatic(it.modifiers) && predicate(it) }
            ?.apply { runCatching { isAccessible = true } }

    // ------------------------------------------------------------------------------------------
    // Notification Hooks (Pre-Open Capture & Anti-Retraction)
    // ------------------------------------------------------------------------------------------

    private fun installNotificationHooks(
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
                                    param.args.getOrNull(0)?.let { lastFbUserSession = it }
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
                                    param.args.getOrNull(0)?.let { lastFbUserSession = it }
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

    private fun captureFromNewMessageNotification(notif: Any?) {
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

    private fun unwrapSecretString(obj: Any?): String? {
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

    private fun installThreadSourcePumpHooks(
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
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-ar] installThreadSourcePumpHooks failed: $t")
        }
    }

    private fun extractThreadKeyObjectFromNotification(notif: Any?): Any? {
        if (notif == null) return null
        findFieldByTypeName(notif, THREAD_KEY)?.let { return it }
        val msgObj = findFieldByTypeName(notif, MSG_MODEL) ?: return null
        return findFieldByTypeName(msgObj, THREAD_KEY)
    }

    private fun writeFileAtomicWithBackup(root: File, fileName: String, payload: String) {
        root.mkdirs()
        val target = File(root, fileName)
        if (target.isFile && target.length() > 2L) {
            val prevValid = runCatching { JSONObject(target.readText(Charsets.UTF_8)) }.getOrNull() != null
            if (prevValid) {
                runCatching { target.copyTo(File(root, "$fileName.bak"), overwrite = true) }
            }
        }
        val tmp = File(root, "$fileName.tmp")
        tmp.writeText(payload, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun readTemplateJsonWithBackup(root: File, fileName: String): JSONObject? {
        val primary = File(root, fileName)
        if (primary.isFile) {
            val o = runCatching { JSONObject(primary.readText(Charsets.UTF_8)) }.getOrNull()
            if (o != null) return o
            runCatching { primary.delete() }
            XposedBridge.log("$TAG: [msgr-ar] template-healed corrupt $fileName")
        }
        val bak = File(root, "$fileName.bak")
        if (bak.isFile) {
            val bo = runCatching { JSONObject(bak.readText(Charsets.UTF_8)) }.getOrNull()
            if (bo != null) {
                runCatching { bak.copyTo(primary, overwrite = true) }
                XposedBridge.log("$TAG: [msgr-ar] template-restored $fileName from .bak")
                return bo
            }
            runCatching { bak.delete() }
        }
        return null
    }

    private fun persistPumpTemplateAsync(ctx: Context, tid: Long, cfg: Any, args: Array<Any?>) {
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

    private fun hasPersistedPumpTemplateBucket(ctx: Context, bucket: String): Boolean = runCatching {
        val root = File(ctx.filesDir, VAULT_DIR)
        val doc = readTemplateJsonWithBackup(root, PUMP_TEMPLATE_FILE) ?: return@runCatching false
        val o = doc.optJSONObject(bucket)
        o != null && o.optLong("ver", -1L) == appVersionCode && o.optString("cfgClass").isNotEmpty()
    }.getOrDefault(false)

    private fun hasPersistedPumpTemplate(ctx: Context): Boolean =
        hasPersistedPumpTemplateBucket(ctx, "e2ee") || hasPersistedPumpTemplateBucket(ctx, "open")

    private fun buildColdStartTemplateArgs(ctx: Context, ctor: Constructor<*>, threadId: Long, isE2ee: Boolean): Array<Any?>? {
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
            pumpTemplateLastRenewMs.remove(usedBucket)
            recordIoExecutor.execute {
                runCatching {
                    doc.remove(usedBucket)
                    writeFileAtomicWithBackup(root, PUMP_TEMPLATE_FILE, doc.toString())
                }
            }
        }.getOrNull()
    }

    private fun extractMsysThreadIdFromConfig(cfg: Any?): Long? {
        if (cfg == null) return null
        return runCatching {
            val f = cfg.javaClass.declaredFields.firstOrNull {
                !Modifier.isStatic(it.modifiers) && it.type == String::class.java
            } ?: return@runCatching null
            f.isAccessible = true
            (f.get(cfg) as? String)?.toLongOrNull()?.takeIf { it > 0L }
        }.getOrNull()
    }

    private fun cloneConfigWithThreadId(cfg: Any, threadId: Long): Any? {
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

    private fun extractThreadIdFromThreadKey(tkObj: Any?): Long? {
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

    private fun notifyRecalledMessage(threadId: Long?) {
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

    private fun postRecallAlert(threadId: Long?) {
        lastAnyRecallAlertMs = System.currentTimeMillis()
        val ctx = resolveAppContext() ?: return
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = android.app.NotificationChannel(
                    RECALL_ALERT_CHANNEL_ID,
                    "Recalled Message Alerts",
                    android.app.NotificationManager.IMPORTANCE_HIGH,
                )
                nm.createNotificationChannel(ch)
            }
            val vi = Strings.isVietnamese(ctx)
            val chatName = when {
                threadId != null -> threadTitleCache[threadId]
                    ?: if (threadTitleCache.size <= 1) lastNotifChatName else null
                threadTitleCache.size <= 1 -> lastNotifChatName
                else -> null
            }
            val title = if (!chatName.isNullOrEmpty()) {
                Strings.pick(vi, "Message recalled in $chatName", "Tin nhắn bị thu hồi trong $chatName")
            } else {
                Strings.pick(vi, "Message recalled", "Tin nhắn bị thu hồi")
            }
            val body = Strings.pick(
                vi,
                "New recalled message — open chat & save media fast before it expires!",
                "Có tin nhắn mới bị thu hồi — mở chat & lưu ảnh/video ngay trước khi hết hạn!",
            )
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

    private fun archiveFromObserverCallback(args: Array<out Any?>?): Boolean {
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
        recordIoExecutor.execute {
            runCatching {
                val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR).apply { mkdirs() }
                for ((keys, text) in toWrite) {
                    val hashes = keys.map { hashKey(it) }
                    if (hashes.any { vaultKeyTypes.containsKey(it) }) continue
                    if (hashes.any { File(recDir, "$it.json").exists() }) continue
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

    private fun hasValidatedNetwork(ctx: Context?): Boolean {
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

    private fun findFieldByTypeName(obj: Any?, typeName: String): Any? {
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

    private fun extractThreadIdFromNotification(notif: Any?): Long? {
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

    private fun pumpRecentThreads() {
        val ids = synchronized(recentThreadIds) { recentThreadIds.keys.toList() }
        for (tid in ids.takeLast(3)) {
            pumpThread(tid)
        }
    }

    private fun acquireBriefWakeLockIfScreenOff(durationMs: Long = 5_000L) {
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

    private fun pumpThread(threadId: Long) {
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
            ?: threadSourceTemplateArgs
            ?: resolveAppContext()?.let { ctx ->
                buildColdStartTemplateArgs(ctx, ctor, threadId, isE2ee)?.also { usedColdStart = true }
            }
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
            }
        }
    }

    // ------------------------------------------------------------------------------------------
    // Runtime Hooks: isUnsent + MailboxMessagesAdapter
    // ------------------------------------------------------------------------------------------

    private val isUnsentHook = object : XC_MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
            if (param.result != true) return
            if (inHook.get() == true) return
            val row = param.args.getOrNull(0) as? Int ?: return
            val msgList = param.thisObject ?: return
            inHook.set(true)
            try {
                val keys = extractRowKeys(msgList, row, msg = null)
                recalledKeys.addAll(keys)

                val hasText = !runCatching { textMethod?.invoke(msgList, row) as? String }.getOrNull().isNullOrEmpty()
                val hasSticker = runCatching { stickerIdMethod?.invoke(msgList, row) as? Long }.getOrNull() != null
                val hasAttach = runCatching { hasAttachmentsMethod?.invoke(msgList, row) as? Boolean }.getOrNull() == true

                if (hasText || hasSticker || hasAttach) {
                    param.result = false
                }
            } catch (_: Throwable) {
            } finally {
                inHook.set(false)
            }
        }
    }

    private val adapterHook = object : XC_MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
            if (inHook.get() == true) return
            val msg = param.result ?: return
            val msgList = param.args.getOrNull(0) ?: return
            val row = param.args.getOrNull(7) as? Int ?: return
            if (lastAdapterMethod == null) {
                lastAdapterMethod = (param.method as? Method)?.apply { runCatching { isAccessible = true } }
            }
            if (lastAdapterArgs == null && param.args != null && param.args.size >= 8) {
                lastAdapterArgs = param.args.clone()
            }
            inHook.set(true)
            try {
                val keys = extractRowKeys(msgList, row, msg)
                if (keys.isEmpty()) return

                val isTombstone = tombstoneCls?.isInstance(msg) == true
                val cType = runCatching { contentTypeMethod?.invoke(msgList, row) as? Int }.getOrNull()
                val cSubType = runCatching { contentSubtypeMethod?.invoke(msgList, row) as? Int }.getOrNull()
                val isE2eeUnsend = (cType == 5 && cSubType == 1)
                val hasPoison = hasPoisonMetadata(msg)
                val rawUnsent = runCatching { isUnsentIfaceMethod?.invoke(msgList, row) as? Boolean }.getOrNull() == true
                val senderId = runCatching { senderIdMethod?.invoke(msgList, row) as? Long }.getOrNull() ?: 0L
                val rawDeleted1 = senderId != 0L &&
                    runCatching { deletedBool1Method?.invoke(msgList, row) as? Boolean }.getOrNull() == true
                val rawDeleted2 = senderId != 0L &&
                    runCatching { deletedBool2Method?.invoke(msgList, row) as? Boolean }.getOrNull() == true
                val keyHit = keys.any { it in recalledKeys }
                val wasRecalled = isTombstone || isE2eeUnsend || hasPoison || rawUnsent || rawDeleted1 || rawDeleted2 || keyHit

                if (!isTombstone && !isE2eeUnsend) {
                    // Normal message (or Open Chat recalled message rendered natively after isUnsent=false)
                    if (!wasRecalled) {
                        cacheLive(keys, msg)
                        if (photoModel?.msgCls?.isInstance(msg) == true && photoDumpedLive.compareAndSet(false, true)) {
                            runCatching {
                                val first = (photoMsgListField?.get(msg) as? List<*>)?.firstOrNull()
                                if (first != null) {
                                    XposedBridge.log(
                                        "$TAG: [msgr-ar] photo-dump[live] k=${keys.firstOrNull()} cls=${first.javaClass.simpleName} ${formatPhotoItemFields(first)}"
                                    )
                                }
                            }
                        }
                        logAttachSignatureIfNeeded(msg, msgList, row, keys, cType, cSubType)
                        resolveAppContext()?.let { ctx ->
                            archiveMessageAsync(ctx, msg, keys, msgList, row)
                        }
                    } else {
                        restoreMirroredMediaIfNeeded(keys)
                        val finalMsg = prepareRecalledMessage(msg, forceClone = true, keys = keys)
                        param.result = finalMsg
                        markRecalled(keys, finalMsg, markInstance = true)
                        XposedBridge.log(
                            "$TAG: [msgr-ar] recalled(A) ${finalMsg.javaClass.simpleName} k=${keys.firstOrNull()} " +
                                "poison=$hasPoison unsent=$rawUnsent del=$rawDeleted1/$rawDeleted2 key=$keyHit cloned=${finalMsg !== msg}"
                        )
                    }
                    return
                }

                // Case B: Tombstone or E2EE-wiped row -> restore from live RAM cache, then Disk Vault, then notif fallback
                recalledKeys.addAll(keys)
                val cached = keys.firstNotNullOfOrNull { liveCache[it]?.takeIf(::isUsableMessageForCache) }
                if (cached != null) {
                    restoreMirroredMediaIfNeeded(keys)
                    val isPhotoCached = photoModel?.msgCls?.isInstance(cached) == true
                    val stablePhoto = isPhotoCached && isRecalledInstance(cached) && isAlreadyPromotedPhoto(cached)
                    val primaryKey = keys.firstOrNull() ?: ""
                    val minScore = photoPromotedMinScore[primaryKey] ?: 0
                    val nowMs = System.currentTimeMillis()
                    val shouldRetryUpgrade = stablePhoto && minScore < 2 &&
                        (nowMs - (photoUpgradeLastCheckMs[primaryKey] ?: 0L)) > 15_000L
                    if (stablePhoto && !shouldRetryUpgrade) {
                        param.result = cached
                        return
                    }
                    if (shouldRetryUpgrade) {
                        photoUpgradeLastCheckMs[primaryKey] = nowMs
                    }
                    val finalMsg = prepareRecalledMessage(cached, forceClone = !stablePhoto, keys = keys)
                    if (isUsableMessageForCache(finalMsg)) {
                        if (isPhotoCached && isAlreadyPromotedPhoto(finalMsg)) {
                            cacheLive(keys, finalMsg)
                            markRecalled(keys, finalMsg, markInstance = true)
                        } else if (isPhotoCached) {
                            registerPhotoUriKeys(finalMsg, keys)
                            markRecalled(keys, finalMsg, markInstance = (finalMsg !== cached))
                        } else {
                            markRecalled(keys, finalMsg, markInstance = (finalMsg !== cached))
                        }
                        param.result = finalMsg
                        if (!shouldRetryUpgrade) {
                            XposedBridge.log(
                                "$TAG: [msgr-ar] recalled(B-cache) ${finalMsg.javaClass.simpleName} k=${keys.firstOrNull()} " +
                                    "tomb=$isTombstone e2ee=$isE2eeUnsend cloned=${finalMsg !== cached}"
                            )
                        }
                        return
                    }
                    XposedBridge.log(
                        "$TAG: [msgr-ar] recalled(B-cache-empty) ${cached.javaClass.simpleName} k=${keys.firstOrNull()} -> falling back to disk"
                    )
                }

                val ctx = resolveAppContext()
                if (ctx != null) {
                    val restored = restoreFromDiskVault(ctx, msg, keys)
                    if (restored != null) {
                        val pendingVid = isPendingLocalVideo(restored)
                        val finalMsg = prepareRecalledMessage(restored, forceClone = true, keys = keys)
                        val isPhotoRestored = photoModel?.msgCls?.isInstance(finalMsg) == true
                        val photoReady = !isPhotoRestored || isAlreadyPromotedPhoto(finalMsg)
                        if (isPhotoRestored && !photoReady) {
                            registerPhotoUriKeys(finalMsg, keys)
                        }
                        if (!pendingVid && photoReady) {
                            cacheLive(keys, if (isPhotoRestored) finalMsg else restored)
                        }
                        param.result = finalMsg
                        markRecalled(keys, finalMsg, markInstance = true)
                        val pendInfo = when {
                            pendingVid -> " pendingMp4=true"
                            !photoReady -> " pendingPhoto=true"
                            else -> ""
                        }
                        XposedBridge.log(
                            "$TAG: [msgr-ar] recalled(B-disk) ${finalMsg.javaClass.simpleName} k=${keys.firstOrNull()} " +
                                "tomb=$isTombstone e2ee=$isE2eeUnsend cloned=${finalMsg !== restored}$pendInfo"
                        )
                        return
                    }
                }

                // Notification text fallback (for messages recalled before ever opening chat)
                val notifText = keys.firstNotNullOfOrNull { notifTextFallback[it] }
                if (!notifText.isNullOrEmpty()) {
                    val rebuilt = buildTextMessageFromTombstone(msg, notifText)
                    if (rebuilt != null) {
                        cacheLive(keys, rebuilt)
                        param.result = rebuilt
                        markRecalled(keys, rebuilt)
                        return
                    }
                }
                XposedBridge.log(
                    "$TAG: [msgr-ar] recalled(B-MISS) ${msg.javaClass.simpleName} keys=${keys.joinToString(",")} " +
                        "tomb=$isTombstone e2ee=$isE2eeUnsend poison=$hasPoison unsent=$rawUnsent del=$rawDeleted1/$rawDeleted2"
                )
            } catch (_: Throwable) {
            } finally {
                inHook.set(false)
            }
        }
    }

    private fun extractRowKeys(msgList: Any, row: Int, msg: Any?): List<String> {
        val out = LinkedHashSet<String>()
        if (msg != null) {
            out.addAll(extractSa7Keys(msg))
        }
        val r1 = runCatching { id1Method?.invoke(msgList, row) as? String }.getOrNull()
        val r2 = runCatching { id2Method?.invoke(msgList, row) as? String }.getOrNull()
        if (!r1.isNullOrEmpty()) out.add(r1)
        if (!r2.isNullOrEmpty()) out.add(r2)
        val senderId = runCatching { senderIdMethod?.invoke(msgList, row) as? Long }.getOrNull()
        val tsMs = runCatching { timestampMethod?.invoke(msgList, row) as? Long }.getOrNull()
        if (senderId != null && senderId != 0L && tsMs != null && tsMs > 0L) {
            out.add("$senderId:$tsMs")
        }
        return out.toList()
    }

    private fun isUsableMessageForCache(msg: Any): Boolean = when {
        photoModel?.msgCls?.isInstance(msg) == true -> {
            val list = runCatching { photoMsgListField?.get(msg) as? List<*> }.getOrNull()
            list != null && list.any { it != null }
        }
        videoModel?.msgCls?.isInstance(msg) == true ->
            runCatching { videoMsgField?.get(msg) }.getOrNull() != null
        textModel?.msgCls?.isInstance(msg) == true -> {
            val text = runCatching { (textMsgCharField?.get(msg) as? CharSequence)?.toString() }.getOrNull()
            !text.isNullOrEmpty() && !isPlaceholderTombstoneText(text)
        }
        else -> true
    }

    private fun registerPhotoUriKeys(msg: Any, keys: List<String>) {
        if (keys.isEmpty() || photoModel?.msgCls?.isInstance(msg) != true) return
        val list = runCatching { photoMsgListField?.get(msg) as? List<*> }.getOrNull() ?: return
        for (item in list) {
            if (item == null) continue
            for (f in item.javaClass.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val s = runCatching {
                    f.isAccessible = true
                    when (val v = f.get(item)) {
                        is String -> v
                        is Uri -> v.toString()
                        else -> null
                    }
                }.getOrNull() ?: continue
                if (s.contains(".tam-attachment/") || s.startsWith("https://") || s.startsWith("http://")) {
                    photoUriToCacheKeys.getOrPut(s) { ConcurrentHashMap.newKeySet() }.addAll(keys)
                }
            }
        }
    }

    private fun cacheLive(keys: List<String>, msg: Any) {
        if (!isUsableMessageForCache(msg)) return
        if (photoModel?.msgCls?.isInstance(msg) == true) {
            registerPhotoUriKeys(msg, keys)
        }
        for (k in keys) {
            liveCache[k] = msg
        }
    }

    private fun evictLiveCache(keys: List<String>) {
        for (k in keys) {
            liveCache.remove(k)
        }
    }

    private fun recalledPrefix(): String =
        Strings.pick(Strings.isVietnamese(resolveAppContext()), "[Recalled] ", "[Đã thu hồi] ")

    private fun applyPrefix(raw: CharSequence): String {
        val s = raw.toString()
        if (s.startsWith("[Recalled] ") || s.startsWith("[Đã thu hồi] ") || s.startsWith("[unsent] ")) return s
        return recalledPrefix() + s
    }

    private fun withRecalledPrefix(textMsg: Any): Any {
        return runCatching {
            val charField = textMsgCharField ?: return textMsg
            val raw = charField.get(textMsg) as? CharSequence ?: return textMsg
            val prefixed = applyPrefix(raw)
            if (prefixed == raw.toString()) return textMsg
            val builder = toBuilderMethod?.invoke(textMsg) ?: return textMsg
            val bCharField = textBuilderCharField ?: return textMsg
            bCharField.set(builder, prefixed)
            sanitizeBuilderMetadataMaps(builder, stripSpannable = true)
            val buildM = textModel?.buildMethod ?: return textMsg
            buildM.invoke(builder) ?: textMsg
        }.getOrDefault(textMsg)
    }

    private fun cloneRecalledMessage(msg: Any): Any {
        return runCatching {
            val builder = toBuilderMethod?.invoke(msg) ?: return msg
            sanitizeBuilderMetadataMaps(builder, stripSpannable = true)
            val buildM = baseBuilderBuildMethod
                ?: listOfNotNull(
                    textModel,
                    photoModel,
                    videoModel,
                    audioModel,
                    docModel,
                    stickerModel,
                    stickerAssetModel,
                    xmaModel,
                ).firstOrNull { it.msgCls.isInstance(msg) }?.buildMethod
                ?: return msg
            buildM.invoke(builder) ?: msg
        }.getOrDefault(msg)
    }

    private fun isEmojiOnlyText(msg: Any?): Boolean {
        if (msg == null || textModel?.msgCls?.isInstance(msg) != true) return false
        return runCatching { textMsgBoolField?.getBoolean(msg) == true }.getOrDefault(false)
    }

    private val tombstoneTextRegex = Regex(
        "(deleted|unsent|removed)\\s+(a|an|this)\\s+(message|photo|video|voice message|attachment|sticker)|đã\\s+(gỡ|xóa|xoá|thu hồi)\\s+(một\\s+)?(tin nhắn|ảnh|hình ảnh|video|tệp|nhãn dán)",
        RegexOption.IGNORE_CASE,
    )

    private fun isPlaceholderTombstoneText(s: String?): Boolean {
        if (s.isNullOrBlank()) return false
        val t = s.trim()
        if (t.length > 140) return false
        if (t.startsWith("[Recalled]", ignoreCase = true) || t.startsWith("[Đã thu hồi]", ignoreCase = true)) {
            return true
        }
        return tombstoneTextRegex.containsMatchIn(t)
    }

    private fun uriQualityScore(uri: String): Int = when {
        uri.contains("content_type=1") -> 2
        uri.contains("content_type=0") -> 0
        else -> 1
    }

    private fun resolveLocalPhotoCandidate(
        ctx: Context?,
        keys: List<String>,
        rawUri: String,
        allowAnyMediaFallback: Boolean = true,
    ): Pair<String, Int>? {
        val rawScore = uriQualityScore(rawUri)
        var bestUri: String? = null
        var bestScore = -1
        var bestSize = -1L

        fun consider(file: File, score: Int) {
            if (!file.isFile) return
            val len = file.length()
            if (len <= 0L) return
            if (score > bestScore || (score == bestScore && len > bestSize)) {
                bestUri = Uri.fromFile(file).toString()
                bestScore = score
                bestSize = len
            }
        }

        if (rawUri.startsWith("file://")) {
            val p = extractLocalFilePath(rawUri)
            if (p != null) {
                val f = File(p)
                if (f.isFile && f.length() > 0L) {
                    bestUri = rawUri
                    bestScore = rawScore
                    bestSize = f.length()
                    if (rawScore >= 2) return bestUri!! to bestScore
                }
            }
        }
        if (ctx == null) return bestUri?.let { it to bestScore }
        val mediaDir = File(File(ctx.filesDir, VAULT_DIR), MEDIA_DIR)
        // 0) Fast in-memory cache populated immediately on mirror (avoids JSON flush race)
        mirroredUriPathCache[rawUri]?.let { cachedPath ->
            val cf = File(cachedPath)
            if (cf.isFile && cf.length() > 0L) {
                consider(cf, rawScore)
                if (bestScore >= 2) return bestUri!! to bestScore
            }
        }
        // 1) Fast path: check TAM mapping -> prefer mirrored vault copy if present, else bank file
        if (rawUri.startsWith("msys://")) {
            val tam = resolveTamMapping(ctx, rawUri)
            if (tam != null) {
                val safeName = File(tam.localPath).name.replace(Regex("[^a-zA-Z0-9._-]"), "_").takeLast(48)
                val vaultFile = File(mediaDir, "${hashKey(tam.localPath).take(24)}_$safeName")
                if (vaultFile.isFile && vaultFile.length() > 0L) {
                    consider(vaultFile, rawScore)
                } else {
                    consider(File(tam.localPath), rawScore)
                }
                if (bestScore >= 2) return bestUri!! to bestScore
            }
        }
        // 2) Vault record JSON lookup: prefer content_type=1 over content_type=0, then largest non-empty file
        if (keys.isNotEmpty()) {
            val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
            val tamPkPrefix = if (rawUri.contains(".tam-attachment/")) {
                val rest = rawUri.substringAfter(".tam-attachment/")
                val pk = rest.substringBefore('/')
                if (pk.isNotEmpty() && pk.all { it in '0'..'9' }) ".tam-attachment/$pk/" else null
            } else null
            for (k in keys) {
                val rf = File(recDir, "${hashKey(k)}.json")
                if (!rf.isFile) continue
                val mediaMap = runCatching { JSONObject(rf.readText(Charsets.UTF_8)).optJSONObject("media") }.getOrNull() ?: continue
                var matchedInRecord = false
                val exactFileName = mediaMap.optString(rawUri)
                if (exactFileName.isNotEmpty()) {
                    val vf = File(mediaDir, exactFileName)
                    if (vf.isFile && vf.length() > 0L) {
                        consider(vf, rawScore)
                        matchedInRecord = true
                    }
                }
                if (tamPkPrefix != null) {
                    val it = mediaMap.keys()
                    while (it.hasNext()) {
                        val mk = it.next()
                        if (!mk.contains(tamPkPrefix)) continue
                        val fileName = mediaMap.optString(mk)
                        if (fileName.isEmpty()) continue
                        val vf = File(mediaDir, fileName)
                        if (vf.isFile && vf.length() > 0L) {
                            consider(vf, uriQualityScore(mk))
                            matchedInRecord = true
                        }
                    }
                }
                if (!matchedInRecord && allowAnyMediaFallback) {
                    val it = mediaMap.keys()
                    while (it.hasNext()) {
                        val mk = it.next()
                        val fileName = mediaMap.optString(mk)
                        if (fileName.isEmpty()) continue
                        val vf = File(mediaDir, fileName)
                        if (vf.isFile && vf.length() > 0L) {
                            consider(vf, uriQualityScore(mk))
                        }
                    }
                }
            }
        }
        return bestUri?.let { it to bestScore }
    }

    private fun resolveLocalUriForPhoto(
        ctx: Context?,
        keys: List<String>,
        rawUri: String,
        allowAnyMediaFallback: Boolean = true,
    ): String? = resolveLocalPhotoCandidate(ctx, keys, rawUri, allowAnyMediaFallback)?.first

    private fun logAttachSignatureIfNeeded(
        msg: Any,
        msgList: Any,
        row: Int,
        keys: List<String>,
        cType: Int?,
        cSubType: Int?,
    ) {
        if (!attachTypeMetaLoaded) {
            resolveAppContext()?.let { ctx -> loadAttachTypeMetaIfNeeded(File(ctx.filesDir, VAULT_DIR)) }
        }
        if (learnedAttachTypeCol >= 0 && learnedGifTypeVal > 0) return
        if (loggedAttachSigs.size >= 32) return
        val kind = when {
            stickerAssetModel?.msgCls?.isInstance(msg) == true -> "SA"
            photoModel?.msgCls?.isInstance(msg) == true -> "PH"
            videoModel?.msgCls?.isInstance(msg) == true -> "VID"
            else -> return
        }
        val samplePhoto = (when (kind) {
            "SA" -> runCatching { stickerAssetMsgPhotoField?.get(msg) }.getOrNull()
            "VID" -> runCatching { videoMsgField?.get(msg) }.getOrNull()
            else -> runCatching { (photoMsgListField?.get(msg) as? List<*>)?.firstOrNull() }.getOrNull()
        }) ?: return
        var mime = "unknown"
        var hasTamKey = false
        var hasTamUri = false
        var hasFbcdn = false
        var hasFbsbx = false
        var hasEntity6 = false
        var hasGifHint = false
        val enumNames = LinkedHashSet<String>()
        val urlExts = LinkedHashSet<String>()
        var hasT59 = false
        runCatching {
            if (kind == "VID") {
                val uris = ArrayList<String>()
                collectTamUrisRecursive(samplePhoto, uris, Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>()), includeHttp = true)
                for (u in uris) {
                    if (u.contains(".tam-attachment/")) hasTamUri = true
                    if (u.contains("fbcdn.net")) hasFbcdn = true
                    if (u.contains("fbsbx.com")) hasFbsbx = true
                    if (u.contains("/v/t59.2708-21/")) hasT59 = true
                    if (u.contains("entity_type=6")) hasEntity6 = true
                    urlExts.add(u.substringBefore('?').substringAfterLast('.').take(6))
                }
                for (f in samplePhoto.javaClass.declaredFields) {
                    if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                    f.isAccessible = true
                    when (val v = f.get(samplePhoto)) {
                        is Enum<*> -> enumNames.add(v.name)
                        is String -> {
                            if (v.startsWith("video/") && mime == "unknown") mime = v
                            if (v.contains("GIF", ignoreCase = true)) hasGifHint = true
                        }
                        else -> Unit
                    }
                }
            } else {
                for (f in samplePhoto.javaClass.declaredFields) {
                    if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                    f.isAccessible = true
                    when (val v = f.get(samplePhoto)) {
                        is String -> when {
                            v.startsWith("image/") && mime == "unknown" -> {
                                mime = v
                                if (v.equals("image/gif", ignoreCase = true)) hasGifHint = true
                            }
                            v.startsWith("tam-photo:") || v.startsWith("tam-thumbnail:") -> hasTamKey = true
                            v.contains(".tam-attachment/") -> hasTamUri = true
                            v.contains("fbcdn.net") -> hasFbcdn = true
                            v.contains("fbsbx.com") -> hasFbsbx = true
                            v.contains("/v/t59.2708-21/") -> hasT59 = true
                            v.contains("entity_type=6") -> hasEntity6 = true
                            v.contains("GIPHY", ignoreCase = true) || v.contains("Tenor", ignoreCase = true) -> hasGifHint = true
                        }
                        is Uri -> {
                            val s = v.toString()
                            if (s.contains(".tam-attachment/")) hasTamUri = true
                            if (s.contains("fbcdn.net")) hasFbcdn = true
                            if (s.contains("fbsbx.com")) hasFbsbx = true
                            if (s.contains("/v/t59.2708-21/")) hasT59 = true
                            if (s.contains("entity_type=6")) hasEntity6 = true
                        }
                        else -> Unit
                    }
                }
            }
        }
        val effectiveKind = if (kind == "PH" && (hasGifHint || hasEntity6 || (mime == "image/webp" && hasFbsbx))) "GIF" else kind
        val mode = if (hasTamUri) "e2ee" else "open"
        val sigKey = "$effectiveKind:$mode:$mime:$hasFbsbx:$hasFbcdn:$hasT59"
        if (!loggedAttachSigs.add(sigKey)) return

        runCatching {
            val wrap = coldAttachWrapperMethod
            val msgRs = findCqlResultSet(msgList)
            val attRs: Any? = run {
                val fromWrap = if (wrap != null) {
                    val w = runCatching { wrap.invoke(null, msgList, row) }.getOrNull()
                    if (w != null) findCqlResultSet(w) ?: w else null
                } else null
                if (fromWrap != null) fromWrap
                else if (msgRs != null && msgRs.javaClass.name == CQL_RESULT_SET_IMPL) {
                    val cl = msgList.javaClass.classLoader ?: return@run null
                    val attM = ensureColdAttachMethods(cl)?.first ?: return@run null
                    runCatching { attM.invoke(null, msgRs, row) }.getOrNull()
                } else null
            }
            if (attRs == null) {
                XposedBridge.log("$TAG: [msgr-ar] att-sig $sigKey k=${keys.firstOrNull()} cType=$cType/$cSubType attRs=NULL")
                return
            }
            val attCls = attRs.javaClass
            val cnt = runCatching { attCls.getMethod("getCount").invoke(attRs) as? Int }.getOrNull() ?: 0
            val colLimit = runCatching {
                val f = attCls.getDeclaredField("mColumnCount").apply { isAccessible = true }
                (f.get(attRs) as? Number)?.toInt()?.coerceIn(1, 320)
            }.getOrNull() ?: 260
            val nIntM = runCatching { attCls.getMethod("getNullableInteger", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
            val intM = runCatching { attCls.getMethod("getInteger", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
            val nBoolM = runCatching { attCls.getMethod("getNullableBoolean", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
            val boolM = runCatching { attCls.getMethod("getBoolean", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
            val strM = runCatching { attCls.getMethod("getString", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
            val nLongM = runCatching { attCls.getMethod("getNullableLong", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
            val longM = runCatching { attCls.getMethod("getLong", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType) }.getOrNull()
            val ints = ArrayList<String>()
            val bools = ArrayList<String>()
            val longs = ArrayList<String>()
            val strs = ArrayList<String>()
            val smallIntSnapshot = HashMap<Int, Int>()
            if (cnt > 0) {
                for (col in 0 until colLimit) {
                    val iv = nIntM?.let { try { it.invoke(attRs, 0, col) as? Int } catch (_: Throwable) { null } }
                        ?: intM?.let { try { it.invoke(attRs, 0, col) as? Int } catch (_: Throwable) { null } }
                    if (iv != null && iv != 0 && ints.size < 40) ints.add("c$col=$iv")
                    if (iv != null && iv in 1..20) smallIntSnapshot[col] = iv
                    val bv = nBoolM?.let { try { it.invoke(attRs, 0, col) as? Boolean } catch (_: Throwable) { null } }
                        ?: boolM?.let { try { it.invoke(attRs, 0, col) as? Boolean } catch (_: Throwable) { null } }
                    if (bv == true && bools.size < 40) bools.add("c$col")
                    val lv = nLongM?.let { try { it.invoke(attRs, 0, col) as? Long } catch (_: Throwable) { null } }
                        ?: longM?.let { try { it.invoke(attRs, 0, col) as? Long } catch (_: Throwable) { null } }
                    if (lv != null && lv in 1L..999L && longs.size < 30) longs.add("c$col=$lv")
                    val sv = strM?.let {
                        try { it.invoke(attRs, 0, col) as? String } catch (_: Throwable) { null }
                    }
                    if (!sv.isNullOrEmpty() && sv.length <= 48 && strs.size < 20) {
                        val low = sv.lowercase()
                        if (low.startsWith("image/") || low.startsWith("video/") || low.startsWith("audio/") ||
                            low.contains("sticker") || low.contains("gif") || low.contains("webp") ||
                            low.contains("png") || low.contains("jpeg") || low.contains("photo") ||
                            low.contains("entity") || low.contains("attachment")
                        ) {
                            strs.add("c$col=$sv")
                        }
                    }
                }
                resolveAppContext()?.let { ctx ->
                    recordAndLearnAttachTypeCol(ctx, effectiveKind, colLimit, smallIntSnapshot)
                }
            }
            val msgStrLen = if (kind == "SA") {
                runCatching { (stickerAssetMsgStrField?.get(msg) as? String)?.length }.getOrNull() ?: -1
            } else -1
            XposedBridge.log(
                "$TAG: [msgr-ar] att-sig $sigKey k=${keys.firstOrNull()} cType=$cType/$cSubType " +
                    "cnt=$cnt cols=$colLimit rs=${attCls.simpleName} hasTamKey=$hasTamKey saStrLen=$msgStrLen " +
                    "enums=$enumNames exts=$urlExts ints=$ints boolsT=$bools longs=$longs strs=$strs"
            )
        }
    }

    private fun cloneParcelable(p: Parcelable, cl: ClassLoader): Parcelable? {
        val parcel = Parcel.obtain()
        return try {
            p.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val cls = Class.forName(p.javaClass.name, false, cl)
            @Suppress("UNCHECKED_CAST")
            val creator = cls.getField("CREATOR").get(null) as Parcelable.Creator<Any>
            creator.createFromParcel(parcel) as? Parcelable
        } catch (_: Throwable) {
            null
        } finally {
            parcel.recycle()
        }
    }

    private fun formatPhotoItemFields(item: Any): String {
        val sb = StringBuilder()
        var c: Class<*>? = item.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                val valStr = runCatching {
                    f.isAccessible = true
                    when (val v = f.get(item)) {
                        null -> "null"
                        is String -> when {
                            v.contains("://") -> "${v.substringBefore("://")}://...${v.takeLast(22)}(len=${v.length})"
                            v.length > 44 -> "${v.take(24)}...${v.takeLast(12)}(len=${v.length})"
                            else -> "\"$v\""
                        }
                        is Uri -> {
                            val s = v.toString()
                            "Uri(${s.substringBefore("://")}://...${s.takeLast(22)})"
                        }
                        is Boolean, is Number, is Char -> v.toString()
                        is Enum<*> -> "Enum(${v.name})"
                        is Collection<*> -> "Col(n=${v.size})"
                        is Map<*, *> -> "Map(n=${v.size})"
                        else -> v.javaClass.simpleName
                    }
                }.getOrDefault("err")
                if (valStr != "null" && valStr != "0" && valStr != "false") {
                    if (sb.isNotEmpty()) sb.append(" ")
                    sb.append(f.name).append(':').append(f.type.simpleName).append('=').append(valStr)
                }
            }
            c = c.superclass
        }
        return sb.toString()
    }

    private fun promoteThumbnailToFullRes(msg: Any, keys: List<String> = emptyList()) {
        val isPhotoMsg = photoModel?.msgCls?.isInstance(msg) == true
        val isStickerAssetMsg = !isPhotoMsg && stickerAssetModel?.msgCls?.isInstance(msg) == true
        val rawList: List<*>? = when {
            isPhotoMsg -> runCatching { photoMsgListField?.get(msg) as? List<*> }.getOrNull()
            isStickerAssetMsg -> runCatching { stickerAssetMsgPhotoField?.get(msg)?.let { listOf(it) } }.getOrNull()
            else -> return
        }
        if (rawList.isNullOrEmpty()) {
            XposedBridge.log(
                "$TAG: [msgr-ar] photo-fix EMPTY k=${keys.firstOrNull()} list=${if (rawList == null) "null" else "0"}"
            )
            return
        }
        val cl = msg.javaClass.classLoader
        val list = ArrayList<Any?>(rawList.size)
        var anyCloned = false
        for (orig in rawList) {
            val cloned = if (orig is Parcelable && cl != null) cloneParcelable(orig, cl) else null
            if (cloned != null) {
                list.add(cloned)
                anyCloned = true
            } else {
                list.add(orig)
            }
        }
        if (anyCloned) {
            if (isPhotoMsg) {
                runCatching {
                    val copyOf = immutableListCopyOf
                    val newList = if (copyOf != null) copyOf.invoke(null, list.filterNotNull()) else list.filterNotNull()
                    photoMsgListField?.set(msg, newList)
                }
            } else if (isStickerAssetMsg) {
                runCatching {
                    list.firstOrNull()?.let { stickerAssetMsgPhotoField?.set(msg, it) }
                }
            }
        }
        val ctx = resolveAppContext()
        for ((idx, item) in list.withIndex()) {
            if (item == null) continue
            runCatching {
                var thumbKeyField: Field? = null
                var fullKeyField: Field? = null
                val extraKeys = LinkedHashSet<String>()
                val strUriFields = ArrayList<Pair<Field, String>>()
                val uriFields = ArrayList<Pair<Field, Uri>>()
                for (f in item.javaClass.declaredFields) {
                    if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                    f.isAccessible = true
                    when (val v = f.get(item)) {
                        is String -> when {
                            v.startsWith("tam-thumbnail:") -> {
                                thumbKeyField = f
                                v.removePrefix("tam-thumbnail:").substringBefore(':').takeIf { it.length >= 6 }?.let(extraKeys::add)
                            }
                            v.startsWith("tam-photo:") -> {
                                fullKeyField = f
                                v.removePrefix("tam-photo:").substringBefore(':').takeIf { it.length >= 6 }?.let(extraKeys::add)
                            }
                            v.startsWith("msys://") || v.startsWith("https://") || v.startsWith("http://") || v.startsWith("file://") ->
                                strUriFields.add(f to v)
                        }
                        is Uri -> {
                            val s = v.toString()
                            if (s.startsWith("msys://") || s.startsWith("https://") || s.startsWith("http://") || s.startsWith("file://")) {
                                uriFields.add(f to v)
                            }
                        }
                    }
                }
                val itemLookupKeys = if (extraKeys.isEmpty()) keys else (keys + extraKeys).distinct()
                // Evaluate all URI candidates and pick content_type=1 over content_type=0,
                // tie-breaking by largest non-empty local file size.
                val allowAnyFallback = (list.size == 1)
                val seenUris = HashSet<String>()
                var preferredStr: String? = null
                var bestScore = -1
                var bestSize = -1L
                val candidateUris = ArrayList<String>(strUriFields.size + uriFields.size)
                for ((_, u) in strUriFields) candidateUris.add(u)
                for ((_, u) in uriFields) candidateUris.add(u.toString())
                for (u in candidateUris) {
                    if (!seenUris.add(u)) continue
                    val resolved = resolveLocalPhotoCandidate(ctx, itemLookupKeys, u, allowAnyFallback) ?: continue
                    val size = extractLocalFilePath(resolved.first)?.let { File(it).length() } ?: 0L
                    if (size <= 0L) continue
                    if (resolved.second > bestScore || (resolved.second == bestScore && size > bestSize)) {
                        preferredStr = resolved.first
                        bestScore = resolved.second
                        bestSize = size
                    }
                }
                // Fast-recall race: when Messenger recalls an E2EE photo right before TAM finishes writing
                // the mapping/file (usually 1-4s), waiting briefly off the UI thread resolves it on the
                // very first render instead of handing a dead msys:// spinner to Fresco.
                if (preferredStr == null && ctx != null && Looper.myLooper() != Looper.getMainLooper() &&
                    seenUris.any { it.contains(".tam-attachment/") }
                ) {
                    val nowWait = System.currentTimeMillis()
                    if (nowWait - (photoWaitWindowStartMs.get() ?: 0L) > 15_000L) {
                        photoWaitWindowStartMs.set(nowWait)
                        photoWaitWindowSpentMs.set(0L)
                    }
                    val spentBefore = photoWaitWindowSpentMs.get() ?: 0L
                    val remainingBudget = (4_000L - spentBefore).coerceAtMost(2_500L)
                    if (remainingBudget >= 200L) {
                        val startWait = System.currentTimeMillis()
                        val deadline = startWait + remainingBudget
                        while (preferredStr == null && System.currentTimeMillis() < deadline) {
                            try {
                                Thread.sleep(200L)
                            } catch (_: InterruptedException) {
                                break
                            }
                            for (u in seenUris) {
                                val resolved = resolveLocalPhotoCandidate(ctx, itemLookupKeys, u, allowAnyFallback) ?: continue
                                val size = extractLocalFilePath(resolved.first)?.let { File(it).length() } ?: 0L
                                if (size <= 0L) continue
                                if (resolved.second > bestScore || (resolved.second == bestScore && size > bestSize)) {
                                    preferredStr = resolved.first
                                    bestScore = resolved.second
                                    bestSize = size
                                }
                            }
                        }
                        val waitedMs = System.currentTimeMillis() - startWait
                        photoWaitWindowSpentMs.set(spentBefore + waitedMs)
                        if (preferredStr != null) {
                            XposedBridge.log(
                                "$TAG: [msgr-ar] photo-wait ok k=${keys.firstOrNull()} waited=${waitedMs}ms bytes=$bestSize score=$bestScore"
                            )
                        } else {
                            XposedBridge.log(
                                "$TAG: [msgr-ar] photo-wait timeout k=${keys.firstOrNull()} waited=${waitedMs}ms"
                            )
                        }
                    }
                }
                var keyRw = 0
                val rewrittenCount = if (preferredStr != null) {
                    var cnt = 0
                    for ((f, v) in strUriFields) {
                        if (v != preferredStr) { f.set(item, preferredStr); cnt++ }
                    }
                    val preferredUri = Uri.parse(preferredStr)
                    for ((f, v) in uriFields) {
                        if (v.toString() != preferredStr) { f.set(item, preferredUri); cnt++ }
                    }
                    // Clear tam-photo:/tam-thumbnail: stable cache keys when rewriting to local file://
                    // (matching OPEN_PHOTO, GIF, and STICKER_ASSET) so Messenger/TAM never stalls
                    // on a missing/in-flight keyed cache entry showing blur + spinner.
                    if (fullKeyField != null && fullKeyField.get(item) != null) {
                        fullKeyField.set(item, null)
                        keyRw++
                    }
                    if (thumbKeyField != null && thumbKeyField.get(item) != null) {
                        thumbKeyField.set(item, null)
                        keyRw++
                    }
                    // Give each restored photo a deterministic UUID derived from its local file name
                    // so cold-start photos don't all collide on the template's shared photo UUID.
                    val localName = extractLocalFilePath(preferredStr)?.let { File(it).name }
                    if (localName != null) {
                        val detUuid = java.util.UUID.nameUUIDFromBytes(localName.toByteArray(Charsets.UTF_8)).toString().uppercase()
                        for (f in item.javaClass.declaredFields) {
                            if (Modifier.isStatic(f.modifiers) || f.type != String::class.java) continue
                            if (f === fullKeyField || f === thumbKeyField) continue
                            runCatching {
                                f.isAccessible = true
                                val sv = f.get(item) as? String ?: return@runCatching
                                if (sv.length == 36 && sv[8] == '-' && sv[13] == '-' && sv[18] == '-' && sv[23] == '-' &&
                                    sv.all { c -> c == '-' || c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } &&
                                    sv != detUuid
                                ) {
                                    f.set(item, detUuid)
                                }
                            }
                        }
                    }
                    applyRealPhotoBoundsIfTemplate(item, preferredStr)
                    // Clear stale pending/loading/blur state flags inherited from an in-flight
                    // E2EE Photo template (verified against clean E2EE Photo records: int flag=0,
                    // boxed Integer state fields=null) so Messenger stops drawing blur + spinner
                    // over a valid local file:// JPEG.
                    var stateRw = 0
                    if (isPhotoMsg) {
                        for (f in item.javaClass.declaredFields) {
                            if (Modifier.isStatic(f.modifiers)) continue
                            runCatching {
                                f.isAccessible = true
                                when (f.type) {
                                    Int::class.javaPrimitiveType -> {
                                        if (f.getInt(item) == 1) {
                                            f.setInt(item, 0)
                                            stateRw++
                                        }
                                    }
                                    java.lang.Integer::class.java -> {
                                        val iv = f.get(item) as? Int
                                        if (iv != null && iv in 1..3) {
                                            f.set(item, null)
                                            stateRw++
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (stateRw > 0) keyRw += stateRw
                    if (isPhotoMsg && idx == 0 && photoDumpedRecalled.compareAndSet(false, true)) {
                        XposedBridge.log(
                            "$TAG: [msgr-ar] photo-dump[recalled] k=${keys.firstOrNull()} cls=${item.javaClass.simpleName} ${formatPhotoItemFields(item)}"
                        )
                    }
                    cnt
                } else {
                    // Do not overwrite fullKeyField with thumbKey when unresolved (especially on multi-photo
                    // albums where sibling items finish downloading at different times); only switch to an
                    // already-mapped URI if present.
                    if (strUriFields.size >= 2) {
                        val fallback = strUriFields.firstOrNull { (_, u) ->
                            ctx != null && resolveTamMapping(ctx, u) != null
                        }?.second
                        if (fallback != null) {
                            for ((f, v) in strUriFields) {
                                if (v != fallback) f.set(item, fallback)
                            }
                        }
                    }
                    if (uriFields.size >= 2) {
                        val fallback = uriFields.firstOrNull { (_, u) ->
                            ctx != null && resolveTamMapping(ctx, u.toString()) != null
                        }?.second
                        if (fallback != null) {
                            for ((f, v) in uriFields) {
                                if (v != fallback) f.set(item, fallback)
                            }
                        }
                    }
                    -1
                }
                if (rewrittenCount != 0 || keyRw != 0 || preferredStr == null) {
                    val itemTag = if (list.size > 1) " item=${idx + 1}/${list.size}" else ""
                    XposedBridge.log(
                        "$TAG: [msgr-ar] photo-fix k=${keys.firstOrNull()}$itemTag strUris=${strUriFields.size} " +
                            "pref=${preferredStr?.takeLast(40) ?: "NULL"} score=$bestScore bytes=$bestSize rw=$rewrittenCount keyRw=$keyRw"
                    )
                }
                if (bestScore >= 0) {
                    val pk = keys.firstOrNull()
                    if (pk != null) {
                        val prev = photoPromotedMinScore[pk]
                        if (idx == 0 || prev == null || bestScore < prev) {
                            photoPromotedMinScore[pk] = bestScore
                        }
                    }
                }
            }
        }
    }

    private fun isAlreadyPromotedPhoto(msg: Any): Boolean {
        if (photoModel?.msgCls?.isInstance(msg) != true) return false
        val list = runCatching { photoMsgListField?.get(msg) as? List<*> }.getOrNull() ?: return false
        if (list.isEmpty()) return false
        for (item in list) {
            if (item == null) continue
            var hasLocalFile = false
            var hasRemoteUri = false
            var hasUnrewrittenKey = false
            for (f in item.javaClass.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val v = runCatching {
                    f.isAccessible = true
                    f.get(item)
                }.getOrNull() ?: continue
                when (v) {
                    is String -> when {
                        v.startsWith("tam-photo:") || v.startsWith("tam-thumbnail:") -> hasUnrewrittenKey = true
                        v.startsWith("file://") -> hasLocalFile = true
                        v.startsWith("msys://") || v.startsWith("https://") || v.startsWith("http://") -> hasRemoteUri = true
                    }
                    is Uri -> {
                        val s = v.toString()
                        if (s.startsWith("file://")) hasLocalFile = true
                        else if (s.startsWith("msys://") || s.startsWith("https://") || s.startsWith("http://")) hasRemoteUri = true
                    }
                }
            }
            if (!hasLocalFile || hasRemoteUri || hasUnrewrittenKey) return false
        }
        return true
    }

    private fun applyRealPhotoBoundsIfTemplate(item: Any, localFileUri: String) {
        val path = extractLocalFilePath(localFileUri) ?: return
        val dimFields = item.javaClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
            .sortedBy { it.name }
            .mapNotNull { f ->
                runCatching {
                    f.isAccessible = true
                    val v = f.getInt(item)
                    if (v > 50) f to v else null
                }.getOrNull()
            }
        // Expect (fullW, fullH, thumbW, thumbH) where pair 0..1 matches pair 2..3 (or 2 fields W, H).
        val isQuad = dimFields.size == 4 &&
            dimFields[0].second == dimFields[2].second &&
            dimFields[1].second == dimFields[3].second
        val isPair = dimFields.size == 2
        if (!isQuad && !isPair) return
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(path, opts) }
        val rw = opts.outWidth
        val rh = opts.outHeight
        if (rw <= 0 || rh <= 0) return
        if (dimFields[0].second == rw && dimFields[1].second == rh) return
        runCatching {
            dimFields[0].first.setInt(item, rw)
            dimFields[1].first.setInt(item, rh)
            if (isQuad) {
                dimFields[2].first.setInt(item, rw)
                dimFields[3].first.setInt(item, rh)
            }
        }
    }

    private fun prepareRecalledMessage(msg: Any, forceClone: Boolean, keys: List<String> = emptyList()): Any {
        if (textModel?.msgCls?.isInstance(msg) == true && !isEmojiOnlyText(msg)) {
            return withRecalledPrefix(msg)
        }
        val out = if (forceClone || !isRecalledInstance(msg)) {
            cloneRecalledMessage(msg)
        } else {
            msg
        }
        promoteThumbnailToFullRes(out, keys)
        return out
    }

    // ------------------------------------------------------------------------------------------
    // Disk Vault: Snapshot, Local File Mirroring & Reconstruction
    // ------------------------------------------------------------------------------------------

    @Volatile private var cachedTamPrefName: String? = null

    private fun findCqlResultSet(obj: Any): Any? {
        var c: Class<*>? = obj.javaClass
        var namedFallback: Any? = null
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val v = runCatching {
                    f.isAccessible = true
                    f.get(obj)
                }.getOrNull() ?: continue
                val vn = v.javaClass.name
                if (vn == CQL_RESULT_SET_IMPL || vn == JQL_RESULT_SET_CLS) return v
                if (f.name == "mResultSet" && namedFallback == null) namedFallback = v
            }
            c = c.superclass
        }
        return namedFallback
    }

    private fun ensureColdAttachMethods(cl: ClassLoader): Triple<Method, Method, Method>? {
        val m1 = coldAttachMethod
        val m2 = cqlGetCountMethod
        val m3 = cqlGetStringMethod
        if (m1 != null && m2 != null && m3 != null) return Triple(m1, m2, m3)
        return runCatching {
            val cqlCls = cl.loadClass(CQL_RESULT_SET_IMPL)
            val utilsCls = cl.loadClass(CHILD_RESULT_SET_UTILS)
            val attM = utilsCls.getDeclaredMethod(COLD_ATTACH_METHOD_NAME, cqlCls, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
            val cntM = cqlCls.getMethod("getCount").apply { isAccessible = true }
            val strM = cqlCls.getMethod("getString", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
            coldAttachMethod = attM
            cqlGetCountMethod = cntM
            cqlGetStringMethod = strM
            Triple(attM, cntM, strM)
        }.onFailure { t ->
            XposedBridge.log("$TAG: [msgr-ar] cold-start attach resolver failed: $t")
        }.getOrNull()
    }

    private fun isGifPhotoAscii(ascii: String): Boolean =
        ascii.contains("image/gif", ignoreCase = true) ||
            ascii.contains("entity_type=6") ||
            ascii.contains("GIPHY", ignoreCase = true) ||
            ascii.contains("Tenor", ignoreCase = true) ||
            (ascii.contains("image/webp", ignoreCase = true) && ascii.contains("/v/t59.2708-21/"))

    private fun saveMediaTemplateIfNeeded(
        ctx: Context,
        targetFile: String,
        b64: String,
        msgId: String?,
        label: String? = null,
        forceUpgrade: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        val lastMem = templateLastRenewMs[targetFile] ?: 0L
        if (!forceUpgrade && lastMem > 0L && now - lastMem < TEMPLATE_RENEW_INTERVAL_MS) return
        val root = File(ctx.filesDir, VAULT_DIR)
        if (!forceUpgrade && lastMem == 0L) {
            val existing = readTemplateJsonWithBackup(root, targetFile)
            if (existing != null && existing.optLong("ver", -1L) == appVersionCode && existing.optString("item").isNotEmpty()) {
                val existingTs = existing.optLong("ts", 0L)
                val existingAge = if (existingTs > 0L) now - existingTs else TEMPLATE_RENEW_INTERVAL_MS
                if (existingAge < TEMPLATE_RENEW_INTERVAL_MS) {
                    templateLastRenewMs[targetFile] = existingTs
                    return
                }
            }
        }
        templateLastRenewMs[targetFile] = now
        val payload = JSONObject().apply {
            put("ver", appVersionCode)
            put("ts", now)
            put("item", b64)
            if (!msgId.isNullOrEmpty()) put("msgId", msgId)
        }.toString()
        recordIoExecutor.execute {
            runCatching {
                writeFileAtomicWithBackup(root, targetFile, payload)
                if (label != null) {
                    XposedBridge.log("$TAG: [msgr-ar] saved $targetFile ($label)")
                }
            }.onFailure {
                templateLastRenewMs.remove(targetFile)
            }
        }
    }

    private fun persistPhotoTemplateIfNeeded(ctx: Context, json: JSONObject, msgId: String?) {
        val items = json.optJSONArray("items") ?: return
        if (items.length() == 0) return
        val b64 = items.optString(0).takeIf { it.isNotEmpty() } ?: return
        val raw = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
        val ascii = raw.replace(0.toByte()).decodeToString()
        if (ascii.contains("file://")) return
        val isGif = isGifPhotoAscii(ascii)
        val isTam = ascii.contains("tam-photo:") && ascii.contains("tam-thumbnail:")
        val isOpen = !isTam && !ascii.contains(".tam-attachment/") && (ascii.contains("https://") || ascii.contains("http://"))
        // Skip E2EE Photo templates carrying in-flight/pending/blur state ints at parcel header slots 5..6
        // (clean E2EE Photo parcels have ints[5]=0, ints[6]=0, ints[7]=36 UUID length).
        if (!isGif && isTam && raw.size >= 32) {
            val h5 = java.nio.ByteBuffer.wrap(raw, 20, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            val h6 = java.nio.ByteBuffer.wrap(raw, 24, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            if (h5 != 0 || h6 != 0) return
        }
        val targetFile: String = when {
            isGif && (isTam || ascii.contains(".tam-attachment/")) -> GIF_TEMPLATE_FILE
            isGif && isOpen -> OPEN_GIF_TEMPLATE_FILE
            !isGif && isTam -> PHOTO_TEMPLATE_FILE
            !isGif && isOpen -> OPEN_PHOTO_TEMPLATE_FILE
            else -> return
        }
        // Check if existing template is missing/corrupt/stale/low-quality so we auto-heal immediately.
        val root = File(ctx.filesDir, VAULT_DIR)
        var forceUpgrade = false
        val lastMem = templateLastRenewMs[targetFile] ?: 0L
        if (lastMem == 0L || System.currentTimeMillis() - lastMem >= TEMPLATE_RENEW_INTERVAL_MS) {
            val existing = readTemplateJsonWithBackup(root, targetFile)
            if (existing == null || existing.optLong("ver", -1L) != appVersionCode) {
                forceUpgrade = true
            } else if (!isGif && isTam) {
                val exRaw = runCatching { Base64.decode(existing.optString("item"), Base64.DEFAULT) }.getOrNull()
                val exAscii = exRaw?.replace(0.toByte())?.decodeToString().orEmpty()
                val exDirty = exRaw != null && exRaw.size >= 32 && run {
                    val bb = java.nio.ByteBuffer.wrap(exRaw, 20, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    bb.int != 0 || bb.int != 0
                }
                if (exDirty || !exAscii.contains("tam-photo:") || !exAscii.contains("tam-thumbnail:") || exAscii.contains("file://")) {
                    forceUpgrade = true
                }
            }
        }
        saveMediaTemplateIfNeeded(
            ctx,
            targetFile,
            b64,
            msgId,
            label = if (isGif) "seed" else if (forceUpgrade) "renew" else null,
            forceUpgrade = forceUpgrade,
        )
    }

    private fun persistVideoTemplateIfNeeded(ctx: Context, json: JSONObject, msgId: String?) {
        val b64 = json.optString("item").takeIf { it.isNotEmpty() } ?: return
        val raw = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
        val ascii = raw.replace(0.toByte()).decodeToString()
        if (ascii.contains("file://")) return
        val isTam = ascii.contains(".tam-attachment/")
        val isOpen = !isTam && !ascii.contains("ENCRYPTED_VIDEO") && (ascii.contains("https://") || ascii.contains("http://"))
        val targetFile: String = when {
            isTam -> VIDEO_TEMPLATE_FILE
            isOpen -> OPEN_VIDEO_TEMPLATE_FILE
            else -> return
        }
        saveMediaTemplateIfNeeded(ctx, targetFile, b64, msgId)
    }

    private fun persistStickerAssetTemplateIfNeeded(ctx: Context, json: JSONObject, msgId: String?) {
        val b64 = json.optString("item").takeIf { it.isNotEmpty() } ?: return
        val raw = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
        val ascii = raw.replace(0.toByte()).decodeToString()
        if (ascii.contains("file://")) return
        val isTam = ascii.contains(".tam-attachment/")
        val isOpen = !isTam && (ascii.contains("https://") || ascii.contains("http://"))
        val targetFile: String = when {
            isTam -> STICKER_ASSET_TEMPLATE_FILE
            isOpen -> OPEN_STICKER_ASSET_TEMPLATE_FILE
            else -> return
        }
        saveMediaTemplateIfNeeded(ctx, targetFile, b64, msgId, label = "seed")
    }

    private fun loadAttachTypeMetaIfNeeded(vaultRoot: File) {
        if (attachTypeMetaLoaded) return
        synchronized(attachTypeMetaLock) {
            if (attachTypeMetaLoaded) return
            attachTypeMetaLoaded = true
            val f = File(vaultRoot, ATTACH_TYPE_META_FILE)
            if (!f.isFile) return
            runCatching {
                val o = JSONObject(f.readText(Charsets.UTF_8))
                if (o.optLong("ver", -1L) == appVersionCode) {
                    val col = o.optInt("col", -1)
                    val saVal = o.optInt("saVal", -1)
                    val phVal = o.optInt("phVal", -1)
                    val gifVal = o.optInt("gifVal", -1)
                    if (col >= 0 && saVal > 0 && phVal > 0 && saVal != phVal) {
                        learnedAttachTypeCol = col
                        learnedStickerAssetTypeVal = saVal
                        learnedPhotoTypeVal = phVal
                        if (gifVal > 0 && gifVal != saVal && gifVal != phVal) {
                            learnedGifTypeVal = gifVal
                        }
                        XposedBridge.log("$TAG: [msgr-ar] loaded attach-type meta col=$col sa=$saVal ph=$phVal gif=$learnedGifTypeVal")
                    }
                }
            }
        }
    }

    private fun recordAndLearnAttachTypeCol(
        ctx: Context,
        kind: String,
        colLimit: Int,
        smallIntSnapshot: Map<Int, Int>,
    ) {
        val vaultRoot = File(ctx.filesDir, VAULT_DIR)
        loadAttachTypeMetaIfNeeded(vaultRoot)
        if (kind == "GIF" && learnedAttachTypeCol >= 0 && learnedGifTypeVal <= 0) {
            val gv = smallIntSnapshot[learnedAttachTypeCol] ?: -1
            if (gv > 0 && gv != learnedPhotoTypeVal && gv != learnedStickerAssetTypeVal) {
                synchronized(attachTypeMetaLock) {
                    if (learnedGifTypeVal <= 0) {
                        learnedGifTypeVal = gv
                        val payload = JSONObject().apply {
                            put("ver", appVersionCode)
                            put("col", learnedAttachTypeCol)
                            put("saVal", learnedStickerAssetTypeVal)
                            put("phVal", learnedPhotoTypeVal)
                            put("gifVal", gv)
                        }.toString()
                        recordIoExecutor.execute {
                            runCatching {
                                vaultRoot.mkdirs()
                                val target = File(vaultRoot, ATTACH_TYPE_META_FILE)
                                val tmp = File(vaultRoot, "$ATTACH_TYPE_META_FILE.tmp")
                                tmp.writeText(payload, Charsets.UTF_8)
                                if (!tmp.renameTo(target)) {
                                    tmp.copyTo(target, overwrite = true)
                                    tmp.delete()
                                }
                                XposedBridge.log("$TAG: [msgr-ar] learned gif type meta col=$learnedAttachTypeCol gif=$gv")
                            }
                        }
                    }
                }
            }
            return
        }
        if (learnedAttachTypeCol >= 0) return
        val targetMap = when (kind) {
            "PH" -> photoIntColVals
            "SA" -> stickerAssetIntColVals
            else -> return
        }
        synchronized(attachTypeMetaLock) {
            if (learnedAttachTypeCol >= 0) return
            for (col in 0 until colLimit) {
                val v = smallIntSnapshot[col] ?: 0
                val set = targetMap.getOrPut(col) { HashSet() }
                set.add(v)
            }
            if (photoIntColVals.isEmpty() || stickerAssetIntColVals.isEmpty()) return
            val candidates = ArrayList<Triple<Int, Int, Int>>()
            for ((col, pSet) in photoIntColVals) {
                if (pSet.size != 1) continue
                val pVal = pSet.first()
                if (pVal <= 0) continue
                val sSet = stickerAssetIntColVals[col] ?: continue
                if (sSet.size != 1) continue
                val sVal = sSet.first()
                if (sVal <= 0 || sVal == pVal) continue
                candidates.add(Triple(col, sVal, pVal))
            }
            val best = candidates.minByOrNull { (_, sVal, pVal) ->
                (if (sVal == 1 && pVal == 2) 0 else 1)
            } ?: return
            val (col, sVal, pVal) = best
            learnedAttachTypeCol = col
            learnedStickerAssetTypeVal = sVal
            learnedPhotoTypeVal = pVal
            val payload = JSONObject().apply {
                put("ver", appVersionCode)
                put("col", col)
                put("saVal", sVal)
                put("phVal", pVal)
            }.toString()
            recordIoExecutor.execute {
                runCatching {
                    vaultRoot.mkdirs()
                    val target = File(vaultRoot, ATTACH_TYPE_META_FILE)
                    val tmp = File(vaultRoot, "$ATTACH_TYPE_META_FILE.tmp")
                    tmp.writeText(payload, Charsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                    XposedBridge.log("$TAG: [msgr-ar] learned attach-type meta col=$col sa=$sVal ph=$pVal")
                }
            }
        }
    }

    private fun collectTamUrisRecursive(
        obj: Any?,
        out: MutableList<String>,
        visited: MutableSet<Any>,
        depth: Int = 0,
        includeHttp: Boolean = false,
    ) {
        if (obj == null || depth > 4) return
        val pkg = obj.javaClass.name
        val matches: (String) -> Boolean = { s ->
            s.contains(".tam-attachment/") || (includeHttp && (s.startsWith("https://") || s.startsWith("http://")))
        }
        if (obj is String) {
            if (matches(obj) && !out.contains(obj)) out.add(obj)
            return
        }
        if (obj is Uri) {
            val s = obj.toString()
            if (matches(s) && !out.contains(s)) out.add(s)
            return
        }
        if (!visited.add(obj)) return
        if (obj is Iterable<*>) {
            for (el in obj) collectTamUrisRecursive(el, out, visited, depth + 1, includeHttp)
            return
        }
        if (pkg.startsWith("java.") || pkg.startsWith("android.")) return
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val v = runCatching { f.isAccessible = true; f.get(obj) }.getOrNull() ?: continue
                collectTamUrisRecursive(v, out, visited, depth + 1, includeHttp)
            }
            c = c.superclass
        }
    }

    private fun isOpenThumbUrl(url: String): Boolean =
        Regex("""[?&]stp=[^&]*(?:[_-]?[sp]\d+x\d+|cp0_)""").containsMatchIn(url) ||
            url.contains("/t15.3394-10/") || url.contains("preview")

    private fun isLikelyVideoCdnUrl(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        return path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mov") ||
            path.contains("/video") || url.contains("video.") || url.contains("efg=")
    }

    private fun isLikelyImageCdnUrl(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        return path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".png") ||
            path.endsWith(".webp") || path.endsWith(".gif") || path.endsWith(".heic") ||
            url.contains("scontent") || url.contains("fbcdn.net") || url.contains("fbsbx.com") ||
            url.contains("cdninstagram.com")
    }

    private fun rewriteVideoTemplateRecursive(
        obj: Any?,
        uriMap: Map<String, String>,
        tmplMsgId: String,
        newMsgId: String,
        newUuid: String,
        visited: MutableSet<Any>,
        depth: Int = 0,
        targetVideoEnumName: String? = null,
    ) {
        if (obj == null || depth > 4 || !visited.add(obj)) return
        if (obj is Iterable<*>) {
            for (el in obj) rewriteVideoTemplateRecursive(el, uriMap, tmplMsgId, newMsgId, newUuid, visited, depth + 1, targetVideoEnumName)
            return
        }
        val pkg = obj.javaClass.name
        if (pkg.startsWith("java.") || pkg.startsWith("android.")) return
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                runCatching {
                    f.isAccessible = true
                    when (val v = f.get(obj)) {
                        is String -> {
                            val mapped = uriMap[v]
                            when {
                                mapped != null -> f.set(obj, mapped)
                                targetVideoEnumName != null && v == "ENCRYPTED_VIDEO" -> f.set(obj, targetVideoEnumName)
                                v.contains("<MPD") || v.startsWith("data:image/") -> f.set(obj, null)
                                tmplMsgId.length >= 4 && v == tmplMsgId -> f.set(obj, newMsgId)
                                v.length == 36 && v[8] == '-' && v[13] == '-' && v[18] == '-' && v[23] == '-' &&
                                    uriMap.keys.none { it.contains(v, ignoreCase = true) } -> f.set(obj, newUuid)
                            }
                        }
                        is Enum<*> -> {
                            if (targetVideoEnumName != null && v.name == "ENCRYPTED_VIDEO") {
                                v.declaringJavaClass.enumConstants?.firstOrNull { (it as? Enum<*>)?.name == targetVideoEnumName }?.let {
                                    f.set(obj, it)
                                }
                            }
                        }
                        is Uri -> {
                            val mapped = uriMap[v.toString()]
                            if (mapped != null) f.set(obj, Uri.parse(mapped))
                        }
                        null -> Unit
                        else -> rewriteVideoTemplateRecursive(v, uriMap, tmplMsgId, newMsgId, newUuid, visited, depth + 1, targetVideoEnumName)
                    }
                }
            }
            c = c.superclass
        }
    }

    private fun isStaticPlaceholderUrl(url: String): Boolean =
        url.contains("static.xx.fbcdn.net/rsrc.php/") || url.contains("/rsrc.php/")

    private fun isStrictAudioCdnUrl(url: String): Boolean {
        val low = url.lowercase()
        val path = low.substringBefore('?')
        return path.endsWith(".ogg") || path.endsWith(".m4a") || path.endsWith(".aac") ||
            path.endsWith(".wav") || path.endsWith(".opus") || path.endsWith(".mp3") ||
            path.contains("audioclip")
    }

    private fun isLikelyAudioCdnUrl(url: String): Boolean =
        isStrictAudioCdnUrl(url) || url.lowercase().contains("cdn.fbsbx.com")

    private fun extractColdStartStickerFromRow(ctx: Context, msgList: Any, row: Int): Boolean {
        val stkId = runCatching { stickerIdMethod?.invoke(msgList, row) as? Long }.getOrNull() ?: return false
        if (stkId <= 0L) return false
        val keys = extractRowKeys(msgList, row, msg = null)
        if (keys.isEmpty()) return false
        val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
        for (k in keys) {
            val h = hashKey(k)
            val ct = vaultKeyTypes[h]
            if (ct != null && ct in RICHER_RECORD_TYPES) return false
            val rf = File(recDir, "$h.json")
            if (rf.isFile) {
                val existingType = runCatching { JSONObject(rf.readText(Charsets.UTF_8)).optString("type") }.getOrDefault("")
                if (existingType.isNotEmpty()) vaultKeyTypes[h] = existingType
                if (existingType in RICHER_RECORD_TYPES) return false
            }
        }
        val strs = JSONArray().apply {
            put(JSONObject.NULL)
            put(stkId.toString())
            put(JSONObject.NULL)
        }
        val sJson = JSONObject().apply {
            put("ver", appVersionCode)
            put("ts", System.currentTimeMillis())
            put("type", TYPE_STICKER)
            put("strs", strs)
            put("summary", "[Sticker]")
        }
        archiveSnapshotAsync(ctx, MemorySnapshot(sJson, emptyList(), emptyList()), keys)
        XposedBridge.log("$TAG: [msgr-ar] cold-start archived STICKER k=${keys.first()} sid=$stkId")
        return true
    }

    private fun ByteArray.replace(target: Byte): ByteArray {
        val out = ByteArray(size)
        var j = 0
        for (b in this) {
            if (b != target) out[j++] = b
        }
        return out.copyOf(j)
    }

    private fun extractColdStartPhotosFromRow(ctx: Context, msgList: Any, row: Int): Boolean {
        val hasAttach = runCatching { hasAttachmentsMethod?.invoke(msgList, row) as? Boolean }.getOrNull() == true
        val wrapEarly = coldAttachWrapperMethod
        if (!hasAttach && wrapEarly == null) {
            return false
        }
        val keys = extractRowKeys(msgList, row, msg = null)
        if (keys.isEmpty()) {
            if (hasAttach) XposedBridge.log("$TAG: [msgr-ar] cold-start attach skip row=$row reason=noKeys")
            return false
        }
        val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
        for (k in keys) {
            val h = hashKey(k)
            val ct = vaultKeyTypes[h]
            if (ct != null && ct in RICHER_RECORD_TYPES) return false
            val rf = File(recDir, "$h.json")
            if (rf.isFile) {
                val existingType = runCatching { JSONObject(rf.readText(Charsets.UTF_8)).optString("type") }.getOrDefault("")
                if (existingType.isNotEmpty()) vaultKeyTypes[h] = existingType
                if (existingType in RICHER_RECORD_TYPES) return false
            }
        }

        val cl = msgList.javaClass.classLoader ?: return false
        val primaryKey = keys.first()
        val msgRs = findCqlResultSet(msgList)
        val attRs: Any = run {
            val fromWrap = if (wrapEarly != null) {
                val w = runCatching { wrapEarly.invoke(null, msgList, row) }
                    .onFailure { t ->
                        if (hasAttach) {
                            XposedBridge.log("$TAG: [msgr-ar] cold-start wrap err k=$primaryKey: $t")
                        }
                    }
                    .getOrNull()
                if (w != null) findCqlResultSet(w) ?: w else null
            } else null
            if (fromWrap != null) {
                fromWrap
            } else if (hasAttach && msgRs != null && msgRs.javaClass.name == CQL_RESULT_SET_IMPL) {
                val attM = ensureColdAttachMethods(cl)?.first ?: return false
                runCatching { attM.invoke(null, msgRs, row) }.getOrNull() ?: return false
            } else {
                if (hasAttach) {
                    XposedBridge.log(
                        "$TAG: [msgr-ar] cold-start attach skip k=$primaryKey eq8=true reason=noAttRs " +
                            "msgRs=${msgRs?.javaClass?.simpleName ?: "null"} wrap=${wrapEarly?.name ?: "null"}"
                    )
                }
                return false
            }
        }
        val cntM = runCatching { attRs.javaClass.getMethod("getCount") }.getOrNull()
        val strM = runCatching {
            attRs.javaClass.getMethod("getString", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        }.getOrNull()
        if (cntM == null || strM == null) {
            XposedBridge.log(
                "$TAG: [msgr-ar] cold-start attach skip k=$primaryKey eq8=$hasAttach reason=noMethods rs=${attRs.javaClass.name}"
            )
            return false
        }
        val attCount = runCatching { cntM.invoke(attRs) as? Int }.getOrNull()
        if (attCount == null || attCount <= 0) {
            if (hasAttach) {
                XposedBridge.log(
                    "$TAG: [msgr-ar] cold-start attach skip k=$primaryKey eq8=true reason=zeroCount cnt=$attCount rs=${attRs.javaClass.simpleName}"
                )
            }
            return false
        }
        val colLimit = runCatching {
            val f = attRs.javaClass.getDeclaredField("mColumnCount").apply { isAccessible = true }
            (f.get(attRs) as? Number)?.toInt()?.coerceIn(1, 320)
        }.getOrNull() ?: 260
        val nullLongM = runCatching {
            attRs.javaClass.getMethod("getNullableLong", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        }.getOrNull()
        val longM = runCatching {
            attRs.javaClass.getMethod("getLong", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        }.getOrNull()
        val isUuidStr: (String) -> Boolean = { s ->
            s.length == 36 && s[8] == '-' && s[13] == '-' && s[18] == '-' && s[23] == '-' &&
                s.all { c -> c == '-' || c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' }
        }
        val readColLong: (Int, Int) -> Long? = { aRow, col ->
            val nl = nullLongM?.let {
                try { it.invoke(attRs, aRow, col) as? Long } catch (_: Throwable) { null }
            }
            if (nl != null) nl else longM?.let {
                try { it.invoke(attRs, aRow, col) as? Long } catch (_: Throwable) { null }
            }
        }

        val vaultRoot = File(ctx.filesDir, VAULT_DIR)
        loadAttachTypeMetaIfNeeded(vaultRoot)
        val nIntM = runCatching {
            attRs.javaClass.getMethod("getNullableInteger", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        }.getOrNull()
        val intM = runCatching {
            attRs.javaClass.getMethod("getInteger", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        }.getOrNull()
        val readColInt: (Int, Int) -> Int? = { aRow, col ->
            val ni = nIntM?.let {
                try { it.invoke(attRs, aRow, col) as? Int } catch (_: Throwable) { null }
            }
            if (ni != null) ni else intM?.let {
                try { it.invoke(attRs, aRow, col) as? Int } catch (_: Throwable) { null }
            }
        }
        val loadValidTemplate: (String) -> JSONObject? = { fname ->
            val expectedCls = if (fname == VIDEO_TEMPLATE_FILE || fname == OPEN_VIDEO_TEMPLATE_FILE) VIDEO_CLS else PHOTO_CLS
            val o = readTemplateJsonWithBackup(vaultRoot, fname)
            if (o != null && o.optLong("ver", -1L) == appVersionCode && o.optString("item").isNotEmpty()) {
                val ok = unmarshalParcelableBase64(o.optString("item"), expectedCls, cl) != null
                if (ok) {
                    o
                } else {
                    // Self-heal un-unmarshalable template so the next live message immediately re-seeds it.
                    runCatching { File(vaultRoot, fname).delete() }
                    templateLastRenewMs.remove(fname)
                    XposedBridge.log("$TAG: [msgr-ar] template-healed bad parcel $fname")
                    null
                }
            } else {
                if (o != null && o.optLong("ver", -1L) != appVersionCode) {
                    templateLastRenewMs.remove(fname)
                }
                null
            }
        }
        val tamPhotoTemplate = loadValidTemplate(PHOTO_TEMPLATE_FILE)
        val openPhotoTemplate = loadValidTemplate(OPEN_PHOTO_TEMPLATE_FILE)
        val tamStickerAssetTemplate = loadValidTemplate(STICKER_ASSET_TEMPLATE_FILE)
        val openStickerAssetTemplate = loadValidTemplate(OPEN_STICKER_ASSET_TEMPLATE_FILE)
        val tamGifTemplate = loadValidTemplate(GIF_TEMPLATE_FILE)
        val openGifTemplate = loadValidTemplate(OPEN_GIF_TEMPLATE_FILE)

        val allUris = LinkedHashSet<String>()
        val itemsArr = JSONArray()
        val diagTokens = ArrayList<String>()
        var archivedAsGif = false

        for (aRow in 0 until attCount) {
            var fullUri: String? = null
            var thumbUri: String? = null
            var mime: String? = null
            val rowUris = LinkedHashSet<String>()
            val rowHttpUrls = LinkedHashSet<String>()
            val rowUuids = LinkedHashSet<String>()
            val rowPks = LinkedHashSet<Long>()
            var isVideo = false
            var isAudio = false
            var skipNonPhoto = false

            for (col in 0 until colLimit) {
                val lv = readColLong(aRow, col)
                if (lv != null && lv in 100_000_000L..9_999_999_999L) {
                    if (rowPks.add(lv) && diagTokens.size < 16) {
                        diagTokens.add("c$col:pk(len=${lv.toString().length})")
                    }
                }
                val s = try {
                    strM.invoke(attRs, aRow, col) as? String
                } catch (e: java.lang.reflect.InvocationTargetException) {
                    val cause = e.cause
                    if (cause is IndexOutOfBoundsException || cause is ArrayIndexOutOfBoundsException) break
                    null
                } catch (_: IndexOutOfBoundsException) {
                    break
                } catch (_: Throwable) {
                    null
                } ?: continue
                if (s.startsWith("video/") || s.startsWith("audio/")) {
                    if (s.startsWith("video/")) isVideo = true
                    if (s.startsWith("audio/")) isAudio = true
                    skipNonPhoto = true
                    if (diagTokens.size < 16) diagTokens.add("c$col:$s")
                } else if (s.startsWith("image/") && mime == null) {
                    mime = s
                    if (diagTokens.size < 16) diagTokens.add("c$col:$s")
                } else if ((s.startsWith("msys://") || s.startsWith("https://") || s.startsWith("http://")) &&
                    s.contains(".tam-attachment/")
                ) {
                    val normalized = if (s.startsWith("msys://")) s else "msys://" + s.substringAfter("://")
                    rowUris.add(normalized)
                    val pathPart = normalized.substringAfter(".tam-attachment/").substringBefore('?')
                    val segs = pathPart.split('/').size
                    if (segs == 2 && fullUri == null) {
                        fullUri = normalized
                    } else if (segs == 3 && thumbUri == null) {
                        thumbUri = normalized
                    }
                } else if (s.startsWith("https://") || s.startsWith("http://")) {
                    rowHttpUrls.add(s)
                    if (diagTokens.size < 16) {
                        diagTokens.add("c$col:${s.substringBefore("://")}://${s.substringAfter("://").substringBefore('/').take(24)}")
                    }
                } else if (isUuidStr(s)) {
                    rowUuids.add(s.uppercase())
                    if (diagTokens.size < 16) diagTokens.add("c$col:uuid")
                } else if (diagTokens.size < 16 &&
                    (s.contains("tam") || s.contains("://") || s.contains("/") || s.startsWith("att.") || s.startsWith("prev.") || s.length in 32..64)
                ) {
                    val tag = when {
                        s.contains("://") -> s.substringBefore("://") + "://" + s.substringAfter("://").substringBefore('/').take(24)
                        s.startsWith("tam-") -> s.substringBefore(':').take(20)
                        else -> "str(len=${s.length})"
                    }
                    diagTokens.add("c$col:$tag")
                }
            }
            if (rowUris.isEmpty() && !skipNonPhoto && mime != null && rowPks.isNotEmpty() && rowUuids.isNotEmpty()) {
                val uList = rowUuids.toList()
                val pkList = rowPks.toList()
                val oneUuidCands = LinkedHashSet<String>()
                val twoUuidCands = LinkedHashSet<String>()
                for (pk in pkList) {
                    for (u in uList) {
                        oneUuidCands.add("msys://com.facebook.orca.tam-attachment/$pk/$u?content_type=1&is_decouple_tam=true")
                    }
                    if (uList.size >= 2) {
                        for (i in uList.indices) {
                            for (j in uList.indices) {
                                if (i != j && twoUuidCands.size < 16) {
                                    twoUuidCands.add("msys://com.facebook.orca.tam-attachment/$pk/${uList[i]}/${uList[j]}?content_type=1&is_decouple_tam=true")
                                }
                            }
                        }
                    }
                }
                val candidates = LinkedHashSet<String>(oneUuidCands.size + twoUuidCands.size)
                candidates.addAll(oneUuidCands)
                candidates.addAll(twoUuidCands)
                val matched = candidates.filter { resolveTamMapping(ctx, it) != null }
                val chosen = if (matched.isNotEmpty()) {
                    matched.take(2)
                } else {
                    // Always keep both 1-UUID (att.*) and 2-UUID (prev.*) candidates so multi-photo
                    // albums don't drop every 2-UUID preview key when uList.size >= 4.
                    val merged = ArrayList<String>(16)
                    merged.addAll(oneUuidCands.take(4))
                    merged.addAll(twoUuidCands.take(12))
                    merged
                }
                for (u in chosen) {
                    rowUris.add(u)
                    val segs = u.substringAfter(".tam-attachment/").substringBefore('?').split('/').size
                    if (segs == 2 && fullUri == null) fullUri = u
                    else if (segs == 3 && thumbUri == null) thumbUri = u
                }
                XposedBridge.log(
                    "$TAG: [msgr-ar] cold-start attach synth k=$primaryKey eq8=$hasAttach pks=${pkList.size} " +
                        "uuids=${uList.size} matched=${matched.size} chosen=${chosen.size} diag=$diagTokens"
                )
            }
            val attTypeVal = if (learnedAttachTypeCol >= 0) readColInt(aRow, learnedAttachTypeCol) else null
            val isStickerByCol = attTypeVal != null && learnedStickerAssetTypeVal > 0 && attTypeVal == learnedStickerAssetTypeVal
            val isGifByCol = attTypeVal != null && learnedGifTypeVal > 0 && attTypeVal == learnedGifTypeVal
            // Some open-chat video rows report a thumbnail MIME (e.g. image/jpeg) alongside a direct .mp4 URL
            // and a static rsrc.php spinner GIF; classify by URL only when the attachment-type column isn't
            // already STICKER_ASSET or GIF (Messenger also attaches a looping .mp4 alongside animated WebP GIFs).
            if (!isVideo && !isStickerByCol && !isGifByCol && rowHttpUrls.any(::isLikelyVideoCdnUrl)) {
                isVideo = true
                skipNonPhoto = true
            } else if (!isVideo && !isAudio && mime?.startsWith("image/") != true && rowHttpUrls.any(::isStrictAudioCdnUrl)) {
                isAudio = true
                skipNonPhoto = true
            }
            val isOpenPhoto = rowUris.isEmpty() && !skipNonPhoto && mime?.startsWith("image/") == true && rowHttpUrls.isNotEmpty()
            if (isOpenPhoto) {
                val nonPlaceholder = rowHttpUrls.filterNot(::isStaticPlaceholderUrl)
                val nonVideo = if (isGifByCol || isStickerByCol) nonPlaceholder.filterNot(::isLikelyVideoCdnUrl) else nonPlaceholder
                val basePool = nonVideo.ifEmpty { nonPlaceholder }.ifEmpty { rowHttpUrls.toList() }
                val imageUrls = basePool.filter(::isLikelyImageCdnUrl).ifEmpty { basePool }
                val chosenFull = imageUrls.firstOrNull { !isOpenThumbUrl(it) } ?: imageUrls.first()
                val chosenThumb = imageUrls.firstOrNull { it != chosenFull && isOpenThumbUrl(it) }
                    ?: imageUrls.firstOrNull { it != chosenFull }
                    ?: chosenFull
                fullUri = chosenFull
                thumbUri = chosenThumb
                rowUris.add(chosenFull)
                if (chosenThumb != chosenFull) rowUris.add(chosenThumb)
                if (isGifByCol) {
                    for (u in imageUrls.take(4)) rowUris.add(u)
                }
                XposedBridge.log(
                    "$TAG: [msgr-ar] cold-start attach open k=$primaryKey eq8=$hasAttach mime=$mime " +
                        "cTypeCol=$attTypeVal isGif=$isGifByCol isStk=$isStickerByCol " +
                        "urls=${imageUrls.size} thumbDiff=${chosenThumb != chosenFull} " +
                        "exts=${imageUrls.map { it.substringBefore('?').substringAfterLast('.').take(6) }}"
                )
            }
            if (isVideo && rowPks.isNotEmpty() && rowUuids.isNotEmpty()) {
                val vObj = loadValidTemplate(VIDEO_TEMPLATE_FILE)
                if (vObj != null) {
                    val vItem = unmarshalParcelableBase64(vObj.optString("item"), VIDEO_CLS, cl)
                    if (vItem != null) {
                        val tmplUris = ArrayList<String>()
                        val scanVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                        collectTamUrisRecursive(vItem, tmplUris, scanVisited)
                        val pk = rowPks.first()
                        val uList = rowUuids.toList()
                        var segThumb: String? = null
                        var segVideo: String? = null
                        for (i in uList.indices) {
                            for (j in uList.indices) {
                                if (i == j) continue
                                if (resolveTamMapping(ctx, "msys://com.facebook.orca.tam-attachment/$pk/${uList[i]}/${uList[j]}") != null) {
                                    segThumb = uList[i]
                                    segVideo = uList[j]
                                    break
                                }
                            }
                            if (segVideo != null) break
                        }
                        val matchedOne = if (segVideo == null) {
                            uList.firstOrNull { u -> resolveTamMapping(ctx, "msys://com.facebook.orca.tam-attachment/$pk/$u") != null }
                        } else null
                        // On E2EE video rows, the 2-UUID TAM key is <pk>/<THUMB_UUID>/<VIDEO_UUID>
                        // (verified against ExoPlayer cache dirs). Prefer segment 2 when matched;
                        // fall back to uList[0] for video (slot 1) and uList[1] for thumb (slot 0).
                        val videoUuid = segVideo ?: matchedOne ?: uList[0]
                        val thumbUuid = segThumb ?: uList.firstOrNull { it != videoUuid } ?: videoUuid
                        val newVideoUri = "msys://com.facebook.orca.tam-attachment/$pk/$videoUuid"
                        val newThumbUri = "msys://com.facebook.orca.tam-attachment/$pk/$thumbUuid"
                        if (tmplUris.isNotEmpty()) {
                            val uriMap = HashMap<String, String>()
                            // Parcel slot 0 is thumbnailUri, slot 1 is videoSources.uri (matching Messenger's layout).
                            if (tmplUris.size >= 2) {
                                uriMap[tmplUris[0]] = newThumbUri
                                uriMap[tmplUris[1]] = newVideoUri
                            } else {
                                uriMap[tmplUris[0]] = newVideoUri
                            }
                            val rwVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                            rewriteVideoTemplateRecursive(
                                vItem,
                                uriMap,
                                vObj.optString("msgId"),
                                primaryKey,
                                java.util.UUID.randomUUID().toString().uppercase(),
                                rwVisited,
                            )
                            resetStaleVideoDuration(vItem, 0L)
                            val b64 = (vItem as? Parcelable)?.let { marshalParcelableBase64(it) }
                            if (b64 != null) {
                                val vJson = JSONObject().apply {
                                    put("ver", appVersionCode)
                                    put("ts", System.currentTimeMillis())
                                    put("type", TYPE_VIDEO)
                                    put("item", b64)
                                    put("summary", "[Video]")
                                }
                                // Mirror thumbnail + assemble full .mp4 from ExoPlayer .v3.exo cache (capped at 50 MB).
                                val dlUris = LinkedHashSet<String>()
                                dlUris.add(newVideoUri)
                                dlUris.add(newThumbUri)
                                archiveSnapshotAsync(ctx, MemorySnapshot(vJson, emptyList(), dlUris.toList()), keys)
                                XposedBridge.log(
                                    "$TAG: [msgr-ar] cold-start archived VIDEO k=$primaryKey eq8=$hasAttach pk=$pk " +
                                        "video=${videoUuid.take(8)} thumb=${thumbUuid.take(8)} matched=${segVideo != null || matchedOne != null} " +
                                        "all=${uList.map { it.take(8) }} localSave=true"
                                )
                                return true
                            }
                        }
                    }
                } else {
                    XposedBridge.log(
                        "$TAG: [msgr-ar] cold-start video skip k=$primaryKey eq8=$hasAttach (no video_template yet)"
                    )
                }
                continue
            }
            if (isVideo && rowHttpUrls.isNotEmpty()) {
                val vObj = loadValidTemplate(OPEN_VIDEO_TEMPLATE_FILE) ?: loadValidTemplate(VIDEO_TEMPLATE_FILE)
                if (vObj != null) {
                    val vItem = unmarshalParcelableBase64(vObj.optString("item"), VIDEO_CLS, cl)
                    if (vItem != null) {
                        val tmplUris = ArrayList<String>()
                        val scanVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                        collectTamUrisRecursive(vItem, tmplUris, scanVisited, includeHttp = true)
                        val videoUrl = rowHttpUrls.firstOrNull(::isLikelyVideoCdnUrl) ?: rowHttpUrls.first()
                        val realThumbs = rowHttpUrls.filter { it != videoUrl && !isStaticPlaceholderUrl(it) }
                        val thumbUrl = realThumbs.firstOrNull(::isLikelyImageCdnUrl)
                            ?: realThumbs.firstOrNull()
                            ?: videoUrl
                        if (tmplUris.isNotEmpty()) {
                            val uriMap = HashMap<String, String>()
                            // On E2EE video_template fallback, parcel slot 0 is thumbnailUri and slot 1 is videoSources.uri
                            // (matching Messenger's real open VideoAttachment parcel layout [thumb, video, thumb, video]).
                            val tmplVideo = tmplUris.firstOrNull(::isLikelyVideoCdnUrl) ?: tmplUris.getOrElse(1) { tmplUris[0] }
                            val tmplThumb = tmplUris.firstOrNull { it != tmplVideo }
                            uriMap[tmplVideo] = videoUrl
                            if (tmplThumb != null) uriMap[tmplThumb] = thumbUrl
                            val rwVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                            rewriteVideoTemplateRecursive(
                                vItem,
                                uriMap,
                                vObj.optString("msgId"),
                                primaryKey,
                                java.util.UUID.randomUUID().toString().uppercase(),
                                rwVisited,
                                targetVideoEnumName = "VIDEO",
                            )
                            resetStaleVideoDuration(vItem, 0L)
                            val b64 = (vItem as? Parcelable)?.let { marshalParcelableBase64(it) }
                            if (b64 != null) {
                                val vJson = JSONObject().apply {
                                    put("ver", appVersionCode)
                                    put("ts", System.currentTimeMillis())
                                    put("type", TYPE_VIDEO)
                                    put("item", b64)
                                    put("summary", "[Video]")
                                }
                                // Save open-chat video (.mp4, up to MAX_SINGLE_MEDIA_BYTES) and real thumbnail locally.
                                val dlUris = ArrayList<String>(2)
                                dlUris.add(videoUrl)
                                if (thumbUrl != videoUrl && isLikelyImageCdnUrl(thumbUrl) && !isStaticPlaceholderUrl(thumbUrl)) {
                                    dlUris.add(thumbUrl)
                                }
                                archiveSnapshotAsync(ctx, MemorySnapshot(vJson, emptyList(), dlUris), keys)
                                XposedBridge.log(
                                    "$TAG: [msgr-ar] cold-start archived VIDEO k=$primaryKey eq8=$hasAttach open=true " +
                                        "urls=${rowHttpUrls.size} vSlot=${tmplUris.indexOf(tmplVideo)} tSlot=${if (tmplThumb != null) tmplUris.indexOf(tmplThumb) else -1} " +
                                        "vExt=${videoUrl.substringBefore('?').substringAfterLast('.').take(6)} " +
                                        "tExt=${thumbUrl.substringBefore('?').substringAfterLast('.').take(6)} " +
                                        "cTypeCol=${if (learnedAttachTypeCol >= 0) readColInt(aRow, learnedAttachTypeCol) else -1} " +
                                        "mime=$mime hasT59=${rowHttpUrls.any { it.contains("/v/t59.2708-21/") }} " +
                                        "exts=${rowHttpUrls.map { it.substringBefore('?').substringAfterLast('.').take(6) }} " +
                                        "dlCount=${dlUris.size} localSave=true"
                                )
                                return true
                            }
                        }
                    }
                } else {
                    XposedBridge.log(
                        "$TAG: [msgr-ar] cold-start open video skip k=$primaryKey eq8=$hasAttach urls=${rowHttpUrls.size} diag=$diagTokens (no video template yet)"
                    )
                }
                continue
            }
            if (isAudio) {
                if (rowPks.isNotEmpty() && rowUuids.isNotEmpty()) {
                    val candidates = LinkedHashSet<String>()
                    for (pk in rowPks) {
                        for (u in rowUuids) {
                            candidates.add("msys://com.facebook.orca.tam-attachment/$pk/$u?content_type=1&is_decouple_tam=true")
                        }
                    }
                    val matched = candidates.filter { resolveTamMapping(ctx, it) != null }
                    val chosen = matched.firstOrNull() ?: candidates.first()
                    val aJson = JSONObject().apply {
                        put("ver", appVersionCode)
                        put("ts", System.currentTimeMillis())
                        put("type", TYPE_AUDIO)
                        put("uri", chosen)
                        put("dur", 0L)
                        put("summary", "[Voice message]")
                    }
                    val dlList = if (matched.isNotEmpty()) matched else candidates.take(4)
                    archiveSnapshotAsync(ctx, MemorySnapshot(aJson, emptyList(), dlList), keys)
                    XposedBridge.log(
                        "$TAG: [msgr-ar] cold-start archived AUDIO k=$primaryKey eq8=$hasAttach pk=${rowPks.first()} " +
                            "matched=${matched.size} uris=${dlList.size}"
                    )
                    return true
                } else if (rowHttpUrls.isNotEmpty()) {
                    val audioUrl = rowHttpUrls.firstOrNull(::isLikelyAudioCdnUrl) ?: rowHttpUrls.first()
                    val aJson = JSONObject().apply {
                        put("ver", appVersionCode)
                        put("ts", System.currentTimeMillis())
                        put("type", TYPE_AUDIO)
                        put("uri", audioUrl)
                        put("dur", 0L)
                        put("summary", "[Voice message]")
                    }
                    archiveSnapshotAsync(ctx, MemorySnapshot(aJson, emptyList(), listOf(audioUrl)), keys)
                    XposedBridge.log(
                        "$TAG: [msgr-ar] cold-start archived AUDIO k=$primaryKey eq8=$hasAttach open=true urls=${rowHttpUrls.size}"
                    )
                    return true
                } else {
                    XposedBridge.log(
                        "$TAG: [msgr-ar] cold-start audio skip k=$primaryKey eq8=$hasAttach pks=${rowPks.size} uuids=${rowUuids.size} diag=$diagTokens"
                    )
                    continue
                }
            }
            if (rowUris.isEmpty() || (skipNonPhoto && mime == null)) {
                XposedBridge.log(
                    "$TAG: [msgr-ar] cold-start attach noUri k=$primaryKey eq8=$hasAttach aRow=$aRow/$attCount " +
                        "cols=$colLimit skipNonPhoto=$skipNonPhoto mime=$mime pks=${rowPks.size} uuids=${rowUuids.size} diag=$diagTokens"
                )
                continue
            }
            allUris.addAll(rowUris)

            val isStickerAsset = !skipNonPhoto && mime?.startsWith("image/") == true &&
                learnedAttachTypeCol >= 0 && learnedStickerAssetTypeVal > 0 &&
                readColInt(aRow, learnedAttachTypeCol) == learnedStickerAssetTypeVal
            if (isStickerAsset) {
                val saTmpl = if (isOpenPhoto) {
                    openStickerAssetTemplate ?: tamStickerAssetTemplate
                } else {
                    tamStickerAssetTemplate ?: openStickerAssetTemplate
                }
                val fallbackPhotoTmpl = if (isOpenPhoto) (openPhotoTemplate ?: tamPhotoTemplate) else tamPhotoTemplate
                val chosenTmpl = saTmpl ?: fallbackPhotoTmpl
                val saB64Tmpl = chosenTmpl?.optString("item").orEmpty()
                val saMsgIdTmpl = chosenTmpl?.optString("msgId").orEmpty()
                if (saB64Tmpl.isNotEmpty()) {
                    val photoItem = unmarshalParcelableBase64(saB64Tmpl, PHOTO_CLS, cl)
                    if (photoItem != null) {
                        val chosenFull = fullUri ?: thumbUri ?: rowUris.first()
                        for (f in photoItem.javaClass.declaredFields) {
                            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                            runCatching {
                                f.isAccessible = true
                                when (val v = f.get(photoItem)) {
                                    is String -> when {
                                        v.startsWith("tam-photo:") || v.startsWith("tam-thumbnail:") -> f.set(photoItem, null)
                                        v.startsWith("msys://") || v.startsWith("file://") || v.startsWith("https://") || v.startsWith("http://") ->
                                            f.set(photoItem, chosenFull)
                                        v.startsWith("image/") -> f.set(photoItem, mime ?: "image/webp")
                                        saMsgIdTmpl.length >= 4 && v == saMsgIdTmpl -> f.set(photoItem, primaryKey)
                                        v.startsWith("$") && v.length in 32..40 -> f.set(photoItem, java.util.UUID.randomUUID().toString())
                                    }
                                    is Uri -> {
                                        val vs = v.toString()
                                        if (vs.startsWith("msys://") || vs.startsWith("file://") || vs.startsWith("https://") || vs.startsWith("http://")) {
                                            f.set(photoItem, Uri.parse(chosenFull))
                                        }
                                    }
                                }
                            }
                        }
                        val b64 = (photoItem as? Parcelable)?.let { marshalParcelableBase64(it) }
                        if (b64 != null) {
                            val saJson = JSONObject().apply {
                                put("ver", appVersionCode)
                                put("ts", System.currentTimeMillis())
                                put("type", TYPE_STICKER_ASSET)
                                put("item", b64)
                                put("summary", "[Sticker]")
                            }
                            archiveSnapshotAsync(ctx, MemorySnapshot(saJson, emptyList(), rowUris.toList()), keys)
                            XposedBridge.log(
                                "$TAG: [msgr-ar] cold-start archived STICKER_ASSET k=$primaryKey eq8=$hasAttach " +
                                    "open=$isOpenPhoto mime=$mime tmpl=${if (saTmpl != null) "sticker" else "photo-fb"} uris=${rowUris.size}"
                            )
                            return true
                        }
                    }
                }
            }

            val isGif = !skipNonPhoto && mime?.startsWith("image/") == true && (
                mime.equals("image/gif", ignoreCase = true) ||
                    (learnedAttachTypeCol >= 0 && learnedGifTypeVal > 0 && readColInt(aRow, learnedAttachTypeCol) == learnedGifTypeVal) ||
                    rowHttpUrls.any { u ->
                        val low = u.lowercase()
                        low.contains("entity_type=6") || low.contains("giphy") || low.contains("tenor")
                    }
                )
            val gifTmpl = if (isGif) {
                if (isOpenPhoto) (openGifTemplate ?: tamGifTemplate) else (tamGifTemplate ?: openGifTemplate)
            } else null
            val selectedPhotoTemplate = gifTmpl ?: (if (isOpenPhoto) (openPhotoTemplate ?: tamPhotoTemplate) else tamPhotoTemplate)
            val templateB64 = selectedPhotoTemplate?.optString("item").orEmpty()
            val templateMsgId = selectedPhotoTemplate?.optString("msgId").orEmpty()
            if (isGif) archivedAsGif = true
            if (templateB64.isNotEmpty()) {
                val photoItem = unmarshalParcelableBase64(templateB64, PHOTO_CLS, cl)
                if (photoItem != null) {
                    val chosenFull = fullUri ?: thumbUri ?: rowUris.first()
                    val chosenThumb = thumbUri ?: fullUri ?: chosenFull
                    for (f in photoItem.javaClass.declaredFields) {
                        if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                        runCatching {
                            f.isAccessible = true
                            when (val v = f.get(photoItem)) {
                                is String -> when {
                                    v.startsWith("tam-photo:") -> f.set(photoItem, "tam-photo:$primaryKey:$aRow")
                                    v.startsWith("tam-thumbnail:") -> f.set(photoItem, "tam-thumbnail:$primaryKey:$aRow")
                                    v.startsWith("msgr_media:/") -> f.set(photoItem, chosenFull)
                                    v.startsWith("msys://") || v.startsWith("file://") || v.startsWith("https://") || v.startsWith("http://") -> {
                                        val isThumb = if (v.contains(".tam-attachment/")) {
                                            v.substringAfter(".tam-attachment/").substringBefore('?').split('/').size == 3
                                        } else {
                                            isOpenThumbUrl(v)
                                        }
                                        f.set(photoItem, if (isThumb) chosenThumb else chosenFull)
                                    }
                                    v.startsWith("image/") -> f.set(photoItem, mime ?: if (isGif) "image/webp" else "image/jpeg")
                                    templateMsgId.length >= 4 && v == templateMsgId -> f.set(photoItem, primaryKey)
                                    (v.startsWith("$") && v.length in 32..40) || isUuidStr(v) ->
                                        f.set(photoItem, java.util.UUID.randomUUID().toString().uppercase())
                                }
                                is Uri -> {
                                    val vs = v.toString()
                                    if (vs.startsWith("msgr_media:/")) {
                                        f.set(photoItem, Uri.parse(chosenFull))
                                    } else if (vs.startsWith("msys://") || vs.startsWith("file://") || vs.startsWith("https://") || vs.startsWith("http://")) {
                                        val isThumb = if (vs.contains(".tam-attachment/")) {
                                            vs.substringAfter(".tam-attachment/").substringBefore('?').split('/').size == 3
                                        } else {
                                            isOpenThumbUrl(vs)
                                        }
                                        f.set(photoItem, Uri.parse(if (isThumb) chosenThumb else chosenFull))
                                    }
                                }
                            }
                        }
                    }
                    (photoItem as? Parcelable)?.let { marshalParcelableBase64(it) }?.let(itemsArr::put)
                }
            }
        }

        if (allUris.isEmpty()) return false
        if (itemsArr.length() == 0) {
            // No photo template yet: still kick off TAM mirroring + 1-UUID backfill for every URI!
            val dummyJson = JSONObject().apply {
                put("ver", appVersionCode)
                put("ts", System.currentTimeMillis())
                put("type", TYPE_OTHER)
            }
            archiveSnapshotAsync(ctx, MemorySnapshot(dummyJson, emptyList(), allUris.toList()), keys, saveRecord = false)
            XposedBridge.log("$TAG: [msgr-ar] cold-start mirrored ${allUris.size} URI(s) k=$primaryKey eq8=$hasAttach (no photo_template yet)")
            return true
        }

        val isAllGif = archivedAsGif && itemsArr.length() == 1
        val json = JSONObject().apply {
            put("ver", appVersionCode)
            put("ts", System.currentTimeMillis())
            put("type", TYPE_PHOTO)
            put("items", itemsArr)
            put("summary", if (isAllGif) "[GIF]" else "[Photo x${itemsArr.length()}]")
        }
        archiveSnapshotAsync(ctx, MemorySnapshot(json, emptyList(), allUris.toList()), keys)
        XposedBridge.log(
            "$TAG: [msgr-ar] cold-start archived ${if (isAllGif) "GIF" else "PHOTO"} k=$primaryKey eq8=$hasAttach items=${itemsArr.length()} uris=${allUris.size}"
        )
        return true
    }

    private fun archiveMessageAsync(
        ctx: Context,
        msg: Any,
        keys: List<String>,
        msgList: Any? = null,
        row: Int = -1,
    ) {
        if (keys.isEmpty()) return
        val snapRes = runCatching { buildSnapshotInMemory(msg, msgList, row) }
        val record = snapRes.getOrNull() ?: run {
            val detail = when {
                snapRes.isFailure -> "err=${snapRes.exceptionOrNull()?.javaClass?.simpleName}:${snapRes.exceptionOrNull()?.message}"
                photoModel?.msgCls?.isInstance(msg) == true -> {
                    val list = runCatching { photoMsgListField?.get(msg) as? List<*> }.getOrNull()
                    val first = list?.firstOrNull()
                    "list=${list?.size ?: "null"} first=${first?.javaClass?.simpleName ?: "null"} parcel=${first is Parcelable}"
                }
                else -> "empty"
            }
            XposedBridge.log("$TAG: [msgr-ar] buildSnapshotInMemory null for ${msg.javaClass.name} keys=${keys.firstOrNull()} ($detail)")
            return
        }
        when (record.json.optString("type")) {
            TYPE_PHOTO -> persistPhotoTemplateIfNeeded(ctx, record.json, keys.firstOrNull())
            TYPE_VIDEO -> persistVideoTemplateIfNeeded(ctx, record.json, keys.firstOrNull())
            TYPE_STICKER_ASSET -> persistStickerAssetTemplateIfNeeded(ctx, record.json, keys.firstOrNull())
        }
        archiveSnapshotAsync(ctx, record, keys)
    }

    private fun archiveSnapshotAsync(
        ctx: Context,
        record: MemorySnapshot,
        keys: List<String>,
        saveRecord: Boolean = true,
    ) {
        val root = File(ctx.filesDir, VAULT_DIR)
        val recDir = File(root, RECORDS_DIR)
        val mediaDir = File(root, MEDIA_DIR)
        val recType = record.json.optString("type")
        val isText = recType == TYPE_TEXT
        val baseJsonStr = record.json.toString()
        val mediaConcurrent = ConcurrentHashMap<String, String>()
        val tamConcurrent = ConcurrentHashMap<String, JSONObject>()
        val flushQueued = AtomicBoolean(false)

        val writeRecord: (Boolean) -> Unit = { includeMedia ->
            recDir.mkdirs()
            val mergedBase = if (includeMedia) JSONObject(baseJsonStr) else null
            for (k in keys) {
                val h = hashKey(k)
                val cachedType = vaultKeyTypes[h]
                if (isText && cachedType != null && cachedType in RICHER_RECORD_TYPES) continue
                val target = File(recDir, "$h.json")
                if (!includeMedia && cachedType == recType && target.exists()) {
                    val existingTxt = runCatching { target.readText(Charsets.UTF_8) }.getOrDefault("")
                    if (existingTxt.contains("\"media\":{")) continue
                }
                if (isText && cachedType == null && target.exists()) {
                    val existingType = runCatching {
                        JSONObject(target.readText(Charsets.UTF_8)).optString("type")
                    }.getOrDefault("")
                    vaultKeyTypes[h] = existingType
                    if (existingType in RICHER_RECORD_TYPES) continue
                }
                val bytes = if (!includeMedia || (mediaConcurrent.isEmpty() && tamConcurrent.isEmpty())) {
                    baseJsonStr.toByteArray(Charsets.UTF_8)
                } else {
                    val copy = JSONObject(mergedBase!!.toString())
                    val existingObj = if (target.exists()) {
                        runCatching { JSONObject(target.readText(Charsets.UTF_8)) }.getOrNull()
                    } else null
                    val mm = JSONObject()
                    existingObj?.optJSONObject("media")?.let { prev ->
                        val it = prev.keys()
                        while (it.hasNext()) {
                            val mk = it.next()
                            val mv = prev.optString(mk)
                            if (mv.isNotEmpty()) mm.put(mk, mv)
                        }
                    }
                    for ((mk, mv) in mediaConcurrent) mm.put(mk, mv)
                    if (mm.length() > 0) copy.put("media", mm)

                    val tm = JSONObject()
                    existingObj?.optJSONObject("tam")?.let { prev ->
                        val it = prev.keys()
                        while (it.hasNext()) {
                            val tk = it.next()
                            prev.optJSONObject(tk)?.let { tv -> tm.put(tk, tv) }
                        }
                    }
                    for ((tk, tv) in tamConcurrent) tm.put(tk, tv)
                    if (tm.length() > 0) copy.put("tam", tm)

                    copy.toString().toByteArray(Charsets.UTF_8)
                }
                target.writeBytes(bytes)
                vaultKeyTypes[h] = recType
            }
        }
        val scheduleMediaFlush: () -> Unit = {
            if (saveRecord && flushQueued.compareAndSet(false, true)) {
                recordIoExecutor.execute {
                    flushQueued.set(false)
                    runCatching { writeRecord(true) }
                }
            }
        }

        // Phase 1: write JSON record immediately on dedicated single-writer recordIoExecutor
        if (saveRecord) {
            recordIoExecutor.execute { runCatching { writeRecord(false) } }
        }

        val hasMedia = record.localPaths.isNotEmpty() || record.downloadUris.isNotEmpty()
        if (!hasMedia) {
            ioExecutor.execute { runCatching { schedulePrune(root) } }
            return
        }

        acquireBriefWakeLockIfScreenOff(15_000L)
        val remaining = java.util.concurrent.atomic.AtomicInteger(record.localPaths.size + record.downloadUris.size)
        val onItemDone: () -> Unit = {
            if (remaining.decrementAndGet() <= 0) {
                runCatching { schedulePrune(root) }
            }
        }

        // Fan out every local file path and msys:// TAM copy in parallel on fast localMedia pool
        for (path in record.localPaths) {
            ioExecutor.execute {
                try {
                    mediaDir.mkdirs()
                    val mirroredName = mirrorLocalFile(mediaDir, path)
                    if (mirroredName != null) {
                        mediaConcurrent[path] = mirroredName
                        scheduleMediaFlush()
                    }
                } catch (_: Throwable) {
                } finally {
                    onItemDone()
                }
            }
        }

        val tamRetryDelaysMs = when (recType) {
            TYPE_VIDEO -> longArrayOf(250L, 600L, 1200L, 2500L, 5000L, 8_000L, 12_000L, 15_000L, 20_000L, 30_000L, 30_000L)
            TYPE_PHOTO -> longArrayOf(250L, 500L, 1_000L, 1_500L, 2_000L, 3_000L, 3_000L, 3_000L, 4_000L, 4_000L, 5_000L, 8_000L, 12_000L, 15_000L, 25_000L)
            else -> longArrayOf(250L, 600L, 1200L, 2500L, 5000L, 8_000L, 12_000L)
        }

        // Fan out every URI in parallel: msys:// -> fast local pool (deduplicated retries while
        // screen-off Doze finishes downloading full-res att.* over prev.*), https/http -> HTTP pool.
        for (uriStr in record.downloadUris) {
            if (uriStr.startsWith("msys://")) {
                val retryKey = "${keys.firstOrNull() ?: ""}|$uriStr"
                if (!activeTamRetries.add(retryKey)) {
                    onItemDone()
                    continue
                }
                var lastMirroredBankPath: String? = null
                fun attemptTamMirror(attemptIdx: Int) {
                    ioExecutor.execute {
                        var gotFull = false
                        var scheduledNext = false
                        try {
                            mediaDir.mkdirs()
                            val tam = resolveTamMapping(ctx, uriStr)
                            if (tam != null) {
                                val isPrev = File(tam.localPath).name.startsWith("prev.")
                                if (tam.localPath != lastMirroredBankPath) {
                                    val mirroredName = mirrorLocalFile(mediaDir, tam.localPath)
                                    if (mirroredName != null) {
                                        lastMirroredBankPath = tam.localPath
                                        if (mirroredUriPathCache.size > 512) mirroredUriPathCache.clear()
                                        mirroredUriPathCache[uriStr] = File(mediaDir, mirroredName).absolutePath
                                        mediaConcurrent[uriStr] = mirroredName
                                        tamConcurrent[uriStr] = JSONObject().apply {
                                            put("pref", tam.prefName)
                                            put("key", tam.key)
                                            put("bank", tam.localPath)
                                            put("file", mirroredName)
                                        }
                                        scheduleMediaFlush()
                                        if (recType == TYPE_PHOTO || recType == TYPE_STICKER_ASSET) {
                                            // Immediately invalidate stale prev/unresolved cache across ALL linked keys
                                            // (keep map entry until retries finish so att.* upgrades also re-evict all rows).
                                            val linked = photoUriToCacheKeys[uriStr]?.toList().orEmpty()
                                            val allEvict = if (linked.isEmpty()) keys else (keys + linked).distinct()
                                            evictLiveCache(allEvict)
                                            for (ek in allEvict) {
                                                photoUpgradeLastCheckMs.remove(ek)
                                                photoPromotedMinScore.remove(ek)
                                            }
                                        }
                                        if (attemptIdx > 0) {
                                            val sz = File(mediaDir, mirroredName).length()
                                            XposedBridge.log(
                                                "$TAG: [msgr-ar] tam-retry ok k=${keys.firstOrNull()} try=$attemptIdx " +
                                                    "kind=${if (isPrev) "prev" else "att"} bytes=$sz"
                                            )
                                        }
                                    }
                                }
                                if (!isPrev && lastMirroredBankPath != null) {
                                    gotFull = true
                                    deriveFullResTamKey(tam.key)?.let { fullKey ->
                                        runCatching {
                                            val sp = ctx.getSharedPreferences(tam.prefName, Context.MODE_PRIVATE)
                                            if (sp.getString(fullKey, null).isNullOrEmpty()) {
                                                sp.edit().putString(fullKey, tam.localPath).apply()
                                                XposedBridge.log(
                                                    "$TAG: [msgr-ar] tam-backfill k=${keys.firstOrNull()} 1-uuid -> ${File(tam.localPath).name.takeLast(32)}"
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (recType == TYPE_VIDEO && !gotFull && uriStr.contains(".tam-attachment/")) {
                                if (attemptIdx == 0 && msysVideoProbedKeys.add(uriStr)) {
                                    probeMsysVideoStreamOnce(ctx, uriStr, keys.firstOrNull())
                                }
                                val prevName = mediaConcurrent[uriStr]
                                val prevLen = if (prevName != null) File(mediaDir, prevName).length() else 0L
                                val exoRes = tryAssembleExoVideoToVault(ctx, mediaDir, uriStr)
                                if (exoRes != null) {
                                    val (mirroredName, isComplete) = exoRes
                                    val newLen = File(mediaDir, mirroredName).length()
                                    val changed = (prevName != mirroredName) || (newLen > prevLen)
                                    if (prevName != mirroredName) {
                                        mediaConcurrent[uriStr] = mirroredName
                                        scheduleMediaFlush()
                                    }
                                    if (changed || isComplete) {
                                        // Drop stale pre-MP4 / partial video from RAM cache across ALL message keys
                                        evictLiveCache(keys)
                                        videoUriToCacheKeys.remove(uriStr)?.let { linked ->
                                            evictLiveCache(linked.toList())
                                        }
                                    }
                                    if (isComplete) {
                                        gotFull = true
                                        XposedBridge.log(
                                            "$TAG: [msgr-ar] exo-video ok k=${keys.firstOrNull()} try=$attemptIdx bytes=$newLen full=true"
                                        )
                                    }
                                }
                            }
                        } catch (_: Throwable) {
                        } finally {
                            if (attemptIdx == 0) onItemDone()
                            if (!gotFull && attemptIdx < tamRetryDelaysMs.size) {
                                val delay = tamRetryDelaysMs[attemptIdx]
                                acquireBriefWakeLockIfScreenOff(delay + 5_000L)
                                scheduledNext = runCatching {
                                    pumpExecutor.schedule(
                                        { attemptTamMirror(attemptIdx + 1) },
                                        delay,
                                        TimeUnit.MILLISECONDS,
                                    )
                                    true
                                }.getOrDefault(false)
                            }
                            if (!scheduledNext) {
                                activeTamRetries.remove(retryKey)
                                if (recType == TYPE_PHOTO || recType == TYPE_STICKER_ASSET) {
                                    photoUriToCacheKeys.remove(uriStr)
                                }
                            }
                        }
                    }
                }
                attemptTamMirror(0)
            } else {
                val isVidHttp = recType == TYPE_VIDEO && isLikelyVideoCdnUrl(uriStr)
                httpMediaExecutor.execute {
                    try {
                        mediaDir.mkdirs()
                        if (!mediaConcurrent.containsKey(uriStr)) {
                            val retryDelays = if (isVidHttp) longArrayOf(0L, 2_000L, 5_000L, 12_000L) else longArrayOf(0L)
                            var mirroredName: String? = null
                            for (delay in retryDelays) {
                                if (delay > 0L) Thread.sleep(delay)
                                mirroredName = mirrorUriToVault(ctx, mediaDir, uriStr, isVideo = isVidHttp)
                                if (mirroredName != null) break
                            }
                            if (mirroredName != null) {
                                if (mirroredUriPathCache.size > 512) mirroredUriPathCache.clear()
                                mirroredUriPathCache[uriStr] = File(mediaDir, mirroredName).absolutePath
                                mediaConcurrent[uriStr] = mirroredName
                                scheduleMediaFlush()
                                if (isVidHttp) {
                                    evictLiveCache(keys)
                                    videoUriToCacheKeys.remove(uriStr)?.let { linked ->
                                        evictLiveCache(linked.toList())
                                    }
                                    XposedBridge.log(
                                        "$TAG: [msgr-ar] open-video mirrored k=${keys.firstOrNull()} bytes=${File(mediaDir, mirroredName).length()}"
                                    )
                                } else if (recType == TYPE_PHOTO || recType == TYPE_STICKER_ASSET) {
                                    val linked = photoUriToCacheKeys.remove(uriStr)?.toList().orEmpty()
                                    val allEvict = if (linked.isEmpty()) keys else (keys + linked).distinct()
                                    evictLiveCache(allEvict)
                                    for (ek in allEvict) {
                                        photoUpgradeLastCheckMs.remove(ek)
                                        photoPromotedMinScore.remove(ek)
                                    }
                                }
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        onItemDone()
                    }
                }
            }
        }
    }

    private class MemorySnapshot(
        val json: JSONObject,
        val localPaths: List<String>,
        val downloadUris: List<String> = emptyList(),
    )

    private fun unwrapFacebookRedirectUrl(rawUrl: String): String {
        val cleaned = rawUrl.trim().trimEnd('.', ',', ';', ':', ')', ']', '}')
        return runCatching {
            val uri = Uri.parse(cleaned)
            val host = uri.host?.lowercase().orEmpty()
            if ((host == "l.facebook.com" || host == "lm.facebook.com" || host == "l.messenger.com") &&
                uri.path?.startsWith("/l.php") == true
            ) {
                uri.getQueryParameter("u")?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: cleaned
            } else {
                cleaned
            }
        }.getOrDefault(cleaned)
    }

    private val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    private fun isJunkXmaString(s: String): Boolean {
        if (s.isBlank()) return true
        val t = s.trim()
        if (t.length <= 1) return true
        if (t == "true" || t == "false" || t == "null" || t == "UNKNOWN" || t == "XMA_MESSAGE") return true
        if (t.startsWith("xma_")) return true
        if (t.startsWith("image/") || t.startsWith("video/") || t.startsWith("audio/")) return true
        if (UUID_REGEX.matches(t)) return true
        if (t.startsWith("ee.mid.") || t.startsWith("mid.$") || t.startsWith("m_")) return true
        if (t.startsWith("msys://") || t.startsWith("msgr_media:") || t.startsWith("content://") || t.startsWith("file://")) return true
        if (t.all { it in '0'..'9' }) return true
        if (isStaticPlaceholderUrl(t) || isMediaCdnPreviewUrl(t)) return true
        return false
    }

    private fun isMediaCdnPreviewUrl(url: String): Boolean {
        val low = url.lowercase()
        return low.contains("scontent") || low.contains("fbcdn.net") || low.contains("cdninstagram.com") ||
            low.contains("fbsbx.com") || low.contains("/messaging/lightspeed/media_fallback/") ||
            low.contains("access_token=")
    }

    private fun extractUrlsFromText(text: String): List<String> {
        val out = LinkedHashSet<String>()
        for (m in HTTP_URL_REGEX.findAll(text)) {
            val u = unwrapFacebookRedirectUrl(m.value)
            if (u.startsWith("http://") || u.startsWith("https://")) {
                if (!isStaticPlaceholderUrl(u) && !isMediaCdnPreviewUrl(u)) {
                    out.add(u)
                }
            }
        }
        return out.toList()
    }

    private fun formatXmaFieldsSummary(msg: Any): String {
        val parts = ArrayList<String>()
        var c: Class<*>? = msg.javaClass
        var depth = 0
        while (c != null && c != Any::class.java && depth++ < 3) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                val v = runCatching {
                    f.isAccessible = true
                    f.get(msg)
                }.getOrNull() ?: continue
                val desc = when (v) {
                    is String -> {
                        val hasHttp = v.contains("http://") || v.contains("https://")
                        if (hasHttp) "http(len=${v.length})" else "str(len=${v.length})"
                    }
                    is CharSequence -> {
                        val s = v.toString()
                        val hasHttp = s.contains("http://") || s.contains("https://")
                        if (hasHttp) "csHttp(len=${s.length})" else "cs(len=${s.length})"
                    }
                    is Uri -> "uri(${v.scheme},len=${v.toString().length})"
                    is Iterable<*> -> "list(n=${runCatching { v.count() }.getOrDefault(-1)})"
                    is Int, is Long, is Boolean, is Double, is Float -> "${v.javaClass.simpleName}"
                    else -> {
                        val subUrls = ArrayList<String>()
                        val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                        collectXmaCandidatesRecursive(v, LinkedHashSet(), subUrls, visited, depth = 1)
                        if (subUrls.isNotEmpty()) "${v.javaClass.simpleName}(urls=${subUrls.size})" else v.javaClass.simpleName
                    }
                }
                parts.add("${f.name}:$desc")
                if (parts.size >= 24) break
            }
            c = c.superclass
        }
        return parts.joinToString(" ")
    }

    private fun collectXmaCandidatesRecursive(
        obj: Any?,
        texts: LinkedHashSet<String>,
        urls: MutableList<String>,
        visited: MutableSet<Any>,
        depth: Int = 0,
    ) {
        if (obj == null || depth > 4 || !visited.add(obj)) return
        when (obj) {
            is String -> {
                if (!isJunkXmaString(obj)) {
                    val found = extractUrlsFromText(obj)
                    if (found.isNotEmpty()) {
                        urls.addAll(found)
                    }
                    if (!isMediaCdnPreviewUrl(obj)) {
                        texts.add(obj.trim())
                    }
                }
                return
            }
            is CharSequence -> {
                val s = obj.toString()
                if (!isJunkXmaString(s)) {
                    val found = extractUrlsFromText(s)
                    if (found.isNotEmpty()) {
                        urls.addAll(found)
                    }
                    if (!isMediaCdnPreviewUrl(s)) {
                        texts.add(s.trim())
                    }
                }
                return
            }
            is Uri -> {
                val scheme = obj.scheme?.lowercase()
                if (scheme == "http" || scheme == "https") {
                    val u = unwrapFacebookRedirectUrl(obj.toString())
                    if (!isStaticPlaceholderUrl(u) && !isMediaCdnPreviewUrl(u)) {
                        urls.add(u)
                    }
                }
                return
            }
            is Iterable<*> -> {
                var i = 0
                for (el in obj) {
                    if (i++ >= 12) break
                    collectXmaCandidatesRecursive(el, texts, urls, visited, depth + 1)
                }
                return
            }
            is Array<*> -> {
                for (i in 0 until minOf(obj.size, 12)) {
                    collectXmaCandidatesRecursive(obj[i], texts, urls, visited, depth + 1)
                }
                return
            }
        }
        val pkg = obj.javaClass.name
        if (obj.javaClass.isPrimitive || pkg.startsWith("java.lang.") || pkg.startsWith("android.graphics.") ||
            pkg.startsWith("android.content.") || pkg.startsWith("android.view.") || pkg.startsWith("android.os.Parcel")
        ) return
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                val v = runCatching {
                    f.isAccessible = true
                    f.get(obj)
                }.getOrNull() ?: continue
                collectXmaCandidatesRecursive(v, texts, urls, visited, depth + 1)
            }
            c = c.superclass
        }
    }

    private fun extractFullXmaSnapshot(msg: Any, msgList: Any?, row: Int): Pair<String, List<String>>? {
        val rawTexts = LinkedHashSet<String>()
        val rawUrls = ArrayList<String>()
        val rowText = if (msgList != null && row >= 0) {
            runCatching { textMethod?.invoke(msgList, row) as? String }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() && !isPlaceholderTombstoneText(it) }
        } else null
        if (rowText != null) {
            rawUrls.addAll(extractUrlsFromText(rowText))
            rawTexts.add(rowText)
        }
        val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        collectXmaCandidatesRecursive(msg, rawTexts, rawUrls, visited, depth = 0)

        // Deduplicate URLs: unwrap redirects, drop strict prefixes of longer kept URLs
        val distinctUrls = LinkedHashSet<String>()
        for (u in rawUrls.sortedByDescending { it.length }) {
            if (distinctUrls.none { it.startsWith(u) && it.length > u.length }) {
                distinctUrls.add(u)
            }
        }
        val urlList = distinctUrls.toList()
        val urlHosts = urlList.mapNotNull { runCatching { Uri.parse(it).host?.lowercase()?.removePrefix("www.") }.getOrNull() }.toSet()

        // Build clean ordered parts: full rowText first, then full URLs not already inside rowText,
        // then non-redundant caption/title strings (dropping bare domain labels when full URL exists).
        val outParts = ArrayList<String>()
        if (rowText != null) outParts.add(rowText)
        for (u in urlList) {
            if (outParts.none { it.contains(u) }) outParts.add(u)
        }
        val extraCap = 4
        var extras = 0
        for (t in rawTexts) {
            if (extras >= extraCap) break
            val lowHost = t.lowercase().removePrefix("www.").trimEnd('/')
            if (urlHosts.isNotEmpty() && lowHost in urlHosts) continue
            if (outParts.any { it.contains(t) }) continue
            if (isPlaceholderTombstoneText(t)) continue
            outParts.add(t)
            extras++
        }
        if (outParts.isEmpty() && urlList.isEmpty()) return null
        val finalText = outParts.joinToString("\n").ifEmpty { urlList.joinToString("\n") }
        return finalText to urlList
    }

    private fun buildSnapshotInMemory(msg: Any, msgList: Any? = null, row: Int = -1): MemorySnapshot? {
        val localPaths = LinkedHashSet<String>()
        val downloadUris = LinkedHashSet<String>()
        val json = JSONObject().apply {
            put("ver", appVersionCode)
            put("ts", System.currentTimeMillis())
        }

        when {
            textModel?.msgCls?.isInstance(msg) == true -> {
                val fieldText = (textMsgCharField?.get(msg) as? CharSequence)?.toString()
                val rowText = if (msgList != null && row >= 0) {
                    runCatching { textMethod?.invoke(msgList, row) as? String }.getOrNull()
                } else null
                val text = when {
                    rowText.isNullOrEmpty() || isPlaceholderTombstoneText(rowText) -> fieldText
                    fieldText.isNullOrEmpty() || isPlaceholderTombstoneText(fieldText) -> rowText
                    rowText.length > fieldText.length ||
                        (rowText.contains("http") && !fieldText.contains("http")) -> rowText
                    else -> fieldText
                }
                if (text.isNullOrEmpty() || isPlaceholderTombstoneText(text)) return null
                json.put("type", TYPE_TEXT)
                json.put("text", text)
                val urls = extractUrlsFromText(text)
                if (urls.isNotEmpty()) {
                    json.put("urls", JSONArray(urls))
                }
                textMsgIntField?.let { f ->
                    runCatching { f.getInt(msg) }.getOrNull()?.let { json.put("styleInt", it) }
                }
                textMsgBoolField?.let { f ->
                    runCatching { f.getBoolean(msg) }.getOrNull()?.let { json.put("flagBool", it) }
                }
            }
            photoModel?.msgCls?.isInstance(msg) == true -> {
                val list = photoMsgListField?.get(msg) as? List<*> ?: return null
                if (list.isEmpty()) return null
                val arr = JSONArray()
                for (item in list) {
                    if (item is Parcelable) {
                        collectLocalPaths(item, localPaths)
                        collectDownloadUris(item, downloadUris)
                        marshalParcelableBase64(item)?.let(arr::put)
                    }
                }
                if (arr.length() == 0) return null
                json.put("type", TYPE_PHOTO)
                json.put("items", arr)
                json.put("summary", "[Photo x${arr.length()}]")
            }
            videoModel?.msgCls?.isInstance(msg) == true -> {
                val vid = videoMsgField?.get(msg) as? Parcelable ?: return null
                collectLocalPaths(vid, localPaths)
                collectDownloadUris(vid, downloadUris)
                val nestedUris = ArrayList<String>()
                val vVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                collectTamUrisRecursive(vid, nestedUris, vVisited, includeHttp = true)
                for (u in nestedUris) {
                    if (!isStaticPlaceholderUrl(u)) downloadUris.add(u)
                }
                val b64 = marshalParcelableBase64(vid) ?: return null
                json.put("type", TYPE_VIDEO)
                json.put("item", b64)
                json.put("summary", "[Video]")
            }
            audioModel?.msgCls?.isInstance(msg) == true -> {
                val uri = audioMsgUriField?.get(msg) as? Uri
                val dur = audioMsgDurField?.getLong(msg) ?: 0L
                val wave = audioMsgWaveField?.get(msg) as? Parcelable
                if (uri != null) {
                    val s = uri.toString()
                    extractLocalFilePath(s)?.let(localPaths::add)
                    if (isDownloadableUri(s)) downloadUris.add(s)
                }
                json.put("type", TYPE_AUDIO)
                json.put("uri", uri?.toString() ?: "")
                json.put("dur", dur)
                wave?.let { marshalParcelableBase64(it)?.let { b64 -> json.put("wave", b64) } }
                json.put("summary", "[Voice message ${dur / 1000}s]")
            }
            docModel?.msgCls?.isInstance(msg) == true -> {
                val list = docMsgListField?.get(msg) as? List<*> ?: return null
                if (list.isEmpty()) return null
                val arr = JSONArray()
                var firstName = ""
                for (item in list) {
                    if (item is Parcelable) {
                        collectLocalPaths(item, localPaths)
                        if (firstName.isEmpty()) {
                            firstName = runCatching {
                                item.javaClass.declaredFields
                                    .filter { !Modifier.isStatic(it.modifiers) && it.type == String::class.java }
                                    .mapNotNull { f ->
                                        f.isAccessible = true
                                        f.get(item) as? String
                                    }
                                    .firstOrNull { it.contains('.') && !it.contains('/') }
                                    .orEmpty()
                            }.getOrDefault("")
                        }
                        marshalParcelableBase64(item)?.let(arr::put)
                    }
                }
                if (arr.length() == 0) return null
                json.put("type", TYPE_DOC)
                json.put("items", arr)
                json.put("summary", if (firstName.isNotEmpty()) "[File: $firstName]" else "[File x${arr.length()}]")
            }
            stickerModel?.msgCls?.isInstance(msg) == true -> {
                val stk = stickerMsgField?.get(msg) as? Parcelable
                val strs = JSONArray()
                var hasAnyStr = false
                for (f in stickerMsgStrFields) {
                    val s = f.get(msg) as? String
                    if (!s.isNullOrEmpty()) hasAnyStr = true
                    strs.put(s ?: JSONObject.NULL)
                }
                if (stk == null && !hasAnyStr) return null
                json.put("type", TYPE_STICKER)
                json.put("strs", strs)
                json.put("summary", "[Sticker]")
                if (stk != null) {
                    collectLocalPaths(stk, localPaths)
                    collectDownloadUris(stk, downloadUris)
                    marshalParcelableBase64(stk)?.let { json.put("item", it) }
                }
                (stickerMsgBoolField?.get(msg) as? Boolean)?.let { json.put("bool", it) }
                (stickerMsgSuperStrField?.get(msg) as? String)?.let { json.put("superStr", it) }
            }
            stickerAssetModel?.msgCls?.isInstance(msg) == true -> {
                val photo = stickerAssetMsgPhotoField?.get(msg) as? Parcelable ?: return null
                collectLocalPaths(photo, localPaths)
                collectDownloadUris(photo, downloadUris)
                val b64 = marshalParcelableBase64(photo) ?: return null
                json.put("type", TYPE_STICKER_ASSET)
                json.put("item", b64)
                (stickerAssetMsgStrField?.get(msg) as? String)?.let { json.put("str", it) }
                json.put("summary", "[Sticker]")
            }
            xmaModel?.msgCls?.isInstance(msg) == true -> {
                if (xmaDumpedOnce.compareAndSet(false, true)) {
                    XposedBridge.log("$TAG: [msgr-ar] xma-dump cls=${msg.javaClass.name} ${formatXmaFieldsSummary(msg)}")
                }
                val (finalText, urlList) = extractFullXmaSnapshot(msg, msgList, row) ?: return null
                json.put("type", TYPE_XMA)
                json.put("text", finalText)
                if (urlList.isNotEmpty()) {
                    json.put("urls", JSONArray(urlList))
                }
            }
            else -> return null
        }

        return MemorySnapshot(json, localPaths.toList(), downloadUris.toList())
    }

    private fun restoreFromDiskVault(ctx: Context, tombstone: Any, keys: List<String>): Any? {
        val root = File(ctx.filesDir, VAULT_DIR)
        val recDir = File(root, RECORDS_DIR)
        val mediaDir = File(root, MEDIA_DIR)
        if (!recDir.exists()) return null

        val recFile = keys.asSequence()
            .map { File(recDir, "${hashKey(it)}.json") }
            .firstOrNull { it.exists() }
            ?: run {
                // Messenger occasionally bumps a recalled tombstone's sender:epochMs key by +1..+3ms
                // relative to the archived original message. Fall back within a tight window.
                var driftHit: File? = null
                val offsets = intArrayOf(-1, -2, -3, 1, 2, 3)
                for (k in keys) {
                    val colon = k.indexOf(':')
                    if (colon <= 0 || colon >= k.length - 1) continue
                    val sender = k.substring(0, colon)
                    val tsStr = k.substring(colon + 1)
                    if (tsStr.length != 13 || !tsStr.all { it in '0'..'9' }) continue
                    val ts = tsStr.toLongOrNull() ?: continue
                    for (dt in offsets) {
                        val f = File(recDir, "${hashKey("$sender:${ts + dt}")}.json")
                        if (f.exists()) {
                            driftHit = f
                            XposedBridge.log("$TAG: [msgr-ar] restoreFromDiskVault drift-hit k=$k dt=${dt}ms")
                            break
                        }
                    }
                    if (driftHit != null) break
                }
                driftHit
            }
            ?: run {
                XposedBridge.log("$TAG: [msgr-ar] restoreFromDiskVault miss for ${keys.joinToString(",")}")
                return null
            }
        runCatching { recFile.setLastModified(System.currentTimeMillis()) }

        return runCatching {
            val json = JSONObject(recFile.readText(Charsets.UTF_8))
            restoreTamEntries(ctx, mediaDir, json.optJSONObject("tam"))
            val mediaMap = json.optJSONObject("media")
            val remappedPaths = HashMap<String, String>()
            if (mediaMap != null) {
                val it = mediaMap.keys()
                while (it.hasNext()) {
                    val origPath = it.next()
                    val mirroredName = mediaMap.optString(origPath)
                    if (mirroredName.isNotEmpty()) {
                        val mirrored = File(mediaDir, mirroredName)
                        if (mirrored.exists()) {
                            if (isDownloadableUri(origPath)) {
                                remappedPaths[origPath] = mirrored.absolutePath
                            } else {
                                val orig = File(origPath)
                                if (!orig.exists()) {
                                    val copiedBack = runCatching {
                                        orig.parentFile?.mkdirs()
                                        mirrored.copyTo(orig, overwrite = true)
                                        true
                                    }.getOrDefault(false)
                                    if (!copiedBack) {
                                        remappedPaths[origPath] = mirrored.absolutePath
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val savedVer = json.optLong("ver", -1L)
            val sameVersion = (savedVer <= 0L) || (savedVer == appVersionCode && appVersionCode > 0L)
            val type = json.optString("type")
            val fallbackSummary = json.optString("summary", json.optString("text", ""))

            when (type) {
                TYPE_TEXT, TYPE_XMA -> {
                    val baseText = json.optString("text")
                    val urlsArr = json.optJSONArray("urls")
                    val missingUrls = ArrayList<String>()
                    if (urlsArr != null) {
                        for (i in 0 until urlsArr.length()) {
                            val u = urlsArr.optString(i)
                            if (u.isNotEmpty() && !baseText.contains(u)) missingUrls.add(u)
                        }
                    }
                    val text = when {
                        missingUrls.isEmpty() -> baseText
                        baseText.isEmpty() -> missingUrls.joinToString("\n")
                        else -> baseText + "\n" + missingUrls.joinToString("\n")
                    }
                    if (text.isNotEmpty() && !isPlaceholderTombstoneText(text)) buildTextMessageFromTombstone(tombstone, text, json) else null
                }
                TYPE_PHOTO -> if (sameVersion) {
                    rebuildPhotoMessage(tombstone, json, remappedPaths, keys) ?: run {
                        XposedBridge.log("$TAG: [msgr-ar] restoreFromDiskVault rebuildPhotoMessage failed for ${keys.firstOrNull()}")
                        fallbackText(tombstone, fallbackSummary)
                    }
                } else fallbackText(tombstone, fallbackSummary)
                TYPE_VIDEO -> if (sameVersion) {
                    rebuildVideoMessage(tombstone, json, remappedPaths, keys) ?: fallbackText(tombstone, fallbackSummary)
                } else fallbackText(tombstone, fallbackSummary)
                TYPE_AUDIO -> if (sameVersion) {
                    rebuildAudioMessage(tombstone, json, remappedPaths) ?: fallbackText(tombstone, fallbackSummary)
                } else fallbackText(tombstone, fallbackSummary)
                TYPE_DOC -> if (sameVersion) {
                    rebuildDocMessage(tombstone, json) ?: fallbackText(tombstone, fallbackSummary)
                } else fallbackText(tombstone, fallbackSummary)
                TYPE_STICKER -> rebuildStickerMessage(tombstone, json, sameVersion) ?: fallbackText(tombstone, fallbackSummary)
                TYPE_STICKER_ASSET -> if (sameVersion) {
                    rebuildStickerAssetMessage(tombstone, json, remappedPaths) ?: fallbackText(tombstone, fallbackSummary)
                } else fallbackText(tombstone, fallbackSummary)
                else -> fallbackText(tombstone, fallbackSummary)
            }
        }.getOrNull()
    }

    private fun deriveFullResTamKey(key: String): String? {
        if (!key.contains(".tam-attachment/")) return null
        val prefix = key.substringBefore(".tam-attachment/") + ".tam-attachment/"
        val rest = key.substringAfter(".tam-attachment/").substringBefore('?')
        val parts = rest.split('/')
        if (parts.size != 3) return null
        val pk = parts[0]
        if (pk.isEmpty() || !pk.all { it in '0'..'9' }) return null
        if (parts[1].isEmpty() || parts[2].isEmpty()) return null
        return "$prefix$pk/${parts[2]}"
    }

    private fun restoreTamEntries(ctx: Context, mediaDir: File, tamMap: JSONObject?) {
        if (tamMap == null) return
        val it = tamMap.keys()
        while (it.hasNext()) {
            val meta = tamMap.optJSONObject(it.next()) ?: continue
            val prefName = meta.optString("pref")
            val key = meta.optString("key")
            val bankPath = meta.optString("bank")
            val fileName = meta.optString("file")
            if (prefName.isEmpty() || key.isEmpty() || bankPath.isEmpty() || fileName.isEmpty()) continue
            val mirrored = File(mediaDir, fileName)
            if (!mirrored.isFile || mirrored.length() <= 0L) continue
            runCatching {
                val bankFile = File(bankPath)
                if (!bankFile.exists() || bankFile.length() == 0L) {
                    bankFile.parentFile?.mkdirs()
                    mirrored.copyTo(bankFile, overwrite = true)
                }
                val sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE)
                val editor = sp.edit()
                var changed = false
                if (sp.getString(key, null) != bankPath) {
                    editor.putString(key, bankPath)
                    changed = true
                }
                if (!bankFile.name.startsWith("prev.")) {
                    deriveFullResTamKey(key)?.let { fullKey ->
                        if (sp.getString(fullKey, null).isNullOrEmpty()) {
                            editor.putString(fullKey, bankPath)
                            changed = true
                            XposedBridge.log(
                                "$TAG: [msgr-ar] tam-backfill 1-uuid -> ${bankFile.name.takeLast(32)}"
                            )
                        }
                    }
                }
                if (changed) editor.apply()
            }
        }
    }

    private data class TamMapping(
        val prefName: String,
        val key: String,
        val localPath: String,
    )

    private fun upgradePrevToAttPath(localPath: String): String {
        val f = File(localPath)
        val name = f.name
        if (!name.startsWith("prev.")) return localPath
        val parent = f.parentFile ?: return localPath
        val att = File(parent, "att." + name.removePrefix("prev."))
        return if (att.isFile && att.length() > 0L) att.absolutePath else localPath
    }

    private fun resolveTamMapping(ctx: Context, uriStr: String): TamMapping? {
        if (!uriStr.startsWith("msys://") && !uriStr.contains(".tam-attachment/")) return null
        val lookupKey = "https://" + uriStr.substringAfter("://").substringBefore('?')
        cachedTamPrefName?.let { prefName ->
            val path = runCatching {
                ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE).getString(lookupKey, null)
            }.getOrNull()
            if (!path.isNullOrEmpty() && File(path).isFile) {
                return TamMapping(prefName, lookupKey, upgradePrevToAttPath(path))
            }
        }
        val now = System.currentTimeMillis()
        if (cachedTamPrefName != null && now - lastTamPrefScanMs < 10_000L) return null
        lastTamPrefScanMs = now
        val prefsDir = File(ctx.applicationInfo.dataDir, "shared_prefs")
        val xmlFiles = prefsDir.listFiles { f ->
            f.isFile && f.name.startsWith("media_platform_tam_uri_local_file_mapping_") && f.name.endsWith(".xml")
        } ?: return null
        for (xml in xmlFiles) {
            val prefName = xml.name.removeSuffix(".xml")
            val path = runCatching {
                ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE).getString(lookupKey, null)
            }.getOrNull()
            if (!path.isNullOrEmpty() && File(path).isFile) {
                cachedTamPrefName = prefName
                return TamMapping(prefName, lookupKey, upgradePrevToAttPath(path))
            }
        }
        return null
    }

    private fun restoreMirroredMediaIfNeeded(keys: List<String>) {
        val ctx = resolveAppContext() ?: return
        ioExecutor.execute {
            runCatching {
                val root = File(ctx.filesDir, VAULT_DIR)
                val recDir = File(root, RECORDS_DIR)
                val mediaDir = File(root, MEDIA_DIR)
                val recFile = keys.asSequence()
                    .map { File(recDir, "${hashKey(it)}.json") }
                    .firstOrNull { it.exists() } ?: return@runCatching
                val recObj = JSONObject(recFile.readText(Charsets.UTF_8))
                recObj.optJSONObject("media")?.let { mediaMap ->
                    val it = mediaMap.keys()
                    while (it.hasNext()) {
                        val origPath = it.next()
                        if (isDownloadableUri(origPath)) continue
                        val mirroredName = mediaMap.optString(origPath)
                        val orig = File(origPath)
                        val mirrored = File(mediaDir, mirroredName)
                        if (!orig.exists() && mirrored.isFile && mirrored.length() > 0L) {
                            orig.parentFile?.mkdirs()
                            mirrored.copyTo(orig, overwrite = true)
                        }
                    }
                }
                restoreTamEntries(ctx, mediaDir, recObj.optJSONObject("tam"))
            }
        }
    }

    private fun fallbackText(tombstone: Any, summary: String): Any? =
        if (summary.isNotEmpty()) buildTextMessageFromTombstone(tombstone, summary) else null

    private fun copyBaseBuilderFields(tombstone: Any, targetBuilder: Any): Boolean {
        return runCatching {
            val srcBuilder = toBuilderMethod?.invoke(tombstone) ?: return false
            for (f in baseBuilderFields) {
                runCatching { f.set(targetBuilder, f.get(srcBuilder)) }
            }
            sanitizeBuilderMetadataMaps(targetBuilder, stripSpannable = true)
            true
        }.getOrDefault(false)
    }

    private fun hasSpannableField(cls: Class<*>): Boolean =
        spannableClassCache.getOrPut(cls) {
            cls.declaredFields.any { f ->
                !Modifier.isStatic(f.modifiers) && Spannable::class.java.isAssignableFrom(f.type)
            }
        }

    private fun sanitizeBuilderMetadataMaps(builder: Any, stripSpannable: Boolean) {
        val uKey = unsentMetaKey
        val dKey = deletedMetaKey
        for (f in baseBuilderMapFields) {
            val raw = runCatching { f.get(builder) as? Map<*, *> }.getOrNull() ?: continue
            val cleaned = HashMap<Any?, Any?>(raw.size)
            for ((k, v) in raw) {
                if (k != null && (
                        (uKey != null && (k === uKey || k == uKey)) ||
                            (dKey != null && (k === dKey || k == dKey))
                        )
                ) {
                    continue
                }
                if (stripSpannable && v != null && hasSpannableField(v.javaClass)) {
                    continue
                }
                cleaned[k] = v
            }
            runCatching { f.set(builder, cleaned) }
        }
    }

    private fun buildTextMessageFromTombstone(
        tombstone: Any,
        text: String,
        json: JSONObject? = null,
    ): Any? {
        val model = textModel ?: return null
        val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
        if (!copyBaseBuilderFields(tombstone, builder)) return null
        val bChar = textBuilderCharField ?: return null
        val buildM = model.buildMethod ?: return null
        return runCatching {
            val isEmojiOnly = json?.optBoolean("flagBool", false) == true
            bChar.set(builder, if (isEmojiOnly) text else applyPrefix(text))
            if (json != null && json.has("styleInt") && !json.isNull("styleInt")) {
                textBuilderIntField?.setInt(builder, json.optInt("styleInt"))
            }
            if (json != null && json.has("flagBool") && !json.isNull("flagBool")) {
                textBuilderBoolField?.setBoolean(builder, json.optBoolean("flagBool"))
            }
            buildM.invoke(builder)
        }.getOrNull()
    }

    private fun remapMediaUrisOnObject(obj: Any, remappedPaths: Map<String, String>) {
        if (remappedPaths.isEmpty()) return
        for (f in obj.javaClass.declaredFields) {
            if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
            runCatching {
                f.isAccessible = true
                when (val v = f.get(obj)) {
                    is String -> remappedPaths[v]?.let { mirrored ->
                        f.set(obj, Uri.fromFile(File(mirrored)).toString())
                    }
                    is Uri -> remappedPaths[v.toString()]?.let { mirrored ->
                        f.set(obj, Uri.fromFile(File(mirrored)))
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun rebuildPhotoMessage(
        tombstone: Any,
        json: JSONObject,
        remappedPaths: Map<String, String>,
        cacheKeys: List<String> = emptyList(),
    ): Any? {
        val model = photoModel ?: return null
        val bList = photoBuilderListField ?: return null
        val buildM = model.buildMethod ?: return null
        val copyOf = immutableListCopyOf ?: return null
        val cl = model.msgCls.classLoader ?: return null
        val arr = json.optJSONArray("items") ?: return null
        val items = ArrayList<Any>(arr.length())
        for (i in 0 until arr.length()) {
            unmarshalParcelableBase64(arr.optString(i), PHOTO_CLS, cl)?.let { item ->
                if (cacheKeys.isNotEmpty()) {
                    for (f in item.javaClass.declaredFields) {
                        if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                        val s = runCatching {
                            f.isAccessible = true
                            when (val v = f.get(item)) {
                                is String -> v
                                is Uri -> v.toString()
                                else -> null
                            }
                        }.getOrNull() ?: continue
                        if (s.contains(".tam-attachment/") || s.startsWith("https://") || s.startsWith("http://")) {
                            photoUriToCacheKeys.getOrPut(s) { ConcurrentHashMap.newKeySet() }.addAll(cacheKeys)
                        }
                    }
                }
                remapMediaUrisOnObject(item, remappedPaths)
                items.add(item)
            }
        }
        if (items.isEmpty()) return null
        val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
        if (!copyBaseBuilderFields(tombstone, builder)) return null
        return runCatching {
            bList.set(builder, copyOf.invoke(null, items))
            buildM.invoke(builder)
        }.getOrNull()
    }

    private data class Mp4Box(val type: String, val pos: Long, val hdrLen: Long, val size: Long) {
        val dataPos: Long get() = pos + hdrLen
        val endPos: Long get() = pos + size
    }

    private fun writeU32Be(b: ByteArray, off: Int, v: Long) {
        b[off] = ((v ushr 24) and 0xFF).toByte()
        b[off + 1] = ((v ushr 16) and 0xFF).toByte()
        b[off + 2] = ((v ushr 8) and 0xFF).toByte()
        b[off + 3] = (v and 0xFF).toByte()
    }

    private fun writeU64Be(b: ByteArray, off: Int, v: Long) {
        for (i in 0 until 8) {
            b[off + i] = ((v ushr ((7 - i) * 8)) and 0xFF).toByte()
        }
    }

    private fun parseMp4BoxesInArray(b: ByteArray, start: Int, end: Int): List<Mp4Box> {
        val out = ArrayList<Mp4Box>()
        var p = start
        while (p + 8 <= end) {
            var sz = readU32Be(b, p)
            var hLen = 8L
            if (sz == 1L) {
                if (p + 16 > end) break
                sz = readU64Be(b, p + 8)
                hLen = 16L
            } else if (sz == 0L) {
                sz = (end - p).toLong()
            }
            if (sz < hLen || p.toLong() + sz > end.toLong()) break
            val typ = String(b, p + 4, 4, Charsets.ISO_8859_1)
            out.add(Mp4Box(typ, p.toLong(), hLen, sz))
            p += sz.toInt()
        }
        return out
    }

    private fun findMp4TopBoxes(file: File): List<Mp4Box> {
        return runCatching {
            val fileLen = file.length()
            if (fileLen < 16L) return emptyList()
            val out = ArrayList<Mp4Box>()
            val hdr = ByteArray(16)
            RandomAccessFile(file, "r").use { raf ->
                var pos = 0L
                while (pos + 8L <= fileLen && out.size < 64) {
                    raf.seek(pos)
                    if (raf.read(hdr, 0, 8) < 8) break
                    var sz = readU32Be(hdr, 0)
                    val typ = String(hdr, 4, 4, Charsets.ISO_8859_1)
                    var hLen = 8L
                    if (sz == 1L) {
                        if (pos + 16L > fileLen || raf.read(hdr, 8, 8) < 8) break
                        sz = readU64Be(hdr, 8)
                        hLen = 16L
                    }
                    if (sz == 0L) {
                        out.add(Mp4Box(typ, pos, hLen, -1L))
                        break
                    }
                    if (sz < hLen) break
                    out.add(Mp4Box(typ, pos, hLen, sz))
                    if (pos > Long.MAX_VALUE - sz) break
                    pos += sz
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun parseMp4ExpectedEnd(file: File): Long? {
        val boxes = findMp4TopBoxes(file)
        val mdat = boxes.firstOrNull { it.type == "mdat" } ?: return null
        return if (mdat.size > 0L) mdat.pos + mdat.size else null
    }

    private fun buildFullBox(type: String, verFlags: ByteArray, payload: ByteArray): ByteArray {
        val total = 8 + 4 + payload.size
        val out = ByteArray(total)
        writeU32Be(out, 0, total.toLong())
        val tb = type.toByteArray(Charsets.ISO_8859_1)
        System.arraycopy(tb, 0, out, 4, 4)
        System.arraycopy(verFlags, 0, out, 8, 4)
        System.arraycopy(payload, 0, out, 12, payload.size)
        return out
    }

    private fun clampPartialMp4(rawFile: File, playFile: File): Boolean {
        val fileLen = rawFile.length()
        if (fileLen < 128_000L) return false
        val top = findMp4TopBoxes(rawFile)
        val moovBox = top.firstOrNull { it.type == "moov" } ?: return false
        val mdatBox = top.firstOrNull { it.type == "mdat" } ?: return false
        if (moovBox.size !in 32L..(4L * 1024L * 1024L)) return false
        if (moovBox.endPos > mdatBox.pos || moovBox.endPos > fileLen) return false
        if (mdatBox.size <= 0L || mdatBox.pos + mdatBox.size <= fileLen) return false
        if (top.any { it.type == "moof" }) return false

        val moov = ByteArray(moovBox.size.toInt())
        val readOk = runCatching {
            RandomAccessFile(rawFile, "r").use { raf ->
                raf.seek(moovBox.pos)
                raf.readFully(moov)
            }
            true
        }.getOrDefault(false)
        if (!readOk) return false

        val moovKids = parseMp4BoxesInArray(moov, moovBox.hdrLen.toInt(), moov.size)
        if (moovKids.any { it.type == "mvex" }) return false
        val mvhd = moovKids.firstOrNull { it.type == "mvhd" } ?: return false
        val mvhdDp = mvhd.dataPos.toInt()
        val mvhdVer = moov[mvhdDp].toInt() and 0xFF
        val mvhdTs = if (mvhdVer == 0) readU32Be(moov, mvhdDp + 12) else if (mvhdVer == 1) readU32Be(moov, mvhdDp + 20) else return false
        if (mvhdTs <= 0L) return false

        val trackDursMvhd = ArrayList<Long>()
        var hasVideoTrack = false
        for (trak in moovKids) {
            if (trak.type != "trak") continue
            val tKids = parseMp4BoxesInArray(moov, trak.dataPos.toInt(), trak.endPos.toInt())
            val tkhd = tKids.firstOrNull { it.type == "tkhd" } ?: return false
            val mdia = tKids.firstOrNull { it.type == "mdia" } ?: return false
            val mKids = parseMp4BoxesInArray(moov, mdia.dataPos.toInt(), mdia.endPos.toInt())
            val mdhd = mKids.firstOrNull { it.type == "mdhd" } ?: return false
            val hdlr = mKids.firstOrNull { it.type == "hdlr" } ?: return false
            val hType = String(moov, hdlr.dataPos.toInt() + 8, 4, Charsets.ISO_8859_1)
            if (hType != "vide" && hType != "soun") continue
            if (hType == "vide") hasVideoTrack = true
            val minf = mKids.firstOrNull { it.type == "minf" } ?: return false
            val stbl = parseMp4BoxesInArray(moov, minf.dataPos.toInt(), minf.endPos.toInt())
                .firstOrNull { it.type == "stbl" } ?: return false
            val sKids = parseMp4BoxesInArray(moov, stbl.dataPos.toInt(), stbl.endPos.toInt())
            val sttsBox = sKids.firstOrNull { it.type == "stts" } ?: return false
            val stscBox = sKids.firstOrNull { it.type == "stsc" } ?: return false
            val stszBox = sKids.firstOrNull { it.type == "stsz" } ?: return false
            val stcoBox = sKids.firstOrNull { it.type == "stco" }
            val co64Box = sKids.firstOrNull { it.type == "co64" }
            if (stcoBox == null && co64Box == null) return false

            val mdhdDp = mdhd.dataPos.toInt()
            val mdhdVer = moov[mdhdDp].toInt() and 0xFF
            val mdhdTs = if (mdhdVer == 0) readU32Be(moov, mdhdDp + 12) else if (mdhdVer == 1) readU32Be(moov, mdhdDp + 20) else return false
            if (mdhdTs <= 0L) return false

            // Parse stsc
            val stscDp = stscBox.dataPos.toInt()
            val stscCnt = readU32Be(moov, stscDp + 4).toInt()
            if (stscCnt <= 0) return false
            val stscFirst = IntArray(stscCnt)
            val stscSpc = IntArray(stscCnt)
            val stscDesc = IntArray(stscCnt)
            for (i in 0 until stscCnt) {
                val base = stscDp + 8 + i * 12
                stscFirst[i] = readU32Be(moov, base).toInt()
                stscSpc[i] = readU32Be(moov, base + 4).toInt()
                stscDesc[i] = readU32Be(moov, base + 8).toInt()
            }

            // Parse stsz
            val stszDp = stszBox.dataPos.toInt()
            val defaultSz = readU32Be(moov, stszDp + 4).toInt()
            val totalSamples = readU32Be(moov, stszDp + 8).toInt()
            if (totalSamples <= 0) return false
            val sampleSizes = if (defaultSz == 0) {
                IntArray(totalSamples) { i -> readU32Be(moov, stszDp + 12 + i * 4).toInt() }
            } else null

            // Parse stco / co64
            val isCo64 = co64Box != null
            val coBox = co64Box ?: stcoBox!!
            val coDp = coBox.dataPos.toInt()
            val totalChunks = readU32Be(moov, coDp + 4).toInt()
            if (totalChunks <= 0) return false
            val chunkOffs = LongArray(totalChunks) { i ->
                if (isCo64) readU64Be(moov, coDp + 8 + i * 8) else readU32Be(moov, coDp + 8 + i * 4)
            }

            // Walk chunks & samples to find last complete sample <= fileLen
            var sIdx = 0
            var keepSamples = 0
            var keepChunks = 0
            var lastChunkOk = 0
            var lastChunkSpc = 0
            var lastChunkDesc = 1
            var runIdx = 0
            for (cIdx in 0 until totalChunks) {
                val c1 = cIdx + 1
                while (runIdx + 1 < stscCnt && stscFirst[runIdx + 1] <= c1) runIdx++
                val spc = stscSpc[runIdx]
                val desc = stscDesc[runIdx]
                var off = chunkOffs[cIdx]
                if (off >= fileLen) break
                var okInChunk = 0
                for (j in 0 until spc) {
                    if (sIdx >= totalSamples) break
                    val sz = (sampleSizes?.get(sIdx) ?: defaultSz).toLong()
                    off += sz
                    if (off <= fileLen) {
                        okInChunk++
                        sIdx++
                    } else {
                        break
                    }
                }
                if (okInChunk > 0) {
                    keepSamples = sIdx
                    keepChunks = cIdx + 1
                    lastChunkOk = okInChunk
                    lastChunkSpc = spc
                    lastChunkDesc = desc
                }
                if (okInChunk < spc) break
            }
            if (keepSamples <= 0 || keepChunks <= 0) return false

            // Rebuild stts + compute new track duration
            val sttsDp = sttsBox.dataPos.toInt()
            val sttsCnt = readU32Be(moov, sttsDp + 4).toInt()
            val sttsOut = ArrayList<Pair<Long, Long>>()
            var remS = keepSamples.toLong()
            var newDurMdhd = 0L
            for (i in 0 until sttsCnt) {
                if (remS <= 0L) break
                val cnt = readU32Be(moov, sttsDp + 8 + i * 8)
                val delta = readU32Be(moov, sttsDp + 12 + i * 8)
                val take = minOf(remS, cnt)
                if (take > 0L) {
                    sttsOut.add(take to delta)
                    newDurMdhd += take * delta
                    remS -= take
                }
            }
            val newDurMvhd = (newDurMdhd * mvhdTs) / mdhdTs
            trackDursMvhd.add(newDurMvhd)

            // Rebuild stsc
            val stscOut = ArrayList<Triple<Int, Int, Int>>()
            for (i in 0 until stscCnt) {
                if (stscFirst[i] > keepChunks) break
                stscOut.add(Triple(stscFirst[i], stscSpc[i], stscDesc[i]))
            }
            if (lastChunkOk < lastChunkSpc && stscOut.isNotEmpty()) {
                val last = stscOut.last()
                if (last.first == keepChunks) {
                    stscOut[stscOut.size - 1] = Triple(keepChunks, lastChunkOk, lastChunkDesc)
                } else {
                    stscOut.add(Triple(keepChunks, lastChunkOk, lastChunkDesc))
                }
            }

            // Rebuild stbl child boxes keeping total stbl size identical via trailing free pad
            val newStbl = ByteArrayOutputStream(stbl.size.toInt())
            for (sb in sKids) {
                val dp = sb.dataPos.toInt()
                when (sb.type) {
                    "stts" -> {
                        val pl = ByteArray(4 + sttsOut.size * 8)
                        writeU32Be(pl, 0, sttsOut.size.toLong())
                        for (i in sttsOut.indices) {
                            writeU32Be(pl, 4 + i * 8, sttsOut[i].first)
                            writeU32Be(pl, 8 + i * 8, sttsOut[i].second)
                        }
                        newStbl.write(buildFullBox("stts", moov.copyOfRange(dp, dp + 4), pl))
                    }
                    "ctts" -> {
                        val cttsCnt = readU32Be(moov, dp + 4).toInt()
                        val kept = ArrayList<Pair<Long, Long>>()
                        var remC = keepSamples.toLong()
                        for (i in 0 until cttsCnt) {
                            if (remC <= 0L) break
                            val cnt = readU32Be(moov, dp + 8 + i * 8)
                            val cOff = readU32Be(moov, dp + 12 + i * 8)
                            val take = minOf(remC, cnt)
                            if (take > 0L) {
                                kept.add(take to cOff)
                                remC -= take
                            }
                        }
                        val pl = ByteArray(4 + kept.size * 8)
                        writeU32Be(pl, 0, kept.size.toLong())
                        for (i in kept.indices) {
                            writeU32Be(pl, 4 + i * 8, kept[i].first)
                            writeU32Be(pl, 8 + i * 8, kept[i].second)
                        }
                        newStbl.write(buildFullBox("ctts", moov.copyOfRange(dp, dp + 4), pl))
                    }
                    "stsc" -> {
                        val pl = ByteArray(4 + stscOut.size * 12)
                        writeU32Be(pl, 0, stscOut.size.toLong())
                        for (i in stscOut.indices) {
                            writeU32Be(pl, 4 + i * 12, stscOut[i].first.toLong())
                            writeU32Be(pl, 8 + i * 12, stscOut[i].second.toLong())
                            writeU32Be(pl, 12 + i * 12, stscOut[i].third.toLong())
                        }
                        newStbl.write(buildFullBox("stsc", moov.copyOfRange(dp, dp + 4), pl))
                    }
                    "stsz" -> {
                        val pl = if (defaultSz == 0) ByteArray(8 + keepSamples * 4) else ByteArray(8)
                        writeU32Be(pl, 0, defaultSz.toLong())
                        writeU32Be(pl, 4, keepSamples.toLong())
                        if (defaultSz == 0 && sampleSizes != null) {
                            for (i in 0 until keepSamples) {
                                writeU32Be(pl, 8 + i * 4, sampleSizes[i].toLong())
                            }
                        }
                        newStbl.write(buildFullBox("stsz", moov.copyOfRange(dp, dp + 4), pl))
                    }
                    "stco" -> {
                        val pl = ByteArray(4 + keepChunks * 4)
                        writeU32Be(pl, 0, keepChunks.toLong())
                        for (i in 0 until keepChunks) {
                            writeU32Be(pl, 4 + i * 4, chunkOffs[i])
                        }
                        newStbl.write(buildFullBox("stco", moov.copyOfRange(dp, dp + 4), pl))
                    }
                    "co64" -> {
                        val pl = ByteArray(4 + keepChunks * 8)
                        writeU32Be(pl, 0, keepChunks.toLong())
                        for (i in 0 until keepChunks) {
                            writeU64Be(pl, 4 + i * 8, chunkOffs[i])
                        }
                        newStbl.write(buildFullBox("co64", moov.copyOfRange(dp, dp + 4), pl))
                    }
                    "stss" -> {
                        val stssCnt = readU32Be(moov, dp + 4).toInt()
                        val kept = ArrayList<Long>()
                        for (i in 0 until stssCnt) {
                            val kf = readU32Be(moov, dp + 8 + i * 4)
                            if (kf <= keepSamples.toLong()) kept.add(kf) else break
                        }
                        if (kept.isNotEmpty()) {
                            val pl = ByteArray(4 + kept.size * 4)
                            writeU32Be(pl, 0, kept.size.toLong())
                            for (i in kept.indices) writeU32Be(pl, 4 + i * 4, kept[i])
                            newStbl.write(buildFullBox("stss", moov.copyOfRange(dp, dp + 4), pl))
                        }
                    }
                    else -> {
                        newStbl.write(moov, sb.pos.toInt(), sb.size.toInt())
                    }
                }
            }
            val origPayloadLen = (stbl.size - stbl.hdrLen).toInt()
            val built = newStbl.toByteArray()
            val pad = origPayloadLen - built.size
            if (pad < 0 || pad in 1..7) return false
            System.arraycopy(built, 0, moov, stbl.dataPos.toInt(), built.size)
            if (pad >= 8) {
                val padPos = stbl.dataPos.toInt() + built.size
                writeU32Be(moov, padPos, pad.toLong())
                moov[padPos + 4] = 'f'.code.toByte()
                moov[padPos + 5] = 'r'.code.toByte()
                moov[padPos + 6] = 'e'.code.toByte()
                moov[padPos + 7] = 'e'.code.toByte()
                java.util.Arrays.fill(moov, padPos + 8, padPos + pad, 0.toByte())
            }

            // Patch mdhd, tkhd, and optional elst durations
            if (mdhdVer == 0) writeU32Be(moov, mdhdDp + 16, newDurMdhd) else writeU64Be(moov, mdhdDp + 24, newDurMdhd)
            val tkhdDp = tkhd.dataPos.toInt()
            val tkhdVer = moov[tkhdDp].toInt() and 0xFF
            if (tkhdVer == 0) writeU32Be(moov, tkhdDp + 20, newDurMvhd) else if (tkhdVer == 1) writeU64Be(moov, tkhdDp + 28, newDurMvhd)
            tKids.firstOrNull { it.type == "edts" }?.let { edts ->
                parseMp4BoxesInArray(moov, edts.dataPos.toInt(), edts.endPos.toInt())
                    .firstOrNull { it.type == "elst" }?.let { elst ->
                        val eDp = elst.dataPos.toInt()
                        val eVer = moov[eDp].toInt() and 0xFF
                        val eCnt = readU32Be(moov, eDp + 4).toInt()
                        var remE = newDurMvhd
                        for (i in 0 until eCnt) {
                            if (eVer == 0) {
                                val ep = eDp + 8 + i * 12
                                val sd = readU32Be(moov, ep)
                                val mt = readU32Be(moov, ep + 4).toInt()
                                if (mt >= 0) {
                                    val clamped = minOf(sd, remE)
                                    writeU32Be(moov, ep, clamped)
                                    remE -= clamped
                                }
                            } else if (eVer == 1) {
                                val ep = eDp + 8 + i * 20
                                val sd = readU64Be(moov, ep)
                                val mt = readU64Be(moov, ep + 8)
                                if (mt >= 0L) {
                                    val clamped = minOf(sd, remE)
                                    writeU64Be(moov, ep, clamped)
                                    remE -= clamped
                                }
                            }
                        }
                    }
            }
        }
        if (!hasVideoTrack || trackDursMvhd.isEmpty()) return false
        val clampedMvhdDur = trackDursMvhd.minOrNull() ?: return false
        if (clampedMvhdDur <= 0L) return false
        if (mvhdVer == 0) writeU32Be(moov, mvhdDp + 16, clampedMvhdDur) else writeU64Be(moov, mvhdDp + 24, clampedMvhdDur)

        val tmp = File(playFile.parentFile, "${playFile.name}.tmp")
        return runCatching {
            val buf = ByteArray(64 * 1024)
            rawFile.inputStream().use { ins ->
                tmp.outputStream().use { outs ->
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        outs.write(buf, 0, n)
                    }
                }
            }
            RandomAccessFile(tmp, "rw").use { raf ->
                raf.seek(moovBox.pos)
                raf.write(moov)
                val newMdatSz = fileLen - mdatBox.pos
                val mHdr = ByteArray(if (mdatBox.hdrLen == 16L) 16 else 8)
                if (mdatBox.hdrLen == 16L) {
                    writeU32Be(mHdr, 0, 1L)
                    System.arraycopy("mdat".toByteArray(Charsets.ISO_8859_1), 0, mHdr, 4, 4)
                    writeU64Be(mHdr, 8, newMdatSz)
                } else {
                    writeU32Be(mHdr, 0, newMdatSz)
                    System.arraycopy("mdat".toByteArray(Charsets.ISO_8859_1), 0, mHdr, 4, 4)
                }
                raf.seek(mdatBox.pos)
                raf.write(mHdr)
            }
            if (!tmp.renameTo(playFile)) {
                tmp.copyTo(playFile, overwrite = true)
                tmp.delete()
            }
            true
        }.onFailure {
            tmp.delete()
        }.getOrDefault(false)
    }

    private fun probeMsysVideoStreamOnce(ctx: Context, uriStr: String, key: String?) {
        runCatching {
            val res = ctx.contentResolver.openInputStream(Uri.parse(uriStr))?.use { ins ->
                val buf = ByteArray(32)
                val n = ins.read(buf)
                val hasFtyp = n >= 8 && String(buf, 4, 4, Charsets.ISO_8859_1) == "ftyp"
                "ok n=$n avail=${runCatching { ins.available() }.getOrDefault(-1)} ftyp=$hasFtyp"
            } ?: "null"
            XposedBridge.log("$TAG: [msgr-ar] msys-vid-probe k=$key -> $res")
        }.onFailure { t ->
            XposedBridge.log("$TAG: [msgr-ar] msys-vid-probe k=$key err=${t.javaClass.simpleName}:${t.message?.take(60)}")
        }
    }

    private fun tryAssembleExoVideoToVault(ctx: Context, mediaDir: File, uriStr: String): Pair<String, Boolean>? {
        if (!uriStr.contains(".tam-attachment/")) return null
        val pathPart = uriStr.substringAfter(".tam-attachment/").substringBefore('?')
        val parts = pathPart.split('/')
        if (parts.size < 2) return null
        val videoUuid = parts.last().takeIf { it.length == 36 && it[8] == '-' } ?: return null
        val sanitized = videoUuid.uppercase().replace(Regex("[A-Z]"), "_")
        val acRoot = File(ctx.filesDir, "bankAndEcho/media_bank/AdvancedCrypto")
        val userDirs = acRoot.listFiles { f -> f.isDirectory } ?: return null
        var exoDir: File? = null
        for (ud in userDirs) {
            val cand = File(File(ud, "persistent"), sanitized)
            if (cand.isDirectory) {
                exoDir = cand
                break
            }
        }
        val dir = exoDir ?: return null
        // Deduplicate chunks sharing the same start offset, preferring the largest non-empty file.
        val byOffset = java.util.TreeMap<Long, File>()
        for (f in dir.listFiles { c -> c.isFile && c.name.endsWith(".v3.exo") && c.length() > 0L } ?: return null) {
            val startOff = f.name.split('.').getOrNull(1)?.toLongOrNull() ?: continue
            val prev = byOffset[startOff]
            if (prev == null || f.length() > prev.length()) byOffset[startOff] = f
        }
        if (byOffset.isEmpty() || byOffset.firstKey() != 0L) return null

        val contiguous = ArrayList<File>()
        var cursor = 0L
        for ((startOff, file) in byOffset) {
            if (startOff > cursor) break
            if (startOff == cursor) {
                val len = file.length()
                if (cursor + len > MAX_SINGLE_MEDIA_BYTES) break
                contiguous.add(file)
                cursor += len
            }
        }
        if (contiguous.isEmpty() || cursor <= 0L) return null

        val baseHash = hashKey(uriStr).take(24)
        val rawName = "${baseHash}_video.mp4"
        val playName = "${baseHash}_play.mp4"
        val rawDst = File(mediaDir, rawName)
        val playDst = File(mediaDir, playName)
        val dirSig = "${dir.lastModified()}:$cursor:${contiguous.size}"
        if (rawDst.isFile && rawDst.length() >= cursor && exoDirLastSig[uriStr] == dirSig) {
            val expected = parseMp4ExpectedEnd(rawDst)
            val complete = expected != null && rawDst.length() >= expected
            if (complete) return rawName to true
            if (playDst.isFile && playDst.length() == rawDst.length()) return playName to false
            return rawName to false
        }

        if (!rawDst.isFile || rawDst.length() < cursor) {
            if (cursor < 128_000L) {
                // Still check small complete videos (< 128 KB) by assembling once
                val firstSz = contiguous[0].length()
                if (firstSz < 32L) return null
            }
            val assembled = runCatching {
                mediaDir.mkdirs()
                val tmp = File(mediaDir, "$rawName.tmp")
                val buf = ByteArray(64 * 1024)
                tmp.outputStream().use { out ->
                    for (cf in contiguous) {
                        cf.inputStream().use { ins ->
                            while (true) {
                                val n = ins.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }
                if (!tmp.renameTo(rawDst)) {
                    tmp.copyTo(rawDst, overwrite = true)
                    tmp.delete()
                }
                true
            }.getOrDefault(false)
            if (!assembled) return null
        }

        exoDirLastSig[uriStr] = dirSig
        val expectedEnd = parseMp4ExpectedEnd(rawDst)
        val isComplete = expectedEnd != null && rawDst.length() >= expectedEnd
        if (!isComplete && rawDst.length() < 128_000L) {
            return null
        }
        if (isComplete) {
            if (playDst.isFile) runCatching { playDst.delete() }
            return rawName to true
        }
        // Build a clean, seekable clamped playback copy while keeping rawDst untouched for upgrades.
        if (playDst.isFile && playDst.length() == rawDst.length()) {
            return playName to false
        }
        return if (clampPartialMp4(rawDst, playDst)) {
            XposedBridge.log(
                "$TAG: [msgr-ar] exo-video clamped bytes=${rawDst.length()} expected=$expectedEnd durMs=${parseMp4DurationMs(playDst)}"
            )
            playName to false
        } else {
            rawName to false
        }
    }

    private fun readU32Be(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)

    private fun readU64Be(b: ByteArray, off: Int): Long {
        var out = 0L
        for (i in 0 until 8) out = (out shl 8) or (b[off + i].toLong() and 0xFF)
        return out
    }

    private fun parseMp4DurationMs(file: File): Long? {
        return runCatching {
            val moov = findMp4TopBoxes(file).firstOrNull { it.type == "moov" } ?: return null
            if (moov.size < 20L || moov.endPos > file.length()) return null
            val hdr = ByteArray(16)
            val mvhdBuf = ByteArray(40)
            RandomAccessFile(file, "r").use { raf ->
                var mp = moov.dataPos
                val moovEnd = moov.endPos
                while (mp + 8L <= moovEnd) {
                    raf.seek(mp)
                    if (raf.read(hdr, 0, 8) < 8) break
                    var msz = readU32Be(hdr, 0)
                    var mhdr = 8L
                    if (msz == 1L) {
                        if (mp + 16L > moovEnd || raf.read(hdr, 8, 8) < 8) break
                        msz = readU64Be(hdr, 8)
                        mhdr = 16L
                    }
                    if (msz < mhdr || mp + msz > moovEnd) break
                    val mtyp = String(hdr, 4, 4, Charsets.ISO_8859_1)
                    if (mtyp == "mvhd") {
                        val toRead = minOf(mvhdBuf.size.toLong(), msz - mhdr).toInt()
                        if (toRead < 20) return null
                        raf.seek(mp + mhdr)
                        raf.readFully(mvhdBuf, 0, toRead)
                        val ver = mvhdBuf[0].toInt() and 0xFF
                        return if (ver == 0 && toRead >= 20) {
                            val ts = readU32Be(mvhdBuf, 12)
                            val dur = readU32Be(mvhdBuf, 16)
                            if (ts > 0L && dur > 0L) (dur * 1000L + ts / 2L) / ts else null
                        } else if (ver == 1 && toRead >= 32) {
                            val ts = readU32Be(mvhdBuf, 20)
                            val dur = readU64Be(mvhdBuf, 24)
                            if (ts > 0L && dur > 0L) (dur * 1000L + ts / 2L) / ts else null
                        } else null
                    }
                    mp += msz
                }
            }
            null
        }.getOrNull()
    }

    private fun readParcelHeadDurationMs(vid: Any, allowZero: Boolean = false): Long? {
        val p = vid as? Parcelable ?: return null
        val parcel = Parcel.obtain()
        return try {
            p.writeToParcel(parcel, 0)
            val raw = parcel.marshall()
            if (raw.size < 16) return null
            var v = 0L
            for (i in 0 until 8) {
                v = v or ((raw[8 + i].toLong() and 0xFF) shl (i * 8))
            }
            // Reject Unix timestamps (and optionally zero); accept plausible durations (.. 1 hour)
            val minVal = if (allowZero) 0L else 1L
            v.takeIf { it in minVal..3_600_000L }
        } catch (_: Throwable) {
            null
        } finally {
            parcel.recycle()
        }
    }

    private fun replaceVideoDurationRecursive(
        obj: Any?,
        oldDurMs: Long,
        newDurMs: Long,
        visited: MutableSet<Any>,
        depth: Int = 0,
        pathPrefix: List<DurFieldStep> = emptyList(),
        foundPaths: MutableList<List<DurFieldStep>>? = null,
        mutate: Boolean = true,
    ): Int {
        if (obj == null || depth > 4 || !visited.add(obj)) return 0
        var count = 0
        val pkg = obj.javaClass.name
        if (pkg.startsWith("java.") || pkg.startsWith("android.")) return 0
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                runCatching {
                    f.isAccessible = true
                    when {
                        f.type == Long::class.javaPrimitiveType -> {
                            if (f.getLong(obj) == oldDurMs) {
                                foundPaths?.add(pathPrefix + DurFieldStep(f))
                                if (mutate) f.setLong(obj, newDurMs)
                                count++
                            }
                            Unit
                        }
                        f.type == Int::class.javaPrimitiveType -> {
                            if (oldDurMs in 500L..3_600_000L && f.getInt(obj).toLong() == oldDurMs) {
                                foundPaths?.add(pathPrefix + DurFieldStep(f))
                                if (mutate) f.setInt(obj, newDurMs.toInt())
                                count++
                            }
                            Unit
                        }
                        !f.type.isPrimitive -> {
                            val v = f.get(obj)
                            when {
                                v is Long && v == oldDurMs -> {
                                    foundPaths?.add(pathPrefix + DurFieldStep(f))
                                    if (mutate) f.set(obj, java.lang.Long.valueOf(newDurMs))
                                    count++
                                }
                                v is Int && oldDurMs in 500L..3_600_000L && v.toLong() == oldDurMs -> {
                                    foundPaths?.add(pathPrefix + DurFieldStep(f))
                                    if (mutate) f.set(obj, Integer.valueOf(newDurMs.toInt()))
                                    count++
                                }
                                v is Iterable<*> -> {
                                    var idx = 0
                                    for (el in v) {
                                        if (el != null) {
                                            count += replaceVideoDurationRecursive(
                                                el,
                                                oldDurMs,
                                                newDurMs,
                                                visited,
                                                depth + 1,
                                                pathPrefix + DurFieldStep(f, idx),
                                                foundPaths,
                                                mutate,
                                            )
                                        }
                                        idx++
                                    }
                                }
                                v != null && v !is String && v !is Uri -> {
                                    count += replaceVideoDurationRecursive(
                                        v,
                                        oldDurMs,
                                        newDurMs,
                                        visited,
                                        depth + 1,
                                        pathPrefix + DurFieldStep(f),
                                        foundPaths,
                                        mutate,
                                    )
                                }
                                else -> Unit
                            }
                        }
                        else -> Unit
                    }
                }
            }
            c = c.superclass
        }
        return count
    }

    private fun bootstrapVideoDurFieldPaths(): List<List<DurFieldStep>> {
        val cached = videoDurFieldPaths
        if (cached.isNotEmpty()) return cached
        val ctx = resolveAppContext() ?: return emptyList()
        val vaultRoot = File(ctx.filesDir, VAULT_DIR)
        val cl = videoModel?.msgCls?.classLoader ?: return emptyList()
        for (fn in arrayOf(VIDEO_TEMPLATE_FILE, OPEN_VIDEO_TEMPLATE_FILE)) {
            val tf = File(vaultRoot, fn)
            if (!tf.isFile) continue
            val tmpl = runCatching { JSONObject(tf.readText(Charsets.UTF_8)) }.getOrNull()?.takeIf {
                val ver = it.optLong("ver", -1L)
                ver <= 0L || appVersionCode <= 0L || ver == appVersionCode
            } ?: continue
            val vid = unmarshalParcelableBase64(tmpl.optString("item"), VIDEO_CLS, cl) ?: continue
            val dur = readParcelHeadDurationMs(vid, allowZero = false) ?: continue
            val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
            val found = ArrayList<List<DurFieldStep>>()
            replaceVideoDurationRecursive(vid, dur, dur, visited, foundPaths = found, mutate = false)
            if (found.isNotEmpty()) {
                videoDurFieldPaths = found
                return found
            }
        }
        return emptyList()
    }

    private fun applyDurationPaths(root: Any, newDurMs: Long, paths: List<List<DurFieldStep>>): Int {
        var count = 0
        for (path in paths) {
            if (path.isEmpty()) continue
            runCatching {
                var cur: Any? = root
                for (i in 0 until path.size - 1) {
                    val step = path[i]
                    val next = step.field.apply { isAccessible = true }.get(cur ?: return@runCatching)
                    cur = if (step.listIdx >= 0) {
                        (next as? Iterable<*>)?.elementAtOrNull(step.listIdx)
                    } else {
                        next
                    }
                    if (cur == null) return@runCatching
                }
                val last = path.last()
                val f = last.field.apply { isAccessible = true }
                val target = cur ?: return@runCatching
                when {
                    f.type == Long::class.javaPrimitiveType -> {
                        val curVal = f.getLong(target)
                        if (curVal in 0L..3_600_000L && curVal != newDurMs) {
                            f.setLong(target, newDurMs)
                            count++
                        }
                        Unit
                    }
                    f.type == Int::class.javaPrimitiveType -> {
                        val curVal = f.getInt(target).toLong()
                        if (curVal in 0L..3_600_000L && curVal != newDurMs) {
                            f.setInt(target, newDurMs.toInt())
                            count++
                        }
                        Unit
                    }
                    else -> when (val v = f.get(target)) {
                        is Long -> {
                            if (v in 0L..3_600_000L && v != newDurMs) {
                                f.set(target, java.lang.Long.valueOf(newDurMs))
                                count++
                            }
                            Unit
                        }
                        is Int -> {
                            if (v.toLong() in 0L..3_600_000L && v.toLong() != newDurMs) {
                                f.set(target, Integer.valueOf(newDurMs.toInt()))
                                count++
                            }
                            Unit
                        }
                        else -> Unit
                    }
                }
            }
        }
        return count
    }

    private fun resetStaleVideoDuration(vid: Any, targetDurMs: Long): Int {
        val oldDurMs = readParcelHeadDurationMs(vid, allowZero = true) ?: return 0
        if (oldDurMs == targetDurMs) return 0
        if (oldDurMs == 0L) {
            val paths = bootstrapVideoDurFieldPaths()
            if (paths.isEmpty()) return 0
            return applyDurationPaths(vid, targetDurMs, paths)
        }
        val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        val found = if (videoDurFieldPaths.isEmpty()) ArrayList<List<DurFieldStep>>() else null
        val count = replaceVideoDurationRecursive(vid, oldDurMs, targetDurMs, visited, foundPaths = found)
        if (!found.isNullOrEmpty() && videoDurFieldPaths.isEmpty()) {
            videoDurFieldPaths = found
        }
        return count
    }

    private fun remapMediaUrisRecursive(
        obj: Any?,
        remappedPaths: Map<String, String>,
        visited: MutableSet<Any>,
        depth: Int = 0,
    ): Boolean {
        if (obj == null || remappedPaths.isEmpty() || depth > 4 || !visited.add(obj)) return false
        var remappedVideo = false
        if (obj is Iterable<*>) {
            for (el in obj) {
                if (remapMediaUrisRecursive(el, remappedPaths, visited, depth + 1)) remappedVideo = true
            }
            return remappedVideo
        }
        val pkg = obj.javaClass.name
        if (pkg.startsWith("java.") || pkg.startsWith("android.")) return false
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                runCatching {
                    f.isAccessible = true
                    when (val v = f.get(obj)) {
                        is String -> {
                            val m = remappedPaths[v]
                            if (m != null) {
                                f.set(obj, Uri.fromFile(File(m)).toString())
                                if (m.lowercase().endsWith(".mp4")) remappedVideo = true
                            }
                        }
                        is Uri -> {
                            val m = remappedPaths[v.toString()]
                            if (m != null) {
                                f.set(obj, Uri.fromFile(File(m)))
                                if (m.lowercase().endsWith(".mp4")) remappedVideo = true
                            }
                        }
                        null -> Unit
                        else -> {
                            if (remapMediaUrisRecursive(v, remappedPaths, visited, depth + 1)) remappedVideo = true
                        }
                    }
                }
            }
            c = c.superclass
        }
        return remappedVideo
    }

    private fun stripDashManifestRecursive(obj: Any?, visited: MutableSet<Any>, depth: Int = 0) {
        if (obj == null || depth > 4 || !visited.add(obj)) return
        if (obj is Iterable<*>) {
            for (el in obj) stripDashManifestRecursive(el, visited, depth + 1)
            return
        }
        val pkg = obj.javaClass.name
        if (pkg.startsWith("java.") || pkg.startsWith("android.")) return
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                runCatching {
                    f.isAccessible = true
                    when (val v = f.get(obj)) {
                        is String -> if (v.contains("<MPD")) f.set(obj, null)
                        null -> Unit
                        else -> stripDashManifestRecursive(v, visited, depth + 1)
                    }
                }
            }
            c = c.superclass
        }
    }

    private fun scanVideoUriStateRecursive(
        obj: Any?,
        visited: MutableSet<Any>,
        flags: BooleanArray,
        depth: Int = 0,
    ) {
        if (obj == null || depth > 4 || !visited.add(obj)) return
        if (obj is Iterable<*>) {
            for (el in obj) scanVideoUriStateRecursive(el, visited, flags, depth + 1)
            return
        }
        val pkg = obj.javaClass.name
        if (pkg.startsWith("java.") || pkg.startsWith("android.")) return
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                runCatching {
                    f.isAccessible = true
                    when (val v = f.get(obj)) {
                        is String -> {
                            if (v.startsWith("file://") && v.lowercase().endsWith(".mp4")) flags[0] = true
                            else if (!v.startsWith("file://") && (v.contains(".tam-attachment/") || isLikelyVideoCdnUrl(v))) flags[1] = true
                        }
                        is Uri -> {
                            val s = v.toString()
                            if (s.startsWith("file://") && s.lowercase().endsWith(".mp4")) flags[0] = true
                            else if (!s.startsWith("file://") && (s.contains(".tam-attachment/") || isLikelyVideoCdnUrl(s))) flags[1] = true
                        }
                        null -> Unit
                        else -> scanVideoUriStateRecursive(v, visited, flags, depth + 1)
                    }
                }
            }
            c = c.superclass
        }
    }

    private fun isPendingLocalVideo(msg: Any): Boolean {
        if (videoModel?.msgCls?.isInstance(msg) != true) return false
        val vid = runCatching { videoMsgField?.get(msg) }.getOrNull() ?: return false
        val visited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        val flags = BooleanArray(2) // [0]=hasLocalMp4, [1]=hasVideoSrc
        scanVideoUriStateRecursive(vid, visited, flags)
        return !flags[0] && flags[1]
    }

    private fun rebuildVideoMessage(
        tombstone: Any,
        json: JSONObject,
        remappedPaths: Map<String, String>,
        cacheKeys: List<String> = emptyList(),
    ): Any? {
        val model = videoModel ?: return null
        val bField = videoBuilderField ?: return null
        val buildM = model.buildMethod ?: return null
        val cl = model.msgCls.classLoader ?: return null
        val vid = unmarshalParcelableBase64(json.optString("item"), VIDEO_CLS, cl) ?: return null
        if (cacheKeys.isNotEmpty()) {
            for (k in remappedPaths.keys) {
                if (k.contains(".tam-attachment/") || isLikelyVideoCdnUrl(k)) {
                    videoUriToCacheKeys.getOrPut(k) { ConcurrentHashMap.newKeySet() }.addAll(cacheKeys)
                }
            }
        }
        val effectiveRemap = if (remappedPaths.keys.any { it.contains(".tam-attachment/") }) {
            val ctx = resolveAppContext()
            if (ctx != null) {
                val mediaDir = File(File(ctx.filesDir, VAULT_DIR), MEDIA_DIR)
                val updated = HashMap(remappedPaths)
                for (k in remappedPaths.keys) {
                    if (!k.contains(".tam-attachment/")) continue
                    val prevFile = File(updated[k] ?: "")
                    val prevLen = prevFile.length()
                    tryAssembleExoVideoToVault(ctx, mediaDir, k)?.let { (name, isComplete) ->
                        val f = File(mediaDir, name)
                        if (f.isFile && f.length() > 0L) {
                            updated[k] = f.absolutePath
                            if (f.length() > prevLen || (name.endsWith("_play.mp4") && !prevFile.name.endsWith("_play.mp4"))) {
                                XposedBridge.log("$TAG: [msgr-ar] exo-video refresh name=$name bytes=${f.length()} prev=$prevLen full=$isComplete")
                            }
                        }
                    }
                }
                updated
            } else remappedPaths
        } else remappedPaths
        val rwVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        val remappedLocalMp4 = remapMediaUrisRecursive(vid, effectiveRemap, rwVisited)
        if (remappedLocalMp4) {
            val mpdVisited = Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
            stripDashManifestRecursive(vid, mpdVisited)
            val localMp4Path = effectiveRemap.values.firstOrNull { it.lowercase().endsWith(".mp4") && File(it).isFile }
            val realDurMs = localMp4Path?.let { parseMp4DurationMs(File(it)) } ?: 0L
            val prevDurMs = readParcelHeadDurationMs(vid, allowZero = true) ?: -1L
            val durRw = resetStaleVideoDuration(vid, realDurMs)
            if (durRw > 0) {
                XposedBridge.log("$TAG: [msgr-ar] video-dur-fix prev=$prevDurMs durMs=$realDurMs rw=$durRw")
            }
        }
        val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
        if (!copyBaseBuilderFields(tombstone, builder)) return null
        return runCatching {
            bField.set(builder, vid)
            buildM.invoke(builder)
        }.getOrNull()
    }

    private fun rebuildAudioMessage(
        tombstone: Any,
        json: JSONObject,
        remappedPaths: Map<String, String>,
    ): Any? {
        val model = audioModel ?: return null
        val bUri = audioBuilderUriField ?: return null
        val bDur = audioBuilderDurField
        val bWave = audioBuilderWaveField
        val buildM = model.buildMethod ?: return null
        val cl = model.msgCls.classLoader ?: return null
        var uriStr = json.optString("uri")
        if (uriStr.isEmpty()) return null
        remappedPaths[uriStr]?.let { mirrored ->
            uriStr = Uri.fromFile(File(mirrored)).toString()
        } ?: extractLocalFilePath(uriStr)?.let { origPath ->
            remappedPaths[origPath]?.let { mirrored ->
                uriStr = Uri.fromFile(File(mirrored)).toString()
            }
        }
        val uri = Uri.parse(uriStr)
        val dur = json.optLong("dur", 0L)
        val wave = json.optString("wave").takeIf { it.isNotEmpty() }?.let {
            unmarshalParcelableBase64(it, WAVEFORM_CLS, cl)
        }
        val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
        if (!copyBaseBuilderFields(tombstone, builder)) return null
        return runCatching {
            bUri.set(builder, uri)
            bDur?.setLong(builder, dur)
            if (wave != null) bWave?.set(builder, wave)
            buildM.invoke(builder)
        }.getOrNull()
    }

    private fun rebuildDocMessage(tombstone: Any, json: JSONObject): Any? {
        val model = docModel ?: return null
        val bList = docBuilderListField ?: return null
        val buildM = model.buildMethod ?: return null
        val copyOf = immutableListCopyOf ?: return null
        val cl = model.msgCls.classLoader ?: return null
        val arr = json.optJSONArray("items") ?: return null
        val items = ArrayList<Any>(arr.length())
        for (i in 0 until arr.length()) {
            unmarshalParcelableBase64(arr.optString(i), DOC_CLS, cl)?.let(items::add)
        }
        if (items.isEmpty()) return null
        val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
        if (!copyBaseBuilderFields(tombstone, builder)) return null
        return runCatching {
            bList.set(builder, copyOf.invoke(null, items))
            buildM.invoke(builder)
        }.getOrNull()
    }

    private fun rebuildStickerMessage(
        tombstone: Any,
        json: JSONObject,
        sameVersion: Boolean,
    ): Any? {
        val model = stickerModel ?: return null
        val buildM = model.buildMethod ?: return null
        val cl = model.msgCls.classLoader ?: return null
        val stk = if (sameVersion) {
            json.optString("item").takeIf { it.isNotEmpty() }?.let {
                unmarshalParcelableBase64(it, STICKER_CLS, cl)
            }
        } else {
            null
        }
        val strs = json.optJSONArray("strs")
        var hasAnyStr = false
        if (strs != null) {
            for (i in 0 until strs.length()) {
                if (!strs.isNull(i) && strs.optString(i).isNotEmpty()) {
                    hasAnyStr = true
                    break
                }
            }
        }
        if (stk == null && !hasAnyStr) return null
        val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
        if (!copyBaseBuilderFields(tombstone, builder)) return null
        return runCatching {
            if (stk != null) {
                stickerBuilderField?.set(builder, stk)
            }
            if (strs != null) {
                for (i in 0 until minOf(strs.length(), stickerBuilderStrFields.size)) {
                    if (!strs.isNull(i)) {
                        stickerBuilderStrFields[i].set(builder, strs.optString(i))
                    }
                }
            }
            if (json.has("bool") && !json.isNull("bool")) {
                stickerBuilderBoolField?.set(builder, json.optBoolean("bool"))
            }
            if (json.has("superStr") && !json.isNull("superStr")) {
                stickerBuilderSuperStrField?.set(builder, json.optString("superStr"))
            }
            buildM.invoke(builder)
        }.getOrNull()
    }

    private fun rebuildStickerAssetMessage(
        tombstone: Any,
        json: JSONObject,
        remappedPaths: Map<String, String>,
    ): Any? {
        val model = stickerAssetModel ?: return null
        val bPhoto = stickerAssetBuilderPhotoField ?: return null
        val buildM = model.buildMethod ?: return null
        val cl = model.msgCls.classLoader ?: return null
        val photo = unmarshalParcelableBase64(json.optString("item"), PHOTO_CLS, cl) ?: return null
        remapMediaUrisOnObject(photo, remappedPaths)
        val builder = runCatching { model.builderNoArgCtor?.newInstance() }.getOrNull() ?: return null
        if (!copyBaseBuilderFields(tombstone, builder)) return null
        return runCatching {
            bPhoto.set(builder, photo)
            json.optString("str").takeIf { it.isNotEmpty() }?.let { s ->
                stickerAssetBuilderStrField?.set(builder, s)
            }
            buildM.invoke(builder)
        }.getOrNull()
    }

    // ------------------------------------------------------------------------------------------
    // Parcel & Local Media Helpers
    // ------------------------------------------------------------------------------------------

    private fun marshalParcelableBase64(p: Parcelable): String? {
        val parcel = Parcel.obtain()
        return try {
            p.writeToParcel(parcel, 0)
            Base64.encodeToString(parcel.marshall(), Base64.NO_WRAP)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-ar] marshalParcelableBase64 failed (${p.javaClass.simpleName}): $t")
            null
        } finally {
            parcel.recycle()
        }
    }

    private fun unmarshalParcelableBase64(b64: String, className: String, cl: ClassLoader): Any? {
        if (b64.isEmpty()) return null
        val parcel = Parcel.obtain()
        return try {
            val bytes = Base64.decode(b64, Base64.NO_WRAP)
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            val cls = Class.forName(className, false, cl)
            @Suppress("UNCHECKED_CAST")
            val creator = cls.getField("CREATOR").get(null) as Parcelable.Creator<Any>
            creator.createFromParcel(parcel)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-ar] unmarshalParcelableBase64 failed ($className): $t")
            null
        } finally {
            parcel.recycle()
        }
    }

    private fun isDownloadableUri(raw: String): Boolean =
        raw.startsWith("msys://") || raw.startsWith("content://") || raw.startsWith("https://") || raw.startsWith("http://")

    private fun collectDownloadUris(obj: Any, out: MutableSet<String>) {
        for (f in obj.javaClass.declaredFields) {
            if (Modifier.isStatic(f.modifiers)) continue
            runCatching {
                f.isAccessible = true
                when (val v = f.get(obj)) {
                    is Uri -> v.toString().takeIf(::isDownloadableUri)?.let(out::add)
                    is String -> v.takeIf(::isDownloadableUri)?.let(out::add)
                    else -> Unit
                }
            }
        }
    }

    private fun mirrorUriToVault(ctx: Context, mediaDir: File, uriStr: String, isVideo: Boolean = false): String? {
        var httpConn: HttpURLConnection? = null
        return runCatching {
            val hash = hashKey(uriStr).take(24)
            val safeTail = uriStr.substringAfterLast('/').substringBefore('?')
                .replace(Regex("[^a-zA-Z0-9._-]"), "_").takeLast(40).ifEmpty { "bin" }
            val dstName = "${hash}_$safeTail"
            val dst = File(mediaDir, dstName)
            if (dst.isFile && dst.length() > 0L) return@runCatching dstName
            val tmp = File(mediaDir, "$dstName.tmp")
            val isHttp = uriStr.startsWith("https://") || uriStr.startsWith("http://")
            var existing = if (isHttp && isVideo && tmp.isFile) tmp.length() else 0L
            if (existing > MAX_SINGLE_MEDIA_BYTES) {
                tmp.delete()
                existing = 0L
            }
            var total = existing
            var expectedTotal = -1L
            val buf = ByteArray(if (isVideo) 64 * 1024 else 16 * 1024)
            var append = false
            val input = if (isHttp) {
                val conn = (URL(uriStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = if (isVideo) 45_000 else 20_000
                    instanceFollowRedirects = true
                    if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
                }
                httpConn = conn
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_PARTIAL && existing > 0L) {
                    append = true
                    val cr = conn.getHeaderField("Content-Range") // bytes start-end/total
                    expectedTotal = cr?.substringAfter('/')?.toLongOrNull() ?: -1L
                } else if (code in 200..299) {
                    existing = 0L
                    total = 0L
                    expectedTotal = conn.contentLengthLong
                } else if (code == 416 && existing > 0L) {
                    // Range already complete
                    if (tmp.renameTo(dst)) return@runCatching dstName
                    return@runCatching null
                } else {
                    return@runCatching null
                }
                conn.inputStream
            } else {
                existing = 0L
                total = 0L
                ctx.contentResolver.openInputStream(Uri.parse(uriStr)) ?: return@runCatching null
            }
            input.use { ins ->
                java.io.FileOutputStream(tmp, append).use { outs ->
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_SINGLE_MEDIA_BYTES) {
                            tmp.delete()
                            return@runCatching null
                        }
                        outs.write(buf, 0, n)
                    }
                }
            }
            val lengthOk = expectedTotal <= 0L || total >= expectedTotal
            if (total > 0L && lengthOk && tmp.renameTo(dst)) {
                dstName
            } else {
                // Keep .tmp for Range resume on large HTTP videos; remove on non-video or complete failure
                if (!isHttp || !isVideo) tmp.delete()
                null
            }
        }.also {
            runCatching { httpConn?.disconnect() }
        }.getOrNull()
    }

    private fun collectLocalPaths(obj: Any, out: MutableSet<String>) {
        for (f in obj.javaClass.declaredFields) {
            if (Modifier.isStatic(f.modifiers)) continue
            runCatching {
                f.isAccessible = true
                when (val v = f.get(obj)) {
                    is Uri -> extractLocalFilePath(v.toString())?.let(out::add)
                    is String -> extractLocalFilePath(v)?.let(out::add)
                    else -> Unit
                }
            }
        }
    }

    private fun extractLocalFilePath(raw: String): String? {
        if (raw.isEmpty()) return null
        val path = when {
            raw.startsWith("file://") -> Uri.parse(raw).path ?: return null
            raw.startsWith("/data/") || raw.startsWith("/storage/") -> raw
            else -> return null
        }
        val f = File(path)
        return if (f.isFile && f.canRead() && f.length() in 1..MAX_SINGLE_MEDIA_BYTES) path else null
    }

    private fun mirrorLocalFile(mediaDir: File, origPath: String): String? {
        return runCatching {
            val src = File(origPath)
            val srcLen = src.length()
            if (!src.isFile || !src.canRead() || srcLen !in 1..MAX_SINGLE_MEDIA_BYTES) return null
            if (src.parentFile?.absolutePath == mediaDir.absolutePath) return src.name
            val safeName = src.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").takeLast(48)
            val dstName = "${hashKey(origPath).take(24)}_$safeName"
            val dst = File(mediaDir, dstName)
            if (!dst.exists() || dst.length() != srcLen) {
                val tmp = File(mediaDir, "$dstName.tmp-${Thread.currentThread().id}")
                try {
                    src.copyTo(tmp, overwrite = true)
                    if (!tmp.renameTo(dst)) {
                        tmp.copyTo(dst, overwrite = true)
                        tmp.delete()
                    }
                } catch (t: Throwable) {
                    tmp.delete()
                    throw t
                }
            }
            if (dst.isFile && dst.length() > 0L) dstName else null
        }.getOrNull()
    }

    private fun schedulePrune(root: File) {
        val now = System.currentTimeMillis()
        if (now - lastPruneMs.get() < PRUNE_INTERVAL_MS) return
        if (!pruneScheduled.compareAndSet(false, true)) return
        lastPruneMs.set(now)
        try {
            val recDir = File(root, RECORDS_DIR)
            val records = recDir.listFiles()?.sortedBy { it.lastModified() }.orEmpty()
            if (records.size > MAX_DISK_RECORDS) {
                for (i in 0 until (records.size - MAX_DISK_RECORDS)) {
                    records[i].delete()
                }
            }
            val mediaDir = File(root, MEDIA_DIR)
            val mediaFiles = mediaDir.listFiles()?.sortedBy { it.lastModified() }.orEmpty()
            var totalBytes = mediaFiles.sumOf { it.length() }
            var idx = 0
            while (totalBytes > MAX_TOTAL_MEDIA_BYTES && idx < mediaFiles.size) {
                val f = mediaFiles[idx++]
                totalBytes -= f.length()
                f.delete()
            }
        } finally {
            pruneScheduled.set(false)
        }
    }

    private fun hashKey(key: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(key.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------------------------------
    // Recalled Message Border Overlay (Native Litho Border + Universal Fallback Decorator)
    // ------------------------------------------------------------------------------------------

    private fun extractSa7Keys(sa7: Any?): Set<String> {
        if (sa7 == null) return emptySet()
        val out = LinkedHashSet<String>(2)
        val id = runCatching { getIdMethod?.invoke(sa7) as? String }.getOrNull()
        if (!id.isNullOrEmpty()) out.add(id)
        val offlineId = runCatching { offlineIdMethod?.invoke(sa7) as? String }.getOrNull()
        if (!offlineId.isNullOrEmpty()) out.add(offlineId)
        return out
    }

    private fun markRecalled(keys: List<String>, msg: Any?, markInstance: Boolean = true) {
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

    private fun isRecalledInstance(sa7: Any?): Boolean =
        sa7 != null && recalledMsgInstances.containsKey(WeakIdentityKey(sa7))

    private fun isRecalledMsg(sa7: Any?): Boolean {
        if (sa7 == null) return false
        if (tombstoneCls?.isInstance(sa7) == true) return false
        if (isRecalledInstance(sa7)) return true
        return extractSa7Keys(sa7).any { it in recalledKeys }
    }

    private fun shouldForceRerenderPair(sa7A: Any?, sa7B: Any?): Boolean {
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

    private fun hasPoisonMetadata(msg: Any?): Boolean {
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

    private fun isSameMessage(frame: BorderRenderFrame, sa7: Any?): Boolean {
        if (sa7 == null) return false
        if (frame.sa7 === sa7) return true
        if (frame.keys.isNotEmpty() && extractSa7Keys(sa7).any { it in frame.keys }) return true
        return false
    }

    private fun isBorderAlreadyApplied(sa7: Any?): Boolean {
        val frame = borderRenderStack.get()?.peekLast() ?: return false
        return frame.borderApplied && isSameMessage(frame, sa7)
    }

    private fun markBorderAppliedInFrame(sa7: Any?) {
        val frame = borderRenderStack.get()?.peekLast() ?: return
        if (isSameMessage(frame, sa7)) {
            frame.borderApplied = true
        }
    }

    private fun isBorderEnabled(): Boolean =
        HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL) && HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_BORDER)

    private fun isDarkTheme(ctx: Context?): Boolean {
        val uiMode = (ctx ?: resolveAppContext())?.resources?.configuration?.uiMode ?: 0
        return (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun isHotlikeSticker(sa7: Any?): Boolean {
        if (sa7 == null || stickerModel?.msgCls?.isInstance(sa7) != true) return false
        for (f in stickerMsgStrFields) {
            val s = runCatching { f.get(sa7) as? String }.getOrNull()
            if (s != null && s in HOTLIKE_STICKER_IDS) return true
        }
        return false
    }

    private fun isEmojiMessage(sa7: Any?, rendererName: String? = null): Boolean {
        if (rendererName == "EMOJI_MESSAGE" || rendererName == "LOCAL_HOTLIKE_MESSAGE") return true
        if (isEmojiOnlyText(sa7)) return true
        if (isHotlikeSticker(sa7)) return true
        return false
    }

    private fun isCurrentFrameEmoji(sa7: Any?): Boolean {
        val frame = borderRenderStack.get()?.peekLast()
        if (frame != null && isSameMessage(frame, sa7) && frame.isEmoji) return true
        return isEmojiMessage(sa7, null)
    }

    private fun getRendererTypeName(renderer: Any?): String? {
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

    private fun recalledBorderColor(ctx: Context?): Int =
        if (isDarkTheme(ctx)) RECALLED_BORDER_COLOR_DARK else RECALLED_BORDER_COLOR_LIGHT

    private fun recalledBorderConfig(ctx: Context?): Any? =
        if (isDarkTheme(ctx)) borderConfigDark else borderConfigLight

    private fun recalledEmojiBorderColor(ctx: Context?): Int =
        if (isDarkTheme(ctx)) RECALLED_EMOJI_BORDER_COLOR_DARK else RECALLED_EMOJI_BORDER_COLOR_LIGHT

    private fun recalledEmojiBorderConfig(ctx: Context?): Any? =
        if (isDarkTheme(ctx)) borderConfigEmojiDark else borderConfigEmojiLight

    private fun extractContextFromLitho(lithoCtx: Any?): Context? {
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

    private fun resolvePoisonMetadataKeys(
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
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-ar] resolvePoisonMetadataKeys failed: $t")
        }
    }

    private fun resolveDeletedFlagGetters(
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
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-ar] resolveDeletedFlagGetters failed: $t")
        }
    }

    private fun findRepliedToDecoratorMethod(bridge: org.luckypray.dexkit.DexKitBridge): MethodData? {
        return bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create()
                    .paramCount(6)
                    .usingStrings("CornersOutlineMessageRepliedToDecorator")
            )
        ).firstOrNull()
    }

    private fun findOrchestratorMethod(bridge: org.luckypray.dexkit.DexKitBridge): MethodData? {
        return bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create()
                    .paramCount(6)
                    .usingStrings("RenderMessageOrchestrator.renderMessage", "No renderer found!")
            )
        ).firstOrNull { md -> Modifier.isStatic(md.modifiers) }
    }

    private fun installBorderHooks(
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
                        XposedBridge.hookMethod(m, borderProviderHook)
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

                    XposedBridge.hookMethod(orchestratorMethod, orchestratorHook)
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
                    if (keyMethod != null && oneArgCtor != null && fNdIface.isInterface) {
                        roundedCornersKey = runCatching {
                            val dummy = Proxy.newProxyInstance(cl, arrayOf(fNdIface)) { _, _, _ -> null }
                            val inst = oneArgCtor.newInstance(dummy)
                            keyMethod.invoke(inst)
                        }.getOrNull()
                    }
                }
                XposedBridge.hookMethod(roundedDecoMethod, roundedCornersHook)
                XposedBridge.log(
                    "$TAG: [msgr-ar] hooked RoundedCornersDecorator -> ${roundedDecoCls.name}.${roundedDecoMethod.name} (key=${roundedCornersKey != null})"
                )
            } else {
                XposedBridge.log("$TAG: [msgr-ar] RoundedCornersDecorator not found")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-ar] RoundedCornersDecorator resolve failed: $t")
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
                            XposedBridge.hookMethod(m, decoRegistryHook)
                            regHooked++
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG: [msgr-ar] failed to hook deco registry ${m.declaringClass.name}.${m.name}: $t")
                        }
                    }
                    XposedBridge.log("$TAG: [msgr-ar] hooked decorator registry on $regHooked/${decoRegMethods.size} impl(s)")
                }
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: [msgr-ar] decorator registry resolve failed: $t")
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
                XposedBridge.hookMethod(sectionEventMethod, sectionDiffHook)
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
                    XposedBridge.hookMethod(equivMethod, equivPropsHook)
                    XposedBridge.log(
                        "$TAG: [msgr-ar] hooked isEquivalentProps -> ${equivMethod.declaringClass.name}.${equivMethod.name} (target=${rowCompCls.name})"
                    )
                } else {
                    XposedBridge.log("$TAG: [msgr-ar] isEquivalentProps not hooked (method=${equivMethod != null}, field=${messageRowVcIField != null})")
                }
            } else {
                XposedBridge.log("$TAG: [msgr-ar] section diff / row component methods not found")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-ar] section diff resolve failed: $t")
        }

        // 5b) Hook baseMsg.equals(Object) and DataDiffSection DiffUtil.Callback.areContentsTheSame(int, int)
        // so live recalls of equals()-identical or same-ref items (voice, files, etc.) re-render immediately.
        baseMsgCls?.let { bCls ->
            runCatching {
                val eqMethod = bCls.getDeclaredMethod("equals", Any::class.java)
                XposedBridge.hookMethod(eqMethod, baseMsgEqualsHook)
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
                XposedBridge.hookMethod(m, diffCallbackContentsHook)
                XposedBridge.log("$TAG: [msgr-ar] hooked diff callback -> ${m.declaringClass.name}.${m.name}")
            } ?: run {
                XposedBridge.log("$TAG: [msgr-ar] diff callback method not found")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-ar] diff callback resolve failed: $t")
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
                    XposedBridge.hookMethod(setColorInt, borderDrawableSetColorIntHook)
                }
                runCatching {
                    val setColorFilter = slqCls.getDeclaredMethod("setColorFilter", ColorFilter::class.java)
                    XposedBridge.hookMethod(setColorFilter, borderDrawableSetColorFilterHook)
                }
                XposedBridge.hookMethod(drawMethod, borderDrawableDrawHook)
                XposedBridge.log("$TAG: [msgr-ar] hooked emoji border drawable -> ${slqCls.name}.${drawMethod.name}")
            } ?: run {
                XposedBridge.log("$TAG: [msgr-ar] emoji border drawable not found")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: [msgr-ar] emoji border drawable resolve failed: $t")
        }
    }

    private fun extractRadiiFromRoundedResult(outComp: Any): FloatArray? {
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

    private fun computeBubbleRadii(vcI: Any?, sa7: Any?, ctx: Context?): FloatArray {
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

    private fun applyFallbackBorder(args: Array<*>): Any? {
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

    private val borderProviderHook = object : XC_MethodHook() {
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

    private val roundedCornersHook = object : XC_MethodHook() {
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

    private val orchestratorHook = object : XC_MethodHook() {
        override fun beforeHookedMethod(param: MethodHookParam) {
            val stack = borderRenderStack.get() ?: return
            if (!isBorderEnabled()) {
                stack.addLast(BorderRenderFrame(sa7 = null, keys = emptySet(), recalled = false))
                return
            }
            val sa7 = runCatching { rowGetMessageMethod?.invoke(param.args.getOrNull(2)) }.getOrNull()
            stack.addLast(
                BorderRenderFrame(
                    sa7 = sa7,
                    keys = extractSa7Keys(sa7),
                    recalled = isRecalledMsg(sa7),
                    isEmoji = isEmojiMessage(sa7, null),
                )
            )
        }

        override fun afterHookedMethod(param: MethodHookParam) {
            borderRenderStack.get()?.pollLast()
        }
    }

    private val decoRegistryHook = object : XC_MethodHook() {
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

    private val sectionDiffHook = object : XC_MethodHook() {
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

    private val equivPropsHook = object : XC_MethodHook() {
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

    private val baseMsgEqualsHook = object : XC_MethodHook() {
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

    private val diffCallbackContentsHook = object : XC_MethodHook() {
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

    private val borderDrawableSetColorIntHook = object : XC_MethodHook() {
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

    private val borderDrawableSetColorFilterHook = object : XC_MethodHook() {
        override fun beforeHookedMethod(param: MethodHookParam) {
            val self = param.thisObject ?: return
            if (param.args.getOrNull(0) == null) {
                slqEmojiColorMap.remove(self)
            }
        }
    }

    private val borderDrawableDrawHook = object : XC_MethodHook() {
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
}
