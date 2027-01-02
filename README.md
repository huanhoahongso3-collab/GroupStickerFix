# Group Sticker Fix

An LSPosed/LSPatch Xposed module for **Facebook**, **Messenger**, **Instagram**, and **Zalo** — unlocking hidden app icons, fixing keyboard/clipboard stickers, adding Instants download/upload/vault, View-Once & Note downloads, and more.

| App | Problem | What the module does |
|-----|---------|----------------------|
| **Facebook** (`com.facebook.katana`) | Custom app icons are locked behind subscriptions. | Unlocks built-in custom app icons in Settings and prevents subscription rollback. |
| **Messenger** (`com.facebook.orca`) | A sticker pasted from the keyboard is sent as a sticker in DMs but as an image in group chats; recalled messages disappear; Instants & View-Once cannot be saved; custom app icons are locked. | Makes groups take the same sticker path as DMs; keeps recalled messages & media visible with optional rounded red borders (including stickers, emojis, and likes); unlocks custom app icons; adds Instants download/upload/vault, View-Once & Note download, and Instant camera filters. |
| **Instagram** (`com.instagram.android`) | Instants (QuickSnap) cannot be downloaded, uploaded from the gallery, or kept after expiry/deletion; custom app icons are hidden/locked. | Adds Instants download, gallery upload with live camera preview, persistent local Instants Vault, and unlocked custom app icons with real preview dialog (launcher shortcut & root Settings button). |
| **Zalo** (`com.zing.zalo`) | Keyboard stickers are sent inconsistently, and a sticker pasted from the Android clipboard is sent as a transparent image. | Sends tagged stickers as stickers (keyboard or clipboard); ordinary images stay images; adds Original/HD quality default and custom Unicode emoji reactions. |

Package: `dhp.tpl.groupstickerfix`. Requires Android 9+ (minSdk 28) and **LSPosed** (root) or **LSPatch** (non-root).

> **Looking for step-by-step instructions?** See **[TUTORIAL.md](TUTORIAL.md)** for a complete usage guide covering every single patch across Facebook, Messenger, Instagram, and Zalo.

## How it works

