# Changelog

## Unreleased

- Change server and check for updates from Tsundoku's settings (needs a Tsundoku server with this support).
- Redesigned update screen.
- Built-in update check for the APK from GitHub Releases (not in the Play version). The update dialog shows the changelog of the new version; releases take it from this file.
- The navigation bar follows Tsundoku's theme and light/dark mode (the web app reports its colours; needs Tsundoku with that support). The status bar colour is up to the browser: Microsoft Edge keeps its own light or dark one.
- After a theme change the app reopens the page right away instead of closing.

## 1.0.1

- Fix a crash right after connecting to a server: the site settings component that the TWA launcher enables on every start was not declared.

## 1.0.0

- Initial release: Trusted Web Activity wrapper for any self-hosted Tsundoku server.
- Setup screen with server address validation (`/api/v1/health`), English and German.
- "Change server" app shortcut, light and dark theme, adaptive and monochrome icon.
