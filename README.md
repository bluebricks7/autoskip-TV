# autoskip-TV

Hands-free "Skip Ad" for YouTube on your TV: Roku TVs (TCL, Hisense, Roku sticks), and any other TV or box with the YouTube app.

When YouTube offers to skip an ad, an always-on computer on your Wi-Fi (a Raspberry Pi, an old laptop, a NAS) presses Skip for you. Nothing is installed on the TV and nothing is changed in the YouTube app. The ad still loads and plays until YouTube itself offers to skip it.

## Quick start (no camera, about 5 minutes)

```bash
git clone https://github.com/bluebricks7/autoskip-TV.git
cd autoskip-TV
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
python -m autoskip pair                 # type the code from YouTube > Settings > Link with TV code
python -m autoskip run --dry-run -v     # play a video with an ad; watch the log
python -m autoskip run                  # live
```

## Android phone instead of a computer

**[Download the Android app](https://github.com/bluebricks7/autoskip-TV/releases/latest/download/autoskip-TV.apk)** (Android 10 or newer). It [does the same](android/README.md) as link mode, from your phone in the background. No Pi or always-on computer needed. It can also press Skip in the YouTube app on the phone itself.

## YouTube in a browser

The [browser extension](browser/README.md) clicks Skip in Chrome or Edge on any computer.

## How it works: three modes

| Mode | TVs | Needs | How it knows Skip is ready | Reliability |
|---|---|---|---|---|
| `link` (recommended) | Any TV with the YouTube app | Nothing extra | The TV's YouTube app reports ad state to linked devices ("Link with TV code"), including whether Skip is enabled. autoskip-TV then sends YouTube's own skip command | Good. Uses an unofficial YouTube interface, so it can break if YouTube changes it |
| `camera` | Roku | Webcam + OpenCV | A webcam aimed at the TV looks for the Skip button, then presses OK through Roku's LAN API (ECP) | High, after calibration |
| `ecp` | Roku | Nothing extra | Guesses from Roku's `/query/media-player`: a short YouTube stream is treated as an ad | **Experimental, unverified.** May not work on your firmware, and may skip real videos shorter than `max_ad_seconds` |

`auto` (the default) uses `link` once you've paired. Otherwise it uses the camera if one works, then ECP.

```
 link:    ┌──────────────┐  ad events (Skip enabled)  ┌───────────────┐
          │ Pi / laptop  │ ◀───────────────────────── │ TV: YouTube   │
          │ autoskip-TV  │ ─────── skip ad ─────────▶ │ app           │
          └──────────────┘    (via YouTube's servers) └───────────────┘

 camera:  ┌────────┐ frames ┌─────────────────────┐ HTTP :8060 keypress ┌─────────┐
          │ Webcam │ ─────▶ │ Pi: OpenCV detector │ ──────────────────▶ │ Roku TV │
          └────────┘        └─────────────────────┘                     └─────────┘
```

### Link mode details

- Pair once with `python -m autoskip pair`. The link is saved in `lounge_auth.json`. Treat that file like a password, since it lets the holder control YouTube on your TV. It's in `.gitignore`.
- The TV shows "autoskip-TV" as a connected device. Unlink it any time in YouTube > Settings > Linked devices.
- `skip_delay_seconds` in `[link]` lets an ad run a little longer after Skip appears, if you want creators to get the view.
- Similar prior work: [iSponsorBlockTV](https://github.com/dmunozv04/iSponsorBlockTV) (GPLv3) uses the same interface to skip sponsor segments and ads. autoskip-TV stays small and MIT-licensed, and keeps the camera mode for when linking isn't possible.

## What it won't do

- Unskippable ads still play. The tool only presses Skip once YouTube shows the button.
- It doesn't block, hide or speed up ads.
- It isn't affiliated with Roku or YouTube. Automating input may conflict with YouTube's Terms of Service, so use it at your own discretion.

## Hardware

| Item | Notes |
|---|---|
| Raspberry Pi 4/5 (1–2 GB is fine), or any laptop or PC | Linux, macOS or Windows |
| USB webcam (720p or better) | Aimed at the TV so it can see the bottom-right corner |
| Mount or tripod | The camera must not move after you calibrate |

## Roku camera and ECP setup

You only need this section if you don't want to use link mode.

### 1. Enable ECP on the Roku

Go to **Settings → System → Advanced system settings → Control by mobile apps → Network access → Permissive**.

### 2. Install

```bash
git clone https://github.com/bluebricks7/autoskip-TV.git
cd autoskip-TV
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements-camera.txt   # camera mode only; ECP mode needs nothing
cp config.example.toml config.toml
```

### 3. Find your TV

```bash
python -m autoskip discover        # prints the Roku's IP address; put it in config.toml
```

### 4. (Optional) Check whether you need a camera at all

```bash
python -m autoskip probe           # play a video with an ad and watch the output
```

Each line shows the parsed `state`, `position_ms` and `duration_ms`. If `duration_ms` drops to the ad's length (for example about 15000) while the ad plays, `--mode ecp` will work on your TV. Please open an issue with your Roku model and what you see.

### 5. Check which key skips

When the Skip button appears, press **OK** on the real remote. If that skips the ad, keep `skip_keys = ["Select"]`. If it doesn't, find the sequence that does, for example `["Right", "Select"]`.

### 6. Calibrate (one time, per TV and camera position)

1. Play a video and wait until the **Skip** button is on screen.
2. Run `python -m autoskip calibrate`.
3. Open `templates/_frame-*.jpg` and adjust `[detector.roi]` so it covers the button.
4. Crop just the Skip button out of `templates/_roi-*.jpg` and save it as `templates/skip-1.png`. Capture a few more (focused and unfocused, day and night lighting) as `skip-2.png`, `skip-3.png` and so on.

### 7. Run

```bash
python -m autoskip run --dry-run -v   # logs detections and scores, presses nothing
python -m autoskip run                # live
```

Tune `threshold` using the scores in the `-v` log. Raise it if it fires on things that aren't the Skip button, and lower it if it misses.

### 8. Start on boot (Raspberry Pi)

```bash
sudo cp autoskip.service /etc/systemd/system/
sudo systemctl enable --now autoskip
journalctl -u autoskip -f
```

## Safety checks built in

- **Link mode only presses when the TV says Skip is enabled**, at most 3 times per ad, 2 seconds apart. It never sends OK, so it can't pause your video.
- **Camera/ECP: only acts when YouTube is in front.** It checks `/query/active-app` (YouTube = app id `837`).
- **Camera: needs consecutive detections** (`confirm_frames`), so one noisy frame doesn't trigger a press.
- **Cooldown** (`cooldown_seconds`), so a press can never double up and pause your video.
- **`--dry-run`** mode for testing.

## Development

```bash
python -m unittest discover -s tests -t .   # no TV, camera or network needed
```

## OCR mode (no templates)

```bash
sudo apt install tesseract-ocr && pip install pytesseract
```

Then set `mode = "ocr"` in the config. It's slower, so drop `fps` to 1–2 on a Pi.

## Roadmap

See [NEXT_STEPS.md](NEXT_STEPS.md).

## License

MIT
