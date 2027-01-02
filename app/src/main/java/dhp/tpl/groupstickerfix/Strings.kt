package dhp.tpl.groupstickerfix

import android.content.Context
import java.util.Locale

/**
 * Centralized bilingual strings (English & Vietnamese) for the module Settings UI
 * and every hooked app overlay, dialog, toast, and notification.
 *
 * Pure Kotlin (zero Android `R.string` dependency) so it works identically on both
 * root **LSPosed** (`XSharedPreferences`) and non-root **LSPatch** (`PrefsProvider` IPC,
 * `ACTION_SYNC_PREFS` broadcasts, and `gsf_prefs_cache.json`).
 */
object Strings {
    const val APP_NAME = "Group Sticker Fix"

    fun isVietnamese(ctx: Context? = null, overrideMode: String? = null): Boolean {
        val mode = overrideMode ?: try {
            HookPrefs.string("language_mode", "system", ctx)
        } catch (_: Throwable) {
            "system"
        }
        return when (mode) {
            "vi" -> true
            "en" -> false
            else -> {
                val lang = ctx?.resources?.configuration?.locales?.get(0)?.language
                    ?: Locale.getDefault().language
                lang.equals("vi", ignoreCase = true)
            }
        }
    }

    fun pick(vi: Boolean, enStr: String, viStr: String): String = if (vi) viStr else enStr

    // -------------------------------------------------------------------------
    // Common actions & labels
    // -------------------------------------------------------------------------

    fun cancel(vi: Boolean) = pick(vi, "Cancel", "Hủy")
    fun cancel(ctx: Context) = cancel(isVietnamese(ctx))
    fun close(vi: Boolean) = pick(vi, "Close", "Đóng")
    fun send(vi: Boolean) = pick(vi, "Send", "Gửi")
    fun delete(vi: Boolean) = pick(vi, "Delete", "Xóa")
    fun clear(vi: Boolean) = pick(vi, "Clear", "Xóa")
    fun clearAll(vi: Boolean) = pick(vi, "Clear all", "Xóa hết")
    fun save(vi: Boolean) = pick(vi, "Save", "Lưu")
    fun turnOff(vi: Boolean) = pick(vi, "Turn off", "Tắt")
    fun select(vi: Boolean) = pick(vi, "Select", "Chọn")
    fun selectAll(vi: Boolean) = pick(vi, "Select all", "Chọn hết")
    fun deselectAll(vi: Boolean) = pick(vi, "Deselect all", "Bỏ chọn")
    fun export(vi: Boolean) = pick(vi, "Export", "Xuất")
    fun exportAll(vi: Boolean) = pick(vi, "Export all", "Xuất tất cả")
    fun all(vi: Boolean) = pick(vi, "All", "Tất cả")
    fun unknown(vi: Boolean) = pick(vi, "Unknown", "Không rõ")
    fun system(vi: Boolean) = pick(vi, "System", "Hệ thống")

    // -------------------------------------------------------------------------
    // SettingsActivity
    // -------------------------------------------------------------------------

    fun statusLsposedActive(vi: Boolean) = pick(
        vi,
        "Active in LSPosed · Live-synced",
        "Đã kích hoạt LSPosed · Tự đồng bộ",
    )
    fun checkUpdate(vi: Boolean) = pick(vi, "Check updates", "Cập nhật")
    fun retry(vi: Boolean) = pick(vi, "Retry", "Thử lại")
    fun updateTitle(vi: Boolean) = pick(vi, "App Updates", "Cập nhật ứng dụng")
    fun updateChecking(vi: Boolean) = pick(
        vi,
        "Checking GitHub releases…",
        "Đang kiểm tra bản phát hành GitHub…",
    )
    fun updateAvailable(vi: Boolean, tag: String) = pick(
        vi,
        "New release available: $tag",
        "Có bản phát hành mới: $tag",
    )
    fun updateUpToDate(vi: Boolean, current: String) = pick(
        vi,
        "You're on v$current (or newer than latest release).",
        "Bạn đang dùng v$current (mới nhất hoặc bản dev).",
    )
    fun updateInstalledVersion(vi: Boolean, ver: String, code: Long) = pick(
        vi,
        "Installed: v$ver ($code)",
        "Đã cài: v$ver ($code)",
    )
    fun updateLatestVersion(vi: Boolean, tag: String) = pick(
        vi,
        "Latest: $tag",
        "Mới nhất: $tag",
    )
    fun updatePreReleaseBadge(vi: Boolean) = pick(vi, "Pre-release", "Thử nghiệm")
    fun updateDownloadInstall(vi: Boolean) = pick(vi, "Install", "Cài đặt")
    fun updateDownloading(vi: Boolean, pct: Int, dlMb: String, totalMb: String) = pick(
        vi,
        "Downloading… $pct% ($dlMb / $totalMb MB)",
        "Đang tải… $pct% ($dlMb / $totalMb MB)",
    )
    fun updateDownloadFailed(vi: Boolean, err: String?) = pick(
        vi,
        "Update error: ${err ?: "unknown"}",
        "Lỗi cập nhật: ${err ?: "không rõ"}",
    )
    fun updateInstallPermissionNeeded(vi: Boolean) = pick(
        vi,
        "Allow \"Install unknown apps\" for Group Sticker Fix, then tap Install again.",
        "Hãy bật quyền \"Cài đặt ứng dụng không rõ nguồn gốc\" cho Group Sticker Fix rồi nhấn Cài đặt lại.",
    )
    fun updateOpenGithub(vi: Boolean) = pick(vi, "GitHub", "GitHub")
    fun updateNoReleases(vi: Boolean) = pick(
        vi,
        "No releases found on GitHub.",
        "Không tìm thấy bản phát hành nào trên GitHub.",
    )
    fun updateNoStableReleases(vi: Boolean) = pick(
        vi,
        "No stable releases found yet. Switch to Beta to view pre-releases.",
        "Chưa có bản ổn định nào. Chuyển sang Thử nghiệm để xem bản beta/rc.",
    )

    // Navigation bar tabs
    fun navTweaks(vi: Boolean) = pick(vi, "Tweaks", "Tinh chỉnh")
    fun navUpdates(vi: Boolean) = pick(vi, "Updates", "Cập nhật")
    fun navAbout(vi: Boolean) = pick(vi, "About", "Thông tin")

