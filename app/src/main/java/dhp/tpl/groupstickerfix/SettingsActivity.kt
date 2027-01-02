@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dhp.tpl.groupstickerfix

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private enum class MainTab { TWEAKS, UPDATES, ABOUT }

class SettingsActivity : ComponentActivity() {
    companion object {
        const val EXTRA_OPEN_TAB = "open_tab"
        const val TAB_TWEAKS = "tweaks"
        const val TAB_UPDATES = "updates"
        const val TAB_ABOUT = "about"
        private const val KEY_ALT_ICON = "alt_icon_active"
    }

    private var requestedTab by mutableStateOf<MainTab?>(null)
    private var configReloadTick by mutableStateOf(0)
    private val dlCancelled = AtomicBoolean(false)
    private val dlInFlight = AtomicBoolean(false)

    private val exportConfigLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val (prefs, _) = openPrefs()
        val vi = Strings.isVietnamese(this, prefs.getString("language_mode", "system") ?: "system")
        runCatching {
            val (ver, _) = AppUpdater.installedVersionInfo(this)
            val tweaksJson = JSONObject()
            for (t in Prefs.TWEAKS) {
                tweaksJson.put(t.key, prefs.getBoolean(t.key, Prefs.defaultValue(t.key)))
            }
            val uiJson = JSONObject().apply {
                put("theme_mode", prefs.getString("theme_mode", "system") ?: "system")
                put("language_mode", prefs.getString("language_mode", "system") ?: "system")
                prefs.getString(Prefs.UPDATE_CHANNEL, null)?.let { put(Prefs.UPDATE_CHANNEL, it) }
                put(Prefs.UPDATE_AUTO_CHECK, prefs.getBoolean(Prefs.UPDATE_AUTO_CHECK, true))
            }
            val autoDeleteJson = JSONObject().apply {
                for (k in Prefs.AUTO_DELETE_KEYS) {
                    put(k, prefs.getInt(k, 0).coerceIn(0, Prefs.AUTO_DELETE_MAX_DAYS))
                }
            }
            val root = JSONObject().apply {
                put("format", 1)
                put("app", Prefs.MODULE_PKG)
                put("versionName", ver)
                put("exportedAt", System.currentTimeMillis())
                put("tweaks", tweaksJson)
                put("ui", uiJson)
                put("auto_delete", autoDeleteJson)
            }
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(root.toString(2).toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: error("unable to open output stream")
            Toast.makeText(this, Strings.configExportSuccess(vi), Toast.LENGTH_SHORT).show()
        }.onFailure { t ->
            Toast.makeText(this, Strings.configBackupError(vi, t.message), Toast.LENGTH_LONG).show()
        }
    }

