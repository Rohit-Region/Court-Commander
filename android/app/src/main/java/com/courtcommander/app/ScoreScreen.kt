package com.courtcommander.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.courtcommander.court.Team

/**
 * The match score, big enough to read from the court. Tap a side to give it
 * the rally. Any phone on the same Wi-Fi or hotspot can show it too.
 */
@Composable
fun ScoreScreen(onOpenDisplay: () -> Unit = {}) {
    val s = Scoreboard.state
    var confirmNew by remember { mutableStateOf(false) }
    val addresses = remember { DisplayServer.addresses() }
    val context = androidx.compose.ui.platform.LocalContext.current

    val portrait = isPortrait()
    SplitPanes(portrait, Modifier.fillMaxSize().padding(12.dp), secondWidth = 272.dp, firstHeightFraction = 0.62f, first = {
        // Portrait stacks the sides top and bottom, so each card keeps the full width for its digits.
        if (portrait) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TeamHalf(Team.A, Modifier.weight(1f).fillMaxWidth())
                TeamHalf(Team.B, Modifier.weight(1f).fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TeamHalf(Team.A, Modifier.weight(1f))
                TeamHalf(Team.B, Modifier.weight(1f))
            }
        }
    }) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                s.winner?.let { "${Scoreboard.name(it)} win the match" } ?: s.note?.let(::named) ?: "Tap a side to give it the rally",
                style = MaterialTheme.typography.headlineSmall,
                color = if (s.winner != null) Palette.In else Palette.Chalk,
            )
            if (s.finished.isNotEmpty()) {
                Text("Games: " + s.finished.joinToString(", "), style = MaterialTheme.typography.bodyMedium.merge(CourtType.number), color = Palette.Muted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Undo", onClick = Scoreboard::undo, modifier = Modifier.weight(1f))
                SecondaryButton(
                    if (confirmNew) "Tap again to clear" else "New match",
                    onClick = {
                        // First tap arms, second tap clears: a stray tap must not wipe a match, or its full footage.
                        if (confirmNew) { Scoreboard.newMatch(); MatchFootage.clear(context) }
                        confirmNew = !confirmNew
                    },
                    armed = confirmNew,
                    modifier = Modifier.weight(1.4f),
                )
            }
            Spacer(Modifier.height(2.dp))
            SectionHeader("Sides")
            OutlinedTextField(Scoreboard.nameA, { Scoreboard.nameA = it }, label = { Text("Left side") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(Scoreboard.nameB, { Scoreboard.nameB = it }, label = { Text("Right side") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(2.dp))
            SectionHeader("Automatic points")
            androidx.compose.runtime.LaunchedEffect(Unit) { Scoreboard.loadSettings(context) }
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceChip("Off", selected = !Scoreboard.autoPoints, onClick = { Scoreboard.autoPoints = false; Scoreboard.saveSettings(context) })
                ChoiceChip("After each rally", selected = Scoreboard.autoPoints, onClick = { Scoreboard.autoPoints = true; Scoreboard.saveSettings(context) })
            }
            if (Scoreboard.autoPoints) {
                Text("At the phone's end when the match started", style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Team.entries.forEach { t ->
                        ChoiceChip(Scoreboard.name(t), selected = Scoreboard.startNear == t, onClick = { Scoreboard.startNear = t; Scoreboard.saveSettings(context) })
                    }
                }
                SupportingText(
                    "When Court Read sees a rally end with the shuttle clearly in or out, the point goes on the score at once, with Undo for 8 seconds. " +
                        "The line call a few seconds later confirms it, or moves the point if it disagrees. " +
                        "Ends change after each game and at 11 in the deciding game. A landing near a line, a net cord or a missed shuttle still needs a tap here.",
                )
            }
            Spacer(Modifier.height(2.dp))
            SectionHeader("Show on another phone")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                addresses.firstOrNull()?.let {
                    QrCode(scoreUrl(it), Modifier.width(104.dp).clip(RoundedCornerShape(8.dp)))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (addresses.isEmpty()) {
                        SupportingText("Turn on Wi-Fi or this phone's hotspot, then come back to this tab.")
                    } else {
                        SupportingText("Join the same Wi-Fi or this phone's hotspot, then scan or open:")
                        addresses.forEach {
                            Text("http://$it", style = MaterialTheme.typography.bodySmall.merge(CourtType.number), color = Palette.Accent)
                        }
                    }
                }
            }
            SecondaryButton("Make this phone the display", onClick = onOpenDisplay, icon = CourtIcons.Display)
            SupportingText("For the phone that shows the score to the players: it joins the scoring phone and shows the score, calls and court map.")
            var localOk by remember { mutableStateOf(LocalNetwork.granted(context)) }
            val askLocal = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
            ) { localOk = it }
            if (!localOk) {
                SupportingText("Other phones cannot connect until Court Commander may use the local network.", color = Palette.Out)
                SecondaryButton("Allow local network", onClick = { askLocal.launch(LocalNetwork.PERMISSION) })
            }
            // Polled, not pushed: the server runs on its own threads and this is a once-a-second glance.
            var lastVisit by remember { mutableStateOf(DisplayServer.lastVisit) }
            LaunchedEffect(Unit) {
                while (true) {
                    lastVisit = DisplayServer.lastVisit
                    kotlinx.coroutines.delay(1_000)
                }
            }
            Text(
                lastVisit?.let { "Last viewer $it" } ?: "No other phone has connected yet.",
                style = MaterialTheme.typography.bodySmall.merge(CourtType.number),
                color = if (lastVisit?.contains("failed") == true) Palette.Out else Palette.Muted,
            )
            SupportingText("Another phone with this app can use its Display tab instead.")
        }
    }
}

