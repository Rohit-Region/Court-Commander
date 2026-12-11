package com.courtcommander.app

import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceView
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * One piece of the live video stream. Every piece is sent as length, flags, then the encoded bytes,
 * so the viewer needs nothing but a socket and a decoder.
 */
internal class LivePacket(val flags: Int, val data: ByteArray) {
    val isConfig get() = flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
    val isKey get() = flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0

    /** Not video: one line of JSON about the picture (the players), passed to the screen as it is. */
    val isData get() = flags and DATA != 0

    fun write(out: DataOutputStream) {
        out.writeInt(data.size)
        out.writeInt(flags)
        out.write(data)
    }

    companion object {
        /** A header the viewer checks first, so a wrong port or an old app fails at once instead of decoding junk. */
        const val MAGIC = 0x43434c56 // "CCLV"

        /** Above every flag MediaCodec uses, so it can never be mistaken for one. */
        const val DATA = 1 shl 24
        private const val MAX_BYTES = 8 shl 20

        fun writeHello(out: DataOutputStream, width: Int, height: Int) {
            out.writeInt(MAGIC)
            out.writeInt(width)
            out.writeInt(height)
            out.flush()
        }

        /** Width and height of the pictures that follow, or null when the other end is not this stream. */
        fun readHello(input: DataInputStream): Pair<Int, Int>? {
            if (input.readInt() != MAGIC) return null
            return input.readInt() to input.readInt()
        }

        fun read(input: DataInputStream): LivePacket {
            val size = input.readInt()
            require(size in 0..MAX_BYTES) { "bad packet size $size" }
            val flags = input.readInt()
            val data = ByteArray(size)
            input.readFully(data)
            return LivePacket(flags, data)
        }
    }
}

/**
 * Pieces waiting for a slow Wi-Fi link. Letting them pile up would put the viewer seconds behind
 * the court, so once more than [maxBehind] wait, everything waiting is thrown away and the next
 * picture sent is a whole one (a key frame), which the viewer can show without the ones before it.
 */
internal class LiveQueue(private val maxBehind: Int) {
    private val q = ArrayBlockingQueue<LivePacket>(maxBehind * 4 + 4)
    @Volatile private var skipping = false

    /** True when the encoder should be asked for a key frame now. */
    fun offer(p: LivePacket): Boolean {
        // Settings and player data are small and the picture cannot be understood without them.
        if (p.isConfig || p.isData) {
            q.offer(p)
            return false
        }
        if (skipping && !p.isKey) return false
        if (q.size > maxBehind) {
            q.clear()
            skipping = true
            return true
        }
        skipping = false
        q.offer(p)
        return false
    }

    fun take(timeoutMs: Long): LivePacket? = q.poll(timeoutMs, TimeUnit.MILLISECONDS)
}

/**
 * The camera picture of the scoring phone, sent live to Display mode on another phone.
 *
 * The 240 fps camera session takes only two outputs (the preview and the recording), so the
 * picture is copied from the preview on screen, scaled, and encoded as H.264 by the phone's
 * hardware encoder. Pictures are shown on arrival with no buffering on either side, so the delay
 * is a few frames rather than the seconds a video player would hold back.
 */
object LiveVideo {
    const val PORT = 8081
    private const val TAG = "LiveVideo"
    private const val LONG_SIDE = 1280
    private const val FPS = 30
    private const val BITRATE = 6_000_000

    // About a quarter of a second at 30 fps: more than that waiting means the link cannot keep up.
    private const val MAX_BEHIND = 8

    @Volatile private var server: ServerSocket? = null
    @Volatile private var view: SurfaceView? = null
    @Volatile private var viewer: Socket? = null
    @Volatile private var queue: LiveQueue? = null

    // The encoder's input while a viewer watches. The player tracker copies the same preview 30 times
    // a second, so it hands its copies over here instead of a second copy being made.
    @Volatile private var encoderInput: Surface? = null
    @Volatile private var fedAt = 0L
    private val drawLock = Any()
    private val fedLock = Any()
    private var fed: Bitmap? = null
    private var fedFresh = false

    // Pictures handed over within this long mean the tracker is feeding the video; past it, the video copies for itself.
    private const val FED_RECENTLY_MS = 200L

    // Upright picture size on the scoring phone's screen, so the viewer shows it the same way round.
    @Volatile private var uprightW = 16
    @Volatile private var uprightH = 9

    /** Why the last viewer got no picture, for the system log. */
    @Volatile var lastProblem: String? = null
        private set

