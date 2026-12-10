# autoskip-TV

Hands-free "Skip Ad" for YouTube on Roku TVs (TCL, Hisense and other Roku TVs, or a Roku stick).

A webcam watches the TV. When the YouTube **Skip** button shows up, a Raspberry Pi (or any computer) presses **OK** for you through Roku's local network API (ECP). Nothing is installed on the TV and nothing is changed in the YouTube app. The ad still loads and plays until YouTube itself offers to skip it.

```
 ┌──────────┐  frames   ┌─────────────────────┐   HTTP :8060    ┌──────────┐
 │  Webcam  │ ────────▶ │ Pi: OpenCV detector │ ──────────────▶ │ Roku TV  │
 └──────────┘           │ + safety checks     │ keypress/Select │ YouTube  │
                        └─────────────────────┘                 └──────────┘
```

## Detection modes: with or without a camera

| Mode | Needs | How it works | Reliability |
|---|---|---|---|
| `camera` | Webcam + OpenCV | Looks for the Skip button on screen | High, after calibration |
| `ecp` | Nothing extra | Reads Roku's `/query/media-player`; a short YouTube stream is treated as an ad | **Experimental.** Depends on firmware, and may skip real videos shorter than `max_ad_seconds` |
| `auto` (default) | — | Uses the camera if one works, otherwise ECP. If the camera is unplugged mid-run, it switches to ECP and keeps going | — |

```bash
python -m autoskip run                 # auto
python -m autoskip run --mode ecp      # force camera-free
python -m autoskip run --mode camera   # force camera
```

With no camera, all you need is any always-on computer on your Wi-Fi (a Pi, an old laptop, a NAS) running Python 3.11+.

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

## Setup

### 1. Enable ECP on the Roku

Go to **Settings → System → Advanced system settings → Control by mobile apps → Network access → Permissive**.

### 2. Install

```bash
git clone https://github.com/bluebricks7/autoskip-TV.git
cd autoskip-TV
python3 -m venv .venv && source .venv/bin/activate
pip install -r requirements.txt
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

- **Only acts when YouTube is in front.** It checks `/query/active-app` (YouTube = app id `837`).
- **Needs consecutive detections** (`confirm_frames`), so one noisy frame doesn't trigger a press.
- **Cooldown** (`cooldown_seconds`), so a press can never double up and pause your video.
- **`--dry-run`** mode for testing.

## OCR mode (no templates)

```bash
sudo apt install tesseract-ocr && pip install pytesseract
```

Then set `mode = "ocr"` in the config. It's slower, so drop `fps` to 1–2 on a Pi.

## Roadmap ideas

- [x] Camera-free ECP mode (experimental)
- [ ] Collect `probe` reports from different Roku models to tune ECP mode
- [ ] Auto-calibration (find the Skip button without manual cropping)
- [ ] Android TV / Google TV build using an Accessibility Service
- [ ] Small web UI for live ROI preview

## License

MIT
