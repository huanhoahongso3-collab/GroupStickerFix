package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicBoolean

internal class BorderRenderFrame(
    val sa7: Any?,
    val keys: Set<String>,
    val recalled: Boolean,
    var isEmoji: Boolean = false,
    var borderApplied: Boolean = false,
    var editRestoreRow: Any? = null,
    var editRestoreField: Field? = null,
    var editRestoreOrigMsg: Any? = null,
)

internal class EmojiBorderDrawer {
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

internal class WeakIdentityKey(obj: Any, queue: ReferenceQueue<Any>? = null) : WeakReference<Any>(obj, queue) {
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

internal data class DurFieldStep(val field: Field, val listIdx: Int = -1)

internal class ModelInfo(
    val typeName: String,
    val msgCls: Class<*>,
    val builderCls: Class<*>,
    val builderNoArgCtor: Constructor<*>?,
    val buildMethod: Method?,
)

/**
 * Messenger: keep recalled / unsent messages visible across all message and file types
 * (text, single/multi-photo, video, voice/audio with waveform, files/documents, stickers, GIFs,
 * and XMA/links) in both Open Chats and E2EE Armadillo chats.
 *
 * Uses pure DexKit structural & string fingerprints (zero hardcoded obfuscated class/method names).
 */
object MessengerAntiRecall {
    internal const val TAG = Resolver.TAG
    internal const val MSG_NOTIF_MGR = "com.facebook.messaging.notify.client.MessagesNotificationManager"
    internal const val MSG_MODEL = "com.facebook.messaging.model.messages.Message"
    internal const val SECRET_STRING = "com.facebook.secure.secrettypes.SecretString"
    internal const val CAPABILITIES = "com.facebook.xapp.messaging.capability.vector.Capabilities"
    internal const val FB_USER_SESSION = "com.facebook.auth.usersession.FbUserSession"
    internal const val THREAD_KEY = "com.facebook.messaging.model.threadkey.ThreadKey"
    internal const val DOC_CLS = "com.facebook.xapp.messaging.threadview.model.doc.Doc"
    internal const val PHOTO_CLS = "com.facebook.xapp.messaging.threadview.model.photo.Photo"
    internal const val VIDEO_CLS = "com.facebook.xapp.messaging.threadview.model.video.VideoAttachment"
    internal const val WAVEFORM_CLS = "com.facebook.xapp.messaging.threadview.model.audio.WaveformData"
    internal const val STICKER_CLS = "com.facebook.stickers.model.Sticker"
    internal const val IMMUTABLE_LIST = "com.google.common.collect.ImmutableList"

    internal const val VAULT_DIR = "gsf_recalled_vault"
    internal const val RECORDS_DIR = "records"
    internal const val MEDIA_DIR = "media"
    internal const val MAX_LIVE_CACHE = 4_000
    internal const val MAX_DISK_RECORDS = 15_000
    internal const val MAX_SINGLE_MEDIA_BYTES = 50L * 1024L * 1024L
    internal const val MAX_TOTAL_MEDIA_BYTES = 150L * 1024L * 1024L

    internal const val TYPE_TEXT = "TEXT"
    internal const val TYPE_PHOTO = "PHOTO"
    internal const val TYPE_VIDEO = "VIDEO"
    internal const val TYPE_AUDIO = "AUDIO"
    internal const val TYPE_DOC = "DOC"
    internal const val TYPE_STICKER = "STICKER"
    internal const val TYPE_STICKER_ASSET = "STICKER_ASSET"
    internal const val TYPE_XMA = "XMA"
    internal const val TYPE_OTHER = "OTHER"

    internal val RICHER_RECORD_TYPES = setOf(
        TYPE_PHOTO,
        TYPE_VIDEO,
        TYPE_AUDIO,
        TYPE_DOC,
        TYPE_STICKER,
        TYPE_STICKER_ASSET,
        TYPE_XMA,
    )

    internal val MEDIA_RECORD_TYPES = setOf(
        TYPE_PHOTO,
        TYPE_VIDEO,
        TYPE_AUDIO,
        TYPE_DOC,
        TYPE_STICKER_ASSET,
    )

    internal const val RECALLED_BORDER_WIDTH_DP = 2
    internal const val RECALLED_BORDER_RADIUS_DP = 18f
    internal const val RECALLED_MULTI_PHOTO_RADIUS_DP = 12f
    internal const val RECALLED_LIKE_RECT_RADIUS_DP = 6f
    internal const val RECALLED_BORDER_COLOR_LIGHT = 0xFFE53935.toInt()
    internal const val RECALLED_BORDER_COLOR_DARK = 0xFFFF5252.toInt()
    internal const val RECALLED_EMOJI_BORDER_COLOR_LIGHT = 0xFFFF6D00.toInt()
    internal const val RECALLED_EMOJI_BORDER_COLOR_DARK = 0xFFFF9E40.toInt()
    internal const val RECALLED_EMOJI_FALLBACK_RADIUS_DP = 16f
    internal val HOTLIKE_STICKER_IDS = setOf("369239263222822", "369239343222814", "369239383222810")

