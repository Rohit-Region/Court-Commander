package com.courtcommander.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import com.courtcommander.court.Replay3D
import com.courtcommander.court.Vec3
import com.courtcommander.court.SpeedConfidence
import kotlin.math.abs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** "192.168.43.1:8080" to the base URL a browser or this screen fetches from. */
fun scoreUrl(address: String) = "http://${address.trim().removePrefix("http://").trimEnd('/')}"

/** The scoring phone's address from its Score tab QR code ("http://192.168.43.1:8080"); null for any other code. */
internal fun addressFromQr(text: String): String? =
    Regex("""^http://((?:\d{1,3}\.){3}\d{1,3}:\d{2,5})/?$""").find(text.trim())?.groupValues?.get(1)

private data class Side(val name: String, val points: Int, val games: Int)

private data class RemoteScore(
    val a: Side,
    val b: Side,
    val server: String,
    val serveFromRight: Boolean,
    val games: List<String>,
    val winner: String?,
    val note: String?,
    val call: RallyCall?,
) {
    companion object {
        fun parse(text: String): RemoteScore {
            val o = JSONObject(text)
            fun side(key: String) = o.getJSONObject(key).let { Side(it.getString("name"), it.getInt("points"), it.getInt("games")) }
            val games = o.optJSONArray("games")
            return RemoteScore(
                a = side("a"),
                b = side("b"),
                server = o.getString("server"),
                serveFromRight = o.getBoolean("serveFromRight"),
                games = (0 until (games?.length() ?: 0)).map { games!!.getString(it) },
                winner = if (o.isNull("winner")) null else o.getString("winner"),
                note = if (o.isNull("note")) null else o.getString("note"),
                call = if (o.isNull("call")) null else parseCall(o.getJSONObject("call")),
            )
        }
    }
}

/** Rebuilt as a full call so this phone draws it with the same replay and banner as the scoring phone. */
private fun parseCall(o: JSONObject): RallyCall {
    fun num(key: String) = if (o.isNull(key)) null else o.optDouble(key)
    val flight = o.optJSONArray("flight")
    return RallyCall(
        rally = o.getInt("rally"),
        // An older scoring phone sends only the short label.
        verdict = o.optString("verdict", o.getString("label")),
        marginCm = o.getDouble("marginCm"),
        sigmaCm = o.optDouble("sigmaCm", 0.0),
        speedKmh = num("speedKmh"),
        secondsToCall = 0.0,
        landingX = num("landingX"),
        landingY = num("landingY"),
        singles = o.optBoolean("singles"),
        speedLabel = SpeedConfidence.entries.firstOrNull { it.key == o.optString("speedLabel") } ?: SpeedConfidence.APPROXIMATE,
        flightPath = flight?.let { a -> Replay3D.decode(DoubleArray(a.length()) { a.optDouble(it) }) },
        landingHidden = o.optBoolean("landingHidden"),
        phoneAt = o.optJSONArray("phone")?.let { Vec3(it.getDouble(0), it.getDouble(1), it.getDouble(2)) },
    )
}

/** Enough for the last several rallies; older ones are in the scoring phone's History. */
private const val MAX_RECENT_CALLS = 12

/** Same rally and verdict means the same call: the poll returns it every second until the next one. */
private fun RallyCall.key() = "$rally|$verdict|$marginCm"

/**
 * Turns a spare phone or tablet into a courtside scoreboard that follows the
 * scoring phone over Wi-Fi or its hotspot.
 */
@Composable
fun DisplayModeScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("display", Context.MODE_PRIVATE) }
    var typed by rememberSaveable { mutableStateOf(prefs.getString("address", "") ?: "") }
    var connected by rememberSaveable { mutableStateOf<String?>(null) }

    val address = connected
    if (address == null) {
        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            Panel(Modifier.widthIn(max = 560.dp).fillMaxWidth(), contentPadding = PaddingValues(24.dp), spacing = 14.dp) {
                SectionHeader("Display mode")
                Text("Show the score from another phone", style = MaterialTheme.typography.headlineMedium)
                SupportingText("Join the scoring phone's Wi-Fi or hotspot, then scan the QR code on its Score tab, or type the address shown there.")
                var scanError by remember { mutableStateOf<String?>(null) }
                PrimaryButton("Scan the QR code", onClick = {
                    scanError = null
                    com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(
                        context,
                        com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build(),
                    ).startScan()
                        .addOnSuccessListener { code ->
                            val a = addressFromQr(code.rawValue.orEmpty())
                            if (a == null) {
                                scanError = "That QR code is not a Court Commander scoreboard. Scan the one on the scoring phone's Score tab."
                            } else {
                                typed = a
                                prefs.edit().putString("address", a).apply()
                                connected = a
                            }
                        }
                        .addOnFailureListener { scanError = "The scanner could not start: ${it.message}. Type the address instead." }
                })
                scanError?.let { Text(it, color = Palette.Out, style = MaterialTheme.typography.bodyMedium) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        typed, { typed = it },
                        label = { Text("Address, e.g. 192.168.43.1:8080") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    PrimaryButton("Connect", enabled = typed.isNotBlank(), onClick = {
                        val a = typed.trim()
                        prefs.edit().putString("address", a).apply()
                        connected = a
                    })
                }
            }
        }
    } else {
        RemoteBoard(address, onDisconnect = { connected = null })
    }
}

