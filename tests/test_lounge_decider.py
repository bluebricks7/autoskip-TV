import os
import stat
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from autoskip import lounge
from autoskip.lounge import AdSkipDecider


class FakeClock:
    def __init__(self):
        self.t = 100.0

    def __call__(self):
        return self.t


class AdSkipDeciderTest(unittest.TestCase):
    def setUp(self):
        self.clock = FakeClock()
        self.d = AdSkipDecider(retry_seconds=2, max_attempts_per_ad=3, clock=self.clock)

    def test_no_press_until_skip_enabled(self):
        self.d.ad_started("ad1")
        self.assertFalse(self.d.should_skip(False))
        self.assertTrue(self.d.should_skip(True))

    def test_retry_spacing_and_cap(self):
        self.d.ad_started("ad1")
        self.assertTrue(self.d.should_skip(True))
        self.clock.t += 1
        self.assertFalse(self.d.should_skip(True))      # too soon
        self.clock.t += 1.5
        self.assertTrue(self.d.should_skip(True))       # retry 2
        self.clock.t += 3
        self.assertTrue(self.d.should_skip(True))       # retry 3
        self.clock.t += 3
        self.assertFalse(self.d.should_skip(True))      # capped

    def test_new_ad_resets_attempts(self):
        self.d.ad_started("ad1")
        for _ in range(3):
            self.d.should_skip(True)
            self.clock.t += 3
        self.assertFalse(self.d.should_skip(True))
        self.d.ad_started("ad2")
        self.assertTrue(self.d.should_skip(True))

    def test_ad_ended_resets(self):
        self.d.ad_started("ad1")
        for _ in range(3):
            self.d.should_skip(True)
            self.clock.t += 3
        self.d.ad_ended()
        self.assertTrue(self.d.should_skip(True))

    def test_skip_delay(self):
        d = AdSkipDecider(skip_delay_seconds=4, clock=self.clock)
        d.ad_started("ad1")
        self.assertFalse(d.should_skip(True))           # Skip just appeared
        self.clock.t += 3
        self.assertFalse(d.should_skip(True))
        self.clock.t += 1.5
        self.assertTrue(d.should_skip(True))


class AuthFileTest(unittest.TestCase):
    def test_round_trip_and_private(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "lounge_auth.json"
            self.assertFalse(lounge.is_paired(path))
            lounge.save_auth(path, {"screenId": "abc", "version": 0})
            self.assertEqual(lounge.load_auth(path)["screenId"], "abc")
            self.assertTrue(lounge.is_paired(path))
            if os.name == "posix":
                self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600)

    def test_corrupt_file_is_not_paired(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "lounge_auth.json"
            path.write_text("{not json")
            self.assertIsNone(lounge.load_auth(path))


class PairTest(unittest.IsolatedAsyncioTestCase):
    """pyytlounge raises on a refused code; users should get a plain message."""

    async def _pair_with_error(self, error):
        class FakeApi:
            def __init__(self, *args, **kwargs):
                pass

            async def __aenter__(self):
                return self

            async def __aexit__(self, *exc):
                pass

            async def pair(self, code):
                raise error

        with tempfile.TemporaryDirectory() as tmp, \
                mock.patch.object(lounge, "_import_pyytlounge", lambda: (FakeApi, None, None)):
            path = Path(tmp) / "lounge_auth.json"
            with self.assertRaises(lounge.LoungeUnavailable) as caught:
                await lounge.pair("123 456", path)
            self.assertFalse(path.exists())
        return str(caught.exception)

    async def test_refused_code(self):
        self.assertIn("expired", await self._pair_with_error(RuntimeError("404 text/html")))

    async def test_network_error(self):
        self.assertIn("Can't reach YouTube", await self._pair_with_error(OSError("no route")))


class ListenerTest(unittest.IsolatedAsyncioTestCase):
    """Drives the listener with stand-ins for pyytlounge's classes."""

    async def test_listener_skips_once_skip_is_enabled(self):
        from enum import Enum
        from types import SimpleNamespace as NS

        class State(Enum):
            Playing = 1
            Advertisement = 1081
            AdSkipped = 1082

        class EventListener:
            pass

        clock = FakeClock()
        decider = AdSkipDecider(clock=clock)
        presses = []

        async def on_skip():
            presses.append(clock.t)

        lst = lounge._make_listener(EventListener, State, decider, on_skip)
        await lst.ad_playing_changed(NS(ad_video_id="x", is_skippable=True, is_skip_enabled=False))
        await lst.ad_state_changed(NS(ad_state=State.Advertisement, is_skip_enabled=False))
        self.assertEqual(presses, [])
        clock.t += 5
        await lst.ad_state_changed(NS(ad_state=State.Advertisement, is_skip_enabled=True))
        self.assertEqual(len(presses), 1)
        await lst.ad_state_changed(NS(ad_state=State.AdSkipped, is_skip_enabled=False))
        await lst.now_playing_changed(NS(state=State.Playing))
        self.assertEqual(len(presses), 1)


if __name__ == "__main__":
    unittest.main()
