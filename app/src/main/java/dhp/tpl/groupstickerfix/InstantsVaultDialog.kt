package dhp.tpl.groupstickerfix

import android.app.AlertDialog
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
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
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
 * In-Messenger Mod Vault UI: 3-column grid of all archived Instants (even if watched,
 * expired, or deleted), plus a full-screen card-style viewer with Save to Gallery and Delete.
 */
object InstantsVaultDialog {
    private val thumbExec = Executors.newFixedThreadPool(2)
    private val thumbCache = LruCache<String, Bitmap>(64)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun show(ctx: Context) {
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val dialog = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val allEntries = InstantsVault.listEntries(ctx).toMutableList()
        val entries = allEntries.toMutableList()
        var selectedSender: String? = null // null = All, "" = Unknown, non-empty = sender name

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF101010.toInt())
        }

        // Top bar
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(40), px(12), px(12))
            setBackgroundColor(0xFF181818.toInt())
        }

        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(ctx).apply {
            text = "Instants Vault"
            textSize = 18f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        }
        val subTv = TextView(ctx).apply {
            textSize = 12f
            setTextColor(0xAAFFFFFF.toInt())
        }
        titleCol.addView(titleTv)
        titleCol.addView(subTv)

        fun updateSubtitle() {
            val totalMb = entries.sumOf { it.sizeBytes } / (1024.0 * 1024.0)
            val suffix = if (selectedSender != null) " (filtered from ${allEntries.size})" else ""
            subTv.text = String.format(Locale.US, "%d saved · %.1f MB%s", entries.size, totalMb, suffix)
        }
        updateSubtitle()

        val emptyTv = TextView(ctx).apply {
            text = "No archived Instants yet.\nViewed or received Instants will be saved here automatically."
            textSize = 14f
            setTextColor(0x99FFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(px(32), px(64), px(32), px(64))
            visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        }

        lateinit var adapter: BaseAdapter
        lateinit var filterBtn: TextView
        lateinit var exportAllBtn: TextView
        lateinit var exportFilteredBtn: TextView

        fun updateExportLabels() {
            exportAllBtn.text = "Export all (${allEntries.size})"
            if (selectedSender == null) {
                exportFilteredBtn.visibility = View.GONE
            } else {
                val label = if (selectedSender == "") "Unknown" else selectedSender
                exportFilteredBtn.text = "Export $label (${entries.size})"
                exportFilteredBtn.visibility = View.VISIBLE
            }
        }

        fun updateEmptyState() {
            emptyTv.text = if (allEntries.isEmpty()) {
                "No archived Instants yet.\nViewed or received Instants will be saved here automatically."
            } else {
                "No Instants match the selected person filter."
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
                null -> "Filter: All ▾"
                "" -> "Filter: Unknown ▾"
                else -> "Filter: $sender ▾"
            }
            updateSubtitle()
            updateEmptyState()
            updateExportLabels()
            adapter.notifyDataSetChanged()
        }

        val clearBtn = TextView(ctx).apply {
            text = "Clear all"
            textSize = 13f
            setTextColor(0xFFFF6B6B.toInt())
            setPadding(px(12), px(8), px(12), px(8))
            setOnClickListener {
                if (allEntries.isEmpty()) return@setOnClickListener
                AlertDialog.Builder(ctx)
                    .setTitle("Clear Instants Vault?")
                    .setMessage("Delete all ${allEntries.size} archived Instants from the vault?")
                    .setPositiveButton("Clear all") { _, _ ->
                        InstantsVault.clearAll(ctx)
                        allEntries.clear()
                        entries.clear()
                        selectedSender = null
                        thumbCache.evictAll()
                        applyFilter(null)
                        Toast.makeText(ctx, "Vault cleared", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }

        val closeBtn = ImageButton(ctx).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(px(8), px(8), px(8), px(8))
            setOnClickListener { dialog.dismiss() }
        }

        header.addView(titleCol)
        header.addView(clearBtn)
        header.addView(closeBtn)
        root.addView(header)

        // Filter + Export All bar
        val actionBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(6), px(16), px(10))
            setBackgroundColor(0xFF141414.toInt())
        }
        filterBtn = TextView(ctx).apply {
            text = "Filter: All ▾"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(px(12), px(6), px(12), px(6))
            background = GradientDrawable().apply {
                cornerRadius = px(16).toFloat()
                setColor(0xFF282828.toInt())
            }
            setOnClickListener {
                val counts = LinkedHashMap<String, Int>()
                var unknownCount = 0
                for (e in allEntries) {
                    val s = e.sender.trim()
                    if (s.isEmpty()) unknownCount++ else counts[s] = (counts[s] ?: 0) + 1
                }
                val sortedSenders = counts.entries
                    .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
                val labels = ArrayList<String>()
                val values = ArrayList<String?>()
                labels.add("All (${allEntries.size})")
                values.add(null)
                for ((name, cnt) in sortedSenders) {
                    labels.add("$name ($cnt)")
                    values.add(name)
                }
                if (unknownCount > 0) {
                    labels.add("Unknown ($unknownCount)")
                    values.add("")
                }
                val checkedIdx = values.indexOf(selectedSender).coerceAtLeast(0)
                AlertDialog.Builder(ctx)
                    .setTitle("Filter by person")
                    .setSingleChoiceItems(labels.toTypedArray(), checkedIdx) { dlg, which ->
                        applyFilter(values[which])
                        dlg.dismiss()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        exportFilteredBtn = TextView(ctx).apply {
            textSize = 13f
            setTextColor(0xFF81C784.toInt())
            setPadding(px(12), px(6), px(12), px(6))
            background = GradientDrawable().apply {
                cornerRadius = px(16).toFloat()
                setColor(0xFF1F2D22.toInt())
            }
            visibility = View.GONE
            setOnClickListener {
                if (entries.isEmpty()) {
                    Toast.makeText(ctx, "Nothing to export", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val filterDesc = when (selectedSender) {
                    null -> ""
                    "" -> " from Unknown"
                    else -> " from $selectedSender"
                }
                AlertDialog.Builder(ctx)
                    .setTitle("Export to Gallery?")
                    .setMessage("Export ${entries.size} item(s)$filterDesc to your device Gallery?")
                    .setPositiveButton("Export") { _, _ ->
                        Toast.makeText(ctx, "Exporting ${entries.size} item(s)...", Toast.LENGTH_SHORT).show()
                        InstantsVault.exportAllToGallery(ctx.applicationContext, entries)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        exportAllBtn = TextView(ctx).apply {
            text = "Export all (${allEntries.size})"
            textSize = 13f
            setTextColor(0xFF64B5F6.toInt())
            setPadding(px(12), px(6), px(12), px(6))
            background = GradientDrawable().apply {
                cornerRadius = px(16).toFloat()
                setColor(0xFF202A36.toInt())
            }
            setOnClickListener {
                if (allEntries.isEmpty()) {
                    Toast.makeText(ctx, "Nothing to export", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                AlertDialog.Builder(ctx)
                    .setTitle("Export all to Gallery?")
                    .setMessage("Export all ${allEntries.size} item(s) in the vault to your device Gallery?")
                    .setPositiveButton("Export") { _, _ ->
                        Toast.makeText(ctx, "Exporting ${allEntries.size} item(s)...", Toast.LENGTH_SHORT).show()
                        InstantsVault.exportAllToGallery(ctx.applicationContext, allEntries)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        actionBar.addView(filterBtn)
        actionBar.addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        actionBar.addView(exportFilteredBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = px(6)
        })
        actionBar.addView(exportAllBtn)
        root.addView(actionBar)

        val dateFmt = SimpleDateFormat("MMM d", Locale.getDefault())
        val cellSize = (ctx.resources.displayMetrics.widthPixels - px(16)) / 3

        adapter = object : BaseAdapter() {
            override fun getCount(): Int = entries.size
            override fun getItem(position: Int): Any = entries[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val entry = entries[position]
                val cell = (convertView as? FrameLayout) ?: FrameLayout(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(cellSize, cellSize)
                    setBackgroundColor(0xFF222222.toInt())
                    addView(
                        ImageView(ctx).apply {
                            tag = "img"
                            scaleType = ImageView.ScaleType.CENTER_CROP
                        },
                        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                    )
                    addView(
                        TextView(ctx).apply {
                            tag = "badge"
                            text = "▶"
                            textSize = 14f
                            setTextColor(Color.WHITE)
                            setPadding(px(6), px(2), px(6), px(2))
                            background = GradientDrawable().apply {
                                cornerRadius = px(8).toFloat()
                                setColor(0x99000000.toInt())
                            }
                        },
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.TOP or Gravity.END,
                        ).apply {
                            topMargin = px(6)
                            marginEnd = px(6)
                        },
                    )
                    addView(
                        TextView(ctx).apply {
                            tag = "date"
                            textSize = 10f
                            setTextColor(Color.WHITE)
                            setPadding(px(6), px(2), px(6), px(2))
                            setBackgroundColor(0x88000000.toInt())
                        },
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM or Gravity.START,
                        ).apply {
                            bottomMargin = px(4)
                            marginStart = px(4)
                        },
                    )
                }

                val iv = cell.findViewWithTag<ImageView>("img")
                val badge = cell.findViewWithTag<TextView>("badge")
                val dateTv = cell.findViewWithTag<TextView>("date")

                badge.visibility = if (entry.isVideo) View.VISIBLE else View.GONE
                val dStr = dateFmt.format(Date(entry.savedAt))
                dateTv.text = if (entry.sender.isNotBlank()) "${entry.sender} · $dStr" else dStr

                val file = InstantsVault.fileFor(ctx, entry)
                iv.setTag(0x47530002, entry.id)
                val cached = thumbCache.get(entry.id)
                if (cached != null) {
                    iv.setImageBitmap(cached)
                } else {
                    iv.setImageBitmap(null)
                    thumbExec.execute {
                        val bmp = decodeThumb(file, entry.isVideo, cellSize)
                        if (bmp != null) {
                            thumbCache.put(entry.id, bmp)
                            mainHandler.post {
                                if (iv.getTag(0x47530002) == entry.id) {
                                    iv.setImageBitmap(bmp)
                                }
                            }
                        }
                    }
                }
                return cell
            }
        }

        val grid = GridView(ctx).apply {
            numColumns = 3
            horizontalSpacing = px(4)
            verticalSpacing = px(4)
            setPadding(px(4), px(4), px(4), px(16))
            clipToPadding = false
            this.adapter = adapter
            setOnItemClickListener { _, _, pos, _ ->
                if (pos in entries.indices) {
                    showFullScreen(ctx, allEntries, entries, pos) { deletedId ->
                        if (deletedId != null) allEntries.removeAll { it.id == deletedId }
                        updateSubtitle()
                        updateEmptyState()
                        updateExportLabels()
                        adapter.notifyDataSetChanged()
                    }
                }
            }
        }

        root.addView(emptyTv)
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        dialog.setContentView(root)
        dialog.show()
    }

    private fun showFullScreen(
        ctx: Context,
        allEntries: List<InstantsVault.Entry>,
        entries: MutableList<InstantsVault.Entry>,
        startIndex: Int,
        onChanged: (deletedId: String?) -> Unit,
    ) {
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val fullDateFmt = SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault())

        var idx = startIndex
        val viewer = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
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

        // Top overlay bar: close + timestamp
        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(40), px(16), px(12))
            setBackgroundColor(0x66000000)
        }
        val backBtn = ImageButton(ctx).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(px(8), px(8), px(8), px(8))
            setOnClickListener {
                try { videoView.stopPlayback() } catch (_: Throwable) {}
                viewer.dismiss()
            }
        }
        val infoTv = TextView(ctx).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(px(8), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val exportPersonBtn = TextView(ctx).apply {
            textSize = 12f
            setTextColor(0xFF64B5F6.toInt())
            setPadding(px(10), px(5), px(10), px(5))
            background = GradientDrawable().apply {
                cornerRadius = px(14).toFloat()
                setColor(0x99202A36.toInt())
            }
            visibility = View.GONE
            setOnClickListener {
                val e = entries.getOrNull(idx) ?: return@setOnClickListener
                val sender = e.sender.trim()
                if (sender.isEmpty()) return@setOnClickListener
                val personEntries = allEntries.filter { it.sender.trim() == sender }
                if (personEntries.isEmpty()) return@setOnClickListener
                AlertDialog.Builder(ctx)
                    .setTitle("Export all from $sender?")
                    .setMessage("Export all ${personEntries.size} Instant(s) from $sender to your device Gallery?")
                    .setPositiveButton("Export") { _, _ ->
                        Toast.makeText(ctx, "Exporting ${personEntries.size} item(s)...", Toast.LENGTH_SHORT).show()
                        InstantsVault.exportAllToGallery(ctx.applicationContext, personEntries)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        topBar.addView(backBtn)
        topBar.addView(infoTv)
        topBar.addView(exportPersonBtn)
        root.addView(
            topBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP),
        )

        fun circleBtn(iconRes: Int, onClick: () -> Unit): ImageButton = ImageButton(ctx).apply {
            setImageResource(iconRes)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x99000000.toInt())
            }
            setPadding(px(10), px(10), px(10), px(10))
            setOnClickListener { onClick() }
        }

        // Bottom controls: Prev, Next, Save to Gallery, Delete
        val bottomBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(12), px(16), px(36))
        }

        lateinit var renderCurrent: () -> Unit

        val prevBtn = circleBtn(android.R.drawable.ic_media_previous) {
            if (idx > 0) {
                idx--
                renderCurrent()
            }
        }
        val nextBtn = circleBtn(android.R.drawable.ic_media_next) {
            if (idx < entries.size - 1) {
                idx++
                renderCurrent()
            }
        }
        val spacer = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        val saveBtn = circleBtn(android.R.drawable.stat_sys_download) {
            val e = entries.getOrNull(idx) ?: return@circleBtn
            val file = InstantsVault.fileFor(ctx, e)
            if (!file.exists()) {
                Toast.makeText(ctx, "File missing", Toast.LENGTH_SHORT).show()
                return@circleBtn
            }
            Toast.makeText(ctx, "Saving to Gallery...", Toast.LENGTH_SHORT).show()
            InstantsVault.saveLocalFileToGallery(ctx.applicationContext, file, e.isVideo)
        }
        val delBtn = circleBtn(android.R.drawable.ic_menu_delete) {
            val e = entries.getOrNull(idx) ?: return@circleBtn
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
            Toast.makeText(ctx, "Deleted from Vault", Toast.LENGTH_SHORT).show()
        }

        val btnSize = px(44)
        bottomBar.addView(prevBtn, LinearLayout.LayoutParams(btnSize, btnSize).apply { marginEnd = px(10) })
        bottomBar.addView(nextBtn, LinearLayout.LayoutParams(btnSize, btnSize))
        bottomBar.addView(spacer)
        bottomBar.addView(saveBtn, LinearLayout.LayoutParams(btnSize, btnSize).apply { marginEnd = px(10) })
        bottomBar.addView(delBtn, LinearLayout.LayoutParams(btnSize, btnSize))

        root.addView(
            bottomBar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
        )

        renderCurrent = {
            val e = entries[idx]
            val file = InstantsVault.fileFor(ctx, e)
            val prefix = if (e.sender.isNotBlank()) "${e.sender} · " else ""
            infoTv.text = "$prefix${idx + 1}/${entries.size} · ${fullDateFmt.format(Date(e.savedAt))}"
            val sender = e.sender.trim()
            if (sender.isNotEmpty()) {
                val cnt = allEntries.count { it.sender.trim() == sender }
                exportPersonBtn.text = "Export $sender ($cnt)"
                exportPersonBtn.visibility = View.VISIBLE
            } else {
                exportPersonBtn.visibility = View.GONE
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
        viewer.show()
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
