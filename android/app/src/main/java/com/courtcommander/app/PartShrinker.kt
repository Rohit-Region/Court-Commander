package com.courtcommander.app

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/**
 * Turns a 240 fps part of the match into a normal-speed 30 fps copy at an
 * ordinary bitrate, about a fifteenth of the size. The decoder draws straight
 * into the encoder, and frames are only drawn when the next 1/30 s is due, so
 * the rest are never encoded. HEVC when the phone can encode it, which halves
 * the size again; H.264 otherwise.
 */
internal object PartShrinker {
    private const val FPS = 30
    private const val TIMEOUT_US = 10_000L
    private const val STALL_NS = 5_000_000_000L

    /** Bits a second at 1080p30: plenty for watching a match back, nowhere near enough for line calls. */
    private fun bitrate(mime: String, width: Int, height: Int): Int {
        val perPixel = if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 1.5 else 3.0
        return (width.toLong() * height * perPixel).toInt()
    }

    /** The encoder this phone has for [width] x [height]: HEVC first. */
    private fun encoderMime(width: Int, height: Int): String {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        fun can(mime: String) = list.codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                runCatching { info.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(width, height) == true }.getOrDefault(false)
        }
        return if (can(MediaFormat.MIMETYPE_VIDEO_HEVC)) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
    }

    /** Blocking. Writes [dst]; throws, leaving no [dst], when the phone cannot do it. */
    fun shrink(src: File, dst: File) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var surface: android.view.Surface? = null
        var ok = false
        try {
            extractor.setDataSource(src.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: error("No video track in ${src.name}")
            extractor.selectTrack(track)
            val inFormat = extractor.getTrackFormat(track)
            val width = inFormat.getInteger(MediaFormat.KEY_WIDTH)
            val height = inFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (inFormat.containsKey(MediaFormat.KEY_ROTATION)) inFormat.getInteger(MediaFormat.KEY_ROTATION) else 0
            // The copy is turned by the file's own orientation tag, so the decoder must not turn the frames too.
            inFormat.setInteger(MediaFormat.KEY_ROTATION, 0)

            val mime = encoderMime(width, height)
            val outFormat = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate(mime, width, height))
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder = MediaCodec.createEncoderByType(mime).apply {
                configure(outFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            surface = encoder.createInputSurface()
            encoder.start()
            decoder = MediaCodec.createDecoderByType(inFormat.getString(MediaFormat.KEY_MIME)!!).apply {
                configure(inFormat, surface, null, 0)
                start()
            }
            muxer = MediaMuxer(dst.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply { setOrientationHint(rotation) }

            val info = MediaCodec.BufferInfo()
            val step = 1_000_000L / FPS
            var nextUs = Long.MIN_VALUE
            var inputDone = false
            var decodeDone = false
            var muxTrack = -1
            var lastMove = System.nanoTime()
            while (true) {
                // A codec that stops handing buffers back would otherwise hold the worker forever.
                if (System.nanoTime() - lastMove > STALL_NS) error("The encoder stopped responding")
                if (!inputDone) {
                    val i = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (i >= 0) {
                        val n = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                        lastMove = System.nanoTime()
                    }
                }
                if (!decodeDone) {
                    val o = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (o >= 0) {
                        lastMove = System.nanoTime()
                        val t = info.presentationTimeUs
                        val draw = info.size > 0 && (nextUs == Long.MIN_VALUE || t >= nextUs)
                        if (draw) nextUs = (if (nextUs == Long.MIN_VALUE) t else nextUs) + step
                        if (draw) decoder.releaseOutputBuffer(o, t * 1000) else decoder.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            decodeDone = true
                            encoder.signalEndOfInputStream()
                        }
                    }
                }
                val e = encoder.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    e == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        muxTrack = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                    }
                    e >= 0 -> {
                        lastMove = System.nanoTime()
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!config && info.size > 0 && muxTrack >= 0) muxer.writeSampleData(muxTrack, encoder.getOutputBuffer(e)!!, info)
                        encoder.releaseOutputBuffer(e, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            muxer.stop()
            ok = true
        } finally {
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }
            runCatching { encoder?.stop() }; runCatching { encoder?.release() }
            runCatching { surface?.release() }
            runCatching { muxer?.release() }
            extractor.release()
            if (!ok) dst.delete()
        }
    }
}
