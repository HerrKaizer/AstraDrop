package dev.astradrop

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap

/** Video compression quality/resolution preset. */
object VideoCompressPref {
    const val P1080 = 0
    const val P720 = 1
    val CHOICES = listOf(P1080, P720)

    fun preset(ctx: Context): Int = runCatching {
        ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).getInt("video_compress_preset", P1080).coerceIn(0, 1)
    }.getOrDefault(P1080)

    fun set(ctx: Context, v: Int) {
        runCatching {
            ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).edit()
                .putInt("video_compress_preset", v.coerceIn(0, 1)).apply()
        }
    }

    fun maxSide(ctx: Context): Int = if (preset(ctx) == P720) 1280 else 1920

    fun bitrate(ctx: Context): Int = if (preset(ctx) == P720) 4_000_000 else 8_000_000

    fun label(p: Int): String = if (p == P720) "720p (Compact)" else "1080p (Balanced)"

    fun desc(p: Int): String = if (p == P720) {
        "Resizes video over 720p to H.264 (4 Mbps) for smaller files. Converts HDR/AV1 to SDR, keeps audio."
    } else {
        "Resizes video over 1080p to H.264 (8 Mbps). Converts HDR/AV1 to SDR and keeps original audio."
    }

    /** Proportional target dimensions rounded to even integers >= 16. */
    fun scaledSize(w: Int, h: Int, maxSide: Int): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return 1280 to 720
        val long = maxOf(w, h)
        val (rw, rh) = if (long <= maxSide || maxSide <= 0) {
            w to h
        } else {
            val scale = maxSide.toDouble() / long
            (w * scale).toInt() to (h * scale).toInt()
        }
        val ew = (rw and 1.inv()).coerceAtLeast(16)
        val eh = (rh and 1.inv()).coerceAtLeast(16)
        return ew to eh
    }
}

/**
 * Hardware MediaCodec + SurfaceTexture video transcoder to H.264/AAC MP4.
 * Shrinks 4K/oversized clips and tone-maps 10-bit HDR / AV1 clips to SDR H.264
 * while preserving audio and container orientation.
 */
object VideoCompressor {
    private val lock = Any()
    private val running = ConcurrentHashMap<String, Compressor.Progress>()

    fun progress(id: String): Compressor.Progress? = running[id]

    fun canCompress(item: SharedItem): Boolean = !item.compressed && item.mime.startsWith("video/")

    fun compress(ctx: Context, id: String): SharedItem? {
        val mine = Compressor.Progress()
        val prog = running.putIfAbsent(id, mine) ?: mine
        if (prog === mine) ShareState.notifyChanged()
        try {
            return synchronized(lock) {
                Compressor.variant(id) ?: Compressor.original(id)?.let { src ->
                    if (!canCompress(src)) null else doCompress(ctx, src, prog)?.let { done ->
                        if (Compressor.putVariant(src, done)) done
                        else { if (done.uri != src.uri) Compressor.dropFile(done); null }
                    }
                }
            }
        } finally {
            if (prog === mine) {
                running.remove(id)
                ShareState.notifyChanged()
            }
        }
    }

