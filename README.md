<h1>MoriviaTV <img src="assets/branding/morivia-symbol.png" alt="" height="52" align="right" /><br clear="right" /></h1>

A free, open-source media app built for the big screen, on Google TV, Android TV, Fire TV and Apple TV. Bring your own add-ons and sources. MoriviaTV turns them into a beautiful library with artwork, trailers, subtitles and your progress saved across every TV, all synced to one Morivia account. Native on every platform: Kotlin and Jetpack Compose on Android, Swift and SwiftUI on Apple TV. Licensed GPL-3.0.

## Install

Download the latest files from [Releases](https://github.com/OckePocke9/MoriviaTVApplication/releases):

- `MoriviaTV-v0.1.Android.apk` — for **Google TV**, **Android TV** and **Fire TV**. Install with **Downloader** or **adb**.
- `MoriviaTV-v0.1.Sideloadly.ipa` — for **Sideloadly**.
- `MoriviaTV-v0.1.Sideload.ipa` — for **Xcode**, **Apple Configurator** and other sideload tools.

The Apple TV files are unsigned (Apple TV HD / 4K, tvOS 17+). Your sideload tool signs them with your Apple ID during install.

## Build from source

```
git clone https://github.com/OckePocke9/MoriviaTVApplication.git
cd MoriviaTVApplication
./gradlew :app:assembleDebug
```

The Android app is built with Kotlin, Jetpack Compose, Media3 and mpv, and needs Android Studio, a JDK and the Android SDK. The Apple TV app is built with Swift and SwiftUI. It is compiled for free on GitHub Actions on every push, so no Mac is needed.

## Player

Two playback engines behind one set of Morivia controls:

- **Media3** — the standard engine on Android TV, Google TV and Fire TV, with hardware decoding, HDR and Dolby Vision.
- **mpv** — the second engine on Android, for files and codecs Media3 cannot handle. If a source fails before it starts, Morivia tries it again with mpv, then moves on to the next source. You can also switch engine from the controls.
- **AVPlayer** — the engine of the Apple TV app, with Morivia's own controls instead of the system player.

The controls show the title and episode, a progress bar in the profile's accent colour and round buttons for **subtitles**, **audio**, **speed**, **aspect**, **sources** and **episodes** (on Apple TV so far subtitles, audio and speed). On Android, holding a direction on the timeline moves in larger steps, with preview pictures from the film where the file allows it.

On Android, the player also matches the TV's refresh rate to the video, skips intros, recaps and credits with times from **IntroDB** and **AniSkip**, shows an Up next card before the next episode, suggests similar titles after a film, and opens a pause screen with the title's details after a few seconds of pause. Subtitles come from the video and from add-ons, drawn in the profile's own style, with a delay control to match them to the speech.

## Remote guide

| Button | During playback |
|---|---|
| OK / Play-Pause | Play or pause |
| Left / Right | Jump 10 seconds back or forward |
| Hold Left / Right on the timeline | Move 30 seconds at a time (Android) |
| Up / Down | Show the controls (Down moves to the buttons) |
| Rewind / Fast-forward | Jump 10 seconds (Android) |
| Audio / Subtitle key | Open that panel (Android remotes that have them) |
| Channel up / down | Next or previous channel in Live TV (Android) |
| Back / Menu | Close a panel → hide the controls → leave the player |

## Building

**Android TV / Google TV / Fire TV** needs a JDK (17 or later) and the Android SDK; Android Studio is the easiest way to get both. Copy `local.example.properties` to `local.properties` and fill in what you have: the Morivia account server, the tracking services' client IDs and, for release builds, your signing key. Every value is optional for a debug build; without the account values the app runs but cannot sign in. `local.properties` is ignored by git, so keys never reach the repository.

**Apple TV** is built by GitHub Actions on every push (`.github/workflows/appletv.yml`), which makes both unsigned `.ipa` files. To build on your own Mac you need Xcode with the tvOS platform and [XcodeGen](https://github.com/yonaskolb/XcodeGen):

```
xcodegen generate
xcodebuild -project MoriviaTV.xcodeproj -scheme MoriviaTV \
  -destination 'generic/platform=tvOS Simulator' build
```

The account server's address and key are passed at build time as `MORIVIA_ACCOUNT_URL` and `MORIVIA_ACCOUNT_KEY`; on GitHub they come from the repository secrets `MORIVIA_SUPABASE_URL` and `MORIVIA_SUPABASE_KEY`. Without them the app builds and runs, only without sign-in.

## Known limitations

- The Apple TV app is still being built. It does not yet have mpv, Up next, intro and credits skipping, Live TV, watch party or tracking.
- On Apple TV, torrent and Usenet sources play only through a debrid service; Android can also play torrents directly.
- Morivia ships with no add-ons or sources. You add your own and are responsible for them.

## License

[GNU General Public License v3.0](LICENSE)
