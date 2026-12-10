"""Entry points: run | calibrate | discover | probe.

Detection modes (config [mode].detection or --mode):
  auto   - use the camera if one works, otherwise fall back to ECP (no camera).
           If the camera dies mid-run (unplugged), switch to ECP and keep going.
  camera - camera only; exit with an error if unavailable.
  ecp    - no camera; experimental detection from Roku's media-player data.
"""

from __future__ import annotations

import argparse
import logging
import sys
import time
import tomllib
import urllib.error
from pathlib import Path

from .camera import CameraSource, CameraUnavailable
from .ecp_detector import EcpAdDetector, ecp_available
from .roku import RokuClient, discover

log = logging.getLogger("autoskip")

DEFAULTS = {
    "mode": {"detection": "auto"},
    "camera": {"index": 0, "width": 1280, "height": 720},
    "ecp": {"min_ad_seconds": 5, "max_ad_seconds": 65,
            "skip_after_seconds": 5.5, "max_attempts_per_ad": 2},
    "loop": {"fps": 3, "confirm_frames": 2, "cooldown_seconds": 5,
             "app_check_seconds": 3, "ecp_poll_seconds": 1.0},
}


def load_config(path: str) -> dict:
    p = Path(path)
    if not p.exists():
        sys.exit(f"Config not found: {path}. Run: cp config.example.toml config.toml")
    try:
        with p.open("rb") as f:
            cfg = tomllib.load(f)
    except tomllib.TOMLDecodeError as exc:
        sys.exit(f"Config error in {path}: {exc}")
    for section, values in DEFAULTS.items():
        cfg.setdefault(section, {})
        for k, v in values.items():
            cfg[section].setdefault(k, v)
    if "host" not in cfg.get("roku", {}):
        sys.exit("Set [roku].host in config.toml (find it with: python -m autoskip discover)")
    cfg["roku"].setdefault("skip_keys", ["Select"])
    return cfg


# ---------------------------------------------------------------- strategies

class CameraStrategy:
    name = "camera"

    def __init__(self, cfg: dict):
        from .detector import OcrDetector, Roi, TemplateDetector  # needs cv2

        c = cfg["camera"]
        self.cam = CameraSource(c["index"], c["width"], c["height"])
        d = cfg["detector"]
        self.roi = Roi(**d["roi"])
        try:
            self.detector = (OcrDetector() if d["mode"] == "ocr"
                             else TemplateDetector(d["template_dir"], d["threshold"]))
        except (FileNotFoundError, ImportError) as exc:
            self.cam.release()
            raise CameraUnavailable(f"detector not ready: {exc}") from exc
        self.confirm = cfg["loop"]["confirm_frames"]
        self.interval = 1.0 / cfg["loop"]["fps"]
        self._hits = 0

    def should_skip(self) -> bool:
        frame = self.cam.read()            # may raise CameraUnavailable
        if frame is None:
            return False
        self._hits = self._hits + 1 if self.detector.detect(self.roi.crop(frame)) else 0
        if self._hits >= self.confirm:
            self._hits = 0
            return True
        return False

    def reset(self) -> None:
        self._hits = 0

    def close(self) -> None:
        self.cam.release()


class EcpStrategy:
    name = "ecp"

    def __init__(self, cfg: dict, roku: RokuClient):
        self.detector = EcpAdDetector(roku, **cfg["ecp"])
        self.interval = cfg["loop"]["ecp_poll_seconds"]

    def should_skip(self) -> bool:
        return self.detector.detect()

    def reset(self) -> None:
        pass

    def close(self) -> None:
        pass


def pick_strategy(mode: str, cfg: dict, roku: RokuClient):
    if mode in ("camera", "auto"):
        try:
            return CameraStrategy(cfg)
        except CameraUnavailable as exc:
            if mode == "camera":
                sys.exit(f"Camera mode requested but unavailable: {exc}")
            log.warning("No usable camera (%s) -> using camera-free ECP mode", exc)
    if not ecp_available(roku):
        sys.exit("Can't reach the Roku. Check [roku].host and enable "
                 "Settings > System > Advanced system settings > Control by mobile apps.")
    log.warning("ECP mode is EXPERIMENTAL. Verify with `python -m autoskip probe` during an ad.")
    return EcpStrategy(cfg, roku)


# ---------------------------------------------------------------- commands

