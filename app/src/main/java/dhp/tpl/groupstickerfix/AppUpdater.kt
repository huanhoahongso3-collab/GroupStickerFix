package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.Dialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Html
import android.text.method.LinkMovementMethod
import android.util.Xml
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Android, rate-limit-free GitHub release checker & in-app APK updater.
 *
 * Uses `https://github.com/<owner>/<repo>/releases.atom` (Atom XML feed, no `api.github.com`
 * 60 req/hr rate limit) and downloads APKs directly from `releases/download/<tag>/GroupStickerFix.apk`
 * with HTTP `Range` resume.
 */
object AppUpdater {
    const val REPO = "huanhoahongso3-collab/GroupStickerFix"
    const val REPO_URL = "https://github.com/$REPO"
    const val README_URL = "$REPO_URL#readme"
    const val TUTORIAL_URL = "$REPO_URL/blob/main/TUTORIAL.md"
    const val RELEASES_URL = "$REPO_URL/releases"
    private const val ATOM_URL = "$REPO_URL/releases.atom"
    private const val LATEST_REDIRECT_URL = "$REPO_URL/releases/latest"
    private const val APK_NAME = "GroupStickerFix.apk"
    private const val USER_AGENT = "GroupStickerFix-Updater"
    private const val MIN_VALID_APK_BYTES = 100L * 1024L
    private const val MAX_DL_ATTEMPTS = 6
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 25_000

    private const val AUTO_CHECK_META_FILE = "gsf_auto_update_meta.json"
    private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    private const val AUTO_NOTIFY_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private const val UPDATE_NOTIF_CHANNEL_ID = "gsf_app_updates"
    private const val UPDATE_NOTIF_TAG = "gsf_app_update"
    private const val UPDATE_NOTIF_ID = 9940

    private val mainHandler = Handler(Looper.getMainLooper())
    private val hookedCheckStarted = AtomicBoolean(false)

    data class ReleaseInfo(
        val tag: String,
        val title: String,
        val updated: String,
        val notesHtml: String,
        val apkUrl: String,
        val pageUrl: String,
        val isPreRelease: Boolean,
    )

