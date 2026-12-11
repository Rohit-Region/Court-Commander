package com.courtcommander.app

import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.courtcommander.capture.CameraRoute
import com.courtcommander.capture.Clip
import com.courtcommander.capture.ShotRecorder

internal enum class CamState { OPENING, READY, RECORDING, ERROR }

/** What the camera reports, delivered on the main thread. */
internal interface CameraEvents {
    fun onState(newState: CamState, text: String)
    fun onReady(ready: CameraRoute) = Unit
    fun onSaved(clip: Clip) = Unit
    fun onSegment(clip: Clip) = Unit
}

/**
 * The live camera view for [choice], sized to its exact aspect ratio, with an
 * [overlay] drawn over it. Callers wrap it in key() so a new choice gets a new
 * surface and a new camera session.
 */
@Composable
internal fun CameraPane(
    choice: Choice,
    events: CameraEvents,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.(com.courtcommander.capture.Recorder) -> Unit = {},
) {
    val context = LocalContext.current
    val mode = choice.mode
    val outDir = remember { context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)!! }
    val main = remember { Handler(Looper.getMainLooper()) }
    val recorder = remember {
        ShotRecorder(context, choice.routes, mode, outDir, object : ShotRecorder.Listener {
            override fun onReady(route: CameraRoute) {
                rememberRoute(context, mode, route)
                main.post {
                    events.onReady(route)
                    events.onState(CamState.READY, "Ready ($route)")
                }
            }

            override fun onRecording() {
                main.post { events.onState(CamState.RECORDING, "Recording") }
            }

            override fun onSaved(clip: Clip) {
                main.post { events.onSaved(clip) }
            }

            override fun onSegment(clip: Clip) {
                main.post { events.onSegment(clip) }
            }

            override fun onError(error: String) {
                main.post { events.onState(CamState.ERROR, error) }
            }
        })
    }
    DisposableEffect(recorder) { onDispose { recorder.close() } }
    // The preview is shown upright, so in portrait its box is tall: recorded height across, width down.
    val turn = rememberViewTurn(choice.routes.firstOrNull()?.cameraId ?: "0", mode.width, mode.height)
    androidx.compose.runtime.LaunchedEffect(turn.degrees) { recorder.setOrientationHint(turn.degrees) }
    Box(modifier.aspectRatio(turn.uprightWidth.toFloat() / turn.uprightHeight), contentAlignment = Alignment.Center) {
        AndroidView(factory = { ctx ->
            SurfaceView(ctx).apply {
                holder.setFixedSize(mode.width, mode.height)
                // The live video for Display mode is copied from this preview.
                LiveVideo.attach(this, turn.uprightWidth, turn.uprightHeight)
                holder.addCallback(object : SurfaceHolder.Callback {
                    private var opened = false
                    override fun surfaceCreated(h: SurfaceHolder) = Unit
                    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {
                        // The session must see the exact stream size before it starts.
                        if (!opened && w == mode.width && hgt == mode.height) {
                            opened = true
                            recorder.open(h.surface)
                        }
                    }
                    // Off the screen (the app sent home, an overheating warning): let the camera go,
                    // and open it afresh when the preview comes back.
                    override fun surfaceDestroyed(h: SurfaceHolder) {
                        if (!opened) return
                        opened = false
                        recorder.pause()
                        main.post { events.onState(CamState.OPENING, "Camera paused while the app is away") }
                    }
                })
            }
        }, onRelease = { LiveVideo.detach(it) }, update = { LiveVideo.attach(it, turn.uprightWidth, turn.uprightHeight) }, modifier = Modifier.fillMaxSize())
        overlay(recorder)
    }
}
