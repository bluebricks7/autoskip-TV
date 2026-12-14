# Next steps

In order. Each step is small enough for one evening.

1. **Test link mode on a real TV.** Pair, run `--dry-run -v`, play videos with skippable, unskippable and back-to-back ads. Confirm the log shows "Skip enabled" at the right moment, then run live. This is the only thing the code can't prove on its own.
2. **Run it on a Pi as a service.** Copy `autoskip.service`, enable it, reboot, and check `journalctl -u autoskip -f` the next day. Watch for reconnects after the TV sleeps overnight.
3. **Decide on ECP mode.** Run `python -m autoskip probe` once during an ad on a Roku TV. If `duration_ms` doesn't drop to the ad's length, remove ECP mode, since link mode covers the no-camera case.
4. **Tag v0.2.0 and write a release note.** Add a short demo GIF to the README (phone video of an ad being skipped).
5. **Optional mute during unskippable ads** (`[link].mute_unskippable`), using the volume command the protocol already supports.
6. **Support more than one TV** (a list of paired screens in `lounge_auth.json`).
7. **Camera mode: auto-calibration**, so the Skip button is found without cropping templates by hand.
8. **Package it** (`pyproject.toml`, `pipx install autoskip-tv`) and a Docker image for NAS users.

Ideas parked for later: Android TV Accessibility Service build; a small web page showing status and last skips.