    // Updates tab
    fun updateChannelTitle(vi: Boolean) = pick(vi, "Update channel", "Kênh cập nhật")
    fun updateChannelSummary(vi: Boolean) = pick(
        vi,
        "Choose stable releases (default) or include beta/RC pre-releases",
        "Chọn bản ổn định (mặc định) hoặc nhận cả bản thử nghiệm (beta/rc)",
    )
    fun updateChannelRelease(vi: Boolean) = pick(vi, "Release", "Ổn định")
    fun updateChannelBeta(vi: Boolean) = pick(vi, "Beta", "Beta")
    fun updateAutoCheckTitle(vi: Boolean) = pick(
        vi,
        "Auto-check on startup",
        "Tự kiểm tra khi mở app",
    )
    fun updateAutoCheckSummary(vi: Boolean) = pick(
        vi,
        "Check GitHub silently when Settings or a hooked app starts (no rate limit)",
        "Tự kiểm tra bản mới khi mở Cài đặt hoặc ứng dụng đã hook (không giới hạn API)",
    )
    fun updateBannerAction(vi: Boolean) = pick(vi, "View", "Xem")
    fun updateChangelogTitle(vi: Boolean) = pick(vi, "Changelog", "Nhật ký thay đổi")
    fun updateRecentReleases(vi: Boolean) = pick(vi, "Recent releases", "Các bản phát hành gần đây")
    fun updateCheckNow(vi: Boolean) = pick(vi, "Check for updates", "Kiểm tra cập nhật")
    fun updatePrefsSection(vi: Boolean) = pick(vi, "Preferences", "Tùy chọn cập nhật")
    fun updateDownloadInstallFull(vi: Boolean) = pick(vi, "Download & Install", "Tải & Cài đặt")
    fun updateUpToDateHeadline(vi: Boolean) = pick(vi, "You're up to date", "Bạn đang ở bản mới nhất")
    fun updateUpToDateSub(vi: Boolean, ver: String, channel: String) = pick(
        vi,
        "Running v$ver on $channel channel",
        "Đang dùng v$ver trên kênh $channel",
    )
    fun updateCheckAgain(vi: Boolean) = pick(vi, "Check again", "Kiểm tra lại")
    fun updateCheckFailedTitle(vi: Boolean) = pick(
        vi,
        "Couldn't check for updates",
        "Không thể kiểm tra cập nhật",
    )
    fun updateAllReleases(vi: Boolean) = pick(vi, "All releases & changelogs", "Tất cả phiên bản & thay đổi")
    fun updateInstalledBadge(vi: Boolean) = pick(vi, "Installed", "Đang cài")
    fun updateLatestBadge(vi: Boolean) = pick(vi, "Latest", "Mới nhất")
    fun updateInstallVersion(vi: Boolean, tag: String) = pick(vi, "Install $tag", "Cài $tag")
    fun updateViewOlderGithub(vi: Boolean) = pick(
        vi,
        "View all older releases on GitHub",
        "Xem tất cả bản cũ hơn trên GitHub",
    )
    fun updateNoChangelog(vi: Boolean) = pick(
        vi,
        "No changelog notes for this release.",
        "Không có ghi chú thay đổi cho bản này.",
    )
    fun updateDowngradeBlocked(vi: Boolean, apkVer: String, curVer: String) = pick(
        vi,
        "Downgrade blocked: v$apkVer is older than installed v$curVer",
        "Đã chặn hạ cấp: v$apkVer cũ hơn bản đang cài v$curVer",
    )

    // Force stop hooked apps
    fun forceStopButton(vi: Boolean) = pick(vi, "Force stop", "Buộc dừng")
    fun forceStopDialogTitle(vi: Boolean) = pick(vi, "Force stop hooked apps", "Buộc dừng ứng dụng đã hook")
    fun forceStopDialogDesc(vi: Boolean) = pick(
        vi,
        "Sends a stop signal to running hooked apps to apply changes immediately (works on root LSPosed and non-root LSPatch Local mode).",
        "Gửi tín hiệu dừng tới ứng dụng đang chạy đã hook để áp dụng thay đổi ngay (hỗ trợ LSPosed root và LSPatch chế độ Local không root).",
    )
    fun forceStopAll(vi: Boolean) = pick(vi, "Force stop all", "Dừng tất cả")
    fun forceStopSentOne(vi: Boolean, appName: String) = pick(
        vi,
        "Sent force stop signal to $appName",
        "Đã gửi lệnh buộc dừng tới $appName",
    )
    fun forceStopSentAll(vi: Boolean, count: Int) = pick(
        vi,
        "Sent force stop signal to $count apps",
        "Đã gửi lệnh buộc dừng tới $count ứng dụng",
    )

    // Anti-recall template seed status panel
    fun seedPanelTitle(vi: Boolean) = pick(vi, "Template seed status", "Trạng thái mẫu dữ liệu")
    fun seedPanelNotSynced(vi: Boolean) = pick(
        vi,
        "Open Messenger once to sync seed status.",
        "Mở Messenger một lần để đồng bộ trạng thái mẫu.",
    )
    fun seedGroupE2ee(vi: Boolean) = pick(vi, "E2EE chats", "Đoạn chat E2EE")
    fun seedGroupOpen(vi: Boolean) = pick(vi, "Open / Group chats", "Nhóm / Chat thường")
    fun seedItemLabel(key: String, vi: Boolean): String = when (key) {
        "pump" -> pick(vi, "Bg Pump", "Nền")
        "photo" -> pick(vi, "Photo", "Ảnh")
        "video" -> pick(vi, "Video", "Video")
        "doc" -> pick(vi, "File", "Tệp")
        "sticker" -> pick(vi, "Sticker", "Nhãn dán")
        "gif" -> "GIF"
        else -> key
    }
    fun seedPanelHint(vi: Boolean) = pick(
        vi,
        "How to seed: open 1 E2EE chat and 1 Open/Group chat for Bg Pump; view or send a photo, video, file, GIF, or custom/cutout/Gboard sticker in each chat type. Built-in Messenger store stickers, text, and voice notes need no template.",
        "Cách tạo mẫu: mở 1 đoạn chat E2EE và 1 đoạn chat thường/nhóm cho mẫu Nền; xem hoặc gửi ảnh, video, tệp, GIF hoặc nhãn dán cắt/tùy chỉnh/Gboard trong từng loại chat. Nhãn dán mặc định của Messenger, văn bản và ghi âm không cần mẫu.",
    )

    // Hooked-app update notification
    fun updateNotifChannelName(vi: Boolean) = pick(vi, "App Updates", "Cập nhật ứng dụng")
    fun updateNotifTitle(vi: Boolean, tag: String) = pick(
        vi,
        "Group Sticker Fix $tag available",
        "Có bản mới Group Sticker Fix $tag",
    )
    fun updateNotifBody(vi: Boolean, current: String, latest: String) = pick(
        vi,
        "Installed v$current → tap to review & update to $latest",
        "Đang dùng v$current → nhấn để xem & cập nhật lên $latest",
    )

