# GitDroid

Small Android app (Android 13+) for two-way sync between GitHub repos and folders on the phone.

## Use

1. Follow the setup screens: **Sign in with GitHub** (enter the shown code on github.com and tap
   **Authorize**), allow file access, and pick a folder.
2. **Add repo**, then **Sync** whenever you want. **Open folder** shows the repo's files in your file app.

More GitHub accounts can be added in Settings. Sign-in uses the OAuth device flow with the `repo` and
`workflow` scopes; a fork should register its own OAuth app and replace the client ID in `GitHub.kt`.

One sync commits every change in the folder, merges GitHub's changes and pushes. If a file changed on
both sides, GitHub's version keeps the name and yours is saved as `name (phone copy).ext`.

## Limits

- Default branch only. No Git LFS, submodules or background sync.
- Files over 100 MB are not uploaded.
- Repos with file names Android cannot store (such as `a:b`, or `A.txt` next to `a.txt`) are refused.
- The Git data lives inside the app: uninstalling keeps your files but not the link to GitHub.

## Build

Needs JDK 17 and the Android SDK (platform 35); put `sdk.dir=...` in `local.properties`.

```powershell
./gradlew.bat --project-cache-dir "$env:LOCALAPPDATA\gitdroid-build\gradle-cache" :app:assembleRelease
```

The APK is written to `%LOCALAPPDATA%\gitdroid-build\app\outputs\apk\release`.

Test the sync engine on a connected phone:

```powershell
./test-on-phone.ps1
```
