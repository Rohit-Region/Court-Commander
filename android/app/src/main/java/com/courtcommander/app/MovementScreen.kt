package com.courtcommander.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.courtcommander.court.Movement
import com.courtcommander.court.PlayerMoves
import com.courtcommander.court.Sport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Player movement from the sessions the phone watched: a list of sessions, then one session with
 * each player's metres, where on their half they spent their time, a heatmap on the court, and the
 * metres each rally asked of them.
 */
@Composable
fun MovementScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var sessions by remember { mutableStateOf<List<File>?>(null) }
    var open by remember { mutableStateOf<File?>(null) }
    var armed by remember { mutableStateOf<File?>(null) }
    LaunchedEffect(Unit) { sessions = withContext(Dispatchers.IO) { MovementLog.sessions(context) } }
    open?.let { f -> return MovementSession(f, onBack = { open = null }) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("PLAYER MOVEMENT", style = CourtType.eyebrow, color = Palette.Accent)
        SupportingText("Every session the phone watched with a saved court. Tap one for each player's distance, court coverage and heatmap.")
        val list = sessions
        when {
            list == null -> SupportingText("Reading sessions…")
            list.isEmpty() -> SupportingText("No movement saved yet. It is recorded while the phone watches a match with the court saved and the players in view.")
            else -> list.forEach { f ->
                val start = MovementLog.startOf(f)
                Row(
                    Modifier.fillMaxWidth().clip(RowShape).panel(raised = true, shape = RowShape).clickable { open = f }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text((start?.let { SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(it) } ?: f.name) + if (MovementLog.analysed(f)) " · from video" else "", style = CourtType.number, color = Palette.Chalk, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    SecondaryButton(
                        if (armed == f) "Tap again" else "Delete",
                        onClick = {
                            if (armed == f) { MovementLog.delete(f); sessions = sessions?.minus(f); armed = null } else armed = f
                        },
                        armed = armed == f,
                        icon = CourtIcons.Delete,
                    )
                }
            }
        }
        SecondaryButton("Back", onClick = onBack)
    }
}

@Composable
private fun MovementSession(file: File, onBack: () -> Unit) {
    var moves by remember(file) { mutableStateOf<List<PlayerMoves>?>(null) }
    var span by remember(file) { mutableStateOf(0.0) }
    LaunchedEffect(file) {
        withContext(Dispatchers.IO) {
            val samples = MovementLog.read(file)
            span = samples.maxOfOrNull { it.t } ?: 0.0
            moves = Movement.of(samples)
        }
    }
    var chosen by remember(file) { mutableStateOf<String?>(null) }
    val list = moves
    val portrait = isPortrait()
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("PLAYER MOVEMENT · ${clock(span.toInt())}", style = CourtType.eyebrow, color = Palette.Accent)
        if (list == null) return SupportingText("Working out the movement…")
        if (list.isEmpty()) return SupportingText("Nobody was placed on the court in this session.")
        val pick = list.firstOrNull { it.label == chosen } ?: list.first()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            list.forEach { m -> ChoiceChip(m.label, selected = m.label == pick.label, onClick = { chosen = m.label }) }
        }
        val heat = @Composable { mod: Modifier -> Heatmap(pick, mod) }
        val facts = @Composable { mod: Modifier ->
            Column(mod.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                list.forEach { m -> PlayerCard(m, m.label == pick.label) }
                RallyMetres(list)
            }
        }
        if (portrait) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                heat(Modifier.height(280.dp).align(Alignment.CenterHorizontally))
                facts(Modifier.weight(1f).fillMaxWidth())
            }
        } else {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                heat(Modifier.fillMaxHeight())
                facts(Modifier.weight(1f).fillMaxHeight())
            }
        }
        SecondaryButton("Back", onClick = onBack)
    }
}

/** One player's distance and where on their half they played. */
@Composable
private fun PlayerCard(m: PlayerMoves, selected: Boolean) {
    val colour = if (m.teamA) MAP_TEAM_A else MAP_TEAM_B
    Column(
        Modifier.fillMaxWidth().clip(RowShape).panel(raised = selected, shape = RowShape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(m.label, style = CourtType.number, color = colour, fontSize = 18.sp)
        Text(
            listOfNotNull(
                "%.0f m in rallies".format(m.rallyMetres),
                m.metresPerRally?.let { "%.1f m a rally".format(it) },
                "%.0f m in all".format(m.totalMetres),
            ).joinToString(" · "),
            style = CourtType.number, color = Palette.Chalk, fontSize = 15.sp,
        )
        val z = m.zones
        Text(
            "Front %d%% · middle %d%% · back %d%%".format((z.front * 100).toInt(), (z.middle * 100).toInt(), (z.back * 100).toInt()),
            style = MaterialTheme.typography.bodyMedium, color = Palette.Muted,
        )
        ZoneBar(z.front, z.middle, z.back, colour)
    }
}

@Composable
private fun ZoneBar(front: Double, middle: Double, back: Double, colour: androidx.compose.ui.graphics.Color) {
    Canvas(Modifier.fillMaxWidth().height(8.dp).clip(RowShape)) {
        var x = 0f
        listOf(front to 1f, middle to 0.55f, back to 0.25f).forEach { (share, alpha) ->
            val w = (share * size.width).toFloat()
            drawRect(colour.copy(alpha = alpha), androidx.compose.ui.geometry.Offset(x, 0f), Size(w, size.height))
            x += w
        }
    }
}

/** Where [m] spent the session, on the court from above: the brighter a square, the more time there. */
@Composable
private fun Heatmap(m: PlayerMoves, modifier: Modifier) {
    val colour = if (m.teamA) MAP_TEAM_A else MAP_TEAM_B
    val sport = Sport.BADMINTON
    val margin = Movement.MARGIN_M
    val most = remember(m) { m.heat.maxOf { row -> row.maxOrNull() ?: 0 }.coerceAtLeast(1) }
    Box(modifier.aspectRatio(((sport.width + 2 * margin) / (sport.length + 2 * margin)).toFloat()).clip(RowShape)) {
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = "Heatmap of where ${m.label} played" }) {
            drawRect(Palette.Ground)
            val at = topDownCourt(margin)
            val cell = Movement.CELL_M
            m.heat.forEachIndexed { r, row ->
                row.forEachIndexed { c, n ->
                    if (n == 0) return@forEachIndexed
                    val x = c * cell - margin
                    val y = (r + 1) * cell - margin
                    val tl = at(x, y)
                    val br = at(x + cell, y - cell)
                    // A square root, so a spot visited a little still shows beside the one stood in all session.
                    drawRect(colour.copy(alpha = (0.15f + 0.8f * kotlin.math.sqrt(n.toFloat() / most))), tl, Size(br.x - tl.x, br.y - tl.y))
                }
            }
        }
    }
}

/** Metres each player moved in each rally, the latest first. */
@Composable
private fun RallyMetres(list: List<PlayerMoves>) {
    val rallies = list.flatMap { it.perRally.keys }.distinct().sortedDescending()
    if (rallies.isEmpty()) return
    SectionHeader("Metres a rally")
    rallies.forEach { r ->
        Text(
            "R$r  " + list.filter { r in it.perRally }.joinToString(" · ") { "${it.label} %.0f m".format(it.perRally.getValue(r)) },
            style = CourtType.number, color = Palette.Chalk, fontSize = 15.sp,
        )
    }
}
