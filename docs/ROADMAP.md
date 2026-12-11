# Planned work

Work agreed but not started, most useful first. The README's known limitations
list what the current build cannot do; this lists what is meant to fix them.

## Session safeguards (built after 11 Nov)

On 11 Nov the court was never saved (the Razr still held 10 Nov's corners, two
below the picture), so Automatic deleted every piece; the phone stood low
beside the court with people walking past; and a polished floor gave thirty
yellow spots a picture. Now: Start watching refuses without a fitting saved
court; pieces recorded without one are kept, never deleted; both screens show
NO COURT SAVED while that is so; still yellow spots are dropped (`StillSpots`)
and a flight must last 0.1 s (42 of 43 labelled flights did); player names
follow each person (`PlayerNamer`). Still to check on court: today's other
four clips, and whether the shuttle shows through that floor's shine.

## Analyse: normal-speed phone videos

A 30 fps hand-held phone video analysed as 240 fps found 1 of 5 visible
shuttle flights: the flight score, fitted on 240 fps tripod clips, scores a
30 fps blurred streak near zero. Now: videos filmed at 60 fps or less are
judged by plain rules (`ShuttleChains.streaks`: in view 0.2 s, smooth curve,
fast, red at most 125, which keeps out yellow shoe trim); on that clip it
found all 5 flights and neither shoe. Analyse warns when the rate picked is
far from the file's, and when the camera moved during the video
(`CameraShift`), pointing to Track only. Still to do: check the rule on more
30 fps videos, by eye; the 30 fps YouTube short has a white shuttle, so says
little.

## Learning on the phone

Built (`HallLearning`, `HallTuning`, `FlightModel.refit`, `ReviewDialog`):
- Hall colour: every 240 fps check teaches the hall's shuttle colour from
  flights scored 0.8 or more; after 5 such flights the yellow limits follow
  the hall's light, held within a few levels of the measured defaults.
- Quick checks: paths scored 0.15 to 0.6 are saved with a picture (at most 2
  a piece, one picture pass a minute, none while the phone is behind) and
  asked about after a session: Shuttle, Not shuttle, or skip.
- Refit: the flight score is refitted from the answers on the phone, held
  near the fitted weights, and kept only when it gets the answers right more
  often; Forget starts again. One store for the phone, not per hall.
