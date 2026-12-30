# WearTube

A standalone YouTube client for Wear OS. Runs entirely on the watch — no phone
app, no companion, no bridge.

Built for Galaxy Watch Ultra / Ultra 2, and sized to work on any round or square
Wear OS display.

## Features

- **Your real feed** — sign in with a TV-style device code (you type a short code
  on your phone; the watch never sees your password) and Home shows your actual
  YouTube recommendations and subscriptions. Signed out, it builds a feed from
  channels you follow locally.
- **Search** with the watch keyboard or voice, plus suggestions
- **Channels** — browse uploads, subscribe/unsubscribe (syncs to your account)
- **Playlists** — your account's playlists, plus Play All queueing
- **Player** — quality picker (144p–480p), speed control, ±10s, tap-to-seek,
  rotating bezel for volume, audio-only mode
- **Background audio** — keeps playing when you leave the app, with a chip on the
  watch face and full system media controls
- **Mini player** — persistent play/pause pill on every screen
- **Comments**, autoplay-next, Watch Later, history and resume positions

## New Features

- Seperate **"For You"** video list by **holding the search button**.
- Ability to close a video, by holding it and pressing close.
- Being able to play video's with non standard aspect ratio's.
- In video settings menu to change the screen brightness, language, speed (which was a seperate button + Ability to remove the speed setting all together if you don't use it). 
- Chronologically listed subscription videos.
- Fixed Private playlists

## Install

Many ways for installing. 

K-share
Wearload
Geminiman WearOs Manager
etc...

Or trough adb on PC: 
Wear OS doesn't have a sideload UI, so install over adb:

```bash
adb connect <watch-ip>:<port>
adb install WearTube.apk
```

Enable **Settings → Developer options → Wireless debugging** on the watch first
and read the IP/port from that screen. The port changes whenever the watch
sleeps.

## Building

```bash
gradle assembleRelease
```

Requires the Android command-line tools with `platforms;android-37.1`. A signing
keystore is generated automatically on first release build and is never
committed — back it up if you intend to publish updates.

## How it works

WearTube talks to YouTube's InnerTube endpoints directly and plays streams with
Media3/ExoPlayer. Two details do most of the heavy lifting:

- **Player clients are data.** `config/clients.json` lists the InnerTube
  clients to try (VisionOS first, with a visitor id). The app fetches this file
  from the repository it was built from, so a client change needs no reinstall.
  A daily workflow refreshes the VisionOS values from NewPipeExtractor. This cannot fix protocol changes
  (SABR, mandatory PO tokens); those need new code.
- **Byte budgets** only apply to the fallback clients; VisionOS URLs are used
  for the whole video, keeping player requests to a minimum.
- **Audio language.** The original track plays by default; other languages are
  in the player menu (the button next to the quality).

## Building on GitHub

Run the *Build APK* workflow in your fork and download the `WearTube-apk`
artifact. To keep the same signature between builds, store your keystore
(store/key password `android`, alias `weartube`) base64-encoded in the
`KEYSTORE_BASE64` repository secret.

## Notes

This is an unofficial client and is not affiliated with, endorsed by, or
supported by YouTube or Google. It is provided for personal use.

## License

MIT — see [LICENSE](LICENSE).
