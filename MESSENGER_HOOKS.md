# Re-finding Messenger Hooks in Smali

`GroupStickerFix` uses **DexKit** and **structural reflection** (matching by stable strings, parameter/return types, and Android SDK APIs) so hooks keep working across Messenger updates.

If a future Messenger update renames an unobfuscated class, changes a method signature, or moves a feature so DexKit / reflection can no longer match it, follow this guide to re-find every Messenger hook in smali.

---

## 1. Pull Messenger APK & Extract DEX Files

```bash
# Find and pull base.apk from the device
APK_PATH=$(adb shell pm path com.facebook.orca | head -n1 | cut -d: -f2 | tr -d '\r')
adb pull "$APK_PATH" messenger.apk

# Extract only the DEX files
mkdir -p dex && unzip -q messenger.apk 'classes*.dex' -d dex
```

### Fast DEX Class Locator (Python)
Instead of decompiling all 20+ DEX files at once, locate which `classesN.dex` defines a class:

```python
import struct, glob

def uleb(d, p):
    r = s = 0
    while True:
        b = d[p]; p += 1; r |= (b & 0x7f) << s
        if not (b & 0x80): break
        s += 7
    return r, p

def find_classes(substr):
    for f in sorted(glob.glob("dex/classes*.dex")):
        d = open(f, "rb").read()
        _, so = struct.unpack_from("<II", d, 56)
        _, to = struct.unpack_from("<II", d, 64)
        cz, co = struct.unpack_from("<II", d, 96)
        gs = lambda i: (lambda p: d[p:d.find(b"\0", p)].decode("utf8", "ignore"))(uleb(d, struct.unpack_from("<I", d, so + i * 4)[0])[1])
        for i in range(cz):
            c = gs(struct.unpack_from("<I", d, to + struct.unpack_from("<I", d, co + i * 32)[0] * 4)[0])
            if substr.lower() in c.lower():
                print(f, c)
```

### Disassemble Only the Target DEX with `apktool`
`apktool` requires the DEX inside an archive to be named `classes.dex` alongside `AndroidManifest.xml`:

```bash
unzip -q messenger.apk AndroidManifest.xml
mkdir -p tmp_apk && cp dex/classes11.dex tmp_apk/classes.dex && cp AndroidManifest.xml tmp_apk/
(cd tmp_apk && zip -q ../target.apk classes.dex AndroidManifest.xml)
apktool d -r -f --no-debug-info -o smali_out target.apk
```

---

## 2. Hook Reference & How to Re-find Each One

### A. Group Stickers (`MessengerHook.kt`)
- **What it hooks:** The keyboard-content handler that checks `ThreadKey.isOneToOne()` (obfuscated `A1H()`/`A1G()`).
- **DexKit fingerprint:** Look for the method referencing `"image/gif"` / `"image/webp"` / `InputContentInfoCompat` that calls a 0-arg `Boolean` method on `ThreadKey`.
- **Smali search:**
  ```bash
  grep -rn "Lcom/facebook/messaging/model/threadkey/ThreadKey;->" smali_out/
  ```
  Look for the `ThreadKey` method that returns `true` for `ONE_TO_ONE` / `ENCRYPTED_ONE_TO_ONE` and `false` for `GROUP`.

---

### B. Multi-Select Google Photos & Native Photo Picker (`MessengerMedia.kt`, `MessengerNativePicker.kt`)
- **What it hooks:**
  - `Intent.ACTION_GET_CONTENT` / `ACTION_PICK` launcher to add `EXTRA_ALLOW_MULTIPLE = true`.
  - The chat gallery button click listener (`MessengerNativePicker.kt`) and the `MediaResource` send method.
  - `GalleryMediaItem.Builder` (`toGalleryItem` in `MessengerMedia.kt`): `long` fields sorted by name map to `[0]=dateAdded`, `[1]=durationMs`, `[2]=id`, `[3]=sizeBytes` (ensuring `durationMs` is not written with `System.currentTimeMillis()`).
- **Smali search:**
  ```bash
  grep -rn "android.intent.action.GET_CONTENT\|android.intent.extra.ALLOW_MULTIPLE" smali_out/
  ```

---

### C. Instants Download & Persistent Vault (`MessengerInstants.kt`, `InstantsVault.kt`, `InstantsVaultDialog.kt`)
Meta's internal name for **Instants** (*Ảnh tức thì*) is **`quicksnap`**.
- **Target classes:**
  - Viewer: `com.facebook.messaging.quicksnap.consumption.viewer.MsgrQuicksnapViewerFragment`
  - Recents/Archive card viewer: `com.facebook.messaging.quicksnap.consumption.archive.cardviewer.MsgrQuicksnapArchiveCardLazyListFragment`
  - Media model: `com.facebook.messaging.quicksnap.data.model.MsgrQuicksnapMedia`
  - Media type enum: `com.facebook.messaging.quicksnap.data.model.MsgrQuicksnapMediaType` (ordinal `1` = video)
