# Becoming — Personal Focus, Routines & Calm Productivity (`com.becoming.dashboard`)

Standalone, clean repository for **Becoming Personal Dashboard** — completely separated from the legacy `Alliance Shield` blocker (`com.alliance.shieldpet`) so both apps can run side-by-side on any Android phone without conflict.

- **Public Website & Landing Page**: `https://pusalalaxmi41-ctrl.github.io/becoming-dashboard/`
- **Direct 1-Click Android APK Download**: `https://github.com/pusalalaxmi41-ctrl/becoming-dashboard/releases/latest/download/BecomingDashboard.apk`
- **Full Internet & Play Store Deployment Guide**: See [`DEPLOYMENT_GUIDE.md`](./DEPLOYMENT_GUIDE.md)

## Quick Build Commands
```powershell
# Run JVM + SQLite + Robolectric unit tests
.\gradlew.bat testDebugUnitTest

# Build signed Android APK (app/build/outputs/apk/release/app-release.apk)
.\gradlew.bat assembleRelease

# Build Google Play Store Android App Bundle (.aab)
.\gradlew.bat bundleRelease
```
