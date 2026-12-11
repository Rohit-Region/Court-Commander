package com.courtcommander.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.courtcommander.court.RallyStory
import com.courtcommander.court.ShotFacts
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** One piece's part of a rally: from [fromS] to [toS] seconds into [video]. */
internal class ExportClip(val video: File, val fromS: Double, val toS: Double)

/** A shot as the saved video shows it: its facts, from [atS] seconds into the saved video. */
internal class ExportShot(val number: Int, val facts: ShotFacts, val atS: Double, val endS: Double)

internal class ExportPlan(val clips: List<ExportClip>, val shots: List<ExportShot>) {
    val seconds get() = clips.sumOf { it.toS - it.fromS }
}

/**
 * The stretch of video a rally needs, and when each shot plays in it: a little before the serve
 * and after the last shot in the pieces it starts and ends in, and the whole of any piece between.
 * [rally] as [trackedRallies] groups it, [shots] as [rallyShots] lists them, [lengthOf] a piece's seconds.
 */
internal fun exportPlan(rally: List<VideoImport.Shot>, shots: List<Pair<Int, ShotFacts>>, lengthOf: (File) -> Double): ExportPlan {
    val pieces = rally.map { it.video }.distinct()
    val clips = pieces.mapIndexed { k, piece ->
        val own = rally.filter { it.video == piece }
        val fps = own.first().fps
        val length = lengthOf(piece)
        val from = if (k == 0) (own.minOf { it.track.frames.first() } / fps - LEAD_S).coerceAtLeast(0.0) else 0.0
        val to = if (k == pieces.lastIndex) (own.maxOf { it.track.frames.last() } / fps + TAIL_S).coerceAtMost(length) else length
        ExportClip(piece, from, maxOf(to, from + 0.1))
    }
    val offsets = clips.runningFold(0.0) { acc, c -> acc + (c.toS - c.fromS) }
    val placed = shots.mapIndexed { i, (piece, f) ->
        val fps = rally.first { it.video == pieces[piece] }.fps
        val clip = clips[piece]
        ExportShot(i + 1, f, (offsets[piece] + f.startFrame / fps - clip.fromS).coerceAtLeast(0.0), offsets[piece] + f.endFrame / fps - clip.fromS)
    }
    return ExportPlan(clips, placed)
}

private const val LEAD_S = 1.0
private const val TAIL_S = 1.5

/** What the saved video says at the bottom of the picture while [shot] plays; null [shot] is before the serve. */
internal fun overlayLines(title: String, shot: ExportShot?, total: Int, end: String?, who: (String) -> String): Pair<String, String> {
    if (shot == null) return title to "$total shots"
    val f = shot.facts
    val detail = listOfNotNull(
        f.hitter?.let(who),
        f.kind?.label,
        f.speedKmh?.let { "${it.roundToInt()} km/h" },
        f.launchDeg?.let { "${abs(it).roundToInt()}° ${if (it < 0) "down" else "up"}" },
        f.netClearanceM?.takeIf { it > 0 }?.let { "%.2f m over the net".format(it) },
    ).joinToString(" · ").ifEmpty { "not measured" }
    val head = "$title · shot ${shot.number} of $total" + (end?.let { " · ends $it" } ?: "")
    return head to detail
}

/**
 * Saves one rally to the phone's gallery (Movies/Court Commander), its video cut from the pieces it
 * crosses with each shot's hitter, kind, speed and angle written on the picture as it plays, ready to
 * share. The video is re-encoded to carry the writing, so it takes a while: about the rally's own
 * length at 240 fps on this class of phone.
 */
internal object RallyExport {
    @Volatile var busy = false
        private set

    fun save(
        context: Context,
        title: String,
        rally: List<VideoImport.Shot>,
        shots: List<Pair<Int, ShotFacts>>,
        story: RallyStory?,
        onProgress: (Int) -> Unit,
        onDone: (Result<Uri>) -> Unit,
    ) {
        if (busy || rally.isEmpty()) return
        busy = true
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        fun finish(r: Result<Uri>) = main.post { busy = false; onDone(r) }
        Thread {
            val prepared = runCatching {
                val plan = exportPlan(rally, shots) { f -> durationS(f) }
                val (w, h, rotation) = VideoImport.videoShape(rally.first().video)
                plan to (if (rotation % 180 == 0) w else h)
            }
            main.post {
                prepared.onFailure { finish(Result.failure(it)) }.onSuccess { (plan, width) ->
                    runCatching { start(app, title, plan, story, width, main, onProgress, ::finish) }.onFailure { finish(Result.failure(it)) }
                }
            }
        }.start()
    }

