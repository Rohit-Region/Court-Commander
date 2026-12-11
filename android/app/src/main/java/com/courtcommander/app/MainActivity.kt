package com.courtcommander.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        DeviceGuard.start(this)
    }

    override fun onStop() {
        DeviceGuard.stop()
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) {
            ScoreService.stop(this)
            Announcer.shutdown()
            Stings.release()
        }
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Lets Compose see the system bar sizes, so safeDrawingPadding below has something to pad.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A session can run for an hour on a tripod; the screen must not sleep mid-rally.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        SessionLog.init(applicationContext)
        ScoreService.start(this)
        HallLearning.init(this)
        SideFusion.init(this)
        val app = applicationContext
        SpeedFormat.format = { kmh, c -> Units.speedText(kmh, app, c) }
        // Apply the storage limits from Settings once per launch, off the main thread: it reads and deletes files.
        kotlin.concurrent.thread(isDaemon = true) { runCatching { StoragePolicy.apply(app) } }
        Announcer.init(this)
        AdbAnalyse.handle(app, intent)
        setContent {
            CourtCommanderTheme {
                // Android 15 draws apps under the status and navigation bars; keep the tabs and
                // buttons clear of them so taps near the top edge reach the app.
                Surface(Modifier.fillMaxSize(), color = Palette.Ground) { Box(Modifier.safeDrawingPadding()) { App() } }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        AdbAnalyse.handle(applicationContext, intent)
    }
}

