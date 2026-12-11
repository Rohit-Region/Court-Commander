# Court Commander

Court Commander is a personal Android badminton app: it watches a game through a phone camera, finds the court lines by itself and follows the players and shuttle live. It counts and names every shot with its speed, calls IN or OUT, and keeps the score automatically, with a second phone as a live display.

![Court Read watching a doubles rally: P1, P3 and P4 tagged, score with near and far ends, the court map and the rally's shots](docs/screenshots/live-players-and-score.jpg)

## Screenshots

| Court Read finds the court                                                                                      | Players tagged by team                                                                               |
| --------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------- |
| ![The court found by itself on an empty hall, lines drawn in blue](docs/screenshots/court-read-finds-court.jpg) | ![The two near players tagged P3 and P4, with the court map](docs/screenshots/live-near-players.jpg) |
| The lines are found on the video, lens bend included; no taps needed.                                           | Team A and Team B by side; tags follow each player.                                                  |

| Point given by itself                                                                                                    | Shots of a rally                                                                                          |
| ------------------------------------------------------------------------------------------------------------------------ | --------------------------------------------------------------------------------------------------------- |
| ![The point card: Point to Team A, far side, from the serve check, with Undo](docs/screenshots/point-by-serve-check.jpg) | ![The rally's shots with hitter, shot name, speed and angle, and a point given by Court Read](docs/screenshots/rally-shots.jpg) |
| The point goes to a team without waiting for a tap; Undo if it is wrong.                                                 | Each shot: who hit it, its name, speed and angle.                                                         |

## What it does

| Feature         | What you get                                                                                                                                                            |
| --------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Court Read**  | Finds the court on the camera picture by itself, then follows the game live.                                                                                            |
| **Rally flow**  | Serve, rally shots, end of rally, point, shuttle passes, next serve. Passes between rallies are never counted as play.                                                  |
| **Shots**       | Each one counted and named: serve, smash, drop, clear, drive, lift, net shot, push. Speed (km/h) and angle from the shuttle's fitted flight.                            |
| **Line calls**  | IN, OUT, TOO CLOSE or NO CALL, with a 3D replay, a slow-motion clip and a close-up of the landing.                                                                      |
| **Scoring**     | Points from where the shuttle landed, into the net, serve faults and aces. A rally whose end was not seen waits for the next serve: the side serving won it.            |
| **Serve rules** | Hit behind the short service line, below the waist, into the diagonal doubles service court; served from the service court the score says (right on even, left on odd). |
| **Players**     | P1 to P4 on screen and on a court map, Team A and Team B by side, near and far ends.                                                                                    |
| **Two phones**  | One records at 120 fps and runs Court Read; a second phone shows the live picture, score and calls.                                                                     |
| **Learning**    | Adjusts to each hall's lighting from "is this the shuttle?" answers.                                                                                                    |
| **Replays**     | Recorded sessions can be replayed as if live, to test and tune on real games.                                                                                           |

## How a point is decided

| Rally ends with                                               | Point                                                            |
| ------------------------------------------------------------- | ---------------------------------------------------------------- |
| Landing seen IN or OUT, into the net, a serve fault or an ace | Given at once, to the right team                                 |
| Winner not seen                                               | Held; the next serve decides it (the side serving won the rally) |
| A clear point that the next serve contradicts                 | Moved to the serving side                                        |
| No serve seen within 45 s                                     | Best guess, so the match never stalls                            |

A rally that looks over (the shuttle down, or 3 s with no shot) is only ended after 3 s more with no fast shot: a 60 km/h or faster shot means play went on.

## Setting up on court

1. Mount the recording phone high, behind one baseline and centred, with the whole court, both net posts and the floor around the lines in view.
2. Keep it charging and out of the heat: a hot phone looks for players less often.
3. Open Play and let Court Read find the court (about a minute and a half). Check the green lines sit on the court lines.
4. Start a new match on the Score tab and choose which team starts at the near end.
5. Tap **Start watching** once, in Automatic mode.
6. On the display phone, open the live view with the recording phone's address (same Wi-Fi).

## Layout

| Path               | What is in it                                                                                                                  |
| ------------------ | ------------------------------------------------------------------------------------------------------------------------------ |
| `android/app`      | The app: Play, Score, History and Analyse screens, Court Read, recording, the live display link                                |
| `android/court`    | The court maths: court finding, shuttle detection and flight fit, line calls, shot names, rally counting, serve rules, scoring |
| `android/capture`  | 120 fps camera capture                                                                                                         |
| `courtcmd/`        | The Python pipeline the app grew from: detection, flight fit, line calls, lighting, placement coach                            |
| `tests/`, `tools/` | Python tests and lab tools                                                                                                     |
| `docs/`            | Roadmap and screenshots                                                                                                        |

## Build and run

Android app: open the `android` folder in Android Studio (Gradle 9.8.2, Android 37 platform; minimum Android 10), plug in the phone with USB debugging on, and press Run. Unit tests:

```bash
cd android && gradle :court:testDebugUnitTest :app:testDebugUnitTest :capture:testDebugUnitTest
```

Python pipeline:

```bash
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt
.venv/bin/python -m pytest -q tests
```

## Status

Tested by replaying recorded sessions as if live. On a full doubles match (109 pieces, 7 Dec): 41 rallies, 406 shots, 68% with a speed, no tracking crashes. Rally counts, shots, speeds and shot names are in good shape. Who won each rally is still the weakest part when the landing is not seen; the next-serve rule and the service court check are there to catch it, and they are being tuned against sessions with the real score written down.

## The Python pipeline (where it started)

Line calls and shuttle speed from one phone on a tripod, proven on synthetic 240 fps clips with known ground truth before being ported to the app:

1. **Calibrate:** the court corners and net-post tops, snapped onto the painted lines (ECC homography alignment).
2. **Detect:** background subtraction with a constant-velocity gate.
3. **Fit:** a 3D flight with gravity and quadratic drag, fitted to the 2D track; the physics resolves the depth one camera cannot see.
4. **Land and call:** the flight's floor contact mapped to the court; IN, OUT or TOO CLOSE, with uncertainty measured across the nearest line only.

| Clip                | True margin | Across-line error | Calls               | Speed est. (true) |
| ------------------- | ----------- | ----------------- | ------------------- | ----------------- |
| Clear near baseline | +10 cm      | ≤1.9 cm           | IN ×3               | 155 to 165 (160)  |
| Drop, mid court     | +230 cm     | 0.0 cm            | IN ×3               | 88 to 93 (90)     |
| Smash, 6 cm wide    | −6 cm       | ≤0.9 cm           | OUT ×3              | 290 to 318 (300)  |
| Smash on sideline   | +2 cm       | ≤0.6 cm           | IN ×1, TOO CLOSE ×2 | 299 to 312 (300)  |

0 wrong calls in 12 runs (3 px tap noise, 3 trials per clip). On a real clip:

```bash
.venv/bin/python -m courtcmd.calibrate clip.mp4 clip.cal.json
.venv/bin/python -m courtcmd clip.mp4 clip.cal.json --capture-fps 240 --mode singles
```
