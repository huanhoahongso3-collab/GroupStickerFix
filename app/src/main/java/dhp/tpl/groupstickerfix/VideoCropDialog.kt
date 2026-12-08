package dhp.tpl.groupstickerfix

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.media.MediaPlayer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XposedBridge
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Interactive 1:1 square video cropper & rotator dialog with fast hardware MediaCodec/GLES
 * transcoding (AFAP operating rate, non-blocking pipeline, 30fps decimation, and zero-copy
 * remux fast path for already-square videos).
 */
object VideoCropDialog {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun show(activity: Activity, srcFile: File, onCropped: (File) -> Unit) {
        val ctx = activity
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val meta = readVideoInfo(srcFile)
        val dispW = meta.dispW.coerceAtLeast(1)
        val dispH = meta.dispH.coerceAtLeast(1)
        val outSize = (minOf(dispW, dispH, 720) / 16 * 16).coerceAtLeast(320)

        var panX = 0f // -1f (left) .. +1f (right)
        var panY = 0f // -1f (top) .. +1f (bottom)
        var userRotation = 0 // 0, 90, 180, 270 degrees clockwise
        val cancelled = AtomicBoolean(false)
        var player: MediaPlayer? = null

        fun effWidth() = if (userRotation == 90 || userRotation == 270) dispH else dispW
        fun effHeight() = if (userRotation == 90 || userRotation == 270) dispW else dispH

