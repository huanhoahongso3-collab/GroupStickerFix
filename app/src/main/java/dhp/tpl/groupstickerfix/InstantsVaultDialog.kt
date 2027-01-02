package dhp.tpl.groupstickerfix

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * In-App Material 3 Expressive Mod Vault UI: 3-column rounded-card grid of archived Instants
 * (even if watched, expired, or deleted), with person filter, Export Person / Export All,
 * and a full-screen viewer with floating tonal controls.
 */
object InstantsVaultDialog {
    private const val TAG_THUMB_ID = 0x47530002
    private const val TAG_AVATAR_KEY = 0x47530003
    private val thumbExec = Executors.newFixedThreadPool(3)
    private val thumbCache = LruCache<String, Bitmap>(128)
    private val avatarCache = LruCache<String, Bitmap>(128)
    private val missingAvatars = java.util.Collections.synchronizedSet(HashSet<String>())
    private val inFlightAvatars = java.util.Collections.synchronizedSet(HashSet<String>())
    private val inFlightThumbs = java.util.Collections.synchronizedSet(HashSet<String>())
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var pendingRestoreOnDone: ((Int) -> Unit)? = null

    fun handleRestoreZipResult(ctx: Context, uri: Uri) {
        val cb = pendingRestoreOnDone
        InstantsVault.importBackupZip(ctx.applicationContext, uri) { count ->
            cb?.invoke(count)
        }
    }

    private fun findActivity(ctx: Context?): android.app.Activity? {
        var c = ctx
        while (c is android.content.ContextWrapper) {
            if (c is android.app.Activity) return c
            c = c.baseContext
        }
        return c as? android.app.Activity
    }

    private class CellHolder(
        val iv: ImageView,
        val badge: View,
        val checkTv: TextView,
        val avIv: ImageView,
        val dateTv: TextView,
    )

