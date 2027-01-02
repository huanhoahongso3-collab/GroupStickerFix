# Group Sticker Fix — Patch Tutorial

A step-by-step guide to installing **Group Sticker Fix** and using every patch across **Facebook**, **Messenger**, **Instagram**, and **Zalo**.

> All obfuscated targets are resolved at runtime with **DexKit** and structural reflection — nothing relies on hardcoded obfuscated class or method names.

---

## 0. Installation & Setup

### Option A: LSPosed (Root)
1. Download `GroupStickerFix.apk` from [Releases](../../releases) (or the latest GitHub Actions artifact) and install it.
2. Open **LSPosed Manager** → **Modules** → **Group Sticker Fix** → enable it.
3. Tick the apps you want to patch in the scope list:
   - **Facebook** (`com.facebook.katana`)
   - **Messenger** (`com.facebook.orca`)
   - **Instagram** (`com.instagram.android`)
   - **Zalo** (`com.zing.zalo`)
4. Force-stop the ticked apps, then open them.

### Option B: LSPatch (Non-Root — Local mode only)
1. Download `GroupStickerFix.apk` and the target app APK (Facebook / Messenger / Instagram / Zalo). Keep **Group Sticker Fix** installed as a standalone app.
2. In **LSPatch**, patch the target app in **Local mode** and select `GroupStickerFix.apk` as a module. *(**Integrated/embedded mode is NOT supported** — Local mode is required for Settings, live `PrefsProvider` sync, and cross-process Force Stop IPC.)*
3. Install the patched APK and open it.
4. Module preferences and the bottom **Force stop** button work automatically on non-root LSPatch Local mode via `PrefsProvider` (`ContentProvider` IPC), live `ACTION_SYNC_PREFS` / `ACTION_FORCE_STOP` broadcasts, and a local cold-start cache inside each target app.