    fun installedVersionInfo(ctx: Context): Pair<String, Long> = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val ver = pi.versionName ?: "0.0.0"
        val code = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            pi.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pi.versionCode.toLong()
        }
        ver to code
    }.getOrDefault("0.0.0" to 0L)

    fun installedModuleVersion(ctx: Context, modulePath: String = ""): String? {
        val pkgVer = runCatching {
            ctx.packageManager.getPackageInfo(Prefs.MODULE_PKG, 0)?.versionName
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (pkgVer != null) return pkgVer
        if (modulePath.isNotEmpty()) {
            val arcVer = runCatching {
                @Suppress("DEPRECATION")
                ctx.packageManager.getPackageArchiveInfo(modulePath, 0)?.versionName
            }.getOrNull()?.takeIf { it.isNotBlank() }
            if (arcVer != null) return arcVer
        }
        return runCatching {
            HookPrefs.string(Prefs.KEY_MODULE_VERSION, "", ctx)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun fetchLatestStableTagByRedirect(): String? {
        val conn = (URL(LATEST_REDIRECT_URL).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            requestMethod = "HEAD"
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location").orEmpty()
                loc.substringAfter("/releases/tag/", "").substringBefore('?').takeIf { it.isNotEmpty() }
            } else null
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Fetches releases filtered by [channel] (`"release"` default, or `"beta"`).
     * Never hits `api.github.com` (zero rate limit).
     */
    fun fetchReleasesForChannel(channel: String): List<ReleaseInfo> {
        val all = fetchReleases()
        if (channel == Prefs.UPDATE_CHANNEL_BETA) {
            return all
        }
        val stable = all.filter { !it.isPreRelease }
        if (stable.isNotEmpty()) return stable
        val fallbackTag = runCatching { fetchLatestStableTagByRedirect() }.getOrNull() ?: return emptyList()
        return listOf(
            ReleaseInfo(
                tag = fallbackTag,
                title = fallbackTag,
                updated = "",
                notesHtml = "",
                apkUrl = "https://github.com/$REPO/releases/download/$fallbackTag/$APK_NAME",
                pageUrl = "$REPO_URL/releases/tag/$fallbackTag",
                isPreRelease = false,
            ),
        )
    }

    /**
     * Schedules a throttled, rate-limit-free update check `4s` after a hooked app starts.
     * Posts a notification (falling back to Toast) opening `SettingsActivity`'s Updates tab.
     */
    fun scheduleHookedAppAutoCheck(ctx: Context, modulePath: String = "") {
        if (!hookedCheckStarted.compareAndSet(false, true)) return
        val appCtx = ctx.applicationContext ?: ctx
        mainHandler.postDelayed({
            if (!HookPrefs.enabled(Prefs.UPDATE_AUTO_CHECK)) return@postDelayed
            Thread({
                runCatching {
                    val installedVer = installedModuleVersion(appCtx, modulePath) ?: return@runCatching
                    val defaultChannel = Prefs.defaultUpdateChannel(installedVer)
                    val channel = HookPrefs.string(Prefs.UPDATE_CHANNEL, defaultChannel, appCtx)
                    val metaFile = File(appCtx.cacheDir, AUTO_CHECK_META_FILE)
                    val now = System.currentTimeMillis()
                    val meta = runCatching {
                        if (metaFile.isFile) JSONObject(metaFile.readText(Charsets.UTF_8)) else JSONObject()
                    }.getOrDefault(JSONObject())
                    val lastCheck = meta.optLong("lastCheckMs", 0L)
                    val lastChannel = meta.optString("channel", "")
                    if (lastChannel == channel && now - lastCheck < AUTO_CHECK_INTERVAL_MS) {
                        return@runCatching
                    }
                    val releases = fetchReleasesForChannel(channel)
                    val latest = releases.firstOrNull()
                    meta.put("lastCheckMs", now)
                    meta.put("channel", channel)
                    if (latest != null && compareVersions(latest.tag, installedVer) > 0) {
                        val lastTag = meta.optString("notifiedTag", "")
                        val lastNotif = meta.optLong("notifiedMs", 0L)
                        if (lastTag != latest.tag || now - lastNotif >= AUTO_NOTIFY_INTERVAL_MS) {
                            meta.put("notifiedTag", latest.tag)
                            meta.put("notifiedMs", now)
                            postUpdateNotification(appCtx, installedVer, latest.tag)
                        }
                    }
                    runCatching { metaFile.writeText(meta.toString(), Charsets.UTF_8) }
                }
            }, "gsf-auto-update").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }.start()
        }, 4_000L)
    }

    private fun postUpdateNotification(ctx: Context, currentVer: String, latestTag: String) {
        val vi = Strings.isVietnamese(ctx)
        val title = Strings.updateNotifTitle(vi, latestTag)
        val body = Strings.updateNotifBody(vi, currentVer, latestTag)
        val posted = runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return@runCatching false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        UPDATE_NOTIF_CHANNEL_ID,
                        Strings.updateNotifChannelName(vi),
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
            val openIntent = Intent().apply {
                setClassName(Prefs.MODULE_PKG, "${Prefs.MODULE_PKG}.SettingsActivity")
                putExtra(SettingsActivity.EXTRA_OPEN_TAB, SettingsActivity.TAB_UPDATES)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pi = PendingIntent.getActivity(
                ctx,
                UPDATE_NOTIF_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(ctx, UPDATE_NOTIF_CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(ctx)
            }
            b.setSmallIcon(ctx.applicationInfo.icon)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(pi)
                .setAutoCancel(true)
            nm.notify(UPDATE_NOTIF_TAG, UPDATE_NOTIF_ID, b.build())
            true
        }.getOrDefault(false)
        if (!posted) {
            mainHandler.post {
                runCatching { Toast.makeText(ctx, "$title — $body", Toast.LENGTH_LONG).show() }
            }
        }
    }

    /**
     * Fetches releases from GitHub's Atom feed (no `api.github.com` rate limit).
     */
    fun fetchReleases(): List<ReleaseInfo> {
        val conn = openWithRedirects(ATOM_URL)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            conn.inputStream.use { stream ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(stream, "UTF-8")

                val out = ArrayList<ReleaseInfo>()
                var inEntry = false
                var currentTagName = ""
                var title = ""
                var updated = ""
                var content = ""
                var pageUrl = ""

                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            currentTagName = parser.name ?: ""
                            if (currentTagName == "entry") {
                                inEntry = true
                                title = ""
                                updated = ""
                                content = ""
                                pageUrl = ""
                            } else if (inEntry && currentTagName == "link") {
                                val rel = parser.getAttributeValue(null, "rel")
                                val href = parser.getAttributeValue(null, "href").orEmpty()
                                if (rel == "alternate" && href.isNotEmpty()) {
                                    pageUrl = href
                                }
                            }
                        }
                        XmlPullParser.TEXT -> {
                            if (inEntry) {
                                val t = parser.text.orEmpty()
                                when (currentTagName) {
                                    "title" -> title += t
                                    "updated" -> updated += t
                                    "content" -> content += t
                                }
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            val name = parser.name ?: ""
                            if (name == "entry" && inEntry) {
                                inEntry = false
                                val tag = pageUrl.substringAfter("/releases/tag/", "")
                                    .substringBefore('?')
                                    .ifEmpty { title.trim() }
                                if (tag.isNotEmpty()) {
                                    val cleanTitle = title.trim().ifEmpty { tag }
                                    val dlUrl = "https://github.com/$REPO/releases/download/$tag/$APK_NAME"
                                    val pUrl = pageUrl.ifEmpty { "https://github.com/$REPO/releases/tag/$tag" }
                                    val isPre = tag.contains("-")
                                    out.add(
                                        ReleaseInfo(
                                            tag = tag,
                                            title = cleanTitle,
                                            updated = updated.trim().substringBefore('T'),
                                            notesHtml = content.trim(),
                                            apkUrl = dlUrl,
                                            pageUrl = pUrl,
                                            isPreRelease = isPre,
                                        ),
                                    )
                                }
                            }
                            if (currentTagName == name) currentTagName = ""
                        }
                    }
                    event = parser.next()
                }
                return out
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Compares semver strings like `v2.6.4-rc2` vs `2.6.3` (`> 0` means [a] is newer than [b]).
     */
    fun compareVersions(a: String, b: String): Int {
        val pa = parseVersion(a)
        val pb = parseVersion(b)
        val maxCore = maxOf(pa.core.size, pb.core.size)
        for (i in 0 until maxCore) {
            val va = pa.core.getOrElse(i) { 0 }
            val vb = pb.core.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        if (pa.preRank != pb.preRank) return pa.preRank.compareTo(pb.preRank)
        if (pa.preNum != pb.preNum) return pa.preNum.compareTo(pb.preNum)
        return pa.preRaw.compareTo(pb.preRaw)
    }

    private data class ParsedVersion(
        val core: List<Int>,
        val preRank: Int,
        val preNum: Int,
        val preRaw: String,
    )

    private fun parseVersion(raw: String): ParsedVersion {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val corePart = cleaned.substringBefore('-')
        val prePart = cleaned.substringAfter('-', "")
        val core = corePart.split('.').map { seg -> seg.filter(Char::isDigit).toIntOrNull() ?: 0 }
        if (prePart.isEmpty()) {
            return ParsedVersion(core, preRank = 10, preNum = 0, preRaw = "")
        }
        val low = prePart.lowercase(Locale.ROOT)
        val rank = when {
            low.startsWith("alpha") -> 1
            low.startsWith("beta") -> 2
            low.startsWith("rc") -> 3
            else -> 0
        }
        val num = Regex("""(\d+)""").find(low)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        return ParsedVersion(core, rank, num, low)
    }

    private fun openWithRedirects(
        urlStr: String,
        rangeStart: Long = 0L,
        maxRedirects: Int = 6,
    ): HttpURLConnection {
        var cur = urlStr
        for (i in 0..maxRedirects) {
            val conn = (URL(cur).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "*/*")
                if (rangeStart > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStart-")
                }
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrEmpty()) throw IllegalStateException("Redirect without Location ($code)")
                cur = URL(URL(cur), loc).toString()
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun isValidApkFile(file: File): Boolean {
        if (!file.isFile || file.length() < MIN_VALID_APK_BYTES) return false
        return runCatching {
            FileInputStream(file).use { fis ->
                val head = ByteArray(4)
                fis.read(head) == 4 &&
                    head[0] == 0x50.toByte() && // P
                    head[1] == 0x4B.toByte() && // K
                    head[2] == 0x03.toByte() &&
                    head[3] == 0x04.toByte()
            }
        }.getOrDefault(false)
    }

    fun downloadApk(
        ctx: Context,
        apkUrl: String,
        cancelled: AtomicBoolean,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): File {
        val outFile = File(ctx.cacheDir, ApkFileProvider.APK_FILE_NAME)
        val tmpFile = File(ctx.cacheDir, "${ApkFileProvider.APK_FILE_NAME}.tmp")
        if (tmpFile.exists()) tmpFile.delete()

        var cur = 0L
        var total = -1L
        var lastErr: Throwable? = null

        for (attempt in 1..MAX_DL_ATTEMPTS) {
            if (cancelled.get()) throw InterruptedException("Cancelled")
            var conn: HttpURLConnection? = null
            try {
                conn = openWithRedirects(apkUrl, rangeStart = cur)
                val code = conn.responseCode
                if (code == 416 && cur > 0L) {
                    // Range already satisfied
                    break
                }
                if (code !in 200..299 && code != 206) {
                    throw IllegalStateException("HTTP $code")
                }
                if (code == 200 && cur > 0L) {
                    // Server ignored Range header; restart cleanly.
                    cur = 0L
                    tmpFile.delete()
                }
                val contentRange = conn.getHeaderField("Content-Range")
                val contentLen = conn.contentLengthLong
                if (contentRange != null && contentRange.contains('/')) {
                    total = contentRange.substringAfterLast('/').toLongOrNull() ?: total
                } else if (contentLen > 0L && total <= 0L) {
                    total = cur + contentLen
                }

                conn.inputStream.use { input ->
                    FileOutputStream(tmpFile, cur > 0L).use { fos ->
                        val buf = ByteArray(64 * 1024)
                        var lastUiPost = 0L
                        while (true) {
                            if (cancelled.get()) throw InterruptedException("Cancelled")
                            val n = input.read(buf)
                            if (n <= 0) break
                            fos.write(buf, 0, n)
                            cur += n
                            val now = System.currentTimeMillis()
                            if (now - lastUiPost >= 100L) {
                                lastUiPost = now
                                onProgress(cur, total)
                            }
                        }
                    }
                }
                onProgress(cur, total)
                if (total <= 0L || cur >= total) {
                    lastErr = null
                    break
                }
            } catch (t: InterruptedException) {
                tmpFile.delete()
                throw t
            } catch (t: Throwable) {
                lastErr = t
                if (attempt < MAX_DL_ATTEMPTS) {
                    Thread.sleep(1_200L)
                }
            } finally {
                conn?.disconnect()
            }
        }

        if (lastErr != null && (total <= 0L || cur < total)) {
            throw lastErr
        }
        if (!isValidApkFile(tmpFile)) {
            tmpFile.delete()
            throw IllegalStateException("Invalid APK file")
        }
        if (outFile.exists()) outFile.delete()
        if (!tmpFile.renameTo(outFile)) {
            tmpFile.copyTo(outFile, overwrite = true)
            tmpFile.delete()
        }
        return outFile
    }

    fun isUpgrade(candidateTag: String, installedVer: String): Boolean =
        compareVersions(candidateTag, installedVer) > 0

    fun installApk(act: Activity, vi: Boolean) {
        val apkFile = File(act.cacheDir, ApkFileProvider.APK_FILE_NAME)
        if (apkFile.isFile) {
            val (installedVer, installedCode) = installedVersionInfo(act)
            @Suppress("DEPRECATION")
            val arc = runCatching { act.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0) }.getOrNull()
            if (arc != null) {
                val apkVer = arc.versionName ?: "0.0.0"
                val apkCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    arc.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    arc.versionCode.toLong()
                }
                if (apkCode < installedCode || (apkCode == installedCode && compareVersions(apkVer, installedVer) <= 0)) {
                    apkFile.delete()
                    Toast.makeText(act, Strings.updateDowngradeBlocked(vi, apkVer, installedVer), Toast.LENGTH_LONG).show()
                    return
                }
            }
        }
        if (!act.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(act, Strings.updateInstallPermissionNeeded(vi), Toast.LENGTH_LONG).show()
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${act.packageName}"),
                )
                act.startActivity(intent)
            }
            return
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(ApkFileProvider.CONTENT_URI, ApkFileProvider.MIME_APK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            act.startActivity(intent)
        }.onFailure { t ->
            Toast.makeText(act, Strings.updateDownloadFailed(vi, t.message), Toast.LENGTH_LONG).show()
        }
    }

    fun showUpdateDialog(act: Activity, dark: Boolean, vi: Boolean) {
        val pal = M3Ui.palette(act, dark)
        fun px(v: Int) = M3Ui.px(act, v)
        val (installedVer, installedCode) = installedVersionInfo(act)

        val dialog = Dialog(act).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        val cancelled = AtomicBoolean(false)
        val downloading = AtomicBoolean(false)
        var selectedRelease: ReleaseInfo? = null

        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(M3Ui.Shape.EXTRA_LARGE).toFloat())
            elevation = px(16).toFloat()
            setPadding(px(22), px(22), px(22), px(18))
        }

        card.addView(TextView(act).apply {
            text = Strings.updateTitle(vi)
            textSize = 20f
            setTextColor(pal.onSurface)
            typeface = M3Ui.fontBold
            letterSpacing = -0.01f
        })

        val statusTv = TextView(act).apply {
            text = Strings.updateChecking(vi)
            textSize = 13.5f
            typeface = M3Ui.fontMedium
            setTextColor(pal.onSurfaceVariant)
            setLineSpacing(px(3).toFloat(), 1f)
            setPadding(0, px(8), 0, px(4))
        }
        card.addView(statusTv)

        val metaRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(6), 0, px(6))
            visibility = View.GONE
        }
        val installedPill = TextView(act).apply {
            text = Strings.updateInstalledVersion(vi, installedVer, installedCode)
            textSize = 11.5f
            typeface = M3Ui.fontBold
            setTextColor(pal.onSurfaceVariant)
            setPadding(px(10), px(4), px(10), px(4))
            background = M3Ui.roundedBg(pal.surfaceContainer, px(M3Ui.Shape.FULL).toFloat())
        }
        val latestPill = TextView(act).apply {
            textSize = 11.5f
            typeface = M3Ui.fontBold
            setPadding(px(10), px(4), px(10), px(4))
        }
        metaRow.addView(installedPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        metaRow.addView(latestPill)
        card.addView(metaRow)

        val loadingBar = M3Ui.createExpressiveProgressBar(act, pal).apply {
            setIndeterminate(true)
            visibility = View.VISIBLE
        }
        card.addView(loadingBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(8)
        })

        val progressTv = TextView(act).apply {
            textSize = 12f
            setTextColor(pal.onSurfaceVariant)
            visibility = View.GONE
            setPadding(0, px(6), 0, 0)
        }
        card.addView(progressTv)

        val notesTv = TextView(act).apply {
            textSize = 13f
            setTextColor(pal.onSurface)
            setLinkTextColor(pal.primary)
            movementMethod = LinkMovementMethod.getInstance()
            setLineSpacing(px(3).toFloat(), 1f)
            setPadding(px(14), px(12), px(14), px(12))
            background = M3Ui.roundedBg(pal.surfaceContainer, px(M3Ui.Shape.LARGE).toFloat())
        }
        val maxNotesH = (act.resources.displayMetrics.heightPixels * 0.36f).toInt()
        val notesScroll = M3Ui.maxHeightScrollView(act, maxNotesH).apply {
            visibility = View.GONE
            addView(notesTv)
        }
        card.addView(notesScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(10)
        })

        val btnRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, px(18), 0, 0)
        }
        val githubBtn = TextView(act).apply {
            text = Strings.updateOpenGithub(vi)
            textSize = 13f
            typeface = M3Ui.fontBold
            minimumHeight = px(44)
            setPadding(px(14), px(10), px(14), px(10))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
            visibility = View.GONE
            setOnClickListener {
                val url = selectedRelease?.pageUrl ?: "https://github.com/$REPO/releases"
                runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        }
        val closeBtn = TextView(act).apply {
            text = Strings.close(vi)
            textSize = 13f
            typeface = M3Ui.fontBold
            minimumHeight = px(44)
            setPadding(px(16), px(10), px(16), px(10))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHighest, pal.onSurface, rippleColor = pal.ripple)
            setOnClickListener {
                cancelled.set(true)
                dialog.dismiss()
            }
        }
        val primaryBtn = TextView(act).apply {
            textSize = 13f
            typeface = M3Ui.fontBold
            minimumHeight = px(44)
            setPadding(px(18), px(10), px(18), px(10))
            M3Ui.pillTextStyle(this, pal.primary, pal.onPrimary, rippleColor = pal.ripple)
            visibility = View.GONE
        }

        btnRow.addView(githubBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        btnRow.addView(closeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        btnRow.addView(primaryBtn)
        card.addView(btnRow)

        lateinit var startFetch: () -> Unit

        fun startDownload(rel: ReleaseInfo) {
            if (!downloading.compareAndSet(false, true)) return
            primaryBtn.visibility = View.GONE
            githubBtn.visibility = View.GONE
            closeBtn.text = Strings.cancel(vi)
            loadingBar.visibility = View.VISIBLE
            loadingBar.setIndeterminate(false)
            loadingBar.setProgress(0)
            progressTv.visibility = View.VISIBLE
            progressTv.text = Strings.updateDownloading(vi, 0, "0.0", "?")

            Thread {
                try {
                    downloadApk(act.applicationContext, rel.apkUrl, cancelled) { dl, total ->
                        mainHandler.post {
                            if (cancelled.get() || act.isFinishing) return@post
                            val pct = if (total > 0L) ((dl * 100L) / total).toInt().coerceIn(0, 100) else 0
                            val dlMb = String.format(Locale.US, "%.1f", dl / (1024.0 * 1024.0))
                            val totMb = if (total > 0L) String.format(Locale.US, "%.1f", total / (1024.0 * 1024.0)) else "?"
                            loadingBar.setIndeterminate(total <= 0L)
                            loadingBar.setProgress(pct)
                            progressTv.text = Strings.updateDownloading(vi, pct, dlMb, totMb)
                        }
                    }
                    mainHandler.post {
                        downloading.set(false)
                        if (cancelled.get() || act.isFinishing) return@post
                        dialog.dismiss()
                        installApk(act, vi)
                    }
                } catch (_: InterruptedException) {
                    downloading.set(false)
                } catch (t: Throwable) {
                    downloading.set(false)
                    mainHandler.post {
                        if (cancelled.get() || act.isFinishing) return@post
                        loadingBar.visibility = View.GONE
                        progressTv.visibility = View.GONE
                        statusTv.text = Strings.updateDownloadFailed(vi, t.message)
                        closeBtn.text = Strings.close(vi)
                        githubBtn.visibility = View.VISIBLE
                        primaryBtn.text = Strings.retry(vi)
                        primaryBtn.visibility = View.VISIBLE
                        primaryBtn.setOnClickListener { startDownload(rel) }
                    }
                }
            }.start()
        }

        startFetch = {
            loadingBar.visibility = View.VISIBLE
            loadingBar.setIndeterminate(true)
            progressTv.visibility = View.GONE
            notesScroll.visibility = View.GONE
            metaRow.visibility = View.GONE
            primaryBtn.visibility = View.GONE
            githubBtn.visibility = View.GONE
            statusTv.text = Strings.updateChecking(vi)

            Thread {
                try {
                    val channel = HookPrefs.string(
                        Prefs.UPDATE_CHANNEL,
                        Prefs.defaultUpdateChannel(installedVer),
                        act,
                    )
                    val releases = fetchReleasesForChannel(channel)
                    mainHandler.post {
                        if (cancelled.get() || act.isFinishing) return@post
                        loadingBar.visibility = View.GONE
                        val latest = releases.firstOrNull()
                        if (latest == null) {
                            statusTv.text = Strings.updateNoReleases(vi)
                            githubBtn.visibility = View.VISIBLE
                            return@post
                        }
                        selectedRelease = latest
                        val isNewer = isUpgrade(latest.tag, installedVer)
                        metaRow.visibility = View.VISIBLE
                        val tagLabel = if (latest.isPreRelease) {
                            "${latest.tag} · ${Strings.updatePreReleaseBadge(vi)}"
                        } else {
                            latest.tag
                        }
                        latestPill.text = Strings.updateLatestVersion(vi, tagLabel)
                        latestPill.setTextColor(if (isNewer) pal.onTertiaryContainer else pal.onSecondaryContainer)
                        latestPill.background = M3Ui.roundedBg(
                            if (isNewer) pal.tertiaryContainer else pal.secondaryContainer,
                            px(M3Ui.Shape.FULL).toFloat(),
                        )
                        statusTv.text = if (isNewer) {
                            Strings.updateAvailable(vi, latest.tag)
                        } else {
                            Strings.updateUpToDate(vi, installedVer)
                        }
                        if (latest.notesHtml.isNotEmpty()) {
                            notesTv.text = Html.fromHtml(latest.notesHtml, Html.FROM_HTML_MODE_COMPACT)
                            notesScroll.visibility = View.VISIBLE
                        }
                        githubBtn.visibility = View.VISIBLE
                        if (isNewer) {
                            primaryBtn.text = Strings.updateDownloadInstall(vi)
                            primaryBtn.visibility = View.VISIBLE
                            primaryBtn.setOnClickListener { startDownload(latest) }
                        } else {
                            primaryBtn.visibility = View.GONE
                        }
                    }
                } catch (t: Throwable) {
                    mainHandler.post {
                        if (cancelled.get() || act.isFinishing) return@post
                        loadingBar.visibility = View.GONE
                        statusTv.text = Strings.updateDownloadFailed(vi, t.message)
                        githubBtn.visibility = View.VISIBLE
                        primaryBtn.text = Strings.retry(vi)
                        primaryBtn.visibility = View.VISIBLE
                        primaryBtn.setOnClickListener { startFetch() }
                    }
                }
            }.start()
        }

        dialog.setOnDismissListener { cancelled.set(true) }
        dialog.setContentView(card)
        dialog.window?.setLayout(M3Ui.dialogWidthPx(act, 440), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
        M3Ui.animateDialogEntrance(card, act)
        startFetch()
    }
}
