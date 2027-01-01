package dhp.tpl.groupstickerfix

import android.content.Context
import java.util.Locale

/**
 * Bilingual localization (English & Vietnamese) for Settings, Instants Vault, and hooked dialogs.
 * Defaults to system language (`vi` -> Vietnamese, otherwise English) and respects the
 * `language_mode` preference (`system`, `en`, `vi`).
 */
object Strings {
    fun isVietnamese(ctx: Context? = null, overrideMode: String? = null): Boolean {
        val mode = overrideMode ?: try {
            HookPrefs.string("language_mode", "system")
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

    fun tweakTitle(key: String, vi: Boolean): String = if (!vi) {
        Prefs.TWEAKS.firstOrNull { it.key == key }?.title?.substringAfter(": ")
            ?.replaceFirstChar { it.uppercase() } ?: key
    } else {
        when (key) {
            Prefs.MESSENGER_STICKER -> "Nhãn dán trong nhóm"
            Prefs.MESSENGER_GPHOTOS_MULTI -> "Chọn nhiều ảnh Google Photos"
            Prefs.MESSENGER_NATIVE_PICKER -> "Bộ chọn ảnh Android"
            Prefs.MESSENGER_INSTANTS_DOWNLOAD -> "Tải xuống Instant"
            Prefs.MESSENGER_INSTANTS_UPLOAD -> "Đăng Instant từ thư viện"
            Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD -> "Đăng video Instant từ thư viện (Thử nghiệm)"
            Prefs.MESSENGER_INSTANTS_FILTERS -> "Bộ lọc camera Instant"
            Prefs.MESSENGER_INSTANTS_VAULT -> "Kho lưu trữ Instant (giữ vĩnh viễn)"
            Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD -> "Tải media xem một lần"
            Prefs.MESSENGER_NOTES_DOWNLOAD -> "Tải ảnh Ghi chú (Note)"
            Prefs.MESSENGER_UNLOCK_APP_ICONS -> "Mở khóa biểu tượng ứng dụng"
            Prefs.MESSENGER_ANTI_RECALL -> "Giữ tin nhắn đã thu hồi"
            Prefs.MESSENGER_ANTI_RECALL_BORDER -> "Viền đánh dấu tin nhắn đã thu hồi"
            Prefs.MESSENGER_ANTI_RECALL_BG_PUMP -> "Tải ngầm đoạn chat (Thử nghiệm)"
            Prefs.INSTAGRAM_INSTANTS_DOWNLOAD -> "Tải xuống Instant"
            Prefs.INSTAGRAM_INSTANTS_UPLOAD -> "Đăng Instant từ thư viện"
            Prefs.INSTAGRAM_INSTANTS_VAULT -> "Kho lưu trữ Instant (giữ vĩnh viễn)"
            Prefs.INSTAGRAM_UNLOCK_APP_ICONS -> "Mở khóa biểu tượng ứng dụng"
            Prefs.FACEBOOK_UNLOCK_APP_ICONS -> "Mở khóa biểu tượng ứng dụng"
            Prefs.ZALO_STICKER -> "Nhãn dán"
            Prefs.ZALO_NATIVE_PICKER -> "Bộ chọn ảnh Android"
            Prefs.ZALO_ORIGINAL_QUALITY -> "Gửi ảnh chất lượng gốc"
            Prefs.ZALO_PICKER_ORIGINAL -> "Luôn gửi ảnh gốc qua bộ chọn ảnh"
            Prefs.ZALO_CUSTOM_REACTION -> "Thả cảm xúc emoji tùy chỉnh"
            else -> key
        }
    }

    fun tweakSummary(key: String, vi: Boolean): String = if (!vi) {
        Prefs.TWEAKS.firstOrNull { it.key == key }?.summary ?: ""
    } else {
        when (key) {
            Prefs.MESSENGER_STICKER -> "Gửi nhãn dán từ bàn phím / dán vào đoạn chat nhóm như nhãn dán thật"
            Prefs.MESSENGER_GPHOTOS_MULTI -> "Chọn nhiều ảnh trong Google Photos và gửi cùng lúc, bỏ qua màn hình chỉnh sửa"
            Prefs.MESSENGER_NATIVE_PICKER -> "Nút chọn ảnh mở bộ chọn ảnh hệ thống Android (ảnh & video, một hoặc nhiều) và gửi trực tiếp"
            Prefs.MESSENGER_INSTANTS_DOWNLOAD -> "Thêm nút tải xuống khi đang xem Instant của người khác"
            Prefs.MESSENGER_INSTANTS_UPLOAD -> "Thêm nút thư viện trong camera Instant để chọn và đăng ảnh"
            Prefs.MESSENGER_INSTANTS_VIDEO_UPLOAD -> "Mở khóa giao diện video Instant và cắt/đăng từ thư viện (thử nghiệm: có thể lỗi lưu sau ~10 phút và thiếu chú thích)"
            Prefs.MESSENGER_INSTANTS_FILTERS -> "Mở khóa các bộ lọc vuốt trên camera QuickSnap (giống Instagram)"
            Prefs.MESSENGER_INSTANTS_VAULT -> "Tự động lưu cục bộ các Instant đã nhận/đã xem và thêm nút Kho lưu trữ bên cạnh Tải xuống"
            Prefs.MESSENGER_VIEW_ONCE_DOWNLOAD -> "Thêm nút tải xuống khi xem ảnh hoặc video chỉ xem một lần trong đoạn chat"
            Prefs.MESSENGER_NOTES_DOWNLOAD -> "Thêm nút lưu ảnh khi xem Ghi chú (Note) có ảnh của người khác"
            Prefs.MESSENGER_UNLOCK_APP_ICONS -> "Mở khóa các biểu tượng ứng dụng bị ẩn/khóa và ngăn tự động quay về mặc định"
            Prefs.MESSENGER_ANTI_RECALL -> "Tắt ẩn tin nhắn đã thu hồi trên Messenger để vẫn xem được văn bản, ảnh, video, ghi âm, tệp, nhãn dán, emoji và liên kết trong đoạn chat thường & E2EE"
            Prefs.MESSENGER_ANTI_RECALL_BORDER -> "Hiển thị viền bo tròn quanh tin nhắn, media, nhãn dán, emoji và nút like đã thu hồi"
            Prefs.MESSENGER_ANTI_RECALL_BG_PUMP -> "Tự tải ngầm đoạn chat đang đóng khi có thông báo để lưu media trước khi mở (tắt mặc định: có thể gây treo UtilityContext / mất mạng giả trên Messenger)"
            Prefs.INSTAGRAM_INSTANTS_DOWNLOAD -> "Thêm nút tải xuống khi đang xem Instant trên Instagram"
            Prefs.INSTAGRAM_INSTANTS_UPLOAD -> "Thêm nút thư viện trong camera Instant của Instagram để chọn và đăng ảnh/video"
            Prefs.INSTAGRAM_INSTANTS_VAULT -> "Tự động lưu cục bộ Instant của người khác trên Instagram và thêm nút Kho lưu trữ"
            Prefs.INSTAGRAM_UNLOCK_APP_ICONS -> "Mở khóa các biểu tượng ứng dụng bị ẩn/khóa trên Instagram"
            Prefs.FACEBOOK_UNLOCK_APP_ICONS -> "Mở khóa các biểu tượng ứng dụng bị ẩn/khóa trên Facebook"
            Prefs.ZALO_STICKER -> "Gửi nhãn dán từ bàn phím, dán và kéo thả như nhãn dán thật"
            Prefs.ZALO_NATIVE_PICKER -> "Nút chọn ảnh mở bộ chọn ảnh hệ thống Android (ảnh & video, một hoặc nhiều) thay cho thư viện Zalo"
            Prefs.ZALO_ORIGINAL_QUALITY -> "Mặc định gửi ảnh chất lượng Gốc/HD trên Zalo (port từ ElectroHeavenVN/ZaloXposed)"
            Prefs.ZALO_PICKER_ORIGINAL -> "Ép chất lượng Gốc và giữ nguyên file JPEG/PNG khi gửi qua bộ chọn ảnh Android"
            Prefs.ZALO_CUSTOM_REACTION -> "Thêm nút Emoji vào thanh cảm xúc Zalo để thả bất kỳ emoji nào (port từ zalo-patch)"
            else -> ""
        }
    }
}
