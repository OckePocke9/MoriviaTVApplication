<h1>Morivia <img src="assets/branding/morivia-symbol.png" alt="" height="52" align="right" /><br clear="right" /></h1>

Morivia is a TV app for watching films and series from the sources you choose, on **Android TV / Google TV / Fire TV** and **Apple TV**. It is made for a remote: every screen works with the arrow keys, OK and Back, and focus always lands where you expect it.

> **Status:** in development. There is no release to install yet. A release with the Android TV APK and the Apple TV files will be published once both apps are ready.

## Features

- **Your sources, your choice.** Morivia ships with no add-ons and no channels. You add the catalogs, sources, plugins, media servers and Live TV playlists you want, and you are responsible for them.
- **One account, every TV.** Sign in once with a QR code. Profiles, add-ons, settings, library and Continue Watching follow you to every TV signed in to the same account.
- **Profiles for everyone.** Up to six profiles, each with its own theme, PIN, library, history and tracking accounts.
- **Home, Search and Discover.** A rotating hero, Continue Watching with Next Up, catalog rows and collections, search with voice, and Discover by type, genre, year and source.
- **Rich title pages.** Ratings from several sites, seasons and episodes, trailers, cast and crew, More like this, collections and comments.
- **Two players.** Morivia's own player (Media3) and MPV, with Dolby Vision, HDR, frame-rate matching, subtitle styling and sync, and skip intro/credits. If a source fails before it starts, the next one is tried.
- **Tracking.** Trakt, Simkl and MDBList for library, watchlists and watched history.
- **Private by design.** No ads and no tracking of its own.
- **47 languages.**

## Install

Once released, the apps are published under [Releases](https://github.com/OckePocke9/MoriviaTVApplications/releases/latest).

### Android TV / Google TV / Fire TV

1. Download `MoriviaTV-v<version>.Android.apk` from the latest release.
2. Install it on the TV, for example with the Downloader app or by sending the file from your phone. Allow installs from unknown sources when the TV asks.

Morivia checks this repository for new versions and can update itself.

### Apple TV

1. Download `MoriviaTV-v<version>.Sideloadly.ipa` (bundle id `com.morivia.tv`) or `MoriviaTV-v<version>.Sideload.ipa` (bundle id `com.morivia.tv.dev`, can be installed next to the other one).
2. Install it with a sideloading tool such as Sideloadly, signed with your own Apple ID. With a free Apple ID the app has to be re-signed every 7 days.

## Repository layout

Both apps live side by side at the root of this repository.

| Path | What it is |
|---|---|
| `app/`, `build.gradle.kts`, `settings.gradle.kts`, `gradle/` | Android TV / Google TV app (Kotlin, Jetpack Compose) |
| `native/dovi/` | Dolby Vision helper library (Rust) used by the Android app |
| `tools/` | Data tools for the Android app |
| `Morivia/`, `project.yml` | Apple TV app (Swift, SwiftUI, tvOS 17 and later) |
| `scripts/` | Apple TV build helpers |
| `docs/` | Spec, plugin guide and the Apple TV plan |
| `.github/workflows/` | GitHub Actions: Android checks, Apple TV builds, release drafts |

## Building

### Android TV / Google TV

1. Copy `local.example.properties` to `local.properties` and fill in your own values. `local.properties` is ignored by git and must never be committed.
2. Build with Gradle:

   ```sh
   ./gradlew assembleRelease
   ```

Requires Android 7.0 (API 24) or later on the TV. Every push to `main` also runs the unit tests and a debug build on GitHub Actions (`.github/workflows/android.yml`).

### Apple TV

The Apple TV app is built by GitHub Actions on GitHub's macOS runners (`.github/workflows/appletv.yml`). Every push to `main` builds two unsigned files, kept as downloads on the workflow run:

- `MoriviaTV-v<version>.Sideload.ipa` with bundle id `com.morivia.tv.dev`
- `MoriviaTV-v<version>.Sideloadly.ipa` with bundle id `com.morivia.tv`

Releases use the same names. Both are unsigned: the sideloading tool signs them with your own Apple ID. To build on a Mac yourself, install [XcodeGen](https://github.com/yonaskolb/XcodeGen), run `xcodegen generate` and open `MoriviaTV.xcodeproj`.

### Releases

How a release is prepared is described in [docs/RELEASING.md](docs/RELEASING.md).

## Reporting a problem

Open an [issue](https://github.com/OckePocke9/MoriviaTVApplications/issues/new/choose) and say which platform and app version you use. Please leave out account details and add-on addresses that contain personal keys.

## Website

[morivia.app](https://morivia.app)

## Credits

Morivia is built on open-source software, listed in the app under Settings → About → Licences and credits. It uses the TMDB API but is not endorsed or certified by TMDB.

## License

[GPL-3.0](LICENSE)