    fun attach(v: SurfaceView, uprightWidth: Int, uprightHeight: Int) {
        view = v
        uprightW = uprightWidth
        uprightH = uprightHeight
    }

    fun detach(v: SurfaceView) {
        if (view === v) view = null
    }

    /** True while someone is watching the live video. */
    fun hasViewer(): Boolean = encoderInput != null

    /**
     * A copy of the preview, made by the player tracker, sent as the next picture. Only copied here: the
     * link's own thread draws it into the encoder. Drawn here, a stalled link (an encoder no longer
     * taking pictures) blocked the tracker inside lockHardwareCanvas for good, and Court Read went
     * blind a minute into the 7 Dec match replay while the video played on.
     */
    fun feed(bmp: Bitmap) {
        if (encoderInput == null) return
        synchronized(fedLock) {
            val f = fed?.takeIf { it.width == bmp.width && it.height == bmp.height }
                ?: Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888).also { fed?.recycle(); fed = it }
            android.graphics.Canvas(f).drawBitmap(bmp, 0f, 0f, null)
            fedFresh = true
        }
        fedAt = android.os.SystemClock.uptimeMillis()
    }

    /** The tracker's latest picture into [into], when there is a new one; on the link's thread. */
    private fun takeFed(into: Bitmap): Boolean = synchronized(fedLock) {
        val f = fed
        if (!fedFresh || f == null) return false
        fedFresh = false
        android.graphics.Canvas(into).drawBitmap(f, null, Rect(0, 0, into.width, into.height), null)
        true
    }

    private fun draw(s: Surface, bmp: Bitmap) = synchronized(drawLock) {
        runCatching {
            val canvas = s.lockHardwareCanvas()
            try {
                canvas.drawBitmap(bmp, null, Rect(0, 0, canvas.width, canvas.height), null)
            } finally {
                s.unlockCanvasAndPost(canvas)
            }
        }
    }

    /** The preview on screen, for others that copy pictures from it (the player tracker). */
    fun previewView(): SurfaceView? = view

    /** Sends a line of JSON to the viewer beside the pictures; nothing happens when no one is watching. */
    fun sendData(json: String) {
        queue?.offer(LivePacket(LivePacket.DATA, json.toByteArray(Charsets.UTF_8)))
    }

    fun start() {
        if (server != null) return
        val s = runCatching { ServerSocket(PORT) }.getOrNull() ?: return
        server = s
        thread(name = "LiveVideo", isDaemon = true) {
            while (!s.isClosed) {
                val client = runCatching { s.accept() }.getOrNull() ?: break
                // The newest viewer wins: one encoder is all a phone that is also recording can spare.
                viewer?.let { runCatching { it.close() } }
                viewer = client
                thread(name = "LiveVideoViewer", isDaemon = true) {
                    runCatching { send(client) }.onFailure {
                        lastProblem = "${it.javaClass.simpleName}: ${it.message.orEmpty()}"
                        Log.i(TAG, "viewer ended: $lastProblem")
                    }
                    runCatching { client.close() }
                }
            }
        }
    }

    fun stop() {
        server?.close()
        server = null
        viewer?.let { runCatching { it.close() } }
    }

    private fun send(client: Socket) {
        client.tcpNoDelay = true
        val (w, h) = size(uprightW, uprightH)
        val out = DataOutputStream(BufferedOutputStream(client.getOutputStream(), 64 shl 10))
        LivePacket.writeHello(out, w, h)

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // Real time, below the recording: the recording is what line calls are made from.
            setInteger(MediaFormat.KEY_PRIORITY, 1)
            if (android.os.Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LATENCY, 1)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = codec.createInputSurface()
        encoderInput = input
        codec.start()

        val queue = LiveQueue(MAX_BEHIND).also { this.queue = it }
        val copier = HandlerThread("LiveVideoCopy").apply { start() }
        val handler = Handler(copier.looper)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val alive = java.util.concurrent.atomic.AtomicBoolean(true)

        // The writer runs apart from the encoder, so a stalled link never stalls encoding.
        val writer = thread(name = "LiveVideoWrite", isDaemon = true) {
            runCatching {
                while (alive.get()) {
                    val p = queue.take(200) ?: continue
                    p.write(out)
                    out.flush()
                }
            }
            alive.set(false)
        }
        val keyNow = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
        val drainer = thread(name = "LiveVideoDrain", isDaemon = true) {
            val info = MediaCodec.BufferInfo()
            runCatching {
                while (alive.get()) {
                    val i = codec.dequeueOutputBuffer(info, 100_000)
                    if (i < 0) continue
                    val buf = codec.getOutputBuffer(i)!!
                    val bytes = ByteArray(info.size).also { buf.position(info.offset); buf.get(it) }
                    codec.releaseOutputBuffer(i, false)
                    if (queue.offer(LivePacket(info.flags, bytes))) codec.setParameters(keyNow)
                }
            }
            alive.set(false)
        }
        // A viewer closing its end shows up as end of stream on the socket.
        thread(name = "LiveVideoWatch", isDaemon = true) {
            runCatching { while (client.getInputStream().read() >= 0) Unit }
            alive.set(false)
        }

        try {
            val frameMs = 1000L / FPS
            while (alive.get() && !client.isClosed) {
                val started = android.os.SystemClock.uptimeMillis()
                val v = view
                val fedLately = started - fedAt < FED_RECENTLY_MS
                if (fedLately) { if (takeFed(bitmap)) draw(input, bitmap) }
                else if (v != null && v.holder.surface.isValid) copyAndEncode(v, bitmap, input, handler)
                val left = frameMs - (android.os.SystemClock.uptimeMillis() - started)
                if (left > 0) Thread.sleep(left)
            }
        } finally {
            alive.set(false)
            if (this.queue === queue) this.queue = null
            synchronized(drawLock) { if (encoderInput === input) encoderInput = null }
            writer.join(500)
            drainer.join(500)
            runCatching { codec.stop() }
            codec.release()
            input.release()
            copier.quitSafely()
            bitmap.recycle()
        }
    }

    /** One picture from the preview into the encoder; waits for the copy so pictures never overlap. */
    private fun copyAndEncode(v: SurfaceView, bitmap: Bitmap, input: Surface, handler: Handler) {
        val done = java.util.concurrent.CountDownLatch(1)
        var ok = false
        runCatching {
            PixelCopy.request(v, bitmap, { result -> ok = result == PixelCopy.SUCCESS; done.countDown() }, handler)
        }.onFailure { return }
        if (!done.await(200, TimeUnit.MILLISECONDS) || !ok) return
        draw(input, bitmap)
    }

    /** The picture size sent: the screen's shape, LONG_SIDE across its long side, even numbers for the encoder. */
    internal fun size(uprightWidth: Int, uprightHeight: Int): Pair<Int, Int> {
        val long = maxOf(uprightWidth, uprightHeight).coerceAtLeast(1)
        fun even(x: Double) = (x.toInt() / 2 * 2).coerceAtLeast(2)
        val w = even(uprightWidth.toDouble() * LONG_SIDE / long)
        val h = even(uprightHeight.toDouble() * LONG_SIDE / long)
        return w to h
    }
}

