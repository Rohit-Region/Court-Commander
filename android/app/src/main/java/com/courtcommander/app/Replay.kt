package com.courtcommander.app

import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import android.widget.VideoView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

/**
 * Loops the landing in slow motion: from [leadMs] before the shuttle touches
 * down to [tailMs] after, at 1/8 speed, so a 240 fps clip plays at about 30
 * frames a second and every frame of the landing is seen.
 */
@Composable
fun LandingReplay(video: File, landingFrame: Int, fps: Int, modifier: Modifier = Modifier, leadMs: Int = 500, tailMs: Int = 300) {
    val landingMs = (landingFrame * 1000L / fps).toInt()
    val startMs = (landingMs - leadMs).coerceAtLeast(0)
    val endMs = landingMs + tailMs
    val main = remember { Handler(Looper.getMainLooper()) }
    // Held in a remembered box so the loop below sees the player the VideoView prepares.
    val player = remember { arrayOfNulls<MediaPlayer>(1) }

    val loop = remember {
        object : Runnable {
            override fun run() {
                player[0]?.let { if (it.currentPosition >= endMs) it.seekTo(startMs.toLong(), MediaPlayer.SEEK_CLOSEST) }
                main.postDelayed(this, 40)
            }
        }
    }
    DisposableEffect(video) {
        main.post(loop)
        onDispose { main.removeCallbacks(loop) }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            VideoView(ctx).apply {
                setOnPreparedListener { mp ->
                    player[0] = mp
                    mp.isLooping = false
                    mp.setVolume(0f, 0f)
                    runCatching { mp.playbackParams = PlaybackParams().setSpeed(0.125f) }
                    mp.seekTo(startMs.toLong(), MediaPlayer.SEEK_CLOSEST)
                    mp.start()
                }
                setVideoPath(video.absolutePath)
            }
        },
    )
}

/** Capture rate from the recorder's file name, e.g. shot-20261106-111705-240fps.mp4. */
fun fpsFromName(video: File): Int? = Regex("-(\\d+)fps").find(video.name)?.groupValues?.get(1)?.toIntOrNull()

/** One shot to loop on its own: its piece of video ([ShotReplay]'s order) and its frames there. */
data class ShotWindow(val piece: Int, val first: Int, val last: Int)

/** Where a rally's replay is: which of its pieces of video ([ShotReplay]'s order) and which frame of it. */
data class ReplayAt(val piece: Int, val frame: Int)

/**
 * A followed rally played through from a little before its first shot to a little after its last,
 * one piece of video after the next, then round again; or, given [only], that one shot looped. Each shot's path is drawn as the shuttle
 * flies it, so the line on the court is always the shot being played. [slow] plays every frame (an
 * eighth of real speed for slow motion, a quarter otherwise); [onAt] hears where the replay is, a
 * few times a second, so the shot playing now can be named beside it.
 */
