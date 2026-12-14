import unittest

from autoskip.ecp_detector import EcpAdDetector, PlayerState
from autoskip.roku import YOUTUBE_APP_ID


def player_xml(state="play", app=YOUTUBE_APP_ID, pos=6000, dur=15000):
    return (f'<player error="false" state="{state}"><plugin id="{app}" name="YouTube"/>'
            f"<position>{pos} ms</position><duration>{dur} ms</duration></player>")


class FakeRoku:
    def __init__(self, xml):
        self.xml = xml

    def media_player(self):
        return self.xml


class PlayerStateTest(unittest.TestCase):
    def test_parse(self):
        st = PlayerState.parse(player_xml())
        self.assertEqual((st.state, st.app_id, st.position_ms, st.duration_ms),
                         ("play", YOUTUBE_APP_ID, 6000, 15000))


class EcpAdDetectorTest(unittest.TestCase):
    def test_short_stream_past_skip_point_is_skipped_twice_max(self):
        roku = FakeRoku(player_xml())
        d = EcpAdDetector(roku)
        self.assertTrue(d.detect())
        self.assertTrue(d.detect())
        self.assertFalse(d.detect())

    def test_long_video_is_not_an_ad(self):
        self.assertFalse(EcpAdDetector(FakeRoku(player_xml(dur=600000))).detect())

    def test_before_skip_point(self):
        self.assertFalse(EcpAdDetector(FakeRoku(player_xml(pos=2000))).detect())

    def test_other_app(self):
        self.assertFalse(EcpAdDetector(FakeRoku(player_xml(app="12"))).detect())

    def test_bad_xml(self):
        self.assertFalse(EcpAdDetector(FakeRoku("<not xml")).detect())


if __name__ == "__main__":
    unittest.main()
