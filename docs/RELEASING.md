# Releasing

A release is published only after the owner has approved it. Until then nothing is released.

1. Make sure `main` holds the final code of both apps and that the latest **Android TV app** and **Apple TV app** runs are green.
2. Set the version: `versionName` in `app/build.gradle.kts` and `MARKETING_VERSION` in `project.yml` (the same number), and update `.github/release-notes.md`.
3. Build the signed Android APK locally (`./gradlew assembleRelease`, signing values in `local.properties`) and name it `Morivia-v<version>-AndroidTV.apk`.
4. In GitHub Actions, run **Prepare release (draft)**. It builds both Apple TV files and creates a draft release `v<version>`, titled `Morivia v<version>`, with them (`Morivia-v<version>-AppleTV-Sideloadly.ipa` and `Morivia-v<version>-AppleTV-Sideload.ipa`) and the notes.
5. Attach `Morivia-v<version>-AndroidTV.apk` to the draft and check the three files and the notes.
6. With the owner's approval, publish the draft and mark it as **Latest release**.

The Android app's update check reads this repository's releases: it skips drafts and pre-releases, reads the version from tags like `v0.2`, and downloads the `.apk` from the newest one. Every Android release must therefore be signed with the same key, or installed apps cannot update.
