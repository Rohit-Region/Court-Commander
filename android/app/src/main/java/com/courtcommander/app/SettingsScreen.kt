package com.courtcommander.app

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.courtcommander.court.SpeedConfidence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Every preference in one place. Each setting is stored under the same
 * preferences file and key the screen that uses it reads, so a change here is
 * picked up the next time that screen opens.
 */
@Composable
fun SettingsScreen(onPhoneCheck: () -> Unit = {}) {
    val context = LocalContext.current
    // Landscape has width to spare and little height: two columns of panels keep lines short and
    // most settings in view. Portrait has the opposite, so one column.
    val left = @Composable {
        Section { VoiceSection(context) }
        Section { UnitsSection(context) }
        Section { ShuttleSection(context) }
        Section { CallsSection(context) }
    }
    val right = @Composable {
        Section { TwoPhoneSection(context) }
        Section { ConnectionsSection(context) }
        Section { StorageSection(context) }
        Section {
            Heading("Language")
            Text("English (more languages later)", style = MaterialTheme.typography.bodyMedium)
        }
        Section {
            Heading("Tools")
            SecondaryButton("Phone check", onClick = onPhoneCheck, icon = CourtIcons.PhoneCheck)
            SupportingText("Measures what this phone's camera really delivers: frame rates, shutter and slow motion. Run it again after a system update.")
        }
        Section { AboutSection(context) }
    }
    if (isPortrait()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            left()
            right()
        }
    } else {
        Row(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { left() }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { right() }
        }
    }
}

@Composable
private fun Section(content: @Composable ColumnScope.() -> Unit) = Panel(Modifier.fillMaxWidth(), spacing = 10.dp, content = content)

@Composable
private fun Heading(text: String) = SectionHeader(text)

@Composable
private fun Hint(text: String) = SupportingText(text)

@Composable
private fun <T> Choices(options: List<T>, selected: T?, label: (T) -> String, onPick: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            ChoiceChip(label(option), selected = option == selected, onClick = { onPick(option) })
        }
    }
}

@Composable
private fun VoiceSection(context: Context) {
    var mode by remember { mutableStateOf(Announcer.mode(context)) }
    Heading("Voice")
    Choices(VoiceMode.entries, mode, { it.label }) { mode = it; Announcer.setMode(context, it) }
    Hint(
        when (mode) {
            VoiceMode.OFF -> "Calls are shown, never spoken."
            VoiceMode.LINE_JUDGE -> "Speaks up for OUT, close calls and no-calls."
            VoiceMode.TRAINING -> "Says every call and the shuttle speed."
            VoiceMode.CHALLENGE -> "Silent; a Challenge button on Play shows, replays and speaks the last call."
        },
    )
    var sounds by remember { mutableStateOf(Stings.enabled(context)) }
    Heading("Sounds")
    Choices(listOf(true, false), sounds, { if (it) "On" else "Off" }) { sounds = it; Stings.setEnabled(context, it) }
    Hint("A short TV-style sting with each call, the replay's swoosh and the review stamp. Silent voice also silences these.")
}

@Composable
private fun UnitsSection(context: Context) {
    var unit by remember { mutableStateOf(Units.speedUnit(context)) }
    Heading("Speed units")
    Choices(SpeedUnit.entries, unit, { it.label }) { unit = it; Units.setSpeedUnit(context, it) }
    Hint("A 300 km/h smash shows as ${Units.speedText(300.0, context, SpeedConfidence.EXACT)}.")
}