    private fun doCompress(ctx: Context, item: SharedItem, prog: Compressor.Progress): SharedItem? {

        val dir = File(ctx.cacheDir, "converted").apply { mkdirs() }
        val name = item.name.replace(Regex("\\.[A-Za-z0-9]{1,5}$"), "") + ".mp4"
        val out = File(dir, "vid-${item.id}-${System.currentTimeMillis()}.mp4")
        val t0 = SystemClock.elapsedRealtime()
        prog.startMs = t0

        val vExt = MediaExtractor()
        val aExt = MediaExtractor()
        var muxer: MediaMuxer? = null
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var eglState: EglSurfaceRenderer? = null
        var muxerStarted = false

        try {
            vExt.setDataSource(ctx, item.uri, null)
            var vIdx = -1
            var aIdx = -1
            for (i in 0 until vExt.trackCount) {
                val m = vExt.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (vIdx < 0 && m.startsWith("video/")) vIdx = i
                else if (aIdx < 0 && m.startsWith("audio/")) aIdx = i
            }
            if (vIdx < 0) return null

            val vFmt = vExt.getTrackFormat(vIdx)
            val vMime = vFmt.getString(MediaFormat.KEY_MIME) ?: return null
            val codedW = vFmt.getInteger(MediaFormat.KEY_WIDTH)
            val codedH = vFmt.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = readRotation(ctx, item.uri, vFmt)
            val durationUs = if (vFmt.containsKey(MediaFormat.KEY_DURATION)) vFmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val colorTransfer = if (vFmt.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) vFmt.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else 0
            val isHdrOrAv1 = colorTransfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
                colorTransfer == MediaFormat.COLOR_TRANSFER_HLG ||
                vMime.equals("video/av01", ignoreCase = true)

            val (outW, outH) = VideoCompressPref.scaledSize(codedW, codedH, VideoCompressPref.maxSide(ctx))
            val bitrate = VideoCompressPref.bitrate(ctx)
            val srcFps = readFrameRate(ctx, item.uri, vFmt)

            vExt.selectTrack(vIdx)
            if (vFmt.containsKey(MediaFormat.KEY_ROTATION)) vFmt.setInteger(MediaFormat.KEY_ROTATION, 0)
            if (Build.VERSION.SDK_INT >= 31 && (colorTransfer == MediaFormat.COLOR_TRANSFER_ST2084 || colorTransfer == MediaFormat.COLOR_TRANSFER_HLG)) {
                vFmt.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }

            val encFmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, srcFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val encSurface = encoder.createInputSurface()
            encoder.start()

            eglState = EglSurfaceRenderer(encSurface, outW, outH)
            decoder = MediaCodec.createDecoderByType(vMime)
            decoder.configure(vFmt, eglState.decoderSurface, null, 0)
            decoder.start()

            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation != 0) muxer.setOrientationHint(rotation)

            var muxAudioTrack = -1
            var tempAudioFile: File? = null
            if (aIdx >= 0) {
                runCatching {
                    aExt.setDataSource(ctx, item.uri, null)
                    val aFmt = aExt.getTrackFormat(aIdx)
                    val aMime = aFmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (aMime.equals(MediaFormat.MIMETYPE_AUDIO_AAC, true) || aMime.equals(MediaFormat.MIMETYPE_AUDIO_MPEG, true)) {
                        muxAudioTrack = muxer.addTrack(aFmt)
                        aExt.selectTrack(aIdx)
                    } else {
                        tempAudioFile = transcodeAudioToTemp(ctx, item.uri, aIdx, aFmt, dir)
                        val m4a = tempAudioFile
                        if (m4a != null) {
                            aExt.release()
                            // Use a fresh extractor bound to the AAC temp file; handled below via aExt2
                        }
                    }
                }.onFailure { muxAudioTrack = -1 }
            }
            var aExt2: MediaExtractor? = null
            if (tempAudioFile != null) {
                runCatching {
                    aExt2 = MediaExtractor().apply {
                        setDataSource(tempAudioFile!!.absolutePath)
                        if (trackCount > 0) {
                            val af = getTrackFormat(0)
                            muxAudioTrack = muxer.addTrack(af)
                            selectTrack(0)
                        }
                    }
                }.onFailure { muxAudioTrack = -1 }
            }

            var muxVideoTrack = -1
            val info = MediaCodec.BufferInfo()
            var decInputDone = false
            var decOutputDone = false
            var encDone = false

            while (!encDone) {
                if (Compressor.stopNow) {
                    runCatching { tempAudioFile?.delete() }
                    runCatching { aExt2?.release() }
                    out.delete()
                    return null
                }
                if (!decInputDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val sz = vExt.readSampleData(buf, 0)
                        if (sz < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            decInputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sz, vExt.sampleTime, 0)
                            vExt.advance()
                        }
                    }
                }

                if (!decOutputDone) {
                    val outIdx = decoder.dequeueOutputBuffer(info, 5_000L)
                    when {
                        outIdx >= 0 -> {
                            val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            val render = info.size > 0
                            decoder.releaseOutputBuffer(outIdx, render)
                            if (render) {
                                eglState.awaitNewImageAndDraw(info.presentationTimeUs * 1000L)
                                if (durationUs > 0L) prog.done = (info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 0.99f)
                            }
                            if (eos) {
                                decOutputDone = true
                                encoder.signalEndOfInputStream()
                            }
                        }
                    }
                }

