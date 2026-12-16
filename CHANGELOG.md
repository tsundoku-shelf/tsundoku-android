# Changelog

## Unreleased

- System bars follow Tsundoku's theme and light/dark mode (the web app reports its colours; needs a Tsundoku server with that support).

## 1.0.1

- Fix a crash right after connecting to a server: the site settings component that the TWA launcher enables on every start was not declared.

## 1.0.0

- Initial release: Trusted Web Activity wrapper for any self-hosted Tsundoku server.
- Setup screen with server address validation (`/api/v1/health`), English and German.
- "Change server" app shortcut, light and dark theme, adaptive and monochrome icon.