    private fun loadAvatarBitmap(ctx: Context, sender: String): Bitmap? {
        val clean = sender.trim()
        if (clean.isEmpty()) return null
        val key = clean.lowercase()
        avatarCache.get(key)?.let { return it }
        if (key in missingAvatars) return null
        val file = InstantsVault.avatarFileFor(ctx, clean)
        if (file == null) {
            missingAvatars.add(key)
            return null
        }
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            var sample = 1
            while (opts.outWidth / (sample * 2) >= 128 && opts.outHeight / (sample * 2) >= 128) sample *= 2
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.also { avatarCache.put(key, it) }
                ?: run {
                    missingAvatars.add(key)
                    null
                }
        } catch (_: Throwable) {
            missingAvatars.add(key)
            null
        }
    }

    fun show(ctx: Context, pauseCamera: (() -> (() -> Unit)?)? = null) {
        missingAvatars.clear()
        val appCtx = ctx.applicationContext
        val vaultBaseDir = InstantsVault.vaultDir(appCtx)
        val vi = Strings.isVietnamese(ctx)
        val dark = true
        val pal = M3Ui.palette(ctx, dark)
        fun px(v: Int) = M3Ui.px(ctx, v)

        val dialog = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar)
        val allEntries = InstantsVault.listEntries(ctx).toMutableList()
        val entries = allEntries.toMutableList()
        var selectedSender: String? = null // null = All, "" = Unknown, non-empty = sender name
        var selectionMode = false
        val selectedIds = LinkedHashSet<String>()

        val frameRoot = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
        }
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        // Expressive Top App Bar
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(16), px(14), px(10))
            setBackgroundColor(Color.BLACK)
        }

        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(ctx).apply {
            text = Strings.vaultTitle(vi)
            textSize = 24f
            setTextColor(pal.onSurface)
            typeface = M3Ui.fontBold
            letterSpacing = -0.02f
        }
        val subTv = TextView(ctx).apply {
            textSize = 13f
            typeface = M3Ui.fontMedium
            setTextColor(pal.onSurfaceVariant)
            setPadding(0, px(2), 0, 0)
        }
        titleCol.addView(titleTv)
        titleCol.addView(subTv)

        fun updateSubtitle() {
            val totalMb = entries.sumOf { it.sizeBytes } / (1024.0 * 1024.0)
            val filteredFrom = if (selectedSender != null) allEntries.size else null
            subTv.text = Strings.vaultSubtitle(vi, entries.size, totalMb, filteredFrom)
        }
        updateSubtitle()

        val emptyTv = TextView(ctx).apply {
            text = Strings.vaultEmpty(vi)
            textSize = 15f
            typeface = M3Ui.fontMedium
            setTextColor(pal.onSurfaceVariant)
            setLineSpacing(px(4).toFloat(), 1f)
            gravity = Gravity.CENTER
            setPadding(px(28), px(16), px(28), px(0))
        }
        val emptyIconBadge = FrameLayout(ctx).apply {
            background = M3Ui.roundedBg(pal.primaryContainer, px(36).toFloat())
            addView(
                ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setImageDrawable(
                        M3Ui.createIconDrawable(ctx, M3Ui.IconKind.PHOTO_LIBRARY, pal.onPrimaryContainer, 34),
                    )
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(px(34), px(34), Gravity.CENTER),
            )
        }
        val emptyState = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(px(24), px(48), px(24), px(48))
            addView(emptyIconBadge, LinearLayout.LayoutParams(px(72), px(72)))
            addView(emptyTv)
            visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        }

        lateinit var adapter: BaseAdapter
        lateinit var grid: GridView
        lateinit var filterBtn: M3Ui.TonalChipHandle
        lateinit var selectBtn: M3Ui.TonalChipHandle
        lateinit var selectAllBtn: M3Ui.TonalChipHandle
        lateinit var clearBtn: ImageButton
        lateinit var exportAllBtn: M3Ui.TonalChipHandle
        lateinit var exportFilteredBtn: M3Ui.TonalChipHandle
        lateinit var selectionDock: LinearLayout
        lateinit var selExportBtn: M3Ui.TonalChipHandle
        lateinit var selDeleteBtn: M3Ui.TonalChipHandle
        lateinit var actionScroll: HorizontalScrollView

        fun updateSelectionUi() {
            if (selectionMode) {
                val cnt = selectedIds.size
                titleTv.text = Strings.vaultSelectedCount(vi, cnt)
                subTv.text = Strings.vaultSelectedHint(vi, entries.size)
                clearBtn.visibility = View.GONE
                selectAllBtn.view.visibility = View.VISIBLE
                val allVisibleSelected = entries.isNotEmpty() && entries.all { it.id in selectedIds }
                selectAllBtn.update(
                    if (allVisibleSelected) Strings.deselectAll(vi) else Strings.selectAll(vi),
                    null,
                    null,
                    null,
                )
                actionScroll.visibility = View.GONE
                selectionDock.visibility = View.VISIBLE
                selExportBtn.update("${Strings.export(vi)} ($cnt)", null, null, null)
                selDeleteBtn.update("${Strings.delete(vi)} ($cnt)", null, null, null)
                val hasAny = cnt > 0
                selExportBtn.view.alpha = if (hasAny) 1f else 0.45f
                selDeleteBtn.view.alpha = if (hasAny) 1f else 0.45f
                selExportBtn.view.isEnabled = hasAny
                selDeleteBtn.view.isEnabled = hasAny
            } else {
                titleTv.text = Strings.vaultTitle(vi)
                updateSubtitle()
                clearBtn.visibility = View.VISIBLE
                selectAllBtn.view.visibility = View.GONE
                actionScroll.visibility = View.VISIBLE
                selectionDock.visibility = View.GONE
            }
        }

        fun exitSelectionMode() {
            if (!selectionMode) return
            selectionMode = false
            selectedIds.clear()
            updateSelectionUi()
            adapter.notifyDataSetChanged()
        }

        fun enterSelectionMode(initialId: String? = null) {
            selectionMode = true
            selectedIds.clear()
            if (initialId != null) selectedIds.add(initialId)
            updateSelectionUi()
            adapter.notifyDataSetChanged()
        }

        fun updateExportLabels() {
            exportAllBtn.update("${Strings.exportAll(vi)} (${allEntries.size})", null, null, null)
            if (selectedSender == null) {
                exportFilteredBtn.view.visibility = View.GONE
            } else {
                val label = if (selectedSender == "") Strings.unknown(vi) else selectedSender
                exportFilteredBtn.update("${Strings.export(vi)} $label (${entries.size})", null, null, null)
                exportFilteredBtn.view.visibility = View.VISIBLE
            }
        }

        fun updateEmptyState() {
            emptyTv.text = if (allEntries.isEmpty()) {
                Strings.vaultEmpty(vi)
            } else {
                Strings.vaultFilterEmpty(vi)
            }
            emptyState.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        }

        fun applyFilter(sender: String?) {
            selectedSender = sender
            entries.clear()
            when (sender) {
                null -> entries.addAll(allEntries)
                "" -> entries.addAll(allEntries.filter { it.sender.isBlank() })
                else -> entries.addAll(allEntries.filter { it.sender == sender })
            }
            val filterLabel = when (sender) {
                null -> Strings.vaultFilterAll(vi)
                "" -> Strings.vaultFilterUnknown(vi)
                else -> "${Strings.vaultFilterLabel(vi)}: $sender"
            }
            if (sender == null) {
                filterBtn.update(filterLabel, pal.surfaceContainerHigh, pal.onSurface, M3Ui.IconKind.FILTER)
            } else {
                filterBtn.update(filterLabel, pal.secondaryContainer, pal.onSecondaryContainer, M3Ui.IconKind.CHECK_CIRCLE)
            }
            updateSubtitle()
            updateEmptyState()
            updateExportLabels()
            adapter.notifyDataSetChanged()
        }

        selectAllBtn = M3Ui.createTonalChip(
            ctx = ctx,
            pal = pal,
            text = Strings.selectAll(vi),
            iconKind = M3Ui.IconKind.SELECT_ALL,
            bgColor = pal.secondaryContainer,
            fgColor = pal.onSecondaryContainer,
        ) {
            val allVisibleSelected = entries.isNotEmpty() && entries.all { it.id in selectedIds }
            if (allVisibleSelected) {
                entries.forEach { selectedIds.remove(it.id) }
            } else {
                entries.forEach { selectedIds.add(it.id) }
            }
            updateSelectionUi()
            adapter.notifyDataSetChanged()
        }.also { it.view.visibility = View.GONE }

        clearBtn = M3Ui.createIconButton(
            ctx = ctx,
            kind = M3Ui.IconKind.DELETE,
            containerColor = pal.errorContainer,
            iconColor = pal.onErrorContainer,
            contentDesc = Strings.clear(vi),
        ) {
            if (allEntries.isEmpty()) return@createIconButton
            val doClearAll = {
                M3Ui.showExpressiveDialog(
                    ctx = ctx,
                    title = Strings.vaultClearTitle(vi),
                    message = Strings.vaultClearMessage(vi, allEntries.size),
                    positiveText = Strings.clearAll(vi),
                    destructive = true,
                    onPositive = {
                        InstantsVault.clearAll(ctx)
                        allEntries.clear()
                        entries.clear()
                        selectedSender = null
                        thumbCache.evictAll()
                        applyFilter(null)
                        Toast.makeText(ctx, Strings.vaultCleared(vi), Toast.LENGTH_SHORT).show()
                    },
                    dark = true,
                )
            }
            val sender = selectedSender
            if (sender == null) {
                doClearAll()
            } else {
                val personLabel = if (sender.isEmpty()) Strings.unknown(vi) else sender
                val personCount = entries.size
                M3Ui.showExpressiveChoiceDialog(
                    ctx = ctx,
                    title = Strings.vaultClearChoiceTitle(vi),
                    items = listOf(
                        Strings.vaultClearPersonOption(vi, personLabel, personCount),
                        Strings.vaultClearAllOption(vi, allEntries.size),
                    ),
                    selectedIndex = -1,
                    onSelect = { which ->
                        if (which == 0) {
                            M3Ui.showExpressiveDialog(
                                ctx = ctx,
                                title = Strings.vaultClearPersonTitle(vi, personLabel),
                                message = Strings.vaultClearPersonMessage(vi, personLabel, personCount),
                                positiveText = Strings.delete(vi),
                                destructive = true,
                                onPositive = {
                                    val ids = entries.map { it.id }
                                    InstantsVault.deleteEntries(ctx, ids)
                                    ids.forEach { thumbCache.remove(it) }
                                    val idSet = ids.toHashSet()
                                    allEntries.removeAll { it.id in idSet }
                                    entries.clear()
                                    applyFilter(null)
                                    Toast.makeText(ctx, Strings.vaultDeletedCount(vi, personCount), Toast.LENGTH_SHORT).show()
                                },
                                dark = true,
                            )
                        } else {
                            doClearAll()
                        }
                    },
                    dark = true,
                )
            }
        }

        val closeBtn = M3Ui.createIconButton(
            ctx = ctx,
            kind = M3Ui.IconKind.CLOSE,
            containerColor = pal.surfaceContainerHigh,
            iconColor = pal.onSurface,
            contentDesc = Strings.close(vi),
        ) {
            if (selectionMode) exitSelectionMode() else dialog.dismiss()
        }

        header.addView(titleCol)
        header.addView(selectAllBtn.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        header.addView(clearBtn, LinearLayout.LayoutParams(px(48), px(48)).apply {
            marginEnd = px(8)
        })
        header.addView(closeBtn, LinearLayout.LayoutParams(px(48), px(48)))
        root.addView(header)

        // Expressive Filter + Export Action Strip
        val actionBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(4), px(16), px(12))
            setBackgroundColor(Color.BLACK)
        }
        filterBtn = M3Ui.createTonalChip(
            ctx = ctx,
            pal = pal,
            text = Strings.vaultFilterAll(vi),
            iconKind = M3Ui.IconKind.FILTER,
            bgColor = pal.surfaceContainerHigh,
            fgColor = pal.onSurface,
        ) {
            val counts = LinkedHashMap<String, Int>()
            var unknownCount = 0
            for (e in allEntries) {
                val s = e.sender.trim()
                if (s.isEmpty()) unknownCount++ else counts[s] = (counts[s] ?: 0) + 1
            }
            val collator = java.text.Collator.getInstance(Locale.getDefault()).apply {
                strength = java.text.Collator.PRIMARY
            }
            val sortedSenders = counts.entries
                .sortedWith(compareBy<Map.Entry<String, Int>, String>(collator) { it.key }.thenBy { it.key.lowercase(Locale.getDefault()) })
            val items = ArrayList<M3Ui.AvatarChoiceItem>()
            val values = ArrayList<String?>()
            items.add(
                M3Ui.AvatarChoiceItem(
                    title = Strings.all(vi),
                    subtitle = Strings.vaultSavedCount(vi, allEntries.size),
                    fallbackGlyph = "✦",
                    avatar = null,
                )
            )
            values.add(null)
            for ((name, cnt) in sortedSenders) {
                items.add(
                    M3Ui.AvatarChoiceItem(
                        title = name,
                        subtitle = Strings.vaultSavedCount(vi, cnt),
                        fallbackGlyph = name,
                        avatar = loadAvatarBitmap(ctx, name),
                    )
                )
                values.add(name)
            }
            if (unknownCount > 0) {
                items.add(
                    M3Ui.AvatarChoiceItem(
                        title = Strings.unknown(vi),
                        subtitle = Strings.vaultSavedCount(vi, unknownCount),
                        fallbackGlyph = "?",
                        avatar = null,
                    )
                )
                values.add("")
            }
            val checkedIdx = values.indexOf(selectedSender).coerceAtLeast(0)
            M3Ui.showExpressiveAvatarChoiceDialog(
                ctx = ctx,
                title = Strings.vaultFilterByPerson(vi),
                items = items,
                selectedIndex = checkedIdx,
                onSelect = { which -> applyFilter(values[which]) },
                dark = true,
            )
        }
        exportFilteredBtn = M3Ui.createTonalChip(
            ctx = ctx,
            pal = pal,
            text = "",
            iconKind = M3Ui.IconKind.DOWNLOAD,
            bgColor = pal.primaryContainer,
            fgColor = pal.onPrimaryContainer,
        ) {
            if (entries.isEmpty()) {
                Toast.makeText(ctx, Strings.vaultNothingToExport(vi), Toast.LENGTH_SHORT).show()
                return@createTonalChip
            }
            val filterDesc = selectedSender?.let { Strings.vaultFromSuffix(vi, it) } ?: ""
            M3Ui.showExpressiveDialog(
                ctx = ctx,
                title = Strings.vaultExportTitle(vi),
                message = Strings.vaultExportMessage(vi, entries.size, filterDesc),
                positiveText = Strings.export(vi),
                onPositive = {
                    Toast.makeText(ctx, Strings.vaultExporting(vi, entries.size), Toast.LENGTH_SHORT).show()
                    InstantsVault.exportAllToGallery(ctx.applicationContext, entries)
                },
                dark = true,
            )
        }.also { it.view.visibility = View.GONE }
        exportAllBtn = M3Ui.createTonalChip(
            ctx = ctx,
            pal = pal,
            text = "${Strings.exportAll(vi)} (${allEntries.size})",
            iconKind = M3Ui.IconKind.DOWNLOAD,
            bgColor = pal.primaryContainer,
            fgColor = pal.onPrimaryContainer,
        ) {
            if (allEntries.isEmpty()) {
                Toast.makeText(ctx, Strings.vaultNothingToExport(vi), Toast.LENGTH_SHORT).show()
                return@createTonalChip
            }
            M3Ui.showExpressiveDialog(
                ctx = ctx,
                title = Strings.vaultExportAllTitle(vi),
                message = Strings.vaultExportAllMessage(vi, allEntries.size),
                positiveText = Strings.export(vi),
                onPositive = {
                    Toast.makeText(ctx, Strings.vaultExporting(vi, allEntries.size), Toast.LENGTH_SHORT).show()
                    InstantsVault.exportAllToGallery(ctx.applicationContext, allEntries)
                },
                dark = true,
            )
        }
        selectBtn = M3Ui.createTonalChip(
            ctx = ctx,
            pal = pal,
            text = Strings.select(vi),
            iconKind = M3Ui.IconKind.SELECT_ALL,
            bgColor = pal.surfaceContainerHigh,
            fgColor = pal.onSurface,
        ) {
            if (entries.isEmpty()) {
                Toast.makeText(ctx, Strings.vaultNothingToSelect(vi), Toast.LENGTH_SHORT).show()
                return@createTonalChip
            }
            enterSelectionMode()
        }
        actionBar.addView(filterBtn.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        actionBar.addView(selectBtn.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        lateinit var autoDeleteBtn: M3Ui.TonalChipHandle
        fun updateAutoDeleteChip(days: Int) {
            if (days > 0) {
                autoDeleteBtn.update(
                    Strings.vaultAutoDeleteChipOn(vi, days),
                    pal.secondaryContainer,
                    pal.onSecondaryContainer,
                    M3Ui.IconKind.SCHEDULE,
                )
            } else {
                autoDeleteBtn.update(
                    Strings.vaultAutoDeleteChipOff(vi),
                    pal.surfaceContainerHigh,
                    pal.onSurface,
                    M3Ui.IconKind.SCHEDULE,
                )
            }
        }
        fun applyAutoDeleteSelection(chosenDays: Int) {
            InstantsVault.setAutoDeleteDays(appCtx, chosenDays)
            updateAutoDeleteChip(chosenDays)
            if (chosenDays > 0) {
                val removed = InstantsVault.pruneExpired(appCtx, force = true)
                if (removed > 0) {
                    thumbCache.evictAll()
                }
                allEntries.clear()
                allEntries.addAll(InstantsVault.listEntries(appCtx))
                applyFilter(selectedSender)
                val msg = if (removed > 0) {
                    Strings.vaultAutoDeletedToast(vi, removed)
                } else {
                    Strings.vaultAutoDeleteSetToast(vi, chosenDays)
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(ctx, Strings.vaultAutoDeleteOffToast(vi), Toast.LENGTH_SHORT).show()
            }
        }
        autoDeleteBtn = M3Ui.createTonalChip(
            ctx = ctx,
            pal = pal,
            text = Strings.vaultAutoDeleteChipOff(vi),
            iconKind = M3Ui.IconKind.SCHEDULE,
            bgColor = pal.surfaceContainerHigh,
            fgColor = pal.onSurface,
        ) {
            val currentDays = InstantsVault.getAutoDeleteDays(appCtx)
            val presets = Prefs.AUTO_DELETE_PRESET_DAYS
            val isCustom = currentDays > 0 && currentDays !in presets
            val items = ArrayList<String>(presets.size + 2)
            items.add(Strings.autoDeleteOffForever(vi))
            for (d in presets) items.add(Strings.autoDeleteDays(vi, d))
            items.add(
                if (isCustom) Strings.autoDeleteCustomActive(vi, currentDays)
                else Strings.autoDeleteCustom(vi),
            )
            val selectedIdx = when {
                currentDays <= 0 -> 0
                currentDays in presets -> presets.indexOf(currentDays) + 1
                else -> items.lastIndex
            }
            M3Ui.showExpressiveChoiceDialog(
                ctx = ctx,
                title = Strings.vaultAutoDeleteTitle(vi),
                items = items,
                selectedIndex = selectedIdx,
                onSelect = { which ->
                    when {
                        which == 0 -> applyAutoDeleteSelection(0)
                        which in 1..presets.size -> applyAutoDeleteSelection(presets[which - 1])
                        else -> {
                            M3Ui.showExpressiveNumberInputDialog(
                                ctx = ctx,
                                title = Strings.vaultAutoDeleteTitle(vi),
                                message = Strings.vaultAutoDeleteDesc(vi),
                                hint = Strings.autoDeleteCustomHint(vi),
                                initialValue = if (currentDays > 0) currentDays.toString() else "",
                                positiveText = Strings.save(vi),
                                onConfirm = { customDays -> applyAutoDeleteSelection(customDays) },
                                dark = true,
                            )
                        }
                    }
                },
                dark = true,
            )
        }
        updateAutoDeleteChip(InstantsVault.getAutoDeleteDays(appCtx))
        actionBar.addView(autoDeleteBtn.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        actionBar.addView(exportFilteredBtn.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        val backupZipBtn = M3Ui.createTonalChip(
            ctx = ctx,
            pal = pal,
            text = Strings.vaultBackupZip(vi),
            iconKind = M3Ui.IconKind.BACKUP,
            bgColor = pal.surfaceContainerHigh,
            fgColor = pal.onSurface,
        ) {
            val target = if (selectedSender == null) allEntries else entries
            if (target.isEmpty()) {
                Toast.makeText(ctx, Strings.vaultNothingToBackup(vi), Toast.LENGTH_SHORT).show()
                return@createTonalChip
            }
            M3Ui.showExpressiveDialog(
                ctx = ctx,
                title = Strings.vaultBackupTitle(vi),
                message = Strings.vaultBackupMessage(vi, target.size),
                positiveText = Strings.vaultBackupZip(vi),
                onPositive = {
                    Toast.makeText(ctx, Strings.vaultCreatingBackup(vi), Toast.LENGTH_SHORT).show()
                    InstantsVault.exportBackupZip(ctx.applicationContext, target)
                },
                dark = true,
            )
        }
        val restoreZipBtn = M3Ui.createTonalChip(
            ctx = ctx,
            pal = pal,
            text = Strings.vaultRestoreZip(vi),
            iconKind = M3Ui.IconKind.RESTORE,
            bgColor = pal.surfaceContainerHigh,
            fgColor = pal.onSurface,
        ) {
            val act = findActivity(ctx)
            if (act == null) {
                Toast.makeText(ctx, Strings.vaultCannotOpenPicker(vi), Toast.LENGTH_SHORT).show()
                return@createTonalChip
            }
            pendingRestoreOnDone = { _ ->
                missingAvatars.clear()
                allEntries.clear()
                allEntries.addAll(InstantsVault.listEntries(appCtx))
                applyFilter(selectedSender)
            }
            try {
                val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(
                        android.content.Intent.EXTRA_MIME_TYPES,
                        arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
                    )
                }
                act.startActivityForResult(intent, InstantsVault.REQ_RESTORE_VAULT_ZIP)
            } catch (t: Throwable) {
                pendingRestoreOnDone = null
                Toast.makeText(ctx, Strings.vaultFailedOpenPicker(vi, t.message), Toast.LENGTH_SHORT).show()
            }
        }
        actionBar.addView(exportAllBtn.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        actionBar.addView(backupZipBtn.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        actionBar.addView(restoreZipBtn.view)
        actionScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Color.BLACK)
            addView(actionBar)
        }
        root.addView(actionScroll)

        val dateFmt = SimpleDateFormat("MMM d", Locale.getDefault())
        val widthDp = (ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density).toInt()
        val numCols = (widthDp / 120).coerceIn(3, 6)
        val gridSpacing = px(6)
        val cellSize = (ctx.resources.displayMetrics.widthPixels - gridSpacing * (numCols + 1)) / numCols
        val cardRadius = px(20).toFloat()

        adapter = object : BaseAdapter() {
            override fun getCount(): Int = entries.size
            override fun getItem(position: Int): Any = entries[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val entry = entries[position]
                val cell = (convertView as? FrameLayout) ?: FrameLayout(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(cellSize, cellSize)
                    background = M3Ui.roundedBg(pal.surfaceContainer, cardRadius)
                    M3Ui.clipRounded(this, cardRadius)
                    val imgView = ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                    }
                    addView(
                        imgView,
                        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                    )
                    val checkView = TextView(ctx).apply {
                        textSize = 12.5f
                        typeface = M3Ui.fontBold
                        gravity = Gravity.CENTER
                    }
                    addView(
                        checkView,
                        FrameLayout.LayoutParams(px(24), px(24), Gravity.TOP or Gravity.START).apply {
                            topMargin = px(8)
                            marginStart = px(8)
                        },
                    )
                    val badgeView = FrameLayout(ctx).apply {
                        background = M3Ui.roundedBg(0xCC111217.toInt(), px(13).toFloat())
                        addView(
                            ImageView(ctx).apply {
                                scaleType = ImageView.ScaleType.CENTER_INSIDE
                                setImageDrawable(M3Ui.createIconDrawable(ctx, M3Ui.IconKind.PLAY, Color.WHITE, 12))
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            },
                            FrameLayout.LayoutParams(px(12), px(12), Gravity.CENTER),
                        )
                    }
                    addView(
                        badgeView,
                        FrameLayout.LayoutParams(px(26), px(26), Gravity.TOP or Gravity.END).apply {
                            topMargin = px(8)
                            marginEnd = px(8)
                        },
                    )
                    val bottomChip = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(px(5), px(3), px(8), px(3))
                        background = M3Ui.roundedBg(0xBB111217.toInt(), px(999).toFloat())
                    }
                    val avSize = px(18)
                    val avView = ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        M3Ui.clipRounded(this, avSize / 2f)
                    }
                    bottomChip.addView(avView, LinearLayout.LayoutParams(avSize, avSize).apply {
                        marginEnd = px(5)
                    })
                    val dateView = TextView(ctx).apply {
                        textSize = 10f
                        setTextColor(Color.WHITE)
                        typeface = M3Ui.fontMedium
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    bottomChip.addView(dateView)
                    addView(
                        bottomChip,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM or Gravity.START,
                        ).apply {
                            bottomMargin = px(6)
                            marginStart = px(6)
                            marginEnd = px(6)
                        },
                    )
                    tag = CellHolder(imgView, badgeView, checkView, avView, dateView)
                }

                val holder = cell.tag as CellHolder
                val iv = holder.iv
                val badge = holder.badge
                val checkTv = holder.checkTv
                val avIv = holder.avIv
                val dateTv = holder.dateTv

                val isSelected = selectionMode && entry.id in selectedIds
                if (selectionMode) {
                    checkTv.visibility = View.VISIBLE
                    if (isSelected) {
                        checkTv.text = "✓"
                        checkTv.setTextColor(pal.onPrimary)
                        checkTv.background = M3Ui.roundedBg(pal.primary, px(12).toFloat())
                        cell.foreground = M3Ui.roundedBg(0, cardRadius, pal.primary, px(3))
                        cell.scaleX = 0.92f
                        cell.scaleY = 0.92f
                    } else {
                        checkTv.text = ""
                        checkTv.background = M3Ui.roundedBg(0x66111217.toInt(), px(12).toFloat(), 0xCCFFFFFF.toInt(), px(2))
                        cell.foreground = null
                        cell.scaleX = 1f
                        cell.scaleY = 1f
                    }
                } else {
                    checkTv.visibility = View.GONE
                    cell.foreground = null
                    cell.scaleX = 1f
                    cell.scaleY = 1f
                }

                badge.visibility = if (entry.isVideo) View.VISIBLE else View.GONE
                val dStr = dateFmt.format(Date(entry.savedAt))
                dateTv.text = if (entry.sender.isNotBlank()) "${entry.sender} · $dStr" else dStr

                // Async avatar loading (zero disk I/O on UI thread; bind to all live visible cells)
                val avKey = entry.sender.trim().lowercase()
                avIv.setTag(TAG_AVATAR_KEY, avKey)
                if (avKey.isNotEmpty()) {
                    val cachedAv = avatarCache.get(avKey)
                    if (cachedAv != null) {
                        avIv.setImageBitmap(cachedAv)
                        avIv.visibility = View.VISIBLE
                    } else {
                        avIv.visibility = View.GONE
                        if (avKey !in missingAvatars && inFlightAvatars.add(avKey)) {
                            thumbExec.execute {
                                try {
                                    val bmp = loadAvatarBitmap(appCtx, entry.sender)
                                    if (bmp != null) {
                                        mainHandler.post {
                                            for (i in 0 until grid.childCount) {
                                                val h = grid.getChildAt(i)?.tag as? CellHolder ?: continue
                                                if (h.avIv.getTag(TAG_AVATAR_KEY) == avKey) {
                                                    h.avIv.setImageBitmap(bmp)
                                                    h.avIv.visibility = View.VISIBLE
                                                }
                                            }
                                        }
                                    }
                                } finally {
                                    inFlightAvatars.remove(avKey)
                                }
                            }
                        }
                    }
                } else {
                    avIv.visibility = View.GONE
                }

                val file = File(vaultBaseDir, entry.fileName)
                val cached = thumbCache.get(entry.id)
                val sameId = iv.getTag(TAG_THUMB_ID) == entry.id
                iv.setTag(TAG_THUMB_ID, entry.id)
                if (cached != null) {
                    iv.setImageBitmap(cached)
                } else {
                    if (!sameId || iv.drawable == null) {
                        iv.setImageBitmap(null)
                    }
                    if (inFlightThumbs.add(entry.id)) {
                        thumbExec.execute {
                            try {
                                val bmp = decodeThumb(file, entry.isVideo, cellSize)
                                if (bmp != null) {
                                    thumbCache.put(entry.id, bmp)
                                    mainHandler.post {
                                        for (i in 0 until grid.childCount) {
                                            val h = grid.getChildAt(i)?.tag as? CellHolder ?: continue
                                            if (h.iv.getTag(TAG_THUMB_ID) == entry.id) {
                                                h.iv.setImageBitmap(bmp)
                                            }
                                        }
                                    }
                                }
                            } finally {
                                inFlightThumbs.remove(entry.id)
                            }
                        }
                    }
                }
                return cell
            }
        }

        grid = GridView(ctx).apply {
            numColumns = numCols
            horizontalSpacing = gridSpacing
            verticalSpacing = gridSpacing
            setPadding(gridSpacing, gridSpacing, gridSpacing, px(24))
            setBackgroundColor(Color.BLACK)
            clipToPadding = false
            this.adapter = adapter
            setOnItemClickListener { _, _, pos, _ ->
                if (pos !in entries.indices) return@setOnItemClickListener
                val clicked = entries[pos]
                if (selectionMode) {
                    if (!selectedIds.add(clicked.id)) selectedIds.remove(clicked.id)
                    updateSelectionUi()
                    adapter.notifyDataSetChanged()
                } else {
                    showFullScreen(ctx, allEntries, entries, pos) { deletedId ->
                        if (deletedId != null) allEntries.removeAll { it.id == deletedId }
                        if (selectedSender != null && entries.isEmpty()) {
                            applyFilter(null)
                        } else {
                            updateSubtitle()
                            updateEmptyState()
                            updateExportLabels()
                            adapter.notifyDataSetChanged()
                        }
                    }
                }
            }
            setOnItemLongClickListener { _, _, pos, _ ->
                if (pos in entries.indices && !selectionMode) {
                    enterSelectionMode(entries[pos].id)
                    true
                } else {
                    false
                }
            }
        }

        // Expressive Floating Selection Action Dock (Export selected / Delete selected)
        selectionDock = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(28).toFloat())
            elevation = px(12).toFloat()
            setPadding(px(12), px(10), px(12), px(10))
            visibility = View.GONE
        }
        selExportBtn = M3Ui.createTonalChip(
            ctx = ctx,
            pal = pal,
            text = "",
            iconKind = M3Ui.IconKind.DOWNLOAD,
            bgColor = pal.primary,
            fgColor = pal.onPrimary,
            minHeightDp = 44,
        ) {
            val chosen = entries.filter { it.id in selectedIds }
            if (chosen.isEmpty()) return@createTonalChip
            M3Ui.showExpressiveDialog(
                ctx = ctx,
                title = Strings.vaultExportSelectedTitle(vi),
                message = Strings.vaultExportSelectedMessage(vi, chosen.size),
                positiveText = Strings.export(vi),
                onPositive = {
                    Toast.makeText(ctx, Strings.vaultExporting(vi, chosen.size), Toast.LENGTH_SHORT).show()
                    InstantsVault.exportAllToGallery(ctx.applicationContext, chosen)
                    exitSelectionMode()
                },
                dark = dark,
            )
        }.also { it.view.gravity = Gravity.CENTER }
        selDeleteBtn = M3Ui.createTonalChip(
            ctx = ctx,
            pal = pal,
            text = "",
            iconKind = M3Ui.IconKind.DELETE,
            bgColor = pal.errorContainer,
            fgColor = pal.onErrorContainer,
            minHeightDp = 44,
        ) {
            val count = selectedIds.size
            if (count == 0) return@createTonalChip
            M3Ui.showExpressiveDialog(
                ctx = ctx,
                title = Strings.vaultDeleteSelectedTitle(vi),
                message = Strings.vaultDeleteSelectedMessage(vi, count),
                positiveText = Strings.delete(vi),
                destructive = true,
                onPositive = {
                    val ids = selectedIds.toList()
                    InstantsVault.deleteEntries(ctx, ids)
                    ids.forEach { thumbCache.remove(it) }
                    val idSet = ids.toHashSet()
                    allEntries.removeAll { it.id in idSet }
                    entries.removeAll { it.id in idSet }
                    exitSelectionMode()
                    if (selectedSender != null && entries.isEmpty()) {
                        applyFilter(null)
                    } else {
                        updateSubtitle()
                        updateEmptyState()
                        updateExportLabels()
                        adapter.notifyDataSetChanged()
                    }
                    Toast.makeText(ctx, Strings.vaultDeletedCount(vi, count), Toast.LENGTH_SHORT).show()
                },
                dark = dark,
            )
        }.also { it.view.gravity = Gravity.CENTER }
        selectionDock.addView(selExportBtn.view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = px(10)
        })
        selectionDock.addView(selDeleteBtn.view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        root.addView(emptyState, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        frameRoot.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frameRoot.addView(
            selectionDock,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                leftMargin = px(16)
                rightMargin = px(16)
                bottomMargin = px(20)
            },
        )
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP && selectionMode) {
                exitSelectionMode()
                true
            } else {
                false
            }
        }
        dialog.setContentView(frameRoot)
        frameRoot.setOnApplyWindowInsetsListener { _, insets ->
            val (topInset, botInset, leftInset, rightInset) = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val sb = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                listOf(sb.top, sb.bottom, sb.left, sb.right)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, insets.systemWindowInsetLeft, insets.systemWindowInsetRight)
            }
            root.setPadding(leftInset, topInset, rightInset, botInset)
            (selectionDock.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.bottomMargin = px(20) + botInset
                lp.leftMargin = px(16) + leftInset
                lp.rightMargin = px(16) + rightInset
                selectionDock.layoutParams = lp
            }
            insets
        }
        val resumeCamera = runCatching { pauseCamera?.invoke() }.getOrNull()
        var resumedOnce = false
        dialog.setOnDismissListener {
            pendingRestoreOnDone = null
            if (!resumedOnce) {
                resumedOnce = true
                runCatching { resumeCamera?.invoke() }
            }
        }
        dialog.show()
        frameRoot.requestApplyInsets()
        M3Ui.applySystemBars(dialog.window, Color.BLACK, dark = true)
    }

    private fun showFullScreen(
        ctx: Context,
        allEntries: List<InstantsVault.Entry>,
        entries: MutableList<InstantsVault.Entry>,
        startIndex: Int,
        onChanged: (deletedId: String?) -> Unit,
    ) {
        val vi = Strings.isVietnamese(ctx)
        val pal = M3Ui.palette(ctx, dark = true)
        fun px(v: Int) = M3Ui.px(ctx, v)
        val fullDateFmt = SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault())

        var idx = startIndex
        val viewer = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar)
        val root = FrameLayout(ctx).apply { setBackgroundColor(Color.BLACK) }

        val imageView = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val videoView = VideoView(ctx)

        root.addView(
            imageView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER),
        )
        root.addView(
            videoView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER),
        )

        // Expressive Top Overlay Bar
        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(14), px(14), px(20))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xCC000000.toInt(), 0x00000000),
            )
        }
        val backBtn = M3Ui.createIconButton(
            ctx = ctx,
            kind = M3Ui.IconKind.ARROW_BACK,
            containerColor = 0xCC1C1E26.toInt(),
            iconColor = Color.WHITE,
            contentDesc = Strings.close(vi),
        ) {
            try { videoView.stopPlayback() } catch (_: Throwable) {}
            viewer.dismiss()
        }
        val infoTv = TextView(ctx).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = M3Ui.fontBold
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(px(12), 0, px(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val viewerAvatarHolder = FrameLayout(ctx).apply {
            visibility = View.GONE
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(px(48), px(48)))
        topBar.addView(viewerAvatarHolder, LinearLayout.LayoutParams(px(36), px(36)).apply {
            marginStart = px(10)
        })
        topBar.addView(infoTv)
        root.addView(
            topBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP),
        )

        // Expressive Floating Bottom Toolbar Dock
        val dock = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = M3Ui.roundedBg(0xE61C1E26.toInt(), px(28).toFloat())
            elevation = px(10).toFloat()
            setPadding(px(10), px(8), px(10), px(8))
        }

        lateinit var renderCurrent: () -> Unit

        val prevBtn = M3Ui.createIconButton(
            ctx = ctx,
            kind = M3Ui.IconKind.CHEVRON_LEFT,
            containerColor = pal.surfaceContainerHigh,
            iconColor = pal.onSurface,
        ) {
            if (idx > 0) {
                idx--
                renderCurrent()
            }
        }
        val nextBtn = M3Ui.createIconButton(
            ctx = ctx,
            kind = M3Ui.IconKind.CHEVRON_RIGHT,
            containerColor = pal.surfaceContainerHigh,
            iconColor = pal.onSurface,
        ) {
            if (idx < entries.size - 1) {
                idx++
                renderCurrent()
            }
        }
        val spacer = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        val saveBtn = M3Ui.createIconButton(
            ctx = ctx,
            kind = M3Ui.IconKind.DOWNLOAD,
            containerColor = pal.primaryContainer,
            iconColor = pal.onPrimaryContainer,
        ) {
            val e = entries.getOrNull(idx) ?: return@createIconButton
            val file = InstantsVault.fileFor(ctx, e)
            if (!file.exists()) {
                Toast.makeText(ctx, Strings.vaultFileMissing(vi), Toast.LENGTH_SHORT).show()
                return@createIconButton
            }
            Toast.makeText(ctx, Strings.vaultSavingToGallery(vi), Toast.LENGTH_SHORT).show()
            InstantsVault.saveLocalFileToGallery(ctx.applicationContext, file, e.isVideo)
        }
        val delBtn = M3Ui.createIconButton(
            ctx = ctx,
            kind = M3Ui.IconKind.DELETE,
            containerColor = pal.errorContainer,
            iconColor = pal.onErrorContainer,
        ) {
            val e = entries.getOrNull(idx) ?: return@createIconButton
            M3Ui.showExpressiveDialog(
                ctx = ctx,
                title = Strings.vaultDeleteOneTitle(vi),
                message = Strings.vaultDeleteOneMessage(vi),
                positiveText = Strings.delete(vi),
                destructive = true,
                onPositive = {
                    InstantsVault.deleteEntry(ctx, e.id)
                    thumbCache.remove(e.id)
                    entries.removeAt(idx)
                    onChanged(e.id)
                    if (entries.isEmpty()) {
                        try { videoView.stopPlayback() } catch (_: Throwable) {}
                        viewer.dismiss()
                    } else {
                        if (idx >= entries.size) idx = entries.size - 1
                        renderCurrent()
                    }
                    Toast.makeText(ctx, Strings.vaultDeletedOne(vi), Toast.LENGTH_SHORT).show()
                },
                dark = true,
            )
        }

        val btnSize = px(48)
        dock.addView(prevBtn, LinearLayout.LayoutParams(btnSize, btnSize).apply { marginEnd = px(8) })
        dock.addView(nextBtn, LinearLayout.LayoutParams(btnSize, btnSize))
        dock.addView(spacer)
        dock.addView(saveBtn, LinearLayout.LayoutParams(btnSize, btnSize).apply { marginEnd = px(8) })
        dock.addView(delBtn, LinearLayout.LayoutParams(btnSize, btnSize))

        root.addView(
            dock,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                leftMargin = px(16)
                rightMargin = px(16)
                bottomMargin = px(32)
            },
        )

        renderCurrent = {
            val e = entries[idx]
            val file = InstantsVault.fileFor(ctx, e)
            val prefix = if (e.sender.isNotBlank()) "${e.sender} · " else ""
            infoTv.text = "$prefix${idx + 1}/${entries.size} · ${fullDateFmt.format(Date(e.savedAt))}"
            val sender = e.sender.trim()
            if (sender.isNotEmpty()) {
                viewerAvatarHolder.removeAllViews()
                viewerAvatarHolder.addView(M3Ui.createAvatarView(ctx, pal, 36, sender, loadAvatarBitmap(ctx, sender)))
                viewerAvatarHolder.visibility = View.VISIBLE
            } else {
                viewerAvatarHolder.visibility = View.GONE
            }
            prevBtn.isEnabled = idx > 0
            nextBtn.isEnabled = idx < entries.size - 1
            prevBtn.alpha = if (idx > 0) 1f else 0.35f
            nextBtn.alpha = if (idx < entries.size - 1) 1f else 0.35f

            if (e.isVideo) {
                imageView.visibility = View.GONE
                videoView.visibility = View.VISIBLE
                try {
                    videoView.stopPlayback()
                    videoView.setVideoURI(Uri.fromFile(file))
                    videoView.setOnPreparedListener { mp ->
                        mp.isLooping = true
                        videoView.start()
                    }
                    videoView.setOnClickListener {
                        if (videoView.isPlaying) videoView.pause() else videoView.start()
                    }
                } catch (_: Throwable) {
                }
            } else {
                try { videoView.stopPlayback() } catch (_: Throwable) {}
                videoView.visibility = View.GONE
                imageView.visibility = View.VISIBLE
                val bmp = BitmapFactory.decodeFile(file.absolutePath)
                imageView.setImageBitmap(bmp)
            }
        }

        renderCurrent()
        viewer.setContentView(root)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val (topInset, botInset, leftInset, rightInset) = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val sb = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                listOf(sb.top, sb.bottom, sb.left, sb.right)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetTop, insets.systemWindowInsetBottom, insets.systemWindowInsetLeft, insets.systemWindowInsetRight)
            }
            topBar.setPadding(px(14) + leftInset, px(14) + topInset, px(14) + rightInset, px(12))
            (dock.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.bottomMargin = px(20) + botInset
                lp.leftMargin = px(16) + leftInset
                lp.rightMargin = px(16) + rightInset
                dock.layoutParams = lp
            }
            insets
        }
        viewer.show()
        root.requestApplyInsets()
        M3Ui.applySystemBars(viewer.window, Color.BLACK, dark = true)
    }

    private fun decodeThumb(file: File, isVideo: Boolean, size: Int): Bitmap? {
        return try {
            if (!file.exists()) return null
            val target = size.coerceAtLeast(128)
            if (isVideo) {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(file.absolutePath)
                    val raw = mmr.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: mmr.getFrameAtTime(-1L)
                        ?: return null
                    val maxSide = maxOf(raw.width, raw.height)
                    if (maxSide > target * 2) {
                        val scale = (target * 2).toFloat() / maxSide.toFloat()
                        val w = (raw.width * scale).toInt().coerceAtLeast(1)
                        val h = (raw.height * scale).toInt().coerceAtLeast(1)
                        Bitmap.createScaledBitmap(raw, w, h, true).also {
                            if (it !== raw) raw.recycle()
                        }
                    } else {
                        raw
                    }
                } finally {
                    mmr.release()
                }
            } else {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                    return BitmapFactory.decodeFile(file.absolutePath)
                }
                var sample = 1
                while (opts.outWidth / (sample * 2) >= target && opts.outHeight / (sample * 2) >= target) sample *= 2
                BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: BitmapFactory.decodeFile(file.absolutePath)
            }
        } catch (_: Throwable) {
            null
        }
    }
}