                while (true) {
                    val encIdx = encoder.dequeueOutputBuffer(info, 5_000L)
                    when {
                        encIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        encIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            muxVideoTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        encIdx >= 0 -> {
                            val encBuf = encoder.getOutputBuffer(encIdx)!!
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0 && muxerStarted) {
                                encBuf.position(info.offset)
                                encBuf.limit(info.offset + info.size)
                                muxer.writeSampleData(muxVideoTrack, encBuf, info)
                            }
                            val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            encoder.releaseOutputBuffer(encIdx, false)
                            if (eos) {
                                encDone = true
                                break
                            }
                        }
                    }
                }
            }

            if (muxerStarted && muxAudioTrack >= 0) {
                val srcAudio = aExt2 ?: aExt
                runCatching {
                    srcAudio.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    val aBuf = ByteBuffer.allocate(512 * 1024)
                    val aInfo = MediaCodec.BufferInfo()
                    while (true) {
                        if (Compressor.stopNow) break
                        val sz = srcAudio.readSampleData(aBuf, 0)
                        if (sz < 0) break
                        aInfo.offset = 0
                        aInfo.size = sz
                        aInfo.presentationTimeUs = srcAudio.sampleTime
                        aInfo.flags = if ((srcAudio.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        muxer.writeSampleData(muxAudioTrack, aBuf, aInfo)
                        srcAudio.advance()
                    }
                }
            }
            runCatching { aExt2?.release() }
            runCatching { tempAudioFile?.delete() }
            if (Compressor.stopNow) {
                out.delete()
                return null
            }

            // Finalize the MP4 (writes the moov box) BEFORE inspecting out.length() or serving it.
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }; decoder = null
            runCatching { encoder?.stop() }; runCatching { encoder?.release() }; encoder = null
            runCatching { eglState?.release() }; eglState = null
            if (muxerStarted) { muxer?.stop(); muxerStarted = false }
            muxer?.release(); muxer = null

            Log.i("AstraDrop", "video compress: ${item.name} ${codedW}x$codedH -> ${outW}x$outH ${item.size} -> ${out.length()} bytes in ${SystemClock.elapsedRealtime() - t0} ms")

            if (!out.exists() || out.length() == 0L || (item.size in 1..out.length() && !isHdrOrAv1)) {
                out.delete()
                return item.copy(compressed = true)
            }

            val done = SharedItem(
                item.id, Uri.fromFile(out), name, "video/mp4", out.length(),
                orig = item.orig ?: item.uri, origMime = item.origMime ?: item.mime, compressed = true, relPath = item.relPath,
            )
            return done
        } catch (t: Throwable) {
            Log.w("AstraDrop", "video compress failed for ${item.name}", t)
            out.delete()
            return null
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { eglState?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { vExt.release() }
            runCatching { aExt.release() }
        }
    }

    private fun readRotation(ctx: Context, uri: Uri, fmt: MediaFormat): Int {
        if (fmt.containsKey(MediaFormat.KEY_ROTATION)) {
            return runCatching { fmt.getInteger(MediaFormat.KEY_ROTATION) }.getOrDefault(0)
        }
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(ctx, uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        } catch (_: Exception) {
            0
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun readFrameRate(ctx: Context, uri: Uri, fmt: MediaFormat): Int {
        val raw = runCatching {
            if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrElse {
                    fmt.getFloat(MediaFormat.KEY_FRAME_RATE).toInt()
                }
            } else 0
        }.getOrDefault(0)
        val fps = if (raw > 0) raw else run {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ctx, uri)
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()?.toInt() ?: 30
            } catch (_: Exception) { 30 } finally { runCatching { mmr.release() } }
        }
        return fps.coerceIn(24, 60)
    }

    /** Decodes a non-AAC audio track to AAC-LC in a temp .m4a file so MP4 muxing succeeds. */
    private fun transcodeAudioToTemp(ctx: Context, uri: Uri, aIdx: Int, inFmt: MediaFormat, dir: File): File? {
        val inMime = inFmt.getString(MediaFormat.KEY_MIME) ?: return null
        val out = File(dir, "aud-${System.nanoTime()}.m4a")
        val ext = MediaExtractor()
        var dec: MediaCodec? = null
        var enc: MediaCodec? = null
        var mux: MediaMuxer? = null
        var muxStarted = false
        try {
            ext.setDataSource(ctx, uri, null)
            ext.selectTrack(aIdx)
            val rate = if (inFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            val ch = if (inFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            val aacFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, ch).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024)
            }
            enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(aacFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            dec = MediaCodec.createDecoderByType(inMime).apply {
                configure(inFmt, null, null, 0)
                start()
            }
            mux = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var track = -1
            val info = MediaCodec.BufferInfo()
            var extDone = false
            var decDone = false
            var encDone = false
            while (!encDone && !Compressor.stopNow) {
                if (!extDone) {
                    val idx = dec.dequeueInputBuffer(5_000L)
                    if (idx >= 0) {
                        val b = dec.getInputBuffer(idx)!!
                        val sz = ext.readSampleData(b, 0)
                        if (sz < 0) {
                            dec.queueInputBuffer(idx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            extDone = true
                        } else {
                            dec.queueInputBuffer(idx, 0, sz, ext.sampleTime, 0)
                            ext.advance()
                        }
                    }
                }
                if (!decDone) {
                    val outIdx = dec.dequeueOutputBuffer(info, 5_000L)
                    if (outIdx >= 0) {
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val pcm = dec.getOutputBuffer(outIdx)
                        if (pcm != null && info.size > 0) {
                            pcm.position(info.offset)
                            pcm.limit(info.offset + info.size)
                            var rem = info.size
                            while (rem > 0) {
                                val ei = enc.dequeueInputBuffer(10_000L)
                                if (ei < 0) continue
                                val eb = enc.getInputBuffer(ei)!!
                                eb.clear()
                                val take = minOf(rem, eb.remaining())
                                val oldLim = pcm.limit()
                                pcm.limit(pcm.position() + take)
                                eb.put(pcm)
                                pcm.limit(oldLim)
                                rem -= take
                                val flags = if (eos && rem == 0) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                                enc.queueInputBuffer(ei, 0, take, info.presentationTimeUs, flags)
                            }
                        } else if (eos) {
                            val ei = enc.dequeueInputBuffer(10_000L)
                            if (ei >= 0) enc.queueInputBuffer(ei, 0, 0, info.presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        }
                        dec.releaseOutputBuffer(outIdx, false)
                        if (eos) decDone = true
                    }
                }
                while (true) {
                    val ei = enc.dequeueOutputBuffer(info, 5_000L)
                    if (ei == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (ei == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = mux.addTrack(enc.outputFormat)
                        mux.start()
                        muxStarted = true
                    } else if (ei >= 0) {
                        val eb = enc.getOutputBuffer(ei)!!
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0 && muxStarted) {
                            eb.position(info.offset)
                            eb.limit(info.offset + info.size)
                            mux.writeSampleData(track, eb, info)
                        }
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        enc.releaseOutputBuffer(ei, false)
                        if (eos) { encDone = true; break }
                    }
                }
            }
            if (!muxStarted || Compressor.stopNow) { out.delete(); return null }
            return out
        } catch (_: Throwable) {
            out.delete()
            return null
        } finally {
            runCatching { dec?.stop() }; runCatching { dec?.release() }
            runCatching { enc?.stop() }; runCatching { enc?.release() }
            if (muxStarted) runCatching { mux?.stop() }
            runCatching { mux?.release() }
            runCatching { ext.release() }
        }
    }

    /** EGL14 + GLES20 SurfaceTexture -> MediaCodec input Surface textured quad copier. */
    private class EglSurfaceRenderer(
        private val encSurface: Surface,
        private val outW: Int,
        private val outH: Int,
    ) {
        private val dpy: EGLDisplay
        private val ctx: EGLContext
        private val eglSurf: EGLSurface
        private val texId: Int
        private val cbThread = HandlerThread("astradrop-gl").apply { start() }
        private val st: SurfaceTexture
        val decoderSurface: Surface
        private val frameLock = Object()
        private var frameAvailable = false

        private val stMatrix = FloatArray(16)
        private val mvpMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        private val prog: Int
        private val uMvpHandle: Int
        private val uStHandle: Int
        private val aPosHandle: Int
        private val aTexHandle: Int
        private val triBuf: FloatBuffer

        init {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            EGL14.eglInitialize(dpy, IntArray(1), 0, IntArray(1), 0)
            val cfgArr = arrayOfNulls<EGLConfig>(1)
            EGL14.eglChooseConfig(
                dpy,
                intArrayOf(
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142, 1, // EGL_RECORDABLE_ANDROID
                    EGL14.EGL_NONE,
                ),
                0, cfgArr, 0, 1, IntArray(1), 0,
            )
            ctx = EGL14.eglCreateContext(dpy, cfgArr[0]!!, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            eglSurf = EGL14.eglCreateWindowSurface(dpy, cfgArr[0]!!, encSurface, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(dpy, eglSurf, eglSurf, ctx)

            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            texId = tex[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            prog = linkProgram(VS, FS)
            aPosHandle = GLES20.glGetAttribLocation(prog, "aPos")
            aTexHandle = GLES20.glGetAttribLocation(prog, "aTex")
            uMvpHandle = GLES20.glGetUniformLocation(prog, "uMvp")
            uStHandle = GLES20.glGetUniformLocation(prog, "uSt")

            val verts = floatArrayOf(
                -1f, -1f, 0f, 0f, 0f,
                1f, -1f, 0f, 1f, 0f,
                -1f, 1f, 0f, 0f, 1f,
                1f, 1f, 0f, 1f, 1f,
            )
            triBuf = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(verts); position(0)
            }

            st = SurfaceTexture(texId)
            st.setOnFrameAvailableListener({
                synchronized(frameLock) {
                    frameAvailable = true
                    frameLock.notifyAll()
                }
            }, Handler(cbThread.looper))
            decoderSurface = Surface(st)
        }

        fun awaitNewImageAndDraw(ptsNs: Long) {
            synchronized(frameLock) {
                val deadline = SystemClock.uptimeMillis() + 2500L
                while (!frameAvailable) {
                    val left = deadline - SystemClock.uptimeMillis()
                    if (left <= 0) break
                    frameLock.wait(left)
                }
                frameAvailable = false
            }
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)

            GLES20.glViewport(0, 0, outW, outH)
            GLES20.glUseProgram(prog)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)

            triBuf.position(0)
            GLES20.glVertexAttribPointer(aPosHandle, 3, GLES20.GL_FLOAT, false, 20, triBuf)
            GLES20.glEnableVertexAttribArray(aPosHandle)
            triBuf.position(3)
            GLES20.glVertexAttribPointer(aTexHandle, 2, GLES20.GL_FLOAT, false, 20, triBuf)
            GLES20.glEnableVertexAttribArray(aTexHandle)

            GLES20.glUniformMatrix4fv(uMvpHandle, 1, false, mvpMatrix, 0)
            GLES20.glUniformMatrix4fv(uStHandle, 1, false, stMatrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            EGLExt.eglPresentationTimeANDROID(dpy, eglSurf, ptsNs)
            EGL14.eglSwapBuffers(dpy, eglSurf)
        }

        fun release() {
            runCatching { decoderSurface.release() }
            runCatching { st.release() }
            runCatching { cbThread.quitSafely() }
            runCatching { encSurface.release() }
            runCatching {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(dpy, eglSurf)
                EGL14.eglDestroyContext(dpy, ctx)
                EGL14.eglTerminate(dpy)
            }
        }

        private fun linkProgram(vs: String, fs: String): Int {
            fun compile(type: Int, src: String): Int = GLES20.glCreateShader(type).also {
                GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
            }
            return GLES20.glCreateProgram().also { p ->
                GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, vs))
                GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, fs))
                GLES20.glLinkProgram(p)
            }
        }

        companion object {
            private const val VS =
                "uniform mat4 uMvp;\n" +
                    "uniform mat4 uSt;\n" +
                    "attribute vec4 aPos;\n" +
                    "attribute vec4 aTex;\n" +
                    "varying vec2 vTex;\n" +
                    "void main(){gl_Position=uMvp*aPos;vTex=(uSt*aTex).xy;}"
            private const val FS =
                "#extension GL_OES_EGL_image_external : require\n" +
                    "precision mediump float;\n" +
                    "varying vec2 vTex;\n" +
                    "uniform samplerExternalOES sTex;\n" +
                    "void main(){gl_FragColor=texture2D(sTex,vTex);}"
        }
    }
}
