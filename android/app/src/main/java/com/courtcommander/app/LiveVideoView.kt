package com.courtcommander.app

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/** The scoring phone's camera, live, filling [modifier] at the picture's own shape; reconnects by itself. */
@Composable
internal fun LiveVideoView(address: String, modifier: Modifier = Modifier) {
    val host = remember(address) { address.trim().removePrefix("http://").substringBefore('/').substringBefore(':') }
    var shape by remember(address) { mutableStateOf<Float?>(null) }
    var status by remember(address) { mutableStateOf("Connecting to the camera") }
    var players by remember(address) { mutableStateOf<List<ShownPlayer>>(emptyList()) }
    var playersAt by remember(address) { mutableStateOf(0L) }
    var shots by remember(address) { mutableStateOf<List<ShotLine>>(emptyList()) }
    var shotsAt by remember(address) { mutableStateOf(0L) }
    var shuttle by remember(address) { mutableStateOf<ShuttleMark?>(null) }
    var rally by remember(address) { mutableStateOf<RallyLine?>(null) }
    var courtReady by remember(address) { mutableStateOf(true) }
    var map by remember(address) { mutableStateOf<CourtMapState?>(null) }
    var mapAt by remember(address) { mutableStateOf(0L) }
    // Tags from a scoring phone that stopped tracking would otherwise stay frozen on a moving picture.
    androidx.compose.runtime.LaunchedEffect(address) {
        while (true) {
            kotlinx.coroutines.delay(500)
            if (players.isNotEmpty() && android.os.SystemClock.uptimeMillis() - playersAt > STALE_MS) players = emptyList()
            if (map != null && android.os.SystemClock.uptimeMillis() - mapAt > MAP_STALE_MS) map = null
            if (shots.isNotEmpty() && android.os.SystemClock.uptimeMillis() - shotsAt > ShotLine.SHOWN_MS) shots = emptyList()
        }
    }
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        Box(shape?.let { Modifier.aspectRatio(it) } ?: Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        @Volatile private var open = false
                        private var socket: Socket? = null

                        override fun surfaceCreated(h: SurfaceHolder) {
                            open = true
                            thread(name = "LiveVideoReceive", isDaemon = true) {
                                while (open) {
                                    val result = runCatching {
                                        Socket().use { s ->
                                            socket = s
                                            s.tcpNoDelay = true
                                            s.connect(InetSocketAddress(host, LiveVideo.PORT), 3_000)
                                            receiveLiveVideo(s.getInputStream(), h.surface, onSize = { w, hh ->
                                                post { shape = w.toFloat() / hh; status = "" }
                                            }, onData = { json ->
                                                val shot = ShotLine.decode(json)
                                                val mark = if (shot == null) ShuttleMark.decode(json) else null
                                                val count = if (shot == null && mark == null) RallyLine.decode(json) else null
                                                val court = if (shot == null && mark == null && count == null) CourtStatus.decode(json) else null
                                                val courtMap = if (shot == null && mark == null && count == null && court == null) MapWire.decode(json) else null
                                                if (shot != null) post { shots = ShotLine.keep(shots, shot); shotsAt = android.os.SystemClock.uptimeMillis() }
                                                else if (courtMap != null) post { map = courtMap; mapAt = android.os.SystemClock.uptimeMillis() }
                                                else if (court != null) post { courtReady = court }
                                                // A new rally starts its own list, so the last rally's speeds are not read as this one's.
                                                else if (count != null) post { if (count.number != rally?.number) shots = emptyList(); rally = count }
                                                else if (mark != null) post { shuttle = mark.takeIf { it.trail.isNotEmpty() || it.landing != null } }
                                                else {
                                                    val shown = PlayersWire.decode(json)
                                                    post { players = shown; playersAt = android.os.SystemClock.uptimeMillis() }
                                                }
                                            }, stopped = { !open })
                                        }
                                    }
                                    if (!open) break
                                    val why = result.exceptionOrNull()?.message.orEmpty()
                                    post { status = "No camera picture yet; retrying" + if (why.isNotBlank()) "\n$why" else "" }
                                    Thread.sleep(1_000)
                                }
                            }
                        }

                        override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hh: Int) = Unit

                        override fun surfaceDestroyed(h: SurfaceHolder) {
                            open = false
                            runCatching { socket?.close() }
                        }
                    })
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        PlayersOverlay(players)
        ShuttleOverlay(shuttle)
        ShotLines(shots, Modifier.align(Alignment.BottomStart).padding(8.dp))
        RallyBadge(rally, Modifier.align(Alignment.TopStart).padding(8.dp))
        map?.let { CourtMap(it, Modifier.align(Alignment.BottomEnd).padding(8.dp).fillMaxHeight(0.45f)) }
        if (!courtReady) CourtWarning(Modifier.align(Alignment.Center).padding(12.dp))
        }
        if (status.isNotEmpty()) {
            Text(status, color = Palette.Muted, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
        }
    }
}

private const val STALE_MS = 1_500L
// Players are placed a few times a second; a map this old is from a phone that stopped watching.
private const val MAP_STALE_MS = 3_000L