@Composable
fun ShotReplay(rally: List<VideoImport.Shot>, modifier: Modifier = Modifier, slow: Boolean = true, only: ShotWindow? = null, onAt: (ReplayAt) -> Unit = {}, onLooped: () -> Unit = {}) {
    val pieces = remember(rally) { rally.map { it.video }.distinct() }
    val shot = rally.last()
    val firstFrame = rally.first().track.frames.first()
    val lastFrame = rally.last().track.frames.last()
    val pad = 0.3 * shot.fps
    fun startMs(piece: Int) = if (only != null) ((only.first - pad).coerceAtLeast(0.0) * 1000 / shot.fps).toLong() else if (piece == 0) ((firstFrame - pad).coerceAtLeast(0.0) * 1000 / shot.fps).toLong() else 0L
    // A piece before the last plays to its end, where the next one takes over.
    fun endMs(piece: Int) = if (only != null) ((only.last + pad) * 1000 / shot.fps).toLong() else if (piece == pieces.lastIndex) ((lastFrame + pad) * 1000 / shot.fps).toLong() else Long.MAX_VALUE
    val speed = when {
        !slow -> 1f
        shot.fps >= 100 -> 0.125f
        else -> 0.25f
    }
    val sideways = shot.rotation % 180 != 0
    val aspect = if (sideways) shot.height.toFloat() / shot.width else shot.width.toFloat() / shot.height
    val main = remember { Handler(Looper.getMainLooper()) }
    val player = remember { arrayOfNulls<MediaPlayer>(1) }
    val view = remember { arrayOfNulls<VideoView>(1) }
    // Read by the player's callbacks, which outlive a recomposition.
    val state = remember { IntArray(1) }
    val speedNow = remember { FloatArray(1) }
    speedNow[0] = speed
    val onAtNow by androidx.compose.runtime.rememberUpdatedState(onAt)
    var at by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(ReplayAt(only?.piece ?: 0, only?.first ?: firstFrame)) }
    fun open(piece: Int) {
        state[0] = piece
        player[0] = null
        view[0]?.setVideoPath(pieces[piece].absolutePath)
    }
    val onLoopedNow by androidx.compose.runtime.rememberUpdatedState(onLooped)
    fun next() {
        // Heard once per time round, so a reel can move on when its clip has played through.
        if (only != null || state[0] >= pieces.lastIndex) onLoopedNow()
        if (only != null) player[0]?.seekTo(startMs(state[0]), MediaPlayer.SEEK_CLOSEST) ?: open(only.piece)
        else open(if (state[0] < pieces.lastIndex) state[0] + 1 else 0)
    }
    val loop = remember(rally) {
        object : Runnable {
            override fun run() {
                runCatching {
                    player[0]?.let { mp ->
                        val pos = mp.currentPosition.toLong()
                        if (pos >= endMs(state[0])) next()
                        else {
                            val now = ReplayAt(state[0], (pos * shot.fps / 1000).toInt())
                            if (now != at) { at = now; onAtNow(now) }
                        }
                    }
                }
                main.postDelayed(this, 40)
            }
        }
    }
    DisposableEffect(rally) {
        main.post(loop)
        onDispose {
            main.removeCallbacks(loop)
            player[0] = null
        }
    }
    androidx.compose.runtime.LaunchedEffect(speed) {
        runCatching { player[0]?.let { it.playbackParams = it.playbackParams.setSpeed(speed) } }
    }
    val paths = remember(rally) {
        rally.map { s ->
            pieces.indexOf(s.video) to s.track.frames.indices.map { k ->
                s.track.frames[k] to bufferToDisplay(com.courtcommander.court.Pixel(s.track.u[k], s.track.v[k]), s.width, s.height, s.rotation)
            }
        }
    }
    androidx.compose.foundation.layout.Box(modifier, contentAlignment = androidx.compose.ui.Alignment.Center) {
        androidx.compose.foundation.layout.Box(Modifier.aspectRatio(aspect)) {
            AndroidView(
                modifier = Modifier.matchParentSize(),
                factory = { ctx ->
                    VideoView(ctx).apply {
                        view[0] = this
                        setOnPreparedListener { mp ->
                            player[0] = mp
                            mp.setVolume(0f, 0f)
                            runCatching { mp.playbackParams = PlaybackParams().setSpeed(speedNow[0]) }
                            mp.seekTo(startMs(state[0]), MediaPlayer.SEEK_CLOSEST)
                            mp.start()
                        }
                        setOnCompletionListener { next() }
                        state[0] = only?.piece ?: 0
                        setVideoPath(pieces[state[0]].absolutePath)
                    }
                },
            )
            androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                // Only this piece's paths, each as far as the shuttle has got: the line is the shot playing now.
                for ((piece, path) in paths) {
                    if (piece != at.piece) continue
                    val flown = path.filter { it.first <= at.frame }
                    if (flown.isEmpty()) continue
                    // A shot that ended over a second ago has gone; the court shows the shot in play.
                    if (at.frame - flown.last().first > shot.fps) continue
                    val line = androidx.compose.ui.graphics.Path()
                    flown.forEachIndexed { i, (_, p) ->
                        val x = p.x * size.width
                        val y = p.y * size.height
                        if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
                    }
                    drawPath(line, Palette.Accent, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.dp.toPx()))
                    val head = flown.last().second
                    drawCircle(Palette.TooClose, 6.dp.toPx(), androidx.compose.ui.geometry.Offset(head.x * size.width, head.y * size.height))
                }
            }
        }
    }
}
