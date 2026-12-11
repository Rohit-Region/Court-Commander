package com.courtcommander.app

import com.courtcommander.court.SpeedConfidence
import com.courtcommander.court.formatSpeed

/**
 * How every screen writes a speed. Set once at start-up to follow the units the
 * player chose in Settings, so the call card, history, scoreboard and the
 * second-phone page all agree without each needing a Context.
 */
object SpeedFormat {
    @Volatile var format: (Double, SpeedConfidence) -> String = { kmh, c -> formatSpeed(kmh, c) }
}
