# Releasing

Every release keeps the repository in step with the apps. Before a release is published, `README.md`, the repository's About text and topics, `.github/release-notes.md` and the files in `docs/` are checked and updated so they describe exactly what the released apps do, and the file names in them match the version.

A release is published only after the owner has approved it. Until then nothing is released.

1. Pick the commit to release. It does not have to be the newest one on `main`: a release can be built from any commit or tag. Check that the **Android TV app** and **Apple TV app** runs for that commit are green.
2. Update `README.md`, the About text, `.github/release-notes.md` and `docs/` on `main` so they match this release (the notes are always taken from `main`).
3. Build the signed Android TV APK locally from the same Android TV code (`./gradlew assembleRelease`, signing values in `local.properties`) and name it `MoriviaTV-v<version>.Android.apk`.
4. In GitHub Actions, run **Prepare release (draft)** with the version (for example `0.1`) and the commit. It builds both Apple TV files from that commit and creates a draft release `v<version>`, titled `Morivia v<version>`, with `MoriviaTV-v<version>.Sideloadly.ipa`, `MoriviaTV-v<version>.Sideload.ipa` and the notes. The tag is only created when the draft is published.
5. Attach `MoriviaTV-v<version>.Android.apk` to the draft and check the three files and the notes.
6. With the owner's approval, publish the draft. Every release gets its own tag, `v<version>` (for example `v0.1`), which GitHub creates on the chosen commit when the draft is published. Tick **Set as the latest release** and leave **Set as a pre-release** unticked: every release is a full release and becomes the **Latest** one.

The Android TV app's update check reads this repository's releases: it skips drafts and pre-releases, reads the version from tags like `v0.2`, and downloads the `.apk` from the newest one. Every Android TV release must therefore be signed with the same key, or installed apps cannot update.
