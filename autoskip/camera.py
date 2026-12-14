"""Optional camera source. Everything here fails soft so the app can fall
back to camera-free (ECP) mode when OpenCV or a webcam isn't available."""

from __future__ import annotations

import logging
import os

# Keep OpenCV's own probing noise out of the log when no camera is attached.
os.environ.setdefault("OPENCV_LOG_LEVEL", "OFF")
os.environ.setdefault("OPENCV_VIDEOIO_PRIORITY_OBSENSOR", "0")

log = logging.getLogger(__name__)


class CameraUnavailable(RuntimeError):
    pass


class CameraSource:
    def __init__(self, index: int = 0, width: int = 1280, height: int = 720,
                 max_failed_reads: int = 15):
        try:
            import cv2
        except ImportError as exc:
            raise CameraUnavailable(
                "OpenCV not installed (pip install opencv-python-headless)") from exc
        self._cv2 = cv2
        self.cam = cv2.VideoCapture(index)
        if not self.cam.isOpened():
            raise CameraUnavailable(f"No camera at index {index}")
        self.cam.set(cv2.CAP_PROP_FRAME_WIDTH, width)
        self.cam.set(cv2.CAP_PROP_FRAME_HEIGHT, height)
        # Keep at most one queued frame so detections aren't seconds behind the TV.
        self.cam.set(cv2.CAP_PROP_BUFFERSIZE, 1)
        ok, _ = self.cam.read()
        if not ok:
            self.cam.release()
            raise CameraUnavailable(f"Camera {index} opened but returned no frames")
        self.max_failed_reads = max_failed_reads
        self._failed = 0
        log.info("camera %d ready", index)

    def read(self):
        """Return a frame, or None for a transient miss.
        Raises CameraUnavailable after too many failures in a row (unplugged)."""
        ok, frame = self.cam.read()
        if ok:
            self._failed = 0
            return frame
        self._failed += 1
        if self._failed >= self.max_failed_reads:
            raise CameraUnavailable(f"{self._failed} failed reads in a row")
        return None

    def grab(self) -> None:
        """Pull a frame without decoding it, so the buffer never goes stale."""
        self.cam.grab()

    def warm_up(self, frames: int = 10) -> None:
        for _ in range(frames):
            self.cam.read()

    def release(self) -> None:
        try:
            self.cam.release()
        except Exception:  # noqa: BLE001 - best effort on shutdown
            pass