    private fun durationS(video: File): Double = runCatching {
        android.media.MediaMetadataRetriever().run {
            try {
                setDataSource(video.absolutePath)
                extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() / 1000.0
            } finally { release() }
        }
    }.getOrDefault(MatchFootage.PIECE_SECONDS.toDouble())

    private fun start(
        context: Context, title: String, plan: ExportPlan, story: RallyStory?, frameWidth: Int,
        main: Handler, onProgress: (Int) -> Unit, finish: (Result<Uri>) -> Unit,
    ) {
        val items = plan.clips.map { c ->
            val item = MediaItem.Builder().setUri(Uri.fromFile(c.video)).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs((c.fromS * 1000).toLong())
                    .setEndPositionMs((c.toS * 1000).toLong())
                    .build(),
            ).build()
            EditedMediaItem.Builder(item).setRemoveAudio(true).build()
        }
        val overlay = StatsOverlay(context, title, plan, story?.end?.label, frameWidth)
        val composition = Composition.Builder(EditedMediaItemSequence.Builder(items).build())
            .setEffects(Effects(emptyList(), listOf(OverlayEffect(listOf(overlay)))))
            .build()
        val out = File(context.cacheDir, "rally-export.mp4").apply { delete() }
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    Thread { finish(runCatching { publish(context, out, title) }.also { out.delete() }) }.start()
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    out.delete()
                    finish(Result.failure(exportException))
                }
            })
            .build()
        transformer.start(composition, out.absolutePath)
        val holder = ProgressHolder()
        main.post(object : Runnable {
            override fun run() {
                if (!busy) return
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                main.postDelayed(this, 500)
            }
        })
    }

    /** Offers a saved rally to WhatsApp, Instagram and the rest. */
    fun share(context: Context, uri: Uri) {
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(android.content.Intent.createChooser(send, "Share rally"))
    }

    /** Copies the finished video into the gallery and returns its address there. */
    private fun publish(context: Context, video: File, title: String): Uri {
        val resolver = context.contentResolver
        val name = title.replace(Regex("[^A-Za-z0-9 ]+"), "").trim().replace(' ', '-') + "-" +
            SimpleDateFormat("HHmmss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Court Commander")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("The gallery would not take the video")
        try {
            resolver.openOutputStream(uri)!!.use { out -> video.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }
}

/**
 * The band of writing along the bottom of the saved video: the rally and which shot is playing, then
 * that shot's hitter, kind, speed and angle. Drawn once per shot and reused for every frame of it.
 */
private class StatsOverlay(
    private val context: Context,
    private val title: String,
    private val plan: ExportPlan,
    private val end: String?,
    frameWidth: Int,
) : BitmapOverlay() {
    private val width = frameWidth.coerceAtLeast(480)
    private val height = (width * 0.11).toInt()
    private val drawn = HashMap<Int, Bitmap>()
    private val settings: OverlaySettings = StaticOverlaySettings.Builder()
        .setBackgroundFrameAnchor(0f, -0.96f)
        .setOverlayFrameAnchor(0f, -1f)
        .build()

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = settings

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val t = presentationTimeUs / 1e6
        val index = plan.shots.indexOfLast { it.atS <= t }
        return drawn.getOrPut(index) { draw(index) }
    }

    private fun draw(index: Int): Bitmap {
        val shot = plan.shots.getOrNull(index)
        val last = index == plan.shots.lastIndex
        val (head, detail) = overlayLines(title, shot, plan.shots.size, end.takeIf { last }) { PlayerProfiles.shown(context, it) }
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val pad = height * 0.12f
        c.drawRoundRect(RectF(pad, 0f, width - pad, height.toFloat()), height * 0.2f, height * 0.2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 8, 12, 16) })
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(56, 225, 255); textSize = height * 0.27f; typeface = Typeface.DEFAULT_BOLD }
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = height * 0.36f; typeface = Typeface.DEFAULT_BOLD }
        c.drawText(head, pad * 2.5f, height * 0.38f, small)
        c.drawText(detail, pad * 2.5f, height * 0.82f, big)
        return bmp
    }
}