def cmd_run(cfg: dict, mode: str, dry_run: bool) -> None:
    roku = RokuClient(cfg["roku"]["host"])
    strategy = pick_strategy(mode, cfg, roku)
    loop = cfg["loop"]
    keys = cfg["roku"]["skip_keys"]
    last_press = last_app_check = 0.0
    yt_front = False
    backoff = 1.0
    log.info("running: mode=%s dry_run=%s. Ctrl+C to stop.", strategy.name, dry_run)

    try:
        while True:
            t0 = time.monotonic()
            try:
                if t0 - last_app_check > loop["app_check_seconds"]:
                    yt_front = roku.youtube_in_front()
                    last_app_check = t0

                if not yt_front:
                    strategy.reset()
                elif strategy.should_skip() and t0 - last_press > loop["cooldown_seconds"]:
                    log.info("Skip detected (%s) -> pressing %s", strategy.name, keys)
                    if not dry_run:
                        for k in keys:
                            roku.keypress(k)
                            time.sleep(0.15)
                    last_press = t0
                backoff = 1.0

            except CameraUnavailable as exc:
                strategy.close()
                if mode == "camera":
                    sys.exit(f"Camera lost: {exc}")
                log.warning("Camera lost (%s) -> switching to ECP mode", exc)
                strategy = EcpStrategy(cfg, roku)

            except (urllib.error.URLError, OSError) as exc:
                log.warning("Roku unreachable (%s). Retrying in %.0fs", exc, backoff)
                time.sleep(backoff)
                backoff = min(backoff * 2, 60)
                continue

            time.sleep(max(0.0, strategy.interval - (time.monotonic() - t0)))
    except KeyboardInterrupt:
        log.info("stopped")
    finally:
        strategy.close()


def cmd_calibrate(cfg: dict) -> None:
    """Save a full frame + ROI crop. Wait for a Skip button on screen, then run."""
    try:
        import cv2
        from .detector import Roi
        cam = CameraSource(cfg["camera"]["index"], cfg["camera"]["width"], cfg["camera"]["height"])
    except (ImportError, CameraUnavailable) as exc:
        sys.exit(f"Calibrate needs a camera: {exc}")
    try:
        cam.warm_up()
        frame = cam.read()
    finally:
        cam.release()
    if frame is None:
        sys.exit("Camera read failed")
    out = Path(cfg["detector"]["template_dir"])
    out.mkdir(parents=True, exist_ok=True)
    stamp = time.strftime("%Y%m%d-%H%M%S")
    cv2.imwrite(str(out / f"_frame-{stamp}.jpg"), frame)
    cv2.imwrite(str(out / f"_roi-{stamp}.jpg"), Roi(**cfg["detector"]["roi"]).crop(frame))
    print(f"Saved {out}/_frame-{stamp}.jpg and _roi-{stamp}.jpg")
    print("1) Open _frame to check the ROI covers the Skip button; tweak [detector.roi].")
    print("2) Crop just the Skip button from _roi and save it as templates/skip-1.png.")


def cmd_probe(cfg: dict) -> None:
    """Print active app + media-player state every second. Play an ad and watch."""
    from .ecp_detector import PlayerState
    roku = RokuClient(cfg["roku"]["host"])
    try:
        while True:
            try:
                raw = roku.media_player()
                print(time.strftime("%H:%M:%S"), roku.active_app(), PlayerState.parse(raw))
                print(raw, "\n" + "-" * 60)
            except (urllib.error.URLError, OSError) as exc:
                print(time.strftime("%H:%M:%S"), "Roku unreachable:", exc)
            except Exception as exc:  # noqa: BLE001 - probe should never crash
                print(time.strftime("%H:%M:%S"), "parse error:", exc)
            time.sleep(1)
    except KeyboardInterrupt:
        pass


def main() -> None:
    p = argparse.ArgumentParser(prog="autoskip", description="Auto-press Skip on YouTube ads on a Roku TV")
    p.add_argument("command", choices=["run", "calibrate", "discover", "probe"])
    p.add_argument("-c", "--config", default="config.toml")
    p.add_argument("--mode", choices=["auto", "camera", "ecp"], help="override [mode].detection")
    p.add_argument("--dry-run", action="store_true", help="detect and log, but never press keys")
    p.add_argument("-v", "--verbose", action="store_true")
    a = p.parse_args()
    logging.basicConfig(level=logging.DEBUG if a.verbose else logging.INFO,
                        format="%(asctime)s %(levelname)s %(name)s: %(message)s")

    if a.command == "discover":
        ips = discover()
        print("\n".join(ips) if ips else "No Roku found. Is ECP enabled and are you on the same network?")
        return

    cfg = load_config(a.config)
    mode = a.mode or cfg["mode"]["detection"]
    if a.command == "run":
        cmd_run(cfg, mode, a.dry_run)
    elif a.command == "calibrate":
        cmd_calibrate(cfg)
    else:
        cmd_probe(cfg)


if __name__ == "__main__":
    main()