    // About tab
    fun aboutTagline(vi: Boolean) = pick(
        vi,
        "Pure Kotlin + DexKit Xposed module for Facebook, Messenger, Instagram & Zalo.",
        "Module Xposed thuần Kotlin + DexKit cho Facebook, Messenger, Instagram & Zalo.",
    )
    fun aboutAppearance(vi: Boolean) = pick(vi, "Appearance", "Giao diện")
    fun aboutLinksSection(vi: Boolean) = pick(vi, "Project & Documentation", "Dự án & Tài liệu")
    fun aboutGithubRepo(vi: Boolean) = pick(vi, "GitHub Repository", "Kho mã nguồn GitHub")
    fun aboutGithubRepoSub(vi: Boolean) = pick(
        vi,
        "github.com/${AppUpdater.REPO}",
        "github.com/${AppUpdater.REPO}",
    )
    fun aboutReadme(vi: Boolean) = pick(vi, "README & Features", "README & Tính năng")
    fun aboutReadmeSub(vi: Boolean) = pick(
        vi,
        "Full overview, supported apps & DexKit architecture",
        "Tổng quan tính năng, ứng dụng hỗ trợ & kiến trúc DexKit",
    )
    fun aboutTutorial(vi: Boolean) = pick(vi, "Usage Tutorial", "Hướng dẫn sử dụng")
    fun aboutTutorialSub(vi: Boolean) = pick(
        vi,
        "Step-by-step setup guide for every tweak",
        "Hướng dẫn từng bước cho mọi tinh chỉnh",
    )
    fun aboutReleases(vi: Boolean) = pick(vi, "Releases", "Bản phát hành")
    fun aboutReleasesSub(vi: Boolean) = pick(
        vi,
        "Browse release & beta builds on GitHub",
        "Xem tất cả bản ổn định & thử nghiệm trên GitHub",
    )
    fun aboutCreditsSection(vi: Boolean) = pick(vi, "Architecture & Credits", "Kiến trúc & Ghi công")
    fun aboutCreditsBody(vi: Boolean) = pick(
        vi,
        "100% pure Kotlin + DexKit (zero hardcoded obfuscated names, zero AndroidX dependencies). Works on both root LSPosed and non-root LSPatch.\n\nCredits: ElectroHeavenVN/ZaloXposed (AGPL-3.0) for Zalo original quality, zalo-patch for custom emoji reactions, and Nguyen for sponsoring the project.",
        "100% thuần Kotlin + DexKit (không hardcode tên bị làm rối, không phụ thuộc AndroidX). Hoạt động trên cả LSPosed (root) và LSPatch (không root).\n\nGhi công: ElectroHeavenVN/ZaloXposed (AGPL-3.0) cho chất lượng ảnh gốc Zalo, zalo-patch cho thả cảm xúc tùy chỉnh, và cảm ơn Nguyen đã tài trợ dự án.",
    )

    fun statusLsposedInactive(vi: Boolean) = pick(
        vi,
        "Non-root / LSPosed inactive · Prefs synced via IPC",
        "Non-root / Chưa bật LSPosed · Đồng bộ qua IPC",
    )

    fun themeLabel(vi: Boolean) = pick(vi, "Theme", "Giao diện")
    fun themeLight(vi: Boolean) = pick(vi, "Light", "Sáng")
    fun themeDark(vi: Boolean) = pick(vi, "Dark", "Tối")
    fun languageLabel(vi: Boolean) = pick(vi, "Language", "Ngôn ngữ")
    const val LANG_ENGLISH = "English"
    const val LANG_VIETNAMESE = "Tiếng Việt"

    // -------------------------------------------------------------------------
    // Patch tweaks (single source of truth for EN & VI)
    // -------------------------------------------------------------------------

    fun tweakTitle(key: String, vi: Boolean): String = when (key) {
        Prefs.FACEBOOK_UNLOCK_APP_ICONS -> pick(vi, "Unlock app icons", "Mở khóa biểu tượng ứng dụng")
        Prefs.MESSENGER_STICKER -> pick(vi, "Stickers in groups", "Nhãn dán trong nhóm")
        Prefs.MESSENGER_GPHOTOS_MULTI -> pick(vi, "Multi-select Google Photos", "Chọn nhiều ảnh Google Photos")
        Prefs.MESSENGER_NATIVE_PICKER -> pick(vi, "Android photo picker", "Bộ chọn ảnh Android")
        Prefs.MESSENGER_INSTANTS_DOWNLOAD -> pick(vi, "Download Instants", "Tải xuống Instant")
        Prefs.MESSENGER_INSTANTS_UPLOAD -> pick(vi, "Upload Instant from gallery", "Đăng Instant từ thư viện")
        Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD -> pick(
            vi,
            "Video Instant gallery upload (Unstable)",
            "Đăng video Instant từ thư viện (Thử nghiệm)",
        )
        Prefs.MESSENGER_INSTANTS_FILTERS -> pick(vi, "Instant camera filters", "Bộ lọc camera Instant")
        Prefs.MESSENGER_INSTANTS_VAULT -> pick(
            vi,
            "Instants vault (keep forever)",
            "Kho lưu trữ Instant (giữ vĩnh viễn)",
        )
        Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD -> pick(vi, "Download View-Once media", "Tải media xem một lần")
        Prefs.MESSENGER_VIEW_ONCE_INFINITE -> pick(
            vi,
            "View View-Once media infinitely",
            "Xem media xem một lần vô hạn",
        )
        Prefs.MESSENGER_NOTES_DOWNLOAD -> pick(vi, "Download Note photos", "Tải ảnh Ghi chú (Note)")
        Prefs.MESSENGER_UNLOCK_APP_ICONS -> pick(vi, "Unlock app icons", "Mở khóa biểu tượng ứng dụng")
        Prefs.MESSENGER_ANTI_RECALL -> pick(vi, "Keep recalled messages", "Giữ tin nhắn đã thu hồi")
        Prefs.MESSENGER_ANTI_RECALL_BORDER -> pick(
            vi,
            "Highlight recalled messages with border",
            "Viền đánh dấu tin nhắn đã thu hồi",
        )
        Prefs.MESSENGER_ANTI_RECALL_BG_PUMP -> pick(vi, "Background chat pump", "Tải ngầm đoạn chat")
        Prefs.MESSENGER_ANTI_RECALL_NOTIFY -> pick(
            vi,
            "Notify when a message is recalled",
            "Thông báo khi có tin nhắn bị thu hồi",
        )
        Prefs.MESSENGER_ANTI_RECALL_EDITS -> pick(
            vi,
            "Keep edited message history",
            "Lưu lịch sử tin nhắn đã chỉnh sửa",
        )
        Prefs.MESSENGER_ANTI_RECALL_SKIP_OWN -> pick(
            vi,
            "Ignore my own recalled & edited messages",
            "Bỏ qua tin nhắn thu hồi & chỉnh sửa của chính mình",
        )
        Prefs.INSTAGRAM_INSTANTS_DOWNLOAD -> pick(vi, "Download Instants", "Tải xuống Instant")
        Prefs.INSTAGRAM_INSTANTS_UPLOAD -> pick(vi, "Upload Instant from gallery", "Đăng Instant từ thư viện")
        Prefs.INSTAGRAM_INSTANTS_VAULT -> pick(
            vi,
            "Instants vault (keep forever)",
            "Kho lưu trữ Instant (giữ vĩnh viễn)",
        )
        Prefs.INSTAGRAM_UNLOCK_APP_ICONS -> pick(vi, "Unlock app icons", "Mở khóa biểu tượng ứng dụng")
        Prefs.ZALO_STICKER -> pick(vi, "Stickers", "Nhãn dán")
        Prefs.ZALO_NATIVE_PICKER -> pick(vi, "Android photo picker", "Bộ chọn ảnh Android")
        Prefs.ZALO_ORIGINAL_QUALITY -> pick(vi, "Send photos in original quality", "Gửi ảnh chất lượng gốc")
        Prefs.ZALO_PICKER_ORIGINAL -> pick(
            vi,
            "Always send original photo via photo picker",
            "Luôn gửi ảnh gốc qua bộ chọn ảnh",
        )
        Prefs.ZALO_CUSTOM_REACTION -> pick(vi, "Custom emoji reactions", "Thả cảm xúc emoji tùy chỉnh")
        else -> key
    }