@Composable
private fun App() {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }

    if (!granted) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Panel(Modifier.widthIn(max = 460.dp), contentPadding = PaddingValues(24.dp), spacing = 14.dp) {
                Text("Court Commander", style = MaterialTheme.typography.headlineMedium, color = Palette.Accent)
                Text("Court Commander needs the camera to film the court.", style = MaterialTheme.typography.bodyLarge)
                PrimaryButton("Allow camera", onClick = { ask.launch(Manifest.permission.CAMERA) }, icon = CourtIcons.Record)
            }
        }
        return
    }

    // Asked once the camera is allowed. Without it Android 17 silently drops traffic from other
    // phones, so the scoreboard and the laptop link stop working with no error anywhere.
    val askLocal = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (LocalNetwork.needsAsking(context)) askLocal.launch(LocalNetwork.PERMISSION)
    }

    // A phone that has never been checked opens on the phone check, which then runs by itself:
    // everything else depends on knowing what this phone's camera really delivers.
    val firstRun = remember { PhoneProfile.load(context) == null }
    var tab by rememberSaveable { mutableIntStateOf(if (firstRun) 5 else 0) }
    // The tabs visited, newest last, so the phone's back goes to the screen before, not out of the app.
    val visited = remember { androidx.compose.runtime.mutableStateListOf<Int>() }
    fun select(t: Int) {
        if (t == tab) return
        visited.remove(t)
        visited.add(tab)
        while (visited.size > MAX_BACK_STEPS) visited.removeAt(0)
        tab = t
    }
    var leaveAskedAt by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    androidx.activity.compose.BackHandler {
        when {
            visited.isNotEmpty() -> tab = visited.removeAt(visited.lastIndex)
            tab != 0 -> tab = 0
            else -> {
                // Leaving from Play takes a second back: one slip of the thumb must not end a match.
                val now = android.os.SystemClock.uptimeMillis()
                if (now - leaveAskedAt < LEAVE_WINDOW_MS) (context as? android.app.Activity)?.finish()
                else {
                    leaveAskedAt = now
                    android.widget.Toast.makeText(context, "Press back again to leave", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val portrait = isPortrait()
    // Big camera on Play in landscape: the picture is limited by the screen's height, and the
    // status bar, tabs and heat line took a fifth of it (9 Dec: the video used half the width). The
    // bars go, a swipe from the edge brings the system ones back, ALL OPTIONS brings the tabs back.
    val full = tab == 0 && !portrait && Chrome.bigCamera
    val window = (context as? android.app.Activity)?.window
    LaunchedEffect(full, window) {
        val w = window ?: return@LaunchedEffect
        val bars = androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
        if (full) {
            bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else {
            bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }
    // The bars are always called and decide for themselves whether to draw, so the screen in
    // between keeps its place in the composition and is not rebuilt when the phone turns.
    Column(Modifier.fillMaxSize()) {
        // On the big camera the Play screen shows the heat line itself, beside the picture.
        DeviceGuardBanner(hidden = full)
        TopBar(portrait, tab, onSelect = ::select, onBack = { tab = if (visited.isNotEmpty()) visited.removeAt(visited.lastIndex) else 0 }, hidden = full)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                0 -> PlayScreen()
                1 -> ScoreScreen(onOpenDisplay = { select(2) })
                2 -> DisplayModeScreen()
                3 -> HistoryScreen(onOpenAnalyse = { select(4) })
                4 -> AnalyseScreen()
                5 -> CameraCheckScreen(onShare = { text -> share(context, text) }, autoStart = firstRun)
                else -> SettingsScreen(onPhoneCheck = { select(5) })
            }
        }
        BottomBar(portrait, tab, onSelect = ::select)
    }
}

/** What the app's frame should leave out: set by the Play screen while its big camera is showing. */
object Chrome {
    var bigCamera by mutableStateOf(false)
}

private const val MAX_BACK_STEPS = 10
private const val LEAVE_WINDOW_MS = 2_000L

/** [screen] is the index the when() above shows. */
private class TabItem(val label: String, val icon: ImageVector, val screen: Int, val short: String = label)

// Only what a match night needs is a tab; Display opens from Score, the tools and Settings from the gear.
private val TABS = listOf(
    TabItem("Play", CourtIcons.Play, 0),
    TabItem("Score", CourtIcons.Score, 1),
    TabItem("History", CourtIcons.History, 3),
    TabItem("Analyse", CourtIcons.Analyse, 4),
)
private const val SETTINGS = 7
private val SCREEN_NAMES = mapOf(2 to "Display", 5 to "Phone check", SETTINGS to "Settings")

/**
 * Landscape: the tab row. Portrait: a slim name and battery line, since the tabs
 * move to the bottom where a thumb reaches them.
 */
@Composable
private fun TopBar(portrait: Boolean, selected: Int, onSelect: (Int) -> Unit, onBack: () -> Unit, hidden: Boolean = false) {
    if (hidden) return
    if (!portrait) return TabBar(selected, onSelect, onBack)
    Column(Modifier.fillMaxWidth().background(Palette.Panel)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val name = SCREEN_NAMES[selected]
            if (name != null) {
                IconButton(onClick = onBack) { Icon(CourtIcons.ChevronLeft, contentDescription = "Back", tint = Palette.Accent) }
                Text(name, style = MaterialTheme.typography.titleLarge, color = Palette.Chalk, modifier = Modifier.weight(1f))
            } else {
                Text("Court Commander", style = MaterialTheme.typography.headlineSmall, color = Palette.Accent, modifier = Modifier.weight(1f).padding(start = 12.dp))
            }
            DeviceStatus()
            SettingsButton(selected, onSelect)
        }
        HorizontalDivider(color = Palette.Hairline)
    }
}

@Composable
private fun SettingsButton(selected: Int, onSelect: (Int) -> Unit) {
    IconButton(onClick = { onSelect(SETTINGS) }) {
        Icon(CourtIcons.Settings, contentDescription = "Settings", tint = if (selected == SETTINGS) Palette.Accent else Palette.Muted)
    }
}

/** Portrait only: the tabs as icons over short labels, each a full-height touch target. */
@Composable
private fun BottomBar(portrait: Boolean, selected: Int, onSelect: (Int) -> Unit) {
    if (!portrait) return
    Column(Modifier.fillMaxWidth().background(Palette.Panel)) {
        HorizontalDivider(color = Palette.Hairline)
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp, vertical = 4.dp).selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TABS.forEach { item ->
                val i = item.screen
                val on = selected == i
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(4.dp))
                        .selectable(selected = on, role = Role.Tab, onClick = { onSelect(i) }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier
                            .size(width = 44.dp, height = 28.dp)
                            .background(if (on) Palette.Accent.copy(alpha = 0.16f) else Color.Transparent, RoundedCornerShape(4.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(item.icon, contentDescription = null, tint = if (on) Palette.Accent else Palette.Muted, modifier = Modifier.size(20.dp))
                    }
                    Text(
                        item.short,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (on) Palette.Chalk else Palette.Muted,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** One compact row: landscape height is the scarcest thing on this screen. */
@Composable
private fun TabBar(selected: Int, onSelect: (Int) -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Palette.Panel)) {
        Row(
            Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp, vertical = 2.dp).selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            SCREEN_NAMES[selected]?.let { name ->
                IconButton(onClick = onBack) { Icon(CourtIcons.ChevronLeft, contentDescription = "Back", tint = Palette.Accent) }
                Text(name, style = MaterialTheme.typography.labelLarge, color = Palette.Chalk, maxLines = 1, modifier = Modifier.padding(end = 8.dp))
            }
            TABS.forEach { item ->
                val i = item.screen
                val on = selected == i
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (on) Palette.Raised else Color.Transparent)
                        .selectable(selected = on, role = Role.Tab, onClick = { onSelect(i) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Icon(item.icon, contentDescription = null, tint = if (on) Palette.Accent else Palette.Muted, modifier = Modifier.size(19.dp))
                        Text(
                            // Eight full names do not fit across even a landscape phone.
                            item.short,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (on) Palette.Chalk else Palette.Muted,
                            maxLines = 1,
                        )
                    }
                    if (on) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .width(28.dp)
                                .height(3.dp)
                                .background(Palette.Accent, RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)),
                        )
                    }
                }
            }
            DeviceStatus(Modifier.padding(start = 8.dp))
            SettingsButton(selected, onSelect)
        }
        HorizontalDivider(color = Palette.Hairline)
    }
}

private fun share(context: android.content.Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(send, "Share camera report"))
}

@Composable
internal fun ButtonRow(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { content() }
}