### Module Settings UI (`v3.0.x`)
- Open **Group Sticker Fix** from your launcher (or from LSPosed's module settings button). It features a 3-tab **Material 3 Expressive** interface (**Tweaks / Updates / About**) with real installed target app icons (and vector fallback) and a soft **light pink** fallback palette on Android 11-.
- Use the top-bar **Palette** button on **Tweaks** (or **About → Appearance**) to switch **Theme** (`System` / `Light` / `Dark`) and **Language** (`System` / `English` / `Tiếng Việt`). All UI and hooked-app overlays, dialogs, toasts, and notifications are localized in pure Kotlin (`Strings.kt`), working identically on both **root LSPosed** and **non-root LSPatch Local mode**.
- Each toggle is independent and saved immediately. When **Messenger: keep recalled messages** is ON, an expandable **Template seed status** panel shows live status for all `12` cold-start template slots (**E2EE** & **Open/Group**), synced automatically via `PrefsProvider` IPC.
- Tap the bottom **Force stop** button to stop any installed hooked app (or **Force stop all**) via hook IPC — works on both root LSPosed and non-root LSPatch Local mode.
- Open the **Updates** tab to check for updates (rate-limit-free GitHub Atom feed), switch between **Release** and **Beta** channels, view full-screen changelogs, and install newer builds (downgrades between Beta and Release are strictly blocked).
- In **Messenger** and **Instagram** Instants, overlay buttons (Download, Upload, Vault) sit cleanly at **lower-middle left** (`136dp` / `194dp`), and the Vault uses a **pure black** background with **A→Z** person filtering. Viewer overlays are cleared automatically when transitioning from watching someone else's Instants into the camera.
- Messenger Anti-Recall includes a separate **Notify when a message is recalled** toggle (`messenger_anti_recall_notify`, **OFF by default**). Any failed enabled hook (including Anti-Recall, background pump, E2EE media, and border hooks) surfaces a toast via `PatchMonitor` — no toasts on success.
- Recent `v3.0.2–v3.0.8` updates ensure full-resolution Instagram Instants downloads, keep the Vault button visible in Messenger's Capture Instant screen, eliminate random black Vault thumbnails, render recalled photos (including existing vaulted ones) with their true portrait/landscape aspect ratio and EXIF orientation, save/display **edited text message history** (`messenger_anti_recall_edits`, ON by default with Anti-Recall), add independent **View View-Once media infinitely** (`messenger_view_once_infinite`, ON by default), preserve View-Once recall metadata (`voMeta`) across warm and cold-start chats, recognize E2EE WebP GIFs for template seeding, populate real cold-start `DOC` byte sizes, move `HookPrefs` reads to a lock-free cache updated off the main thread, and add configurable **auto-delete retention** (presets `1, 3, 7, 14, 30, 90` days or custom `1–3650` days, Off by default) for both **Instants Vault** (in-app Vault UI chip + Settings) and **Recalled Media** (Settings toggle dialog).
- Dependent toggles (such as Anti-Recall sub-options, Messenger Video Instant upload, and Zalo Picker Original) are automatically disabled when their required parent toggle is OFF.
- **Ignore my own recalled & edited messages** (`messenger_anti_recall_skip_own`) defaults to **ON** so your own unsent/edited messages are not recorded.
- Export or restore all module settings (tweak toggles, theme, language, update channel/auto-check) as JSON from **About → Configuration**.

---

## 1. Facebook Patches (`com.facebook.katana`)

### Unlock App Icons (`facebook_unlock_app_icons`)
Unlocks built-in custom app icons that are normally locked behind subscriptions.
1. Enable **Facebook: unlock app icons** in Group Sticker Fix settings.
2. Make sure **Facebook** is ticked in LSPosed scope (or patched with LSPatch) and force-stop Facebook.
3. Open **Facebook** → **Menu (☰)** → **Settings & privacy** → **Settings** → open the **App icon** option.
4. All built-in icons are unlocked and selectable without reverting when Facebook checks subscription status.

---

## 2. Messenger Patches (`com.facebook.orca`)

### Stickers in Groups (`messenger_sticker`)
Makes keyboard and clipboard stickers send as real stickers in group chats (instead of plain images).
1. Enable **Messenger: stickers in groups** and force-stop Messenger.
2. Open any group chat.
3. Pick or paste a sticker from your keyboard — it is now sent using the same sticker pipeline as DMs.

### Multi-Select Google Photos (`messenger_gphotos_multi`)
Allows picking multiple items at once from Google Photos and sending them straight to the chat.
1. Enable **Messenger: multi-select Google Photos** and force-stop Messenger.
2. In a chat, open the media picker and choose **Google Photos**.
3. Select **2 or more** photos/videos and confirm — they send directly without opening the editor screen. (Selecting 1 item still opens the editor.)

### Android Photo Picker (`messenger_native_picker`)
Replaces Messenger's in-app gallery button with Android's native system photo picker.
1. Enable **Messenger: Android photo picker** and force-stop Messenger.
2. Tap the image button in a chat.
3. Pick one or multiple photos/videos from Android's picker — they are sent directly to the chat.

### Download Instants (`messenger_instants_download`)
Adds a download button when viewing someone's Instant (QuickSnap).
1. Enable **Messenger: download Instants** and force-stop Messenger.
2. Open any received Instant (or open **Recents / Archive**).
3. Tap the **Download** button overlaid on the viewer — photos save to `Pictures/` and videos save to `Movies/`.

### Upload Instant from Gallery (`messenger_instants_upload`)
Lets you upload photos (and Live/Motion Photos) from your gallery as an Instant, with native corner-arc captions.
1. Enable **Messenger: upload Instant from gallery** and force-stop Messenger.
2. Open the **Instant camera** in Messenger.
3. Tap the **Gallery** button added to the camera overlay and pick a photo (or Live/Motion Photo).
4. Preview it directly over the camera. Optionally type a caption — Messenger's native read-only corner-arc caption (without the `×` button) is rendered onto the photo.
5. Tap the **Capture** button to send.

### Video Instant Gallery Upload — Unstable (`messenger_instants_video_upload`)
> **Experimental (disabled by default):** Unlocks Messenger's video Instant gates and gallery video upload. Known server-side issues: uploaded videos may disappear after ~10 minutes and video captions may not render.
1. Enable **Messenger: video Instant gallery upload (Unstable)** and force-stop Messenger.
2. Open the **Instant camera** → tap the **Gallery** button → select a video (or choose **Video** when prompted on a Live/Motion Photo).
3. Crop/pan/rotate it inside the **1:1 square crop dialog** (`VideoCropDialog`) and confirm.
4. Preview loops directly over the camera. **Hold** the Capture button to send (tap/hold mismatch guards prevent accidental camera sends).

### Instant Camera Filters (`messenger_instants_filters`)
Unlocks Messenger's swipeable QuickSnap camera filters (independent from Video Instant gates).
1. Enable **Messenger: Instant camera filters** and force-stop Messenger.
2. Open the **Instant camera**.
3. Swipe **left or right** on the camera preview to cycle through filters.

### Instants Vault — Keep Forever (`messenger_instants_vault`)
Automatically saves other people's received and viewed Instants locally in private app storage (`filesDir/gsf_instants_vault/`) so they survive watching, 24h expiry, and sender deletion.
1. Enable **Messenger: Instants vault (keep forever)** and force-stop Messenger.
2. View Instants as usual — other people's photos/videos are archived automatically (your own are skipped).
3. Tap the **Vault** button on the Instant viewer, camera, or archive screen to open the vault.
4. Inside the Vault you can:
   - Filter by sender (with cached avatars).
   - View items full-screen.
   - Multi-select to **Export** to gallery or **Delete**.
   - Use **Backup ZIP** (saves to `Downloads/GroupStickerFix/`) and **Restore ZIP** (merges by ID).
> **Warning:** Clearing Messenger's app data or uninstalling Messenger permanently deletes private vault data. Use **Backup ZIP** regularly to keep a safe copy.

### Download View-Once Media (`messenger_view_once_download`)
Saves View-Once photos and decrypted View-Once videos in chat.
1. Enable **Messenger: download View-Once media** and force-stop Messenger.
2. Open a View-Once photo or video inside a chat.
3. Tap the overlaid **Download** button to save the original photo or decrypted MP4 directly to your gallery.
> **Note:** Normal photos and videos opened in Messenger's shared `MediaViewFragment` are strictly excluded (`isViewOnceMediaViewer()`), so they never show the View-Once button or overwrite the View-Once video cache.

### View View-Once Media Infinitely (`messenger_view_once_infinite`)
Lets you re-open View-Once photos and videos in Messenger without marking them as seen/expired. *(Enabled by default as an independent toggle.)*
1. Keep **Messenger: view View-Once media infinitely** enabled (force-stop Messenger after toggling).
2. Open any View-Once photo or video — it can be opened repeatedly.
3. When **Anti-Recall** is also enabled, recalled View-Once photos and videos preserve their View-Once metadata and restore as View-Once bubbles instead of exposed normal media.

### Download Note Photos (`messenger_notes_download`)
Saves photo or GIF Notes posted by other people.
1. Enable **Messenger: download Note photos** and force-stop Messenger.
2. Tap on someone else's Note that contains a photo or GIF.
3. Tap the **Save Photo** overlay button — it saves to `Pictures/MessengerNotes/`.

### Unlock App Icons (`messenger_unlock_app_icons`)
Unlocks hidden/subscription-gated custom app icons in Messenger and stops Messenger from reverting them on app stop.
1. Enable **Messenger: unlock app icons** and force-stop Messenger.
2. Open **Messenger** → **Menu (☰)** → **Settings** → **App icon**.
3. Choose any unlocked icon — it stays applied even after closing/backgrounding Messenger.

### Keep Recalled Messages (`messenger_anti_recall`)
> **Disabled by default.**
Prevents recalled/unsent messages from disappearing in both Open Chats and E2EE Armadillo chats — supporting text, single/multi-photo (including unique IDs for Open/Group albums so every photo opens), video (including proactive 100% E2EE downloads past ExoPlayer's ~50s / ~4.2 MB buffer cap via `ArE2eeVideoDl.kt`, plus clamped `_play.mp4` fallback after restart), voice/audio (with waveform), files/documents (E2EE proactive `e2ee-doc-dl` downloads, cold-start archiving, and recalled Open/Group `XMA` document links converted to native `DOC` bubbles pointing to the local file with exact byte size), stickers/Like 👍, standalone emojis, GIFs, and XMA/links.
1. Enable **Messenger: keep recalled messages** and force-stop Messenger.
2. **First-time setup** (both your own and other people's messages seed the templates):
   - **Bg Pump:** simply open **1 E2EE chat** and **1 Open/Group chat** once.
   - **Photo / Video / File / GIF:** view or send one in each chat type (E2EE and Open/Group).
   - **Sticker:** view or send a **custom/cutout, AI, or keyboard/Gboard WebP sticker** (`StickerAssetMessage`) in each chat type — built-in Messenger store stickers (`StickerMessage`), text, and voice notes need **no** template.
   - Templates **auto-update** when Messenger updates and renew automatically every 30 min (pump) / 6 h (media).
3. When someone recalls a message (live or while the app was closed after receiving a notification), it remains visible with a `[Recalled]` / `[Đã thu hồi]` prefix on regular text (standalone emojis keep their clean emoji form).
4. Recalled messages and local media (including `msys://`, `content://`, and `https://` attachments) are archived privately in `filesDir/gsf_recalled_vault/` so they persist across app restarts.
> **Note:** E2EE videos already recalled and force-stopped before finishing download remain playable up to their cached prefix because MSYS drops recalled metadata (`Code=3`) on restart. For **Open/Group** documents, only **recalled** bubbles are converted to native local `DOC` (`5ng`); non-recalled live file links stay native Messenger `XMA` (`5nh`).

### Highlight Recalled Messages with Border (`messenger_anti_recall_border`)
> **Disabled by default.**
Separate toggle to visually distinguish recalled messages from normal messages.
1. Enable **Messenger: highlight recalled messages with border** (requires **keep recalled messages** to be enabled).
2. Regular messages, photos, videos, voice notes, files, stickers, emojis, and hotlike 👍 stickers all get a **rounded red border** (pixel-exact corner radii).
3. Turn this toggle **off** if you want to keep recalled messages visible without any border overlay.

### Background Chat Pump (`messenger_anti_recall_bg_pump`)
Passively observes closed chats when notifications arrive after cold start (ON by default).
1. Uses Messenger's real executor and purely passive `addObserver` delivery (zero synthetic `reqFetch(0)` calls) to avoid `UtilityContext` CPU stalls and network freezes.
2. Turn this toggle **off** if you only want anti-recall archiving while a chat is open.

### Notify When a Message Is Recalled (`messenger_anti_recall_notify`)
> **Disabled by default.**
1. Enable **Messenger: notify when a message is recalled** (requires **keep recalled messages**).
2. Shows a notification and toast alert whenever someone unsends a message.

### Keep Edited Message History (`messenger_anti_recall_edits`)
> **ON by default** when **keep recalled messages** is enabled.
1. Persists prior unedited version(s) of edited text messages in the Disk Vault (`edits` array, up to 20 versions, always keeping the very first original text).
2. Displays `<current>\n\n[Original]\n<prior>` (localized `[Chưa chỉnh sửa]` in Vietnamese; numbered `1., 2., ...` for multiple edits) during Litho rendering only — underlying `TextMessage` objects stay clean so editing/replying/copying never leaks `[Original]`.

### Ignore My Own Recalled & Edited Messages (`messenger_anti_recall_skip_own`)
> **ON by default** when **keep recalled messages** is enabled.
1. Skips storing or displaying recalled/edited history for messages sent by you.
2. Turn this toggle **off** if you want your own unsent or edited messages recorded as well.

---

## 3. Instagram Patches (`com.instagram.android`)

### Download Instants (`instagram_instants_download`)
Adds a download button in Instagram's QuickSnap viewer.
1. Enable **Instagram: download Instants** and force-stop Instagram.
2. Open someone's Instant (QuickSnap).
3. Tap the **Download** button — saves photos to `Pictures/GroupStickerFix/` and videos to `Movies/GroupStickerFix/`.

### Upload Instant from Gallery (`instagram_instants_upload`)
Uploads photos, 1:1 cropped videos, and Live/Motion Photos from your gallery to Instagram Instants.
1. Enable **Instagram: upload Instant from gallery** and force-stop Instagram.
2. Open the **QuickSnap camera**.
3. Tap the **Gallery** button:
   - **Photo:** shows a live squircle preview over the camera → **tap** the shutter to send.
   - **Video:** opens the interactive **1:1 square drag-to-crop** dialog (hardware `MediaCodec`/GLES transcode preserving audio and rotation) → **hold** the shutter to send.
   - **Live/Motion Photo:** prompts whether to send as **Photo** or **Video**.

### Instants Vault — Keep Forever (`instagram_instants_vault`)
Automatically archives other people's Instagram Instants locally (`filesDir/gsf_instants_vault/`), skipping your own.
1. Enable **Instagram: Instants vault (keep forever)** and force-stop Instagram.
2. Received Instants are archived in both the viewer and background prefetch.
3. Tap the **Vault** button on the viewer or camera screen to browse, filter by username, multi-select Export/Delete, **Backup ZIP** (`Downloads/GroupStickerFix/`), **Restore ZIP** (merge-by-id), or **Export All to Gallery**.
> **Warning:** Clearing Instagram's app data or uninstalling Instagram permanently deletes private vault data. Use **Backup ZIP** beforehand.

### Unlock App Icons (`instagram_unlock_app_icons`)
Unlocks all built-in Instagram custom app icons (and dynamically discovers any new `MainTabActivity.*` aliases added in future Instagram versions), with **real icon previews**. Works on both **root LSPosed** and **non-root LSPatch**.

1. Enable **Instagram: unlock app icons** in Group Sticker Fix settings and force-stop Instagram.
2. Open the icon picker using **either** entry point:
   - **Method A (Launcher Shortcut):** Long-press the **Instagram** icon on your home screen → tap **Change icon**.
   - **Method B (Inside Instagram Settings):** Open **Instagram** → **Profile** → **Menu (☰)** → at the **root** of **Settings and activity**, tap the **App Icon** pill button in the top-right corner. *(Only shown on the root screen, never on sub-settings screens.)*
3. In the preview dialog, browse all available icons (real disabled-alias icons are loaded directly from Instagram's APK with rounded corners and a checkmark on the active one).
4. Tap any icon to apply it immediately:
   - Competing `MainTabActivity.*` aliases are automatically disabled so you never get duplicate launcher icons.
   - Your choice is saved locally inside Instagram so it persists across restarts.

---

## 4. Zalo Patches (`com.zing.zalo`)

### Stickers (`zalo_sticker`)
Sends keyboard, clipboard-pasted, and dragged stickers as real stickers instead of transparent images.
1. Enable **Zalo: stickers** and force-stop Zalo.
2. Send or paste a sticker (PNG/WebP with transparent background or tagged `sticker` / `object_capture`) in any chat.
3. Ordinary photos and screenshots continue to send as normal images.

### Android Photo Picker (`zalo_native_picker`)
Replaces Zalo's chat gallery button with Android's native system photo picker.
1. Enable **Zalo: Android photo picker** and force-stop Zalo.
2. Tap the image button in a chat.
3. Select one or more photos/videos from Android's picker — Zalo receives them cleanly as dropped media.

### Send Photos in Original Quality (`zalo_original_quality`)
Defaults to **Original / HD** quality when sending photos from Zalo's gallery, camera, paste, and share.
1. Enable **Zalo: send photos in original quality** and force-stop Zalo.
2. Send any photo from Zalo — Original/HD quality is selected by default automatically.

### Always Send Original Photo via Photo Picker (`zalo_picker_original`)
Forces Original quality and avoids re-encoding upright JPEG/PNG files sent from the Android photo picker.
1. Enable both **Zalo: Android photo picker** and **Zalo: always send original photo via photo picker**.
2. Force-stop Zalo and send photos via the Android photo picker — upright JPEGs/PNGs stay untouched.

### Custom Emoji Reactions (`zalo_custom_reaction`)
Adds an expressive **`+ Emoji`** button to Zalo's message reaction bar (keeping Zalo's original `+` sticker button intact) so you can react with any Unicode emoji.
1. Enable **Zalo: custom emoji reactions** and force-stop Zalo.
2. Long-press any message in Zalo to open the reaction bar.
3. Tap **`+ Emoji`** to open the Material 3 Expressive emoji catalog picker (or type/paste any custom emoji/text into the input bar) and send your reaction.

---

## 5. Troubleshooting & FAQ

- **"Inactive in LSPosed" badge in Settings:** Enable Group Sticker Fix in LSPosed Manager and reopen the settings screen. (On non-root LSPatch, verify the module is attached to the target APK.)
- **`GroupStickerFix: Patch "..." failed to apply` toast:** After a major app update, a DexKit fingerprint may need updating. Check **[MESSENGER_HOOKS.md](MESSENGER_HOOKS.md)** and **[MESSENGER_ANTI_RECALL.md](MESSENGER_ANTI_RECALL.md)** for how to re-verify fingerprints or inspect the LSPosed module log (`GroupStickerFix` tag).
- **Updated a target app and the first launch feels slightly slower:** DexKit scans the new APK once and caches resolved method descriptors in the app's data directory. Subsequent launches reuse the cache immediately.
- **Duplicate launcher icon on Instagram:** Re-open the **App Icon** preview dialog and tap your desired icon once — the switcher automatically disables all other `MainTabActivity.*` aliases.
- **LSPosed log command (root):**
  ```bash
  adb shell "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -n 1 | xargs grep GroupStickerFix | tail -n 40'"
  ```