    private val importConfigLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val (prefs, _) = openPrefs()
        val vi = Strings.isVietnamese(this, prefs.getString("language_mode", "system") ?: "system")
        runCatching {
            val raw = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: error("unable to read file")
            val root = JSONObject(raw)
            val tweaksJson = root.optJSONObject("tweaks") ?: error("missing tweaks object")
            val knownKeys = Prefs.TWEAKS.map { it.key }.toHashSet()
            val editor = prefs.edit()
            val tkIt = tweaksJson.keys()
            while (tkIt.hasNext()) {
                val k = tkIt.next()
                if (k in knownKeys && tweaksJson.opt(k) is Boolean) {
                    editor.putBoolean(k, tweaksJson.getBoolean(k))
                }
            }
            root.optJSONObject("ui")?.let { ui ->
                ui.optString("theme_mode").takeIf { it in setOf("system", "light", "dark") }?.let {
                    editor.putString("theme_mode", it)
                }
                ui.optString("language_mode").takeIf { it in setOf("system", "en", "vi") }?.let {
                    editor.putString("language_mode", it)
                }
                ui.optString(Prefs.UPDATE_CHANNEL)
                    .takeIf { it == Prefs.UPDATE_CHANNEL_RELEASE || it == Prefs.UPDATE_CHANNEL_BETA }
                    ?.let { editor.putString(Prefs.UPDATE_CHANNEL, it) }
                if (ui.has(Prefs.UPDATE_AUTO_CHECK) && ui.opt(Prefs.UPDATE_AUTO_CHECK) is Boolean) {
                    editor.putBoolean(Prefs.UPDATE_AUTO_CHECK, ui.getBoolean(Prefs.UPDATE_AUTO_CHECK))
                }
            }
            root.optJSONObject("auto_delete")?.let { ad ->
                for (k in Prefs.AUTO_DELETE_KEYS) {
                    if (ad.has(k) && ad.opt(k) is Number) {
                        val v = ad.optInt(k, 0).coerceIn(0, Prefs.AUTO_DELETE_MAX_DAYS)
                        editor.putInt(k, v)
                    }
                }
            }
            editor.commit()
            syncPrefsToTargets(prefs)
            configReloadTick++
            val newVi = Strings.isVietnamese(this, prefs.getString("language_mode", "system") ?: "system")
            Toast.makeText(this, Strings.configImportSuccess(newVi), Toast.LENGTH_SHORT).show()
        }.onFailure { t ->
            Toast.makeText(this, Strings.configRestoreError(vi, t.message), Toast.LENGTH_LONG).show()
        }
    }

    private fun applyLauncherIcon(prefs: SharedPreferences, alt: Boolean) {
        val defComp = ComponentName(this, "$packageName.LauncherDefault")
        val altComp = ComponentName(this, "$packageName.LauncherAlt")
        val pm = packageManager
        pm.setComponentEnabledSetting(
            defComp,
            if (alt) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP,
        )
        pm.setComponentEnabledSetting(
            altComp,
            if (alt) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        prefs.edit()
            .putBoolean(KEY_ALT_ICON, alt)
            .commit()
        updateTaskIcon(alt)
    }

    private fun updateTaskIcon(alt: Boolean) {
        runCatching {
            val iconRes = if (alt) R.mipmap.ic_launcher_alt else R.mipmap.ic_launcher
            val td = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                ActivityManager.TaskDescription.Builder()
                    .setLabel(Strings.APP_NAME)
                    .setIcon(iconRes)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                ActivityManager.TaskDescription(
                    Strings.APP_NAME,
                    getDrawable(iconRes)?.toBitmap(),
                )
            }
            setTaskDescription(td)
        }
    }

    @SuppressLint("WorldReadableFiles")
    private fun openPrefs(): Pair<SharedPreferences, Boolean> = try {
        @Suppress("DEPRECATION")
        getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE) to true
    } catch (_: SecurityException) {
        getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE) to false
    }

    private fun syncPrefsToTargets(prefs: SharedPreferences) {
        val bundle = Bundle()
        for ((k, v) in prefs.all) {
            when (v) {
                is Boolean -> bundle.putBoolean(k, v)
                is String -> bundle.putString(k, v)
                is Long -> bundle.putLong(k, v)
                is Int -> bundle.putInt(k, v)
                is Float -> bundle.putFloat(k, v)
                else -> Unit
            }
        }
        runCatching {
            val ver = packageManager.getPackageInfo(packageName, 0).versionName
            if (!ver.isNullOrEmpty()) bundle.putString(Prefs.KEY_MODULE_VERSION, ver)
        }
        for (pkg in Prefs.TARGET_APPS.keys) {
            runCatching {
                sendBroadcast(Intent(Prefs.ACTION_SYNC_PREFS).setPackage(pkg).putExtras(bundle))
            }
        }
    }

    private fun forceStopTargets(prefs: SharedPreferences, pkgs: List<String>, singleName: String?, vi: Boolean) {
        if (pkgs.isEmpty()) return
        val now = System.currentTimeMillis()
        val editor = prefs.edit()
        for (pkg in pkgs) {
            editor.putLong("kill_at_$pkg", now)
        }
        editor.commit()
        syncPrefsToTargets(prefs)
        for (pkg in pkgs) {
            runCatching {
                sendBroadcast(Intent(HookEntry.ACTION_FORCE_STOP).setPackage(pkg))
            }
        }
        val msg = if (pkgs.size == 1 && singleName != null) {
            Strings.forceStopSentOne(vi, singleName)
        } else {
            Strings.forceStopSentAll(vi, pkgs.size)
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun tabFromExtra(intent: Intent?): MainTab = when (intent?.getStringExtra(EXTRA_OPEN_TAB)) {
        TAB_UPDATES -> MainTab.UPDATES
        TAB_ABOUT -> MainTab.ABOUT
        else -> MainTab.TWEAKS
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasExtra(EXTRA_OPEN_TAB)) {
            requestedTab = tabFromExtra(intent)
        }
    }

    override fun onDestroy() {
        dlCancelled.set(true)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val (prefs, shared) = openPrefs()
        syncPrefsToTargets(prefs)

        val (installedVer, installedCode) = AppUpdater.installedVersionInfo(this)
        val initialAltIcon = prefs.getBoolean(KEY_ALT_ICON, false)
        updateTaskIcon(initialAltIcon)
        val initialTab = tabFromExtra(intent)
        val appIconBitmap = runCatching {
            packageManager.getApplicationIcon(packageName).toBitmap().asImageBitmap()
        }.getOrNull()

        val targetAppIcons: Map<String, androidx.compose.ui.graphics.ImageBitmap> = buildMap {
            val iconPx = (36 * resources.displayMetrics.density).toInt().coerceAtLeast(72)
            for (pkg in Prefs.TARGET_APPS.keys) {
                runCatching {
                    packageManager.getApplicationIcon(pkg)
                        .toBitmap(width = iconPx, height = iconPx)
                        .asImageBitmap()
                }.getOrNull()?.let { put(pkg, it) }
            }
        }

        val installedTargetApps: List<Pair<String, String>> = Prefs.TARGET_APPS.entries.mapNotNull { (pkg, name) ->
            if (runCatching { packageManager.getPackageInfo(pkg, 0) }.isSuccess) pkg to name else null
        }

        setContent {
            var altIconActive by remember { mutableStateOf(initialAltIcon) }
            val appIconBitmap = remember(altIconActive) {
                runCatching {
                    getDrawable(if (altIconActive) R.mipmap.ic_launcher_alt else R.mipmap.ic_launcher)
                        ?.toBitmap()
                        ?.asImageBitmap()
                }.getOrNull()
            }
            var themeMode by remember {
                mutableStateOf(prefs.getString("theme_mode", "system") ?: "system")
            }
            var langMode by remember {
                mutableStateOf(prefs.getString("language_mode", "system") ?: "system")
            }
            var activeChannel by remember {
                mutableStateOf(
                    prefs.getString(Prefs.UPDATE_CHANNEL, null)
                        ?: Prefs.defaultUpdateChannel(installedVer),
                )
            }
            var autoCheck by remember {
                mutableStateOf(prefs.getBoolean(Prefs.UPDATE_AUTO_CHECK, true))
            }
            LaunchedEffect(configReloadTick) {
                if (configReloadTick > 0) {
                    themeMode = prefs.getString("theme_mode", "system") ?: "system"
                    langMode = prefs.getString("language_mode", "system") ?: "system"
                    activeChannel = prefs.getString(Prefs.UPDATE_CHANNEL, null)
                        ?: Prefs.defaultUpdateChannel(installedVer)
                    autoCheck = prefs.getBoolean(Prefs.UPDATE_AUTO_CHECK, true)
                }
            }
            var currentTab by remember { mutableStateOf(initialTab) }
            LaunchedEffect(requestedTab) {
                requestedTab?.let {
                    currentTab = it
                    requestedTab = null
                }
            }

            val tweakStates = remember {
                mutableStateMapOf<String, Boolean>().apply {
                    for (t in Prefs.TWEAKS) {
                        put(t.key, prefs.getBoolean(t.key, Prefs.defaultValue(t.key)))
                    }
                }
            }
            val autoDeleteDays = remember {
                mutableStateMapOf<String, Int>().apply {
                    for (k in Prefs.AUTO_DELETE_KEYS) {
                        put(k, prefs.getInt(k, 0).coerceIn(0, Prefs.AUTO_DELETE_MAX_DAYS))
                    }
                }
            }
            LaunchedEffect(configReloadTick) {
                if (configReloadTick > 0) {
                    for (k in Prefs.AUTO_DELETE_KEYS) {
                        autoDeleteDays[k] = prefs.getInt(k, 0).coerceIn(0, Prefs.AUTO_DELETE_MAX_DAYS)
                    }
                }
            }

            var showAntiRecallDialog by remember { mutableStateOf(false) }
            var activeAutoDeleteDialogKey by remember { mutableStateOf<String?>(null) }
            var showForceStopDialog by remember { mutableStateOf(false) }
            var showThemeMenu by remember { mutableStateOf(false) }
            var seedStatusJson by remember { mutableStateOf(prefs.getString(Prefs.KEY_AR_SEED_STATUS, null)) }

            fun refreshSeedStatus() {
                runCatching {
                    sendBroadcast(Intent(Prefs.ACTION_QUERY_SEEDS).setPackage(Prefs.PKG_MESSENGER))
                }
                window.decorView.postDelayed({
                    seedStatusJson = prefs.getString(Prefs.KEY_AR_SEED_STATUS, null)
                }, 600L)
            }
            LaunchedEffect(Unit) {
                refreshSeedStatus()
            }
            DisposableEffect(prefs) {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
                    if (key == Prefs.KEY_AR_SEED_STATUS) {
                        seedStatusJson = sp.getString(Prefs.KEY_AR_SEED_STATUS, null)
                    } else if (key != null && key in Prefs.AUTO_DELETE_KEYS) {
                        autoDeleteDays[key] = sp.getInt(key, 0).coerceIn(0, Prefs.AUTO_DELETE_MAX_DAYS)
                    }
                }
                prefs.registerOnSharedPreferenceChangeListener(listener)
                onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }

            // Updater state
            var isChecking by remember { mutableStateOf(false) }
            var checkError by remember { mutableStateOf<String?>(null) }
            var cachedAllReleases by remember { mutableStateOf<List<AppUpdater.ReleaseInfo>>(emptyList()) }
            var channelReleases by remember { mutableStateOf<List<AppUpdater.ReleaseInfo>>(emptyList()) }
            var isDownloading by remember { mutableStateOf(false) }
            var dlProgress by remember { mutableFloatStateOf(0f) }
            var dlText by remember { mutableStateOf("") }
            var dlError by remember { mutableStateOf<String?>(null) }

            val vi = Strings.isVietnamese(this@SettingsActivity, langMode)
            val newestRelease = channelReleases.firstOrNull()
            val hasNewer = newestRelease != null &&
                AppUpdater.compareVersions(newestRelease.tag, installedVer) > 0

            fun runUpdateCheck(targetChannel: String = activeChannel) {
                if (isChecking) return
                isChecking = true
                checkError = null
                dlError = null
                Thread {
                    try {
                        val list = AppUpdater.fetchReleasesForChannel(targetChannel)
                        runOnUiThread {
                            if (targetChannel == Prefs.UPDATE_CHANNEL_BETA) {
                                cachedAllReleases = list
                            }
                            if (targetChannel == activeChannel) {
                                channelReleases = list
                            }
                            isChecking = false
                        }
                    } catch (t: Throwable) {
                        runOnUiThread {
                            checkError = t.message
                            isChecking = false
                        }
                    }
                }.start()
            }

            fun startDownload(rel: AppUpdater.ReleaseInfo) {
                if (!dlInFlight.compareAndSet(false, true)) return
                dlCancelled.set(false)
                isDownloading = true
                dlProgress = 0f
                dlError = null
                dlText = Strings.updateDownloading(vi, 0, "0.0", "?")
                Thread {
                    try {
                        AppUpdater.downloadApk(applicationContext, rel.apkUrl, dlCancelled) { dl, total ->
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
                            AppUpdater.installApk(this@SettingsActivity, vi)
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

            LaunchedEffect(Unit) {
                if (autoCheck) {
                    runUpdateCheck(activeChannel)
                }
            }

            BackHandler(enabled = currentTab != MainTab.TWEAKS) {
                currentTab = MainTab.TWEAKS
            }

            GsfExpressiveTheme(themeMode) {
                val cs = MaterialTheme.colorScheme
                val useRail = LocalConfiguration.current.screenWidthDp >= 600
                val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
                LaunchedEffect(currentTab) {
                    scrollBehavior.state.heightOffset = 0f
                    scrollBehavior.state.contentOffset = 0f
                }

                if (showAntiRecallDialog) {
                    AlertDialog(
                        onDismissRequest = { showAntiRecallDialog = false },
                        icon = {
                            Icon(
                                ComposeIcons.Info,
                                contentDescription = null,
                                tint = cs.primary,
                            )
                        },
                        title = { Text(Strings.antiRecallEnableDialogTitle(vi)) },
                        text = { Text(Strings.antiRecallEnableDialogMessage(vi)) },
                        confirmButton = {
                            Button(
                                onClick = { showAntiRecallDialog = false },
                                shape = CircleShape,
                            ) {
                                Text(Strings.gotIt(vi))
                            }
                        },
                    )
                }

                activeAutoDeleteDialogKey?.let { dialogKey ->
                    val currentDays = autoDeleteDays[dialogKey] ?: 0
                    val isRecalledMedia = dialogKey == Prefs.MESSENGER_ANTI_RECALL_AUTO_DELETE_DAYS
                    AutoDeleteDaysDialog(
                        vi = vi,
                        title = if (isRecalledMedia) {
                            Strings.antiRecallAutoDeleteTitle(vi)
                        } else {
                            Strings.vaultAutoDeleteTitle(vi)
                        },
                        description = if (isRecalledMedia) {
                            Strings.antiRecallAutoDeleteDialogDesc(vi)
                        } else {
                            Strings.vaultAutoDeleteDesc(vi)
                        },
                        currentDays = currentDays,
                        onDismiss = { activeAutoDeleteDialogKey = null },
                        onSaveDays = { days ->
                            val clamped = days.coerceIn(0, Prefs.AUTO_DELETE_MAX_DAYS)
                            autoDeleteDays[dialogKey] = clamped
                            prefs.edit().putInt(dialogKey, clamped).commit()
                            syncPrefsToTargets(prefs)
                            activeAutoDeleteDialogKey = null
                        },
                    )
                }

                if (showForceStopDialog) {
                    AlertDialog(
                        onDismissRequest = { showForceStopDialog = false },
                        icon = {
                            Icon(
                                ComposeIcons.PowerSettingsNew,
                                contentDescription = null,
                                tint = cs.error,
                            )
                        },
                        title = { Text(Strings.forceStopDialogTitle(vi)) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    Strings.forceStopDialogDesc(vi),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for ((pkg, name) in installedTargetApps) {
                                        val fallbackIcon = when (pkg) {
                                            Prefs.PKG_FACEBOOK -> ComposeIcons.Forum
                                            Prefs.PKG_MESSENGER -> ComposeIcons.Chat
                                            Prefs.PKG_INSTAGRAM -> ComposeIcons.PhotoCamera
                                            else -> ComposeIcons.Extension
                                        }
                                        val bmp = targetAppIcons[pkg]
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = cs.surfaceContainerHigh,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .clickable {
                                                    showForceStopDialog = false
                                                    forceStopTargets(prefs, listOf(pkg), name, vi)
                                                },
                                        ) {
                                            Row(
                                                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                if (bmp != null) {
                                                    Image(
                                                        bitmap = bmp,
                                                        contentDescription = null,
                                                        modifier = Modifier
                                                            .size(32.dp)
                                                            .clip(RoundedCornerShape(8.dp)),
                                                    )
                                                } else {
                                                    Surface(
                                                        shape = RoundedCornerShape(8.dp),
                                                        color = cs.primaryContainer,
                                                        modifier = Modifier.size(32.dp),
                                                    ) {
                                                        Box(contentAlignment = Alignment.Center) {
                                                            Icon(
                                                                fallbackIcon,
                                                                null,
                                                                tint = cs.onPrimaryContainer,
                                                                modifier = Modifier.size(18.dp),
                                                            )
                                                        }
                                                    }
                                                }
                                                Text(
                                                    name,
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                Icon(
                                                    ComposeIcons.PowerSettingsNew,
                                                    null,
                                                    tint = cs.error,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            if (installedTargetApps.size > 1) {
                                Button(
                                    onClick = {
                                        showForceStopDialog = false
                                        forceStopTargets(prefs, installedTargetApps.map { it.first }, null, vi)
                                    },
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = cs.errorContainer,
                                        contentColor = cs.onErrorContainer,
                                    ),
                                ) {
                                    Text(Strings.forceStopAll(vi))
                                }
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showForceStopDialog = false }) {
                                Text(Strings.cancel(vi))
                            }
                        },
                    )
                }

                val tabs = listOf(MainTab.TWEAKS, MainTab.UPDATES, MainTab.ABOUT)
                fun tabLabel(t: MainTab) = when (t) {
                    MainTab.TWEAKS -> Strings.navTweaks(vi)
                    MainTab.UPDATES -> Strings.navUpdates(vi)
                    MainTab.ABOUT -> Strings.navAbout(vi)
                }
                fun tabTitle(t: MainTab) = when (t) {
                    MainTab.TWEAKS -> Strings.APP_NAME
                    MainTab.UPDATES -> Strings.navUpdates(vi)
                    MainTab.ABOUT -> Strings.navAbout(vi)
                }
                fun tabIcon(t: MainTab, selected: Boolean): ImageVector = when (t) {
                    MainTab.TWEAKS -> if (selected) ComposeIcons.Tune else ComposeIcons.TuneOutlined
                    MainTab.UPDATES -> if (selected) ComposeIcons.SystemUpdate else ComposeIcons.SystemUpdateOutlined
                    MainTab.ABOUT -> if (selected) ComposeIcons.Info else ComposeIcons.InfoOutlined
                }

                Row(Modifier.fillMaxSize()) {
                    if (useRail) {
                        NavigationRail(Modifier.fillMaxHeight()) {
                            Spacer(Modifier.height(12.dp))
                            tabs.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    icon = {
                                        if (tab == MainTab.UPDATES && hasNewer) {
                                            BadgedBox(badge = { Badge() }) {
                                                Icon(tabIcon(tab, selected), tabLabel(tab))
                                            }
                                        } else {
                                            Icon(tabIcon(tab, selected), tabLabel(tab))
                                        }
                                    },
                                    label = {
                                        Text(
                                            tabLabel(tab),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }

                    Scaffold(
                        modifier = Modifier
                            .weight(1f)
                            .nestedScroll(scrollBehavior.nestedScrollConnection),
                        containerColor = cs.surface,
                        floatingActionButton = {
                            if (currentTab == MainTab.TWEAKS && installedTargetApps.isNotEmpty()) {
                                ExtendedFloatingActionButton(
                                    onClick = { showForceStopDialog = true },
                                    icon = { Icon(ComposeIcons.PowerSettingsNew, null) },
                                    text = { Text(Strings.forceStopButton(vi)) },
                                    containerColor = cs.errorContainer,
                                    contentColor = cs.onErrorContainer,
                                )
                            }
                        },
                        topBar = {
                            LargeTopAppBar(
                                title = {
                                    Text(
                                        tabTitle(currentTab),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontWeight = FontWeight.Bold,
                                    )
                                },
                                actions = {
                                    if (currentTab == MainTab.TWEAKS) {
                                        Box {
                                            IconButton(onClick = { showThemeMenu = true }) {
                                                Icon(ComposeIcons.Palette, Strings.themeLabel(vi))
                                            }
                                            DropdownMenu(
                                                expanded = showThemeMenu,
                                                onDismissRequest = { showThemeMenu = false },
                                            ) {
                                                val themes = listOf(
                                                    "system" to Strings.system(vi),
                                                    "light" to Strings.themeLight(vi),
                                                    "dark" to Strings.themeDark(vi),
                                                )
                                                themes.forEach { (mode, label) ->
                                                    val selected = themeMode == mode
                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(
                                                                label,
                                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                                            )
                                                        },
                                                        trailingIcon = if (selected) {
                                                            {
                                                                Icon(
                                                                    ComposeIcons.CheckCircle,
                                                                    null,
                                                                    tint = cs.primary,
                                                                    modifier = Modifier.size(18.dp),
                                                                )
                                                            }
                                                        } else null,
                                                        onClick = {
                                                            themeMode = mode
                                                            prefs.edit().putString("theme_mode", mode).commit()
                                                            syncPrefsToTargets(prefs)
                                                            showThemeMenu = false
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (currentTab == MainTab.UPDATES) {
                                        IconButton(
                                            onClick = { runUpdateCheck(activeChannel) },
                                            enabled = !isChecking,
                                        ) {
                                            Icon(ComposeIcons.Refresh, Strings.updateCheckAgain(vi))
                                        }
                                    }
                                },
                                colors = TopAppBarDefaults.topAppBarColors(
                                    containerColor = cs.surface,
                                    scrolledContainerColor = cs.surfaceContainer,
                                ),
                                scrollBehavior = scrollBehavior,
                            )
                        },
                        bottomBar = {
                            if (!useRail) {
                                NavigationBar {
                                    tabs.forEach { tab ->
                                        val selected = currentTab == tab
                                        NavigationBarItem(
                                            selected = selected,
                                            onClick = { currentTab = tab },
                                            icon = {
                                                if (tab == MainTab.UPDATES && hasNewer) {
                                                    BadgedBox(badge = { Badge() }) {
                                                        Icon(tabIcon(tab, selected), tabLabel(tab))
                                                    }
                                                } else {
                                                    Icon(tabIcon(tab, selected), tabLabel(tab))
                                                }
                                            },
                                            label = {
                                                Text(
                                                    tabLabel(tab),
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        },
                    ) { innerPadding ->
                        Box(
                            Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                        ) {
                            Crossfade(targetState = currentTab, label = "tab_fade") { tab ->
                                when (tab) {
                                    MainTab.TWEAKS -> TweaksTabContent(
                                        vi = vi,
                                        shared = shared,
                                        installedVer = installedVer,
                                        installedCode = installedCode,
                                        appIcon = appIconBitmap,
                                        appIcons = targetAppIcons,
                                        updateTag = if (hasNewer) newestRelease?.tag else null,
                                        onOpenUpdates = { currentTab = MainTab.UPDATES },
                                        tweakStates = tweakStates,
                                        autoDeleteDays = autoDeleteDays,
                                        seedStatusJson = seedStatusJson,
                                        onRefreshSeeds = { refreshSeedStatus() },
                                        onOpenAutoDeleteDialog = { key -> activeAutoDeleteDialogKey = key },
                                        onDisableAutoDelete = { key ->
                                            autoDeleteDays[key] = 0
                                            prefs.edit().putInt(key, 0).commit()
                                            syncPrefsToTargets(prefs)
                                        },
                                        onToggle = { key, on ->
                                            tweakStates[key] = on
                                            prefs.edit().putBoolean(key, on).commit()
                                            syncPrefsToTargets(prefs)
                                            if (key == Prefs.MESSENGER_ANTI_RECALL && on) {
                                                showAntiRecallDialog = true
                                            }
                                        },
                                    )

                                    MainTab.UPDATES -> UpdatesTabContent(
                                        vi = vi,
                                        installedVer = installedVer,
                                        installedCode = installedCode,
                                        activeChannel = activeChannel,
                                        autoCheck = autoCheck,
                                        isChecking = isChecking,
                                        checkError = checkError,
                                        releases = channelReleases,
                                        isDownloading = isDownloading,
                                        dlProgress = dlProgress,
                                        dlText = dlText,
                                        dlError = dlError,
                                        onChannelChange = { ch ->
                                            activeChannel = ch
                                            prefs.edit().putString(Prefs.UPDATE_CHANNEL, ch).commit()
                                            syncPrefsToTargets(prefs)
                                            val cached = cachedAllReleases
                                            if (cached.isNotEmpty()) {
                                                val filtered = if (ch == Prefs.UPDATE_CHANNEL_BETA) {
                                                    cached
                                                } else {
                                                    cached.filter { !it.isPreRelease }
                                                }
                                                if (filtered.isNotEmpty()) {
                                                    channelReleases = filtered
                                                } else {
                                                    runUpdateCheck(ch)
                                                }
                                            } else {
                                                runUpdateCheck(ch)
                                            }
                                        },
                                        onAutoCheckChange = { on ->
                                            autoCheck = on
                                            prefs.edit().putBoolean(Prefs.UPDATE_AUTO_CHECK, on).commit()
                                            syncPrefsToTargets(prefs)
                                        },
                                        onCheckNow = { runUpdateCheck(activeChannel) },
                                        onDownloadLatest = { rel -> startDownload(rel) },
                                        onCancelDownload = { dlCancelled.set(true) },
                                        onOpenChangelog = { rel, isLatest ->
                                            startActivity(
                                                Intent(this@SettingsActivity, ChangelogActivity::class.java).apply {
                                                    putExtra(ChangelogActivity.EXTRA_TAG, rel.tag)
                                                    putExtra(ChangelogActivity.EXTRA_DATE, rel.updated)
                                                    putExtra(ChangelogActivity.EXTRA_NOTES_HTML, rel.notesHtml)
                                                    putExtra(ChangelogActivity.EXTRA_APK_URL, rel.apkUrl)
                                                    putExtra(ChangelogActivity.EXTRA_PAGE_URL, rel.pageUrl)
                                                    putExtra(ChangelogActivity.EXTRA_IS_PRE, rel.isPreRelease)
                                                    putExtra(ChangelogActivity.EXTRA_IS_LATEST, isLatest)
                                                },
                                            )
                                        },
                                        onOpenUrl = { url ->
                                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                        },
                                    )

                                    MainTab.ABOUT -> AboutTabContent(
                                        vi = vi,
                                        shared = shared,
                                        installedVer = installedVer,
                                        installedCode = installedCode,
                                        appIcon = appIconBitmap,
                                        themeMode = themeMode,
                                        langMode = langMode,
                                        onThemeChange = { mode ->
                                            themeMode = mode
                                            prefs.edit().putString("theme_mode", mode).commit()
                                            syncPrefsToTargets(prefs)
                                        },
                                        onLangChange = { mode ->
                                            langMode = mode
                                            prefs.edit().putString("language_mode", mode).commit()
                                            syncPrefsToTargets(prefs)
                                        },
                                        onOpenUrl = { url ->
                                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                        },
                                        onExportConfig = {
                                            exportConfigLauncher.launch("groupstickerfix-config.json")
                                        },
                                        onImportConfig = {
                                            importConfigLauncher.launch(arrayOf("application/json", "*/*"))
                                        },
                                        onToggleAltIcon = {
                                            val next = !altIconActive
                                            runCatching {
                                                applyLauncherIcon(prefs, alt = next)
                                                altIconActive = next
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
    }
}

@Composable
private fun TweaksTabContent(
    vi: Boolean,
    shared: Boolean,
    installedVer: String,
    installedCode: Long,
    appIcon: androidx.compose.ui.graphics.ImageBitmap?,
    appIcons: Map<String, androidx.compose.ui.graphics.ImageBitmap>,
    updateTag: String?,
    onOpenUpdates: () -> Unit,
    tweakStates: Map<String, Boolean>,
    autoDeleteDays: Map<String, Int>,
    seedStatusJson: String?,
    onRefreshSeeds: () -> Unit,
    onOpenAutoDeleteDialog: (String) -> Unit,
    onDisableAutoDelete: (String) -> Unit,
    onToggle: (String, Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val groups = remember { Prefs.TWEAKS.groupBy { it.targetPkg } }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "hero") {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = cs.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (appIcon != null) {
                        Image(
                            bitmap = appIcon,
                            contentDescription = Strings.APP_NAME,
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(16.dp)),
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "v$installedVer ($installedCode)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        StatusChip(
                            text = if (shared) Strings.statusLsposedActive(vi) else Strings.statusLsposedInactive(vi),
                            icon = if (shared) ComposeIcons.Verified else ComposeIcons.ErrorOutline,
                            bg = if (shared) cs.tertiaryContainer else cs.errorContainer,
                            fg = if (shared) cs.onTertiaryContainer else cs.onErrorContainer,
                        )
                    }
                }
            }
        }

        if (updateTag != null) {
            item(key = "update_banner") {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = cs.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(ComposeIcons.AutoAwesome, null, tint = cs.onPrimaryContainer)
                        Text(
                            Strings.updateAvailable(vi, updateTag),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onPrimaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = onOpenUpdates,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(Strings.updateBannerAction(vi))
                        }
                    }
                }
            }
        }

        for ((pkg, tweaks) in groups) {
            item(key = "app_$pkg") {
                val appName = Prefs.TARGET_APPS[pkg] ?: pkg
                val activeCount = tweaks.count {
                    val parent = Prefs.requiredParent(it.key)
                    val parentOn = parent == null || (tweakStates[parent] ?: Prefs.defaultValue(parent))
                    parentOn && (tweakStates[it.key] ?: Prefs.defaultValue(it.key))
                }
                val icon = when (pkg) {
                    Prefs.PKG_FACEBOOK -> ComposeIcons.Forum
                    Prefs.PKG_MESSENGER -> ComposeIcons.Chat
                    Prefs.PKG_INSTAGRAM -> ComposeIcons.PhotoCamera
                    else -> ComposeIcons.Extension
                }
                SettingsCard(
                    icon = icon,
                    title = appName,
                    trailingPill = "$activeCount/${tweaks.size}",
                    iconBitmap = appIcons[pkg],
                ) {
                    tweaks.forEachIndexed { idx, t ->
                        if (idx > 0) {
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                        }
                        val checked = tweakStates[t.key] ?: Prefs.defaultValue(t.key)
                        val parentKey = Prefs.requiredParent(t.key)
                        val parentEnabled = parentKey == null || (tweakStates[parentKey] ?: Prefs.defaultValue(parentKey))
                        SwitchRow(
                            title = Strings.tweakTitle(t.key, vi),
                            sub = Strings.tweakSummary(t.key, vi),
                            checked = checked,
                            enabled = parentEnabled,
                            onChange = { onToggle(t.key, it) },
                        )
                        if (t.key == Prefs.MESSENGER_ANTI_RECALL && checked) {
                            AntiRecallSeedPanel(
                                vi = vi,
                                seedStatusJson = seedStatusJson,
                                onRefresh = onRefreshSeeds,
                            )
                        }
                        if (t.key == Prefs.MESSENGER_ANTI_RECALL_SKIP_OWN) {
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                            val arOn = tweakStates[Prefs.MESSENGER_ANTI_RECALL] ?: Prefs.defaultValue(Prefs.MESSENGER_ANTI_RECALL)
                            val days = autoDeleteDays[Prefs.MESSENGER_ANTI_RECALL_AUTO_DELETE_DAYS] ?: 0
                            AutoDeleteSwitchRow(
                                title = Strings.antiRecallAutoDeleteTitle(vi),
                                sub = if (days > 0) {
                                    Strings.antiRecallAutoDeleteSummaryOn(vi, days)
                                } else {
                                    Strings.antiRecallAutoDeleteSummaryOff(vi)
                                },
                                days = days,
                                enabled = arOn,
                                onOpenDialog = { onOpenAutoDeleteDialog(Prefs.MESSENGER_ANTI_RECALL_AUTO_DELETE_DAYS) },
                                onToggleOff = { onDisableAutoDelete(Prefs.MESSENGER_ANTI_RECALL_AUTO_DELETE_DAYS) },
                            )
                        }
                        if (t.key == Prefs.MESSENGER_INSTANTS_VAULT) {
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                            val days = autoDeleteDays[Prefs.MESSENGER_INSTANTS_AUTO_DELETE_DAYS] ?: 0
                            AutoDeleteSwitchRow(
                                title = Strings.instantsAutoDeleteTitle(vi),
                                sub = if (days > 0) {
                                    Strings.instantsAutoDeleteSummaryOn(vi, days)
                                } else {
                                    Strings.instantsAutoDeleteSummaryOff(vi)
                                },
                                days = days,
                                enabled = checked,
                                onOpenDialog = { onOpenAutoDeleteDialog(Prefs.MESSENGER_INSTANTS_AUTO_DELETE_DAYS) },
                                onToggleOff = { onDisableAutoDelete(Prefs.MESSENGER_INSTANTS_AUTO_DELETE_DAYS) },
                            )
                        }
                        if (t.key == Prefs.INSTAGRAM_INSTANTS_VAULT) {
                            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                            val days = autoDeleteDays[Prefs.INSTAGRAM_INSTANTS_AUTO_DELETE_DAYS] ?: 0
                            AutoDeleteSwitchRow(
                                title = Strings.instantsAutoDeleteTitle(vi),
                                sub = if (days > 0) {
                                    Strings.instantsAutoDeleteSummaryOn(vi, days)
                                } else {
                                    Strings.instantsAutoDeleteSummaryOff(vi)
                                },
                                days = days,
                                enabled = checked,
                                onOpenDialog = { onOpenAutoDeleteDialog(Prefs.INSTAGRAM_INSTANTS_AUTO_DELETE_DAYS) },
                                onToggleOff = { onDisableAutoDelete(Prefs.INSTAGRAM_INSTANTS_AUTO_DELETE_DAYS) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AntiRecallSeedPanel(
    vi: Boolean,
    seedStatusJson: String?,
    onRefresh: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val seedMap: Map<String, Boolean>? = remember(seedStatusJson) {
        if (seedStatusJson.isNullOrBlank()) null
        else runCatching {
            val obj = org.json.JSONObject(seedStatusJson).optJSONObject("seeds") ?: return@runCatching null
            buildMap<String, Boolean> {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    put(k, obj.optBoolean(k, false))
                }
            }
        }.getOrNull()
    }
    val itemKeys = listOf("pump", "photo", "video", "doc", "sticker", "gif")
    val seededCount = seedMap?.let { m ->
        itemKeys.sumOf { k ->
            (if (m["${k}_e2ee"] == true) 1 else 0) + (if (m["${k}_open"] == true) 1 else 0)
        }
    } ?: 0
    var expanded by remember(seededCount) { mutableStateOf(seededCount < 12) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cs.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    Strings.seedPanelTitle(vi),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = CircleShape,
                    color = if (seededCount == 12) cs.tertiaryContainer else cs.surfaceContainerHighest,
                ) {
                    Text(
                        "$seededCount/12",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (seededCount == 12) cs.onTertiaryContainer else cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        ComposeIcons.Refresh,
                        Strings.updateCheckAgain(vi),
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (expanded) {
                if (seedMap == null) {
                    Text(
                        Strings.seedPanelNotSynced(vi),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                } else {
                    SeedGroupChips(Strings.seedGroupE2ee(vi), "e2ee", itemKeys, seedMap, vi)
                    SeedGroupChips(Strings.seedGroupOpen(vi), "open", itemKeys, seedMap, vi)
                    Text(
                        Strings.seedPanelHint(vi),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SeedGroupChips(
    title: String,
    suffix: String,
    itemKeys: List<String>,
    seedMap: Map<String, Boolean>,
    vi: Boolean,
) {
    val cs = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        itemKeys.chunked(3).forEach { rowKeys ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowKeys.forEach { k ->
                    val ok = seedMap["${k}_$suffix"] == true
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (ok) cs.primaryContainer else cs.surfaceContainerHigh,
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                (if (ok) "✓ " else "") + Strings.seedItemLabel(k, vi),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (ok) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (ok) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdatesTabContent(
    vi: Boolean,
    installedVer: String,
    installedCode: Long,
    activeChannel: String,
    autoCheck: Boolean,
    isChecking: Boolean,
    checkError: String?,
    releases: List<AppUpdater.ReleaseInfo>,
    isDownloading: Boolean,
    dlProgress: Float,
    dlText: String,
    dlError: String?,
    onChannelChange: (String) -> Unit,
    onAutoCheckChange: (Boolean) -> Unit,
    onCheckNow: () -> Unit,
    onDownloadLatest: (AppUpdater.ReleaseInfo) -> Unit,
    onCancelDownload: () -> Unit,
    onOpenChangelog: (AppUpdater.ReleaseInfo, Boolean) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val newest = releases.firstOrNull()
    val isNewer = newest != null && AppUpdater.compareVersions(newest.tag, installedVer) > 0
    val channelLabel = if (activeChannel == Prefs.UPDATE_CHANNEL_BETA) {
        Strings.updateChannelBeta(vi)
    } else {
        Strings.updateChannelRelease(vi)
    }

    PullToRefreshBox(
        isRefreshing = isChecking,
        onRefresh = onCheckNow,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "update_hero") {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = if (isNewer) cs.primaryContainer else cs.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            when {
                                isChecking -> LoadingIndicator(modifier = Modifier.size(48.dp))
                                isNewer -> Surface(
                                    shape = CircleShape,
                                    color = cs.primary,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(ComposeIcons.SystemUpdate, null, tint = cs.onPrimary)
                                    }
                                }
                                checkError != null -> Surface(
                                    shape = CircleShape,
                                    color = cs.errorContainer,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(ComposeIcons.ErrorOutline, null, tint = cs.onErrorContainer)
                                    }
                                }
                                else -> Surface(
                                    shape = CircleShape,
                                    color = cs.secondaryContainer,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(ComposeIcons.CheckCircle, null, tint = cs.onSecondaryContainer)
                                    }
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = when {
                                        isChecking -> Strings.updateChecking(vi)
                                        checkError != null -> Strings.updateCheckFailedTitle(vi)
                                        isNewer -> Strings.updateAvailable(vi, newest!!.tag)
                                        else -> Strings.updateUpToDateHeadline(vi)
                                    },
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isNewer) cs.onPrimaryContainer else cs.onSurface,
                                )
                                Text(
                                    text = when {
                                        isNewer -> "v$installedVer → ${newest!!.tag} · $channelLabel"
                                        else -> Strings.updateUpToDateSub(vi, installedVer, channelLabel) + " ($installedCode)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isNewer) {
                                        cs.onPrimaryContainer.copy(alpha = 0.85f)
                                    } else {
                                        cs.onSurfaceVariant
                                    },
                                )
                            }
                        }

                        if (isDownloading) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                    color = if (isNewer) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                )
                            }
                        }

                        val bannerErr = dlError ?: checkError
                        if (bannerErr != null) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = cs.errorContainer,
                            ) {
                                Text(
                                    Strings.updateDownloadFailed(vi, bannerErr),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onErrorContainer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isNewer) {
                                Button(
                                    onClick = { onDownloadLatest(newest!!) },
                                    enabled = !isDownloading,
                                    shape = CircleShape,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        Strings.updateDownloadInstallFull(vi),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (isDownloading) {
                                    OutlinedButton(onClick = onCancelDownload, shape = CircleShape) {
                                        Text(Strings.cancel(vi), maxLines = 1, softWrap = false)
                                    }
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = onCheckNow,
                                    enabled = !isChecking,
                                    shape = CircleShape,
                                ) {
                                    Icon(ComposeIcons.Refresh, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        Strings.updateCheckAgain(vi),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "update_prefs") {
                SettingsCard(ComposeIcons.Autorenew, Strings.updatePrefsSection(vi)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            Strings.updateChannelTitle(vi),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            Strings.updateChannelSummary(vi),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        val channels = listOf(
                            Prefs.UPDATE_CHANNEL_RELEASE to Strings.updateChannelRelease(vi),
                            Prefs.UPDATE_CHANNEL_BETA to Strings.updateChannelBeta(vi),
                        )
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            channels.forEachIndexed { idx, (ch, label) ->
                                SegmentedButton(
                                    selected = activeChannel == ch,
                                    onClick = { onChannelChange(ch) },
                                    shape = SegmentedButtonDefaults.itemShape(idx, channels.size),
                                ) {
                                    Text(
                                        label,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
                    SwitchRow(
                        leadingIcon = ComposeIcons.RocketLaunch,
                        title = Strings.updateAutoCheckTitle(vi),
                        sub = Strings.updateAutoCheckSummary(vi),
                        checked = autoCheck,
                        onChange = onAutoCheckChange,
                    )
                }
            }

            item(key = "all_releases") {
                SettingsCard(ComposeIcons.NewReleases, Strings.updateAllReleases(vi)) {
                    if (releases.isEmpty()) {
                        Text(
                            if (activeChannel == Prefs.UPDATE_CHANNEL_RELEASE) {
                                Strings.updateNoStableReleases(vi)
                            } else {
                                Strings.updateNoReleases(vi)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    } else {
                        releases.forEachIndexed { idx, rel ->
                            if (idx > 0) {
                                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
                            }
                            val cmp = AppUpdater.compareVersions(rel.tag, installedVer)
                            val isLatest = idx == 0
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { onOpenChangelog(rel, isLatest) }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            rel.tag,
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.Medium,
                                            color = cs.onSurface,
                                        )
                                        val pillLabel = when {
                                            cmp == 0 -> Strings.updateInstalledBadge(vi)
                                            isLatest -> Strings.updateLatestBadge(vi)
                                            rel.isPreRelease -> Strings.updatePreReleaseBadge(vi)
                                            else -> null
                                        }
                                        if (pillLabel != null) {
                                            Surface(
                                                shape = CircleShape,
                                                color = if (cmp == 0) cs.tertiaryContainer else cs.secondaryContainer,
                                            ) {
                                                Text(
                                                    pillLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Medium,
                                                    color = if (cmp == 0) cs.onTertiaryContainer else cs.onSecondaryContainer,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    if (rel.updated.isNotEmpty()) {
                                        Text(
                                            rel.updated,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                }
                                Icon(
                                    ComposeIcons.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant,
                                )
                            }
                        }
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onOpenUrl(AppUpdater.RELEASES_URL) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                Strings.updateViewOlderGithub(vi),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = cs.primary,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                ComposeIcons.OpenInNew,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutTabContent(
    vi: Boolean,
    shared: Boolean,
    installedVer: String,
    installedCode: Long,
    appIcon: androidx.compose.ui.graphics.ImageBitmap?,
    themeMode: String,
    langMode: String,
    onThemeChange: (String) -> Unit,
    onLangChange: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onExportConfig: () -> Unit,
    onImportConfig: () -> Unit,
    onToggleAltIcon: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "about_hero") {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = cs.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    var iconPressed by remember { mutableStateOf(false) }
                    var iconTapCount by remember { mutableIntStateOf(0) }
                    var lastIconTapMs by remember { mutableLongStateOf(0L) }
                    val iconScale by animateFloatAsState(
                        targetValue = if (iconPressed) 0.86f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "hero_icon_scale",
                    )
                    if (appIcon != null) {
                        Image(
                            bitmap = appIcon,
                            contentDescription = Strings.APP_NAME,
                            modifier = Modifier
                                .size(76.dp)
                                .graphicsLayer(scaleX = iconScale, scaleY = iconScale)
                                .clip(RoundedCornerShape(22.dp))
                                .pointerInput(Unit) {
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false)
                                        iconPressed = true
                                        val up = waitForUpOrCancellation()
                                        iconPressed = false
                                        if (up != null) {
                                            val now = System.currentTimeMillis()
                                            iconTapCount = if (now - lastIconTapMs <= 1200L) iconTapCount + 1 else 1
                                            lastIconTapMs = now
                                            if (iconTapCount >= 10) {
                                                iconTapCount = 0
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onToggleAltIcon()
                                            }
                                        }
                                    }
                                },
                        )
                    }
                    Text(
                        Strings.APP_NAME,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(shape = CircleShape, color = cs.secondaryContainer) {
                            Text(
                                "v$installedVer ($installedCode)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = if (shared) cs.tertiaryContainer else cs.errorContainer,
                        ) {
                            Text(
                                if (shared) "LSPosed" else "Inactive",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (shared) cs.onTertiaryContainer else cs.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Text(
                        Strings.aboutTagline(vi),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        item(key = "appearance") {
            SettingsCard(ComposeIcons.Palette, Strings.aboutAppearance(vi)) {
                Text(
                    Strings.themeLabel(vi),
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.onSurfaceVariant,
                )
                val themes = listOf(
                    "system" to Strings.system(vi),
                    "light" to Strings.themeLight(vi),
                    "dark" to Strings.themeDark(vi),
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    themes.forEachIndexed { idx, (mode, label) ->
                        SegmentedButton(
                            selected = themeMode == mode,
                            onClick = { onThemeChange(mode) },
                            shape = SegmentedButtonDefaults.itemShape(idx, themes.size),
                        ) {
                            Text(
                                label,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(ComposeIcons.Language, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    Text(
                        Strings.languageLabel(vi),
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.onSurfaceVariant,
                    )
                }
                val langs = listOf(
                    "system" to Strings.system(vi),
                    "en" to Strings.LANG_ENGLISH,
                    "vi" to Strings.LANG_VIETNAMESE,
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    langs.forEachIndexed { idx, (mode, label) ->
                        SegmentedButton(
                            selected = langMode == mode,
                            onClick = { onLangChange(mode) },
                            shape = SegmentedButtonDefaults.itemShape(idx, langs.size),
                        ) {
                            Text(
                                label,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        item(key = "config_backup") {
            SettingsCard(ComposeIcons.Tune, Strings.configBackupTitle(vi)) {
                Text(
                    Strings.configBackupSubtitle(vi),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = onExportConfig,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(ComposeIcons.OpenInNew, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            Strings.configExportBtn(vi),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = onImportConfig,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(ComposeIcons.SystemUpdate, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            Strings.configImportBtn(vi),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        item(key = "links") {
            SettingsCard(ComposeIcons.MenuBook, Strings.aboutLinksSection(vi)) {
                val links = listOf(
                    Triple(Strings.aboutGithubRepo(vi), Strings.aboutGithubRepoSub(vi), AppUpdater.REPO_URL),
                    Triple(Strings.aboutReadme(vi), Strings.aboutReadmeSub(vi), AppUpdater.README_URL),
                    Triple(Strings.aboutTutorial(vi), Strings.aboutTutorialSub(vi), AppUpdater.TUTORIAL_URL),
                    Triple(Strings.aboutReleases(vi), Strings.aboutReleasesSub(vi), AppUpdater.RELEASES_URL),
                )
                links.forEachIndexed { idx, (title, sub, url) ->
                    if (idx > 0) {
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.35f))
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onOpenUrl(url) }
                            .padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                title,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = cs.onSurface,
                            )
                            Text(
                                sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Icon(
                            ComposeIcons.OpenInNew,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        item(key = "credits") {
            SettingsCard(ComposeIcons.Shield, Strings.aboutCreditsSection(vi)) {
                Text(
                    Strings.aboutCreditsBody(vi),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(
    icon: ImageVector,
    title: String,
    trailingPill: String? = null,
    iconBitmap: androidx.compose.ui.graphics.ImageBitmap? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = cs.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (iconBitmap != null) {
                    Image(
                        bitmap = iconBitmap,
                        contentDescription = null,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                } else {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = cs.primaryContainer,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                icon,
                                null,
                                tint = cs.onPrimaryContainer,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (trailingPill != null) {
                    Surface(shape = CircleShape, color = cs.surfaceContainerHigh) {
                        Text(
                            trailingPill,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            content()
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    sub: String,
    checked: Boolean,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    onChange: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled) { onChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, null, tint = cs.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun AutoDeleteSwitchRow(
    title: String,
    sub: String,
    days: Int,
    enabled: Boolean,
    onOpenDialog: () -> Unit,
    onToggleOff: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isActive = days > 0
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled) { onOpenDialog() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        Switch(
            checked = isActive,
            enabled = enabled,
            onCheckedChange = { turnOn ->
                if (turnOn) onOpenDialog() else onToggleOff()
            },
        )
    }
}

@Composable
private fun AutoDeleteDaysDialog(
    vi: Boolean,
    title: String,
    description: String,
    currentDays: Int,
    onDismiss: () -> Unit,
    onSaveDays: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var textValue by remember(currentDays) {
        mutableStateOf(if (currentDays > 0) currentDays.toString() else "7")
    }
    var showError by remember { mutableStateOf(false) }
    val parsedDays = textValue.trim().toIntOrNull()
    val validDays = parsedDays != null && parsedDays in 1..Prefs.AUTO_DELETE_MAX_DAYS

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                ComposeIcons.Schedule,
                contentDescription = null,
                tint = cs.primary,
            )
        },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Prefs.AUTO_DELETE_PRESET_DAYS.chunked(3).forEach { rowPresets ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowPresets.forEach { preset ->
                                val selected = parsedDays == preset
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            textValue = preset.toString()
                                            showError = false
                                        },
                                ) {
                                    Text(
                                        Strings.autoDeleteDaysShort(vi, preset),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = textValue,
                    onValueChange = { raw ->
                        textValue = raw.filter { it.isDigit() }.take(4)
                        showError = false
                    },
                    label = { Text(Strings.autoDeleteCustomLabel(vi)) },
                    placeholder = { Text(Strings.autoDeleteCustomHint(vi)) },
                    singleLine = true,
                    isError = showError,
                    supportingText = if (showError) {
                        { Text(Strings.autoDeleteInvalidDays(vi)) }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (validDays && parsedDays != null) {
                        onSaveDays(parsedDays)
                    } else {
                        showError = true
                    }
                },
                shape = CircleShape,
            ) {
                Text(Strings.save(vi))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (currentDays > 0) {
                    TextButton(onClick = { onSaveDays(0) }) {
                        Text(Strings.turnOff(vi), color = cs.error)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(Strings.cancel(vi))
                }
            }
        },
    )
}

@Composable
private fun StatusChip(text: String, icon: ImageVector, bg: Color, fg: Color) {
    Surface(shape = CircleShape, color = bg) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(14.dp))
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
