"""Writes GoldenFlights.kt from the JSON made by golden_flights.py; see that file for usage."""
import json, sys
g = json.load(open(sys.argv[1]))
def d(x): return repr(float(x))
def arr(xs): return "doubleArrayOf(" + ", ".join(d(x) for x in xs) + ")"
def wrap(s, ind="            "):
    # Keep lines readable: break long arrays every 6 values.
    head, body = s.split("(", 1)
    items = body[:-1].split(", ")
    lines = [", ".join(items[i:i + 6]) for i in range(0, len(items), 6)]
    return head + "(\n" + "".join(ind + "    " + l + ",\n" for l in lines) + ind + ")"
out = ["package com.courtcommander.court", "",
       "// Generated from courtcmd (Python): detection, refined calibration and fit_flight on the",
       "// rendered shots in samples/, plus courtcmd/physics.py runs. Regenerate rather than edit.", "",
       "internal class GoldenFlight(",
       "    val name: String,", "    val fps: Double,", "    val frames: IntArray,", "    val u: DoubleArray,", "    val v: DoubleArray,",
       "    val width: Int,", "    val height: Int,", "    val focalPx: Double,", "    val corners: DoubleArray,",
       "    val cameraPosition: DoubleArray,", "    val vt: Double,", "    val exposureS: Double,",
       "    val landing: DoubleArray,", "    val cov: DoubleArray,", "    val sigmaAcrossLine: Double,", "    val firstSpeedKmh: Double,",
       "    val landingSpeed: Double,", "    val rmsPx: Double,", "    val verdict: Verdict,", "    val trusted: Boolean,", "    val pythonSeconds: Double,", ")", "",
       "internal class GoldenPhysics(",
       "    val p0: Vec3,", "    val v0: Vec3,", "    val vt: Double,", "    val times: DoubleArray,",
       "    val positions: DoubleArray,", "    val velocities: DoubleArray,", "    val positionsSubsteps2: DoubleArray,",
       "    val contactTime: Double,", "    val contactPosition: Vec3,", "    val contactVelocity: Vec3,", ")", "",
       "internal object Golden {"]
names = []
for i, c in enumerate(g["cases"]):
    fn = f"flight{i}"
    names.append(fn + "()")
    corners = [a for p in c["corners"] for a in p]
    out += [f"    private fun {fn}() = GoldenFlight(",
            f'        name = "{c["name"]}",', f'        fps = {d(c["fps"])},',
            "        frames = " + wrap("intArrayOf(" + ", ".join(str(x) for x in c["frames"]) + ")", "        ") + ",",
            "        u = " + wrap(arr(c["u"]), "        ") + ",",
            "        v = " + wrap(arr(c["v"]), "        ") + ",",
            f'        width = {c["width"]},', f'        height = {c["height"]},', f'        focalPx = {d(c["focal"])},',
            f"        corners = {arr(corners)},", f'        cameraPosition = {arr(c["position"])},',
            f'        vt = {d(c["vt"])},', f'        exposureS = {d(c["exposure"])},',
            f'        landing = {arr(c["landing"])},', f'        cov = {arr(c["cov"])},',
            f'        sigmaAcrossLine = {d(c["sigma_line"])},', f'        firstSpeedKmh = {d(c["first_kmh"])},',
            f'        landingSpeed = {d(c["landing_speed"])},', f'        rmsPx = {d(c["rms"])},',
            f'        verdict = Verdict.{c["verdict"]},', f'        trusted = {str(c["trusted"]).lower()},',
            f'        pythonSeconds = {d(c["seconds"])},', "    )", ""]
out.append("    val flights: List<GoldenFlight> by lazy { listOf(" + ", ".join(names) + ") }")
out.append("")
out.append("    val physics: List<GoldenPhysics> = listOf(")
v3 = lambda p: f"Vec3({d(p[0])}, {d(p[1])}, {d(p[2])})"
for p in g["physics"]:
    flat = lambda m: [a for r in m for a in r]
    out += ["        GoldenPhysics(",
            f'            p0 = {v3(p["p0"])},', f'            v0 = {v3(p["v0"])},', f'            vt = {d(p["vt"])},',
            f'            times = {arr(p["times"])},',
            "            positions = " + wrap(arr(flat(p["p"]))) + ",",
            "            velocities = " + wrap(arr(flat(p["v"]))) + ",",
            "            positionsSubsteps2 = " + wrap(arr(flat(p["p2"]))) + ",",
            f'            contactTime = {d(p["t"])},', f'            contactPosition = {v3(p["pc"])},',
            f'            contactVelocity = {v3(p["vc"])},', "        ),"]
out += ["    )", "}", ""]
open(sys.argv[2], "w").write("\n".join(out))