@Composable
private fun ShuttleSection(context: Context) {
    var shuttle by remember { mutableStateOf(ShuttleType.load(context)) }
    var measuredVt by remember { mutableStateOf(ShuttleType.measured(context)) }
    Heading("Shuttle")
    // A measured fall speed overrides the type, so no type chip is lit while one is in use.
    Choices(ShuttleType.entries, shuttle.takeIf { measuredVt == null }, { it.label }) {
        shuttle = it
        it.save(context)
        measuredVt = null
        ShuttleType.saveMeasured(context, null)
    }
    var colour by remember { mutableStateOf(ShuttleColour.load(context)) }
    Hint("Shuttle colour")
    Choices(ShuttleColour.entries, colour, { it.label }) { colour = it; it.save(context) }
    Hint(
        if (colour == ShuttleColour.YELLOW) "Yellow shuttles are found by their colour, which works with players on court."
        else "White shuttles are found by brightness; players, lines and glare can be mistaken for them.",
    )
    val vt = measuredVt
    if (vt != null) {
        Hint("Fall speed measured by drop check: ${"%.2f".format(vt)} m/s")
        SecondaryButton("Forget measured speed", onClick = { measuredVt = null; ShuttleType.saveMeasured(context, null) })
    } else {
        Hint("Typical fall speed for ${shuttle.label}: ${"%.1f".format(shuttle.terminalVelocity)} m/s. A drop check measures the tube in use, which also makes predicted landings surer.")
    }
}

@Composable
private fun CallsSection(context: Context) {
    val prefs = remember { context.getSharedPreferences("court", Context.MODE_PRIVATE) }
    var phoneCalls by remember { mutableStateOf(prefs.getBoolean("phone_calls", true)) }
    Heading("Calls")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Call each rally on this phone", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(
            checked = phoneCalls,
            onCheckedChange = { phoneCalls = it; prefs.edit().putBoolean("phone_calls", it).apply() },
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnAccent),
        )
    }
    Hint(if (phoneCalls) "Each rally is called here within seconds." else "Rallies are saved for the laptop to call.")
    var long by remember { mutableStateOf(LongSession.on(context)) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Long session mode", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(
            checked = long,
            onCheckedChange = { long = it; LongSession.set(context, it) },
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnAccent),
        )
    }
    Hint(
        if (long) "Films at 120 fps and fully checks only the parts where a rally ended. The phone stays cooler for an hour or more; speeds and calls are a little less exact. Takes effect next time Play opens."
        else "Films at 240 fps and checks every part with play in it: the surest calls and speeds, and the most heat.",
    )
}