- **Vault storage:** `InstantsVault` hooks `MsgrQuicksnapMedia` construction (filtering out the user's own `Archive`/`SendCard`/`creation`/`Recap` call stacks and `< 8 KB` thumbnails) and active viewer media to automatically download other people's original media bytes into `filesDir/gsf_instants_vault/` with an `index.json` manifest (including sender name extracted structurally from the `ThreadKey`-bearing wrapper), so Instants survive being watched, 24h expiry, or sender deletion. The Vault button appears on `MsgrQuicksnapViewerFragment`, `MsgrQuicksnapComposerFragment`, `MsgrQuicksnapArchiveCardLazyListFragment`, and `MsgrQuicksnapArchiveGridFragment`, opening `InstantsVaultDialog`.
- **How to re-find if renamed:**
  ```bash
  grep -rn "quicksnap_viewer\|quicksnap_archive\|quicksnap_" smali_out/
  ```
  In `MsgrQuicksnapMedia`, check `String` fields for `scontent` / `fbcdn` (photo URL) and `.mp4` (video URL). Note that Meta's server currently serves only one image URL per Instant in `MsgrQuicksnapMedia`.

---

### D. Instants Gallery Upload & Corner-Arc Caption (`MessengerInstants.kt`)
We **do not** hook camera capture. Instead, we let Messenger capture normally and swap the JPEG file right before Messenger uploads it.

- **Target classes & methods:**
  1. **Composer UI:** `com.facebook.messaging.quicksnap.creation.composer.MsgrQuicksnapComposerFragment`
     - Hook `onViewCreated` to add the gallery button and overlay the picked photo on top of the camera `TextureView`/`SurfaceView`.
     - Because `MsgrQuicksnapComposerFragment` does not override `onActivityResult`, hook `android.app.Activity.onActivityResult`.
  2. **Upload step:** `com.facebook.messaging.quicksnap.creation.engine.steps.MsgrQuicksnapUploadStep`
     - **Structural signature:** The `public static` method whose parameters include `(MsgrQuicksnapUploadStep, String, long, boolean)` and a `Function0` wrapper holding the `java.io.File` under `<cask>/sends/<uuid>.media`.
     - **Smali search if moved:**
       ```bash
       grep -rn '"sends"\|MsgrQuicksnapUploadRecord' smali_out/
       ```
       Trace where the `File` inside `"sends"` is passed into the upload step.
  3. **Corner-arc caption view & static drawable factory:**
     - View: `com.facebook.messaging.quicksnap.creation.ui.MsgrQuicksnapCornerArcCaptionView`
       - Any 1-arg `(String) -> Unit` method receives the user's caption text.
       - Holds a `Drawable` field (obfuscated `LX/QQT;`) that draws curved corner-arc text via `Canvas.drawTextOnPath`.
     - **Static read-only factory (no `×` delete button):**
       - On that `Drawable` class, look for the `public static` method with signature `(Context, Typeface, String, int) -> Drawable`. It passes `null` for the close-button icon and sets the read-only flag (`true`).
     - **Smali search if renamed:**
       ```bash
       grep -rn "drawTextOnPath" smali_out/
       ```
       Look for the `Drawable` subclass calling `Canvas.drawTextOnPath` and check its static factory method `(Context, Typeface, String, int)`.
  4. **GraphQL publish (clears `savedCaption`):**
     - `com.facebook.messaging.quicksnap.creation.engine.datasource.MsgrQuicksnapSendPublishRemoteDataSourceImpl`
     - **DexKit fingerprint:** Method using strings `"caption"`, `"audience_id"`, `"media_id"`.

---

### E. View-Once Photos & Videos in Chat (`MessengerInstants.kt`)
- **Target viewer fragments:**
  - `com.facebook.messaging.media.viewer.fragment.mediaview.MediaViewFragment` (used by modern E2EE/Armadillo View-Once in chat)
  - `com.facebook.messaging.media.ephemeralmedia.viewer.EphemeralMediaViewerFragment` (legacy ephemeral viewer)
  - Attach the download button to `dialog.window.decorView` (a `FrameLayout`) when `getDialog() != null`, otherwise `getView()`.
- **How media is captured (version-independent Android SDK hooks):**
  - **View-Once Photos:**
    1. Dynamically inspects `MediaMessageItem` fields on the fragment -> calls 0-arg methods returning `Uri`, `MediaResource`, or `Message`.
    2. Fallback: hooks `BaseCanvas` / `BaseRecordingCanvas` / `Canvas.drawBitmap` and `ImageDecoder.decodeBitmap` while the viewer is open, keeping the largest non-screen-sized bitmap.
  - **View-Once isolation (`isViewOnceMediaViewer`, `v2.6.4-beta6`):** `EphemeralMediaViewerFragment` is always enabled; shared `MediaViewFragment` is strictly gated by inspecting `arguments` (`view_once`/`ephemeral` flags, `message_key`, `media_message_items_key`), `MediaMessageItem`, and `EphemeralMediaData`/`EphemeralMediaType`/`EphemeralMediaState` (zero hardcoded obfuscated names) so normal photos/videos never show the View-Once button or write `gsf_vo_video.mp4`.
  - **View-Once Videos:**
    - Messenger plays E2EE View-Once videos via HeroPlayer/ExoPlayer, which opens the decrypted local MP4 directly.
    - While a real View-Once viewer is active (`ephemeralActive == true`, skipping `gsf-*` module threads), hooks `FileInputStream`, `RandomAccessFile`, and `ParcelFileDescriptor.open`, checks bytes `4..7 == "ftyp"` (ISO BMFF / MP4 header), reassembles multi-chunk ExoPlayer `.v3.exo` files in offset order into `cacheDir/gsf_vo_video.mp4` (skipping redundant re-assembly when total chunk size is unchanged), and prioritizes this decrypted local MP4 before `MediaMessageItem` reflection.
  - **View-Once Infinite (`installViewOnceInfinite`, `v3.0.7`):**
    - `msgr_vo_sdk_binder_v1` — DexKit: `usingStrings("SdkViewOnceActionSendBinder", "openedViewOnceMessage: type=VIEW_ONCE_ACTION otid=")`, `returnType = void`, skipping abstract/synthetic/`$t`-merged classes.
    - `msgr_vo_mdcore_binder_v1` — DexKit: `usingStrings("MDCoreViewOnceActionSendBinder", "raven_view_non_otid_target")`, `returnType = void`, skipping abstract/synthetic/`$t`-merged classes.
    - `MailboxFeature.safeDispatchToDbConnectionAndResolve` — direct hook filtered to argument `"TamClientThreadUpdateEphemeralMediaStatus"`.
    - `UpdateEphemeralMediaStateRemoteDataSource` & `UpdateEphemeralMediaStateRepository$updateEphemeralMediaState$1` (`invokeSuspend`) — Open Chat / Broadcast SDK state update block.
    - `EphemeralMediaData` constructor guard — forces `SEEN` / `REPLAYED` / `EXPIRED` back to `UNSEEN`.
    - Reports failure via `PatchMonitor.reportFailure("Messenger View-Once Infinite", Prefs.MESSENGER_VIEW_ONCE_INFINITE)` if `hookedCount == 0 || binderHooks == 0`.
  - **View-Once Recall Metadata Key (`msgr_ar_vo_meta_key_v1`, `v3.0.7`):**
    - Resolved via `Resolver.resolveClass()` from the method using `"click_seen_view_once_media"` and `"click_unseen_view_once_media"`, matching the self-typed non-enum singleton class implementing `MessageMetadataKey` (`unsentMetaKey`'s interface).
  - **Cold-Start View-Once Metadata Extractor (`msgr_ar_vo_meta_extractor_v1`, `v3.0.7`):**
    - Resolved from the `<init>(ThreadKey)` constructor referencing `viewOnceMetaKey`, selecting its 8-arg method with `param[7] == int`. Reports failure via `PatchMonitor.reportFailure("Messenger Anti-Recall (View-Once extractor)", Prefs.MESSENGER_ANTI_RECALL)` if missing.
- **Smali search if viewer fragment is renamed:**
  ```bash
  grep -rn "EphemeralMediaData\|MediaMessageItem" smali_out/
  ```

---

### F. Messenger Video Instants (`Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD`, `MessengerInstants.kt`) — *Unstable / GUI Unlocked*
- **Composer hold-to-record & video MobileConfig gates:**
  - **DexKit fingerprint:** Find the recording-start method using string `"Failed to snapshot recording capture attribution"`, then resolve its invoked `(FbUserSession) -> boolean` gate method (`X.1tb.A0L` in `590.0.0.61.199`) and force it to `true`.
  - Also unlocks `0x2101049600043e43L` (`fetch_quicksnap_video`), `0x101022700c3228fL` (video prefetch), `0x101059100114bf0L` (video caption burn-in), `FBQuicksnapArchiveByNodeIdQuery` archive video gate, and forces `fetch_quicksnap_video = true` on `GraphQlQueryParamSet` (`usingStrings("fetch_quicksnap_video")`).
- **Feature-gate helper (`X.Rxu`):**
  - **Structural reflection:** From `MsgrQuicksnapComposerFragment`, find the 0-arg getter returning a class that exposes both a static `(MsgrQuicksnapComposerFragment) -> boolean` method and 3+ `(FbUserSession) -> boolean` methods (plus `(Context, FbUserSession) -> Boolean`), forcing them to `true` / `Boolean.TRUE`.
- **Preview, capture guards & upload pipeline:**
  1. **Looping video preview:** Plays queued gallery videos in a muted looping `TextureView` + `MediaPlayer` over the camera preview (`previewViewRef`), cleared after upload.
  2. **Tap/hold mismatch guards:** Blocks hold-to-record (`MsgrQuicksnapComposerFragment` touch builder) when a photo is queued and blocks tap-to-photo (`ImmersiveCenterRing` `OnTouchListener`) when a video is queued.
  3. `com.facebook.messaging.quicksnap.usecase.creation.undo.MsgrQuicksnapSendOperationOwner`: hook the `(RtE, SwV, long, long) -> boolean` method to replace `durationMs` (`args[3]`) and the matching `long`/`Long` field on `SwV` before `VideoPreparation` / `MsgrQuicksnapCreationInfo` / Archive read it.
  4. `com.facebook.messaging.quicksnap.creation.engine.MsgrQuicksnapCaptureSendActionsImpl`: hook the 11-arg `attachMedia` static methods to overwrite the cache `.mp4` and update `durationMs` (`args[8]`).
  5. `com.facebook.messaging.quicksnap.creation.engine.steps.MsgrQuicksnapUploadStep`: preserves Messenger's transcoded MP4 once `attachMedia` has replaced it, and falls back to syncing the video file / generating a JPEG cover from frame 0 if needed.
- **Known limitations:** GUI and upload pipeline are unlocked, but server-side persistence/rendering is unstable (uploaded videos return `MsgrQuicksnapCardMedia = null` from `FBQuicksnapAudienceDialCreateMutation` and disappear after ~10 minutes; video captions may not render).

---

### G. Messenger Instant Camera Filters (`Prefs.MESSENGER_INSTANTS_FILTERS`, `MessengerInstants.kt`)
- **What it unlocks:** `MsgrQuicksnapSwipeFilterController` (swipe left/right on the QuickSnap camera preview for filters, `applied_filter` in publish, `MsgrInstantsFilterDetailsSheet` in viewer).
- **DexKit fingerprint:** Find methods `usingNumbers(0x101043a00033aa3L)`, extract their invoked `com.facebook.mobileconfig.factory.MobileConfigUnsafeContext` `boolean` method whose last parameter is `long`, and force the return value to `true` when `args.lastOrNull() == 0x101043a00033aa3L`.

---

### H. Live Photo / Motion Photo Detection (`LivePhotoHelper.kt`)
- Shared by `MessengerInstants.kt` (when `MESSENGER_INSTANTS_VIDEO_UPLOAD` is enabled) and `InstagramInstants.kt`.
- Detects embedded MP4 streams inside picked JPEG/HEIC Motion Photos via XMP offsets (`MicroVideoOffset` / `Container:Directory` `video/mp4`) with an `ftyp` MP4 box byte-scan fallback, verified by `MediaMetadataRetriever`.
- Prompts **Send as Photo** or **Send as Video** (opening `VideoCropDialog` on Video) before queuing the preview.

---

### I. Messenger Note Photo Download (`Prefs.MESSENGER_NOTES_DOWNLOAD`, `MessengerNotes.kt`)
- **DexKit fingerprint:** Resolves `StatusViewerBottomSheetFragment.onViewCreated(View, Bundle)` via `usingStrings("mode_type", "shared_audience_text", "fetch_by_id_tap_ms")` (plus legacy `StatusViewerBottomSheet` fallback).
- **Extraction & UI:** Skips `mode_type == "self"`, reads `Note` from `arguments` / fragment / `StatusViewerViewModel`, extracts `https://` URLs from `StatusPhotoElementModel`, `StatusGifElementModel`, and `GIFMetadata`, and attaches a **Save Photo** overlay button to save directly to `Pictures/MessengerNotes`.

---

## 3. Instagram QuickSnap (Instants) Hooks (`InstagramInstants.kt`)

Instagram's Instants feature is internally named **QuickSnap** (`com.instagram.quicksnap.*`) and uses Jetpack Compose hosted inside unobfuscated Android view containers. All hooks resolve **structurally at runtime** with zero hardcoded obfuscated names:

### A. Viewer UI & Download (`Prefs.INSTAGRAM_INSTANTS_DOWNLOAD`)
- **UI anchor:** Hooks `androidx.fragment.app.Fragment.onResume()` / `onPause()` / `onDestroyView()` and identifies QuickSnap viewer Fragments structurally via unobfuscated `Bundle` argument keys (`quick_snap_*` / `quicksnap_*`) and `com.instagram.quicksnap.*` field types. Attaches Download (`stat_sys_download`) and Vault (`ic_menu_recent_history`) buttons to the host `Activity`'s `decorView`, toggling cleanly with Camera buttons when `QuickSnapCoverFrameLayout` attaches/detaches and ignoring delayed `onDestroyView()` calls from previous Fragments.
- **Media extraction:**
  - `com.instagram.quicksnap.viewer.viewmodel.QuickSnapConsumptionViewModel`: hooks constructors (captures `UserSession.userId`) and non-synthetic methods accepting a QuickSnap item or taking/returning `List` (explicitly excluding the `DirectShareTarget` helper to prevent recursion, offloading extraction to a background executor, and caching extracted items in a `WeakHashMap`).
  - Extracts photo URLs via `com.instagram.feed.media.MediaExtKt`'s static `(Media, int) -> ExtendedImageUrl` helper (`ImageUrl.getUrl()`, with a fallback scanning `Media`'s declared fields for `ImageUrl` when `MediaExtKt` is obfuscated, e.g. `LX/03My;` in `458.0.0.58.163`), and video URLs by scanning `Media` / `VideoVersion.getUrl()` for `.mp4` URLs.
  - Saves via `InstantsVault.saveToGallery(...)` (`MediaStore` -> `Pictures/GroupStickerFix` or `Movies/GroupStickerFix`).

### B. Persistent Instants Vault (`Prefs.INSTAGRAM_INSTANTS_VAULT`)
- **Background + viewer capture:** Hooks both `QuickSnapConsumptionViewModel` and `com.instagram.quicksnap.data.repository.QuickSnapRepository` non-synthetic methods to capture prefetched and viewed QuickSnap `Media` items.
- **Sender & self-skip:** Extracts sender username via `User.getUsername()` or `QuickSnapConsumptionViewModel`'s unique static `DirectShareTarget` factory; compares `ownerId` (from `Media` ID `<mediaId>_<ownerId>` or `User` ID) against `UserSession.userId` so the user's own Instants are skipped.
- **Storage & UI:** Shares `InstantsVault.kt` (`filesDir/gsf_instants_vault/`) and `InstantsVaultDialog.kt` with Messenger.

### C. Gallery Upload (`Prefs.INSTAGRAM_INSTANTS_UPLOAD`)
- **Camera UI anchor:** `com.instagram.quicksnap.camera.ui.QuickSnapCoverFrameLayout` (`View.onAttachedToWindow` / `onDetachedFromWindow` + `dispatchDraw(Canvas)`). Adds Gallery (`ic_menu_gallery`) and Vault buttons to `decorView`, and draws the live preview `Bitmap` directly in `dispatchDraw(Canvas)` clipped to `QuickSnapCoverFrameLayout`'s internal squircle `Path` at `(getHorizontalMarginPx(), getVerticalCropOffsetPx(), getPreviewSizePx())`.
- **Photo capture swap:**
  - `com.instagram.quicksnap.camera.hq.QuickSnapStillRenderer`: structurally hooks methods accepting `(Bitmap, FilterModel, ...)` (HQ camera path).
  - `com.instagram.quicksnap.camera.domain.QuickSnapCameraViewModel`: structurally hooks methods accepting `(Context, Bitmap, ...)` (both preview helper and upload method). Replaces the `Bitmap` argument with an EXIF-oriented, center-cropped `Bitmap` matching the camera `Bitmap`'s exact `(width, height)`.
- **Video capture swap & 1:1 cropper (`VideoCropDialog.kt`):**
  - Picking a video launches `VideoCropDialog` with a live looping `TextureView` preview inside a 1:1 square frame (drag to pan) and a hardware `MediaCodec` + OpenGL ES (`EGL14`/`GLES20`) transcoder that outputs a `720×720` square MP4 while copying the original audio track untouched.
  - Structurally hooks `QuickSnapCameraViewModel$onVideoRecorded$2`, `QuickSnapCameraViewModel$onVideoRecorded$2$1`, and `QuickSnapCameraViewModel`'s `(Context, Bitmap, ..., File, ...)` upload method to swap the `File`, duration, and cover `Bitmap`, clearing the camera's `Float` vertical crop offset while preserving Instagram's 1:1 target dimensions.
  - Blocks tap-to-photo when a video is queued and blocks hold-to-video (`onVideoRecorded$2.invokeSuspend`) when a photo is queued.

---

### D. Shared Instants Vault & Hardware Camera Pause Internals (Maintainer / AI Docs)
- **Storage & Backup/Restore (`InstantsVault.kt`, `InstantsVaultDialog.kt`):**
  - Strictly private internal storage (`filesDir/gsf_instants_vault/`). Zero automatic writes to `/sdcard/Documents` (avoids Android FUSE UI latency and accidental deletion from file managers).
  - One-time read-only re-import (`.gsf_reimported_internal_v1`) copies any missing items/avatars/index entries from legacy `Documents/GroupStickerFix/gsf_instants_vault/<pkg>/` into private internal storage.
  - **Backup ZIP** (`exportBackupZip` → `Downloads/GroupStickerFix/InstantsBackup_<ts>.zip`) exports `index.json`, media files, and `avatars/`.
  - **Restore ZIP** (`importBackupZip` via `ACTION_OPEN_DOCUMENT`, `REQ_RESTORE_VAULT_ZIP = 0x4755`) validates paths against Zip Slip, skips existing files, and merges `index.json` by `id`.
  - **UI performance (`InstantsVaultDialog.kt`):** uses `CellHolder` view recycling, `128`-entry LRU thumbnail/avatar caches, negative missing-avatar caching, deduplicated in-flight decoding, and async avatar loading so zero disk I/O runs on the UI thread.
- **Vault hardware camera auto-pause (best-effort; intentionally omitted from user release notes):**
  - `InstantsVaultDialog.show(ctx, pauseCamera = ...)` invokes `pauseCamera()` before `dialog.show()` and invokes the returned `resumeCamera()` callback in `setOnDismissListener`.
  - **Messenger (`MessengerInstants.kt`):** tracks unobfuscated `com.facebook.messaging.quicksnap.creation.composer.camera.SimpleCameraFragment` (`onResume`/`onPause`/`onDestroyView`), calls `SimpleCameraFragment.onPause()` on open and `onResume()` on dismiss (guarded by `inSyntheticCameraToggle` and `vaultOpenCount`; re-pauses on `onResume` if returning from background while Vault is open).
  - **Instagram (`InstagramInstants.kt`):** tracks the QuickSnap camera/unified fragment structurally via `androidx.fragment.app.Fragment.onResume` (`isQuickSnapCameraFragment`, matching `QuickSnapCameraViewModel` or `quicksnap` fields/args/module name). Resolves R8-obfuscated `LifecycleRegistry` instances from `mViewLifecycleOwner`/`getViewLifecycleOwner()` and `mLifecycleRegistry`/`getLifecycle()` structurally by locating the `(Enum[7]) -> void` method (`handleLifecycleEvent(Lifecycle.Event)`) and reading 5-constant `Lifecycle.State` enum ordinals. Dispatches `ON_PAUSE` → `ON_STOP` + `camFrag.onPause()` on open and `camFrag.onResume()` + `ON_START` → `ON_RESUME` on dismiss (never touching the `Activity`'s own `LifecycleRegistry`). Guards resume with `cameraFragPausedByRealLifecycle`, `getActivity()`, and `isAdded`/`isResumed != false`.

---

## 4. Unlock App Icons (Facebook, Messenger, Instagram) — `AppIconsUnlock.kt`

All three apps use **DexKit** (`Resolver.resolve`) with zero hardcoded obfuscated class/method names. Every sub-hook installs independently so a mismatch in one lookup does not block the others.

### A. Facebook (`com.facebook.katana` — `installFacebook`)
- **Caches:** `fb_app_icons_v2`, `fb_app_icons_listener`
- **Target 1 — Benefit checker (`SubsBenefitStatusChecker`):**
  - **DexKit fingerprint:** `ClassMatcher.create().usingStrings("SubsBenefitStatusChecker")`, then all declared methods matching `paramTypes(String::class.java).returnType(Boolean::class.javaPrimitiveType!!)`.
  - **Behavior:** Forces `true` whenever `args[0] == "CUSTOM_APP_ICON"`.
- **Target 2 — Settings bookmark visibility (`shouldShowChangeAppIconBookmark*`):**
  - **DexKit fingerprint:** `MethodMatcher.create().name("shouldShowChangeAppIconBookmark", StringMatchType.StartsWith).returnType(Boolean::class.javaPrimitiveType!!)` (prefix match avoids coupling to Kotlin module-mangling suffixes).
  - **Behavior:** Forces `true`.
- **Target 3 — Async benefits callback (`ChangeAppIconFragment` `benefitsListener`):**
  - **DexKit fingerprint:** `MethodMatcher.create().paramTypes(Set::class.java).returnType(Void.TYPE).usingStrings("fb_app_icon_selection_screen", "CUSTOM_APP_ICON")`.
  - **Behavior:** Adds `"CUSTOM_APP_ICON"` to the incoming `Set<String>` before the listener runs, preventing later subscription refreshes from reverting the picker to locked.
- **Target 4 — Shared anti-revert guards (all 3 apps: FB / Messenger / Instagram):**
  - **Caches:** `fb_app_icons_provider_v1` / `msgr_app_icons_provider_v1` / `ig_app_icons_provider_v1` and `fb_cmp_guard_v1` / `msgr_cmp_guard_v1` / `ig_cmp_guard_v1`.
  - **`SUBSBenefitDataProvider` (`installSubsBenefitProviderHook`):** `MethodMatcher.create().paramTypes(String::class.java).returnType(Boolean::class.javaPrimitiveType!!).usingStrings("SUBSBenefitDataProvider")`. Forces `true` for `"CUSTOM_APP_ICON"`.
  - **`AppComponentManager` update guard (`installComponentManagerIconGuard`):** `MethodMatcher.create().usingStrings("cmp_manager.persist_state")`. Tracks re-entrant call depth (`cmpManagerDepth`) and intercepts `PackageManager.setComponentEnabledSetting` on protected launcher aliases so app updates / background checks never reset the chosen icon back to default.
- **Smali search if changed:**
  ```bash
  grep -rn "SubsBenefitStatusChecker\|fb_app_icon_selection_screen\|shouldShowChangeAppIconBookmark\|SUBSBenefitDataProvider\|cmp_manager.persist_state" smali_out/
  ```

### B. Messenger (`com.facebook.orca` — `installMessenger`)
- **Cache:** `msgr_app_icons`
- **Target — `AppIconManager`:**
  - **DexKit fingerprint:** `ClassMatcher.create().usingStrings("com.facebook.orca.LauncherAliasClassicBlue")`, then all declared methods matching `returnType(Boolean::class.javaPrimitiveType!!).usingStrings("CUSTOM_APP_ICON")`.
  - **Behavior:** Forces `true`, unlocking both the Me Settings entry (`AppIconSetting`), `AppIconSettingFragment`'s icon grid, and preventing the `onStop` rollback observer from resetting the chosen icon to `default`.
- **Smali search if changed:**
  ```bash
  grep -rn "LauncherAliasClassicBlue\|msgr_app_icon_selection_screen\|AppiconKillSwitch" smali_out/
  ```

### C. Instagram (`com.instagram.android` — `installInstagram`)
- **Caches:** `ig_app_icons_v3`, `ig_app_icons_launcher_v3`, `ig_settings_root_v3`
- **Target 1 — Master benefit checks (`ig_app_icons_v3`):**
  - **DexKit fingerprint A (deep-link router):** `MethodMatcher.create().usingStrings("custom_app_icon", "os_app_shortcut")`, then scan `invokes` for `(?, UserSession) -> boolean` (`paramCount == 2`, `paramTypeNames[1] == "com.instagram.common.session.UserSession"`).
    - Note: The router checks this 2-arg `(Enum, UserSession) -> boolean` helper directly rather than `AuraAppIconPickerFragment`'s 1-arg wrapper. At runtime `isCustomAppIconEnum(args[0])` checks enum name / `toString()` / `String` fields for `"CUSTOM_APP_ICON"` before forcing `true`.
  - **DexKit fingerprint B (picker fragment):** `ClassMatcher.create().usingStrings("AuraAppIconPickerFragment")` → `onViewCreated` → scan `invokes` for `(UserSession) -> boolean` (`paramCount == 1`). Verifies `Modifier.isStatic(m.modifiers)` via reflection after resolution (not on DexKit invoke stubs).
- **Target 1c — Subscription rollback blocker (`ig_app_icons_rollback_v1`):**
  - **DexKit fingerprint:** `ClassMatcher.create().usingStrings("AuraAppIconSwitchManager")` → methods matching `(Context, ?, UserSession, String, boolean) -> void`.
  - **Behavior:** Cancels the call (`param.result = null`) whenever `args[3] == "subscription_rollback"`.
- **Target 2 — Native launcher shortcut intercept (`ig_app_icons_launcher_v3`):**
  - **DexKit fingerprint:** From the same `"custom_app_icon"` + `"os_app_shortcut"` router method, scan `invokes` for `(Activity, UserSession, String) -> void` (fallback: method with that signature that invokes `AuraAppIconPickerFragment.<init>`).
  - **Behavior:** Intercepts the call (`param.result = null`) and opens our Material 3 Expressive preview dialog directly instead of Instagram's server-gated GraphQL sheet. Also hooks `Activity.onCreate`, `onNewIntent`, and `onResume` as a non-destructive fallback (never clearing `intent.data`) with an 800 ms debounce (`igDialogShownAt`).
- **Target 3 — Root "Settings and activity" top-right overlay (`ig_settings_root_v3`):**
  - **DexKit fingerprint:** `ClassMatcher.create().usingStrings("screen_id", "new_settings_session")` → `onCreateView(LayoutInflater, ViewGroup, Bundle) -> View`.
  - **Why DexKit instead of view-tree text polling:** Instagram's `SettingsScreenFragment` renders a Jetpack `ComposeView` with no `android.widget.TextView` children for `"Settings and activity"`.
  - **Root-screen gating:** Strictly checks `frag.getModuleName().equals("main_settings_screen", ignoreCase = true)` or `(arguments.getSerializable("screen_id") as? Enum<*>)?.name == "MAIN_SETTINGS_SCREEN"`. Wraps the returned `ComposeView` in a `FrameLayout` with a top-right **App Icon** pill aligned via `rootWindowInsets?.systemWindowInsetTop` (fallback `status_bar_height`).
- **Dynamic alias discovery & real icon previews:**
  - Queries `PackageManager.queryIntentActivities(Intent(ACTION_MAIN).addCategory(CATEGORY_LAUNCHER).setPackage(pkg), MATCH_DISABLED_COMPONENTS)` to dynamically discover all `MainTabActivity.*` aliases (skipping `bipSplashSmokeTest` and unrelated third-party prefixes like `hushgram_`), preserving friendly labels for known suffixes and auto-formatting any newly added aliases.
  - Disabled launcher aliases throw `NameNotFoundException` under `PackageManager.getActivityIcon(ComponentName)`. Always load previews with `pm.getActivityInfo(ComponentName(pkg, alias), MATCH_DISABLED_COMPONENTS).loadIcon(pm)`.
  - Applying an icon enables the chosen alias, disables all other `MainTabActivity.*` launcher aliases (preventing duplicate home-screen icons), and saves it in Instagram's local prefs (`gsf_ig_app_icon`) so it persists across restarts on both LSPosed and non-root LSPatch.
- **Smali search if changed:**
  ```bash
  grep -rn "os_app_shortcut\|AuraAppIconPickerFragment\|AuraAppIconSwitchManager\|subscription_rollback\|new_settings_session\|MAIN_SETTINGS_SCREEN" smali_out/
  ```

---

## 5. Messenger Anti-Recall & Recalled Borders (`MessengerAntiRecall.kt`)

> **Detailed guide:** See [MESSENGER_ANTI_RECALL.md](MESSENGER_ANTI_RECALL.md) for the full up-to-date pure-DexKit architecture, `content_type=1` vs `content_type=0` photo resolution, `null` TAM key rewriting + real JPEG bounds + unique UUID + stale `A00`/`A0A`/`A0B` clearing, bounded `tam-retry` mirroring, `1-UUID` TAM backfill, `.bak`-backed auto-renewing cold-start templates (`pump_template.json`, `{photo,open_photo}_template.json`, `{video,open_video}_template.json`, `{doc,open_doc}_template.json`, `{sticker_asset,open_sticker_asset}_template.json`, `{gif,open_gif}_template.json`, `attach_type_meta.json`), `voMeta` View-Once preservation, `edits` render-time history, `msgr_ar_cold_attach_v1`, local Open/Group & E2EE video saving (50 MB cap, `.v3.exo` assembly, `clampPartialMp4()` for 30s+ videos, HTTP `Range` resume, `mvhd` duration fix), purely passive `addObserver` background pump (zero synthetic `reqFetch(0)` calls), full `XMA`/link capture (`l.facebook.com` unwrapping & metadata/`access_token` filtering), lock-free `HookPrefs` pipeline, and porting/debugging checklist.

All anti-recall and border hooks are **100% pure DexKit** (zero hardcoded obfuscated class, method, or field names) and support both **Open Chats** and **E2EE Armadillo chats**.

- **Prefs toggles:**
  - `Prefs.MESSENGER_ANTI_RECALL` — keeps recalled messages/media visible and archives them in the local Disk Vault.
  - `Prefs.MESSENGER_ANTI_RECALL_BORDER` — separate toggle controlling recalled borders (gated by `isBorderEnabled()`, requiring both toggles on).

### End-to-End Messenger Pipeline
```text
MessageList (8GR impls: isUnsent / Ebo / EXX / row getters)
  └─> MailboxMessagesAdapter (static 8-arg row builder)
        └─> Message model (baseMsg / Text / Photo / Video / Audio / Doc / Sticker / StickerAsset / Xma / Tombstone)
              └─> ThreadViewGroupSection / DataDiffSection / DiffUtil.Callback.areContentsTheSame
                    └─> MessageRowComponent (KComponent.isEquivalentProps)
                          └─> RenderMessageOrchestrator.renderMessage
                                ├─> Renderer (BTR -> enum name: EMOJI_MESSAGE, LOCAL_HOTLIKE_MESSAGE, ...)
                                └─> Decorators (CornersOutline / RoundedCorners / fallback Proxy)
                                      └─> BorderComponent -> 4-arg primitive comp -> singleton factory(Context) -> Border Drawable.draw(Canvas)
```

### A. `isUnsent` & Core / ContentType / ID / Timestamp Getters
- **`msgr_ar_is_unsent_v1`:**
  - Anchor fallback builder via `usingStrings("Got unknown message in prod build", "isUnsent", "messageContentType", "messageContentSubtype")` with `paramCount == 8` → extracts `attachmentListIface = param[0]`, `messageListIface = param[1]`, `msgBuilderBase = returnType`.
  - Finds the attachment dispatcher (`paramCount == 8`, `returnType == msgBuilderBase`, `param[0] == attachmentListIface`, `param[1] == messageListIface`, invoking another 8-arg method with the same signature).
  - Intersects `(int) -> boolean` calls on `messageListIface` between fallback builder and dispatcher → unique `isUnsent(int)` method name.
  - Hooks every concrete class implementing `messageListIface` (`afterHookedMethod`): records row keys in `recalledKeys`, and flips `param.result = false` when `hasText || hasSticker || hasAttach`.
- **`msgr_ar_core_getters_v1`:**
  - `hasAttachments(int): boolean` = `(dispatchBools - isUnsentName).first()`.
  - `text(int): String` = from `TextMessage` (`usingStrings("[TextMessage text=")` → 1-arg `<init>` builder → 4-arg helper returning builder whose first param is `messageListIface`).
  - `stickerId(int): Long` and `senderId(int): long` = unique matching invokes on `messageListIface` inside fallback builder.
- **`msgr_ar_ctype_v1`:**
  - `contentType(int): int` = 8-arg builder returning `msgBuilderBase` with `usingStrings("Could not find learn more CTA in String")`.
  - `contentSubtype(int): int` = 8-arg builder returning `msgBuilderBase` with `usingNumbers(0x2f)` and exactly 1 `(int)->int` invoke on `messageListIface`.
- **`msgr_ar_ids_v1`:** `(int)->String` invokes on `messageListIface` inside the 8-arg builder that calls `AudioBuilder.<init>`.
- **`msgr_ar_ts_v1`:** Most frequently invoked `(int)->long` (excluding `senderId`) inside the 8-arg helper called by `MailboxMessagesAdapter` (`param[0] == FbUserSession`, `param[1] == messageListIface`).
- **Smali search if changed:**
  ```bash
  grep -rn "Got unknown message in prod build\|Could not find learn more CTA in String\|\[TextMessage text=\|\[AudioMessage uri=" smali_out/
  ```

### B. Poison Metadata Keys & E2EE Deleted Flags
- **`msgr_ar_poison_meta_v2`:**
  - Finds both `unsentMeta` and `deletedMeta` extractors: 8-arg methods returning metadata (NOT `msgBuilderBase`), `param[1] == messageListIface`, `param[6] != "int"`, `param[7] == "int"`.
  - `unsentMeta` invokes `isUnsent` (exactly 1 invoke on `messageListIface`).
  - `deletedMeta` matches `unsentMeta`'s `returnTypeName` & `name`, invokes `contentSubtype`, and invokes exactly **2** `(int)->boolean` methods on `messageListIface`.
  - Extracts each metadata key object via the extractor class's 0-arg key getter.
  - On restore (`copyBaseBuilderFields` / `withRecalledPrefix` / `cloneRecalledMessage`), `sanitizeBuilderMetadataMaps(builder, stripSpannable = true)` removes `unsentMetaKey`, `deletedMetaKey`, and any metadata entry holding an `android.text.Spannable` field (removes `"Message deleted"` overlay after restart).
- **`msgr_ar_deleted_flags_v1`:**
  - Resolves `[isUnsentIfaceMethod, deletedBool1Method, deletedBool2Method]` on `messageListIface` from the same `unsentMeta` / `deletedMeta` anchors.
  - Inside `adapterHook` (where `inHook == true`, so `isUnsentIfaceMethod` reads the raw unflipped flag), checks: `isTombstone || isE2eeUnsend || hasPoisonMetadata(msg) || rawUnsent || (senderId != 0L && (rawDeleted1 || rawDeleted2)) || keyHit`.
- **Smali search if changed:**
  ```bash
  grep -rn "Message deleted\|isUnsent" smali_out/
  ```

### C. ThreadView Message Models, `DocMessage` & Adapter
- **`msgr_ar_models_v1`:** Resolves `toString(): String` anchors:
  - `"[TombstoneMessage snippet="`
  - `"[TextMessage text="` (also records `styleInt: int` and `flagBool: boolean` emoji-only flag)
  - `"[PhotoMessage photoCount="`
  - `"[VideoMessage videoAttachment="`
  - `"[AudioMessage uri="`
  - `"[StickerMessage stickerId="` (persists `strs`, boxed `Boolean`, and superclass `String` ID so Like 👍 / stickers survive restarts even without `Parcelable`)
  - `"[StickerAssetMessage photoUri="`
  - `"[XmaMessage title="`
- **`msgr_ar_doc_model_v1`:** 8-arg builder returning `msgBuilderBase` invoking `com.facebook.xapp.messaging.threadview.model.doc.Doc.<init>` → resolves the 0-arg builder `<init>` → 1-arg `DocMessage.<init>`.
- **`msgr_ar_adapter_v1`:** Class `usingStrings("MailboxMessagesAdapter", "MailboxMessageListAdapter.adapt")` → static 8-arg method where `param[1] == Capabilities`, `param[2] == adapterCls`, `param[6] == "int"`, `param[7] == "int"`.
- **Disk Vault:** `filesDir/gsf_recalled_vault/{records,media}` (max `15,000` records, `50 MB` single / `150 MB` total mirrored media). Refreshes mtime on restore and prevents `TEXT` records from overwriting richer media/sticker entries.
- **Smali search if changed:**
  ```bash
  grep -rn "MailboxMessageListAdapter.adapt\|\[TombstoneMessage snippet=\|\[StickerMessage stickerId=\|\[VideoMessage videoAttachment=" smali_out/
  ```

### D. Notification Capture & Anti-Retraction
- **`msgr_ar_msg_text_v1`:** 0-arg methods on `com.facebook.messaging.model.messages.Message` returning `SecretString` using exact strings `"text"` and `"snippet"`.
- **`msgr_ar_notif_v1`:**
  1. `NotificationRecaller`: `usingStrings("NotificationRecaller", "Original notification has no small icon, cannot repost")` → forced to `false`.
  2. `MessagesNotificationManager`: `usingStrings("messenger_android_unsend_notificaiton_retraction", "UnsendMessage")` *(note Meta's `notificaiton` spelling)* → captures pre-open notification text keyed by `mid.`/`m_`.
  3. Notification clear helper `(FbUserSession, ThreadKey, String) -> void` invoked by (2) → blocked when `args[2] == "UnsendMessage"`.
- **Smali search if changed:**
  ```bash
  grep -rn "NotificationRecaller\|messenger_android_unsend_notificaiton_retraction\|UnsendMessage" smali_out/
  ```

### E. Native Litho Recalled Borders
- **`msgr_ar_border_providers_v1`:** Method with `paramCount == 6` and `usingStrings("CornersOutlineMessageRepliedToDecorator")` → invoked `(Context, Sa7) -> BorderConfig(int widthDp, int colorArgb)`. Hooks all concrete provider implementations.
- **`msgr_ar_border_meta_v1`:** Resolves `[repliedDeco, borderCompRender, orchestrator]`:
  - `BorderComponent`: `<init>(Component, float[], int, long)` invoked by `repliedDeco`, plus its 1-arg render method.
  - `RenderMessageOrchestrator`: static 6-arg method `usingStrings("RenderMessageOrchestrator.renderMessage", "No renderer found!")`.
  - Builds a dynamic `Proxy` fallback decorator for media types without a native `CornersOutline` decorator.
- **`msgr_ar_border_rounded_v2`:** Resolves `RoundedCornersDecorator` (same method name & 6-arg signature as `repliedDeco`, invoking the same `(CornerMask, boolean) -> float[]` radius helper and creating the 5-arg `(Component, ?, float[], boolean, boolean)` clip component) plus `Sa7.isSender(): boolean`. Extracts exact 8-float pixel corner radii from the clipped result.
- **`msgr_ar_border_deco_reg_v1`:** Resolves all implementations of the `(Renderer) -> Iterable` decorator registry invoked by `RenderMessageOrchestrator` and extracts `rendererGetTypeMethod` (returns enum name such as `"EMOJI_MESSAGE"`, `"LOCAL_HOTLIKE_MESSAGE"`). Inserts the fallback border decorator guarded by `isBorderAlreadyApplied(sa7)`.
- **`msgr_ar_border_drawable_v1`:** Resolves the native border `Drawable` from the border component (`borderCompRender` → 4-arg primitive component → static singleton field → `(Context)` factory → `Drawable` subclass). As of **v2.6.3**, standalone emojis, `LOCAL_HOTLIKE_MESSAGE`, and hotlike 👍 stickers use the **same standard rounded red border as stickers** (no special amber-orange dashed pill override).
- **Smali search if changed:**
  ```bash
  grep -rn "CornersOutlineMessageRepliedToDecorator\|RenderMessageOrchestrator.renderMessage\|No renderer found!" smali_out/
  ```

### F. Deterministic Live-Recall Diffing
- **`msgr_ar_border_diff_v1`:**
  - `OnCheckIsSameContent`: 2-arg method returning `Object` with `usingStrings("ThreadViewGroupSection", "skip_layout_before_insert")`.
  - `MessageRowComponent`: 1-arg render method invoking `RenderMessageOrchestrator` → hooks superclass `isEquivalentProps(Component)`.
- **`msgr_ar_diff_cb_v1`:**
  - Class `usingStrings("DataDiffSection", "DataDiffSection:RenderInfoNull")` → invoked 3-arg `<init>(?, List, List)` callback class → superclass `(int, int) -> boolean` method invoking `Object.equals`.
- **`baseMsg.equals(Object)`:** Hooked directly on `baseMsgCls` (resolved via `TextMessage.superclass` / `TombstoneMessage.superclass`).
- **Critical pitfall (why `recalledMsgInstances` instead of `wasRenderedWithBorder`):** During live recall of E2EE TAM voice messages (`AudioMessage`) and files (`DocMessage`), MSYS emits rapid consecutive snapshots. A key-based `wasRenderedWithBorder` flag set by a preempted async layout caused the UI to keep showing the unbordered pre-recall message. Instead, only post-recall cloned/built `finalMsg` instances are placed in `recalledMsgInstances` (identity-only `WeakIdentityKey` inside `ConcurrentHashMap`), and all 4 diff hooks delegate to `shouldForceRerenderPair(sa7A, sa7B)`:
  - `recA != recB` → always `false` (forces re-render).
  - `recA == true && recB == true` → equal (no loop).
  - `sa7A === sa7B && !recA && isRecalledMsg(sa7A)` → `false` (forces re-render).
- **Smali search if changed:**
  ```bash
  grep -rn "ThreadViewGroupSection\|skip_layout_before_insert\|DataDiffSection:RenderInfoNull" smali_out/
  ```

### H. Headless `MailboxThreadDataSource` Pump (`msgr_ar_thread_source_v1`) & Media Mirroring
When a message arrives while the chat (or app) is closed (e.g., lock screen or another app), Messenger never constructs the thread view adapter so `adapterHook` would not run until the user opens the chat.
- **How we found it:**
  1. Traced `MailboxMessagesAdapter` (`X.5my.A00`) callers → `X.5n4.A6p` (`"MAILBOX_MESSAGE_LIST_ADAPT_START"`) → `X.5nz` (adapter input) → `X.5p7` (`MailboxOrca$ThreadViewDataObserverCallback`) → `MailboxThreadDataSource` (`X.5eu`).
  2. Verified on-device LSPosed logs showed `NotificationRecaller` fired (`blocked notification retraction`) on background pushes, so we also hooked Android's `NotificationManager.notify(String, int, Notification)` and checked direct `ThreadKey` fields on `NewMessageNotification`.
  3. On-device log `[msgr-ar] thread source ctor not found` caught that the constructor has **9** parameters (not 10), with `param[4] == long threadId`.
- **DexKit fingerprint (`msgr_ar_thread_source_v1`):**
  - Class `usingStrings("MailboxThreadDataSource", "addObserver: ")` → resolves:
    - `addObserver`: 1-arg method `usingStrings("addObserver: ")`
    - `removeObserver`: 1-arg method `usingStrings("removeObserver: ")`
    - `requestFetch`: `(int) -> void` method
    - Constructor: 9-arg `<init>` where `param[4] == long` (threadId)
- **Behavior:**
  1. Captures a template of the non-thread-specific constructor args from the first real thread open (`captured thread source template`).
  2. Triggers `pumpThread(tid)` from **three** sources:
     - `NotificationManager.notify(String, int, Notification)` (parses numeric thread ID from `tag`, `shortcutId`, `channelId`, or `extras`).
     - `MessagesNotificationManager` `onNewMessageNotification` (checks direct `ThreadKey` field on notification object and nested `Message.threadKey`).
     - `Activity.onResume` for recently notified thread IDs (`pumpRecentThreads`).
  3. Spawns a short-lived headless `MailboxThreadDataSource` with a dynamic `Proxy` no-op observer (reusing Messenger's real `args[3]` executor when available; debounced `3s` per thread, max `4` concurrent, `15s` TTL, `1.5s` boot delay skipped if template exists). Uses purely passive `addObserver` delivery (zero synthetic `requestFetch(0)` calls as of `v3.0.7`, avoiding `libstartup.so` `UtilityContext` spinlocks and network freezes). Gated by `Prefs.MESSENGER_ANTI_RECALL_BG_PUMP` (ON by default).
- **Media mirroring (`mirrorUriToVault` & `ArE2eeVideoDl.kt`):**
  - Collects `msys://`, `content://`, and `https://` URIs from Photo, Video, Audio, Doc, Sticker, and StickerAsset payloads and downloads/copies the bytes into `filesDir/gsf_recalled_vault/media/` (respecting `MAX_SINGLE_MEDIA_BYTES` / `MAX_TOTAL_MEDIA_BYTES`, `64 KB` buffer, `45s` timeout, HTTP `Range` resume, extension preservation, and `clampPartialMp4()` for 30s+ videos).
  - **`msgr_ar_e2ee_ds_v1` (`v2.6.4-rc2`+, extended for `DOC`):** Resolves `E2EEStreamingDataSourceInternal` via DexKit strings (`"E2EEStreamingDataSourceInternal"`, `"toggleIsCacheOnly is not supported for E2EEStreamingDataSource"`), hooks its 7-arg constructor to snapshot session args and its `open(DataSpec) -> long` method to detect `.tam-attachment/` videos (and queues `isDoc` URIs until a template is captured). For videos, after `.v3.exo` goes idle (`3s`), opens a fresh `DataSource` at the contiguous byte cursor (`(Uri, String?, Long, Long)`) and streams the remaining bytes straight to `<hash>_video.mp4` (`100%`) past ExoPlayer's ~50s / ~4.2 MB buffer ceiling, deleting `_play.mp4` and updating `records/*.json` atomically. For documents (`isDoc = true`), skips `.v3.exo`/MP4 clamping and streams straight to `<hash>_doc.<ext>`. Post-restart recalled videos still fall back to clamped `_play.mp4` because MSYS drops recalled metadata (`ErrorDomain Code=3`).
- **Cold-start template seeds & self-learning attachment types (`v2.6.4-beta5`+):**
  - Persists 12 version-tagged, `.bak`-backed, auto-renewing JSON files under `filesDir/gsf_recalled_vault/`: `pump_template.json`, `{photo,open_photo}_template.json`, `{video,open_video}_template.json`, `{doc,open_doc}_template.json`, `{sticker_asset,open_sticker_asset}_template.json`, `{gif,open_gif}_template.json`, and `attach_type_meta.json` (`{ver, col, saVal, phVal, gifVal}` — zero hardcoded JQL column indices). `photo_template.json` also rejects dirty E2EE parcels (`ints[5]/ints[6] != 0`).
  - **Documents / Files (`TYPE_DOC` / `5ng`):** Cold-start detects `ls://circleicon?icon=document`, `application/*`, `text/plain`, `text/csv`, or `DOC_FILE_EXT_REGEX` and rewrites template fields structurally by type/value (`rewriteDocTemplateFields()`, zero hardcoded field names). Live Open/Group `XMA` (`5nh`) document rows are converted by `buildOpenDocSnapshotFromXma()` during archiving (scanning `msg` and falling back to `attRs`), while Case B `preferDiskDoc` skips stale `5nh` entries in `liveCache` so recalled Open/Group files render as native `5ng` bubbles backed by local `file://` storage (non-recalled live files stay native `5nh`). `rebuildDocMessage()` updates `Doc`'s primitive `long` byte-size field from the mirrored local file to avoid `0 bytes` display.
  - **Transient `6sP` poisoning guard:** Case B only adds keys to `recalledKeys` when `hasRealRecallSignal` is true (or on an actual cache/disk hit), preventing transient placeholder rows from forcing subsequent real messages down Path A and skipping `archiveMessageAsync()` / `cacheLive()`.
  - `rebuildStickerAssetMessage()` remaps mirrored local files and `promoteThumbnailToFullRes()` promotes `stickerAssetModel` (`5nd`) and `photoModel` (`5na`) payloads (nulling `tam-*` keys, applying real JPEG bounds + unique UUID, and clearing stale `A00`/`A0A`/`A0B` state ints on `photoModel`).
  - Full `XMA` / link capture unwraps `l.facebook.com`/`lm.facebook.com`/`l.messenger.com` `/l.php?u=` redirects, protects `TYPE_XMA` in `RICHER_RECORD_TYPES`, and strips internal metadata (`UNKNOWN`, `XMA_MESSAGE`, `xma_*`, MIME prefixes, UUIDs, `media_fallback`, `access_token=`).
  - **Known partial issue:** Cold-start Open/Group GIF rows with an earlier `video/` MIME column alongside `cTypeCol=3` and `[mp4, webp, webp]` URLs may still archive as `VIDEO` (`5nf`); E2EE GIFs, E2EE custom stickers (`5nd`), store stickers (`5nc`), voice/audio (`5nZ`), photos (`5na`), videos (`5nf`), documents/files (`5ng` incl. cold-start & recalled Open/Group), shared links (`5nh`), and warm Open/Group GIFs are verified live.
- **How to re-find if changed:**
  ```bash
  grep -rn "MailboxThreadDataSource\|addObserver: \|removeObserver: \|MAILBOX_MESSAGE_LIST_ADAPT_START" smali_out/
  ```

### G. Non-Root (LSPatch) Preference Sync & Centralized Strings (`PrefsProvider.kt`, `Prefs.kt`, `Strings.kt`, `SettingsActivity.kt`, `HookEntry.kt`)
- **Lock-free `HookPrefs` (`v3.0.7`):** All `HookPrefs.enabled()`, `string()`, and `long()` calls read strictly from `syncedCache` (`ConcurrentHashMap`, updated in-place without `clear()`) so main-thread hooks can never block on `XSharedPreferences.awaitLoadedLocked()`. Refreshing runs exclusively on the background `gsf-prefs-sync` executor (`SYNC_TTL_MS = 1_500L`).
- Root **LSPosed** refreshes `syncedCache` from `XSharedPreferences` (on `hasFileChanged()`).
- Non-root **LSPatch** (Local mode only) reads and syncs settings via:
  1. Exported `PrefsProvider` (`content://dhp.tpl.groupstickerfix.prefs`, methods `get_all` and `report_seeds`).
  2. `ACTION_SYNC_PREFS`, `ACTION_QUERY_SEEDS`, and `ACTION_FORCE_STOP` broadcasts pushed by `SettingsActivity` to all 4 target packages.
  3. Cold-start JSON cache (`filesDir/gsf_prefs_cache.json`) loaded via `HookPrefs.initForTarget(dataDir)` before hooks run.
- **Centralized bilingual strings (`Strings.kt`):** Every user-facing EN/VI string across the module UI and all hooked-app overlays, dialogs, toasts, notifications, and anti-recall fallback summaries lives in pure Kotlin `Strings.kt` (zero `R.string` dependency). `Strings.isVietnamese(ctx)` calls `HookPrefs.string("language_mode", "system", ctx)`, ensuring live language switching works identically on both root LSPosed and non-root LSPatch.
- **Verify `PrefsProvider` IPC directly:**
  ```bash
  adb shell content call --uri content://dhp.tpl.groupstickerfix.prefs --method get_all
  ```

---

## 6. Debugging Live Hooks via LSPosed Logs

On a rooted device with LSPosed / Vector:

```bash
adb shell "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -n 1 | xargs grep GroupStickerFix | tail -n 40'"
```

Every hook in `GroupStickerFix` logs its resolved class/method names on Messenger startup (`[messenger] hooked ...`) and any errors under `GroupStickerFix:`.