Names in these apps are obfuscated and change every release, so **no obfuscated class or method name is hardcoded**. [DexKit](https://github.com/LuckyPray/DexKit) finds the target methods at runtime from stable fingerprints (log strings, constants, parameter/return types, and call structure). Results are cached per APK build (`filesDir`/app `dataDir`), so the search only runs once after an app update.

### Unlock App Icons (`AppIconsUnlock.kt` — Facebook, Messenger, Instagram)
Every app icon hook is resolved dynamically via DexKit (`Resolver.resolve`):
- **Facebook (`com.facebook.katana`)**:
  - Finds `SubsBenefitStatusChecker` via `"SubsBenefitStatusChecker"` and forces its `(String) -> boolean` benefit checks to return `true` when queried for `"CUSTOM_APP_ICON"`.
  - Finds the Settings bookmark gate using a DexKit `StartsWith` prefix match on `"shouldShowChangeAppIconBookmark"` and forces `true`.
  - Finds `ChangeAppIconFragment`'s `benefitsListener` (`(Set) -> void` referencing `"fb_app_icon_selection_screen"` and `"CUSTOM_APP_ICON"`) and ensures `"CUSTOM_APP_ICON"` is always present so asynchronous subscription updates never revert the unlocked state.
- **Messenger (`com.facebook.orca`)**:
  - Finds `AppIconManager` via `"com.facebook.orca.LauncherAliasClassicBlue"` and forces its `"CUSTOM_APP_ICON"` boolean gates to return `true` (unlocking the icon picker and preventing the `onStop` auto-revert observer from resetting your icon).
- **Instagram (`com.instagram.android`)**:
  - **Master benefit checks**: From the `"custom_app_icon"` + `"os_app_shortcut"` deep-link router, resolves the invoked static `(Enum, UserSession) -> boolean` benefit check and forces `true` for `CUSTOM_APP_ICON`, alongside `AuraAppIconPickerFragment.onViewCreated`'s invoked static `(UserSession) -> boolean` checks.
  - **Native shortcut intercept**: From the same router anchor (with `AuraAppIconPickerFragment.<init>` fallback), intercepts the `(Activity, UserSession, String) -> void` launcher to open the module's Material 3 Expressive preview dialog directly instead of the server-gated GraphQL sheet (with a non-destructive `onCreate`/`onNewIntent`/`onResume` fallback).
  - **Root Settings overlay**: Resolves `SettingsScreenFragment.onCreateView` via `"screen_id"` + `"new_settings_session"` and wraps its Jetpack `ComposeView` with a top-right **App Icon** pill **only** when `getModuleName() == "main_settings_screen"` / `screen_id == MAIN_SETTINGS_SCREEN`.
  - **Dynamic alias discovery & previews**: Discovers all `MainTabActivity.*` launcher aliases dynamically via `PackageManager.queryIntentActivities(..., MATCH_DISABLED_COMPONENTS)` (excluding smoke-test/unrelated aliases), loads each disabled alias's real icon via `getActivityInfo(..., MATCH_DISABLED_COMPONENTS).loadIcon(pm)`, disables competing aliases to prevent duplicate launcher icons, and persists the selection locally in Instagram so it survives restarts on both LSPosed and non-root LSPatch.

### Non-root (LSPatch) preference sync & centralized strings (`PrefsProvider.kt`, `Prefs.kt`, `Strings.kt`, `SettingsActivity.kt`, `HookEntry.kt`)
On root **LSPosed**, `HookPrefs` reads preferences live via `XSharedPreferences`. On **non-root LSPatch** (**Local mode only — Integrated/embedded mode is NOT supported**), target apps seamlessly read module settings, report Anti-Recall template seed status, and receive **Force Stop** signals via:
1. Exported `PrefsProvider` (`content://dhp.tpl.groupstickerfix.prefs`, methods `get_all` and `report_seeds`).
2. Explicit `ACTION_SYNC_PREFS`, `ACTION_QUERY_SEEDS`, and `ACTION_FORCE_STOP` broadcasts pushed immediately from `SettingsActivity` (including the bottom **Force stop** FAB/dialog, which stops only installed target apps via the hook without requiring root `su`).
3. Atomic cold-start JSON cache (`filesDir/gsf_prefs_cache.json`) inside each target app so hooks have the latest toggles before `Application.onCreate` finishes.

All user-facing English & Vietnamese strings — including **Settings UI**, **hooked-app overlays, dialogs, toasts, notifications, and anti-recall fallback summaries** — live exclusively in pure Kotlin [Strings.kt](app/src/main/java/dhp/tpl/groupstickerfix/Strings.kt) (zero Android `R.string` dependency), so localization works identically on both **root LSPosed** and **non-root LSPatch**.

### Material 3 Expressive UI, In-App Updater & Slim APK (`v3.0.0–v3.0.6`)
- **Settings & Changelog (`SettingsActivity.kt`, `ChangelogActivity.kt`, `ComposeTheme.kt`, `ComposeIcons.kt`):** Real Jetpack Compose + Material 3 Expressive (`1.5.0-alpha08`) 3-tab app (**Tweaks / Updates / About**) with adaptive `NavigationBar`/`NavigationRail`, real installed target app icons (with vector fallback), quick **System / Light / Dark** theme picker in the Tweaks top bar, bottom **Force stop** FAB/dialog (showing only installed target apps + **Force stop all**), expandable **Template seed status** panel (`12` E2EE + Open slots) inside Anti-Recall, inline lightweight `ComposeIcons` (replacing `material-icons-extended`), and a soft **light pink** fallback palette on Android 11- (without Monet).
- **Hooked-app UI (`M3Ui.kt`, `InstantsVaultDialog.kt`, `MessengerInstants.kt`, `InstagramInstants.kt`, `VideoCropDialog.kt`, `ZaloCustomReaction.kt`, `AppIconsUnlock.kt`):** 100% pure Android framework Views + `Canvas` Material Symbols (zero Compose dependency inside host apps — safe on both root LSPosed and non-root LSPatch Local mode). Includes a **pure black** Instants Vault grid with **A→Z** locale-aware person filter and lower-middle left (`136dp` / `194dp`) Instants overlay buttons on both Messenger and Instagram.
- **Rate-limit-free Updater (`AppUpdater.kt`, `ApkFileProvider.kt`):** Uses GitHub's Atom feed (`releases.atom`) + HTTP `Range` resume with **Release** / **Beta** channel switching, hooked-app startup update checks, full-screen changelog viewer, and **strict no-downgrade protection** across channels.
- **App Icon & Size:** New Material 3 Expressive smiling chat bubble adaptive icon (`#FFE8F0` soft light pink background, Android 13+ `<monochrome>` themed icon). R8 shrinking (`-dontobfuscate`, keeping module & DexKit classes) keeps the signed release APK around **`~4.7 MB`**.
- **Hotfixes (`v3.0.1–v3.0.4`):**
  - **`v3.0.1`:** Fixed Instants Viewer→Camera 2-button overlap on both Messenger and Instagram; wired `PatchMonitor.reportFailure` error toasts across all Anti-Recall, background pump, E2EE media, border, and Zalo Custom Reaction failure paths (failures only, never on success); split recall notification alerts into an opt-in **Notify when a message is recalled** toggle (`messenger_anti_recall_notify`, **OFF by default**).
  - **`v3.0.2`:** Restored Messenger Capture Instant Vault button (separate viewer/composer tags) and fixed Instagram Instants quality drop (`360×360` → full-res `1080×1080` via recursive highest-res `ImageUrl`/`VideoVersion` scoring, plus Messenger CDN URL scoring).
  - **`v3.0.3`:** Fixed Instants Vault black grid thumbnails (live visible `GridView` child binding on decode completion, no avatar `notifyDataSetChanged()` churn, and safer video/image fallback decoding).
  - **`v3.0.4`:** Fixed Messenger Anti-Recall swapped portrait/landscape photo aspect ratio (`Photo.toString()` structural field resolution for `photoHeightPx`/`photoWidthPx`/`thumbnailHeightPx`/`thumbnailWidthPx`, EXIF rotation handling, and `aspectRatio` updates — automatically fixes existing vaulted photos on reload).
  - **`v3.0.5`:** Added **Keep edited message history** (`messenger_anti_recall_edits`, ON by default with Anti-Recall) to persist and display both the current text and original unedited version(s) of edited text messages across Open & E2EE chats, background pump, restarts, and recalled edited messages.
  - **`v3.0.6`:** Moved edit-history rendering to Litho's render pass (never mutating underlying `TextMessage` objects or leaking into Edit Composer, plus `EditText` safety net); added **Ignore my own recalled & edited messages** (`messenger_anti_recall_skip_own`, **ON by default**); automatically disables dependent switches when their parent toggle is OFF; added JSON **Config Backup & Restore** in **About → Configuration**.

### Messenger Anti-Recall & Recalled Borders (`MessengerAntiRecall.kt` + `antirecall/*`)
All anti-recall and border hooks are split across 9 modular files (pure Kotlin + 100% pure DexKit, zero hardcoded obfuscated names) across both Open Chats and E2EE Armadillo chats:
- **Unsent/deleted bypass & metadata sanitization:** Hooks `isUnsent(int)` across all `MessageList` implementations, resolves both poison metadata keys (`unsent` and `deleted`) and raw E2EE deleted flags, and strips `Spannable` `"Message deleted"` overlays when restoring from live cache or the local Disk Vault (`filesDir/gsf_recalled_vault/`).
- **Full media & message preservation (including while closed):** Supports **text**, **images/photos** (full-res local save, multi-photo deep-clone, no blur/spinner hang), **videos** (local `.mp4` save up to `50 MB`/file, `150 MB` total; E2EE proactive full download past ExoPlayer's ~50s / ~4.2 MB buffer cap via `E2EEStreamingDataSourceInternal` + locked `.v3.exo` assembly + `clampPartialMp4()`, Open HTTP `Range` resume + MP4 duration fix), **voice/audio** (template-free cold-start capture + waveform), **stickers** (store/Like `STICKER` + custom PNG/WebP `STICKER_ASSET`), **GIFs** (dedicated E2EE & Open seeds; cold-start Open `.mp4`+`.webp` partial), **documents/files** (E2EE proactive `e2ee-doc-dl` download via `E2EEStreamingDataSourceInternal`, Open/Group `XMA` → native `DOC` conversion for **recalled** files with local `file://` backing & exact byte size populated from disk, cold-start `doc_template.json` / `open_doc_template.json` seeds), standalone emojis, and **XMA/shared links** (full URL/caption capture, `l.facebook.com` redirect unwrapping, internal metadata/`access_token` filtering). Uses a passive headless `MailboxThreadDataSource` pump (toggleable via `messenger_anti_recall_bg_pump`, ON by default) triggered from `NotificationManager.notify` and `onNewMessageNotification` (auto-seeded via 12 `.bak`-backed, auto-renewing version-tagged JSON files — no need to reopen chats after `kill -9`/`LOW_MEMORY`, and avoiding `UtilityContext` CPU stalls) plus URI media mirroring (`msys://`, `content://`, `https://`).
- **Separate border toggle (`messenger_anti_recall_border`):** Wraps recalled bubbles/media using Messenger's native Litho border provider and `RoundedCornersDecorator` (pixel-exact corner radii) with a universal fallback decorator for media types without native border hooks. Stickers, standalone emojis (`EMOJI_MESSAGE`, `LOCAL_HOTLIKE_MESSAGE`, emoji-only text), and hotlike 👍 stickers all render with the same rounded red border style.
- **Deterministic live-recall diffing:** Tracks post-recall instances in `recalledMsgInstances` (`WeakHashMap`) and hooks `baseMsg.equals`, `DataDiffSection`'s `DiffUtil.Callback.areContentsTheSame`, `OnCheckIsSameContent`, and `KComponent.isEquivalentProps` so recalled voice messages, files, and media update immediately without multi-snapshot race conditions or re-render loops.

### Messenger
The keyboard-content handler only converts the pasted image to a sticker when `ThreadKey.A1H()` is true (DM thread kinds). In groups it returns false and the handler falls back to an image. The module uses DexKit to locate that handler and makes the first DM-kind check inside it return true.

### Zalo
Keyboard commits (source 2) and clipboard pastes (source 1) arrive in one method. Zalo sends a sticker for GIFs, or for PNGs when the source is the keyboard **and** a "sticker-like PNG" test passes (small, transparent edges). The module:
- runs that same test for clipboard-pasted and drag-and-dropped PNGs, so a sticker becomes a sticker while photos, screenshots and large or opaque images stay images;
- forces the sticker path for anything tagged "sticker" (clip label, extras or MIME) and for PNGs committed by the keyboard picker (keyboards do not tag their stickers);
- also runs a transparency check on every image (any route): a PNG/WebP with a real alpha channel, a large transparent area and an opaque object is treated as a sticker; photos and screenshots are not;
- leaves other keyboard images (JPEG, ...) exactly as Zalo handles them.

## Settings and extra tweaks
Open the module app (or its entry in LSPosed) to switch each tweak on or off independently; changes are committed synchronously and read live by the hooked apps. Features a **Material 3 Expressive + Monet** UI (with fallback for `< Android 12`), **Theme** (`System` / `Light` / `Dark`), and **Language** (`System` / `English` / `Tiếng Việt`) chips.

- **Facebook: unlock app icons** - unlock hidden/subscription-gated custom app icons in Facebook Settings.
- **Messenger: stickers in groups** - send keyboard / pasted stickers as stickers in group chats.
- **Messenger: multi-select Google Photos** - the Photos picker is asked for several items; two or more are sent straight to the chat without the edit screen (one photo still opens the editor). Zalo already supports this.
- **Messenger / Zalo: Android photo picker** - the chat image button opens Android's own photo picker (photos and videos, single or multiple) instead of the app's gallery. Messenger sends the picks directly; Zalo receives them like dropped images.
- **Messenger: download Instants** - adds a system download button in the Instant viewer and Recents/Archive to save the photo/video directly to Pictures/Movies.
- **Messenger: Instants vault (keep forever)** - automatically archives other people's received and viewed Instants in private app storage (`filesDir/gsf_instants_vault/`, surviving watch, 24h expiry, and sender deletion, with sender names & avatars cached locally for UI display only) and adds a Vault button at lower-middle left (`136dp`/`194dp`) on the Instant viewer, camera, and archive screens with a pure black M3 Expressive grid, smooth async thumbnail/avatar loading, **A→Z** locale-aware person filtering (with avatars), multi-select Export/Delete, Clear person/all, **Backup ZIP** (`Downloads/GroupStickerFix/`), **Restore ZIP** (merge-by-id), and full-screen viewing. *(Clearing app data or uninstalling Messenger wipes private vault data — use **Backup ZIP** beforehand.)*
- **Messenger: upload Instant from gallery** - adds a gallery button in the Instant camera; shows a live preview overlay over the camera, swaps the uploaded file at Messenger's upload step, renders Messenger's native read-only corner-arc caption (without the `×` delete button) onto the gallery photo, and detects Live Photos / Motion Photos (asking whether to send as photo or video when video Instant upload is enabled).
- **Messenger: video Instant gallery upload (Unstable / GUI Unlocked)** - *(Disabled by default)* unlocks Messenger's video Instant gates (GUI, hold-to-record, prefetch, archive) to allow picking gallery videos or Live Photos, previewing in a looping `TextureView`, cropping/rotating in 1:1 square (`VideoCropDialog`), syncing real video duration across `SendOperationOwner`/`attachMedia`/`UploadStep`, and sending by holding Capture (with tap/hold mismatch guards). *(Experimental: known bugs when using/pushing videos — uploaded videos may disappear after ~10 minutes on the server and video captions may not appear.)*
- **Messenger: Instant camera filters** - unlocks Messenger's swipeable QuickSnap camera filters via DexKit (decoupled from Video Instant gates).
- **Messenger: download View-Once media** - adds a download button in chat View-Once viewers to save both original View-Once photos and decrypted View-Once videos (strictly isolated via `isViewOnceMediaViewer()` so normal photos/videos in the shared `MediaViewFragment` are untouched).
- **Messenger: download Note photos** - adds a **Save Photo** overlay button when viewing someone else's Note that contains a photo or GIF, saving directly to `Pictures/MessengerNotes`.
- **Messenger: unlock app icons** - unlock hidden/subscription-gated custom app icons in Messenger Settings and prevent auto-revert.
- **Messenger: keep recalled messages** - *(Disabled by default)* disable recalled/unsent message hiding across Open and E2EE chats so unsent texts, photos, videos (including full proactive E2EE downloads past ExoPlayer's ~50s buffer cap), voice notes, files/documents (including proactive E2EE downloads & recalled Open/Group `XMA` → native local `DOC` bubbles with real byte size), stickers, emojis, and links stay visible (with local Disk Vault persistence across restarts). **First-time setup** (after enabling and force-stopping Messenger; both your own and other people's messages seed templates):
  - **Bg Pump:** simply open 1 E2EE chat and 1 Open/Group chat once.
  - **Photo / Video / File / GIF:** view or send one in each chat type (E2EE and Open/Group).
  - **Sticker:** view or send a **custom/cutout, AI, or keyboard/Gboard WebP sticker** (`StickerAssetMessage`) in each chat type — built-in Messenger store stickers (`StickerMessage`), text, and voice notes need **no** template.
  - Templates auto-update when Messenger updates and renew automatically every 30 min (pump) / 6 h (media).
- **Messenger: highlight recalled messages with border** - *(Disabled by default)* separate toggle to draw a rounded red border around recalled messages, media, stickers, emojis, and hotlike 👍 stickers.
- **Messenger: background chat pump** - *(ON by default)* passively observes closed chats on notification after boot delay (uses Messenger's real executor and skips forced remote `reqFetch` storms to avoid `UtilityContext` CPU stalls).
- **Messenger: notify when a message is recalled** - *(Disabled by default)* separate toggle to show a notification and toast alert whenever someone unsends a message (requires **keep recalled messages**).
- **Messenger: keep edited message history** - *(ON by default when Anti-Recall is enabled)* saves previous unedited version(s) of edited text messages in the Disk Vault (`edits` array) and displays both the current text and `[Original]` / `[Chưa chỉnh sửa]` version(s) (numbered `1., 2., ...` for multiple edits), across Open & E2EE chats, closed-chat background pump, restarts, and edited-then-recalled messages.
- **Messenger: ignore my own recalled & edited messages** - *(ON by default when Anti-Recall is enabled)* skips storing or displaying recalled/edited history for messages sent by you (requires **keep recalled messages**).
- **Instagram: upload Instant from gallery** - adds a gallery button in the Instagram QuickSnap camera supporting **photos** (live squircle preview, tap shutter to send), **videos** (interactive 1:1 square drag-to-crop UI with hardware `MediaCodec`/GLES transcoding preserving audio and 90° rotation, hold shutter to send), and **Live Photos / Motion Photos** (prompts to send as photo or extracted video), plus mismatch guards preventing accidental camera sends.
- **Instagram: download Instants** - adds a download button in the Instagram QuickSnap viewer to save photos and videos directly to `Pictures/GroupStickerFix` / `Movies/GroupStickerFix`.
- **Instagram: Instants vault (keep forever)** - automatically archives other people's Instagram Instants in private app storage (`filesDir/gsf_instants_vault/`, photos and videos with sender usernames & avatars, in viewer and background prefetch, skipping your own) and adds a Vault button on the viewer and camera screens, with smooth async thumbnail/avatar loading, person filtering, multi-select Export/Delete, **Backup ZIP** (`Downloads/GroupStickerFix/`), **Restore ZIP** (merge-by-id), and Export All to Gallery. *(Clearing app data or uninstalling Instagram wipes private vault data — use **Backup ZIP** beforehand.)*
- **Instagram: unlock app icons** - unlocks hidden/subscription-gated custom app icons with real disabled-alias previews via both the launcher long-press **Change icon** shortcut and a top-right **App Icon** pill strictly at the root of **Settings and activity** (works on both root LSPosed and non-root LSPatch).
- **Zalo: send photos in original quality** - defaults to Original/HD quality when sending photos from Zalo's gallery, camera, paste, and share (ported from [ElectroHeavenVN/ZaloXposed](https://github.com/ElectroHeavenVN/ZaloXposed), AGPL-3.0).
- **Zalo: always send original photo via photo picker** - forces Original quality and preserves upright JPEG/PNGs without re-encoding when sending from the Android photo picker.
- **Zalo: custom emoji reactions** - adds an expressive `+ Emoji` button to Zalo's message reaction bar (keeping Zalo's original `+` sticker button intact) with a Material 3 Expressive emoji catalog picker and custom emoji/text input bar, resolved via DexKit (ported from [huanhoahongso3-collab/zalo-patch](https://github.com/huanhoahongso3-collab/zalo-patch/tree/custom-reaction)).

### Documentation
- **[TUTORIAL.md](TUTORIAL.md)** — step-by-step usage guide for every single patch across Facebook, Messenger, Instagram, and Zalo.
- **[MESSENGER_ANTI_RECALL.md](MESSENGER_ANTI_RECALL.md)** — deep dive into the 9-file anti-recall architecture (`ArE2eeVideoDl.kt`, cold-start templates, `clampPartialMp4()`, `UtilityContext` deadlock fix, and porting guide).
- **[MESSENGER_HOOKS.md](MESSENGER_HOOKS.md)** — maintainer & reverse-engineering reference for all DexKit fingerprints and smali re-discovery commands (including Facebook/Messenger/Instagram App Icons).

## Install
1. Download `GroupStickerFix.apk` from [Releases](../../releases) (or the Actions artifact) and install it.
2. In **LSPosed** (root), enable the module and tick **Facebook**, **Messenger**, **Instagram**, and/or **Zalo** in its scope. (For **non-root LSPatch**, use **Local mode only** — Integrated/embedded mode is **not** supported because the standalone **Group Sticker Fix** app is required for Settings, live preference sync, and Force Stop IPC.)
3. Force-stop the app (or tap the **Force stop** button at the bottom of the Tweaks tab), then open it.

## Troubleshooting
The module logs lines tagged `GroupStickerFix` to the LSPosed module log. In Zalo every received image logs its source, MIME, label, extras and the decision taken, which shows what tag your keyboard sets. If a patch fails to match after an app update, a `GroupStickerFix: Patch "..." failed to apply` toast is shown automatically by `PatchMonitor`.

Tested against **Facebook 591.1.0.61.56**, **Messenger 587.0.0.54.96 – 591.1.0.72.94**, **Instagram 458.0.0.58.163 – 459.0.0.47.68**, and **Zalo 26.10.02 – 26.12.01**. Other versions rely on the DexKit fingerprints still matching.

> **Note:** When sending videos via the Google Photos / Native Photo Picker hook in Messenger, `GalleryMediaItem.Builder`'s `long` fields are ordered alphabetically (`dateAdded`, `durationMs`, `id`, `sizeBytes`). Setting `durationMs` at index `1` prevents videos from showing an inflated duration (billions of seconds).

## Build
CI (`.github/workflows/build.yml`) builds and signs a release APK with Gradle 8.9 and JDK 17. It needs these repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Pushing a `v*` tag attaches the APK to a GitHub release.

## Credits & Sponsors
- **Zalo original quality photo sending** (`ZaloOriginalQuality.kt`) is ported from [ElectroHeavenVN/ZaloXposed](https://github.com/ElectroHeavenVN/ZaloXposed) (`DefaultOriginalQualityHook.java`), licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0)**.
- **Zalo custom emoji reactions** (`ZaloCustomReaction.kt`) is ported from [huanhoahongso3-collab/zalo-patch](https://github.com/huanhoahongso3-collab/zalo-patch/tree/custom-reaction).
- **Financial Sponsor:** Special thanks to **Nguyen** for sponsoring this project financially.

## License & Assets
- The project's open-source license applies **only to the source code**.
- All **image and app icon assets** (including `res/mipmap-*` and `res/drawable*` images/icons) are **copyrighted (All Rights Reserved)** and **must not be copied or reused**.
- **Any fork or derivative distribution must use a different app icon** to distinguish itself from this project.

## How a sticker is recognised
1. **Tag** – the clip's label, MIME types or extras contain `sticker` or `object_capture` (Samsung gallery object cut-outs).
2. **Pixel check** – PNG/WebP only; a downsampled copy must have an alpha channel, at least 12% (almost) fully transparent pixels and at least 4% (almost) opaque pixels (an object on a transparent background). Photos and screenshots fail.
