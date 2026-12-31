# Tsundoku for Android

The official Android app for [Tsundoku](https://github.com/tsundoku-shelf/tsundoku), the self-hosted
ebook, manga and comic server. Documentation: <https://tsundoku-shelf.github.io/tsundoku/>.

The app shows your server in [Android System WebView](https://developer.android.com/reference/android/webkit/WebView),
the web engine that is part of Android and updates through the Play Store. It works with **any** self-hosted
instance: on first start you enter your server address, the app checks `<server>/api/v1/health`, remembers the
address and opens your server. No browser is needed. It runs on **Android 7.0 (API 24) or newer**.

For Android 5 and 6, and for old devices without a current WebView, there is a second app, the [legacy app](#legacy-app).

Licensed under AGPL-3.0-only, see [LICENSE](LICENSE).

## Structure

The app has three flavors: `github` (APK on GitHub Releases), `play` (Google Play) and `legacy` (old devices).
Java sources are in `io/github/tsundoku_shelf/tsundoku/` below each `java/` folder.

- `app/src/main/` (all flavors): `SetupActivity` (native setup screen), `ServerStore` (server URL, bar colours),
  the shared parts of the two apps (`SystemBars`, `AppLinks`, `ExternalLinks`, `FileNames`, the load error view),
  the shelf drawing, layouts, themes (light/dark), strings (English, German), adaptive icon and the
  "Change server" static shortcut (`xml/shortcuts.xml`; long-press the app icon).
- `app/src/webview/` (`github`, `play`): `MainActivity` (the web view), `AppActionActivity` (links from the
  website), `Downloads`, `Speech` (reading aloud), `Http` (HttpURLConnection), the page script `assets/app-bridge.js` and the network
  security config. `app/src/webviewDebug/` replaces the latter in debug builds.
- `app/src/updater/` (`github`, `legacy`): the built-in updater and its screen.
- `app/src/legacy/`: `MainActivity` (GeckoView), `Gecko` (the engine's runtime), `Http` (requests through the
  engine), `Prompts` (dialogs, file picker), `Downloads`.
- `app/src/github/` and `app/src/play/`: shortcuts with "Check for updates", and the Play variant of `Updater`.
- `scripts/`: smoke tests of both apps on an emulator, see [Emulator tests](#emulator-tests).
- `.github/workflows/`: CI (debug builds, lint, emulator tests) and release (signed APKs + AAB).

Address handling: input is trimmed, `https://` is added when missing, path/query are dropped. Plain
`http://` is refused: the app disables cleartext traffic. Certificate authorities you installed in Android are
trusted too, for private servers.

## The app

- The app stays on your server. New windows and mail links open in another app; sign-in through an OpenID
  Connect provider happens in the app (https pages only; providers that refuse embedded web views, such as
  Google, do not work).
- It identifies itself with `TsundokuAndroid/<version>` at the end of the user agent. For servers that do not
  know this yet, its page script also marks the session as the Android app.
- Pinch zoom, the file picker, the reader's fullscreen mode and offline reading work as in the browser. Camera,
  microphone and location requests are refused.
- Debug builds allow remote debugging and accept `--es debugUrl http://10.0.2.2:<port>/` when started with
  `adb shell am start` (a server on the emulator's host).

## Legacy app

"Tsundoku Legacy" is for devices whose browser is too old or missing for the normal app, for example the Amazon
Fire HD 10 (2017, Android 5.1). It runs on **Android 5.0 (API 21) or newer** and installs beside the normal app
(application id `io.github.tsundoku_shelf.tsundoku.legacy`). Instead of the system's WebView it shows your
server with a bundled browser engine, [GeckoView](https://geckoview.dev/). The engine also makes its requests
(server check, updates) with its own root certificates, so servers with Let's Encrypt certificates work although
Android 5 does not trust them itself.

**The engine is frozen at GeckoView 144**, the last version for Android 5. It gets **no security updates**, so use
the legacy app only for your own Tsundoku server. On Android 8 or newer with a current browser, use the normal app.

- The app stays on your server; new windows and mail links open in another app. Sign-in through an OpenID Connect
  provider works (https pages only).
- It identifies itself with `TsundokuLegacy/<version>` in the user agent; the server's web app needs to know this
  token to report bar colours and to offer "Change server" and "Check for updates" in its settings.
- Downloads are saved to the app's own folder (`Android/data/io.github.tsundoku_shelf.tsundoku.legacy/files/Download`).
- The release APK `tsundoku_X.Y.Z_legacy_android.apk` (stable name `tsundoku_legacy_android.apk`) is built for 32-bit
  ARM (`armeabi-v7a`), which also runs on most 64-bit ARM devices (not on 64-bit-only ones; use the normal app there). It updates itself like the normal APK. It is not
  on Google Play.

Build:

```sh
./gradlew assembleLegacyDebug                      # armeabi-v7a
./gradlew assembleLegacyDebug -PlegacyAbi=x86_64   # for an emulator
./gradlew lintLegacyDebug
```

GeckoView comes from `https://maven.mozilla.org/maven2`. Debug builds allow remote debugging and accept
`--es debugUrl http://10.0.2.2:<port>/` when started with `adb shell am start` (a server on the emulator's host).

## System bar colours

The status and navigation bar follow the page: the app's script (`assets/app-bridge.js`, added only to pages of
your server) watches `<meta name="theme-color">` and reports the colour to the app, which applies it at once, sets
dark or light icons and remembers it per light and dark phone mode for the next start. On a sign-in page of
another site the bars keep the last colours. In the reader's fullscreen mode the bars are hidden.

Older servers additionally send `intent://bar?light=RRGGBB&dark=RRGGBB` links. The app ignores them when its
script works; the legacy app applies them.

## Passkeys

With a current WebView, passkeys work in the app as in a browser. Android allows this only if the server vouches
for the app, see [Digital Asset Links](#digital-asset-links-passkeys); it needs a Tsundoku server with this
support.

## Reading aloud

Android System WebView has no speech synthesis (`window.speechSynthesis`), so the app's script provides that
part of the Web Speech API with Android's text to speech: with a Tsundoku server that can read aloud, the voices
of the phone can be chosen as in a browser. Which voices there are depends on the text to speech engine set in
Android's settings (some need a connection, and send the text to their provider). Text to speech starts only when
the page asks for voices or speaks. As in Chrome on Android, `pause()` and `resume()` do nothing. The legacy app
does not have this.

## In-app actions

Tsundoku's settings (Android app) offer "Change server" and "Check for updates" next to the launcher shortcuts
(needs a Tsundoku server with this support). The web app navigates to

    intent://app/server#Intent;scheme=tsundoku;package=io.github.tsundoku_shelf.tsundoku;end
    intent://app/update#Intent;scheme=tsundoku;package=io.github.tsundoku_shelf.tsundoku;end

The app handles these itself (only from pages of your server) and opens the setup screen or the update screen (on
Google Play: the store page).

The Tsundoku website's "Open in app" button uses

    intent://app/connect?server=<url-encoded origin>#Intent;scheme=tsundoku;package=io.github.tsundoku_shelf.tsundoku;end

which reaches `AppActionActivity` and opens the setup screen with that server address prefilled (e.g.
`https%3A%2F%2Fbooks.example.com`). It never switches servers by itself: the user confirms with Connect, and the
usual server check runs. An address that is not a valid HTTPS server address is ignored; if it equals the current
server, the app simply opens. Any app can send these intents; they only open the app's own screens.

## Downloads

Files from your server are fetched by Android's download manager (with your sign-in) and saved to the public
Downloads folder; before Android 10 to the app's own folder (`Android/data/io.github.tsundoku_shelf.tsundoku/files/Download`).
Files the page creates itself, such as the recovery codes, are saved by the app (up to 1 MB). The download
manager is a system component: it does not trust certificate authorities you installed yourself, so downloads
from such a server may fail. Downloads from other sites open in your browser.

## Updates

The APK from GitHub Releases checks for updates itself: at most once a day when the app starts, and on
demand with the "Check for updates" shortcut (long-press the app icon) or from Tsundoku's settings (Android app). It downloads the new APK, verifies
it against `SHA256SUMS` and installs it through Android's package installer (you may have to allow
installing from this app once). The Google Play version has no updater and updates through Play.

## Build

Requirements: JDK 17 or newer and the Android SDK (platform 36). Then:

```sh
./gradlew assembleGithubDebug   # app/build/outputs/apk/github/debug/app-github-debug.apk (with updater)
./gradlew assemblePlayDebug     # app/build/outputs/apk/play/debug/app-play-debug.apk (without updater)
./gradlew lintGithubDebug lintPlayDebug
node --test scripts/app-bridge-speech-test.mjs   # the page script's speech synthesis (Node 20 or newer)
```

Version and code come from Gradle properties (defaults `0.0.0-dev` / `1`):

```sh
./gradlew assembleGithubRelease bundlePlayRelease -PversionName=1.0.0 -PversionCode=10000
```

CI computes `versionCode = major*10000 + minor*100 + patch` from the tag. For pre-release tags
(`v1.2.0-rc.1`) the base version is used, so Play needs a bumped tag for the final upload.

## Emulator tests

CI runs both on a runner with KVM; locally you need `ANDROID_HOME` (with cmdline-tools), KVM, docker, curl,
python3 and port 8080 free (the test of the normal app also Node 20.10 or newer and port 9222). Screenshots and logs go to the results folder.

```sh
scripts/webview-emulator-test.sh app/build/outputs/apk/github/debug/app-github-debug.apk   # API 36
scripts/legacy-emulator-test.sh app/build/outputs/apk/legacy/debug/app-legacy-debug.apk    # API 22, x86_64 build
```

The test of the normal app checks the setup screen, the server check over TLS, the web app of a local server,
reading aloud with the phone's voices (`scripts/webview-speech-test.mjs`), and
that the system bars have the colour of the page in light and dark mode. Shared functions are in
`scripts/emulator-lib.sh`.

## Digital Asset Links (passkeys)

Every Tsundoku server serves `/.well-known/assetlinks.json` for package `io.github.tsundoku_shelf.tsundoku`, with
SHA-256 signing certificate fingerprints from its built-in list in `internal/server/assetlinks.go` of the
[main repository](https://github.com/tsundoku-shelf/tsundoku). For passkeys in the app, Android checks the
relation `delegate_permission/common.get_login_creds` there (`handle_all_urls` is for app versions 1.x, which ran
in the browser). The list needs **both**:

1. the fingerprint of the upload key (used for the APKs attached to GitHub releases), and
2. the fingerprint of the Google Play app signing key (Play Console, App integrity), once the app is on Play.

The app declares no `asset_statements` in the manifest because the site varies per instance. Without a matching
entry everything but passkeys works.

The package name `io.github.tsundoku_shelf.tsundoku` is permanent: it is baked into every server's
assetlinks response and into the Play listing.

## Signing and releases

Create the upload keystore once and keep it safe (losing it means a new key and new fingerprints):

```sh
keytool -genkeypair -v -keystore tsundoku-upload.jks -keyalg RSA -keysize 4096 -validity 10000 -alias upload
keytool -list -v -keystore tsundoku-upload.jks -alias upload   # shows the SHA-256 fingerprint
base64 -w0 tsundoku-upload.jks                                   # value for the secret below
```

Repository secrets used by `.github/workflows/release.yml`:

| Secret | Content |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | base64 of the keystore |
| `ANDROID_KEYSTORE_PASSWORD` | keystore password |
| `ANDROID_KEY_ALIAS` | `upload` |
| `ANDROID_KEY_PASSWORD` | key password |

Before tagging, rename the "Unreleased" heading in `CHANGELOG.md` to the version (`## X.Y.Z`). The release job
copies that section into the release notes (the update dialog shows it) and fails if it is missing; a
pre-release tag such as `v1.2.0-rc.1` uses the `1.2.0-rc.1` section or else the `1.2.0` one.

Pushing a tag `vX.Y.Z` builds `tsundoku_X.Y.Z_android.apk`, `tsundoku_X.Y.Z_legacy_android.apk` and the `.aab`, writes `SHA256SUMS` and creates the
GitHub release. If `ANDROID_KEYSTORE_BASE64` is empty the build is skipped with a notice and the release
is created without files. The release build reads the signing config from `ANDROID_KEYSTORE_PATH`,
`ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`; without them it stays unsigned.

### Google Play

Upload the `.aab` manually in the Play Console (use Play App Signing). After the first upload, copy the
app signing certificate fingerprint from App integrity into the server's assetlinks list.
