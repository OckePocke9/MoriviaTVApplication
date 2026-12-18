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