/** Reads the live stream into a decoder drawing straight onto [surface], until the link drops or [stopped]. */
internal fun receiveLiveVideo(input: InputStream, surface: Surface, onSize: (Int, Int) -> Unit, onData: (String) -> Unit = {}, stopped: () -> Boolean) {
    val data = DataInputStream(java.io.BufferedInputStream(input, 64 shl 10))
    val (w, h) = LivePacket.readHello(data) ?: error("not a Court Commander video stream")
    onSize(w, h)
    val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
        if (android.os.Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        setInteger(MediaFormat.KEY_PRIORITY, 0)
    }
    codec.configure(format, surface, null, 0)
    codec.start()
    val info = MediaCodec.BufferInfo()
    try {
        var pts = 0L
        while (!stopped()) {
            val p = LivePacket.read(data)
            if (p.isData) {
                runCatching { onData(String(p.data, Charsets.UTF_8)) }
                continue
            }
            var i = codec.dequeueInputBuffer(100_000)
            while (i < 0 && !stopped()) {
                drain(codec, info)
                i = codec.dequeueInputBuffer(100_000)
            }
            if (i < 0) break
            codec.getInputBuffer(i)!!.apply { clear(); put(p.data) }
            val flags = if (p.isConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
            codec.queueInputBuffer(i, 0, p.data.size, pts, flags)
            pts += 33_333
            drain(codec, info)
        }
    } finally {
        runCatching { codec.stop() }
        codec.release()
    }
}

/** Shows every decoded picture at once: holding them to their timestamps would only add delay. */
private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo) {
    while (true) {
        val o = codec.dequeueOutputBuffer(info, 0)
        if (o < 0) return
        codec.releaseOutputBuffer(o, true)
    }
}
