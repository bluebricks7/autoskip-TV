"""Finds the YouTube 'Skip' button in a camera frame.

Two modes:
  template - OpenCV multi-scale template matching against images you capture
             with `calibrate` (fast, works on a Pi at several fps).
  ocr      - Tesseract OCR looking for the word "skip" (no templates needed,
             slower; needs the tesseract binary + pytesseract).
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from pathlib import Path

import cv2
import numpy as np

log = logging.getLogger(__name__)


@dataclass
class Roi:
    """Region of interest as fractions of the frame (0..1)."""
    x: float
    y: float
    w: float
    h: float

    def crop(self, frame: np.ndarray) -> np.ndarray:
        fh, fw = frame.shape[:2]
        x0, y0 = int(self.x * fw), int(self.y * fh)
        x1, y1 = int((self.x + self.w) * fw), int((self.y + self.h) * fh)
        return frame[y0:y1, x0:x1]


class TemplateDetector:
    def __init__(self, template_dir: str | Path, threshold: float = 0.75,
                 scales: tuple[float, ...] = (0.8, 0.9, 1.0, 1.1, 1.2)):
        self.threshold = threshold
        self.scales = scales
        self.templates = []
        for p in sorted(Path(template_dir).glob("*.png")):
            img = cv2.imread(str(p), cv2.IMREAD_GRAYSCALE)
            if img is not None:
                self.templates.append((p.name, img))
        if not self.templates:
            raise FileNotFoundError(
                f"No .png templates in {template_dir}. Run: python -m autoskip calibrate")
        log.info("loaded %d template(s)", len(self.templates))

    def score(self, roi_img: np.ndarray) -> float:
        gray = cv2.cvtColor(roi_img, cv2.COLOR_BGR2GRAY) if roi_img.ndim == 3 else roi_img
        best = 0.0
        for _, tpl in self.templates:
            for s in self.scales:
                t = cv2.resize(tpl, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
                if t.shape[0] > gray.shape[0] or t.shape[1] > gray.shape[1]:
                    continue
                res = cv2.matchTemplate(gray, t, cv2.TM_CCOEFF_NORMED)
                best = max(best, float(res.max()))
        return best

    def detect(self, roi_img: np.ndarray) -> bool:
        s = self.score(roi_img)
        log.debug("template score %.3f", s)
        return s >= self.threshold


class OcrDetector:
    def __init__(self, keywords: tuple[str, ...] = ("skip",)):
        import pytesseract  # optional dependency
        self._tess = pytesseract
        self.keywords = keywords

    def detect(self, roi_img: np.ndarray) -> bool:
        gray = cv2.cvtColor(roi_img, cv2.COLOR_BGR2GRAY)
        gray = cv2.resize(gray, None, fx=2, fy=2, interpolation=cv2.INTER_CUBIC)
        _, bw = cv2.threshold(gray, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
        text = self._tess.image_to_string(bw).lower()
        log.debug("ocr text %r", text.strip())
        return any(k in text for k in self.keywords)