Then made self-running (`SelfAnswer`, `HallPrint`): unsure paths are
answered by the phone when at least two independent checks agree and none
disagrees (a physics fit through the saved court, colour against the hall's
sure shuttles, joining a sure flight's end or start); the rest wait for a
person. Each hall is recognised from its empty-court picture and keeps its own
learning. Refits are judged on a person's answers once there are 3 of each,
and self-answers are capped at the newest 300 so easy cases never drown hard
ones.
Uploaded videos learn too: Analyse with a court runs the same learning;
Track only learns a slow-motion video's hall colour and answers where colour
and the rally agree; normal-speed videos feed a separate low-rate model per
hall, learned from no opinion and used only while it beats the plain 30 fps
rules on the answers (a person's once there are 3 of each). A day-by-day log
(sure flights, self-answers, a person's answers, refits) shows in the
learning panel on Play and Analyse.
Not yet: players' looks per session; the answers feeding a laptop-side
retrain of the detectors; checking on court that learning helps.

## Court and screen (12 Nov)

Built: corner circles can be dragged past the picture's edge (the court goes on
where the camera does not; the circle waits at the edge with an arrow), and
Save court and Analyse check the court with the fit test instead of refusing an
edge corner; Analyse now draws the whole court too. A thinner camera frame.
Players are eased between looks and held for 0.6 s when missed. A live shot
with no speed says why ("hitter not found", "no court saved", ...).
Snap to paint (built): a button on Play (films one second, moves the circles,
saves nothing) and in Analyse (uses the video's empty court, no filming).
With corners out of view the top-down alignment fails, so `LineSnap` follows
the lines in view instead: the nearest paint either side of each drawn line,
the court refitted by distance across the lines. A snap is kept only when its
lines sit on brighter paint than the circles' did, and the brighter of the two
methods wins. On drawn courts: whole court in view, 6 to 12 px off becomes
0.3 px; corners out of view, 9 to 35 px off becomes about 5 px. Not yet
checked on a real hall's picture.
Suggested next, in order:
2. Line-by-line match: colour each drawn line by how well it sits on paint,
   so the circle that is off is plain.
3. Drift watch: every minute of play, check the drawn lines still sit on the
   paint and warn when the tripod was bumped.
4. The drawn court on the display phone's video, with IN and OUT shading and
   landing marks.

## Rally in 3D

Built (`RallyArcsView`, `Replay3D.rallyPaths`): every fitted shot of a rally
drawn in turn as an arc from where it was first seen to the floor, numbered
and named (hitter, shot, speed), earlier arcs left faint; shots without a fit
are counted, not drawn. A 3D button on each Analyse rally with a fitted shot,
and a Rally 3D choice on the Razr's call card. Each shot's fitted velocity is
now kept in the story file, so stories saved before this have no arcs. Still
to do: the Nothing phone's replay button; a rally with no call card on the
Razr (net, own side) has no way to open it yet.

## Next: measure the Razr's power and heat

Agreed and waiting for a session with the Razr charged. Built so far to cut
heat: tracking only while watching or a display is connected, one shared
preview copy, whole-number colour conversion, a dimmed screen while watching,
pose only for people on court, and court-area search (which saves little from
behind a baseline, where the court fills the picture).

1. Measure 10 minutes each of Play idle, Play with the display watching, and a
   match being watched: battery drop, temperature and thermal status, and CPU
   per thread (`top -H`), with the build before these changes and after.
2. Then decide, from those numbers, on the remaining options: finding people
   less often and following them between looks; the lighter person detector
   when hot (only after a side-by-side test on court footage); checking 240 fps
   footage around live-seen hits first and fully later, always fully checking
   rally endings (built with the exact speeds below); 120 fps recording only if
   still too hot.

## Rally story: calls without a seen landing

Today a call needs the shuttle seen lying on the floor, or a hidden landing
predicted under strict limits (lost below 2 m, falling, under 0.35 s before the
floor, fit within 3 px). Shared 30 fps videos almost never meet them.

1. Done: rally story (`RallyStory`, `courtcmd/rally.py`), shown in Analyse and
   on live call cards once the call is up, and a What really happened? tap on
   the call card that saves `.ending.json` beside the clip. Still to do: score
   the story against those taps. In automatic rallies, shots that started in
   the previous segment are left out of the live story. Every live segment's
   shots also go on a strip over the camera (name, speed, angle), 8 to 15 s
   after they are played: segments are 8 s, and the strip is skipped while
   segments are waiting so calls are never held back. Shots as they happen
   would need fitting while 240 fps video is still being recorded.
   Endings now also cover a shuttle into the net, a touch that drops it on the
   toucher's own side (`RallyEnd.OWN_SIDE`), and a shuttle seen lying on the
   floor after too little flight to fit, read straight off the floor. The
   rally goes against whoever failed (`RallyWinner`): down in a team's half
   loses it for them, and out or into the net loses it for whoever touched it
   last. Automatic points use these too; net and own-side points are only
   offered when no segment is waiting, like the live strip.
   Serves score rallies too (`Serve`): the rally's winner serves next, so a
   serve (underarm, low, from behind the short service line, into the far
   half) gives the rally before it to the server's team when nothing else
   scored it. Ends and the server's service court settle a game's last point.
   Live segments are looked at every 2nd to 6th frame when the phone falls
   behind (`strideFor`); at full rate a Razr needs about 35 s per 8 s segment.
2. Known limit: a shot hit straight down the camera's own line of sight (from
   behind the centre line) gives the fit no depth, so its speed can come out
   wrong with a perfect-looking fit. A corner camera avoids it; otherwise such
   shots should be marked unmeasured.
3. Missed (passes a player with no turn and keeps falling) needs players, below.
4. Started: live players (`PlayerTracker`, `PlayerNames`, `RacketHands`).
   A person detector (EfficientDet-Lite2) boxes everyone in a copy of the
   preview, then the light body-pose model reads each box on its own, which
   finds far players a single whole-picture pass misses. On two clips from the
   Razr it found 3 to 4 of the 4 players in every picture, about 8 times a second
   (slower when the phone is hot). Players are named P1 to P4 by half and
   left to right, the racket hand is the wrist that moves most, and a racket
   hand above the head is marked. Drawn on the Play camera and sent to Display
   mode beside the live video. The racket hand comes from a racket (the
   detector's tennis-racket class finds badminton rackets in a hand) seen next
   to a wrist, and is kept per player.
   Live shots (`LiveShots`, `AnchoredShot`): the shuttle is followed in the
   preview at 30 looks a second (on two court clips it found every flight the
   240 fps check found). A flight starting by a racket hand is that player's
   shot, measured from the hand: the start is fixed above the hitter's feet, so
   a few blurred sightings give a rough speed and angle, reported about a
   quarter second into the flight as `P3 · SMASH · ~288 km/h · -12°` on both
   screens. Synthetic tests only so far. Still to do:
   - Check the rough live speeds on court: compare each shot's `~` speed, angle
     and name with the exact 240 fps fit of the same shot.
   - Exact speeds: check 240 fps footage around each hit (2 s pieces) and
     replace the rough figures with exact ones within 2 to 3 s. Send them to
     Display mode too, so the `~` line on the Nothing phone is updated in
     place; today the exact figures only reach the Razr's own shot strip, 8 to
     15 s late.
   - Forehand or backhand, and partners swapping sides.
   Rally count (`RallyCounter`): shots per rally, live on both screens as
   `Rally 12 · 7 shots`, with the session's longest and average. Two shots in a
   row by the same team count the missed one between; a shuttle lost for a
   moment and picked up along its curve is the same shot; a rally ends after
   3 s with no shot. Synthetic tests only. Still to do: check the count on
   court against rallies counted by eye, end a rally on the score changing
   too, and keep each rally's count with its point in the history. The older plan below
   (blobs against the empty court) stays as a fallback for poor light.
   Earlier plan: player motion tracker. Each player found as a moving blob against
   the empty-court background (Save court already films it), and their feet
   put on the floor through the camera pose, frame by frame. It gives:
   - who hit each shot: the player nearest the shuttle at the hit;
   - missed the shuttle: it passes a player with no turn and keeps falling,
     which also completes the rally ending (step 3);
   - where each hit was played from, which tightens the shot names;
   - footwork and distance covered per rally and per match.
   Runs live like the rally story: after each rally, on the call worker, never
   delaying the call; also in Analyse. Needs a session of 240 fps tripod
   footage to build and test against, filmed behind a baseline and from a
   corner.
5. Later: an on-device pose model for the racket arm, for exact hit moments.

## Corner placement (any camera position)

Done: `CornerLabels` names the four tapped corners from any camera spot by
solving the camera pose for each naming and keeping the one a real phone could
have taken (above the floor, outside the court, a phone-sized lens, corners
going round the right way). Net posts 5 and 6 settle the rare spot where it
cannot tell which way the court runs. Play and Analyse use it whenever all four
outer corners are placed, and Save court says where it found the phone.
Extra points 7 to 10 on the short service line ends refit the court through
all eight points (`CourtPoints.refitWithExtras`); from a corner they cut the
average line error by about a third before snapping. Play only; Analyse still
takes four corners.
The Play camera shows the whole court (every line, the net and its posts)
drawn through the camera the circles solve for (`CourtDrawing`), redrawn as
circles are dragged. Four circles always make a neat outline, but the service
lines, centre line and net miss the paint when one is off its corner; the lines
turn red when no camera could see the circles as a court.

Still to do:

- Find court and Scan court only find a court seen square from behind a
  baseline; from a corner, place the circles by hand.
- The near-line option (circles on a service line) still assumes the phone is
  behind a baseline.
- The placement coach's advice is written for a phone behind a baseline.
- The flight score was trained on clips filmed from behind the court: record
  one or two 240 fps rallies from a corner and score the tracker on them with
  `tools/tracklab.py`.

## Setup scan: what is left

Built (`SweepScan`, `CourtScan`, Scan court on the Play screen). Still to do:

- Try it in a real hall and look at the saved wide picture (`last_scan.pgm` in
  the app's files) when it finds the wrong court.
- Live guidance during the sweep (lines found so far drawn over the camera).
- Estimate the lens focal length from the sweep itself; today it trusts the
  phone's figure, which a cropped high-speed mode can get wrong.

## Wide-lens correction

A clip-on 0.6x lens fits the whole court from behind the baseline at 1.5 m, but
bends straight lines. Estimate its radial distortion from the court lines and
undo it before calibration and line calls. Needs a 10 second clip of straight
lines through the lens.

## Two phones, one per half

Each phone calibrates and calls its own half; far-court calls stop being the
weak ones.

## Shared videos: shuttles with no colour

`courtcmd/motion.py` (`tracklab.py scan --motion`, `rallylab.py rallies
--motion`) finds small moving spots of any colour after cancelling a hand-held
camera's pan. On a 360x640, 30 fps YouTube short it followed the three high
lifts the yellow detector missed, plus one false chain on the far player. Still
to do:

- Fast flat shots (smashes, drives) blur to faint streaks at 30 fps and are not
  found; a streak detector, or 240 fps, would be needed.
- Rallies are grouped by shots under a second apart, so with most shots missed
  one rally splits into several.
- A shuttle lying still is not a mover: rest after a racket touch needs a
  still-spot check where the last flight ended.
- On the phone, white shuttles use the brightness-over-background detector
  (`ShuttleDetector`), which now hands its followed pieces to the rally story
  through `FollowedShots`: speed, angle, shot names and net or own-side endings
  for white shuttles too. Tested on synthetic shots only, not yet on court.

## Display mode: live camera

Built, not yet tried on court: Display mode shows the scoring phone's camera on
half the screen and the score on the other half (`LiveVideo`, port 8081). The
picture is copied from the preview at 30 fps, 1280 px across, and encoded as
H.264, since the 240 fps session takes no third output. Pictures are shown as
they arrive, and a link that falls more than a quarter second behind skips to
the next key frame. Still to check on the Razr: that the extra encoder never
stops a 240 fps recording, how long the delay really is, and which way round
the picture comes with the phone in portrait.

## Tracking lab: frame-level labels

Label which frames of a track are the shuttle and where it landed (within two
frames), so landing accuracy can be scored, not only whether a flight was found.
