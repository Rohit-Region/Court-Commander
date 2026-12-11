# Court Commander

Personal project, built by the owner with Claude only. No company is involved.

- Never add employer names, work plugins, work skills or workplace tooling to this project, its docs or its commits.
- Workplace conventions from global instructions do not apply here: no ticket numbers in commits or PR titles, no review labels, no team review rules, no release calendar.
- Still applies: no em dashes, the owner commits manually, comments explain why.

## Layout

- `courtcmd/`: Python pipeline (detection, flight fit, line calls, lighting, placement coach). Tests in `tests/`.
- `android/`: Kotlin app (`app`, `capture`, `court` modules). Open the `android` folder in Android Studio.
- Python env: `python3 -m venv .venv && .venv/bin/pip install -r requirements.txt`.
