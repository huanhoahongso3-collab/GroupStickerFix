@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dhp.tpl.groupstickerfix

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Html
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated full-screen Jetpack Compose Material 3 Expressive changelog viewer (no clipping).
 * Shows the Download & Install bottom bar ONLY when [EXTRA_IS_LATEST] is true AND the tag is
 * strictly newer than the local device's installed versionName.
 */
class ChangelogActivity : ComponentActivity() {
    companion object {
        const val EXTRA_TAG = "tag"
        const val EXTRA_DATE = "date"
        const val EXTRA_NOTES_HTML = "notes_html"
        const val EXTRA_APK_URL = "apk_url"
        const val EXTRA_PAGE_URL = "page_url"
        const val EXTRA_IS_PRE = "is_pre"
        const val EXTRA_IS_LATEST = "is_latest"
    }

    private val dlCancelled = AtomicBoolean(false)
    private val dlInFlight = AtomicBoolean(false)

    @SuppressLint("WorldReadableFiles")
    private fun openPrefs() = try {
        @Suppress("DEPRECATION")
        getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE)
    } catch (_: SecurityException) {
        getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
    }

    override fun onDestroy() {
        dlCancelled.set(true)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = openPrefs()
        val themeMode = prefs.getString("theme_mode", "system") ?: "system"
        val langMode = prefs.getString("language_mode", "system") ?: "system"
        val vi = Strings.isVietnamese(this, langMode)

        val tag = intent?.getStringExtra(EXTRA_TAG).orEmpty()
        val date = intent?.getStringExtra(EXTRA_DATE).orEmpty()
        val notesHtml = intent?.getStringExtra(EXTRA_NOTES_HTML).orEmpty()
        val apkUrl = intent?.getStringExtra(EXTRA_APK_URL).orEmpty()
        val pageUrl = intent?.getStringExtra(EXTRA_PAGE_URL).orEmpty().ifEmpty { AppUpdater.RELEASES_URL }
        val isPre = intent?.getBooleanExtra(EXTRA_IS_PRE, false) == true
        val isLatest = intent?.getBooleanExtra(EXTRA_IS_LATEST, false) == true

        val (installedVer, _) = AppUpdater.installedVersionInfo(this)
        val cmp = AppUpdater.compareVersions(tag, installedVer)
        val canInstall = isLatest && cmp > 0 && apkUrl.isNotEmpty()

        setContent {
            var isDownloading by remember { mutableStateOf(false) }
            var dlProgress by remember { mutableFloatStateOf(0f) }
            var dlText by remember { mutableStateOf("") }
            var dlError by remember { mutableStateOf<String?>(null) }

            fun startDownload() {
                if (!canInstall || !dlInFlight.compareAndSet(false, true)) return
                dlCancelled.set(false)
                isDownloading = true
                dlProgress = 0f
                dlError = null
                dlText = Strings.updateDownloading(vi, 0, "0.0", "?")
                Thread {
                    try {
                        AppUpdater.downloadApk(applicationContext, apkUrl, dlCancelled) { dl, total ->
                            runOnUiThread {
                                if (dlCancelled.get() || isFinishing) return@runOnUiThread
                                val pct = if (total > 0L) ((dl * 100L) / total).toInt().coerceIn(0, 100) else 0
                                val dlMb = String.format(Locale.US, "%.1f", dl / (1024.0 * 1024.0))
                                val totMb = if (total > 0L) String.format(Locale.US, "%.1f", total / (1024.0 * 1024.0)) else "?"
                                dlProgress = if (total > 0L) (dl.toFloat() / total.toFloat()).coerceIn(0f, 1f) else -1f
                                dlText = Strings.updateDownloading(vi, pct, dlMb, totMb)
                            }
                        }
                        runOnUiThread {
                            dlInFlight.set(false)
                            isDownloading = false
                            if (dlCancelled.get() || isFinishing) return@runOnUiThread
                            AppUpdater.installApk(this@ChangelogActivity, vi)
                        }
                    } catch (_: InterruptedException) {
                        dlInFlight.set(false)
                        runOnUiThread { isDownloading = false }
                    } catch (t: Throwable) {
                        dlInFlight.set(false)
                        runOnUiThread {
                            isDownloading = false
                            dlError = t.message
                        }
                    }
                }.start()
            }

            GsfExpressiveTheme(themeMode) {
                val cs = MaterialTheme.colorScheme
                Scaffold(
                    containerColor = cs.surface,
                    topBar = {
                        TopAppBar(
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = Strings.close(vi),
                                    )
                                }
                            },
                            title = {
                                Text(
                                    tag.ifEmpty { Strings.updateChangelogTitle(vi) },
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            actions = {
                                FilledTonalButton(
                                    onClick = {
                                        runCatching {
                                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl)))
                                        }
                                    },
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    modifier = Modifier.padding(end = 8.dp),
                                ) {
                                    Text(Strings.updateOpenGithub(vi))
                                    Spacer(Modifier.width(4.dp))
                                    Icon(Icons.Filled.OpenInNew, null, Modifier.size(16.dp))
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = cs.surface,
                            ),
                        )
                    },
                    bottomBar = {
                        if (canInstall) {
                            Surface(color = cs.surfaceContainer) {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .navigationBarsPadding()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (isDownloading) {
                                        if (dlProgress >= 0f) {
                                            LinearWavyProgressIndicator(
                                                progress = { dlProgress },
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        } else {
                                            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        }
                                        Text(
                                            dlText,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                    if (dlError != null) {
                                        Text(
                                            Strings.updateDownloadFailed(vi, dlError),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.error,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = { startDownload() },
                                            enabled = !isDownloading,
                                            shape = CircleShape,
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text(Strings.updateDownloadInstallFull(vi))
                                        }
                                        if (isDownloading) {
                                            OutlinedButton(
                                                onClick = { dlCancelled.set(true) },
                                                shape = CircleShape,
                                            ) {
                                                Text(Strings.cancel(vi))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                ) { innerPadding ->
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(horizontal = 4.dp),
                        ) {
                            if (date.isNotEmpty()) {
                                Text(
                                    date,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            val badgeLabel = when {
                                cmp == 0 -> Strings.updateInstalledBadge(vi)
                                isLatest -> Strings.updateLatestBadge(vi)
                                isPre -> Strings.updatePreReleaseBadge(vi)
                                else -> Strings.updateChannelRelease(vi)
                            }
                            Surface(
                                shape = CircleShape,
                                color = if (cmp == 0) cs.tertiaryContainer else cs.secondaryContainer,
                            ) {
                                Text(
                                    badgeLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (cmp == 0) cs.onTertiaryContainer else cs.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = cs.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val onSurfaceInt = cs.onSurface.toArgb()
                            val primaryInt = cs.primary.toArgb()
                            AndroidView(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(18.dp),
                                factory = { c ->
                                    TextView(c).apply {
                                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                                        setLineSpacing(10f, 1f)
                                        movementMethod = LinkMovementMethod.getInstance()
                                    }
                                },
                                update = { tv ->
                                    tv.setTextColor(onSurfaceInt)
                                    tv.setLinkTextColor(primaryInt)
                                    tv.text = if (notesHtml.isNotEmpty()) {
                                        val sp = Html.fromHtml(notesHtml, Html.FROM_HTML_MODE_COMPACT)
                                        var end = sp.length
                                        while (end > 0 && sp[end - 1].isWhitespace()) end--
                                        if (end < sp.length) sp.subSequence(0, end) else sp
                                    } else {
                                        Strings.updateNoChangelog(vi)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
