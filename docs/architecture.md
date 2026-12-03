# FreeConnect 1.0

Android local DPI circumvention project. Kotlin UI, native engine, Android VpnService. No remote relay by default.

## Strategy requirements
Prioritize ALT12 and ALT11 from Flowseal 1.9.9d based on user-reported Windows results. Preserve separate Wi-Fi and cellular profiles and last successful strategy. Do not label a strategy as supported until its Android implementation is verified. Windows WinDivert cannot be reused directly.

## Acceptance criteria
- One-button start/stop with real service state and safe shutdown.
- Automatic and manual strategy selection, including ALT and FAKE families.
- Independent YouTube, Discord and Telegram connectivity checks; distinguish web reachability from actual app functionality.
- Local diagnostic logs without credentials or traffic contents.
- Parse imported configurations as data, never execute batch files.
- Russian dark neon interface.
- GitHub Actions APK build, versioned artifacts, device tests.

## Status
Architecture only. Native engine, Android application, CI and device tests are not yet implemented.
