# autoskip-TV for Android

The same link mode as the Python version, as a phone app: no computer or Pi needed. Link your TV once, and the phone presses Skip on the TV's YouTube ads from then on, with the phone locked in your pocket. It doesn't need to be on the same Wi-Fi as the TV, since the link goes through YouTube's servers.

Android 10 or newer.

## Install

1. On your phone, download [autoskip-TV.apk](https://github.com/bluebricks7/autoskip-TV/releases/latest/download/autoskip-TV.apk) (no GitHub sign-in needed).
2. Open the downloaded file. Android asks you to allow installs from your browser or file manager the first time.
   - Samsung: if the install is blocked, turn off **Settings > Security and privacy > Auto Blocker** for the install, then turn it back on.

If you installed a test build before (from the Actions page), uninstall it first and link your TVs again. Android won't install over an app signed with a different key.

Releases are signed with a private key. To check a download, `apksigner verify --print-certs autoskip-TV.apk` should show this SHA-256 certificate digest:

```
e7069de72f1336b5188796e7ec53e74d7cfadca2cae7160d9815176b614d16e3
```

## Set up (once)

1. On the TV, open **YouTube > Settings > Link with TV code**.
2. In the app, type the code and tap **Link TV**. Allow notifications when asked.
3. Tap **Allow in background**.
4. Samsung and some other phones still close background apps: open the app's settings with **Open app settings**, tap **Battery**, choose **Unrestricted**.

## More than one TV

Tap **Add another TV** and link it the same way, with the code from that TV. The app asks what to call each TV; you can rename or unlink one from its row. All linked TVs are watched at the same time, and the app says which TV each skip was on. A TV that's off shows as not connected until it's turned on.

The app keeps a quiet notification while it's linked; Android requires one for apps that run in the background. You can hide it: long-press it and turn off **TV link**.

If a computer is also running `python -m autoskip run`, stop it, so the two don't both press Skip.

## YouTube on the phone itself (optional)

The app can also press Skip in the YouTube app on the phone. Android only allows this through Accessibility, so it's a separate switch, off until you turn it on:

1. In the app, tap **Turn on in Accessibility settings**, then **Installed apps > autoskip-TV**, and switch it on.
2. If Android says the setting is restricted (apps installed outside the Play Store get this): open the app's settings, tap **⋮** at the top right, choose **Allow restricted settings**, and try step 1 again.

It only receives events from the YouTube app and only presses its Skip button, at most 3 times per ad, 2 seconds apart. It recognises the button by its id, or by the English label "Skip", "Skip ad" or "Skip ads".

## How it works

- `lounge/LoungeClient.kt` is a small client for the interface YouTube's TV app uses with linked devices, ported from the parts of [pyytlounge](https://github.com/FabioGNR/pyytlounge) (MIT) the Python version uses. `lounge/SkipRunner.kt` keeps it linked and reconnects; `lounge/AdSkipDecider.kt` has the same rules as the Python version: press only when the TV says Skip is enabled, at most 3 times per ad, 2 seconds apart.
- `SkipService` runs it as a foreground service. It reconnects when the phone moves between Wi-Fi and mobile data, holds the processor awake for up to a minute while an ad plays, starts again after a restart, and checks in every 15 minutes in case Android paused it.
- The link is saved in the app's private storage and left out of backups, since it lets the holder control YouTube on the TV.

## Build

```bash
cd android
./gradlew testDebugUnitTest assembleDebug   # APK: app/build/outputs/apk/debug/app-debug.apk
```

The unit tests need no phone, TV or network.

## Release

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`.
2. On GitHub, publish a release with the tag `v` + that version, such as `v0.4.0`. The **Release** workflow builds and signs the APK and attaches it.

The key comes from two repository secrets, `RELEASE_KEYSTORE_BASE64` and `RELEASE_KEYSTORE_PASSWORD`. Keep a backup: without that key, nobody can update an installed app without uninstalling it.