@Composable
private fun RemoteBoard(address: String, onDisconnect: () -> Unit) {
    var score by remember(address) { mutableStateOf<RemoteScore?>(null) }
    var lost by remember(address) { mutableStateOf(false) }
    // The call being played as a broadcast moment; null shows the plain scoreboard.
    var playing by remember(address) { mutableStateOf<RallyCall?>(null) }
    var seenKey by remember(address) { mutableStateOf<String?>(null) }
    // Calls this phone has received, newest last, so any of them can be played again from here.
    var recent by remember(address) { mutableStateOf<List<RallyCall>>(emptyList()) }
    var picking by remember(address) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    DisposableEffect(address) {
        val url = URL(scoreUrl(address) + "/score.json")
        val job = scope.launch {
            while (isActive) {
                val result = withContext(Dispatchers.IO) { runCatching { RemoteScore.parse(fetch(url)) } }
                // A failed poll keeps the last score up: a blank board mid-rally is worse than a stale one.
                result.onSuccess {
                    val call = it.call
                    // The call already up when this phone connects is old news; only new rallies get the show.
                    if (call != null && call.key() != seenKey) {
                        if (score != null) playing = call
                        seenKey = call.key()
                        recent = (recent + call).takeLast(MAX_RECENT_CALLS)
                    }
                    score = it
                    lost = false
                }.onFailure { lost = true }
                delay(1_000)
            }
        }
        onDispose { job.cancel() }
    }

    val s = score
    val portrait = isPortrait()
    val status = when {
        lost -> "Lost the scoring phone; retrying"
        s == null -> ""
        s.winner != null -> "${s.winner} win the match"
        s.note != null -> s.note
        s.games.isNotEmpty() -> "Games: " + s.games.joinToString(", ")
        else -> ""
    }
    // Most of the screen is the camera, live, since the play is what people watch; the score takes a
    // narrow strip beside it in landscape, or below it in portrait, with the cards turned to fit. A call
    // being replayed, or the list of calls, gets half, as a 3D replay is unreadable in a strip.
    val board = @Composable { boardModifier: Modifier ->
        Box(boardModifier) {
            val show = playing
            if (picking) {
                RecentCalls(recent, Modifier.fillMaxSize(), onPick = { playing = it; picking = false }, onClose = { picking = false })
            } else if (show != null) {
                CallMoment(show, portrait, Modifier.fillMaxSize(), onDone = { playing = null })
            } else if (s == null) {
                Box(Modifier.fillMaxSize().panel(), contentAlignment = Alignment.Center) {
                    Text(
                        if (lost) "Lost the scoring phone; retrying" else "Connecting to $address",
                        color = if (lost) Palette.Out else Palette.Muted,
                        style = MaterialTheme.typography.headlineLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else if (!portrait) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ScoreCard(s.a.name, s.a.points, s.a.games, serving = s.server == "A" && s.winner == null, s.serveFromRight, Modifier.weight(1f).fillMaxWidth())
                    ScoreCard(s.b.name, s.b.points, s.b.games, serving = s.server == "B" && s.winner == null, s.serveFromRight, Modifier.weight(1f).fillMaxWidth())
                }
            } else {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ScoreCard(s.a.name, s.a.points, s.a.games, serving = s.server == "A" && s.winner == null, s.serveFromRight, Modifier.weight(1f))
                    ScoreCard(s.b.name, s.b.points, s.b.games, serving = s.server == "B" && s.winner == null, s.serveFromRight, Modifier.weight(1f))
                }
            }
        }
    }
    val boardShare = if (playing != null || picking || s == null) 1f else SCORE_SHARE
    Column(Modifier.fillMaxSize().padding(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (portrait) {
            Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LiveVideoView(address, Modifier.weight(1f).fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)))
                board(Modifier.weight(boardShare).fillMaxWidth())
            }
        } else {
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                LiveVideoView(address, Modifier.weight(1f).fillMaxSize().clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)))
                board(Modifier.weight(boardShare).fillMaxSize())
            }
        }
        val statusText = @Composable { modifier: Modifier ->
            Text(
                status,
                color = if (lost) Palette.Out else Palette.Chalk,
                style = MaterialTheme.typography.headlineLarge.merge(CourtType.number),
                fontSize = if (portrait) 24.sp else 20.sp,
                maxLines = if (portrait) 2 else 1,
                modifier = modifier,
            )
        }
        // Plays the latest call again, or opens the list to pick an earlier one.
        val replayButtons = @Composable {
            recent.lastOrNull()?.let { last ->
                SecondaryButton(if (last.flightPath != null) "3D replay" else "Replay", onClick = { picking = false; playing = last })
            }
            if (recent.size > 1) SecondaryButton("Earlier", onClick = { playing = null; picking = true })
        }
        if (portrait) {
            // Too narrow for status, call and button on one line: the call gets its own row.
            Column(Modifier.fillMaxWidth().panel().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                s?.call?.let { CallLine(it) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    statusText(Modifier.weight(1f))
                    replayButtons()
                    SecondaryButton("Change", onClick = onDisconnect)
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().panel().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                statusText(Modifier.weight(1f))
                s?.call?.let { CallLine(it) }
                replayButtons()
                SecondaryButton("Change", onClick = onDisconnect)
            }
        }
    }
}

