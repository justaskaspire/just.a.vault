# PromptVault (Android)

An **offline-first Android prompt vault** with the full **prompts.chat community pack (3,259 prompts)** bundled inside the app and a **Quick Settings tile** for instant copy & paste from any app.

No account, no backend, no PWA, and **no internet permission required**.

## Features

- **Quick Settings tile (`PromptVault`):** Pull down Quick Settings from any app, tap the tile, search **My Vault** or the **Community pack**, and tap a prompt to copy it and jump right back to paste. Long-press any item in the picker to preview the full text or save a community prompt into your Vault. The picker opens instantly: its first frame is drawn before any database work, and all SQLite queries run off the main thread.
- **Premium dark interface:** charcoal surfaces, violet accent, 44px touch targets, mobile-first layout, and a full light theme. No external fonts or CDNs — everything is local and offline.
- **Bundled offline Community pack:** All 3,259 prompts from `f/prompts.chat` (CC0 1.0) are stored inside `android/app/src/main/assets/community/` and indexed locally into SQLite on first launch. Filter by type (`Text`, `Structured`, `Image`), `For devs`, or keyword.
- **Personal Prompt Vault:** Create, edit, delete, favorite, categorize, and tag your own prompts. Stored locally in SQLite (no 5 MB `localStorage` limit).
- **Backup & Restore:** Export and import JSON backups via Android's document picker with automatic deduplication.
- **Themes & Edge-to-edge:** Light and dark mode synced between the main app, Android system bars, and the Quick Settings picker.
- **One-time migration:** Any prompts stored in an older v1.0 WebView build are automatically migrated into SQLite on first launch.

## Build the APK

### GitHub Actions (recommended)
1. Open the repository's **Actions** tab.
2. Select **Build PromptVault APK**.
3. Run the workflow, or push a change under `android/`.
4. Download the `PromptVault-debug-apk` artifact and extract `app-debug.apk`.

### Local build
```bash
cd android
gradle --no-daemon assembleDebug
```
The debug APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.

## Quick Settings setup
1. Install `app-debug.apk` on Android 7.0+ (API 24+).
2. Swipe down twice to open Quick Settings and tap the edit (pencil) icon.
3. Drag the **PromptVault** tile into your active tiles.
4. Tap **PromptVault** anytime to copy a prompt and immediately return to your previous app to paste it.

## Attribution
See [Community/README.md](Community/README.md) for dataset details and CC0 1.0 attribution for the bundled `prompts.chat` snapshot.
