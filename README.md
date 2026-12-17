# Morivia TV

Morivia is a TV app for watching films and series from the sources you choose, on **Android TV / Google TV** and **Apple TV**. It is made for a remote: every screen works with the arrow keys, OK and Back, and focus always lands where you expect it.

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
| `.github/workflows/` | GitHub Actions builds |

## Building

### Android TV / Google TV

1. Copy `local.example.properties` to `local.properties` and fill in your own values. `local.properties` is ignored by git and must never be committed.
2. Build with Gradle:

   ```sh
   ./gradlew assembleRelease
   ```

Requires Android 7.0 (API 24) or later on the TV.

### Apple TV

The Apple TV app is built by GitHub Actions on GitHub's macOS runners (`.github/workflows/appletv.yml`). Every push to `main` builds two unsigned files, kept as downloads on the workflow run:

- `MoriviaTV-V<version>.Sideload.ipa` with bundle id `com.morivia.tv.dev`
- `MoriviaTV-V<version>.Sideloadly.ipa` with bundle id `com.morivia.tv`

Both are unsigned: the sideloading tool signs them with your own Apple ID. To build on a Mac yourself, install [XcodeGen](https://github.com/yonaskolb/XcodeGen), run `xcodegen generate` and open `MoriviaTV.xcodeproj`.

## Website

[morivia.app](https://morivia.app)

## Credits

Morivia is built on open-source software, listed in the app under Settings → About → Licences and credits. It uses the TMDB API but is not endorsed or certified by TMDB.

## License

[GPL-3.0](LICENSE)
