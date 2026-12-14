import tempfile
import unittest
from pathlib import Path

from autoskip import lounge, main


class ConfigTest(unittest.TestCase):
    def test_link_mode_needs_no_config_file(self):
        cfg = main.load_config("/nonexistent/config.toml", required=False)
        self.assertEqual(cfg["link"]["auth_file"], "lounge_auth.json")
        self.assertEqual(cfg["roku"]["skip_keys"], ["Select"])

    def test_missing_required_config_exits(self):
        with self.assertRaises(SystemExit):
            main.load_config("/nonexistent/config.toml", required=True)

    def test_roku_modes_need_host(self):
        cfg = main.load_config("/nonexistent/config.toml", required=False)
        with self.assertRaises(SystemExit):
            main.require_roku_host(cfg)

    def test_example_config_parses(self):
        cfg = main.load_config(str(Path(__file__).parent.parent / "config.example.toml"))
        self.assertEqual(main.require_roku_host(cfg), "192.168.1.50")
        self.assertEqual(cfg["mode"]["detection"], "auto")

    def test_auto_picks_link_only_when_paired(self):
        with tempfile.TemporaryDirectory() as tmp:
            cfg = main.load_config("/nonexistent", required=False)
            cfg["link"]["auth_file"] = str(Path(tmp) / "auth.json")
            self.assertEqual(main.resolve_mode("auto", cfg), "auto")
            lounge.save_auth(cfg["link"]["auth_file"], {"screenId": "s"})
            self.assertEqual(main.resolve_mode("auto", cfg), "link")
            self.assertEqual(main.resolve_mode("camera", cfg), "camera")


if __name__ == "__main__":
    unittest.main()