    fun tweakSummary(key: String, vi: Boolean): String = when (key) {
        Prefs.FACEBOOK_UNLOCK_APP_ICONS -> pick(
            vi,
            "Unlock hidden/subscription-gated custom app icons in Facebook",
            "Mở khóa các biểu tượng ứng dụng bị ẩn/khóa trên Facebook",
        )
        Prefs.MESSENGER_STICKER -> pick(
            vi,
            "Send keyboard / pasted stickers as stickers in group chats",
            "Gửi nhãn dán từ bàn phím / dán vào đoạn chat nhóm như nhãn dán thật",
        )
        Prefs.MESSENGER_GPHOTOS_MULTI -> pick(
            vi,
            "Pick several photos in Google Photos and send them at once, without the edit screen",
            "Chọn nhiều ảnh trong Google Photos và gửi cùng lúc, bỏ qua màn hình chỉnh sửa",
        )
        Prefs.MESSENGER_NATIVE_PICKER -> pick(
            vi,
            "The image button opens Android's own photo picker (photos and videos, single or multiple) and sends the picks directly",
            "Nút chọn ảnh mở bộ chọn ảnh hệ thống Android (ảnh & video, một hoặc nhiều) và gửi trực tiếp",
        )
        Prefs.MESSENGER_INSTANTS_DOWNLOAD -> pick(
            vi,
            "Add a download button when viewing someone's Instant",
            "Thêm nút tải xuống khi đang xem Instant của người khác",
        )
        Prefs.MESSENGER_INSTANTS_UPLOAD -> pick(
            vi,
            "Add a gallery button in the Instant camera to pick and upload a photo",
            "Thêm nút thư viện trong camera Instant để chọn và đăng ảnh",
        )
        Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD -> pick(
            vi,
            "Unlock Messenger video Instants GUI and gallery upload/cropping (experimental: known bugs with server persistence after ~10 min and video captions)",
            "Mở khóa giao diện video Instant và cắt/đăng từ thư viện (thử nghiệm: có thể lỗi lưu sau ~10 phút và thiếu chú thích)",
        )
        Prefs.MESSENGER_INSTANTS_FILTERS -> pick(
            vi,
            "Unlock swipeable QuickSnap camera filters (like Instagram)",
            "Mở khóa các bộ lọc vuốt trên camera QuickSnap (giống Instagram)",
        )
        Prefs.MESSENGER_INSTANTS_VAULT -> pick(
            vi,
            "Automatically archive received/viewed Instants locally and add a Vault button next to Download",
            "Tự động lưu cục bộ các Instant đã nhận/đã xem và thêm nút Kho lưu trữ bên cạnh Tải xuống",
        )
        Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD -> pick(
            vi,
            "Add a download button when viewing View-Once photos and videos in chat",
            "Thêm nút tải xuống khi xem ảnh hoặc video chỉ xem một lần trong đoạn chat",
        )
        Prefs.MESSENGER_VIEW_ONCE_INFINITE -> pick(
            vi,
            "Prevent Messenger from marking View-Once photos and videos as seen/expired so you can reopen them anytime",
            "Ngăn Messenger đánh dấu ảnh/video xem một lần là đã xem/hết hạn để bạn có thể mở lại bất cứ lúc nào",
        )
        Prefs.MESSENGER_NOTES_DOWNLOAD -> pick(
            vi,
            "Add a download button when viewing someone else's Note with a photo",
            "Thêm nút lưu ảnh khi xem Ghi chú (Note) có ảnh của người khác",
        )
        Prefs.MESSENGER_UNLOCK_APP_ICONS -> pick(
            vi,
            "Unlock hidden/subscription-gated custom app icons and prevent auto-revert",
            "Mở khóa các biểu tượng ứng dụng bị ẩn/khóa và ngăn tự động quay về mặc định",
        )
        Prefs.MESSENGER_ANTI_RECALL -> pick(
            vi,
            "(OFF by default) Disable recalled/unsent message hiding so unsent texts, photos, videos, voice notes, files, stickers, emojis, and links stay visible in Open & E2EE chats. Open 1 chat once after enabling to generate cold-start templates (works with your own or others' messages; auto-updates with Messenger).",
            "(Mặc định tắt) Tắt ẩn tin nhắn đã thu hồi để vẫn xem được văn bản, ảnh, video, ghi âm, tệp, nhãn dán, emoji và liên kết trong đoạn chat thường & E2EE. Mở 1 đoạn chat 1 lần sau khi bật để tạo mẫu dữ liệu (dùng được cả tin nhắn của bạn hoặc người khác; tự cập nhật khi Messenger cập nhật).",
        )
        Prefs.MESSENGER_ANTI_RECALL_BORDER -> pick(
            vi,
            "(OFF by default) Draw a rounded border around recalled messages, media, stickers, emojis, and likes",
            "(Mặc định tắt) Hiển thị viền bo tròn quanh tin nhắn, media, nhãn dán, emoji và nút like đã thu hồi",
        )
        Prefs.MESSENGER_ANTI_RECALL_BG_PUMP -> pick(
            vi,
            "Passively observe closed chats on notification after boot delay (uses real executor & skips forced remote reqFetch storms to avoid UtilityContext stalls)",
            "Lắng nghe thụ động đoạn chat đang đóng khi có thông báo sau khi khởi động (tránh gọi reqFetch liên tục để không treo UtilityContext)",
        )
        Prefs.MESSENGER_ANTI_RECALL_NOTIFY -> pick(
            vi,
            "(OFF by default) Show a notification and toast alert whenever someone unsends a message (requires Keep recalled messages)",
            "(Mặc định tắt) Hiển thị thông báo và toast mỗi khi có người thu hồi tin nhắn (cần bật Giữ tin nhắn đã thu hồi)",
        )
        Prefs.MESSENGER_ANTI_RECALL_EDITS -> pick(
            vi,
            "Show both the current text and original unedited version(s) when a text message is edited (requires Keep recalled messages)",
            "Hiển thị cả nội dung hiện tại và (các) bản gốc chưa chỉnh sửa khi tin nhắn văn bản bị sửa (cần bật Giữ tin nhắn đã thu hồi)",
        )
        Prefs.MESSENGER_ANTI_RECALL_SKIP_OWN -> pick(
            vi,
            "Do not store or display recalled/edited history for messages sent by you (requires Keep recalled messages)",
            "Không lưu hoặc hiển thị tin nhắn thu hồi / lịch sử chỉnh sửa cho tin nhắn do chính bạn gửi (cần bật Giữ tin nhắn đã thu hồi)",
        )
        Prefs.INSTAGRAM_INSTANTS_DOWNLOAD -> pick(
            vi,
            "Add a download button when viewing someone's Instant on Instagram",
            "Thêm nút tải xuống khi đang xem Instant trên Instagram",
        )
        Prefs.INSTAGRAM_INSTANTS_UPLOAD -> pick(
            vi,
            "Add a gallery button in Instagram's Instant camera to pick and upload a photo",
            "Thêm nút thư viện trong camera Instant của Instagram để chọn và đăng ảnh/video",
        )
        Prefs.INSTAGRAM_INSTANTS_VAULT -> pick(
            vi,
            "Automatically archive other people's Instagram Instants locally and add a Vault button",
            "Tự động lưu cục bộ Instant của người khác trên Instagram và thêm nút Kho lưu trữ",
        )
        Prefs.INSTAGRAM_UNLOCK_APP_ICONS -> pick(
            vi,
            "Unlock hidden/subscription-gated custom app icons in Instagram",
            "Mở khóa các biểu tượng ứng dụng bị ẩn/khóa trên Instagram",
        )
        Prefs.ZALO_STICKER -> pick(
            vi,
            "Send keyboard, pasted and dragged stickers as stickers",
            "Gửi nhãn dán từ bàn phím, dán và kéo thả như nhãn dán thật",
        )
        Prefs.ZALO_NATIVE_PICKER -> pick(
            vi,
            "The image button opens Android's own photo picker (photos and videos, single or multiple) instead of Zalo's gallery",
            "Nút chọn ảnh mở bộ chọn ảnh hệ thống Android (ảnh & video, một hoặc nhiều) thay cho thư viện Zalo",
        )
        Prefs.ZALO_ORIGINAL_QUALITY -> pick(
            vi,
            "Default to Original/HD quality when sending photos from Zalo (ported from ElectroHeavenVN/ZaloXposed)",
            "Mặc định gửi ảnh chất lượng Gốc/HD trên Zalo (port từ ElectroHeavenVN/ZaloXposed)",
        )
        Prefs.ZALO_PICKER_ORIGINAL -> pick(
            vi,
            "Force Original quality and skip re-encoding upright JPEG/PNGs when sending from the Android photo picker",
            "Ép chất lượng Gốc và giữ nguyên file JPEG/PNG khi gửi qua bộ chọn ảnh Android",
        )
        Prefs.ZALO_CUSTOM_REACTION -> pick(
            vi,
            "Add an Emoji button to Zalo's reaction bar to react with any Unicode emoji (ported from zalo-patch)",
            "Thêm nút Emoji vào thanh cảm xúc Zalo để thả bất kỳ emoji nào (port từ zalo-patch)",
        )
        else -> ""
    }