@Composable
private fun TwoPhoneSection(context: Context) {
    var role by remember { mutableStateOf(TwoPhone.role(context)) }
    Heading("Two phones")
    Choices(TwoPhoneRole.entries, role, { it.label }) { role = it; TwoPhone.setRole(context, it) }
    when (role) {
        TwoPhoneRole.OFF -> Hint("This phone films and tracks on its own, as always.")
        TwoPhoneRole.MAIN -> Hint("This phone films from behind the baseline, as always; a side camera joining it adds what it sees from the side. Linking the two is coming next.")
        TwoPhoneRole.SIDE -> {
            var placement by remember { mutableStateOf(TwoPhone.placement(context)) }
            var right by remember { mutableStateOf(TwoPhone.onMainsRight(context)) }
            Text("Where it stands", style = MaterialTheme.typography.bodyLarge)
            Choices(com.courtcommander.court.SidePlacement.entries, placement, { it.label }) { placement = it; TwoPhone.setPlacement(context, it) }
            Hint(
                when (placement) {
                    com.courtcommander.court.SidePlacement.SIDE_WIDE -> "4 to 5 m out from the sideline, level with the net, 2 to 3 m high. Wide lens at 30 fps: the whole court in view, the best angle for speed."
                    com.courtcommander.court.SidePlacement.FAR_CORNER -> "Raised behind the corner at the far end. Main lens at 120 fps: sharp, with room behind most courts; less help with distance than beside the net."
                    com.courtcommander.court.SidePlacement.SIDE_FAR_HALF -> "4 to 5 m out from the sideline, level with the net, aimed at the far half. Main lens at 120 fps: sharp where the main phone sees least."
                },
            )
            Text("Looking from the main phone down the court, this phone is on its", style = MaterialTheme.typography.bodyLarge)
            Choices(listOf(false, true), right, { if (it) "Right" else "Left" }) { right = it; TwoPhone.setOnMainsRight(context, it) }
            Hint("Takes effect next time Play opens. Then set the court on Play: place the four circles on the corners in any order.")
            var address by remember { mutableStateOf(TwoPhone.mainAddress(context).orEmpty()) }
            OutlinedTextField(
                address,
                onValueChange = { address = it; TwoPhone.setMainAddress(context, it) },
                label = { Text("Main phone address (blank: found on its hotspot)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ConnectionsSection(context: Context) {
    Heading("Connections")
    AddressField(context, "laptop", "Laptop address, e.g. 192.168.43.20:8765")
    AddressField(context, "display", "Display phone address, e.g. 192.168.43.1:8080")
}

@Composable
private fun AddressField(context: Context, prefsName: String, label: String) {
    val prefs = remember { context.getSharedPreferences(prefsName, Context.MODE_PRIVATE) }
    var address by remember { mutableStateOf(prefs.getString("address", "") ?: "") }
    OutlinedTextField(
        address,
        { address = it; prefs.edit().putString("address", it.trim()).apply() },
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

private class Usage(val bytes: Long, val clips: Int, val called: Int)

private fun usage(context: Context): Usage {
    val rallies = StoragePolicy.clipsDir(context)?.let(RallyStore::list).orEmpty()
    return Usage(StoragePolicy.usageBytes(context), rallies.size, rallies.count(StoragePolicy::isCalled))
}

@Composable
private fun StorageSection(context: Context) {
    var keepDays by remember { mutableStateOf(StoragePolicy.keepDays(context)) }
    var maxGb by remember { mutableStateOf(StoragePolicy.maxGb(context)) }
    var used by remember { mutableStateOf<Usage?>(null) }
    var removed by remember { mutableStateOf<Int?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(refresh) { used = withContext(Dispatchers.IO) { usage(context) } }

    var matchVideo by remember { mutableStateOf(MatchFootage.mode(context)) }
    Heading("Full match video")
    Choices(MatchVideo.entries, matchVideo, { it.label }) { matchVideo = it; MatchFootage.setMode(context, it) }
    Hint(
        when (matchVideo) {
            MatchVideo.OFF -> "Only rally clips are kept."
            MatchVideo.SMALL -> "The whole match at normal speed, about 0.5 to 1 GB for 20 minutes. Rally clips keep full slow motion."
            MatchVideo.FULL -> "The whole match as filmed, slow motion anywhere: about 15 GB for 20 minutes, never more than 20 GB."
        } + " Automatic mode only; New match deletes the last one. Watch it from History.",
    )
    Heading("Storage")
    Hint("Keep called clips for")
    Choices(StoragePolicy.KEEP_DAYS_CHOICES, keepDays, { it?.let { d -> "$d days" } ?: "Forever" }) {
        keepDays = it
        StoragePolicy.setKeepDays(context, it)
    }
    Hint("Use at most")
    Choices(StoragePolicy.MAX_GB_CHOICES, maxGb, { it?.let { gb -> "$gb GB" } ?: "No limit" }) {
        maxGb = it
        StoragePolicy.setMaxGb(context, it)
    }
    Text(
        used?.let { "Clips use %.1f GB: %d rallies, %d called.".format(it.bytes / 1e9, it.clips, it.called) } ?: "Measuring...",
        style = MaterialTheme.typography.bodyMedium.merge(CourtType.number),
    )
    Hint("Only called clips are removed, oldest first. Clips still waiting for a call are always kept.")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SecondaryButton("Clean up now", enabled = !busy && (keepDays != null || maxGb != null), icon = CourtIcons.Delete, onClick = {
            busy = true
            scope.launch {
                removed = withContext(Dispatchers.IO) { StoragePolicy.apply(context) }
                busy = false
                refresh++
            }
        })
        removed?.let { Hint(if (it == 0) "Nothing to remove." else "Removed $it clips.") }
    }
}

@Composable
private fun AboutSection(context: Context) {
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "unknown"
    }
    Heading("About")
    Text("Court Commander $version", style = MaterialTheme.typography.bodyMedium)
    Hint("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
}
