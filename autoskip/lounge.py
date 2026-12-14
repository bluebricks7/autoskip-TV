"""Link mode: no camera, no Roku settings. Works on any TV running the YouTube app.

YouTube's TV app can be linked to a phone or computer with a "TV code"
(YouTube app > Settings > Link with TV code). Once linked, the TV sends
playback events to the linked device, including ad events that say whether
the Skip button is enabled. When it is, we send the same "skip ad" command
the YouTube phone app's remote sends.

This uses pyytlounge (MIT), a small client for that protocol. It's an
unofficial interface, so YouTube can change or break it at any time.

Only the decision logic (AdSkipDecider) is free of pyytlounge, so it can be
unit tested without network access or the library installed.
"""

from __future__ import annotations

import asyncio
import json
import logging
import os
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

log = logging.getLogger(__name__)

DEFAULT_DEVICE_NAME = "autoskip-TV"


class LoungeUnavailable(RuntimeError):
    """pyytlounge missing, or the TV hasn't been paired yet."""


# ---------------------------------------------------------------- decision logic

@dataclass
class AdSkipDecider:
    """Decides when to send skip_ad, from the TV's ad events.

    - Only acts when the TV says Skip is enabled.
    - Presses at most `max_attempts_per_ad` times for one ad, at least
      `retry_seconds` apart, in case the first press is dropped.
    - `skip_delay_seconds` lets the ad run a little after Skip appears,
      for people who want to give creators the view.
    """
    retry_seconds: float = 2.0
    max_attempts_per_ad: int = 3
    skip_delay_seconds: float = 0.0
    clock: Callable[[], float] = time.monotonic
    _ad_key: str | None = field(default=None, init=False)
    _attempts: int = field(default=0, init=False)
    _last_press: float = field(default=float("-inf"), init=False)
    _skip_seen_at: float | None = field(default=None, init=False)

    def ad_started(self, ad_key: str | None) -> None:
        """Call when a new ad begins (AdPlayingEvent)."""
        if ad_key != self._ad_key or ad_key is None:
            self._ad_key = ad_key
            self._attempts = 0
            self._skip_seen_at = None

    def ad_ended(self) -> None:
        """Call when content resumes or the ad was skipped."""
        self._ad_key = None
        self._attempts = 0
        self._skip_seen_at = None

    def should_skip(self, is_skip_enabled: bool) -> bool:
        if not is_skip_enabled:
            return False
        now = self.clock()
        if self._skip_seen_at is None:
            self._skip_seen_at = now
        if now - self._skip_seen_at < self.skip_delay_seconds:
            return False
        if self._attempts >= self.max_attempts_per_ad:
            return False
        if now - self._last_press < self.retry_seconds:
            return False
        self._attempts += 1
        self._last_press = now
        return True


# ---------------------------------------------------------------- auth storage

