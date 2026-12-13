# Dotplay Companion

**Dot down what you play, on your Android handheld.**

Dotplay Companion sends your playtime from an Android device to your [Dotplay](https://dotplayapp.com) profile:
games you start in the **Cocoon** launcher, emulators, Android games, and apps that are really one game
(a Switch 2 emulator, a PC recomp like Ship of Harkinian). Made for the **AYN Thor**, works on any Android 8+ device.

**Website:** [dotplayapp.com](https://dotplayapp.com) · [About the companion](https://dotplayapp.com/companion) ·
[Playtime tracking on the AYN Thor](https://dotplayapp.com/ayn-thor) · [About Dotplay](https://dotplayapp.com/about)

## Install (Obtainium)

1. Install [Obtainium](https://github.com/ImranR98/Obtainium) on your device.
2. **Add App** → paste `https://github.com/yasuperu/dotplay-companion` → **Add** → **Install**.

Obtainium keeps the app up to date from the releases of this repository. You can also download the APK
from [Releases](https://github.com/yasuperu/dotplay-companion/releases) yourself.

## Set up (about a minute)

Open the app and follow the steps:

1. **Link your account.** The app shows a code like `K7Q-4ZP`. Tap *Open the website*, sign in to Dotplay
   and press **Link**. No keys or URLs to copy.
2. **Usage access.** Android only shares how long an app was on screen with this permission. Nothing else is read.
3. **Cocoon folder.** Pick the `Cocoon` folder on internal storage. The app reads which game Cocoon started and counts
   the time the emulator was on screen.
4. **Extras (optional).** Android games to track, and apps that count as a specific game.
5. **Done.** The app syncs in the background (every 3 hours by default) and whenever you open it.

## Battery

Background sync is light: Android wakes the app for a few seconds to read the screen-time list it keeps anyway, and
batches that with other apps' background work. It only runs with a network connection and not when the battery is low,
and when nothing changed since the last sync, nothing is sent at all. Choose *Every hour*, *Every 3 hours* (default),
*Twice a day* or *Only when I open the app* under **Home → Background sync**. Android keeps detailed usage for about a
week, so even "only when I open the app" loses nothing as long as you open it once a week.

On dual-screen handhelds (AYN Thor) the second screen shows your week while the app is open.

## How playtime is measured

- **Cocoon games:** Cocoon writes every game start to `Cocoon/launch_debug.log` (title, system folder, emulator).
  The time that emulator is in the foreground (Android usage stats) is credited to the game Cocoon last started in it.
- **Android games and "apps as games":** foreground time of the apps you choose.
- **Nintendo Switch (coming soon, debug builds only):** Play Protect blocks installing an app from outside the
  Play Store that has an accessibility service, so release builds leave this out for now. In a debug build: turn on *Switch reading* (an accessibility service limited to the Nintendo Store
  app). While you look at *Play activity → Past week* it reads each game's minutes per day; on a game's own screen
  under *All* it reads the lifetime total ("80 hours or more"), first and last played and days played, which Dotplay
  spreads over those days as an estimate. Demos are skipped unless you choose *Demos: counted*. It only works in the Nintendo Store app, taps through Play activity only after you tap Update, and never types
  or looks at any other app. On Android 13+ a sideloaded app needs *App info → ⋮ → Allow restricted settings* first.
- **History:** Android keeps detailed usage for about a week, so tracking starts when you install the app.
  Older Cocoon history can be imported from a play-history file (*Home → Import a play-history file*).
- Sending is idempotent (minutes per day), so syncing more often never counts time twice.

## Privacy

The app only sends game titles, systems and minutes per day to your Dotplay account, over HTTPS.
See the [Dotplay privacy statement](https://dotplayapp.com/privacy).

## Support

Dotplay and this app are a free passion project, without ads or paid features. If you enjoy them, you can
[buy me a coffee on Ko-fi](https://ko-fi.com/yasuperu): it helps keep the domain and hosting going. Entirely optional;
using it and telling others about it means just as much.

## Build it yourself

```bash
gradle assembleDebug      # JDK 17, Android SDK 35
```

Release builds are signed in GitHub Actions when a `v*` tag is pushed (secrets `KEYSTORE_BASE64`,
`KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`).

Fonts: [Space Grotesk](https://fonts.google.com/specimen/Space+Grotesk), [Inter](https://fonts.google.com/specimen/Inter) and [Doto](https://fonts.google.com/specimen/Doto), SIL Open Font License (see `FONT_LICENSE_OFL.txt`).
