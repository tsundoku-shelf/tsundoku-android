# Changelog

## Unreleased

- New volumes of a series that Tsundoku saves offline by itself wait for Wi-Fi unless you allow mobile data (needs a Tsundoku server with this feature). For this the app may now see the kind of connection; Android does not ask for it.

## 2.1.0

- Your phone's own voices can be chosen for reading aloud (needs a Tsundoku server that can read aloud).

## 2.0.0

- Tsundoku is now a real app with its own web view (Android System WebView). No browser is needed any more.
- The status and navigation bar follow the theme and light/dark mode at once; the app no longer reopens the page for it.
- Please note: you need to sign in again once, and books saved for offline reading must be saved again (both were stored in the browser).
- Passkeys need a Tsundoku server with support for them.
- Downloads go to the phone's Downloads folder (before Android 10: the app's own folder).
- The "Tsundoku Legacy" app is unchanged.

## 1.1.0

- New "Tsundoku Legacy" app for old devices with Android 5 or newer (for example the Fire HD 10 from 2017): the same app with its own browser engine (GeckoView 144, no further engine security updates; use it only for your own server). Releases carry it as `tsundoku_X.Y.Z_legacy_android.apk` and `tsundoku_legacy_android.apk`.

## 1.0.4

- The Tsundoku website can open the app with its server address filled in ("Open in app"); you only confirm with Connect.
- Releases also carry the APK as `tsundoku_android.apk` (stable name for download links).

## 1.0.3

- Change server and check for updates from Tsundoku's settings and login page (needs a Tsundoku server with this support).
- Built-in update check for the APK from GitHub Releases (not in the Play version). The update screen shows the changelog of the new version, verifies the download and installs it.
- Redesigned update screen in the style of the Tsundoku web app.
- Redesigned setup screen in the style of Tsundoku's login page; it can now be cancelled.
- The app shortcut is called "Change server" everywhere.

## 1.0.2

- The navigation bar follows Tsundoku's theme and light/dark mode (the web app reports its colours; needs Tsundoku with that support). The status bar colour is up to the browser: Microsoft Edge keeps its own light or dark one.
- After a theme change the app reopens the page right away instead of closing.

## 1.0.1

- Fix a crash right after connecting to a server: the site settings component that the TWA launcher enables on every start was not declared.

## 1.0.0

- Initial release: Trusted Web Activity wrapper for any self-hosted Tsundoku server.
- Setup screen with server address validation (`/api/v1/health`), English and German.
- "Change server" app shortcut, light and dark theme, adaptive and monochrome icon.