def load_auth(path: str | Path) -> dict | None:
    p = Path(path)
    if not p.exists():
        return None
    try:
        return json.loads(p.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        log.error("Can't read %s (%s). Run: python -m autoskip pair", p, exc)
        return None


def save_auth(path: str | Path, data: dict) -> None:
    """Write the link tokens readable by this user only (they control your TV's YouTube)."""
    p = Path(path)
    tmp = p.with_suffix(p.suffix + ".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(data, f)
    os.replace(tmp, p)


def is_paired(path: str | Path) -> bool:
    return load_auth(path) is not None


# ---------------------------------------------------------------- pyytlounge glue

def _import_pyytlounge():
    try:
        import pyytlounge  # noqa: F401
        from pyytlounge import EventListener, YtLoungeApi
        from pyytlounge.models import State
    except ImportError as exc:
        raise LoungeUnavailable("pyytlounge not installed (pip install pyytlounge)") from exc
    return YtLoungeApi, EventListener, State


async def pair(code: str, auth_path: str | Path, device_name: str = DEFAULT_DEVICE_NAME) -> str:
    """Link with the TV using the code shown in YouTube > Settings > Link with TV code."""
    YtLoungeApi, _, _ = _import_pyytlounge()
    code = "".join(ch for ch in code if ch.isdigit())
    if not code:
        raise ValueError("The TV code is the digits shown on the TV, e.g. 123 456 789 012")
    # pyytlounge logs a traceback and re-raises when YouTube refuses a code. We
    # report that ourselves, so keep its logger quiet here.
    quiet = logging.Logger("pyytlounge.pair")
    quiet.addHandler(logging.NullHandler())
    async with YtLoungeApi(device_name, logger=quiet) as api:
        try:
            paired = await api.pair(code)
        except (OSError, asyncio.TimeoutError) as exc:   # includes aiohttp connection errors
            raise LoungeUnavailable(f"Can't reach YouTube ({exc}). Check your internet connection.") from exc
        except Exception as exc:  # noqa: BLE001 - a refused code arrives as an HTML 404 page
            log.debug("pairing refused: %r", exc)
            paired = False
        if not paired:
            raise LoungeUnavailable("Pairing failed. The code may be mistyped or expired: "
                                    "get a new one on the TV and try again.")
        save_auth(auth_path, api.store_auth_state())
        return api.screen_name or "your TV"


def _make_listener(EventListener, State, decider: AdSkipDecider, on_skip):
    class Listener(EventListener):
        async def ad_playing_changed(self, event) -> None:
            key = getattr(event, "ad_video_id", None) or getattr(event, "ad_title", None)
            decider.ad_started(key)
            log.info("ad playing (skippable=%s, skip enabled=%s)",
                     getattr(event, "is_skippable", "?"), event.is_skip_enabled)
            if decider.should_skip(event.is_skip_enabled):
                await on_skip()

        async def ad_state_changed(self, event) -> None:
            if event.ad_state == State.AdSkipped:
                decider.ad_ended()
                return
            if decider.should_skip(event.is_skip_enabled):
                await on_skip()

        async def now_playing_changed(self, event) -> None:
            if event.state == State.Playing:
                decider.ad_ended()

        async def disconnected(self, event) -> None:
            log.warning("TV disconnected (%s)", getattr(event, "reason", None))

    return Listener()


async def run(auth_path: str | Path, decider: AdSkipDecider, dry_run: bool = False,
              device_name: str = DEFAULT_DEVICE_NAME, max_backoff: float = 60.0) -> None:
    """Stay linked to the TV and skip ads until cancelled. Reconnects on its own."""
    YtLoungeApi, EventListener, State = _import_pyytlounge()
    auth = load_auth(auth_path)
    if auth is None:
        raise LoungeUnavailable("Not paired yet. Run: python -m autoskip pair")

    api_holder: dict = {}

    async def on_skip() -> None:
        log.info("Skip enabled -> %s", "would skip (dry run)" if dry_run else "skipping ad")
        if not dry_run:
            ok = await api_holder["api"].skip_ad()
            if not ok:
                log.warning("skip_ad command was not accepted")

    listener = _make_listener(EventListener, State, decider, on_skip)
    backoff = 1.0
    async with YtLoungeApi(device_name, listener) as api:
        api_holder["api"] = api
        api.load_auth_state(auth)
        while True:
            try:
                if not api.linked() or not await api.connect():
                    log.info("refreshing link token")
                    await api.refresh_auth()
                    save_auth(auth_path, api.store_auth_state())
                    if not await api.connect():
                        raise ConnectionError("TV not reachable (is it on with YouTube open?)")
                log.info("linked to %s, waiting for ads", api.screen_name or "TV")
                backoff = 1.0
                await api.subscribe()          # returns when the session drops
                log.info("session ended, reconnecting")
            except asyncio.CancelledError:
                raise
            except Exception as exc:  # noqa: BLE001 - keep the daemon alive
                log.warning("link error (%s). Retrying in %.0fs", exc, backoff)
                await asyncio.sleep(backoff)
                backoff = min(backoff * 2, max_backoff)