    // -------------------------------------------------------------------------
    // PatchMonitor
    // -------------------------------------------------------------------------

    fun patchFailedSingle(vi: Boolean, patchName: String) = pick(
        vi,
        "GroupStickerFix: Patch \"$patchName\" failed to apply",
        "GroupStickerFix: Bản vá \"$patchName\" áp dụng thất bại",
    )

    fun patchFailedMultiple(vi: Boolean, names: String) = pick(
        vi,
        "GroupStickerFix: Patch failed to apply: $names",
        "GroupStickerFix: Bản vá áp dụng thất bại: $names",
    )

    // -------------------------------------------------------------------------
    // AppIconsUnlock (Instagram)
    // -------------------------------------------------------------------------

    fun appIconButton(vi: Boolean) = pick(vi, "App Icon", "Biểu tượng")
    fun igAppIconTitle(vi: Boolean) = pick(vi, "Instagram app icon", "Biểu tượng Instagram")
    fun appIconSet(vi: Boolean, label: String) = pick(
        vi,
        "App icon set to $label",
        "Đã đổi biểu tượng thành $label",
    )

    // -------------------------------------------------------------------------
    // LivePhotoHelper
    // -------------------------------------------------------------------------

    fun livePhotoTitle(vi: Boolean) = pick(vi, "Live Photo Detected", "Phát hiện Live Photo")
    fun livePhotoMessage(vi: Boolean) = pick(
        vi,
        "This photo contains a Live Photo video. How would you like to send it?",
        "Ảnh này có chứa video Live Photo. Bạn muốn gửi dưới dạng nào?",
    )
    fun sendAsVideo(vi: Boolean) = pick(vi, "Send as Video", "Gửi dạng Video")
    fun sendAsPhoto(vi: Boolean) = pick(vi, "Send as Photo", "Gửi dạng Ảnh")

    // -------------------------------------------------------------------------
    // VideoCropDialog
    // -------------------------------------------------------------------------

    fun cropVideoTitle(vi: Boolean) = pick(vi, "Crop & Rotate Video (1:1)", "Cắt & xoay video (1:1)")
    fun cropVideoSubtitle(vi: Boolean, w: Int, h: Int, outSize: Int, rotDeg: Int): String {
        val rotTag = if (rotDeg == 0) "" else "  •  ${rotDeg}°"
        val hint = pick(vi, "Drag to crop", "Kéo để cắt")
        return "$w×$h → $outSize×$outSize$rotTag  •  $hint"
    }
    fun cropAndUse(vi: Boolean) = pick(vi, "Crop & Use", "Cắt & dùng")
    fun croppingProgress(vi: Boolean, pct: Int) = pick(vi, "Cropping video… $pct%", "Đang cắt video… $pct%")
    fun cropFailedFallback(vi: Boolean) = pick(
        vi,
        "Crop failed, using original video",
        "Cắt thất bại, dùng video gốc",
    )

    // -------------------------------------------------------------------------
    // Messenger / Instagram Instants & generic media toasts
    // -------------------------------------------------------------------------

    fun msgrInstantPhotoReady(vi: Boolean) = pick(
        vi,
        "Gallery photo ready — tap Capture to send",
        "Ảnh thư viện sẵn sàng — chạm nút Chụp để gửi",
    )
    fun msgrInstantVideoReady(vi: Boolean) = pick(
        vi,
        "Video ready — hold Capture to send",
        "Video sẵn sàng — giữ nút Chụp để gửi",
    )
    fun igInstantPhotoReady(vi: Boolean) = pick(
        vi,
        "Photo ready! Tap shutter to send",
        "Ảnh sẵn sàng! Chạm nút chụp để gửi",
    )
    fun igInstantVideoReady(vi: Boolean) = pick(
        vi,
        "Video ready! Hold shutter to send",
        "Video sẵn sàng! Giữ nút chụp để gửi",
    )
    fun noMediaFoundYet(vi: Boolean) = pick(vi, "No media found yet", "Chưa tìm thấy media")
    fun noInstantMediaYet(vi: Boolean) = pick(vi, "No Instant media captured yet", "Chưa bắt được media Instant")
    fun downloading(vi: Boolean) = pick(vi, "Downloading...", "Đang tải xuống...")
    fun downloadingInstant(vi: Boolean) = pick(vi, "Downloading Instant...", "Đang tải Instant...")
    fun vaultError(vi: Boolean, msg: String?) = pick(vi, "Vault error: $msg", "Lỗi kho lưu trữ: $msg")
    fun noActivityContext(vi: Boolean) = pick(vi, "No Activity context", "Không có Activity context")
    fun failedOpenGallery(vi: Boolean, msg: String?) = pick(
        vi,
        "Failed to open gallery: $msg",
        "Không thể mở thư viện: $msg",
    )
    fun failedLoadMedia(vi: Boolean, msg: String?) = pick(
        vi,
        "Failed to load media: $msg",
        "Không thể tải media: $msg",
    )
    fun savedFile(vi: Boolean, name: String) = pick(vi, "Saved $name", "Đã lưu $name")
    fun saveFailed(vi: Boolean, msg: String?) = pick(vi, "Save failed: $msg", "Lưu thất bại: $msg")
    fun downloadFailed(vi: Boolean, msg: String?) = pick(vi, "Download failed: $msg", "Tải thất bại: $msg")

    // -------------------------------------------------------------------------
    // MessengerNotes
    // -------------------------------------------------------------------------

