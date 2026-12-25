# Group Sticker Fix

An LSPosed/Xposed module that makes stickers behave like stickers instead of plain images.

| App | Problem | What the module does |
|-----|---------|----------------------|
| **Messenger** (`com.facebook.orca`) | A sticker pasted from the keyboard is sent as a sticker in DMs but as an image in group chats. | Makes groups take the same sticker path as DMs; also adds Instants download/upload/vault and View-Once download. |
| **Instagram** (`com.instagram.android`) | Instants (QuickSnap) cannot be downloaded, uploaded from the gallery, or kept after expiry/deletion. | Adds Instants download, gallery upload with live camera preview, and a persistent local Instants Vault. |
| **Zalo** (`com.zing.zalo`) | Keyboard stickers are sent inconsistently, and a sticker pasted from the Android clipboard is sent as a transparent image. | Sends tagged stickers as stickers (keyboard or clipboard); ordinary images stay images. |

Package: `dhp.tpl.groupstickerfix`. Requires Android 9+ (minSdk 28) and LSPosed.

## How it works

Names in these apps are obfuscated and change every release, so **no class or method name is hardcoded**. [DexKit](https://github.com/LuckyPray/DexKit) finds the target methods at runtime from stable fingerprints (log strings, constants, call structure). Results are cached per APK build, so the search only runs after an app update.

### Messenger
The keyboard-content handler only converts the pasted image to a sticker when `ThreadKey.A1H()` is true (DM thread kinds). In groups it returns false and the handler falls back to an image. The module makes the first `A1H()` check inside that handler return true.

### Zalo
Keyboard commits (source 2) and clipboard pastes (source 1) arrive in one method. Zalo sends a sticker for GIFs, or for PNGs when the source is the keyboard **and** a "sticker-like PNG" test passes (small, transparent edges). The module:
- runs that same test for clipboard-pasted and drag-and-dropped PNGs, so a sticker becomes a sticker while photos, screenshots and large or opaque images stay images;
- forces the sticker path for anything tagged "sticker" (clip label, extras or MIME) and for PNGs committed by the keyboard picker (keyboards do not tag their stickers);
- also runs a transparency check on every image (any route): a PNG/WebP with a real alpha channel, a large transparent area and an opaque object is treated as a sticker; photos and screenshots are not;
- leaves other keyboard images (JPEG, ...) exactly as Zalo handles them.

## Settings and extra tweaks
Open the module app (or its entry in LSPosed) to switch each tweak on or off independently; changes are committed synchronously and read live by the hooked apps. Features a **Material 3 Expressive + Monet** UI (with fallback for `< Android 12`), **Theme** (`System` / `Light` / `Dark`) and **Language** (`System` / `English` / `Tiếng Việt`) chips, and a **Restart changed apps** button (force-stops via root or non-root hook signal and relaunches only the apps whose settings changed).
- **Messenger: stickers in groups** - send keyboard / pasted stickers as stickers in group chats.
- **Messenger: multi-select Google Photos** - the Photos picker is asked for several items; two or more are sent straight to the chat without the edit screen (one photo still opens the editor). Zalo already supports this.
- **Messenger / Zalo: Android photo picker** - the chat image button opens Android's own photo picker (photos and videos, single or multiple) instead of the app's gallery. Messenger sends the picks directly; Zalo receives them like dropped images.
- **Messenger: download Instants** - adds a system download button in the Instant viewer and Recents/Archive to save the photo/video directly to Pictures/Movies.
- **Messenger: Instants vault (keep forever)** - automatically archives other people's received and viewed Instants in private app storage (`filesDir/gsf_instants_vault/`, surviving watch, 24h expiry, and sender deletion, with sender names & avatars cached locally for UI display only) and adds a Vault button on the Instant viewer, camera, and archive screens with smooth async thumbnail/avatar loading, person filtering (with avatars), multi-select Export/Delete, Clear person/all, **Backup ZIP** (`Downloads/GroupStickerFix/`), **Restore ZIP** (merge-by-id), and full-screen viewing. *(Clearing app data or uninstalling Messenger wipes private vault data — use **Backup ZIP** beforehand.)*
- **Messenger: upload Instant from gallery** - adds a gallery button in the Instant camera; shows a live preview overlay over the camera, swaps the uploaded file at Messenger's upload step, renders Messenger's native read-only corner-arc caption (without the `×` delete button) onto the gallery photo, and detects Live Photos / Motion Photos (asking whether to send as photo or video when video Instant upload is enabled).
- **Messenger: video Instant gallery upload (Unstable / GUI Unlocked)** - *(Disabled by default)* unlocks Messenger's video Instant gates (GUI, hold-to-record, prefetch, archive) to allow picking gallery videos or Live Photos, previewing in a looping `TextureView`, cropping/rotating in 1:1 square (`VideoCropDialog`), syncing real video duration across `SendOperationOwner`/`attachMedia`/`UploadStep`, and sending by holding Capture (with tap/hold mismatch guards). *(Experimental: known bugs when using/pushing videos — uploaded videos may disappear after ~10 minutes on the server and video captions may not appear.)*
- **Messenger: Instant camera filters** - unlocks Messenger's swipeable QuickSnap camera filters via DexKit (decoupled from Video Instant gates).
- **Messenger: download View-Once media** - adds a download button in chat View-Once viewers to save both original View-Once photos and decrypted View-Once videos.
- **Messenger: download Note photos** - adds a **Save Photo** overlay button when viewing someone else's Note that contains a photo or GIF, saving directly to `Pictures/MessengerNotes`.
- **Instagram: upload Instant from gallery** - adds a gallery button in the Instagram QuickSnap camera supporting **photos** (live squircle preview, tap shutter to send), **videos** (interactive 1:1 square drag-to-crop UI with hardware `MediaCodec`/GLES transcoding preserving audio and 90° rotation, hold shutter to send), and **Live Photos / Motion Photos** (prompts to send as photo or extracted video), plus mismatch guards preventing accidental camera sends.
- **Instagram: download Instants** - adds a download button in the Instagram QuickSnap viewer to save photos and videos directly to `Pictures/GroupStickerFix` / `Movies/GroupStickerFix`.
- **Instagram: Instants vault (keep forever)** - automatically archives other people's Instagram Instants in private app storage (`filesDir/gsf_instants_vault/`, photos and videos with sender usernames & avatars, in viewer and background prefetch, skipping your own) and adds a Vault button on the viewer and camera screens, with smooth async thumbnail/avatar loading, person filtering, multi-select Export/Delete, **Backup ZIP** (`Downloads/GroupStickerFix/`), **Restore ZIP** (merge-by-id), and Export All to Gallery. *(Clearing app data or uninstalling Instagram wipes private vault data — use **Backup ZIP** beforehand.)*
- **Zalo: send photos in original quality** - defaults to Original/HD quality when sending photos from Zalo's gallery, camera, paste, and share (ported from [ElectroHeavenVN/ZaloXposed](https://github.com/ElectroHeavenVN/ZaloXposed), AGPL-3.0).
- **Zalo: always send original photo via photo picker** - forces Original quality and preserves upright JPEG/PNGs without re-encoding when sending from the Android photo picker.
- **Zalo: custom emoji reactions** - adds an expressive `+ Emoji` button to Zalo's message reaction bar (keeping Zalo's original `+` sticker button intact) with a Material 3 Expressive emoji catalog picker and custom emoji/text input bar, resolved via DexKit (ported from [huanhoahongso3-collab/zalo-patch](https://github.com/huanhoahongso3-collab/zalo-patch/tree/custom-reaction)).

For maintaining or re-finding Messenger hooks in smali after major app rewrites, see [MESSENGER_HOOKS.md](MESSENGER_HOOKS.md).

## Install
1. Download `GroupStickerFix.apk` from [Releases](../../releases) (or the Actions artifact) and install it.
2. In LSPosed, enable the module and tick **Messenger**, **Instagram**, and/or **Zalo** in its scope.
3. Force-stop the app, then try it.

## Troubleshooting
The module logs lines tagged `GroupStickerFix` to the LSPosed module log. In Zalo every received image logs its source, MIME, label, extras and the decision taken, which shows what tag your keyboard sets. If a sticker still arrives as an image, open an issue with those lines and the app version.

Tested against Messenger 587.0.0.54.96 – 591.1.0.72.94, Instagram 458.0.0.58.163 – 459.0.0.47.68, and Zalo 26.10.02 – 26.12.01. Other versions rely on the DexKit fingerprints still matching.

> **Note:** When sending videos via the Google Photos / Native Photo Picker hook in Messenger, `GalleryMediaItem.Builder`'s `long` fields are ordered alphabetically (`dateAdded`, `durationMs`, `id`, `sizeBytes`). Setting `durationMs` at index `1` prevents videos from showing an inflated duration (billions of seconds).

## Build
CI (`.github/workflows/build.yml`) builds and signs a release APK with Gradle 8.9 and JDK 17. It needs these repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Pushing a `v*` tag attaches the APK to a GitHub release.

## Credits & Sponsors
- **Zalo original quality photo sending** (`ZaloOriginalQuality.kt`) is ported from [ElectroHeavenVN/ZaloXposed](https://github.com/ElectroHeavenVN/ZaloXposed) (`DefaultOriginalQualityHook.java`), licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0)**.
- **Zalo custom emoji reactions** (`ZaloCustomReaction.kt`) is ported from [huanhoahongso3-collab/zalo-patch](https://github.com/huanhoahongso3-collab/zalo-patch/tree/custom-reaction).
- **Financial Sponsor:** Special thanks to **Nguyen** for sponsoring this project financially.

## How a sticker is recognised
1. **Tag** – the clip's label, MIME types or extras contain `sticker` or `object_capture` (Samsung gallery object cut-outs).
2. **Pixel check** – PNG/WebP only; a downsampled copy must have an alpha channel, at least 12% (almost) fully transparent pixels and at least 4% (almost) opaque pixels (an object on a transparent background). Photos and screenshots fail.
