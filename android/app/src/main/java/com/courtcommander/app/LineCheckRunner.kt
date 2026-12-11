package com.courtcommander.app

import android.content.Context
import com.courtcommander.capture.FrameDecoder
import com.courtcommander.court.CameraPose
import com.courtcommander.court.GrayFrame
import com.courtcommander.court.LineCheck
import com.courtcommander.court.Lighting
import com.courtcommander.court.Mode
import com.courtcommander.court.Pixel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Runs the line check on a one-second clip of a shuttle placed on a line. */
object LineCheckRunner {
    /** Blocking; run it off the main thread. Returns null when no shuttle was found near a line. */
    fun run(context: Context, video: File, courtJson: String): RallyCall? {
        val empty = CourtSnapshot.loadBackground(context)
            ?: error("Save the court first: the line check compares with the empty court")
        val court = JSONObject(courtJson)
        val size = court.getJSONArray("size")
        val width = size.getInt(0)
        val height = size.getInt(1)
        val cam = CameraPose.fromCorners(
            pixels(court.getJSONArray("corners")), width, height,
            if (court.has("net_post_tops")) null else court.optDouble("focal_px").takeIf { !it.isNaN() },
            court.optJSONArray("net_post_tops")?.let(::pixels),
            lensBend(court),
        )
        val singles = court.optString("mode") == "singles"

        // The shuttle sits still, so the per-pixel median of a few frames is a clean, noise-free picture of it.
        val total = FrameDecoder.frameCount(video) ?: FrameDecoder.decode(video, { false }) { _, _, _, _ -> }
        val picks = Lighting.backgroundSampleIndices(total, 9).toSet()
        val frames = ArrayList<GrayFrame>(picks.size)
        FrameDecoder.decode(video, { it in picks }) { _, w, h, luma -> frames += GrayFrame.fromVideoLuma(w, h, luma) }
        val now = Lighting.background(frames)

        val result = LineCheck.find(empty, now, cam, if (singles) Mode.SINGLES else Mode.DOUBLES) ?: return null
        return RallyCall(
            rally = 0,
            verdict = result.call.verdict.label,
            marginCm = result.call.marginM * 100,
            sigmaCm = result.call.sigmaM * 100,
            speedKmh = null,
            secondsToCall = 0.0,
            landingX = result.floorX,
            landingY = result.floorY,
            singles = singles,
        )
    }

    private fun pixels(a: JSONArray) = (0 until a.length()).map { a.getJSONArray(it).let { p -> Pixel(p.getDouble(0), p.getDouble(1)) } }
}