    fun noteSavePhoto(vi: Boolean, count: Int): String = if (count > 1) {
        pick(vi, "Save Photos ($count)", "Lưu ảnh ($count)")
    } else {
        pick(vi, "Save Photo", "Lưu ảnh")
    }
    fun saving(vi: Boolean) = pick(vi, "Saving...", "Đang lưu...")
    fun savedCheck(vi: Boolean) = pick(vi, "Saved ✓", "Đã lưu ✓")
    fun noteSavedCount(vi: Boolean, count: Int) = pick(
        vi,
        "Saved $count photo(s) to Pictures/MessengerNotes",
        "Đã lưu $count ảnh vào Pictures/MessengerNotes",
    )

    // -------------------------------------------------------------------------
    // InstantsVault & InstantsVaultDialog
    // -------------------------------------------------------------------------

    fun vaultTitle(vi: Boolean) = pick(vi, "Instants Vault", "Kho lưu trữ Instant")
    fun vaultSubtitle(vi: Boolean, count: Int, totalMb: Double, filteredFrom: Int?): String {
        val suffix = if (filteredFrom != null) {
            pick(vi, " · filtered from $filteredFrom", " · lọc từ $filteredFrom")
        } else ""
        val fmt = pick(vi, "%d saved · %.1f MB%s", "%d đã lưu · %.1f MB%s")
        return String.format(Locale.US, fmt, count, totalMb, suffix)
    }
    fun vaultEmpty(vi: Boolean) = pick(
        vi,
        "No archived Instants yet.\nViewed or received Instants will be saved here automatically.",
        "Chưa có Instant nào được lưu.\nInstant đã xem hoặc nhận sẽ tự động lưu tại đây.",
    )
    fun vaultFilterEmpty(vi: Boolean) = pick(
        vi,
        "No Instants match the selected person filter.",
        "Không có Instant nào khớp bộ lọc người gửi.",
    )
    fun vaultSelectedCount(vi: Boolean, count: Int) = pick(vi, "$count selected", "Đã chọn $count")
    fun vaultSelectedHint(vi: Boolean, visible: Int) = pick(
        vi,
        "Tap items to select · $visible visible",
        "Chạm để chọn · $visible đang hiện",
    )
    fun vaultFilterLabel(vi: Boolean) = pick(vi, "Filter", "Lọc")
    fun vaultFilterAll(vi: Boolean) = pick(vi, "Filter: All ▾", "Lọc: Tất cả ▾")
    fun vaultFilterUnknown(vi: Boolean) = pick(vi, "Filter: Unknown ▾", "Lọc: Không rõ ▾")
    fun vaultFilterByPerson(vi: Boolean) = pick(vi, "Filter by person", "Lọc theo người gửi")
    fun vaultSavedCount(vi: Boolean, count: Int) = pick(vi, "$count saved", "$count đã lưu")
    fun vaultClearTitle(vi: Boolean) = pick(vi, "Clear Instants Vault?", "Xóa toàn bộ Kho Instant?")
    fun vaultClearMessage(vi: Boolean, count: Int) = pick(
        vi,
        "Delete all $count archived Instants from the vault?",
        "Xóa tất cả $count Instant đã lưu khỏi kho?",
    )
    fun vaultCleared(vi: Boolean) = pick(vi, "Vault cleared", "Đã xóa kho")
    fun vaultClearChoiceTitle(vi: Boolean) = pick(vi, "Clear Instants", "Xóa Instant")
    fun vaultClearPersonOption(vi: Boolean, label: String, count: Int) = pick(
        vi,
        "Clear $label ($count)",
        "Xóa của $label ($count)",
    )
    fun vaultClearAllOption(vi: Boolean, count: Int) = pick(
        vi,
        "Clear all ($count)",
        "Xóa tất cả ($count)",
    )
    fun vaultClearPersonTitle(vi: Boolean, label: String) = pick(vi, "Clear $label?", "Xóa của $label?")
    fun vaultClearPersonMessage(vi: Boolean, label: String, count: Int) = pick(
        vi,
        "Delete all $count archived Instant(s) from $label?",
        "Xóa tất cả $count Instant của $label khỏi kho?",
    )
    fun vaultDeletedCount(vi: Boolean, count: Int) = pick(
        vi,
        "Deleted $count item(s)",
        "Đã xóa $count mục",
    )
    fun vaultNothingToExport(vi: Boolean) = pick(vi, "Nothing to export", "Không có mục nào để xuất")
    fun vaultFromSuffix(vi: Boolean, sender: String): String =
        if (sender.isEmpty()) pick(vi, " from Unknown", " của Không rõ")
        else pick(vi, " from $sender", " của $sender")
    fun vaultExportTitle(vi: Boolean) = pick(vi, "Export to Gallery?", "Xuất ra Thư viện?")
    fun vaultExportMessage(vi: Boolean, count: Int, filterDesc: String) = pick(
        vi,
        "Export $count item(s)$filterDesc to your device Gallery?",
        "Xuất $count mục$filterDesc ra Thư viện máy?",
    )
    fun vaultExportAllTitle(vi: Boolean) = pick(vi, "Export all to Gallery?", "Xuất tất cả ra Thư viện?")
    fun vaultExportAllMessage(vi: Boolean, count: Int) = pick(
        vi,
        "Export all $count item(s) in the vault to your device Gallery?",
        "Xuất tất cả $count mục trong kho ra Thư viện máy?",
    )
    fun vaultExportSelectedTitle(vi: Boolean) = pick(
        vi,
        "Export selected to Gallery?",
        "Xuất mục đã chọn ra Thư viện?",
    )
    fun vaultExportSelectedMessage(vi: Boolean, count: Int) = pick(
        vi,
        "Export $count selected item(s) to your device Gallery?",
        "Xuất $count mục đã chọn ra Thư viện máy?",
    )
    fun vaultExporting(vi: Boolean, count: Int) = pick(
        vi,
        "Exporting $count item(s)...",
        "Đang xuất $count mục...",
    )
    fun vaultExportedResult(vi: Boolean, saved: Int, failed: Int): String = if (failed == 0) {
        pick(vi, "Exported $saved item(s) to Gallery", "Đã xuất $saved mục ra Thư viện")
    } else {
        pick(
            vi,
            "Exported $saved item(s) to Gallery ($failed failed)",
            "Đã xuất $saved mục ra Thư viện ($failed lỗi)",
        )
    }
    fun vaultNothingToSelect(vi: Boolean) = pick(vi, "Nothing to select", "Không có mục nào để chọn")
    fun vaultBackupZip(vi: Boolean) = pick(vi, "Backup ZIP", "Sao lưu ZIP")
    fun vaultNothingToBackup(vi: Boolean) = pick(vi, "Nothing to backup", "Không có mục nào để sao lưu")
    fun vaultBackupTitle(vi: Boolean) = pick(vi, "Backup as .zip?", "Sao lưu thành .zip?")
    fun vaultBackupMessage(vi: Boolean, count: Int) = pick(
        vi,
        "Save $count item(s) + avatars to Downloads/GroupStickerFix/ as a .zip file (use Restore ZIP to recover after clearing app data or reinstalling).",
        "Lưu $count mục + ảnh đại diện vào Downloads/GroupStickerFix/ dưới dạng tệp .zip (dùng Khôi phục ZIP để khôi phục sau khi xóa dữ liệu hoặc cài lại app).",
    )
    fun vaultCreatingBackup(vi: Boolean) = pick(
        vi,
        "Creating backup .zip...",
        "Đang tạo tệp sao lưu .zip...",
    )
    fun vaultBackedUp(vi: Boolean, saved: Int, zipName: String) = pick(
        vi,
        "Backed up $saved item(s) to Downloads/GroupStickerFix/$zipName",
        "Đã sao lưu $saved mục vào Downloads/GroupStickerFix/$zipName",
    )
    fun vaultBackupFailed(vi: Boolean, msg: String) = pick(vi, "Backup failed: $msg", "Sao lưu thất bại: $msg")
    fun vaultRestoreZip(vi: Boolean) = pick(vi, "Restore ZIP", "Khôi phục ZIP")
    fun vaultCannotOpenPicker(vi: Boolean) = pick(
        vi,
        "Cannot open file picker here",
        "Không thể mở trình chọn tệp tại đây",
    )
    fun vaultFailedOpenPicker(vi: Boolean, msg: String?) = pick(
        vi,
        "Failed to open picker: $msg",
        "Không thể mở tệp: $msg",
    )
    fun vaultRestoredResult(vi: Boolean, count: Int): String = if (count > 0) {
        pick(vi, "Restored $count item(s) from backup", "Đã khôi phục $count mục từ bản sao lưu")
    } else {
        pick(
            vi,
            "Backup restored (all items already present)",
            "Đã khôi phục bản sao lưu (tất cả mục đã có sẵn)",
        )
    }
    fun vaultRestoreFailed(vi: Boolean, msg: String) = pick(
        vi,
        "Restore failed: $msg",
        "Khôi phục thất bại: $msg",
    )
    fun vaultDeleteSelectedTitle(vi: Boolean) = pick(
        vi,
        "Delete selected Instants?",
        "Xóa các Instant đã chọn?",
    )
    fun vaultDeleteSelectedMessage(vi: Boolean, count: Int) = pick(
        vi,
        "Delete $count selected item(s) from the vault?",
        "Xóa $count mục đã chọn khỏi kho?",
    )
    fun vaultFileMissing(vi: Boolean) = pick(vi, "File missing", "Không tìm thấy tệp")
    fun vaultSavingToGallery(vi: Boolean) = pick(vi, "Saving to Gallery...", "Đang lưu vào Thư viện...")
    fun vaultDeleteOneTitle(vi: Boolean) = pick(vi, "Delete this Instant?", "Xóa Instant này?")
    fun vaultDeleteOneMessage(vi: Boolean) = pick(
        vi,
        "Remove this Instant from the vault?",
        "Xóa Instant này khỏi kho lưu trữ?",
    )
    fun vaultDeletedOne(vi: Boolean) = pick(vi, "Deleted from Vault", "Đã xóa khỏi Kho")

