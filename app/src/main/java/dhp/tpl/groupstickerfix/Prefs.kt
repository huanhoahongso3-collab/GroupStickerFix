package dhp.tpl.groupstickerfix

import de.robv.android.xposed.XSharedPreferences

/** Tweak list shared by the settings screen (module process) and the hooks (target process). */
object Prefs {
    const val FILE = "tweaks"
    const val MODULE_PKG = "dhp.tpl.groupstickerfix"

    const val MESSENGER_STICKER = "messenger_sticker"
    const val MESSENGER_GPHOTOS_MULTI = "messenger_gphotos_multi"
    const val MESSENGER_NATIVE_PICKER = "messenger_native_picker"
    const val MESSENGER_INSTANTS_DOWNLOAD = "messenger_instants_download"
    const val MESSENGER_INSTANTS_UPLOAD = "messenger_instants_upload"
    const val MESSENGER_INSTANTS_VIDEO_UPLOAD = "messenger_instants_video_upload"
    const val MESSENGER_INSTANTS_FILTERS = "messenger_instants_filters"
    const val MESSENGER_INSTANTS_VAULT = "messenger_instants_vault"
    const val MESSENGER_VIEW_ONCE_DOWNLOAD = "messenger_view_once_download"
    const val MESSENGER_NOTES_CUSTOM_GIF = "messenger_notes_custom_gif"
    const val INSTAGRAM_INSTANTS_DOWNLOAD = "instagram_instants_download"
    const val INSTAGRAM_INSTANTS_UPLOAD = "instagram_instants_upload"
    const val INSTAGRAM_INSTANTS_VAULT = "instagram_instants_vault"
    const val INSTAGRAM_NOTES_CUSTOM_GIF = "instagram_notes_custom_gif"
    const val ZALO_STICKER = "zalo_sticker"
    const val ZALO_NATIVE_PICKER = "zalo_native_picker"

    class Tweak(val key: String, val title: String, val summary: String)

    val TWEAKS = listOf(
        Tweak(MESSENGER_STICKER, "Messenger: stickers in groups", "Send keyboard / pasted stickers as stickers in group chats"),
        Tweak(MESSENGER_GPHOTOS_MULTI, "Messenger: multi-select Google Photos", "Pick several photos in Google Photos and send them at once, without the edit screen"),
        Tweak(MESSENGER_NATIVE_PICKER, "Messenger: Android photo picker", "The image button opens Android's own photo picker (photos and videos, single or multiple) and sends the picks directly"),
        Tweak(MESSENGER_INSTANTS_DOWNLOAD, "Messenger: download Instants", "Add a download button when viewing someone's Instant"),
        Tweak(MESSENGER_INSTANTS_UPLOAD, "Messenger: upload Instant from gallery", "Add a gallery button in the Instant camera to pick and upload a photo"),
        Tweak(MESSENGER_INSTANTS_VIDEO_UPLOAD, "Messenger: video Instant gallery upload (Unstable)", "Unlock Messenger video Instants GUI and gallery upload/cropping (experimental: known bugs with server persistence after ~10 min and video captions)"),
        Tweak(MESSENGER_INSTANTS_FILTERS, "Messenger: Instant camera filters", "Unlock swipeable QuickSnap camera filters (like Instagram)"),
        Tweak(MESSENGER_INSTANTS_VAULT, "Messenger: Instants vault (keep forever)", "Automatically archive received/viewed Instants locally and add a Vault button next to Download"),
        Tweak(MESSENGER_VIEW_ONCE_DOWNLOAD, "Messenger: download View-Once media", "Add a download button when viewing View-Once photos and videos in chat"),
        Tweak(MESSENGER_NOTES_CUSTOM_GIF, "Messenger: custom Note GIF / video", "Add an overlay button in Notes to upload a custom GIF or convert a video to GIF"),
        Tweak(INSTAGRAM_INSTANTS_DOWNLOAD, "Instagram: download Instants", "Add a download button when viewing someone's Instant on Instagram"),
        Tweak(INSTAGRAM_INSTANTS_UPLOAD, "Instagram: upload Instant from gallery", "Add a gallery button in Instagram's Instant camera to pick and upload a photo"),
        Tweak(INSTAGRAM_INSTANTS_VAULT, "Instagram: Instants vault (keep forever)", "Automatically archive other people's Instagram Instants locally and add a Vault button"),
        Tweak(INSTAGRAM_NOTES_CUSTOM_GIF, "Instagram: custom Note GIF / video", "Add an overlay button in Notes to upload a custom GIF or convert a video to GIF"),
        Tweak(ZALO_STICKER, "Zalo: stickers", "Send keyboard, pasted and dragged stickers as stickers"),
        Tweak(ZALO_NATIVE_PICKER, "Zalo: Android photo picker", "The image button opens Android's own photo picker (photos and videos, single or multiple) instead of Zalo's gallery"),
    )
}

/** Hook side: reads the module's prefs file from inside the target app, re-reading on every call. */
object HookPrefs {
    private val xprefs by lazy { XSharedPreferences(Prefs.MODULE_PKG, Prefs.FILE) }

    fun enabled(key: String): Boolean = try {
        xprefs.reload()
        xprefs.getBoolean(key, true)
    } catch (_: Throwable) {
        true
    }
}
