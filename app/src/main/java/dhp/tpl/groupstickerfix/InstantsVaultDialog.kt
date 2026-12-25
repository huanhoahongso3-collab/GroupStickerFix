package dhp.tpl.groupstickerfix

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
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
        val badge: TextView,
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
        fun tr(en: String, viStr: String) = Strings.pick(vi, en, viStr)
        val dark = M3Ui.isDark(ctx)
        val pal = M3Ui.palette(ctx, dark)
        fun px(v: Int) = M3Ui.px(ctx, v)

        val dialog = object : Dialog(ctx, android.R.style.Theme_Black_NoTitleBar) {
            override fun onBackPressed() {
                // handled by setOnKeyListener below or super
                super.onBackPressed()
            }
        }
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
            setBackgroundColor(pal.surface)
        }

        // Expressive Top App Bar
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(16), px(14), px(10))
            setBackgroundColor(pal.surface)
        }

        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(ctx).apply {
            text = tr("Instants Vault", "Kho lưu trữ Instant")
            textSize = 21f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = -0.01f
        }
        val subTv = TextView(ctx).apply {
            textSize = 12.5f
            setTextColor(pal.onSurfaceVariant)
            setPadding(0, px(2), 0, 0)
        }
        titleCol.addView(titleTv)
        titleCol.addView(subTv)

        fun updateSubtitle() {
            val totalMb = entries.sumOf { it.sizeBytes } / (1024.0 * 1024.0)
            val suffix = if (selectedSender != null) tr(" · filtered from ${allEntries.size}", " · lọc từ ${allEntries.size}") else ""
            subTv.text = String.format(Locale.US, tr("%d saved · %.1f MB%s", "%d đã lưu · %.1f MB%s"), entries.size, totalMb, suffix)
        }
        updateSubtitle()

        val emptyTv = TextView(ctx).apply {
            text = tr(
                "No archived Instants yet.\nViewed or received Instants will be saved here automatically.",
                "Chưa có Instant nào được lưu.\nInstant đã xem hoặc nhận sẽ tự động lưu tại đây.",
            )
            textSize = 14f
            setTextColor(0xFFA6A9BA.toInt())
            setBackgroundColor(Color.BLACK)
            gravity = Gravity.CENTER
            setPadding(px(32), px(64), px(32), px(64))
            visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        }

        lateinit var adapter: BaseAdapter
        lateinit var filterBtn: TextView
        lateinit var selectBtn: TextView
        lateinit var selectAllBtn: TextView
        lateinit var clearBtn: TextView
        lateinit var exportAllBtn: TextView
        lateinit var exportFilteredBtn: TextView
        lateinit var selectionDock: LinearLayout
        lateinit var selExportBtn: TextView
        lateinit var selDeleteBtn: TextView
        lateinit var actionScroll: HorizontalScrollView

        fun updateSelectionUi() {
            if (selectionMode) {
                val cnt = selectedIds.size
                titleTv.text = tr("$cnt selected", "Đã chọn $cnt")
                subTv.text = tr("Tap items to select · ${entries.size} visible", "Chạm để chọn · ${entries.size} đang hiện")
                clearBtn.visibility = View.GONE
                selectAllBtn.visibility = View.VISIBLE
                val allVisibleSelected = entries.isNotEmpty() && entries.all { it.id in selectedIds }
                selectAllBtn.text = if (allVisibleSelected) tr("Deselect all", "Bỏ chọn") else tr("Select all", "Chọn hết")
                actionScroll.visibility = View.GONE
                selectionDock.visibility = View.VISIBLE
                selExportBtn.text = "${tr("Export", "Xuất")} ($cnt)"
                selDeleteBtn.text = "${tr("Delete", "Xóa")} ($cnt)"
                val hasAny = cnt > 0
                selExportBtn.alpha = if (hasAny) 1f else 0.45f
                selDeleteBtn.alpha = if (hasAny) 1f else 0.45f
                selExportBtn.isEnabled = hasAny
                selDeleteBtn.isEnabled = hasAny
            } else {
                titleTv.text = tr("Instants Vault", "Kho lưu trữ Instant")
                updateSubtitle()
                clearBtn.visibility = View.VISIBLE
                selectAllBtn.visibility = View.GONE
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
            exportAllBtn.text = "${tr("Export all", "Xuất tất cả")} (${allEntries.size})"
            if (selectedSender == null) {
                exportFilteredBtn.visibility = View.GONE
            } else {
                val label = if (selectedSender == "") tr("Unknown", "Không rõ") else selectedSender
                exportFilteredBtn.text = "${tr("Export", "Xuất")} $label (${entries.size})"
                exportFilteredBtn.visibility = View.VISIBLE
            }
        }

        fun updateEmptyState() {
            emptyTv.text = if (allEntries.isEmpty()) {
                tr(
                    "No archived Instants yet.\nViewed or received Instants will be saved here automatically.",
                    "Chưa có Instant nào được lưu.\nInstant đã xem hoặc nhận sẽ tự động lưu tại đây.",
                )
            } else {
                tr("No Instants match the selected person filter.", "Không có Instant nào khớp bộ lọc người gửi.")
            }
            emptyTv.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        }

        fun applyFilter(sender: String?) {
            selectedSender = sender
            entries.clear()
            when (sender) {
                null -> entries.addAll(allEntries)
                "" -> entries.addAll(allEntries.filter { it.sender.isBlank() })
                else -> entries.addAll(allEntries.filter { it.sender == sender })
            }
            filterBtn.text = when (sender) {
                null -> tr("Filter: All ▾", "Lọc: Tất cả ▾")
                "" -> tr("Filter: Unknown ▾", "Lọc: Không rõ ▾")
                else -> "${tr("Filter", "Lọc")}: $sender ▾"
            }
            if (sender == null) {
                M3Ui.pillTextStyle(filterBtn, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant)
            } else {
                M3Ui.pillTextStyle(filterBtn, pal.secondaryContainer, pal.onSecondaryContainer)
            }
            updateSubtitle()
            updateEmptyState()
            updateExportLabels()
            adapter.notifyDataSetChanged()
        }

        selectAllBtn = TextView(ctx).apply {
            text = tr("Select all", "Chọn hết")
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(12), px(7), px(12), px(7))
            M3Ui.pillTextStyle(this, pal.secondaryContainer, pal.onSecondaryContainer)
            visibility = View.GONE
            setOnClickListener {
                val allVisibleSelected = entries.isNotEmpty() && entries.all { it.id in selectedIds }
                if (allVisibleSelected) {
                    entries.forEach { selectedIds.remove(it.id) }
                } else {
                    entries.forEach { selectedIds.add(it.id) }
                }
                updateSelectionUi()
                adapter.notifyDataSetChanged()
            }
        }

        clearBtn = TextView(ctx).apply {
            text = tr("Clear", "Xóa")
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(12), px(7), px(12), px(7))
            M3Ui.pillTextStyle(this, pal.errorContainer, pal.onErrorContainer)
            setOnClickListener {
                if (allEntries.isEmpty()) return@setOnClickListener
                val doClearAll = {
                    M3Ui.showExpressiveDialog(
                        ctx = ctx,
                        title = tr("Clear Instants Vault?", "Xóa toàn bộ Kho Instant?"),
                        message = tr(
                            "Delete all ${allEntries.size} archived Instants from the vault?",
                            "Xóa tất cả ${allEntries.size} Instant đã lưu khỏi kho?",
                        ),
                        positiveText = tr("Clear all", "Xóa hết"),
                        destructive = true,
                        onPositive = {
                            InstantsVault.clearAll(ctx)
                            allEntries.clear()
                            entries.clear()
                            selectedSender = null
                            thumbCache.evictAll()
                            applyFilter(null)
                            Toast.makeText(ctx, tr("Vault cleared", "Đã xóa kho"), Toast.LENGTH_SHORT).show()
                        },
                    )
                }
                val sender = selectedSender
                if (sender == null) {
                    doClearAll()
                } else {
                    val personLabel = if (sender.isEmpty()) tr("Unknown", "Không rõ") else sender
                    val personCount = entries.size
                    M3Ui.showExpressiveChoiceDialog(
                        ctx = ctx,
                        title = tr("Clear Instants", "Xóa Instant"),
                        items = listOf(
                            tr("Clear $personLabel ($personCount)", "Xóa của $personLabel ($personCount)"),
                            tr("Clear all (${allEntries.size})", "Xóa tất cả (${allEntries.size})"),
                        ),
                        selectedIndex = -1,
                        onSelect = { which ->
                            if (which == 0) {
                                M3Ui.showExpressiveDialog(
                                    ctx = ctx,
                                    title = tr("Clear $personLabel?", "Xóa của $personLabel?"),
                                    message = tr(
                                        "Delete all $personCount archived Instant(s) from $personLabel?",
                                        "Xóa tất cả $personCount Instant của $personLabel khỏi kho?",
                                    ),
                                    positiveText = tr("Delete", "Xóa"),
                                    destructive = true,
                                    onPositive = {
                                        val ids = entries.map { it.id }
                                        InstantsVault.deleteEntries(ctx, ids)
                                        ids.forEach { thumbCache.remove(it) }
                                        val idSet = ids.toHashSet()
                                        allEntries.removeAll { it.id in idSet }
                                        entries.clear()
                                        applyFilter(null)
                                        Toast.makeText(ctx, tr("Deleted $personCount item(s)", "Đã xóa $personCount mục"), Toast.LENGTH_SHORT).show()
                                    },
                                )
                            } else {
                                doClearAll()
                            }
                        },
                    )
                }
            }
        }

        val closeBtn = M3Ui.expressiveOverlayIconButton(
            ctx = ctx,
            iconRes = android.R.drawable.ic_menu_close_clear_cancel,
            containerColor = pal.surfaceContainerHigh,
            iconColor = pal.onSurface,
            strokeColor = pal.outlineVariant,
        ) {
            if (selectionMode) exitSelectionMode() else dialog.dismiss()
        }

        header.addView(titleCol)
        header.addView(selectAllBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        header.addView(clearBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        header.addView(closeBtn, LinearLayout.LayoutParams(px(40), px(40)))
        root.addView(header)

        // Expressive Filter + Export Action Strip
        val actionBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(4), px(16), px(12))
            setBackgroundColor(pal.surface)
        }
        filterBtn = TextView(ctx).apply {
            text = tr("Filter: All ▾", "Lọc: Tất cả ▾")
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(14), px(8), px(14), px(8))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant)
            setOnClickListener {
                val counts = LinkedHashMap<String, Int>()
                var unknownCount = 0
                for (e in allEntries) {
                    val s = e.sender.trim()
                    if (s.isEmpty()) unknownCount++ else counts[s] = (counts[s] ?: 0) + 1
                }
                val sortedSenders = counts.entries
                    .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
                val items = ArrayList<M3Ui.AvatarChoiceItem>()
                val values = ArrayList<String?>()
                items.add(
                    M3Ui.AvatarChoiceItem(
                        title = tr("All", "Tất cả"),
                        subtitle = tr("${allEntries.size} saved", "${allEntries.size} đã lưu"),
                        fallbackGlyph = "✦",
                        avatar = null,
                    )
                )
                values.add(null)
                for ((name, cnt) in sortedSenders) {
                    items.add(
                        M3Ui.AvatarChoiceItem(
                            title = name,
                            subtitle = tr("$cnt saved", "$cnt đã lưu"),
                            fallbackGlyph = name,
                            avatar = loadAvatarBitmap(ctx, name),
                        )
                    )
                    values.add(name)
                }
                if (unknownCount > 0) {
                    items.add(
                        M3Ui.AvatarChoiceItem(
                            title = tr("Unknown", "Không rõ"),
                            subtitle = tr("$unknownCount saved", "$unknownCount đã lưu"),
                            fallbackGlyph = "?",
                            avatar = null,
                        )
                    )
                    values.add("")
                }
                val checkedIdx = values.indexOf(selectedSender).coerceAtLeast(0)
                M3Ui.showExpressiveAvatarChoiceDialog(
                    ctx = ctx,
                    title = tr("Filter by person", "Lọc theo người gửi"),
                    items = items,
                    selectedIndex = checkedIdx,
                    onSelect = { which -> applyFilter(values[which]) },
                )
            }
        }
        exportFilteredBtn = TextView(ctx).apply {
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(14), px(8), px(14), px(8))
            M3Ui.pillTextStyle(this, pal.tertiaryContainer, pal.onTertiaryContainer)
            visibility = View.GONE
            setOnClickListener {
                if (entries.isEmpty()) {
                    Toast.makeText(ctx, tr("Nothing to export", "Không có mục nào để xuất"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val filterDesc = when (selectedSender) {
                    null -> ""
                    "" -> tr(" from Unknown", " của Không rõ")
                    else -> tr(" from $selectedSender", " của $selectedSender")
                }
                M3Ui.showExpressiveDialog(
                    ctx = ctx,
                    title = tr("Export to Gallery?", "Xuất ra Thư viện?"),
                    message = tr("Export ${entries.size} item(s)$filterDesc to your device Gallery?", "Xuất ${entries.size} mục$filterDesc ra Thư viện máy?"),
                    positiveText = tr("Export", "Xuất"),
                    onPositive = {
                        Toast.makeText(ctx, tr("Exporting ${entries.size} item(s)...", "Đang xuất ${entries.size} mục..."), Toast.LENGTH_SHORT).show()
                        InstantsVault.exportAllToGallery(ctx.applicationContext, entries)
                    },
                )
            }
        }
        exportAllBtn = TextView(ctx).apply {
            text = "${tr("Export all", "Xuất tất cả")} (${allEntries.size})"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(14), px(8), px(14), px(8))
            M3Ui.pillTextStyle(this, pal.primaryContainer, pal.onPrimaryContainer)
            setOnClickListener {
                if (allEntries.isEmpty()) {
                    Toast.makeText(ctx, tr("Nothing to export", "Không có mục nào để xuất"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                M3Ui.showExpressiveDialog(
                    ctx = ctx,
                    title = tr("Export all to Gallery?", "Xuất tất cả ra Thư viện?"),
                    message = tr("Export all ${allEntries.size} item(s) in the vault to your device Gallery?", "Xuất tất cả ${allEntries.size} mục trong kho ra Thư viện máy?"),
                    positiveText = tr("Export", "Xuất"),
                    onPositive = {
                        Toast.makeText(ctx, tr("Exporting ${allEntries.size} item(s)...", "Đang xuất ${allEntries.size} mục..."), Toast.LENGTH_SHORT).show()
                        InstantsVault.exportAllToGallery(ctx.applicationContext, allEntries)
                    },
                )
            }
        }
        selectBtn = TextView(ctx).apply {
            text = tr("Select", "Chọn")
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(14), px(8), px(14), px(8))
            M3Ui.pillTextStyle(this, pal.secondaryContainer, pal.onSecondaryContainer)
            setOnClickListener {
                if (entries.isEmpty()) {
                    Toast.makeText(ctx, tr("Nothing to select", "Không có mục nào để chọn"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                enterSelectionMode()
            }
        }
        actionBar.addView(filterBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        actionBar.addView(selectBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        actionBar.addView(exportFilteredBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        val backupZipBtn = TextView(ctx).apply {
            text = tr("Backup ZIP", "Sao lưu ZIP")
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(14), px(8), px(14), px(8))
            M3Ui.pillTextStyle(this, pal.secondaryContainer, pal.onSecondaryContainer)
            setOnClickListener {
                val target = if (selectedSender == null) allEntries else entries
                if (target.isEmpty()) {
                    Toast.makeText(ctx, tr("Nothing to backup", "Không có mục nào để sao lưu"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                M3Ui.showExpressiveDialog(
                    ctx = ctx,
                    title = tr("Backup as .zip?", "Sao lưu thành .zip?"),
                    message = tr(
                        "Save ${target.size} item(s) + avatars to Downloads/GroupStickerFix/ as a .zip file (use Restore ZIP to recover after clearing app data or reinstalling).",
                        "Lưu ${target.size} mục + ảnh đại diện vào Downloads/GroupStickerFix/ dưới dạng tệp .zip (dùng Khôi phục ZIP để khôi phục sau khi xóa dữ liệu hoặc cài lại app).",
                    ),
                    positiveText = tr("Backup ZIP", "Sao lưu ZIP"),
                    onPositive = {
                        Toast.makeText(ctx, tr("Creating backup .zip...", "Đang tạo tệp sao lưu .zip..."), Toast.LENGTH_SHORT).show()
                        InstantsVault.exportBackupZip(ctx.applicationContext, target)
                    },
                )
            }
        }
        val restoreZipBtn = TextView(ctx).apply {
            text = tr("Restore ZIP", "Khôi phục ZIP")
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(14), px(8), px(14), px(8))
            M3Ui.pillTextStyle(this, pal.surfaceContainerHigh, pal.onSurface, pal.outlineVariant)
            setOnClickListener {
                val act = findActivity(ctx)
                if (act == null) {
                    Toast.makeText(ctx, tr("Cannot open file picker here", "Không thể mở trình chọn tệp tại đây"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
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
                    Toast.makeText(ctx, tr("Failed to open picker: ${t.message}", "Không thể mở tệp: ${t.message}"), Toast.LENGTH_SHORT).show()
                }
            }
        }
        actionBar.addView(exportAllBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        actionBar.addView(backupZipBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(8)
        })
        actionBar.addView(restoreZipBtn)
        actionScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(pal.surface)
            addView(actionBar)
        }
        root.addView(actionScroll)

        val dateFmt = SimpleDateFormat("MMM d", Locale.getDefault())
        val cellSize = (ctx.resources.displayMetrics.widthPixels - px(24)) / 3
        val cardRadius = px(18).toFloat()

        adapter = object : BaseAdapter() {
            override fun getCount(): Int = entries.size
            override fun getItem(position: Int): Any = entries[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val entry = entries[position]
                val cell = (convertView as? FrameLayout) ?: FrameLayout(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(cellSize, cellSize)
                    background = M3Ui.roundedBg(pal.surfaceContainer, cardRadius, pal.outlineVariant, 1)
                    M3Ui.clipRounded(this, cardRadius)
                    val imgView = ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                    }
                    addView(
                        imgView,
                        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                    )
                    val checkView = TextView(ctx).apply {
                        textSize = 12f
                        setTypeface(typeface, Typeface.BOLD)
                        gravity = Gravity.CENTER
                    }
                    addView(
                        checkView,
                        FrameLayout.LayoutParams(px(22), px(22), Gravity.TOP or Gravity.START).apply {
                            topMargin = px(8)
                            marginStart = px(8)
                        },
                    )
                    val badgeView = TextView(ctx).apply {
                        text = "▶"
                        textSize = 11f
                        setTextColor(pal.onPrimaryContainer)
                        setPadding(px(7), px(3), px(7), px(3))
                        background = M3Ui.roundedBg(0xCC1C1E26.toInt(), px(999).toFloat(), 0x44FFFFFF, 1)
                    }
                    addView(
                        badgeView,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.TOP or Gravity.END,
                        ).apply {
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
                        setTextColor(pal.onSurface)
                        setTypeface(typeface, Typeface.BOLD)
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
                        checkTv.background = M3Ui.roundedBg(pal.primary, px(11).toFloat())
                        cell.foreground = M3Ui.roundedBg(0, cardRadius, pal.primary, px(3))
                        cell.scaleX = 0.94f
                        cell.scaleY = 0.94f
                    } else {
                        checkTv.text = ""
                        checkTv.background = M3Ui.roundedBg(0x66111217.toInt(), px(11).toFloat(), 0xCCFFFFFF.toInt(), px(2))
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

                // Async avatar loading (zero disk I/O on UI thread)
                val avKey = entry.sender.trim().lowercase()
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
                                        mainHandler.post { adapter.notifyDataSetChanged() }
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
                iv.setTag(0x47530002, entry.id)
                val cached = thumbCache.get(entry.id)
                if (cached != null) {
                    iv.setImageBitmap(cached)
                } else {
                    iv.setImageBitmap(null)
                    if (inFlightThumbs.add(entry.id)) {
                        thumbExec.execute {
                            try {
                                val bmp = decodeThumb(file, entry.isVideo, cellSize)
                                if (bmp != null) {
                                    thumbCache.put(entry.id, bmp)
                                    mainHandler.post {
                                        if (iv.getTag(0x47530002) == entry.id) {
                                            iv.setImageBitmap(bmp)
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

        val grid = GridView(ctx).apply {
            numColumns = 3
            horizontalSpacing = px(6)
            verticalSpacing = px(6)
            setPadding(px(6), px(6), px(6), px(20))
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
            background = M3Ui.roundedBg(pal.surfaceContainerHigh, px(28).toFloat(), pal.outlineVariant, 1)
            elevation = px(10).toFloat()
            setPadding(px(12), px(10), px(12), px(10))
            visibility = View.GONE
        }
        selExportBtn = TextView(ctx).apply {
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(16), px(10), px(16), px(10))
            M3Ui.pillTextStyle(this, pal.primaryContainer, pal.onPrimaryContainer)
            setOnClickListener {
                val chosen = entries.filter { it.id in selectedIds }
                if (chosen.isEmpty()) return@setOnClickListener
                M3Ui.showExpressiveDialog(
                    ctx = ctx,
                    title = tr("Export selected to Gallery?", "Xuất mục đã chọn ra Thư viện?"),
                    message = tr("Export ${chosen.size} selected item(s) to your device Gallery?", "Xuất ${chosen.size} mục đã chọn ra Thư viện máy?"),
                    positiveText = tr("Export", "Xuất"),
                    onPositive = {
                        Toast.makeText(ctx, tr("Exporting ${chosen.size} item(s)...", "Đang xuất ${chosen.size} mục..."), Toast.LENGTH_SHORT).show()
                        InstantsVault.exportAllToGallery(ctx.applicationContext, chosen)
                        exitSelectionMode()
                    },
                    dark = dark,
                )
            }
        }
        selDeleteBtn = TextView(ctx).apply {
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(16), px(10), px(16), px(10))
            M3Ui.pillTextStyle(this, pal.errorContainer, pal.onErrorContainer)
            setOnClickListener {
                val count = selectedIds.size
                if (count == 0) return@setOnClickListener
                M3Ui.showExpressiveDialog(
                    ctx = ctx,
                    title = tr("Delete selected Instants?", "Xóa các Instant đã chọn?"),
                    message = tr("Delete $count selected item(s) from the vault?", "Xóa $count mục đã chọn khỏi kho?"),
                    positiveText = tr("Delete", "Xóa"),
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
                        Toast.makeText(ctx, tr("Deleted $count item(s)", "Đã xóa $count mục"), Toast.LENGTH_SHORT).show()
                    },
                    dark = dark,
                )
            }
        }
        selectionDock.addView(selExportBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = px(10)
        })
        selectionDock.addView(selDeleteBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        root.addView(emptyTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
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
        M3Ui.applySystemBars(dialog.window, pal.surface, dark)
    }

    private fun showFullScreen(
        ctx: Context,
        allEntries: List<InstantsVault.Entry>,
        entries: MutableList<InstantsVault.Entry>,
        startIndex: Int,
        onChanged: (deletedId: String?) -> Unit,
    ) {
        val vi = Strings.isVietnamese(ctx)
        fun tr(en: String, viStr: String) = Strings.pick(vi, en, viStr)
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
            setPadding(px(14), px(14), px(14), px(12))
            setBackgroundColor(0x99000000.toInt())
        }
        val backBtn = M3Ui.expressiveOverlayIconButton(
            ctx = ctx,
            iconRes = android.R.drawable.ic_menu_close_clear_cancel,
            containerColor = pal.surfaceContainerHigh,
            iconColor = pal.onSurface,
            strokeColor = pal.outlineVariant,
        ) {
            try { videoView.stopPlayback() } catch (_: Throwable) {}
            viewer.dismiss()
        }
        val infoTv = TextView(ctx).apply {
            textSize = 13.5f
            setTextColor(pal.onSurface)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(px(12), 0, px(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val viewerAvatarHolder = FrameLayout(ctx).apply {
            visibility = View.GONE
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(px(40), px(40)))
        topBar.addView(viewerAvatarHolder, LinearLayout.LayoutParams(px(34), px(34)).apply {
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
            background = M3Ui.roundedBg(0xDD1C1E26.toInt(), px(28).toFloat(), pal.outlineVariant, 1)
            elevation = px(8).toFloat()
            setPadding(px(10), px(8), px(10), px(8))
        }

        lateinit var renderCurrent: () -> Unit

        val prevBtn = M3Ui.expressiveOverlayIconButton(
            ctx = ctx,
            iconRes = android.R.drawable.ic_media_previous,
            containerColor = pal.surfaceContainerHigh,
            iconColor = pal.onSurface,
            strokeColor = 0,
        ) {
            if (idx > 0) {
                idx--
                renderCurrent()
            }
        }
        val nextBtn = M3Ui.expressiveOverlayIconButton(
            ctx = ctx,
            iconRes = android.R.drawable.ic_media_next,
            containerColor = pal.surfaceContainerHigh,
            iconColor = pal.onSurface,
            strokeColor = 0,
        ) {
            if (idx < entries.size - 1) {
                idx++
                renderCurrent()
            }
        }
        val spacer = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        val saveBtn = M3Ui.expressiveOverlayIconButton(
            ctx = ctx,
            iconRes = android.R.drawable.stat_sys_download,
            containerColor = pal.primaryContainer,
            iconColor = pal.onPrimaryContainer,
            strokeColor = 0,
        ) {
            val e = entries.getOrNull(idx) ?: return@expressiveOverlayIconButton
            val file = InstantsVault.fileFor(ctx, e)
            if (!file.exists()) {
                Toast.makeText(ctx, tr("File missing", "Không tìm thấy tệp"), Toast.LENGTH_SHORT).show()
                return@expressiveOverlayIconButton
            }
            Toast.makeText(ctx, tr("Saving to Gallery...", "Đang lưu vào Thư viện..."), Toast.LENGTH_SHORT).show()
            InstantsVault.saveLocalFileToGallery(ctx.applicationContext, file, e.isVideo)
        }
        val delBtn = M3Ui.expressiveOverlayIconButton(
            ctx = ctx,
            iconRes = android.R.drawable.ic_menu_delete,
            containerColor = pal.errorContainer,
            iconColor = pal.onErrorContainer,
            strokeColor = 0,
        ) {
            val e = entries.getOrNull(idx) ?: return@expressiveOverlayIconButton
            M3Ui.showExpressiveDialog(
                ctx = ctx,
                title = tr("Delete this Instant?", "Xóa Instant này?"),
                message = tr("Remove this Instant from the vault?", "Xóa Instant này khỏi kho lưu trữ?"),
                positiveText = tr("Delete", "Xóa"),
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
                    Toast.makeText(ctx, tr("Deleted from Vault", "Đã xóa khỏi Kho"), Toast.LENGTH_SHORT).show()
                },
            )
        }

        val btnSize = px(44)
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
                viewerAvatarHolder.addView(M3Ui.createAvatarView(ctx, pal, 34, sender, loadAvatarBitmap(ctx, sender)))
                viewerAvatarHolder.visibility = View.VISIBLE
            } else {
                viewerAvatarHolder.visibility = View.GONE
            }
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
            if (isVideo) {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(file.absolutePath)
                    mmr.getFrameAtTime(0)
                } finally {
                    mmr.release()
                }
            } else {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                var sample = 1
                while (opts.outWidth / (sample * 2) >= size && opts.outHeight / (sample * 2) >= size) sample *= 2
                BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        } catch (_: Throwable) {
            null
        }
    }
}