    // -------------------------------------------------------------------------
    // ZaloCustomReaction
    // -------------------------------------------------------------------------

    fun zaloEmojiButton(vi: Boolean) = pick(vi, "+ Emoji", "+ Emoji")
    fun zaloEmojiCatalogUnavailable(vi: Boolean) = pick(
        vi,
        "Emoji catalog unavailable",
        "Không tải được danh sách emoji",
    )
    fun zaloCustomReactionTitle(vi: Boolean) = pick(vi, "Custom Reaction", "Thả cảm xúc Emoji")
    fun zaloCustomEmojiHint(vi: Boolean) = pick(
        vi,
        "Custom emoji or text",
        "Emoji hoặc chữ tùy chỉnh",
    )
    fun zaloPickerClosed(vi: Boolean) = pick(vi, "Reaction picker closed", "Trình chọn cảm xúc đã đóng")

    // -------------------------------------------------------------------------
    // MessengerAntiRecall
    // -------------------------------------------------------------------------

    fun recalledPrefix(vi: Boolean) = pick(vi, "[Recalled] ", "[Đã thu hồi] ")
    fun editHistoryHeader(vi: Boolean) = pick(vi, "[Original]", "[Chưa chỉnh sửa]")

    fun configBackupTitle(vi: Boolean) = pick(vi, "Configuration", "Cấu hình")
    fun configBackupSubtitle(vi: Boolean) = pick(
        vi,
        "Export or restore your tweak toggles, theme, language, and update preferences as JSON.",
        "Xuất hoặc khôi phục các tùy chọn tinh chỉnh, giao diện, ngôn ngữ và cập nhật dưới dạng JSON.",
    )
    fun configExportBtn(vi: Boolean) = pick(vi, "Backup config", "Sao lưu cấu hình")
    fun configImportBtn(vi: Boolean) = pick(vi, "Restore config", "Khôi phục cấu hình")
    fun configExportSuccess(vi: Boolean) = pick(vi, "Configuration backed up", "Đã sao lưu cấu hình")
    fun configImportSuccess(vi: Boolean) = pick(vi, "Configuration restored", "Đã khôi phục cấu hình")
    fun configBackupError(vi: Boolean, err: String?) =
        pick(vi, "Backup failed: ${err ?: "unknown"}", "Sao lưu thất bại: ${err ?: "không rõ"}")
    fun configRestoreError(vi: Boolean, err: String?) =
        pick(vi, "Restore failed: ${err ?: "invalid file"}", "Khôi phục thất bại: ${err ?: "tệp không hợp lệ"}")
    fun antiRecallTitle(vi: Boolean) = pick(vi, "Anti-Recall", "Chống thu hồi")
    fun antiRecallEnableDialogTitle(vi: Boolean) = pick(
        vi,
        "First-time setup required",
        "Cần thiết lập lần đầu",
    )
    fun antiRecallEnableDialogMessage(vi: Boolean) = pick(
        vi,
        "After force-stopping and opening Messenger, open 1 E2EE chat and 1 Open/Group chat once to seed Bg Pump, and view/send a photo, video, file, GIF, or custom/cutout/Gboard sticker in each chat type you want saved. Both your own and other people's messages seed the templates.\n\nTemplates auto-update whenever Messenger updates and periodically renew (every 30 min for background pump, 6 hours for media). Built-in Messenger store stickers, text, and voice notes need no template.",
        "Sau khi buộc dừng và mở lại Messenger, hãy mở 1 đoạn chat E2EE và 1 đoạn chat thường/nhóm 1 lần để tạo mẫu Nền, và xem/gửi thử ảnh, video, tệp, GIF hoặc nhãn dán cắt/tùy chỉnh/Gboard trong từng loại chat bạn muốn lưu. Cả tin nhắn của bạn lẫn người khác đều tạo được mẫu.\n\nMẫu dữ liệu sẽ tự động cập nhật khi Messenger cập nhật và tự làm mới định kỳ (mỗi 30 phút cho tải ngầm, 6 giờ cho media). Nhãn dán mặc định của Messenger, văn bản và ghi âm không cần mẫu.",
    )
    fun gotIt(vi: Boolean) = pick(vi, "Got it", "Đã hiểu")
    fun antiRecallColdStartToast(vi: Boolean) = pick(
        vi,
        "Anti-Recall: data template missing — open 1 chat once to generate it",
        "Chống thu hồi: chưa có mẫu dữ liệu — mở 1 đoạn chat 1 lần để tạo",
    )
    fun antiRecallColdStartBody(vi: Boolean) = pick(
        vi,
        "Data template missing. Open 1 chat (and view media/files) once to generate it; it auto-updates when Messenger updates.",
        "Chưa có mẫu dữ liệu. Hãy mở 1 đoạn chat (và xem thử media/tệp) 1 lần để tạo; mẫu sẽ tự cập nhật khi Messenger cập nhật.",
    )
    fun recallAlertChannelName(vi: Boolean) = pick(
        vi,
        "Recalled Message Alerts",
        "Thông báo tin nhắn bị thu hồi",
    )
    fun recallAlertTitle(vi: Boolean, chatName: String?): String = if (!chatName.isNullOrEmpty()) {
        pick(vi, "Message recalled in $chatName", "Tin nhắn bị thu hồi trong $chatName")
    } else {
        pick(vi, "Message recalled", "Tin nhắn bị thu hồi")
    }
    fun recallAlertBody(vi: Boolean) = pick(
        vi,
        "New recalled message — open chat & save media fast before it expires!",
        "Có tin nhắn mới bị thu hồi — mở chat & lưu ảnh/video ngay trước khi hết hạn!",
    )