        val dialog = Dialog(ctx).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setCanceledOnTouchOutside(false)
        }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(16))
            background = GradientDrawable().apply {
                setColor(0xFF141416.toInt())
                cornerRadius = px(20).toFloat()
            }
        }

        val title = TextView(ctx).apply {
            text = "Crop & Rotate Video (1:1)"
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        val subtitle = TextView(ctx).apply {
            setTextColor(0xFFAAAAAA.toInt())
            textSize = 12f
            setPadding(0, px(4), 0, px(12))
        }
        fun updateSubtitle() {
            val rotTag = if (userRotation == 0) "" else "  •  ${userRotation}°"
            subtitle.text = "${effWidth()}×${effHeight()} → ${outSize}×${outSize}$rotTag  •  Drag to crop"
        }
        updateSubtitle()
        root.addView(title)
        root.addView(subtitle)

        val screenW = ctx.resources.displayMetrics.widthPixels
        val boxSize = (screenW - px(64)).coerceIn(px(220), px(340))

        val cropFrame = FrameLayout(ctx).apply {
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, px(24).toFloat())
                }
            }
            setBackgroundColor(Color.BLACK)
        }

        val textureView = TextureView(ctx)

        fun updatePreviewTransform() {
            val vw = textureView.width.toFloat()
            val vh = textureView.height.toFloat()
            if (vw <= 0f || vh <= 0f) return

            val nativeAspect = dispW.toFloat() / dispH.toFloat()
            val scaleX: Float
            val scaleY: Float
            if (nativeAspect >= 1f) {
                scaleX = nativeAspect
                scaleY = 1f
            } else {
                scaleX = 1f
                scaleY = 1f / nativeAspect
            }

            val effAspect = effWidth().toFloat() / effHeight().toFloat()
            val effScaleX = if (effAspect >= 1f) effAspect else 1f
            val effScaleY = if (effAspect < 1f) 1f / effAspect else 1f
            val maxShiftX = (vw * (effScaleX - 1f)) / 2f
            val maxShiftY = (vh * (effScaleY - 1f)) / 2f
            val tx = -panX * maxShiftX
            val ty = -panY * maxShiftY

            val m = Matrix()
            m.setScale(scaleX, scaleY, vw / 2f, vh / 2f)
            if (userRotation != 0) {
                m.postRotate(userRotation.toFloat(), vw / 2f, vh / 2f)
            }
            m.postTranslate(tx, ty)
            textureView.setTransform(m)
            textureView.invalidate()
        }

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                updatePreviewTransform()
                try {
                    val mp = MediaPlayer().apply {
                        setDataSource(srcFile.absolutePath)
                        setSurface(Surface(st))
                        isLooping = true
                        setVolume(0f, 0f)
                        setOnPreparedListener {
                            updatePreviewTransform()
                            it.start()
                        }
                        prepareAsync()
                    }
                    player = mp
                } catch (t: Throwable) {
                    XposedBridge.log("${Resolver.TAG}: VideoCropDialog preview failed: $t")
                }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                updatePreviewTransform()
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                runCatching { player?.release() }
                player = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }

        var lastX = 0f
        var lastY = 0f
        cropFrame.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = ev.x
                    lastY = ev.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - lastX
                    val dy = ev.y - lastY
                    lastX = ev.x
                    lastY = ev.y
                    val effAspect = effWidth().toFloat() / effHeight().toFloat()
                    if (effAspect > 1f) {
                        val maxShift = (boxSize * (effAspect - 1f)) / 2f
                        if (maxShift > 1f) {
                            panX = (panX - dx / maxShift).coerceIn(-1f, 1f)
                        }
                    } else if (effAspect < 1f) {
                        val maxShift = (boxSize * (1f / effAspect - 1f)) / 2f
                        if (maxShift > 1f) {
                            panY = (panY - dy / maxShift).coerceIn(-1f, 1f)
                        }
                    }
                    updatePreviewTransform()
                    true
                }
                else -> false
            }
        }

        cropFrame.addView(
            textureView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        root.addView(
            cropFrame,
            LinearLayout.LayoutParams(boxSize, boxSize).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )

        val progressText = TextView(ctx).apply {
            setTextColor(0xFFCCCCCC.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, px(10), 0, px(4))
        }
        val progressBar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
        }
        root.addView(progressText)
        root.addView(progressBar)

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(14), 0, 0)
        }
        val rotateBtn = Button(ctx).apply {
            text = "↻ 90°"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(0xFF2B2B30.toInt())
                cornerRadius = px(20).toFloat()
            }
            setPadding(px(14), px(8), px(14), px(8))
        }
        val spacer = View(ctx)
        val cancelBtn = Button(ctx).apply {
            text = "Cancel"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(0xFF2B2B30.toInt())
                cornerRadius = px(20).toFloat()
            }
            setPadding(px(16), px(8), px(16), px(8))
        }
        val cropBtn = Button(ctx).apply {
            text = "Crop & Use"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(0xFF0095F6.toInt())
                cornerRadius = px(20).toFloat()
            }
            setPadding(px(18), px(8), px(18), px(8))
        }

        rotateBtn.setOnClickListener {
            userRotation = (userRotation + 90) % 360
            panX = 0f
            panY = 0f
            updateSubtitle()
            updatePreviewTransform()
        }

        cancelBtn.setOnClickListener {
            cancelled.set(true)
            dialog.dismiss()
        }

        cropBtn.setOnClickListener {
            cropBtn.isEnabled = false
            cropBtn.alpha = 0.5f
            rotateBtn.isEnabled = false
            rotateBtn.alpha = 0.5f
            progressBar.visibility = View.VISIBLE
            progressText.visibility = View.VISIBLE
            progressText.text = "Processing video… 0%"
            runCatching { player?.pause() }

            val curPanX = panX
            val curPanY = panY
            val curRot = userRotation
            val outFile = File(ctx.cacheDir, "gsf_ig_instant_cropped.mp4")

            Thread {
                val startMs = System.currentTimeMillis()
                val ok = if (dispW == dispH && dispW <= 1080) {
                    // Zero-copy fast path: video is already 1:1 square — remux with rotation hint in ~30ms!
                    fastRemuxSquareMp4(
                        srcFile = srcFile,
                        dstFile = outFile,
                        orientationHint = (meta.rotation + curRot) % 360,
                        durationMs = meta.durationMs,
                        cancelled = cancelled,
                        onProgress = { pct ->
                            mainHandler.post {
                                progressBar.progress = pct
                                progressText.text = "Processing video… $pct%"
                            }
                        },
                    )
                } else {
                    transcodeSquareMp4(
                        srcFile = srcFile,
                        dstFile = outFile,
                        meta = meta,
                        outSize = outSize,
                        panX = curPanX,
                        panY = curPanY,
                        userRotation = curRot,
                        cancelled = cancelled,
                        onProgress = { pct ->
                            mainHandler.post {
                                progressBar.progress = pct
                                progressText.text = "Cropping video… $pct%"
                            }
                        },
                    )
                }
                val elapsedMs = System.currentTimeMillis() - startMs
                XposedBridge.log("${Resolver.TAG}: VideoCropDialog finished ok=$ok rot=$curRot elapsed=${elapsedMs}ms")
                mainHandler.post {
                    if (cancelled.get()) return@post
                    dialog.dismiss()
                    if (ok && outFile.exists() && outFile.length() > 1024L) {
                        onCropped(outFile)
                    } else {
                        Toast.makeText(ctx, "Crop failed, using original video", Toast.LENGTH_SHORT).show()
                        onCropped(srcFile)
                    }
                }
            }.start()
        }

        btnRow.addView(rotateBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40)))
        btnRow.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40)).apply {
            marginEnd = px(8)
        })
        btnRow.addView(cropBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40)))
        root.addView(btnRow)

        dialog.setOnDismissListener {
            cancelled.set(true)
            runCatching { player?.release() }
            player = null
        }

        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
    }

    private data class VideoInfo(
        val rawW: Int,
        val rawH: Int,
        val rotation: Int,
        val dispW: Int,
        val dispH: Int,
        val durationMs: Long,
    )

    private fun readVideoInfo(file: File): VideoInfo {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 720
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 5000L
            val (dw, dh) = if (rot == 90 || rot == 270) h to w else w to h
            VideoInfo(w, h, rot, dw, dh, dur)
        } catch (_: Throwable) {
            VideoInfo(720, 720, 0, 720, 720, 5000L)
        } finally {
            runCatching { mmr.release() }
        }
    }

    // -------------------------------------------------------------------------
    // Zero-Copy Fast Remux Path (for already-1:1 videos, with instant rotation)
    // -------------------------------------------------------------------------

    private fun fastRemuxSquareMp4(
        srcFile: File,
        dstFile: File,
        orientationHint: Int,
        durationMs: Long,
        cancelled: AtomicBoolean,
        onProgress: (Int) -> Unit,
    ): Boolean {
        var extractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        try {
            if (dstFile.exists()) dstFile.delete()
            extractor = MediaExtractor().apply { setDataSource(srcFile.absolutePath) }
            muxer = MediaMuxer(dstFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(((orientationHint % 360) + 360) % 360)

            val trackMap = HashMap<Int, Int>()
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    val dstIdx = runCatching { muxer.addTrack(fmt) }.getOrDefault(-1)
                    if (dstIdx >= 0) {
                        trackMap[i] = dstIdx
                        extractor.selectTrack(i)
                    }
                }
            }
            if (trackMap.isEmpty()) return false
            muxer.start()

            val buf = ByteBuffer.allocateDirect(512 * 1024)
            val info = MediaCodec.BufferInfo()
            val totalUs = durationMs.coerceAtLeast(1000L) * 1000L
            var lastPct = -1

            while (!cancelled.get()) {
                buf.clear()
                val size = extractor.readSampleData(buf, 0)
                if (size < 0) break
                val srcTrack = extractor.sampleTrackIndex
                val dstTrack = trackMap[srcTrack]
                if (dstTrack != null) {
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = extractor.sampleTime
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(dstTrack, buf, info)
                    val pct = ((info.presentationTimeUs * 100L) / totalUs).toInt().coerceIn(0, 99)
                    if (pct != lastPct) {
                        lastPct = pct
                        onProgress(pct)
                    }
                }
                extractor.advance()
            }
            onProgress(100)
            return !cancelled.get()
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: fastRemuxSquareMp4 failed: $t")
            return false
        } finally {
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor?.release() }
        }
    }

    // -------------------------------------------------------------------------
    // High-Speed Hardware MediaCodec + GLES20 1:1 Crop & Rotate Transcoder
    // -------------------------------------------------------------------------

    private fun transcodeSquareMp4(
        srcFile: File,
        dstFile: File,
        meta: VideoInfo,
        outSize: Int,
        panX: Float,
        panY: Float,
        userRotation: Int,
        cancelled: AtomicBoolean,
        onProgress: (Int) -> Unit,
    ): Boolean {
        var videoExtractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var renderer: GlCropRenderer? = null
        var decoderSurface: Surface? = null

        try {
            if (dstFile.exists()) dstFile.delete()

            videoExtractor = MediaExtractor().apply { setDataSource(srcFile.absolutePath) }
            var videoTrack = -1
            var videoFormat: MediaFormat? = null
            var audioTrack = -1
            var audioFormat: MediaFormat? = null

            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (videoTrack < 0 && mime.startsWith("video/")) {
                    videoTrack = i
                    videoFormat = fmt
                } else if (audioTrack < 0 && mime.startsWith("audio/")) {
                    audioTrack = i
                    audioFormat = fmt
                }
            }
            if (videoTrack < 0 || videoFormat == null) return false
            videoExtractor.selectTrack(videoTrack)

            // Adaptive bitrate proportional to square output area (faster encode, crisp quality)
            val targetBitrate = (outSize.toLong() * outSize.toLong() * 6L).toInt().coerceIn(1_500_000, 3_500_000)
            fun buildEncFormat(fastRate: Boolean): MediaFormat =
                MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outSize, outSize).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                    if (fastRate) {
                        setInteger(MediaFormat.KEY_PRIORITY, 0)
                        setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
                    }
                }
            encoder = try {
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also {
                    it.configure(buildEncFormat(fastRate = true), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
            } catch (_: Throwable) {
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also {
                    it.configure(buildEncFormat(fastRate = false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
            }
            val encInputSurface = encoder.createInputSurface()
            encoder.start()

            // Compute normalized 1:1 square crop window in rotated display coordinates [0..1]
            val effW = (if (userRotation == 90 || userRotation == 270) meta.dispH else meta.dispW).toFloat()
            val effH = (if (userRotation == 90 || userRotation == 270) meta.dispW else meta.dispH).toFloat()
            val cropW: Float
            val cropH: Float
            val cropLeft: Float
            val cropTop: Float
            if (effW >= effH) {
                cropW = effH / effW
                cropH = 1f
                cropLeft = ((1f - cropW) * (0.5f + 0.5f * panX)).coerceIn(0f, 1f - cropW)
                cropTop = 0f
            } else {
                cropW = 1f
                cropH = effW / effH
                cropLeft = 0f
                cropTop = ((1f - cropH) * (0.5f + 0.5f * panY)).coerceIn(0f, 1f - cropH)
            }

            renderer = GlCropRenderer(encInputSurface, outSize, outSize, cropLeft, cropTop, cropW, cropH, userRotation)
            decoderSurface = Surface(renderer.surfaceTexture)

            val decMime = videoFormat.getString(MediaFormat.KEY_MIME)!!
            // Request AFAP decoding speed on hardware decoder (with safe fallback if unsupported)
            decoder = try {
                val fastDecFmt = videoExtractor.getTrackFormat(videoTrack).apply {
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
                }
                MediaCodec.createDecoderByType(decMime).also {
                    it.configure(fastDecFmt, decoderSurface, null, 0)
                }
            } catch (_: Throwable) {
                MediaCodec.createDecoderByType(decMime).also {
                    it.configure(videoFormat, decoderSurface, null, 0)
                }
            }
            decoder.start()

            // 30fps frame-decimation threshold: skips redundant frames on 60fps/120fps videos (~2x faster)
            val srcFps = runCatching { videoFormat.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(30)
            val minFrameIntervalUs = if (srcFps > 35) 31_000L else 0L
            var lastEncodedPtsUs = Long.MIN_VALUE

            muxer = MediaMuxer(dstFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerVideoTrack = -1
            var muxerAudioTrack = -1
            var muxerStarted = false

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decodeDone = false
            var encodeDone = false
            val totalUs = (meta.durationMs.coerceAtLeast(1000L)) * 1000L
            var lastPct = -1

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) {
                    encoder.signalEndOfInputStream()
                }
                val timeoutUs = if (endOfStream) 2_000L else 0L
                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(encInfo, timeoutUs)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            muxerVideoTrack = muxer.addTrack(encoder.outputFormat)
                            if (audioTrack >= 0 && audioFormat != null) {
                                muxerAudioTrack = runCatching { muxer.addTrack(audioFormat) }.getOrDefault(-1)
                            }
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            val encoded = encoder.getOutputBuffer(outIdx)
                            if (encoded != null && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                encInfo.size > 0 && muxerStarted
                            ) {
                                encoded.position(encInfo.offset)
                                encoded.limit(encInfo.offset + encInfo.size)
                                muxer.writeSampleData(muxerVideoTrack, encoded, encInfo)
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                encodeDone = true
                                break
                            }
                        }
                    }
                }
            }

            // Tight non-blocking pipeline: batch-feed decoder, render & decimate frames, drain encoder with 0us stalls
            while (!encodeDone && !cancelled.get()) {
                var didWork = false

                // 1. Saturate decoder input queue without stalling
                while (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(0L)
                    if (inIdx < 0) break
                    didWork = true
                    val buf = decoder.getInputBuffer(inIdx)!!
                    val sampleSize = videoExtractor.readSampleData(buf, 0)
                    if (sampleSize < 0) {
                        decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val pts = videoExtractor.sampleTime
                        decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                        videoExtractor.advance()
                    }
                }

                // 2. Drain encoder non-blocking to free encoder input buffers immediately
                drainEncoder(endOfStream = false)

                // 3. Pull decoded frame (short wait only when pipeline had no immediate work)
                if (!decodeDone) {
                    val waitUs = if (didWork) 0L else 1_500L
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, waitUs)
                    if (outIdx >= 0) {
                        val eos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val hasFrame = decInfo.size > 0
                        val keepFrame = hasFrame && (
                            minFrameIntervalUs == 0L ||
                                lastEncodedPtsUs == Long.MIN_VALUE ||
                                (decInfo.presentationTimeUs - lastEncodedPtsUs) >= minFrameIntervalUs
                            )
                        decoder.releaseOutputBuffer(outIdx, keepFrame)
                        if (keepFrame) {
                            lastEncodedPtsUs = decInfo.presentationTimeUs
                            if (renderer.awaitNewFrame()) {
                                renderer.drawFrame(decInfo.presentationTimeUs * 1000L)
                                val pct = ((decInfo.presentationTimeUs * 100L) / totalUs).toInt().coerceIn(0, 99)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        if (eos) {
                            decodeDone = true
                            drainEncoder(endOfStream = true)
                        }
                    }
                }
            }

            // Copy audio track untouched using direct ByteBuffer (zero JNI heap copy)
            if (!cancelled.get() && muxerStarted && muxerAudioTrack >= 0) {
                audioExtractor = MediaExtractor().apply { setDataSource(srcFile.absolutePath) }
                audioExtractor.selectTrack(audioTrack)
                val audioBuf = ByteBuffer.allocateDirect(256 * 1024)
                val audioInfo = MediaCodec.BufferInfo()
                while (!cancelled.get()) {
                    audioBuf.clear()
                    val size = audioExtractor.readSampleData(audioBuf, 0)
                    if (size < 0) break
                    audioInfo.offset = 0
                    audioInfo.size = size
                    audioInfo.presentationTimeUs = audioExtractor.sampleTime
                    audioInfo.flags = audioExtractor.sampleFlags
                    muxer.writeSampleData(muxerAudioTrack, audioBuf, audioInfo)
                    audioExtractor.advance()
                }
            }

            onProgress(100)
            return !cancelled.get() && muxerStarted
        } catch (t: Throwable) {
            XposedBridge.log("${Resolver.TAG}: transcodeSquareMp4 failed: $t")
            return false
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { decoderSurface?.release() }
            runCatching { renderer?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { videoExtractor?.release() }
            runCatching { audioExtractor?.release() }
        }
    }

    private class GlCropRenderer(
        outputSurface: Surface,
        private val width: Int,
        private val height: Int,
        cropLeft: Float,
        cropTop: Float,
        cropW: Float,
        cropH: Float,
        userRotationDeg: Int,
    ) : SurfaceTexture.OnFrameAvailableListener {

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var program = 0
        private var textureId = 0
        private var uStMatrixHandle = 0
        private var aPosHandle = 0
        private var aTexHandle = 0

        private val stMatrix = FloatArray(16)
        private val frameLock = Object()
        private var frameAvailable = false

        val surfaceTexture: SurfaceTexture

        private val quadVertices: FloatBuffer
        private val quadTexCoords: FloatBuffer

        init {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], outputSurface, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

            val texIds = IntArray(1)
            GLES20.glGenTextures(1, texIds, 0)
            textureId = texIds[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR.toFloat())
            GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR.toFloat())
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            surfaceTexture = SurfaceTexture(textureId)
            surfaceTexture.setOnFrameAvailableListener(this)

            val vs = compileShader(
                GLES20.GL_VERTEX_SHADER,
                """
                attribute vec4 aPos;
                attribute vec4 aTex;
                uniform mat4 uStMatrix;
                varying vec2 vTex;
                void main() {
                    gl_Position = aPos;
                    vTex = (uStMatrix * aTex).xy;
                }
                """.trimIndent(),
            )
            val fs = compileShader(
                GLES20.GL_FRAGMENT_SHADER,
                """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vTex;
                uniform samplerExternalOES sTex;
                void main() {
                    gl_FragColor = texture2D(sTex, vTex);
                }
                """.trimIndent(),
            )
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            aPosHandle = GLES20.glGetAttribLocation(program, "aPos")
            aTexHandle = GLES20.glGetAttribLocation(program, "aTex")
            uStMatrixHandle = GLES20.glGetUniformLocation(program, "uStMatrix")

            val verts = floatArrayOf(
                -1f, -1f,
                1f, -1f,
                -1f, 1f,
                1f, 1f,
            )
            quadVertices = ByteBuffer.allocateDirect(verts.size * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                    put(verts); position(0)
                }

            // Compute rotated display-space corners (GL y=0 is bottom, cropTop is from top -> y = 1 - cropTop)
            // then inverse-rotate back to unrotated display UV coordinates.
            val cLeft = cropLeft
            val cRight = cropLeft + cropW
            val cBottom = 1f - (cropTop + cropH)
            val cTop = 1f - cropTop

            val rot = ((userRotationDeg % 360) + 360) % 360
            fun mapCorner(rx: Float, ry: Float): Pair<Float, Float> = when (rot) {
                90 -> (1f - ry) to rx
                180 -> (1f - rx) to (1f - ry)
                270 -> ry to (1f - rx)
                else -> rx to ry
            }

            val (uBL, vBL) = mapCorner(cLeft, cBottom)
            val (uBR, vBR) = mapCorner(cRight, cBottom)
            val (uTL, vTL) = mapCorner(cLeft, cTop)
            val (uTR, vTR) = mapCorner(cRight, cTop)

            val tex = floatArrayOf(
                uBL, vBL,
                uBR, vBR,
                uTL, vTL,
                uTR, vTR,
            )
            quadTexCoords = ByteBuffer.allocateDirect(tex.size * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                    put(tex); position(0)
                }

            // Bind static GL state once instead of per-frame
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glEnableVertexAttribArray(aPosHandle)
            GLES20.glVertexAttribPointer(aPosHandle, 2, GLES20.GL_FLOAT, false, 0, quadVertices)
            GLES20.glEnableVertexAttribArray(aTexHandle)
            GLES20.glVertexAttribPointer(aTexHandle, 2, GLES20.GL_FLOAT, false, 0, quadTexCoords)
        }

        override fun onFrameAvailable(st: SurfaceTexture) {
            synchronized(frameLock) {
                frameAvailable = true
                frameLock.notifyAll()
            }
        }

        fun awaitNewFrame(): Boolean {
            synchronized(frameLock) {
                val deadline = System.currentTimeMillis() + 2500L
                while (!frameAvailable) {
                    val rem = deadline - System.currentTimeMillis()
                    if (rem <= 0L) return false
                    frameLock.wait(rem)
                }
                frameAvailable = false
            }
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(stMatrix)
            return true
        }

        fun drawFrame(ptsNs: Long) {
            GLES20.glUniformMatrix4fv(uStMatrixHandle, 1, false, stMatrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        fun release() {
            runCatching { surfaceTexture.release() }
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }

        private fun compileShader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
        }
    }
}
