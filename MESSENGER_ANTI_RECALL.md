# Messenger Anti-Recall Architecture & Porting Guide

This document explains how [MessengerAntiRecall.kt](app/src/main/java/dhp/tpl/groupstickerfix/MessengerAntiRecall.kt) implements Messenger Anti-Recall (pure Kotlin + **100% pure DexKit**, zero hardcoded obfuscated names, zero bundled third-party `.so` libraries) and how to diagnose or redo any piece of it on future Messenger versions.

> **Branch note:** `main` uses pure Kotlin/DexKit only (`0` hardcoded `X.*` literals, `0` `R.string.*` usages). All references below correspond to **`v3.0.8` (`build 105`)**, which adds configurable auto-delete retention (`messenger_anti_recall_auto_delete_days`, preset `1/3/7/14/30/90` days or custom `1–3650` days, **Off by default**) for archived recalled media records and mirrored files in `schedulePrune()`.
> **Testing note:** Verified live after `kill -9` cold starts on:
> - **E2EE 1:1 chats (`e2ee=true`):** text, full-res photos (multi-photo deep-clone, no blur/spinner hang), locally saved videos (including **full 100% proactive download past ExoPlayer's ~50s / ~4.2 MB buffer cap** via `ArE2eeVideoDl.kt` — verified live on `k=410808642` / `7544934243319885529`, `16,695,998 / 16,695,998 B` in `21.7s` while `.v3.exo` stopped at `4,186,430 B`; plus `_play.mp4` clamped fallback & `_play.mp4` → `_video.mp4` rescue after restart), **documents/files (`DOC` / `5ng`)** (proactive `e2ee-doc-dl` download verified live on `.pdf` `3,167,705 B` in `244 ms`, `437,505 B` in `105 ms`, and cold-start `.docx` `48,409 B` in `158 ms`, with `doc-fix remapped=1/1 size=<bytes>`), voice/audio (`410808079`), custom **stickers (`STICKER_ASSET` / `5nd`, `66,072 B` PNG)**, **GIFs (`PHOTO` / `5na`, `1,119,780 B` & `270,637 B` `.gif`)**, and **shared links / Facebook posts (`XMA` / `5nh`)** with full URL & caption capture.
> - **Open/Group chats (`e2ee=false`):** text, full-res photos (multi-photo unique deterministic 16-digit IDs so photo 2/3 open properly), locally saved videos (`13.57s` / `1.92s` duration fix & HTTP `Range` resume), **documents/files** (recalled `XMA` `5nh` links converted to native `DOC` `5ng` backed by local `file://` with real byte size from disk; verified live on recalled `.pdf` `437,505 B` and cold-start `.docx` `48,409 B`), voice/audio (`4,242,513 B`), store **stickers (`STICKER` / `5nc`)**, warm/live **GIFs** (`242,472 B` animated WebP `ANIM`/`ANMF`), and **shared links / XMA**.
> - **View-Once isolation (`MessengerInstants.kt`):** `MediaViewFragment` is strictly gated via `isViewOnceMediaViewer(frag)` (`arguments`, `message_key`, `media_message_items_key`, `MediaMessageItem`, `EphemeralMediaData`/`EphemeralMediaType`/`EphemeralMediaState`) so normal photos and videos never show the View-Once button or copy to `gsf_vo_video.mp4`.
> - **Background stability:** Fixed the `libstartup.so` `UtilityContext` 93–100% CPU deadlock (`EXCESSIVE CPU USAGE` / fake "no network" stalls) by switching the background pump to purely passive `addObserver` delivery (zero synthetic `reqFetch(0)` calls as of `v3.0.7`) with Messenger's real `args[3]` executor. Verified across consecutive background pumps: `UtilityContext = 0:00.06 (0.0% CPU)`.
> - **Known partial issue:** Some cold-start Open/Group GIF rows (`cTypeCol=3`, `exts=[mp4, webp, webp]` on `cdn.fbsbx.com/v/t59.2708-21/`) still get archived as `VIDEO` (`5nf`) when an earlier `video/` MIME column sets `isVideo = true` before the learned `isGifByCol` check runs.

---

## Module Layout (`main`, `v3.0.7`)

All files share `package dhp.tpl.groupstickerfix` using `internal` extension functions on `MessengerAntiRecall` (zero behavior change on split, 100% pure DexKit):

| File | Lines | Responsibility |
| --- | ---: | --- |
| [MessengerAntiRecall.kt](app/src/main/java/dhp/tpl/groupstickerfix/MessengerAntiRecall.kt) | 1,271 | Core constants, shared state (`viewOnceMetaKey`, `viewOnceMetaExtractorMethod`, `edits`), `install()`, context hook, `isUnsentHook`, `adapterHook` (incl. `preferDiskDoc` & transient `6sP` `recalledKeys` guard), live cache, prefix/clone helpers |
| [ArResolvers.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArResolvers.kt) | 976 | Pure-DexKit resolvers (getters, models, adapter, poison metadata, deleted flags, `resolveViewOnceMetadataKey`, `msgr_ar_vo_meta_extractor_v1`) |
| [ArBackgroundPump.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArBackgroundPump.kt) | 1,164 | Notification hooks, opt-in recall alerts, purely passive headless `MailboxThreadDataSource` pump (zero synthetic `reqFetch(0)` calls) |
| [ArColdStart.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArColdStart.kt) | 1,605 | `.bak`-backed template persistence (12 slots + `attach_type_meta.json`), `rewriteDocTemplateFields()`, `docFileSize` extraction, E2EE WebP GIF detection, cold-start `voMeta` extraction, cold-start extractors |
| [ArPhotoHelper.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArPhotoHelper.kt) | 726 | Photo quality scoring, TAM resolution/backfill, `promoteThumbnailToFullRes()`, `Photo.toString()` bounds & EXIF rotation fix |
| [ArMp4Helper.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArMp4Helper.kt) | 969 | MP4 box parser & `clampPartialMp4()`, locked `.v3.exo` assembly, duration/DASH helpers |
| [ArE2eeVideoDl.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArE2eeVideoDl.kt) | 514 | Proactive full E2EE video & document (`isDoc`) downloader via DexKit-resolved `E2EEStreamingDataSourceInternal` (`DataSpec` range resume past ~50s ExoPlayer buffer cap; `<hash>_doc.<ext>` queue) |
| [ArVault.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArVault.kt) | 1,930 | `XMA`/link capture & filtering, `buildOpenDocSnapshotFromXma()`, `voMeta` save/restore (`serializeViewOnceMetadataValue`, `extractColdStartViewOnceMeta`), `edits` history, snapshots, disk vault, media mirroring, pruning, `updateVaultVideoRecordMedia()`, `rebuild*Message()` |
| [ArBorderHooks.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArBorderHooks.kt) | 1,280 | Recalled borders, corner-radius matching, render-time-only `edits` injection + `EditText` guard, Litho/DiffUtil/`equals` hooks |

> **Localization:** All user-facing Anti-Recall strings (cold-start tip, notification channel/title/body, `[Recalled]` prefix, and fallback summaries) are centralized in pure Kotlin [Strings.kt](app/src/main/java/dhp/tpl/groupstickerfix/Strings.kt) so EN/VI switching works identically on both root LSPosed and non-root LSPatch.

---

## Supported Recalled Message Types

| Type | Model | E2EE (`e2ee=true`) | Open / Group (`e2ee=false`) | Notes |
| --- | --- | --- | --- | --- |
| **Text** | `TEXT` (`5ne`) | Verified live | Verified live | `[Recalled]` / `[Đã thu hồi]` prefix; standalone emojis kept clean |
| **Images / Photos** | `PHOTO` (`5na`) | Verified live | Verified live | Full-res local mirroring, multi-photo deep clone, `null` TAM keys + real JPEG bounds + unique UUID + stale `A00`/`A0A`/`A0B` clear |
| **Videos** | `VIDEO` (`5nf`) | Verified live | Verified live | Local save (`50 MB`/file, `150 MB` total); E2EE proactive full download via `E2EEStreamingDataSourceInternal` (`ArE2eeVideoDl.kt`, bypasses ~50s / ~4.2 MB Exo buffer cap) + locked `.v3.exo` assembly + `clampPartialMp4()`, Open HTTP `Range` resume & MP4 `mvhd` duration fix |
| **Voice / Audio** | `AUDIO` (`5nZ`) | Verified live | Verified live | Template-free cold-start capture + `remappedPaths[uriStr]` local remap |
| **Stickers** | `STICKER` (`5nc`) & `STICKER_ASSET` (`5nd`) | Verified live (`5nd` custom PNG/WebP + `5nc`) | Verified live (`5nc` store/thumbs-up) | Dedicated `sticker_asset_template.json` / `open_sticker_asset_template.json` seeds + `attach_type_meta.json` |
| **GIFs** | `PHOTO` (`5na`) | Verified live | Warm verified live; cold-start *partial* | Dedicated `gif_template.json` / `open_gif_template.json` seeds; some Open cold-start GIFs with `video/` MIME + `.mp4` + `.webp` still archive as `VIDEO` |
| **Docs / Files** | `DOC` (`5ng`) | Verified live (`.pdf`, cold-start `.docx`) | Verified live (recalled `XMA` → `DOC` `.pdf`, cold-start `.docx`) | Proactive E2EE `e2ee-doc-dl` (`<hash>_doc.<ext>`, bypasses `YsG` video/MP4 logic); cold-start `doc_template.json` & `open_doc_template.json` with structural `rewriteDocTemplateFields()`; Open/Group `buildOpenDocSnapshotFromXma()` + `preferDiskDoc` converts recalled `XMA` (`5nh`) links to native `DOC` (`5ng`) (non-recalled live files stay `5nh`); `rebuildDocMessage()` populates `Doc`'s primitive `long` byte size from the local mirrored file (prevents `0 bytes` display) |
| **XMA / Links** | `XMA` (`5nh`) | Verified live | Verified live | Recursive `String`/`CharSequence`/`Uri`/`Iterable`/`Array` + `msgList` row URL/text capture, `l.facebook.com`/`lm.facebook.com`/`l.messenger.com` `/l.php?u=` unwrapping, `RICHER_RECORD_TYPES` protection, internal metadata & `access_token=` filtering |

---

## 1. End-to-End Architecture

```text
Incoming Message (Foreground or Background)
  ├─ Foreground: MailboxMessagesAdapter (adapterHook)
  ├─ Background: NotificationManager.notify / MessagesNotificationManager
  │                └─> MailboxThreadDataSource headless pump (per-type template)
  │                      └─> ThreadViewDataObserverCallback (archiveFromObserverCallback)
  │                            └─> invokes captured adapterHook with msgList + fresh args
  │
  ├─ Case A (Normal, not recalled)
  │    ├─ isUsableMessageForCache(msg) == true ──> liveCache[keys] = msg
  │    └─ archiveMessageAsync(ctx, msg, keys)
  │         ├─ Phase 1 (recordIoExecutor, single writer): write base JSON record
  │         ├─ Local paths & msys:// URIs (ioExecutor, 4 threads):
  │         │    └─ atomic mirrorLocalFile() -> bounded tamRetryDelaysMs if unmapped yet
  │         ├─ https/http/content URIs (httpMediaExecutor, 4 threads): mirrorUriToVault()
  │         └─ Phase 2 (coalesced on recordIoExecutor): MERGE media + tam maps into JSON
  │
  └─ Case B (Tombstone / E2EE-wiped / recalled)
       ├─ if (hasRealRecallSignal) recalledKeys.addAll(keys)   // ignores transient 6sP placeholders
       ├─ 1) liveCache[keys] (only if isUsableMessageForCache == true; skips stale XMA when preferDiskDoc)
       ├─ 2) restoreFromDiskVault(ctx, msg, keys)
       ├─ 3) notifTextFallback[keys] (pre-open notification text)
       └─ prepareRecalledMessage(msg, forceClone = true, keys)
            ├─ Text (non-emoji): prepend [Recalled] / [Đã thu hồi] + sanitize poison metadata
            └─ Photo: clone + sanitize + promoteThumbnailToFullRes(out, keys)
                 ├─ Score all URI candidates (content_type=1 > neutral > content_type=0)
                 ├─ Tie-break by largest non-empty local file on disk
                 └─ Rewrite URI fields to file:// + null tam-* keys + real JPEG bounds + unique UUID + clear stale A00/A0A/A0B
```

### Threading & Storage Constants

| Component | Configuration | Purpose |
| --- | --- | --- |
| `ioExecutor` | Fixed 4 threads (`gsf-ar-local-io`, `NORM_PRIORITY`) | Fast local file copying & `msys://` TAM mirroring |
| `httpMediaExecutor` | Fixed 4 threads (`gsf-ar-http-io`, `NORM_PRIORITY`) | Dedicated HTTP/content URI downloads (never blocks local IO) |
| `recordIoExecutor` | Single thread (`gsf-ar-rec-io`, `NORM_PRIORITY`) | Single-writer vault JSON persistence (eliminates write races & UI lag) |
| `pumpExecutor` | Single scheduled thread (`gsf-anti-recall-pump`) | Schedules headless thread pumps & non-blocking TAM retry delays |
| Vault root | `filesDir/gsf_recalled_vault/{records,media}` | Private internal app storage |
| Limits | `4,000` live cache, `15,000` disk records, `50 MB`/file, `150 MB` total | Bounded memory & disk usage |
| `E2EE_THREAD_ID_CUTOFF` | `1_000_000_000_000L` | Separates E2EE Armadillo thread IDs from Open Chat IDs |

> **Why `NORM_PRIORITY` and a single writer?** Running media IO at `MAX_PRIORITY` starved Messenger's UI/network threads, and writing vault JSONs from multiple threads caused concurrent clobber/truncation races.

---

## 2. Complete Pure-DexKit Fingerprint Inventory

Every single target is resolved through `Resolver.resolve(lp, modulePath, expectedCount, cacheKey) { bridge -> ... }`. There are **zero** hardcoded obfuscated class, method, or field names.

| Cache Key | Anchor / Structural Matcher | Resolves |
| --- | --- | --- |
| `msgr_ar_is_unsent_v1` | 8-arg builder using `"Got unknown message in prod build"`, `"isUnsent"`, `"messageContentType"`, `"messageContentSubtype"` intersected with 8-arg attachment dispatcher | `messageListIface`, `msgBuilderBase`, `isUnsent(int)` across all `MessageList` impls |
| `msgr_ar_core_getters_v1` | Fallback builder + dispatcher + `"[TextMessage text="` helper | `hasAttachments(int)`, `text(int)`, `stickerId(int)`, `senderId(int)` |
| `msgr_ar_ctype_v1` | 8-arg builder using `"Could not find learn more CTA in String"` & builder using number `0x2f` | `contentType(int)`, `contentSubtype(int)` |
| `msgr_ar_ids_v1` | 8-arg builder invoking `AudioBuilder.<init>` (class using `"[AudioMessage uri="`) | `id1(int): String`, `id2(int): String` |
| `msgr_ar_ts_v1` | Most frequent `(int)->long` (excluding `senderId`) in adapter's 8-arg helper | `timestamp(int): long` |
| `msgr_ar_adapter_v1` | Class using `"MailboxMessagesAdapter"`, `"MailboxMessageListAdapter.adapt"`, static 8-arg method `(?, Capabilities, adapterCls, ..., int, int)` | `adapterHook` entry point |
| `msgr_ar_models_v1` (plus individual fallbacks `msgr_ar_m_{tomb,text,photo,video,audio,sticker,stkasset,xma}_v1`) | `toString(): String` anchors: `"[TombstoneMessage snippet="`, `"[TextMessage text="`, `"[PhotoMessage photoCount="`, `"[VideoMessage videoAttachment="`, `"[AudioMessage uri="`, `"[StickerMessage stickerId="`, `"[StickerAssetMessage photoUri="`, `"[XmaMessage title="` | Message model classes, builders, `photoMsgListField` (first `List` field on `PhotoMessage`), `textMsgCharField`, `styleInt`, `flagBool` |
| `msgr_ar_doc_model_v1` | 8-arg builder invoking `com.facebook.xapp.messaging.threadview.model.doc.Doc.<init>` | `DocMessage` model & builder |
| `msgr_ar_msg_text_v1` | 0-arg methods on `Message` returning `SecretString` using `"text"`, `"snippet"` | Notification text extraction |
| `msgr_ar_notif_v1` | `"NotificationRecaller"` + `"Original notification has no small icon, cannot repost"`; `"messenger_android_unsend_notificaiton_retraction"` *(Meta's typo)* + `"UnsendMessage"` | Blocks notification retraction & clears; captures pre-open text |
| `msgr_ar_thread_source_v1` | Class using `"MailboxThreadDataSource"`, `"addObserver: "` (9-arg ctor with `param[4] == long threadId`) | `addObserver`, `removeObserver`, `requestFetch(int)`, observer callback |
| `msgr_ar_cold_attach_v1` | 2-arg method on `com.facebook.messenger.orca.ChildResultSetUtils` invoking `getOrcaTempMessageAttachmentListFromOrcaTempMessageListNative` | Attachment wrapper (`JQLResultSet` & `CQLResultSetImpl`) for cold-start photo/video archiving |
| `msgr_ar_poison_meta_v2` | 8-arg metadata extractors (not returning `msgBuilderBase`), `param[1] == messageListIface`, `param[6] != int`, `param[7] == int` | `unsentMetaKey`, `deletedMetaKey` |
| `msgr_ar_deleted_flags_v1` | Same `unsentMeta` / `deletedMeta` anchors | Raw `isUnsent`, `deletedBool1`, `deletedBool2` on `messageListIface` |
| `msgr_ar_border_providers_v1` | 6-arg method using `"CornersOutlineMessageRepliedToDecorator"` | All border provider impls `(Context, Sa7) -> BorderConfig` |
| `msgr_ar_border_meta_v1` | `BorderComponent.<init>(Component, float[], int, long)` + `"RenderMessageOrchestrator.renderMessage"`, `"No renderer found!"` | `BorderComponent`, `RenderMessageOrchestrator`, fallback `Proxy` decorator |
| `msgr_ar_border_rounded_v2` | 6-arg `RoundedCornersDecorator` + 5-arg clip component + `Sa7.isSender(): boolean` | Exact corner radii for recalled borders |
| `msgr_ar_border_deco_reg_v1` | `(Renderer) -> Iterable` registry invoked by `RenderMessageOrchestrator` | Fallback decorator insertion + `rendererGetTypeMethod` |
| `msgr_ar_border_diff_v1` | `"ThreadViewGroupSection"`, `"skip_layout_before_insert"` + `MessageRowComponent` invoking `RenderMessageOrchestrator` | `OnCheckIsSameContent` + `isEquivalentProps` hooks |
| `msgr_ar_diff_cb_v1` | `"DataDiffSection"`, `"DataDiffSection:RenderInfoNull"` -> 3-arg callback -> `(int, int) -> boolean` | `DiffUtil.Callback.areContentsTheSame` hook |
| `msgr_ar_border_drawable_v1` | `borderCompRender` -> 4-arg primitive comp -> singleton field -> `(Context)` factory -> `Drawable` | Recalled border drawable hook |
| `msgr_ar_e2ee_ds_v1` | `"E2EEStreamingDataSourceInternal"`, `"toggleIsCacheOnly is not supported for E2EEStreamingDataSource"` | Proactive full E2EE video & document (`isDoc`) downloader (`ArE2eeVideoDl.kt`) |
| `msgr_ar_vo_meta_key_v1` | `Resolver.resolveClass()` from `"click_seen_view_once_media"`, `"click_unseen_view_once_media"` → self-typed non-enum singleton matching `unsentMetaKey`'s interface | `viewOnceMetaKey` for recalled View-Once bubble metadata (`voMeta`) |
| `msgr_ar_vo_meta_extractor_v1` | `<init>(ThreadKey)` referencing `viewOnceMetaKey` → 8-arg method with `param[7] == int` | `viewOnceMetaExtractorMethod` for cold-start View-Once metadata extraction |

### Helper Pattern: Deep `findInstanceOf` (Background Observer)
In `archiveFromObserverCallback`, Messenger's `ThreadViewDataObserverCallback` arguments vary across builds (often wrapped several objects deep). `findInstanceOf(targetCls, obj, depth, seen)` traverses superclasses, `Object` fields, `Iterable`, and arrays up to depth 5 to locate both the `MessageList` and any fresh arguments needed to invoke `lastAdapterMethod` (so photos/media are archived in the background, not only text).

---

## 3. Deep Dive: `content_type=1` (Full-Res) vs `content_type=0` (Thumbnail)

This is the most important detail for reliable, crisp recalled photos in E2EE Armadillo chats.

### Why Messenger Has Both URIs
In Messenger's `com.facebook.xapp.messaging.threadview.model.photo.Photo` (inspected from `classes4.dex`):

| Field | Type | Meaning |
| --- | --- | --- |
| `A00` | `int` | `interventionType` |
| `A01`, `A02` | `int` | `photoHeightPx`, `photoWidthPx` |
| `A03`, `A04` | `int` | `thumbnailHeightPx`, `thumbnailWidthPx` |
| `A0G` | `String` | `photoStableCacheKey` (`tam-photo:...`) |
| `A0H` | `String` | `photoUri` (typically `msys://.../.tam-attachment/<pk>/...?content_type=1`) |
| `A0I` | `String` | `previewBlurHash` |
| `A0J` | `String` | `sentLocalThumbnailUri` |
| `A0K` | `String` | `thumbnailStableCacheKey` (`tam-thumbnail:...`) |
| `A0L` | `String` | `thumbnailUri` (typically `msys://.../.tam-attachment/<pk>/...?content_type=0`) |
| `A0Q` | `boolean` | `isTrustedExternalContentUri` |

Note that `MessengerAntiRecall.kt` does **not** hardcode `A0G`–`A0L`. Instead, `promoteThumbnailToFullRes()` scans all non-static, non-primitive declared fields on each `Photo` item structurally by value prefix:
- `startsWith("tam-thumbnail:")` → `thumbKeyField`
- `startsWith("tam-photo:")` → `fullKeyField`
- `startsWith("msys://") || startsWith("https://") || startsWith("http://") || startsWith("file://")` → `strUriFields` (or `uriFields` for `android.net.Uri`)

A single E2EE photo message record in the vault can contain **both**:
- `.../.tam-attachment/<pk>/...?content_type=1` → **full-res JPEG** (e.g., `112,801 B`)
- `.../.tam-attachment/<pk>/...?content_type=0` → **thumbnail JPEG** (e.g., `79,829 B`)

> **Important `resolveTamMapping()` caveat:** `resolveTamMapping()` computes:
> ```kotlin
> val lookupKey = "https://" + uriStr.substringAfter("://").substringBefore('?')
> ```
> Because Messenger strips the query string when keying `media_platform_tam_uri_local_file_mapping_<UID>.xml`, `content_type=1` and `content_type=0` share the same `lookupKey` prefix. Ranking by **both** `content_type` score and actual on-disk byte size handles both cases cleanly.

### E2EE `att.*` vs `prev.*` Files & `1-UUID` vs `2-UUID` TAM Mappings (Screen-Off Discovery)

In `files/bankAndEcho/media_bank/AdvancedCrypto/<UID>/persistent/`, Messenger separates full-res and thumbnail files by filename prefix:
- `att.<hash>.jpg` — full-resolution photo attachment (e.g. `720×1280`, `147,648 B`)
- `prev.<hash>.jpg` — preview/thumbnail file (e.g. `77,704 B`)

In `shared_prefs/media_platform_tam_uri_local_file_mapping_<UID>.xml`, each `Photo` (`is_decouple_tam=true`) uses two distinct path shapes:
- **1-UUID full-res key:** `https://com.facebook.orca.tam-attachment/<pk>/<uuid>`
- **2-UUID thumbnail key:** `https://com.facebook.orca.tam-attachment/<pk>/<preview_uuid>/<uuid>`

On-device verification showed that when photos arrive with the **screen off**, Messenger frequently downloads the full-res `att.<hash>.jpg` file **but only registers the 2-UUID key**, leaving the **1-UUID full-res key missing** (`410901226`, `410901227`, `410901229`). On restore, those recalled photos stalled as thumbnails with a loading animation.

Fixes implemented:
1. **`upgradePrevToAttPath(localPath)`:** When `resolveTamMapping()` sees `prev.<rest>`, it checks whether sibling `att.<rest>` already exists and is non-empty in the same directory and immediately upgrades to it.
2. **`deriveFullResTamKey(key)`:** Converts `.../.tam-attachment/<pk>/<preview_uuid>/<uuid>` → `.../.tam-attachment/<pk>/<uuid>`.
3. **Automatic `1-UUID` backfill:** Whenever either `attemptTamMirror()` (live background capture) or `restoreTamEntries()` (healing existing vault records) handles a non-`prev.` (`att.*`) file for a `2-UUID` key and the derived `1-UUID` key is missing from `SharedPreferences`, it writes `1-UUID -> att.<hash>.jpg` and logs:
   ```text
   [msgr-ar] tam-backfill 1-uuid -> 0iSKlVv7ZD8sQ1LD1n_L67BkdERs.jpg
   ```
   *(Never backfills from `prev.*` files.)*
4. **`.takeLast(48)` truncation caveat:** `mirrorLocalFile()` truncates `src.name.takeLast(48)`, which cuts off `att.`/`prev.` on long filenames. Always check `File(tam.localPath).name.startsWith("prev.")` against the original bank path, never the mirrored vault filename.

### How `uriQualityScore()` & `resolveLocalPhotoCandidate()` Rank Candidates

Implementation in [ArPhotoHelper.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArPhotoHelper.kt):

```kotlin
private fun uriQualityScore(uri: String): Int = when {
    uri.contains("content_type=1") -> 2   // Full-resolution photo
    uri.contains("content_type=0") -> 0   // Thumbnail
    else -> 1                             // Neutral (e.g. file:// already rewritten)
}
```

Comparison rule (used identically inside `resolveLocalPhotoCandidate()` and `promoteThumbnailToFullRes()`):
```kotlin
if (score > bestScore || (score == bestScore && size > bestSize)) {
    bestUri = candidateUri
    bestScore = score
    bestSize = size
}
```

`resolveLocalPhotoCandidate(ctx, keys, rawUri, allowAnyMediaFallback)` returns `Pair<fileUri, matchedKeyScore>?` using 3 stages (plus an in-memory `mirroredUriPathCache` fast path capped at 512 entries):

1. **Already local `file://`:** Verify `file.isFile && file.length() > 0L`. If `rawScore >= 2` (`content_type=1`), return immediately. Otherwise record as candidate and continue so a vault record with `content_type=1` can still upgrade it.
2. **TAM SharedPreferences fast path (`msys://`):** Look up `resolveTamMapping(ctx, rawUri)`. Prefer the mirrored vault file (`<sha256_24>_<safeName>`) over the original bank file. If `bestScore >= 2`, return immediately; otherwise continue checking the vault JSON in case a `content_type=1` variant exists under the same attachment PK.
3. **Vault JSON `media` map lookup:** For each key `k` in `keys`, read `records/<sha256(k)>.json` (with a `±3 ms` drift fallback in `restoreFromDiskVault()` for `senderId:13-digit-epochMs` keys):
   - Check exact key `mediaMap.optString(rawUri)` (scored with `rawScore`).
   - Extract `.tam-attachment/<pk>/` prefix (digits only) and evaluate **all** keys in `mediaMap` containing that prefix (each scored with `uriQualityScore(mk)`). Never `break` on the first match!
     - Because `<pk>` uniquely identifies one attachment, prefix matching safely pairs `content_type=1` and `content_type=0` for the **same** photo even inside multi-photo messages (`list.size > 1`).
   - Only when `!matchedInRecord && allowAnyMediaFallback` (where `allowAnyMediaFallback = (list.size == 1)`), evaluate all remaining keys in `mediaMap`. This prevents Photo #2 in a multi-photo message from accidentally displaying Photo #1.

### Why `promoteThumbnailToFullRes()` Never Stops Early

Previously, `firstNotNullOfOrNull` stopped at the first `declaredFields` entry that resolved to *any* local file — if `thumbnailUri` (`content_type=0`) appeared before `photoUri` (`content_type=1`), it chose the thumbnail and ignored the full-res file.

Now (in [ArPhotoHelper.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArPhotoHelper.kt)):
1. Deep-clones every `Parcelable` `Photo` item (preventing multi-photo items from mutating shared `liveCache` objects).
2. Collects all `strUriFields` and `uriFields` into a deduplicated list, and records `tam-photo:` / `tam-thumbnail:` keys as extra lookup keys (`itemLookupKeys`).
3. Calls `resolveLocalPhotoCandidate()` on **every** URI candidate and picks the global winner by `(bestScore, bestSize)`.
4. **Off-UI-thread `photo-wait`:** If unresolved on a background thread and any URI contains `.tam-attachment/`, briefly polls every `200 ms` (capped at `3.5 s` per call, `6 s` per `15 s` window) so fast-recalled E2EE photos resolve on their first render instead of handing a dead `msys://` spinner to Fresco.
5. Rewrites **all** `strUriFields` and `uriFields` on the `Photo` object to that single winning `file://` URI.
6. **Nulls stable TAM cache keys (`fullKeyField` / `thumbKeyField` -> `null`):**
   - Replaces the older `"gsf-local:<filename>"` sentinel (`8b7ee2b`), matching clean `OPEN_PHOTO`, `GIF`, and `STICKER_ASSET` records so Fresco/TAM never stalls on a missing or in-flight keyed entry showing a blur + spinner.
7. **Applies deterministic per-photo UUID + real JPEG bounds (`8b7ee2b`):**
   - Replaces the shared template UUID with `UUID.nameUUIDFromBytes(localName).toString().uppercase()` so cold-start photos do not collide in cache.
   - Calls `applyRealPhotoBoundsIfTemplate()` (`BitmapFactory.Options(inJustDecodeBounds = true)`) so recalled photos use their actual dimensions instead of stale template dimensions.
8. **Clears stale pending/loading/blur state ints (`28f2184`):**
   - On `isPhotoMsg`, clears primitive `int == 1` -> `0` (`A00`) and boxed `Integer` in `1..3` -> `null` (`A0A` / `A0B`) inherited from any in-flight E2EE template.
9. Logs only when changed or unresolved (avoiding spam on repeated Litho rebinds):
   ```text
   [msgr-ar] photo-fix k=410807489 strUris=2 pref=800cLHEJer0znBOLbuQrprxmMEOiAhKGxjZw.jpg score=2 bytes=112801 rw=1 keyRw=4
   ```
   - `score=2`: confirmed `content_type=1` full-res match
   - `score=1`: neutral (no `content_type=` query param on matched key)
   - `score=0`: `content_type=0` thumbnail only
   - `pref=NULL`: no local file found yet (download missed or purged before mirror)

### How to Re-check `content_type` in Future Messenger Versions
If a future update stops showing `score=2` or changes how E2EE photos are tagged:
1. Extract `classes*.dex` from the new Messenger `base.apk` and locate `com/facebook/xapp/messaging/threadview/model/photo/Photo`.
2. Check its `String` fields and URI scheme/query params in a newly captured vault record:
   ```bash
   adb -s 127.0.0.1:5555 shell "su -c 'ls -t /data/data/com.facebook.orca/files/gsf_recalled_vault/records/*.json | head -n 5'"
   ```
3. If Meta renames `content_type=1` / `content_type=0` (e.g., to a different query parameter or value), update only `uriQualityScore()` in [ArPhotoHelper.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArPhotoHelper.kt). Even without a query-param match, the `size > bestSize` tie-breaker automatically prefers larger full-res files.
4. If Meta changes the cache-key prefixes (`tam-photo:` / `tam-thumbnail:`), update the prefix checks inside `promoteThumbnailToFullRes()`.

---

## 4. Current Background Capture Implementation & Known Limits

When the chat (or Messenger UI) is closed or the screen is off, `adapterHook` does not run naturally. Background capture bridges this gap with a headless `MailboxThreadDataSource` pump:

### How Background Capture Currently Works
1. **Triggers (`pumpThread(threadId)`):**
   - `NotificationManager.notify(String, int, Notification)` and `NotificationManager.notify(int, Notification)` (parses numeric thread IDs from `tag`, `shortcutId`, `channelId`, or extras)
   - `MessagesNotificationManager` new-message notification hook (extracts `ThreadKey` directly or from nested `Message.threadKey`)
   - `Activity.onResume` for recently notified threads
2. **Template Capture (`installThreadSourcePumpHooks`):**
   - Resolves `MailboxThreadDataSource` via `msgr_ar_thread_source_v1` (`usingStrings("MailboxThreadDataSource", "addObserver: ")`).
   - Hooks its 9-arg constructor (`p[4] == long threadId`) and clones the constructor args into:
     - `perThreadTemplates[tid]`
     - `threadSourceTemplateE2ee` (`tid < E2EE_THREAD_ID_CUTOFF`)
     - `threadSourceTemplateOpen` (`tid >= E2EE_THREAD_ID_CUTOFF`)
3. **Headless Pumping (`pumpThread`):**
   - Gated by `Prefs.MESSENGER_ANTI_RECALL_BG_PUMP` (ON by default; can be toggled off independently for troubleshooting).
   - Debounced `3s` per thread (`100ms` while already active), max `4` concurrent pumps (`MAX_CONCURRENT_PUMPS = 4`), `15s` TTL (`PUMP_TTL_SECONDS = 15L`), `1.5s` boot delay (`PUMP_BOOT_DELAY_MS = 1_500L`, skipped when `threadSourceTemplateArgs != null`).
   - Acquires a brief `PARTIAL_WAKE_LOCK` (`gsf:ar-pump`) when `!pm.isInteractive`.
   - Reuses Messenger's real `args[3]` executor when available, clones the config object with `Unsafe.allocateInstance()` swapping `threadId` (`String` + matching `long` field), instantiates `MailboxThreadDataSource` with a dynamic `Proxy` no-op observer, and calls `addObserver`.
   - **Passive delivery (fixes `libstartup.so` `UtilityContext` deadlock & network freezes):** Previously, firing staggered `requestFetch(0)` calls on synthetic `MailboxThreadDataSource` instances triggered a `libstartup.so` spinloop bug (saturated `fcvtzu` deadline `0xFFFFFFFFFFFFFFFF` failing signed `deadline - now < 1` while holding `ExecutionContext::mutex`), pinning `UtilityContext` at 93–100% CPU until Android killed Messenger for `EXCESSIVE CPU USAGE` (appearing "offline"). As of `v3.0.7`, `pumpThread()` relies purely on passive `addObserver` delivery with **zero** synthetic `reqFetch(0)` calls.
4. **Media Archiving (`archiveFromObserverCallback`):**
   - Returns `Boolean` (`true` only when `msgList` has `count > 0`, preventing empty initial callbacks from suppressing the `600 ms` fallback).
   - Uses `findInstanceOf(targetCls, obj, depth, seen)` (depth 5, traversing superclasses, fields, `Iterable`, and arrays) to find the `MessageList` and fresh adapter arguments.
   - Invokes `lastAdapterMethod` on the top 16 and bottom 16 non-recalled rows so photos/videos/voice/docs/stickers are archived in the background (not just text).
   - Also writes raw text fallback rows directly to `recordIoExecutor` (filtering out tombstone text and respecting `RICHER_RECORD_TYPES`).
5. **Screen-Off TAM Mirroring (`attemptTamMirror`):**
   - Deduplicated per `"${keys.firstOrNull()}|$uriStr"` via `activeTamRetries` (prevents duplicate retry storms from repeated observer callbacks).
   - Bounded non-blocking retry schedule: `tamRetryDelaysMs = [250, 600, 1200, 2500, 5000, 8000, 12000]` ms (~29.5 s total).
   - Re-acquires `PARTIAL_WAKE_LOCK` (`delay + 5_000L`) before each screen-off retry.
   - Keeps retrying if only `prev.*` was mapped until `att.*` appears (via `upgradePrevToAttPath()`), and backfills missing `1-UUID` full-res TAM mappings (`deriveFullResTamKey()`).

### Cold-Start Persistence (Survives `LOW_MEMORY` / `SIGKILL` Without Opening a Chat)
Previously, `threadSourceTemplateE2ee` / `threadSourceTemplateOpen` lived only in RAM — after Android's Low Memory Killer (`reason=3 (LOW_MEMORY)`) killed Messenger, FCM wakeups logged `pump skipped (no template yet)` until a chat was opened once. On `main` (`v3.0.7`), **12** template slots plus `attach_type_meta.json` are persisted atomically (`.bak`-backed) under `filesDir/gsf_recalled_vault/`:

1. **`pump_template.json` (Headless `MailboxThreadDataSource` args, `d57866f`, `91404e2`):**
   - Persists `"ver": appVersionCode` (invalidated automatically on Messenger updates) + pure-value config fields (`I`, `J`, `Z`, `String`, boxed primitives) + `args[5..8]` booleans for both `e2ee` and `open` buckets.
   - `buildColdStartTemplateArgs()` synthesizes constructor args on a fresh process using `lastFbUserSession` + `lastThreadKeyById` (captured from `MessagesNotificationManager` / `X.5eu.<init>`) + `Unsafe.allocateInstance()` + `pumpBgExecutor`.
   - Logs `[msgr-ar] pump using cold-start template for <tid> (e2ee=<bool>)`.

2. **`photo_template.json` & `open_photo_template.json` (Cold-start `PHOTO` archiving, `9cda079`–`1452960`):**
   - In `archiveFromObserverCallback`, when `lastAdapterArgs == null`, `extractColdStartPhotosFromRow()` runs on every non-recalled row (checking `rf.isFile` rather than `> 500L` so small `~125 B` `STICKER` records are never overwritten).
   - **Does not gate on `EQ8` (`hasAttachmentsMethod`, col 117):** verified live that `EQ8` returns `false` on both E2EE and Open `JQLResultSet` media rows, while `ChildResultSetUtils.A01(msgList, row)` (`msgr_ar_cold_attach_v1`) returns the attachment row directly.
   - Reads exact `mColumnCount` (`coerceIn(1, 320)`, covering `X.6rK`'s `245+` columns) with `getString` and `getNullableLong`/`getLong` — zero hardcoded column indices.
   - **Auto-renewing, `.bak`-backed, self-healing templates (`6b3ab72`, `3ec0ce2`, `28f2184`):**
     - `writeFileAtomicWithBackup()` writes each template atomically alongside a `.bak` copy; `readTemplateJsonWithBackup()` automatically falls back to `.bak` if the primary file is missing or truncated.
     - `loadValidTemplate()` validates both `ver == appVersionCode` and `unmarshalParcelableBase64(...) != null` before returning any template.
     - Templates auto-renew periodically (`TEMPLATE_RENEW_INTERVAL_MS = 6h`, `PUMP_TEMPLATE_RENEW_INTERVAL_MS = 30m` per `e2ee`/`open` bucket).
     - `persistPhotoTemplateIfNeeded()` rejects dirty E2EE `PHOTO` templates carrying non-zero parcel header slots `ints[5]`/`ints[6]` (offsets 20 & 24, matching in-flight pending/blur photos) and immediately heals stale/dirty templates on disk.
   - **E2EE (`photo_template.json`):** Normalizes `https://...tam-attachment/` → `msys://...tam-attachment/`; when raw URIs are omitted, synthesizes `1-UUID` and `2-UUID` candidates (`content_type=1&is_decouple_tam=true`), preserving **`oneUuidCands.take(4) + twoUuidCands.take(12)`** (so `2-UUID` mappings aren't starved) and feeding them into `tam-retry` + `tam-backfill`.
   - **Open/Group (`open_photo_template.json`, falling back to `photo_template.json`):** Scans direct signed `https://scontent.*.fbcdn.net/...` CDN URLs (excluding `static.xx.fbcdn.net/rsrc.php/` spinner GIFs), prefers full-res over resized `stp=` preview tokens (`isOpenThumbUrl()`), and downloads images locally via `httpMediaExecutor`.

3. **`video_template.json` & `open_video_template.json` (Cold-start & warm local `VIDEO` archiving, `4ad86b8`–`cc7110e`):**
   - Persists `video_template.json` (E2EE `.tam-attachment/` videos) and `open_video_template.json` (non-`ENCRYPTED_VIDEO` `https://` videos) from real `VIDEO` (`X.5nf`) messages.
   - **Open/Group (`e2ee=false`):** Detects videos by URL (`.mp4`/`.webm`/`.mov`/`/video`/`efg=`) even when the MIME column reports `image/jpeg`, skips `rsrc.php` spinner GIFs, switches `ENCRYPTED_VIDEO` → `VIDEO` (`declaringJavaClass`), preserves `[thumb, video]` parcel slot order (`vSlot=1 tSlot=0`), strips stale `<MPD>` DASH manifests and `data:image/` blur previews, downloads both `.mp4` (capped at `50 MB`, with HTTP **`Range`** resume on `.tmp` files for large videos) and real thumbnail locally via `httpMediaExecutor`, and replaces stale/zeroed template `durationMs` with the real MP4 `moov`/`mvhd` duration on restore (`video-dur-fix durMs=... rw=2`).
   - **E2EE (`e2ee=true`):** Deterministically inspects `2-UUID` `shared_prefs` mappings (`<pk>/<THUMB_UUID>/<VIDEO_UUID>`) to pick segment 2 as `videoUuid` and segment 1 as `thumbUuid`. In `attemptTamMirror()`, `tryAssembleExoVideoToVault()` stitches contiguous `*.v3.exo` chunks from `filesDir/bankAndEcho/media_bank/AdvancedCrypto/<uid>/persistent/<VIDEO_UUID_UNDERSCORED>/` into `gsf_recalled_vault/media/<hash>_video.mp4`.
   - **30s+ streaming MP4 clamper (`clampPartialMp4`, `cc7110e`):** For large videos whose `mdat` tail is still incomplete, rewrites `stts`/`ctts`/`stsc`/`stsz`/`stco`/`co64`/`stss` inside `moov` so the downloaded prefix plays cleanly without hanging or corrupting at the truncated boundary. Also skips view-once videos (`view-once` guard), tracks `isPendingLocalVideo(msg)` + `videoUriToCacheKeys` / `photoUriToCacheKeys` for safe cache eviction when full files finish saving.
   - **Warm capture & offline restore:** `buildSnapshotInMemory()` collects nested `videoSources` URIs recursively (`includeHttp = true`), and `rebuildVideoMessage()` uses `remapMediaUrisRecursive()` + `stripDashManifestRecursive()` so recalled videos play offline from local disk instead of hitting revoked remote chunks or stale `<MPD>` manifests.

4. **Cold-start `AUDIO` (voice notes) & `STICKER` capture (`9c43d9f`, verified live):**
   - Plain JSON records (no Parcelable template required).
   - **`AUDIO`:** Open/Group mirrors `https://cdn.fbsbx.com/...` (`.ogg`/`.m4a`/`.aac`/`.wav`/`.opus`/`.mp3`/`audioclip`) via `httpMediaExecutor` (`4,242,513 B` verified live); E2EE synthesizes `msys://...tam-attachment/<pk>/<uuid>?content_type=1&is_decouple_tam=true` and mirrors via `tam-retry` (`410808079` verified live). `rebuildAudioMessage()` checks `remappedPaths[uriStr]` first so mirrored `https://`/`msys://` voice clips remap to local `file://`.
   - **`STICKER` (`5nc`):** `extractColdStartStickerFromRow()` reads DexKit-resolved `stickerIdMethod` (`java.lang.Long`) and archives `{"type":"STICKER","strs":[null, stickerId, null]}` (incl. Like / thumbs-up; verified live `sid=36514191117025155`).

5. **Cold-start `STICKER_ASSET` (`5nd`), `GIF` seeds & self-learning `attach_type_meta.json` (`a625752`–`afcd63b`):**
   - **Zero hardcoded JQL column indices:** `recordAndLearnAttachTypeCol()` compares small integer columns (`1..20`) between live `PHOTO` (`5na`) and `STICKER_ASSET` (`5nd`) rows (and later `GIF` rows), persists `{"ver": appVersionCode, "col": ..., "saVal": ..., "phVal": ..., "gifVal": ...}` atomically to **`attach_type_meta.json`**, and loads it on cold start (on Messenger `348119480`, learned `col=8, saVal=1, phVal=2, gifVal=3`).
   - **Sticker asset seeds (`sticker_asset_template.json` / `open_sticker_asset_template.json`):** `persistStickerAssetTemplateIfNeeded()` captures clean `Photo` parcels from live `STICKER_ASSET` (`5nd`) messages (skipping `file://`). On cold start, rows matching `learnedStickerAssetTypeVal` are archived as `"type":"STICKER_ASSET"` with `"item"` (single `Photo` parcel, stripping any `tam-photo:`/`tam-thumbnail:` keys on photo-template fallback, writing `chosenFull` to both URI slots) and `"summary":"[Sticker]"`.
   - **`STICKER_ASSET` restore & promotion fixes:** `rebuildStickerAssetMessage()` calls `remapMediaUrisOnObject(photo, remappedPaths)`, and `promoteThumbnailToFullRes()` handles `stickerAssetModel` (single `Photo`) so cold-start E2EE custom PNG/WebP stickers promote full-res local files and clear `tam-*` cache keys.
   - **GIF seeds (`gif_template.json` / `open_gif_template.json`):** `persistPhotoTemplateIfNeeded()` routes GIF `PHOTO` records (`image/gif`, `entity_type=6`, `GIPHY`, `Tenor`, `image/webp` + `/v/t59.2708-21/`, or E2EE WebP GIFs `image/webp` + `.tam-attachment/` without `tam-photo:`/`tam-thumbnail:`) into dedicated GIF templates without polluting `photo_template.json` / `open_photo_template.json`. Cold-start GIF rows rewrite stale `msgr_media:/` fallback strings to `chosenFull`, set `"summary":"[GIF]"`, skip `.mp4` URLs when `isGifByCol` is true, and download candidate `.webp` URLs so `promoteThumbnailToFullRes()` picks the animated WebP (largest file) over static previews.
   - **Known partial issue:** Some cold-start Open/Group GIF rows (`cTypeCol=3`, `exts=[mp4, webp, webp]` on `cdn.fbsbx.com/v/t59.2708-21/`, e.g., `7544597818421030174`) still archive as `VIDEO` (`5nf`) because an earlier `video/` MIME column sets `isVideo = true` before the `isGifByCol` check runs.

6. **Full `XMA` / Shared Link Capture (`1b5bb15`, `5eb28cf`, verified live):**
   - Added `TYPE_XMA` to `RICHER_RECORD_TYPES` so plain `TEXT` fallback rows never overwrite saved `XMA` records.
   - Recursively traverses `String`, `CharSequence`, `Uri`, `Iterable`, and `Array` fields (plus `msgList` row `textMethod`) instead of shallow `.take(4)` string capture.
   - Unwraps Facebook/Messenger redirect links (`l.facebook.com`, `lm.facebook.com`, `l.messenger.com` `/l.php?u=...`) via `unwrapFacebookRedirectUrl()`, persists extracted URLs in `"urls"` `JSONArray`, prefers fuller `msgList` row text on `TYPE_TEXT`, and appends missing `"urls"` on restore.
   - Filters internal metadata and expiring media URLs in `isJunkXmaString()` / `isMediaCdnPreviewUrl()`: skips `UNKNOWN`, `XMA_MESSAGE`, `xma_*`, MIME prefixes (`image/`, `video/`, `audio/`), 36-char UUIDs, `/messaging/lightspeed/media_fallback/`, and `access_token=` URLs.

> **Caveat on Android `force-stop`:** `am force-stop` / Settings Force Stop sets `stopped=true`, which blocks **all** FCM/push broadcasts at the OS level until Messenger is opened manually. `kill -9` / `LOW_MEMORY` keeps `stopped=false` and is fully covered by the **12** persisted vault metadata/template files above (`pump_template.json` [`e2ee` & `open`], `photo_template.json`, `open_photo_template.json`, `video_template.json`, `open_video_template.json`, `doc_template.json`, `open_doc_template.json`, `sticker_asset_template.json`, `open_sticker_asset_template.json`, `gif_template.json`, `open_gif_template.json`, `attach_type_meta.json`).
> **Non-root LSPatch:** All anti-recall hooks read prefs through lock-free `HookPrefs` (`syncedCache` + background `gsf-prefs-sync` executor using `PrefsProvider` ContentProvider IPC + `ACTION_SYNC_PREFS` broadcast + `filesDir/gsf_prefs_cache.json`).

---

## 5. Resilience Fixes for Fast Sends, Bursts & Background Capture

Every one of these addresses a real failure mode verified on-device:

| Failure Mode | Fix in `MessengerAntiRecall.kt` |
| --- | --- |
| **Infinite `baseMsg.equals` recursion** (`WeakHashMap.containsKey` called `X.5na.equals` -> `baseMsgEqualsHook` -> `StackOverflowError`, rotating 4 MB logs every ~15 s) | Replaced `WeakHashMap` with lock-free identity-only `WeakIdentityKey` (`System.identityHashCode` + `===`) + `ReferenceQueue` inside `ConcurrentHashMap`, plus `inBaseMsgEqualsHook` `ThreadLocal` guard. |
| **Second image in a fast burst / screen-off Doze not yet in TAM on arrival** | Deduplicated non-blocking retries (`activeTamRetries`) via `pumpExecutor.schedule(..., delayMs)` dispatching to `ioExecutor`: `tamRetryDelaysMs = [250, 600, 1200, 2500, 5000, 8000, 12000]` ms with per-retry `PARTIAL_WAKE_LOCK` (`delay + 5_000L`). Logs `[msgr-ar] tam-retry ok k=... try=... kind=prev\|att bytes=...`. |
| **Screen-off photo missing `1-UUID` full-res TAM mapping (`<pk>/<uuid>`)** | `upgradePrevToAttPath()` prefers sibling `att.*` over `prev.*`, and `deriveFullResTamKey()` backfills missing `1-UUID` keys from `2-UUID` `att.*` entries in both `attemptTamMirror()` and `restoreTamEntries()`. |
| **Later retry or Phase 1 overwriting a saved full-res entry** | Phase 1 skips writing if the file already contains `"media":{"`. Phase 2 reads and **merges** existing `"media"` and `"tam"` maps on disk before writing (never drops an already-mirrored `content_type=1` entry). |
| **Truncated JPEG visible to Fresco during concurrent copy** | `mirrorLocalFile()` copies to `<dstName>.tmp-<threadId>` and atomically renames to `<dstName>`. |
| **Empty/unhydrated `PhotoMessage` (`X.5na`) poisoning `liveCache`** (causing `recalled(B-cache)` to skip `restoreFromDiskVault` and show blank with zero `photo-fix` log) | Added `isUsableMessageForCache()` (checks non-null item in `photoMsgListField`, non-null video, non-empty/non-tombstone text). `cacheLive()` refuses unusable messages, and `Case B` falls straight through to `restoreFromDiskVault()` if a cached object is unusable before or after cloning. |
| **Recalled tombstone text archived as a real message** (`"[Recalled] X deleted a message"`) | `isPlaceholderTombstoneText()` / `tombstoneTextRegex` blocks EN/VI tombstone strings from `buildSnapshotInMemory()`, `archiveFromObserverCallback()`, and `liveCache`. |
| **Open vs E2EE template cross-contamination in background pump** | Separate `threadSourceTemplateE2ee` and `threadSourceTemplateOpen` partitioned by `E2EE_THREAD_ID_CUTOFF = 1_000_000_000_000L`. |
| **Bogus IDs flooding `MAX_CONCURRENT_PUMPS`** | Do **not** hook `MailboxSDKJNI` dispatch with guessed numeric IDs; only trigger `pumpThread()` from real thread IDs parsed out of `NotificationManager.notify`, `MessagesNotificationManager`, and `Activity.onResume`. |
| **In-RAM `MailboxThreadDataSource` template lost on `LOW_MEMORY` kills** | Persisted version-tagged pure-value `pump_template.json` (`e2ee` & `open` buckets) + `buildColdStartTemplateArgs()` (`lastFbUserSession` + `lastThreadKeyById` + `Unsafe.allocateInstance()`). |
| **Cold-start E2EE `PHOTO` rows missed (`no adapterArgs yet`, `eq8=false`, no `msys://` URI in `JQLResultSet`)** | Removed `EQ8` gate when `msgr_ar_cold_attach_v1` wrapper is resolved; scanned all `mColumnCount` columns (`<= 320`); synthesized `1-UUID`/`2-UUID` `tam-attachment` URIs from `pk` + UUID tokens and cloned `photo_template.json`. |
| **Cold-start Open/Group `PHOTO` rows missed (`scontent` CDN URLs, no `.tam-attachment/`)** | Added `open_photo_template.json` (fallback `photo_template.json`), dynamic `https://` CDN URL scanning excluding `rsrc.php` spinner GIFs, `isOpenThumbUrl()` full-res preference, and `httpMediaExecutor` local mirroring. |
| **Open/Group cold-start `VIDEO` misclassified as `PHOTO`, swapped slots, or cut off at `2s`** | URL-based video detection (`.mp4`/`.webm`/`/video`/`efg=`), `ENCRYPTED_VIDEO` → `VIDEO` enum conversion, `[thumb, video]` slot order fix (`vSlot=1 tSlot=0`), stale `<MPD>`/`data:image/` strip, and `parseMp4DurationMs()` (`moov`/`mvhd`) rewriting template `durationMs` (`video-dur-fix durMs=... rw=2`). |
| **Recalled E2EE `VIDEO` cut off after cached ExoPlayer prefix (`0 B` server tail)** | Revived local video saving (`50 MB`/file cap): `tryAssembleExoVideoToVault()` stitches complete `*.v3.exo` chunks from `AdvancedCrypto/<uid>/persistent/<VIDEO_UUID_UNDERSCORED>/` once MP4 `mdat` matches expected end, and `rebuildVideoMessage()` remaps nested `videoSources` recursively + strips `<MPD>`. |
| **Cold-start `AUDIO` / `STICKER` skipped & `https://` audio not remapped on restore** | Added template-free cold-start `AUDIO` (Open + E2EE) and `STICKER` (`stickerIdMethod`) capture, `rf.isFile` skip guard (protects `~125 B` `STICKER` records), and `remappedPaths[uriStr]` lookup in `rebuildAudioMessage()` (verified live). |
| **Cold-start custom sticker (`STICKER_ASSET` / `5nd`) rendered as static `PHOTO` (`5na`)** | Added self-learning `attach_type_meta.json` (zero hardcoded column indices; learned `col=8, sa=1, ph=2, gif=3`), `sticker_asset_template.json` / `open_sticker_asset_template.json` seeds, `remapMediaUrisOnObject()` in `rebuildStickerAssetMessage()`, and `stickerAssetModel` support in `promoteThumbnailToFullRes()` (verified live on E2EE PNG sticker `66,072 B`). |
| **Cold-start `GIF` polluting `photo_template.json` or picking static preview** | Added `gif_template.json` / `open_gif_template.json` seeds, `gifVal` learning in `attach_type_meta.json`, `msgr_media:/` rewrite, and `isGifByCol` check before video URL fallback. Verified live on E2EE GIF (`1,119,780 B` & `270,637 B` `.gif`) and warm Open/Group GIF (`242,472 B` animated WebP); *partial*: some cold-start Open/Group GIF rows (`video/` MIME + `cTypeCol=3` + `.mp4` + `.webp`) still archive as `VIDEO`. |
| **App appearing "offline" / `UtilityContext` 93–100% CPU freeze until `kill -9`** | Two root causes fixed: (1) Throttled `schedulePrune()` to once per 10 min (`PRUNE_INTERVAL_MS`), called `HttpURLConnection.disconnect()`, filtered `resolveTamMapping()` to `media_platform_tam_uri_local_file_mapping_*.xml` with 10s cooldown, short-circuited `logAttachSignatureIfNeeded()`, and tore down synthetic `activePumps[tid]` on native open (`278cd0b`). (2) Disassembled `libstartup.so` and proved synthetic `reqFetch(0)` storms hit a spinloop bug (`deadline_ns` saturating to `0xFFFFFFFFFFFFFFFF` while holding `ExecutionContext::mutex`). As of `v3.0.7`, `pumpThread()` uses purely passive `addObserver` delivery (real `args[3]` executor, `MAX_CONCURRENT_PUMPS = 4`, `15s` TTL, zero synthetic `reqFetch(0)` calls) behind `Prefs.MESSENGER_ANTI_RECALL_BG_PUMP`. |
| **Outdated "open E2EE & group chat to activate" toast on every cold start** | `hasPersistedPumpTemplate()` now suppresses the cold-start toast and notification whenever `pump_template.json` matches the current `appVersionCode`. On a brand-new install, shows `"Anti-Recall active — open 1 chat once after fresh install"`. |
| **Deterministic live-recall UI diffing** | All 4 diff hooks (`OnCheckIsSameContent`, `isEquivalentProps`, `DiffUtil.Callback.areContentsTheSame`, `baseMsg.equals`) delegate to `shouldForceRerenderPair(a, b)` using identity-only `recalledMsgInstances` (never key-based flags). |
| **E2EE recalled photos stuck blurred / spinning (`photo_template.json` pollution & fast-recall race)** | Deep-cloned multi-photo items (`ba26f76`), preserved `oneUuidCands.take(4) + twoUuidCands.take(12)` and added `±3 ms` drift lookup (`ab8ab68`), added off-UI-thread `photo-wait` (`3.5 s` / `6 s` per `15 s` window, bumped in `v2.6.4-rc1`), matched `photoUriToCacheKeys` by `.tam-attachment/<pk>/` prefix on `tam-retry` completion, persisted unresolved `B-cache` photos to disk before eviction (`v2.6.4-rc1`), added `.bak`-backed auto-renewing templates (`6b3ab72`), nulled `tam-*` keys + real JPEG bounds + unique per-photo UUIDs (`8b7ee2b`), cleared stale `A00`/`A0A`/`A0B` pending/blur state ints, and rejected dirty E2EE templates with non-zero header slots `ints[5]`/`ints[6]` (`28f2184`). |
| **30s+ / >50s E2EE videos truncated at cached boundary (`~4.2 MB` / `Code=3` after restart)** | Added streaming MP4 box parser/clamper `clampPartialMp4()` (rewriting `stts`/`ctts`/`stsc`/`stsz`/`stco`/`co64`/`stss`), HTTP `Range` resume, `view-once` guard, `isPendingLocalVideo()`, zeroed E2EE template duration restoration, and `videoUriToCacheKeys` eviction (`345e5a1`–`cc7110e`). In `v2.6.4-beta6` (`87b3263`, `962097c`): kept `msys://` live while `.v3.exo` chunks were written within `20s`, added adaptive 5-min local retry tail, removed dead `msys-vid-probe`, and skipped `gsf-*` threads in `MessengerInstants.captureMp4IfValid()`. In `v2.6.4-rc2` (`2ffb6a4`, `cd06ef1`, `1303dce`): rescued stale `_play.mp4` JSON references to sibling complete `_video.mp4` (`restoreFromDiskVault()` + `updateVaultVideoRecordMedia()`), kept post-restart `msys://` fallback strictly clamped (MSYS drops recalled metadata with `ErrorDomain Code=3`), added per-video `exoAssemblyLocks` + thread-ID temp files, avoided spamming `evictLiveCache` during active buffering, and added [ArE2eeVideoDl.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArE2eeVideoDl.kt) hooking `E2EEStreamingDataSourceInternal` (pure DexKit `msgr_ar_e2ee_ds_v1`) to stream the remaining bytes straight to `<hash>_video.mp4` past ExoPlayer's ~50s / ~4.2 MB buffer ceiling (verified live: `16,695,998 / 16,695,998 B` in `21.7s` while `.v3.exo` capped at `4,186,430 B`). |
| **Shared links / Facebook posts (`XMA`) truncated or polluted with internal tokens** | Added `TYPE_XMA` to `RICHER_RECORD_TYPES`, recursive `String`/`CharSequence`/`Uri`/`Iterable`/`Array` + `msgList` row capture, `unwrapFacebookRedirectUrl()`, and `isJunkXmaString()` / `isMediaCdnPreviewUrl()` filtering `UNKNOWN`, `XMA_MESSAGE`, `xma_*`, MIME prefixes, UUIDs, `/messaging/lightspeed/media_fallback/`, and `access_token=` (`1b5bb15`, `5eb28cf`). |
| **Group/Open multi-photo albums only opening photo #1** | Cold-start Open/Group photos inherited the template's single 16-digit numeric attachment ID (`open_photo_template.json`) instead of E2EE's 36-char UUID. `promoteThumbnailToFullRes()` ([ArPhotoHelper.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArPhotoHelper.kt)) and `extractColdStartPhotosFromRow()` ([ArColdStart.kt](app/src/main/java/dhp/tpl/groupstickerfix/antirecall/ArColdStart.kt)) now assign deterministic unique 16-digit numeric IDs to colliding non-message-key numeric ID fields (`c4db5fe`, zero hardcoded obfuscated names). |
| **View-Once save button / `gsf_vo_video.mp4` cache appearing on normal photos & videos** | `MediaViewFragment` is shared by normal media and modern E2EE View-Once. `isViewOnceMediaViewer(frag)` ([MessengerInstants.kt](app/src/main/java/dhp/tpl/groupstickerfix/MessengerInstants.kt)) strictly checks `arguments`, `message_key`, `media_message_items_key`, `MediaMessageItem`, and `EphemeralMediaData`/`EphemeralMediaType`/`EphemeralMediaState` before showing the button or caching (`962097c`, `0bf2b34`). |

### Known Notes & Limitations (`v3.0.7`)
- **Pre-restart recalled E2EE videos:** Once Messenger restarts after an E2EE video is recalled, MSYS drops its attachment metadata permanently (`MCAMailboxAdvancedCryptoTransportMediaErrorDomain Code=3`). Any video already recalled & killed before `v2.6.4-rc2` downloaded it remains playable up to its cached clamped `_play.mp4` prefix; new E2EE videos opened during a live session are downloaded to 100% by `ArE2eeVideoDl.kt`.
- **OS Doze (`mForceIdle=true`):** On devices where Android forced Doze stays enabled, background sockets for Messenger may be blocked by the OS (`Operation not permitted` / DNS failures) regardless of this module. `dumpsys deviceidle unforce` clears it temporarily.
- **Open/Group cold-start GIFs:** Rows delivered with an earlier `video/` MIME column alongside `cTypeCol=3` and `[mp4, webp, webp]` URLs may still archive as `VIDEO` (`5nf`).
- **Template save-guard coverage:** The dirty parcel header (`ints[5]/ints[6] != 0`) save guard currently applies to E2EE `PHOTO` templates (`photo_template.json`). `GIF` (`gif_template.json`), `STICKER_ASSET` (`sticker_asset_template.json`), and `VIDEO` (`video_template.json`) templates remain clean in testing but do not yet share an equivalent header-state guard; stale `VIDEO` durations are already handled at restore time.
- **Temporary diagnostic logs:** One-shot `photo-dump[recalled]` / `photo-dump[live]`, `xma-dump`, and `e2ee-full-dl` diagnostic log lines remain enabled.

---

## 6. Step-by-Step Guide to Redo / Port on a Later Messenger Version

### 1. Pull Messenger APK & Extract DEX Files
```bash
APK_PATH=$(adb -s 127.0.0.1:5555 shell pm path com.facebook.orca | head -n1 | cut -d: -f2 | tr -d '\r')
adb -s 127.0.0.1:5555 pull "$APK_PATH" base.apk
mkdir -p dex && unzip -q base.apk 'classes*.dex' -d dex
```

### 2. Locate Target Classes in Specific DEX Files
Use the Python locator in [MESSENGER_HOOKS.md](MESSENGER_HOOKS.md#L18-L35) or `apktool` on just the matching DEX:
```bash
# Common stable class names to check first:
# - com/facebook/xapp/messaging/threadview/model/photo/Photo
# - com/facebook/xapp/messaging/threadview/model/doc/Doc
# - com/facebook/messaging/notify/client/MessagesNotificationManager
# - MailboxMessagesAdapter / MailboxThreadDataSource
```

### 3. Verify Every DexKit Resolver in LSPosed Logs
On a rooted device with LSPosed / Vector (`logcat` rotates too fast on many devices — always read persisted files):
```bash
adb -s 127.0.0.1:5555 shell "su -c 'f=\$(ls -t /data/adb/lspd/log/modules_*.log | head -n 1); grep \"msgr-ar\" \"\$f\" | tail -n 60'"
```

On cold start, verify all of these lines appear:
- `hooked isUnsent on N/N MessageList impl(s)`
- `core getters resolved (...)`
- `contentType getters resolved (...)`
- `id getters resolved (...)`
- `timestamp getter resolved (...)`
- `resolved poison metadata keys (unsent=true, deleted=true)`
- `resolved View-Once metadata key (ok=true, cls=...)`
- `resolved View-Once metadata extractor (ok=true, cls=...)`
- `recall flag getters resolved (...)`
- `DocMessage resolved -> ...`
- `models: tombstone=... text=... photo=... video=... audio=... doc=... sticker=... stickerAsset=...`
- `hooked adapter -> ...`
- `hooked N notification method(s)`
- `thread source resolved (...)`
- `cold-start attach wrapper -> A01`
- `hooked border provider on N/N impl(s)`
- `hooked section diff / isEquivalentProps / baseMsg equals / diff callback`

If any single line is missing, check the corresponding **Cache Key** row in Section 2 above, confirm its anchor string or parameter count in smali, and update only that DexKit matcher in `MessengerAntiRecall.kt`. **Clear stale Resolver cache entries by bumping the cache-key suffix (e.g., `_v2` → `_v3`)** whenever a matcher changes.

### 4. Verify Live Photo Capture & Recall Behavior
```bash
adb -s 127.0.0.1:5555 shell "su -c 'f=\$(ls -t /data/adb/lspd/log/modules_*.log | head -n 1); grep -E \"photo-fix|tam-retry|tam-backfill|pump skipped|recalled\\(|buildSnapshotInMemory\" \"\$f\" | tail -n 40'"
```
What healthy output looks like:
- Cold-start pump after `LOW_MEMORY`/`kill -9`: `pump using cold-start template for <tid> (e2ee=true|false)`
- Cold-start E2EE photo capture: `cold-start attach synth k=<id> eq8=false ...` → `cold-start archived PHOTO k=<id> ... items=1 uris=1|6`
- Cold-start Open/Group photo capture: `cold-start attach open k=<id> eq8=false mime=image/... urls=2 thumbDiff=true` → `cold-start archived PHOTO ...`
- Cold-start Open/Group video capture: `cold-start archived VIDEO k=<id> eq8=false open=true urls=2 vSlot=1 tSlot=0 vExt=mp4 tExt=jpg dlCount=2 localSave=true`
- Open/Group video duration fix on restore: `video-dur-fix durMs=13567 rw=2`
- Cold-start E2EE video capture & assembly: `cold-start archived VIDEO k=<id> eq8=false pk=<pk> video=<8hex> thumb=<8hex> ... localSave=true` → `exo-video ok k=<id> try=1..7 bytes=<size> full=true`
- Cold-start voice/sticker capture: `cold-start archived AUDIO ...` / `cold-start archived STICKER k=<id> sid=<id>`
- Fast background send: `tam-retry ok k=<id> try=1..7 kind=att bytes=<size>`
- Missing 1-UUID key healed: `tam-backfill k=<id> 1-uuid -> <name>.jpg`
- Recalled photo restore: `photo-fix k=<id> strUris=2 pref=<name>.jpg score=2 bytes=<fullres> rw=0..2 keyRw=0..2`
- **Red flags to investigate:**
  - `pump skipped for <tid> (no template yet)` → Android likely killed Messenger via `LOW_MEMORY`; verify with `adb shell dumpsys activity exit-info com.facebook.orca | head -n 30`.
  - `photo-fix EMPTY k=<id> list=null|0` → `PhotoMessage` had an empty list field; check `photoMsgListField` resolution in `msgr_ar_models_v1`.
  - `recalled(B-cache-empty)` → `liveCache` or clone returned an empty model; check whether `restoreFromDiskVault` succeeded on the next line.
  - `buildSnapshotInMemory null ... (list=... first=... parcel=...)` → shows exact reason (`list=null`, `list=0`, non-`Parcelable` item, or exception).
  - `photo-fix ... pref=NULL` → file was never mapped/mirrored before recall; check `resolveTamMapping()` and whether `tam-retry` ran.
  - `photo-fix ... score=0` → only `content_type=0` thumbnail was captured; check if `content_type=1` arrived later or changed query-param name.
  - Rapid 4 MB LSPosed log rotation → check for recursion in `baseMsgEqualsHook` or any hook invoking `.equals()` on message objects.

### 5. Always Verify Visually on Android
Logs alone do not prove Fresco rendered the JPEG (e.g., E2EE spinner/blurhash overlays can persist even when the local file exists). Always capture real screenshots after installing:
```bash
adb -s 127.0.0.1:5555 exec-out screencap -p > check.png
```
Confirm both foreground and background send+recall cases render crisp images with red recalled borders—and test a 2+ photo burst recalled quickly to verify parallel mirroring, `tam-retry`, and `content_type=1` selection.

### 6. `v3.0.0` Reliability Updates
- **E2EE pump seed shadowing fix (`ArBackgroundPump.kt`):** `pumpThread()` now resolves persisted disk cold-start templates (`buildColdStartTemplateArgs`) **before** falling back to an opposite-type in-memory `threadSourceTemplateArgs`, borrowing the live executor when available so an existing E2EE seed is never shadowed by an Open config (`threadType=2` / `flags=0` vs E2EE `threadType=15` / `flags=4096`).
- **12-slot Template Seed Status IPC (`ArColdStart.kt`, `HookEntry.kt`, `Prefs.kt`, `PrefsProvider.kt`, `SettingsActivity.kt`):** Messenger reports all 12 cold-start template slots (`pump`, `photo`, `video`, `doc`, `sticker`, `gif` × `e2ee`/`open`) via `ContentProvider.call(..., METHOD_REPORT_SEEDS)` on startup, first `Activity.onResume` if not yet reported, template write, and on-demand `ACTION_QUERY_SEEDS` broadcast (retries automatically on transient IPC errors — works on both root LSPosed and non-root LSPatch Local mode).
- **Repeated `photo-wait timeout` stall fix (`ArPhotoHelper.kt`):** Unmirrored recalled E2EE `.tam-attachment/` photos that time out are recorded in `photoWaitTimedOutKeys` so they only wait once per session (`1.5s` cap / `3s` 15s-window budget) and automatically clear if a mirrored file resolves later.

### 7. `v3.0.1–v3.0.4` Hotfix Updates
- **Optional Recall Alerts (`Prefs.MESSENGER_ANTI_RECALL_NOTIFY`, OFF by default):** `notifyRecalledMessage()` is now gated behind its own independent toggle (`messenger_anti_recall_notify`) so blocking notification retraction (`UnsendMessage`) no longer forces toast/notification alerts unless explicitly enabled.
- **Anti-Recall Hook Failure Toasts (`PatchMonitor.reportFailure`):** Wired failure-only toasts (gated by each tweak's `Prefs.*` key; zero toasts on success) across `ArBackgroundPump.kt`, `ArE2eeVideoDl.kt`, `ArResolvers.kt`, `ArColdStart.kt`, and `ArBorderHooks.kt` so any missing method/template/pump error is surfaced immediately.
- **Recalled Photo Aspect Ratio & EXIF Fix (`v3.0.4`, `ArPhotoHelper.kt`):** On Messenger's `Photo` model, obfuscated `int` fields are sorted alphabetically (`photoHeightPx` before `photoWidthPx`, `thumbnailHeightPx` before `thumbnailWidthPx`). `applyRealPhotoBoundsIfTemplate()` now resolves each field structurally via `toString()` sentinel matching (cached per class with `finally` restore), swaps dimensions for rotated EXIF orientations (`90°`/`270°`/transpose/transverse), and updates `aspectRatio` — fixing both new and existing vaulted photos automatically on reload.

### 8. `v3.0.5–v3.0.6` Edited Text Message History & Own-Message Exclusion
- **Toggle (`Prefs.MESSENGER_ANTI_RECALL_EDITS`, ON by default with Anti-Recall):** Captures previous unedited version(s) of text messages when Messenger delivers an updated text row (live adapter, closed-chat background pump `archiveFromObserverCallback()`, and `archiveSnapshotAsync()` merges).
- **Persistence & Format:** Stores an `"edits"` `JSONArray` (up to 20 versions, always keeping the very first original text) inside `records/<hash>.json` so history survives restarts and recalls. Renders `<current>\n\n[Original]\n<prior>` (localized `[Chưa chỉnh sửa]` in Vietnamese; numbered `1., 2., ...` for multiple edits), while keeping `liveCache` clean and combining cleanly with `[Recalled] ` when an edited message is later recalled.
- **Render-Time Injection (`v3.0.6`, `ArBorderHooks.kt` + `MessengerAntiRecall.kt`):** Edit history is no longer mutated on the live `TextMessage` inside `adapterHook`. Instead, `orchestratorHook()` swaps the display message solely during Litho's render pass and immediately restores the clean original `TextMessage` in `afterHookedMethod`, backed by an `EditText.setText` safety net so editing/replying/copying never exposes `[Original]` / `[Chưa chỉnh sửa]`.
- **Ignore Own Messages (`v3.0.6`, `Prefs.MESSENGER_ANTI_RECALL_SKIP_OWN`, ON by default):** Extracts numeric self user ID(s) from `FbUserSession` and skips storing or restoring recalled/edited history for messages sent by you across `isUnsentHook`, `adapterHook`, and `ArBackgroundPump`.

### 9. `v3.0.7` View-Once Recall Metadata, E2EE GIFs, Cold-Start DOC Size, & Lock-Free Prefs
- **Recalled View-Once Metadata (`voMeta`, `Resolver.resolveClass()`, `ArResolvers.kt`, `ArVault.kt`):**
  - Resolves Messenger's obfuscated `MessageMetadataKey` singleton for View-Once (`msgr_ar_vo_meta_key_v1`) from the method using `"click_seen_view_once_media"` and `"click_unseen_view_once_media"`, checking `isEnum` / `interfaces` via `Class.forName(...)` to find the self-typed non-enum singleton matching `unsentMetaKey`'s interface.
  - Because the View-Once metadata value object is a non-`Parcelable` 3-field `(Enum, Integer?, boolean)` object, `extractViewOnceMetadataEntries()` serializes `{ valCls, enumCls, enumName, intVal?, boolVal }` under `"voMeta"` and `restoreViewOnceMetadataToBuilder()` reconstructs it into the builder's metadata map so recalled View-Once photos/videos restore as View-Once bubbles.
  - Calls `PatchMonitor.reportFailure("Messenger Anti-Recall (View-Once metadata)", Prefs.MESSENGER_ANTI_RECALL)` if the key cannot be resolved.
  - Cold-start View-Once extraction (`msgr_ar_vo_meta_extractor_v1`, `extractColdStartViewOnceMeta()` in `ArColdStart.kt`): resolves the 8-arg metadata extractor class initialized with `(ThreadKey)` that references `viewOnceMetaKey` and attaches `"voMeta"` to cold-start `PHOTO`, E2EE `VIDEO`, and Open `VIDEO` records (reports failure via `PatchMonitor.reportFailure("Messenger Anti-Recall (View-Once extractor)", Prefs.MESSENGER_ANTI_RECALL)` if missing).
- **E2EE WebP GIF Detection (`ArColdStart.kt`):** `logAttachSignatureIfNeeded()` and `isGifPhotoAscii()` now recognize `image/webp` + `.tam-attachment/` **without** `tam-photo:` / `tam-thumbnail:` as E2EE GIFs, allowing `gif_template.json` and `attach_type_meta.json` (`gif=3`) to seed without misclassifying normal E2EE photos.
- **Cold-Start `DOC` Byte Size (`ArColdStart.kt`):** Captures `docFileSize` from `attRs` (`readColLong` in `65L..99_999_999L`, max) and passes it to `rewriteDocTemplateFields(...)` instead of `0L` so cold-start files show their real byte size before `e2ee-doc-dl` finishes.
- **Network Stability (`ArBackgroundPump.kt`):** Removed synthetic `reqFetch(0)` calls to eliminate Messenger network freezes/timeouts.
- **Lock-Free `HookPrefs` (`Prefs.kt`):** All `HookPrefs.enabled()`, `string()`, and `long()` reads are now 100% lock-free against `syncedCache` (`ConcurrentHashMap`, updated in-place without `clear()`). `XSharedPreferences.reload()` / `.all` and `PrefsProvider` IPC run strictly on the background `gsf-prefs-sync` executor, eliminating `XSharedPreferences.awaitLoadedLocked()` main-thread ANRs.