    // Anti-Recall fallback summaries
    fun summaryPhoto(vi: Boolean, count: Int) = pick(vi, "[Photo x$count]", "[Ảnh x$count]")
    fun summaryGif(vi: Boolean) = pick(vi, "[GIF]", "[GIF]")
    fun summaryVideo(vi: Boolean) = pick(vi, "[Video]", "[Video]")
    fun summaryVoice(vi: Boolean, durSec: Long? = null): String = if (durSec != null) {
        pick(vi, "[Voice message ${durSec}s]", "[Tin nhắn thoại ${durSec}s]")
    } else {
        pick(vi, "[Voice message]", "[Tin nhắn thoại]")
    }
    fun summaryFile(vi: Boolean, firstName: String, count: Int): String = if (firstName.isNotEmpty()) {
        pick(vi, "[File: $firstName]", "[Tệp: $firstName]")
    } else {
        pick(vi, "[File x$count]", "[Tệp x$count]")
    }
    fun summarySticker(vi: Boolean) = pick(vi, "[Sticker]", "[Nhãn dán]")

    // -------------------------------------------------------------------------
    // Auto-delete retention (Instants Vault & Recalled Media)
    // -------------------------------------------------------------------------

    fun autoDeleteOff(vi: Boolean) = pick(vi, "Off", "Tắt")
    fun autoDeleteOffForever(vi: Boolean) = pick(vi, "Off (keep forever)", "Tắt (giữ vĩnh viễn)")
    fun autoDeleteDays(vi: Boolean, days: Int): String = if (vi) {
        "$days ngày"
    } else {
        if (days == 1) "1 day" else "$days days"
    }
    fun autoDeleteDaysShort(vi: Boolean, days: Int): String = if (vi) "$days ngày" else "${days}d"
    fun autoDeleteCustom(vi: Boolean) = pick(vi, "Custom…", "Tùy chỉnh…")
    fun autoDeleteCustomActive(vi: Boolean, days: Int) = pick(
        vi,
        "Custom (${autoDeleteDays(false, days)})",
        "Tùy chỉnh ($days ngày)",
    )
    fun autoDeleteCustomLabel(vi: Boolean) = pick(
        vi,
        "Custom days (1–${Prefs.AUTO_DELETE_MAX_DAYS})",
        "Số ngày tùy chỉnh (1–${Prefs.AUTO_DELETE_MAX_DAYS})",
    )
    fun autoDeleteCustomHint(vi: Boolean) = pick(vi, "e.g. 45", "VD: 45")
    fun autoDeleteInvalidDays(vi: Boolean) = pick(
        vi,
        "Enter a number between 1 and ${Prefs.AUTO_DELETE_MAX_DAYS}",
        "Nhập số từ 1 đến ${Prefs.AUTO_DELETE_MAX_DAYS}",
    )

    fun vaultAutoDeleteChipOff(vi: Boolean) = pick(vi, "Auto-delete: Off", "Tự xóa: Tắt")
    fun vaultAutoDeleteChipOn(vi: Boolean, days: Int) = pick(
        vi,
        "Auto-delete: ${days}d",
        "Tự xóa: $days ngày",
    )
    fun vaultAutoDeleteTitle(vi: Boolean) = pick(vi, "Auto-delete Instants", "Tự động xóa Instant")
    fun vaultAutoDeleteDesc(vi: Boolean) = pick(
        vi,
        "Automatically delete archived Instants older than the selected number of days.",
        "Tự động xóa các Instant đã lưu cũ hơn số ngày đã chọn.",
    )
    fun vaultAutoDeletedToast(vi: Boolean, count: Int) = pick(
        vi,
        "Auto-deleted $count expired Instant(s)",
        "Đã tự động xóa $count Instant quá hạn",
    )
    fun vaultAutoDeleteSetToast(vi: Boolean, days: Int) = pick(
        vi,
        "Auto-delete Instants after ${autoDeleteDays(false, days)}",
        "Tự động xóa Instant sau $days ngày",
    )
    fun vaultAutoDeleteOffToast(vi: Boolean) = pick(vi, "Auto-delete disabled", "Đã tắt tự động xóa")

    fun antiRecallAutoDeleteTitle(vi: Boolean) = pick(
        vi,
        "Auto-delete recalled media",
        "Tự động xóa media đã thu hồi",
    )
    fun antiRecallAutoDeleteSummaryOff(vi: Boolean) = pick(
        vi,
        "Off · Keep saved recalled photos, videos, voice notes & files until storage cap",
        "Tắt · Giữ ảnh, video, ghi âm & tệp đã thu hồi cho đến giới hạn bộ nhớ",
    )
    fun antiRecallAutoDeleteSummaryOn(vi: Boolean, days: Int) = pick(
        vi,
        "Delete saved recalled media older than ${autoDeleteDays(false, days)} · Tap to change",
        "Xóa media đã thu hồi cũ hơn $days ngày · Chạm để đổi",
    )
    fun antiRecallAutoDeleteDialogDesc(vi: Boolean) = pick(
        vi,
        "Automatically delete archived recalled photos, videos, voice notes, files, and custom sticker assets older than the chosen number of days. Recalled text messages are kept.",
        "Tự động xóa ảnh, video, ghi âm, tệp và nhãn dán tùy chỉnh đã thu hồi cũ hơn số ngày đã chọn. Tin nhắn văn bản đã thu hồi vẫn được giữ.",
    )

    fun instantsAutoDeleteTitle(vi: Boolean) = pick(
        vi,
        "Auto-delete archived Instants",
        "Tự động xóa Instant đã lưu",
    )
    fun instantsAutoDeleteSummaryOff(vi: Boolean) = pick(
        vi,
        "Off · Keep archived Instants forever (also configurable inside Vault UI)",
        "Tắt · Giữ Instant đã lưu vĩnh viễn (cũng có thể chỉnh trong Kho lưu trữ)",
    )
    fun instantsAutoDeleteSummaryOn(vi: Boolean, days: Int) = pick(
        vi,
        "Delete archived Instants older than ${autoDeleteDays(false, days)} · Tap to change",
        "Xóa Instant đã lưu cũ hơn $days ngày · Chạm để đổi",
    )
}
