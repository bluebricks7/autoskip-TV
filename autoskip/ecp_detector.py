"""Camera-free ad detection using Roku's /query/media-player (EXPERIMENTAL).

Idea: while an ad plays, the Roku's media player usually reports the *ad's*
duration (e.g. 15-60 s) instead of the video's. When YouTube is playing a
short stream and its position has passed the point where Skip appears
(~5 s), we press Skip once.

Limitations, so set expectations in the README:
  - Depends on what your Roku firmware + YouTube app report. Run
    `python -m autoskip probe` during an ad to confirm before relying on it.
  - Real videos shorter than max_ad_seconds (e.g. Shorts) look like ads.
    Raise min/lower max in config, or use camera mode, if that bothers you.
"""

from __future__ import annotations

import logging
import re
import urllib.error
import xml.etree.ElementTree as ET
from dataclasses import dataclass

from .roku import YOUTUBE_APP_ID, RokuClient

log = logging.getLogger(__name__)

_MS = re.compile(r"(\d+)")


def _ms(text: str | None) -> int | None:
    if not text:
        return None
    m = _MS.search(text)
    return int(m.group(1)) if m else None


@dataclass
class PlayerState:
    state: str | None
    app_id: str | None
    position_ms: int | None
    duration_ms: int | None

    @classmethod
    def parse(cls, xml_text: str) -> "PlayerState":
        root = ET.fromstring(xml_text)
        plugin = root.find("plugin")
        return cls(
            state=root.get("state"),
            app_id=plugin.get("id") if plugin is not None else None,
            position_ms=_ms(root.findtext("position")),
            duration_ms=_ms(root.findtext("duration")),
        )


class EcpAdDetector:
    def __init__(self, roku: RokuClient, min_ad_seconds: float = 5,
                 max_ad_seconds: float = 65, skip_after_seconds: float = 5.5,
                 max_attempts_per_ad: int = 2):
        self.roku = roku
        self.min_ms = int(min_ad_seconds * 1000)
        self.max_ms = int(max_ad_seconds * 1000)
        self.skip_after_ms = int(skip_after_seconds * 1000)
        self.max_attempts = max_attempts_per_ad
        self._ad_key: int | None = None   # duration of the ad we're handling
        self._attempts = 0

    def detect(self) -> bool:
        """True when it's time to press Skip. Raises on network errors."""
        try:
            st = PlayerState.parse(self.roku.media_player())
        except ET.ParseError as exc:
            log.debug("media-player XML not parseable: %s", exc)
            return False
        log.debug("player %s", st)

        is_ad = (
            st.app_id == YOUTUBE_APP_ID
            and st.state == "play"
            and st.duration_ms is not None
            and self.min_ms <= st.duration_ms <= self.max_ms
        )
        if not is_ad:
            self._ad_key, self._attempts = None, 0
            return False

        if st.duration_ms != self._ad_key:          # new ad started
            self._ad_key, self._attempts = st.duration_ms, 0

        if (st.position_ms or 0) >= self.skip_after_ms and self._attempts < self.max_attempts:
            self._attempts += 1
            return True
        return False


def ecp_available(roku: RokuClient) -> bool:
    """Can we reach the Roku and read media-player at all?"""
    try:
        roku.media_player()
        return True
    except (urllib.error.URLError, OSError) as exc:
        log.error("Roku ECP not reachable at %s: %s", roku.base, exc)
        return False