@Composable
private fun TeamHalf(t: Team, modifier: Modifier) {
    val s = Scoreboard.state
    val context = androidx.compose.ui.platform.LocalContext.current
    val view = androidx.compose.ui.platform.LocalView.current
    ScoreCard(
        name = Scoreboard.withSide(t),
        points = s.current.of(t),
        games = s.gamesWon(t),
        serving = s.server == t && s.winner == null,
        serveFromRight = s.serveFromRight,
        won = s.winner == t,
        onClick = if (s.winner == null) ({
            view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
            Stings.play(context, Sting.POINT)
            Scoreboard.point(t)
        }) else null,
        modifier = modifier,
    )
}

/**
 * One side's score as it should read from across the court, styled like a TV
 * scoreboard: the name on a strip (cyan for the serving side), huge points,
 * then games and the serve light. Text sizes follow the card's height, so the
 * same card fits a phone and fills a tablet.
 */
@Composable
internal fun ScoreCard(
    name: String,
    points: Int,
    games: Int,
    serving: Boolean,
    serveFromRight: Boolean,
    modifier: Modifier = Modifier,
    won: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val edge = when {
        won -> Palette.In
        serving -> Palette.Accent
        else -> Palette.Hairline
    }
    BoxWithConstraints(
        modifier
            .fillMaxHeight()
            .clip(PanelShape)
            .panel(border = edge, borderWidth = if (edge == Palette.Hairline) 1.dp else 2.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        val h = maxHeight.value
        val label = (h * 0.075f).coerceIn(14f, 40f).sp
        val digits = (h * 0.6f).coerceAtMost(maxWidth.value * 0.8f).sp
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                name.uppercase(),
                style = CourtType.eyebrow.copy(fontSize = label, lineHeight = label, fontWeight = FontWeight.ExtraBold),
                color = if (serving || won) Palette.OnAccent else Palette.Chalk,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.Start)
                    .clip(SlantShape((label.value * 0.7f).dp))
                    .background(
                        when {
                            won -> Brush.horizontalGradient(listOf(Palette.In, Palette.In))
                            serving -> CyanStrip
                            else -> Brush.horizontalGradient(listOf(Palette.Raised, Palette.Raised))
                        },
                    )
                    .padding(start = 14.dp, end = (label.value * 1.4f).dp, top = 6.dp, bottom = 6.dp),
            )
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                RollingNumber(points, CourtType.score, if (won) Palette.In else Palette.Chalk, fontSize = digits)
            }
            Row(
                Modifier.padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StatusPill("GAMES $games", Palette.Muted, fontSize = label * 0.8f)
                if (serving) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size((label.value * 0.5f).dp).background(Palette.TooClose, CircleShape))
                        Text(
                            "SERVING · ${if (serveFromRight) "RIGHT" else "LEFT"}",
                            style = CourtType.eyebrow.copy(fontSize = label * 0.8f),
                            color = Palette.TooClose, maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** The rules name sides A and B; show the names the players typed. */
private fun named(note: String) = note.replace(" A", " " + Scoreboard.nameA).replace(" B", " " + Scoreboard.nameB)
