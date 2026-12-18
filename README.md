<h1>MoriviaTV <img src="assets/branding/morivia-symbol.png" alt="" height="52" align="right" /><br clear="right" /></h1>

A free, open-source TV app from Morivia, for Google TV, Android TV, Fire TV and Apple TV. You choose the add-ons and sources, and MoriviaTV gathers them into one library with posters, trailers and subtitles, while your Morivia account keeps your progress the same on every TV. Each platform has its own native app: Kotlin and Jetpack Compose on Android TV, Swift and SwiftUI on Apple TV. Licensed GPL-3.0.

## Install

Download the latest files from [Releases](https://github.com/OckePocke9/MoriviaTVApplication/releases):

- `MoriviaTV-v0.1.Android.apk`: the app for **Google TV**, **Android TV** and **Fire TV**, installed with **Downloader** or **adb**.
- `MoriviaTV-v0.1.Sideloadly.ipa`: the Apple TV app for **Sideloadly**.
- `MoriviaTV-v0.1.Sideload.ipa`: the Apple TV app for **Xcode**, **Apple Configurator** and other sideload tools.

The Apple TV files are not signed and run on Apple TV HD and Apple TV 4K with tvOS 17 or newer. The sideload tool signs them with your own Apple ID while it installs them.

## Build from source

```
git clone https://github.com/OckePocke9/MoriviaTVApplication.git
cd MoriviaTVApplication
./gradlew :app:assembleDebug
```

The Android TV app is written in Kotlin with Jetpack Compose and plays through Media3 and mpv. You need Android Studio, a JDK and the Android SDK. The Apple TV app is written in Swift with SwiftUI, and GitHub Actions compiles it for free after every push, so you do not need a Mac.

## Player

MoriviaTV has its own controls, and the engine underneath depends on the device and the file:

- **Media3** — the first choice on Android TV, Google TV and Fire TV. It decodes in hardware and plays HDR and Dolby Vision.
- **mpv** — the backup on Android TV, for files and codecs Media3 cannot play. When a source does not start, MoriviaTV tries it again in mpv and then goes on to the next source. The engine can also be changed by hand in the controls.
- **AVPlayer** — the engine on Apple TV, shown with MoriviaTV's controls in place of Apple's player.

The controls show the title and episode, a progress bar in the color of your profile, and round buttons for **subtitles**, **audio**, **speed**, **aspect**, **sources** and **episodes**. On Apple TV, subtitles, audio and speed are there so far. On Android TV, holding a direction on the timeline makes bigger jumps and shows preview pictures from the video when the file has them.

The Android TV player also sets the TV to the frame rate of the video and skips intros, recaps and credits using times from **IntroDB** and **AniSkip**. Before an episode ends it shows the next one, after a film it suggests similar titles, and after a few seconds of pause it shows the title's details. Subtitles can come from the video or from add-ons, are drawn in your profile's style, and have a delay setting to line them up with the speech.

## Remote guide

| Button | During playback |
|---|---|
| OK / Play-Pause | Pauses or resumes |
| Left / Right | Goes 10 seconds back or forward |
| Hold Left / Right on the timeline | Moves 30 seconds per step (Android TV) |
| Up / Down | Brings up the controls (Down goes to the buttons) |
| Rewind / Fast-forward | Goes 10 seconds back or forward (Android TV) |
| Audio / Subtitle key | Opens that panel (on Android TV remotes with those keys) |
| Channel up / down | Changes channel in Live TV (Android TV) |
| Back / Menu | Closes the open panel, then the controls, then the player |

## Building

**Android TV / Google TV / Fire TV** needs a JDK (17 or newer) and the Android SDK, and Android Studio installs both. Copy `local.example.properties` to `local.properties` and add the values you have: the Morivia account server, client IDs for the tracking services and, for a release build, your signing key. A debug build works with none of them, but without the account values you cannot sign in. Git ignores `local.properties`, so your keys stay out of the repository.

**Apple TV** is built by GitHub Actions after every push (`.github/workflows/appletv.yml`), and each run produces both unsigned `.ipa` files. On your own Mac you need Xcode with the tvOS platform and [XcodeGen](https://github.com/yonaskolb/XcodeGen):

```
xcodegen generate
xcodebuild -project MoriviaTV.xcodeproj -scheme MoriviaTV \
  -destination 'generic/platform=tvOS Simulator' build
```

The address and key of the account server are build settings, `MORIVIA_ACCOUNT_URL` and `MORIVIA_ACCOUNT_KEY`. On GitHub they come from the repository secrets `MORIVIA_SUPABASE_URL` and `MORIVIA_SUPABASE_KEY`. Without them the app still builds and runs, just without sign-in.

## Known limitations

- The Apple TV app is still being made. mpv, the next-episode card, skipping of intros and credits, Live TV, watch party and tracking are not in it yet.
- On Apple TV, torrent and Usenet sources only play through a debrid service. The Android TV app can also play torrents directly.
- MoriviaTV comes with no add-ons or sources. The ones you add are your own choice and your own responsibility.
