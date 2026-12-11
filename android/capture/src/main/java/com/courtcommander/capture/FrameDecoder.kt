package com.courtcommander.capture

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File

/**
 * Decodes a recorded clip back into grey frames, one at a time, with the
 * phone's hardware decoder. A rally is too big to hold in memory (1200 frames
 * of 2 MB at 1080p), so callers say which frames they want and get each one
 * as it is decoded; the luma (Y) plane is the grey image, no colour conversion.
 */
object FrameDecoder {
    /** Frames in the clip, from the container; null when the file does not say. */
    fun frameCount(video: File): Int? = runCatching {
        MediaMetadataRetriever().use { r ->
            r.setDataSource(video.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull()
        }
    }.getOrNull()

    /**
     * Decodes [video] in order and calls [onFrame] with (frame index, width, height, luma) for every
     * frame where [wanted] is true. The luma comes in the array [buffer] returns for its size, which
     * by default is one array reused between calls: copy it to keep it, or hand out a fresh array
     * per frame. [waited] gets the nanoseconds spent waiting on the decoder, which is how a caller
     * tells a slow decoder from slow work in [onFrame]. Decoding ends after frame [lastWanted], so a
     * caller after the first frame does not pay for the whole clip. Returns the number of frames decoded.
     */
    fun decode(
        video: File,
        wanted: (Int) -> Boolean = { true },
        buffer: ((Int) -> ByteArray)? = null,
        waited: (Long) -> Unit = {},
        lastWanted: Int = Int.MAX_VALUE,
        onFrame: (index: Int, width: Int, height: Int, luma: ByteArray) -> Unit,
    ): Int {
        val extractor = MediaExtractor()
        extractor.setDataSource(video.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: run { extractor.release(); error("No video track in ${video.name}") }
        extractor.selectTrack(track)
        val codec = try {
            open(extractor.getTrackFormat(track))
        } catch (t: Throwable) {
            extractor.release()
            throw t
        }

        val info = MediaCodec.BufferInfo()
        var own = ByteArray(0)
        var index = 0
        var inputDone = false
        try {
            while (true) {
                // Keep every free input buffer filled, so the decoder never idles while a frame is
                // being copied out or waits on the caller.
                while (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(0)
                    if (inIdx < 0) break
                    val buf = codec.getInputBuffer(inIdx)!!
                    val size = extractor.readSampleData(buf, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
                val t0 = System.nanoTime()
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                waited(System.nanoTime() - t0)
                if (outIdx < 0) continue
                if (info.size > 0 && wanted(index)) {
                    codec.getOutputImage(outIdx)?.use { image ->
                        val plane = image.planes[0]
                        val w = image.width
                        val h = image.height
                        val luma = buffer?.invoke(w * h) ?: run {
                            if (own.size != w * h) own = ByteArray(w * h)
                            own
                        }
                        val src = plane.buffer
                        val stride = plane.rowStride
                        if (stride == w) {
                            src.position(0)
                            src.get(luma, 0, w * h)
                        } else {
                            // Rows are padded (rowStride > width), so copy row by row.
                            for (y in 0 until h) {
                                src.position(y * stride)
                                src.get(luma, y * w, w)
                            }
                        }
                        onFrame(index, w, h, luma)
                    }
                }
                if (info.size > 0) index++
                codec.releaseOutputBuffer(outIdx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || index > lastWanted) break
            }
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
        }
        return index
    }

    /**
     * Like [decode], but also hands over each frame's colour: [onFrame] gets the luma at full size and
     * the blue-difference (U) and red-difference (V) planes at half size each way, as the decoder
     * stores them. A yellow nylon shuttle stands out in colour where it is lost in brightness among
     * white shirts, lines and floor glare. The arrays are reused between calls.
     */
    fun decodeColour(
        video: File,
        wanted: (Int) -> Boolean = { true },
        /**
         * Full-size rows the caller reads; the rest of each plane is not copied and holds whatever an
         * earlier frame left there. For a search kept to the court's box, most of the work saved.
         */
        rows: IntRange? = null,
        onFrame: (index: Int, width: Int, height: Int, luma: ByteArray, u: ByteArray, v: ByteArray) -> Unit,
    ): Int {
        val extractor = MediaExtractor()
        extractor.setDataSource(video.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: run { extractor.release(); error("No video track in ${video.name}") }
        extractor.selectTrack(track)
        val codec = try {
            open(extractor.getTrackFormat(track))
        } catch (t: Throwable) {
            extractor.release()
            throw t
        }
        val info = MediaCodec.BufferInfo()
        var y = ByteArray(0)
        var u = ByteArray(0)
        var v = ByteArray(0)
        var index = 0
        var inputDone = false
        try {
            while (true) {
                while (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(0)
                    if (inIdx < 0) break
                    val size = extractor.readSampleData(codec.getInputBuffer(inIdx)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx < 0) continue
                if (info.size > 0 && wanted(index)) {
                    codec.getOutputImage(outIdx)?.use { image ->
                        val w = image.width
                        val h = image.height
                        val cw = w / 2
                        val ch = h / 2
                        if (y.size != w * h) y = ByteArray(w * h)
                        if (u.size != cw * ch) { u = ByteArray(cw * ch); v = ByteArray(cw * ch) }
                        val y0 = rows?.first?.coerceIn(0, h) ?: 0
                        val y1 = rows?.last?.plus(1)?.coerceIn(y0, h) ?: h
                        copyPlane(image.planes[0], w, y0, y1, y)
                        copyPlane(image.planes[1], cw, y0 / 2, (y1 + 1) / 2, u)
                        copyPlane(image.planes[2], cw, y0 / 2, (y1 + 1) / 2, v)
                        onFrame(index, w, h, y, u, v)
                    }
                }
                if (info.size > 0) index++
                codec.releaseOutputBuffer(outIdx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
        }
        return index
    }

    /**
     * Rows [y0] until [y1] of one plane into a packed array [w] wide; chroma planes may interleave U
     * and V (pixel stride 2). Each row is read from the buffer in one go: a byte at a time it was most
     * of the side phone's time per piece.
     */
    private fun copyPlane(plane: android.media.Image.Plane, w: Int, y0: Int, y1: Int, out: ByteArray) {
        val src = plane.buffer
        val row = plane.rowStride
        val px = plane.pixelStride
        if (y1 <= y0) return
        if (px == 1 && row == w) {
            src.position(y0 * row)
            src.get(out, y0 * w, minOf((y1 - y0) * w, src.remaining()))
            return
        }
        if (px == 1) {
            for (yy in y0 until y1) {
                src.position(yy * row)
                src.get(out, yy * w, minOf(w, src.remaining()))
            }
            return
        }
        val need = (w - 1) * px + 1
        val line = lineBuffer.get()!!.let { if (it.size < need) ByteArray(need).also { b -> lineBuffer.set(b) } else it }
        for (yy in y0 until y1) {
            src.position(yy * row)
            val n = minOf(need, src.remaining())
            src.get(line, 0, n)
            val base = yy * w
            var x = 0
            var i = 0
            while (x < w && i < n) { out[base + x] = line[i]; x++; i += px }
        }
    }

    // One row's bytes, kept per thread so every frame does not make a new one.
    private val lineBuffer = ThreadLocal.withInitial { ByteArray(0) }

    /**
     * A started decoder for [format]. Decoders clock themselves for the clip's own frame rate, as if
     * playing it, so a 240 fps clip decodes at about 240 frames a second at best; asking for the
     * fastest non-real-time rate lets them run flat out. Some refuse the request, so a decoder that
     * will not take it is opened as before.
     */
    private fun open(format: MediaFormat): MediaCodec {
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val fast = MediaFormat(format).apply {
            setInteger(MediaFormat.KEY_PRIORITY, 1) // not real time
            setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
        }
        for (f in listOf(fast, format)) {
            val codec = MediaCodec.createDecoderByType(mime)
            try {
                codec.configure(f, null, null, 0)
                codec.start()
                return codec
            } catch (t: Throwable) {
                codec.release()
                if (f === format) throw t
            }
        }
        error("unreachable")
    }
}