/**
 * One rally's call as the scoring phone shows a review: the 3D replay flies to
 * the landing, the verdict is stamped, the banner slides in, then the board
 * returns. A call without a fitted flight skips straight to the stamp. Tap to skip.
 */
@Composable
private fun CallMoment(call: RallyCall, portrait: Boolean, modifier: Modifier, onDone: () -> Unit) {
    val path = call.flightPath
    val color = callColor(call.label)
    var revealed by remember(call) { mutableStateOf(path == null) }
    val context = LocalContext.current
    LaunchedEffect(call, revealed) {
        if (!revealed) return@LaunchedEffect
        Stings.play(context, Stings.forCall(call.label))
        delay(HOLD_MS)
        onDone()
    }
    Column(
        modifier.clickable(onClick = onDone),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.weight(1f).fillMaxWidth().clip(RowShape).panel()) {
            if (path != null) {
                ReplayView(path, call.sigmaCm / 100, color, Modifier.fillMaxSize(), phone = call.phoneAt) { revealed = true }
            }
            TagBug("LINE CALL", "R${call.rally}", Modifier.align(Alignment.TopStart).padding(12.dp))
            if (revealed) {
                val sub = when (call.label) {
                    "TOO CLOSE" -> "TOO CLOSE TO CALL"
                    // The margin of an untrusted fit is not worth printing as if it were a call.
                    "NO CALL" -> "NOT SURE ENOUGH TO CALL"
                    else -> "%.1f CM %s".format(abs(call.marginCm), if (call.marginCm >= 0) "INSIDE" else "OUTSIDE")
                }
                CallStamp(
                    call.label, sub,
                    Modifier.align(if (path != null) Alignment.TopCenter else Alignment.Center).padding(top = 36.dp),
                    delayMs = 150, color = color,
                )
            }
        }
        // Composed only once revealed, so it slides in when the replay lands.
        if (revealed) LowerThird(call, Modifier.fillMaxWidth(), compact = portrait)
    }
}

/** The score's share of the screen against the live camera's 1, while no call is being replayed. */
private const val SCORE_SHARE = 0.32f

/** How long the verdict stays up before the board comes back. */
private const val HOLD_MS = 6_000L

@Composable
private fun CallLine(c: RallyCall) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        CallPill(c.label, fontSize = 34.sp)
        Text(
            "%.1f cm".format(abs(c.marginCm)) + (c.speedText()?.let { " · $it" } ?: ""),
            color = Palette.Chalk, fontSize = 28.sp, style = CourtType.number,
        )
    }
}

/** Short timeouts so a dropped hotspot shows as lost within a couple of polls, not after a minute. */
private fun fetch(url: URL): String {
    val conn = url.openConnection() as HttpURLConnection
    return try {
        conn.connectTimeout = 2_000
        conn.readTimeout = 2_000
        conn.useCaches = false
        if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
        conn.inputStream.bufferedReader().use { it.readText() }
    } finally {
        conn.disconnect()
    }
}

/** The calls this phone has received, newest first; tap one to play it again. */
@Composable
private fun RecentCalls(calls: List<RallyCall>, modifier: Modifier, onPick: (RallyCall) -> Unit, onClose: () -> Unit) {
    Column(modifier.panel().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Play a call again", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            SecondaryButton("Close", onClick = onClose)
        }
        androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(calls.reversed().size) { i ->
                val c = calls.reversed()[i]
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(c) }.background(Palette.Ground.copy(alpha = 0.5f), androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Rally ${c.rally}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(110.dp))
                    Text(c.label, color = callColor(c.label), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text(if (c.flightPath != null) "3D ›" else "›", color = Palette.Accent, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}
