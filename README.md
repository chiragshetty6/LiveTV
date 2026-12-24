# ChiragShetty LiveTV

Android Studio project for phones and Android TV. The package is `com.chiragshety.livetv`. Version 1.3 uses version code 4. Open this directory with JDK 17 and Android SDK 34, or use the included Gradle 8.5 wrapper. The debug build uses a separate development key.

## GitHub Releases

1. Put the project contents at the root of the public repository `chiragshetty6/LiveTV`, including `.github` and `release-cert.pem`. The APK checks that exact repository.
2. In **Settings → Secrets and variables → Actions**, add the repository secret `TV_SIGNING_KEY` using the single line from the separate private signing file. Never commit, publish or share that file. The certificate in this project is public.
3. Run **Actions → Release LiveTV → Run workflow** on the default branch. It runs the tests, builds and signs the APK, verifies it and publishes `ChiragShettyLiveTV-4.apk` and `update.json` on the stable release `v1.3`. A tag matching `v<versionName>` also triggers the workflow.
4. For each later release, increase both `versionCode` and `versionName` in `app/build.gradle.kts`. Use numeric names such as `1.4`. Keep the same package, repository and signing key.

## Installation

The supplied 1.2 APK has a different signing certificate. Remove that build before installing 1.3 for the first time. Uninstalling removes its local app data.

On launch and every six hours while open, the app checks the latest release. It downloads a newer APK to private storage and verifies its size, SHA-256, package, version and signing certificate. Select **Install**, allow installs from this app if prompted, then confirm in Android. **Later** leaves playback available. An offline or missing release does not block the guide.

The guide loads external playlists and plays HTTPS HLS streams. Channel availability depends on the broadcaster and network.
