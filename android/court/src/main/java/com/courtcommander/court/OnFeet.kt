package com.courtcommander.court

import kotlin.math.hypot

/**
 * Whether a yellow spot is on a player's leg rather than in the air. Nylon shoes and knee sleeves
 * are often the shuttle's yellow, and a foot sliding across the court moves like a slow shuttle.
 * A shuttle on the racket can be low too, at a lift or a net shot, but then it is the hand, not the
 * foot, that is nearest it.
 */
object OnFeet {
    // Knees, ankles, heels and toes.
    private val LEG_POINTS = 25..32
    private val WRISTS = listOf(Body.LEFT_WRIST, Body.RIGHT_WRIST)

    // Within this of a leg point, in body heights (shoulder to floor, so about 25 cm): a shoe is that big.
    const val MAX_GAP = 0.2

    fun near(players: List<NamedPlayer>, p: Pixel): Boolean = players.any { pl ->
        val size = RacketHands.bodySize(pl.body) ?: return@any false
        val leg = LEG_POINTS.mapNotNull { pl.body.points[it] }.minOfOrNull { hypot(it.u - p.u, it.v - p.v) } ?: return@any false
        val hand = WRISTS.mapNotNull { pl.body.points[it] }.minOfOrNull { hypot(it.u - p.u, it.v - p.v) } ?: Double.MAX_VALUE
        leg <= MAX_GAP * size && leg < hand
    }
}