    internal val inHook = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }
    internal val borderRenderStack = object : ThreadLocal<ArrayDeque<BorderRenderFrame>>() {
        override fun initialValue(): ArrayDeque<BorderRenderFrame> = ArrayDeque()
    }

    internal val ioExecutor = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "gsf-ar-local-io").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }
    internal val httpMediaExecutor = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "gsf-ar-http-io").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }
    internal val recordIoExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gsf-ar-rec-io").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }
    internal val vaultKeyTypes = ConcurrentHashMap<String, String>()
    internal val activeTamRetries = ConcurrentHashMap.newKeySet<String>()
    internal val pumpExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "gsf-anti-recall-pump").apply { isDaemon = true }
    }
    internal val contextHookInstalled = AtomicBoolean(false)
    internal val pruneScheduled = AtomicBoolean(false)
    internal const val PRUNE_INTERVAL_MS = 10L * 60L * 1000L
    internal val lastPruneMs = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
    @Volatile internal var lastTamPrefScanMs = 0L

    internal val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    internal val inPumpCtor = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }
    internal val threadTitleCache = ConcurrentHashMap<Long, String>()
    @Volatile internal var lastNotifChatName: String? = null
    internal val lastRecallAlertMs = ConcurrentHashMap<Long, Long>()
    @Volatile internal var lastAnyRecallAlertMs = 0L
    @Volatile internal var pumpWakeLock: android.os.PowerManager.WakeLock? = null
    internal const val RECALL_ALERT_CHANNEL_ID = "gsf_recalled_alerts"
    internal const val RECALL_ALERT_TAG = "gsf_recalled_alert"
    internal const val COLDSTART_TIP_TAG = "gsf_ar_coldstart"
    internal val coldStartTipShown = AtomicBoolean(false)

    // Headless MailboxThreadDataSource pump state (archives messages even while chat is closed)
    internal const val PUMP_DEBOUNCE_MS = 3_000L
    internal const val PUMP_TTL_SECONDS = 15L
    internal const val PUMP_BOOT_DELAY_MS = 1_500L
    internal const val MAX_CONCURRENT_PUMPS = 4
    internal val moduleLoadElapsedMs = android.os.SystemClock.elapsedRealtime()
    internal val xmaDumpedOnce = AtomicBoolean(false)
    internal val HTTP_URL_REGEX = Regex("""https?://[^\s<>"'\\]+""")

    @Volatile internal var threadSourceCtor: Constructor<*>? = null
    @Volatile internal var threadSourceAddObserver: Method? = null
    @Volatile internal var threadSourceRemoveObserver: Method? = null
    @Volatile internal var threadSourceRequestFetch: Method? = null
    @Volatile internal var threadSourceObserverIface: Class<*>? = null
    @Volatile internal var threadSourceTemplateArgs: Array<Any?>? = null
    @Volatile internal var lastAdapterMethod: Method? = null
    @Volatile internal var lastAdapterArgs: Array<Any?>? = null
    @Volatile internal var threadSourceTemplateE2ee: Array<Any?>? = null
    @Volatile internal var threadSourceTemplateOpen: Array<Any?>? = null
    @Volatile internal var lastFbUserSession: Any? = null
    internal val lastThreadKeyById = ConcurrentHashMap<Long, Any>()
    internal const val PUMP_TEMPLATE_FILE = "pump_template.json"
    internal const val PHOTO_TEMPLATE_FILE = "photo_template.json"
    internal const val OPEN_PHOTO_TEMPLATE_FILE = "open_photo_template.json"
    internal const val VIDEO_TEMPLATE_FILE = "video_template.json"
    internal const val OPEN_VIDEO_TEMPLATE_FILE = "open_video_template.json"
    internal const val DOC_TEMPLATE_FILE = "doc_template.json"
    internal const val OPEN_DOC_TEMPLATE_FILE = "open_doc_template.json"
    internal const val STICKER_ASSET_TEMPLATE_FILE = "sticker_asset_template.json"
    internal const val OPEN_STICKER_ASSET_TEMPLATE_FILE = "open_sticker_asset_template.json"
    internal const val GIF_TEMPLATE_FILE = "gif_template.json"
    internal const val OPEN_GIF_TEMPLATE_FILE = "open_gif_template.json"
    internal const val ATTACH_TYPE_META_FILE = "attach_type_meta.json"
    internal const val CHILD_RESULT_SET_UTILS = "com.facebook.messenger.orca.ChildResultSetUtils"
    internal const val CQL_RESULT_SET_IMPL = "com.facebook.msys.mci.CQLResultSetImpl"
    internal const val JQL_RESULT_SET_CLS = "com.facebook.msys.mci.JQLResultSet"
    internal const val COLD_ATTACH_METHOD_NAME = "getOrcaTempMessageAttachmentListFromOrcaTempMessageListNative"
    internal const val TEMPLATE_RENEW_INTERVAL_MS = 6L * 60L * 60L * 1000L
    internal const val PUMP_TEMPLATE_RENEW_INTERVAL_MS = 30L * 60L * 1000L
    internal val templateLastRenewMs = ConcurrentHashMap<String, Long>()
    internal val pumpTemplateLastRenewMs = ConcurrentHashMap<String, Long>()
    @Volatile internal var attachTypeMetaLoaded = false
    @Volatile internal var learnedAttachTypeCol = -1
    @Volatile internal var learnedStickerAssetTypeVal = -1
    @Volatile internal var learnedPhotoTypeVal = -1
    @Volatile internal var learnedGifTypeVal = -1
    internal val photoIntColVals = ConcurrentHashMap<Int, MutableSet<Int>>()
    internal val stickerAssetIntColVals = ConcurrentHashMap<Int, MutableSet<Int>>()
    internal val attachTypeMetaLock = Any()
    @Volatile internal var coldAttachWrapperMethod: Method? = null
    @Volatile internal var coldAttachMethod: Method? = null
    @Volatile internal var cqlGetCountMethod: Method? = null
    @Volatile internal var cqlGetStringMethod: Method? = null
    internal val pumpBgExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gsf-ar-pump-bg").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }
    internal const val E2EE_THREAD_ID_CUTOFF = 1_000_000_000_000L
    internal val perThreadTemplates: MutableMap<Long, Array<Any?>> = Collections.synchronizedMap(
        object : LinkedHashMap<Long, Array<Any?>>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Array<Any?>>?): Boolean =
                size > 64
        }
    )
    internal val activePumps = ConcurrentHashMap<Long, Pair<Any, Any>>()
    internal val lastPumpMs = ConcurrentHashMap<Long, Long>()
    internal val recentThreadIds: MutableMap<Long, Long> = Collections.synchronizedMap(
        object : LinkedHashMap<Long, Long>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>?): Boolean =
                size > 64
        }
    )
    internal val recalledKeys = ConcurrentHashMap.newKeySet<String>()
    internal val editHistoryByKey = ConcurrentHashMap<String, List<String>>()
    internal val editHistoryLoadedKeys = ConcurrentHashMap.newKeySet<String>()
    @Volatile internal var cachedSessionObj: Any? = null
    @Volatile internal var selfUserIds: Set<Long> = emptySet()
    internal val rowItemMsgFieldCache = ConcurrentHashMap<Class<*>, Field>()
    internal val recalledMsgQueue = ReferenceQueue<Any>()
    internal val recalledMsgInstances = ConcurrentHashMap<WeakIdentityKey, Boolean>()
    internal val inBaseMsgEqualsHook = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }
    internal val diffEventFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()
    internal val diffCallbackListFieldsCache = ConcurrentHashMap<Class<*>, List<Field>>()
    internal val spannableClassCache = ConcurrentHashMap<Class<*>, Boolean>()
    internal val slqEmojiColorMap: MutableMap<Any, Int> =
        Collections.synchronizedMap(WeakHashMap())
    internal val emojiDrawer = object : ThreadLocal<EmojiBorderDrawer>() {
        override fun initialValue(): EmojiBorderDrawer = EmojiBorderDrawer()
    }
    internal val notifTextFallback = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > 1_000
        }
    )
    internal val liveCache: MutableMap<String, Any> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Any>(512, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any>?): Boolean =
                size > MAX_LIVE_CACHE
        }
    )

    @Volatile internal var videoDurFieldPaths: List<List<DurFieldStep>> = emptyList()
    internal val videoUriToCacheKeys = ConcurrentHashMap<String, MutableSet<String>>()
    internal val photoUriToCacheKeys = ConcurrentHashMap<String, MutableSet<String>>()
    internal val mirroredUriPathCache = ConcurrentHashMap<String, String>()
    internal val photoWaitWindowStartMs = object : ThreadLocal<Long>() { override fun initialValue() = 0L }
    internal val photoWaitWindowSpentMs = object : ThreadLocal<Long>() { override fun initialValue() = 0L }
    internal val photoDumpedRecalled = AtomicBoolean(false)
    internal val photoDumpedLive = AtomicBoolean(false)
    internal val docDumpedOnce = AtomicBoolean(false)
    internal val docUriToCacheKeys = ConcurrentHashMap<String, MutableSet<String>>()
    internal val pendingE2eeDocUris = ConcurrentHashMap<String, Pair<String, String?>>()
    internal val exoDirLastSig = ConcurrentHashMap<String, String>()
    internal val exoAssemblyLocks = ConcurrentHashMap<String, Any>()
    internal val activeExoRefreshKeys = ConcurrentHashMap.newKeySet<String>()
    internal val e2eeDlExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gsf-e2ee-dl").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    internal val inE2eeFullDl = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }
    internal val e2eeOpenLoggedOnce = AtomicBoolean(false)
    internal val e2eeFullDlInFlight = ConcurrentHashMap.newKeySet<String>()
    internal val e2eeFullDlDone = ConcurrentHashMap.newKeySet<String>()
    internal val e2eeFullDlFailed = ConcurrentHashMap.newKeySet<String>()
    internal val e2eeSampleUriByUuid = ConcurrentHashMap<String, Uri>()
    internal val e2eeCanonicalMsysUriByUuid = ConcurrentHashMap<String, String>()
    internal val e2eeUriToCacheKeys = ConcurrentHashMap<String, MutableSet<String>>()
    @Volatile internal var e2eeDsCtor: Constructor<*>? = null
    @Volatile internal var e2eeDsOpenMethod: Method? = null
    @Volatile internal var e2eeDsReadMethod: Method? = null
    @Volatile internal var e2eeDsCloseMethod: Method? = null
    @Volatile internal var e2eeDsTemplateArgs: Array<Any?>? = null
    @Volatile internal var e2eeDataSpecUriField: Field? = null
    @Volatile internal var e2eeDataSpecKeyPosLenCtor: Constructor<*>? = null
    @Volatile internal var e2eeDataSpecUriCtor: Constructor<*>? = null
    internal val photoUpgradeLastCheckMs = ConcurrentHashMap<String, Long>()
    internal val photoPromotedMinScore = ConcurrentHashMap<String, Int>()

    @Volatile
    internal var appContextRef: Context? = null

    @Volatile
    internal var appVersionCode: Long = 0L

    // Resolved MessageList row getters
    @Volatile internal var textMethod: Method? = null
    @Volatile internal var hasAttachmentsMethod: Method? = null
    @Volatile internal var stickerIdMethod: Method? = null
    @Volatile internal var senderIdMethod: Method? = null
    @Volatile internal var contentTypeMethod: Method? = null
    @Volatile internal var contentSubtypeMethod: Method? = null
    @Volatile internal var id1Method: Method? = null
    @Volatile internal var id2Method: Method? = null
    @Volatile internal var timestampMethod: Method? = null
    @Volatile internal var isUnsentIfaceMethod: Method? = null
    @Volatile internal var deletedBool1Method: Method? = null
    @Volatile internal var deletedBool2Method: Method? = null

    // Resolved ThreadView message model metadata
    @Volatile internal var tombstoneCls: Class<*>? = null
    @Volatile internal var textModel: ModelInfo? = null
    @Volatile internal var photoModel: ModelInfo? = null
    @Volatile internal var videoModel: ModelInfo? = null
    @Volatile internal var audioModel: ModelInfo? = null
    @Volatile internal var docModel: ModelInfo? = null
    @Volatile internal var stickerModel: ModelInfo? = null
    @Volatile internal var stickerAssetModel: ModelInfo? = null
    @Volatile internal var xmaModel: ModelInfo? = null

    @Volatile internal var baseMsgCls: Class<*>? = null
    @Volatile internal var baseBuilderCls: Class<*>? = null
    @Volatile internal var toBuilderMethod: Method? = null
    @Volatile internal var baseBuilderBuildMethod: Method? = null
    @Volatile internal var getIdMethod: Method? = null
    @Volatile internal var offlineIdMethod: Method? = null
    @Volatile internal var baseBuilderFields: List<Field> = emptyList()
    @Volatile internal var baseBuilderMapFields: List<Field> = emptyList()
    @Volatile internal var baseMsgMapField: Field? = null
    @Volatile internal var unsentMetaKey: Any? = null
    @Volatile internal var deletedMetaKey: Any? = null
    @Volatile internal var viewOnceMetaKey: Any? = null
    @Volatile internal var viewOnceMetaExtractorMethod: Method? = null
    @Volatile internal var immutableListCopyOf: Method? = null

    // Payload fields discovered structurally by type (no hardcoded field names)
    @Volatile internal var textMsgCharField: Field? = null
    @Volatile internal var textBuilderCharField: Field? = null
    @Volatile internal var photoMsgListField: Field? = null
    @Volatile internal var photoBuilderListField: Field? = null
    @Volatile internal var videoMsgField: Field? = null
    @Volatile internal var videoBuilderField: Field? = null
    @Volatile internal var audioMsgUriField: Field? = null
    @Volatile internal var audioMsgDurField: Field? = null
    @Volatile internal var audioMsgWaveField: Field? = null
    @Volatile internal var audioBuilderUriField: Field? = null
    @Volatile internal var audioBuilderDurField: Field? = null
    @Volatile internal var audioBuilderWaveField: Field? = null
    @Volatile internal var docMsgListField: Field? = null
    @Volatile internal var docBuilderListField: Field? = null
    @Volatile internal var stickerMsgField: Field? = null
    @Volatile internal var stickerBuilderField: Field? = null
    @Volatile internal var stickerMsgStrFields: List<Field> = emptyList()
    @Volatile internal var stickerBuilderStrFields: List<Field> = emptyList()
    @Volatile internal var stickerMsgBoolField: Field? = null
    @Volatile internal var stickerBuilderBoolField: Field? = null
    @Volatile internal var stickerMsgSuperStrField: Field? = null
    @Volatile internal var stickerBuilderSuperStrField: Field? = null
    @Volatile internal var textMsgIntField: Field? = null
    @Volatile internal var textBuilderIntField: Field? = null
    @Volatile internal var textMsgBoolField: Field? = null
    @Volatile internal var textBuilderBoolField: Field? = null
    @Volatile internal var stickerAssetMsgPhotoField: Field? = null
    @Volatile internal var stickerAssetBuilderPhotoField: Field? = null
    @Volatile internal var stickerAssetMsgStrField: Field? = null
    @Volatile internal var stickerAssetBuilderStrField: Field? = null
    internal val loggedAttachSigs = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    // Notification Model getters
    @Volatile internal var notifMsgTextGetter: Method? = null
    @Volatile internal var notifMsgSnippetGetter: Method? = null

    // Resolved Litho recalled-border handles (pure DexKit, zero hardcoded obfuscated names)
    @Volatile internal var borderConfigCtor: Constructor<*>? = null
    @Volatile internal var borderConfigLight: Any? = null
    @Volatile internal var borderConfigDark: Any? = null
    @Volatile internal var borderConfigEmojiLight: Any? = null
    @Volatile internal var borderConfigEmojiDark: Any? = null
    @Volatile internal var borderComponentCtor: Constructor<*>? = null
    @Volatile internal var rendererGetTypeMethod: Method? = null
    @Volatile internal var borderDrawableCls: Class<*>? = null
    @Volatile internal var borderDrawablePaintField: Field? = null
    @Volatile internal var rowGetMessageMethod: Method? = null
    @Volatile internal var rowGetStateMethod: Method? = null
    @Volatile internal var stateGetCornerMaskMethod: Method? = null
    @Volatile internal var sa7IsSenderMethod: Method? = null
    @Volatile internal var rowItemIfaceCls: Class<*>? = null
    @Volatile internal var decoratorAm7Name: String? = null
    @Volatile internal var decoratorBwRMethod: Method? = null
    @Volatile internal var cornersOutlineKey: Any? = null
    @Volatile internal var roundedCornersKey: Any? = null
    @Volatile internal var roundedCornersCompCls: Class<*>? = null
    @Volatile internal var roundedCornersRadiiField: Field? = null
    @Volatile internal var containerChildrenField: Field? = null
    @Volatile internal var cornerRadiusProviderField: Field? = null
    @Volatile internal var cornerRadiusProviderRef: Any? = null
    @Volatile internal var cornerRadiusByyMethod: Method? = null
    @Volatile internal var messageRowCompCls: Class<*>? = null
    @Volatile internal var messageRowVcIField: Field? = null
    @Volatile internal var fallbackBorderDecorator: Any? = null
    @Volatile internal var lithoCtxContextField: Field? = null


    // ------------------------------------------------------------------------------------------
    // Disk Vault: Snapshot, Local File Mirroring & Reconstruction
    // ------------------------------------------------------------------------------------------

    @Volatile internal var cachedTamPrefName: String? = null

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
        resolveViewOnceMetadataKey(lp, modulePath)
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

        // 5c) Resolve and hook E2EEStreamingDataSourceInternal for proactive full video download
        installE2eeVideoDlHooks(lp, modulePath, cl)

        // 6) Resolve and hook native Litho border overlay around recalled messages & media
        installBorderHooks(lp, modulePath, cl)

        // 7) Safety-net: never let [Original] / [Chưa chỉnh sửa] suffix leak into an EditText composer
        runCatching {
            XposedHelpers.findAndHookMethod(
                android.widget.TextView::class.java,
                "setText",
                CharSequence::class.java,
                android.widget.TextView.BufferType::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (param.thisObject !is android.widget.EditText) return
                        if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_EDITS)) return
                        val s = (param.args.getOrNull(0) as? CharSequence)?.toString() ?: return
                        if (s.contains("\n\n[Original]\n") || s.contains("\n\n[Chưa chỉnh sửa]\n")) {
                            param.args[0] = stripEditHistoryFormat(s)
                        }
                    }
                },
            )
        }
    }

    internal fun updateSelfUserIdsFromSession(session: Any?) {
        if (session == null || session === cachedSessionObj) return
        val ids = HashSet<Long>()
        var cls: Class<*>? = session.javaClass
        while (cls != null && cls != Any::class.java) {
            for (f in cls.declaredFields) {
                if (Modifier.isStatic(f.modifiers) || f.type != String::class.java) continue
                val s = runCatching {
                    f.isAccessible = true
                    f.get(session) as? String
                }.getOrNull()?.trim() ?: continue
                if (s.length in 5..20 && s.all { it.isDigit() }) {
                    s.toLongOrNull()?.takeIf { it > 0L }?.let(ids::add)
                }
            }
            cls = cls.superclass
        }
        cachedSessionObj = session
        if (ids.isNotEmpty()) {
            selfUserIds = ids
        }
    }

    internal fun shouldSkipOwn(senderId: Long): Boolean =
        HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_SKIP_OWN) && senderId > 0L && senderId in selfUserIds

    internal fun ensureAppContextHook() {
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
                                    val tip = Strings.antiRecallColdStartToast(vi)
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
                                                    Strings.recallAlertChannelName(vi),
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
                                        val body = Strings.antiRecallColdStartBody(vi)
                                        b.setSmallIcon(ctx.applicationInfo.icon)
                                            .setContentTitle(Strings.antiRecallTitle(vi))
                                            .setContentText(body)
                                            .setStyle(android.app.Notification.BigTextStyle().bigText(body))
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

    internal fun resolveAppContext(): Context? {
        appContextRef?.let { return it }
        val app = runCatching {
            val atCls = Class.forName("android.app.ActivityThread")
            val m = atCls.getDeclaredMethod("currentApplication")
            m.invoke(null) as? Application
        }.getOrNull() ?: return null
        setAppContext(app)
        return appContextRef
    }

    internal fun setAppContext(ctx: Context) {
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
    // Runtime Hooks: isUnsent + MailboxMessagesAdapter
    // ------------------------------------------------------------------------------------------

    internal val isUnsentHook = object : XC_MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            if (!HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL)) return
            if (param.result != true) return
            if (inHook.get() == true) return
            val row = param.args.getOrNull(0) as? Int ?: return
            val msgList = param.thisObject ?: return
            inHook.set(true)
            try {
                if (HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_SKIP_OWN)) {
                    val senderId = runCatching { senderIdMethod?.invoke(msgList, row) as? Long }.getOrNull() ?: 0L
                    if (shouldSkipOwn(senderId)) return
                }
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

    internal val adapterHook = object : XC_MethodHook() {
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
                if (selfUserIds.isEmpty()) {
                    lastFbUserSession?.let(::updateSelfUserIdsFromSession)
                    if (selfUserIds.isEmpty()) {
                        param.args?.firstOrNull { it != null && it.javaClass.name.contains("FbUserSession") }
                            ?.let(::updateSelfUserIdsFromSession)
                    }
                }
                if (shouldSkipOwn(senderId)) return
                val rawDeleted1 = senderId != 0L &&
                    runCatching { deletedBool1Method?.invoke(msgList, row) as? Boolean }.getOrNull() == true
                val rawDeleted2 = senderId != 0L &&
                    runCatching { deletedBool2Method?.invoke(msgList, row) as? Boolean }.getOrNull() == true
                val keyHit = keys.any { it in recalledKeys }
                val hasRealRecallSignal = isE2eeUnsend || hasPoison || rawUnsent || rawDeleted1 || rawDeleted2

                if (!isTombstone && !isE2eeUnsend) {
                    // Normal message (or Open Chat recalled message rendered natively after isUnsent=false).
                    // If a transient 6sP placeholder falsely put these keys in recalledKeys earlier,
                    // un-poison and archive normally when no recall signal is actually present.
                    if (!hasRealRecallSignal && keyHit) {
                        recalledKeys.removeAll(keys.toSet())
                    }
                    if (!hasRealRecallSignal) {
                        if (HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_EDITS) &&
                            textModel?.msgCls?.isInstance(msg) == true &&
                            !isEmojiOnlyText(msg)
                        ) {
                            val rawText = runCatching { (textMsgCharField?.get(msg) as? CharSequence)?.toString() }.getOrNull()
                            if (!rawText.isNullOrEmpty()) {
                                recordAndResolveEditHistory(resolveAppContext(), keys, rawText)
                            }
                        }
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
                        resolveAppContext()?.let { ctx ->
                            val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
                            if (keys.none { File(recDir, "${hashKey(it)}.json").isFile }) {
                                archiveMessageAsync(ctx, msg, keys, msgList, row)
                            }
                        }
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
                if (hasRealRecallSignal) {
                    recalledKeys.addAll(keys)
                }
                val preferDiskDoc = keys.any { vaultKeyTypes[hashKey(it)] == TYPE_DOC }
                val cached = keys.firstNotNullOfOrNull { k ->
                    liveCache[k]?.takeIf {
                        isUsableMessageForCache(it) && !(preferDiskDoc && xmaModel?.msgCls?.isInstance(it) == true)
                    }
                }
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
                            // Ensure unresolved B-cache photos have a disk record before any sibling
                            // tam-retry eviction can clear them from liveCache (preventing B-MISS).
                            resolveAppContext()?.let { ctx ->
                                val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
                                if (keys.none { File(recDir, "${hashKey(it)}.json").isFile }) {
                                    archiveMessageAsync(ctx, finalMsg, keys, msgList, row)
                                }
                            }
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
                        recalledKeys.addAll(keys)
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

    internal fun extractRowKeys(msgList: Any, row: Int, msg: Any?): List<String> {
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

    internal fun isUsableMessageForCache(msg: Any): Boolean = when {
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

    internal fun registerPhotoUriKeys(msg: Any, keys: List<String>) {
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

    internal fun cacheLive(keys: List<String>, msg: Any) {
        if (!isUsableMessageForCache(msg)) return
        if (photoModel?.msgCls?.isInstance(msg) == true) {
            registerPhotoUriKeys(msg, keys)
        }
        for (k in keys) {
            liveCache[k] = msg
        }
    }

    internal fun evictLiveCache(keys: List<String>) {
        for (k in keys) {
            liveCache.remove(k)
        }
    }

    internal fun recalledPrefix(): String =
        Strings.recalledPrefix(Strings.isVietnamese(resolveAppContext()))

    internal fun applyPrefix(raw: CharSequence): String {
        val s = raw.toString()
        if (s.startsWith("[Recalled] ") || s.startsWith("[Đã thu hồi] ") || s.startsWith("[unsent] ")) return s
        return recalledPrefix() + s
    }

    internal fun stripEditHistoryFormat(raw: String): String {
        var s = raw
        if (s.startsWith("[Recalled] ")) s = s.removePrefix("[Recalled] ")
        else if (s.startsWith("[Đã thu hồi] ")) s = s.removePrefix("[Đã thu hồi] ")
        else if (s.startsWith("[unsent] ")) s = s.removePrefix("[unsent] ")
        val enMarker = "\n\n[Original]\n"
        val viMarker = "\n\n[Chưa chỉnh sửa]\n"
        val enIdx = s.indexOf(enMarker)
        val viIdx = s.indexOf(viMarker)
        val cut = when {
            enIdx >= 0 && viIdx >= 0 -> minOf(enIdx, viIdx)
            enIdx >= 0 -> enIdx
            viIdx >= 0 -> viIdx
            else -> -1
        }
        return if (cut >= 0) s.substring(0, cut) else s
    }

    internal fun formatTextWithEditHistory(currentText: String, history: List<String>, vi: Boolean): String {
        val cleanCur = stripEditHistoryFormat(currentText)
        val prior = if (history.isNotEmpty() && history.last() == cleanCur) {
            history.dropLast(1)
        } else {
            history.filter { it != cleanCur }
        }
        if (prior.isEmpty()) return cleanCur
        val header = Strings.editHistoryHeader(vi)
        return if (prior.size == 1) {
            "$cleanCur\n\n$header\n${prior[0]}"
        } else {
            "$cleanCur\n\n$header\n" + prior.mapIndexed { i, v -> "${i + 1}. $v" }.joinToString("\n")
        }
    }

    internal fun loadEditHistoryFromDisk(ctx: Context, keys: List<String>): List<String>? {
        val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
        for (k in keys) {
            val rf = File(recDir, "${hashKey(k)}.json")
            if (!rf.isFile) continue
            val obj = runCatching { JSONObject(rf.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
            if (obj.optString("type") != TYPE_TEXT) continue
            val arr = obj.optJSONArray("edits")
            if (arr != null && arr.length() > 0) {
                val list = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotBlank() && !isPlaceholderTombstoneText(v)) {
                        list.add(stripEditHistoryFormat(v))
                    }
                }
                if (list.isNotEmpty()) return list
            }
            val text = obj.optString("text")
            if (text.isNotBlank() && !isPlaceholderTombstoneText(text)) {
                return listOf(stripEditHistoryFormat(text))
            }
        }
        return null
    }

    internal fun recordAndResolveEditHistory(ctx: Context?, keys: List<String>, rawText: String): List<String>? {
        if (rawText.isBlank() || isPlaceholderTombstoneText(rawText)) return null
        val clean = stripEditHistoryFormat(rawText)
        if (clean.isBlank()) return null

        var existing: List<String>? = keys.firstNotNullOfOrNull { editHistoryByKey[it] }
        if (existing == null) {
            val shouldLoad = keys.any { editHistoryLoadedKeys.add(it) }
            if (shouldLoad) {
                val fromCache = keys.firstNotNullOfOrNull { k ->
                    val cached = liveCache[k] ?: return@firstNotNullOfOrNull null
                    if (textModel?.msgCls?.isInstance(cached) == true && !isEmojiOnlyText(cached)) {
                        (textMsgCharField?.get(cached) as? CharSequence)?.toString()
                            ?.takeIf { it.isNotBlank() && !isPlaceholderTombstoneText(it) }
                            ?.let(::stripEditHistoryFormat)
                    } else null
                }
                existing = (ctx?.let { loadEditHistoryFromDisk(it, keys) })
                    ?: fromCache?.let { listOf(it) }
                    ?: keys.firstNotNullOfOrNull { notifTextFallback[it] }
                        ?.takeIf { it.isNotBlank() && !isPlaceholderTombstoneText(it) }
                        ?.let { listOf(stripEditHistoryFormat(it)) }
            }
        }

        if (existing == null || existing.isEmpty()) {
            val init = listOf(clean)
            for (k in keys) editHistoryByKey[k] = init
            return null
        }

        if (existing.lastOrNull() == clean) {
            for (k in keys) editHistoryByKey[k] = existing
            return existing.takeIf { it.size >= 2 }
        }

        val updated = if (existing.size >= 20) {
            listOf(existing.first()) + existing.takeLast(18) + clean
        } else {
            existing + clean
        }
        for (k in keys) editHistoryByKey[k] = updated
        if (ctx != null) {
            val recDir = File(File(ctx.filesDir, VAULT_DIR), RECORDS_DIR)
            val snapshot = ArrayList(updated)
            recordIoExecutor.execute {
                runCatching {
                    recDir.mkdirs()
                    val editsJson = JSONArray(snapshot)
                    for (k in keys) {
                        val h = hashKey(k)
                        val rf = File(recDir, "$h.json")
                        val obj = if (rf.isFile) {
                            runCatching { JSONObject(rf.readText(Charsets.UTF_8)) }.getOrNull() ?: JSONObject()
                        } else {
                            JSONObject()
                        }
                        if (obj.optString("type").let { it.isNotEmpty() && it != TYPE_TEXT }) continue
                        obj.put("type", TYPE_TEXT)
                        obj.put("ver", appVersionCode)
                        obj.put("ts", System.currentTimeMillis())
                        obj.put("text", clean)
                        obj.put("edits", editsJson)
                        rf.writeBytes(obj.toString().toByteArray(Charsets.UTF_8))
                        vaultKeyTypes[h] = TYPE_TEXT
                    }
                }
            }
        }
        XposedBridge.log("$TAG: [msgr-ar] text-edit k=${keys.firstOrNull()} versions=${updated.size}")
        return updated
    }

    internal fun withEditHistory(textMsg: Any, history: List<String>): Any {
        return runCatching {
            val charField = textMsgCharField ?: return textMsg
            val raw = charField.get(textMsg) as? CharSequence ?: return textMsg
            val formatted = formatTextWithEditHistory(raw.toString(), history, Strings.isVietnamese(resolveAppContext()))
            if (formatted == raw.toString()) return textMsg
            val builder = toBuilderMethod?.invoke(textMsg) ?: return textMsg
            val bCharField = textBuilderCharField ?: return textMsg
            bCharField.set(builder, formatted)
            val buildM = textModel?.buildMethod ?: return textMsg
            buildM.invoke(builder) ?: textMsg
        }.getOrDefault(textMsg)
    }

    internal fun withRecalledPrefix(textMsg: Any, keys: List<String> = emptyList()): Any {
        return runCatching {
            val charField = textMsgCharField ?: return textMsg
            val raw = charField.get(textMsg) as? CharSequence ?: return textMsg
            val vi = Strings.isVietnamese(resolveAppContext())
            val rawStr = raw.toString()
            val body = if (HookPrefs.enabled(Prefs.MESSENGER_ANTI_RECALL_EDITS) && keys.isNotEmpty()) {
                val hist = keys.firstNotNullOfOrNull { editHistoryByKey[it] }
                    ?: resolveAppContext()?.let { loadEditHistoryFromDisk(it, keys) }?.also { loaded ->
                        for (k in keys) editHistoryByKey[k] = loaded
                    }
                if (hist != null && hist.size >= 2) {
                    formatTextWithEditHistory(stripEditHistoryFormat(rawStr), hist, vi)
                } else {
                    rawStr
                }
            } else {
                rawStr
            }
            val prefixed = applyPrefix(body)
            if (prefixed == rawStr) return textMsg
            val builder = toBuilderMethod?.invoke(textMsg) ?: return textMsg
            val bCharField = textBuilderCharField ?: return textMsg
            bCharField.set(builder, prefixed)
            sanitizeBuilderMetadataMaps(builder, stripSpannable = true)
            val buildM = textModel?.buildMethod ?: return textMsg
            buildM.invoke(builder) ?: textMsg
        }.getOrDefault(textMsg)
    }

    internal fun cloneRecalledMessage(msg: Any): Any {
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

    internal fun isEmojiOnlyText(msg: Any?): Boolean {
        if (msg == null || textModel?.msgCls?.isInstance(msg) != true) return false
        return runCatching { textMsgBoolField?.getBoolean(msg) == true }.getOrDefault(false)
    }

    internal val tombstoneTextRegex = Regex(
        "(deleted|unsent|removed)\\s+(a|an|this)\\s+(message|photo|video|voice message|attachment|sticker)|đã\\s+(gỡ|xóa|xoá|thu hồi)\\s+(một\\s+)?(tin nhắn|ảnh|hình ảnh|video|tệp|nhãn dán)",
        RegexOption.IGNORE_CASE,
    )

    internal fun isPlaceholderTombstoneText(s: String?): Boolean {
        if (s.isNullOrBlank()) return false
        val t = s.trim()
        if (t.length > 140) return false
        if (t.startsWith("[Recalled]", ignoreCase = true) || t.startsWith("[Đã thu hồi]", ignoreCase = true)) {
            return true
        }
        return tombstoneTextRegex.containsMatchIn(t)
    }

    internal fun prepareRecalledMessage(msg: Any, forceClone: Boolean, keys: List<String> = emptyList()): Any {
        if (textModel?.msgCls?.isInstance(msg) == true && !isEmojiOnlyText(msg)) {
            return withRecalledPrefix(msg, keys)
        }
        val out = if (forceClone || !isRecalledInstance(msg)) {
            cloneRecalledMessage(msg)
        } else {
            msg
        }
        promoteThumbnailToFullRes(out, keys)
        return out
    }

    fun pruneExpiredMediaAsync(ctx: Context, force: Boolean = false) {
        val appCtx = ctx.applicationContext
        ioExecutor.execute {
            runCatching { schedulePrune(File(appCtx.filesDir, VAULT_DIR), force = force) }
        }
    }

    internal fun hashKey(key: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(key.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }
}
