# Court Commander for Android

The working prototype (P1): the phone films each rally and a laptop at the
court makes the call with the Python pipeline (`../courtcmd`). Milestone M3
moves the calls onto the phone.

## Run it

1. Open this `android` folder in Android Studio. The first sync downloads
   Gradle 9.8.2 and the Android plugin; install the Android 37 platform if it
   asks.
2. Turn on USB debugging on the phone, plug it in, and press Run.

## Get calls

The laptop stays at home. On court the phone records; at home it gets the calls.

**On court**

1. Phone on the tripod, open **Play**.
2. Drag circles 1 and 2 onto the near corners of the doubles court and 3 and 4
   onto the far ones, then tap **Save court**.
3. Tap **Start rally** before the serve and **Stop rally** after the shuttle
   lands. Each rally is saved with its court.

**At home**

1. Start the server on the laptop; it prints the address to type on the phone:

   ```bash
   cd ~/Documents/court-commander && .venv/bin/python -m courtcmd.server
   ```

2. Phone on the same Wi-Fi: **Play**, type the address, **Connect**, then
   **Get calls for N rallies**. The calls appear under Rallies; tap one to see
   its card.
3. To check calls by eye, pull the clips and make a review page:

   ```bash
   cd ~/Documents/court-commander && ~/Library/Android/sdk/platform-tools/adb -d pull /sdcard/Android/data/com.courtcommander.app/files/Movies/. clips/session/ && .venv/bin/python -m courtcmd.review clips/session
   ```

   Open `clips/session/review.html`: each rally shows the court outline, the
   tracked shuttle and the landing on a frame of its clip.

## What it does

- **Play** marks the court, saves each rally with it, and shows the laptop's
  calls: IN, OUT, TOO CLOSE or NO CALL, with the distance, certainty and speed.
- **Camera check** lists every camera's slow-motion modes, whether the shutter
  can be fixed at 1/1000 s, and whether flicker correction and stabilisation
  can be turned off. **Share report** sends it as text.
- **Record** films test clips in either mode:
  - **Slow motion** (120/240 fps). Android does not allow a manual shutter
    here, so exposure stays automatic, pushed 2 stops short.
  - **1/1000 s fixed shutter** at the fastest normal-video rate, with
    flicker correction and stabilisation off.

Each clip is saved with a `.frames.csv` log (sensor timestamp, exposure, ISO,
rolling-shutter skew for every frame). The Python pipeline reads it for the
true frame rate and shutter, so `--capture-fps` is no longer needed.

## Get clips onto the laptop

```bash
~/Library/Android/sdk/platform-tools/adb pull /sdcard/Android/data/com.courtcommander.app/files/Movies clips
```

```bash
.venv/bin/python -m courtcmd clips/shot-XXXX-240fps.mp4 clip.cal.json
```

## Modules

| Module | Contents |
| --- | --- |
| `app` | Compose screens: camera check, record |
| `capture` | `CameraProbe` (capabilities), `ShotRecorder` (recording + frame log) |
| `court` | Court geometry and IN / OUT / TOO CLOSE, mirroring `courtcmd/court.py` |
