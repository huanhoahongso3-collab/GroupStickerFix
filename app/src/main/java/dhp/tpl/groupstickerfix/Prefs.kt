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
    const val MESSENGER_NOTES_DOWNLOAD = "messenger_notes_download"
    const val INSTAGRAM_INSTANTS_DOWNLOAD = "instagram_instants_download"
    const val INSTAGRAM_INSTANTS_UPLOAD = "instagram_instants_upload"
    const val INSTAGRAM_INSTANTS_VAULT = "instagram_instants_vault"
    const val ZALO_STICKER = "zalo_sticker"
    const val ZALO_NATIVE_PICKER = "zalo_native_picker"

    const val PKG_MESSENGER = "com.facebook.orca"
    const val PKG_INSTAGRAM = "com.instagram.android"
    const val PKG_ZALO = "com.zing.zalo"

    val TARGET_APPS = mapOf(
        PKG_MESSENGER to "Messenger",
        PKG_INSTAGRAM to "Instagram",
        PKG_ZALO to "Zalo",
    )

    class Tweak(val key: String, val title: String, val summary: String, val targetPkg: String)

    val TWEAKS = listOf(
        Tweak(MESSENGER_STICKER, "Messenger: stickers in groups", "Send keyboard / pasted stickers as stickers in group chats", PKG_MESSENGER),
        Tweak(MESSENGER_GPHOTOS_MULTI, "Messenger: multi-select Google Photos", "Pick several photos in Google Photos and send them at once, without the edit screen", PKG_MESSENGER),
        Tweak(MESSENGER_NATIVE_PICKER, "Messenger: Android photo picker", "The image button opens Android's own photo picker (photos and videos, single or multiple) and sends the picks directly", PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_DOWNLOAD, "Messenger: download Instants", "Add a download button when viewing someone's Instant", PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_UPLOAD, "Messenger: upload Instant from gallery", "Add a gallery button in the Instant camera to pick and upload a photo", PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_VIDEO_UPLOAD, "Messenger: video Instant gallery upload (Unstable)", "Unlock Messenger video Instants GUI and gallery upload/cropping (experimental: known bugs with server persistence after ~10 min and video captions)", PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_FILTERS, "Messenger: Instant camera filters", "Unlock swipeable QuickSnap camera filters (like Instagram)", PKG_MESSENGER),
        Tweak(MESSENGER_INSTANTS_VAULT, "Messenger: Instants vault (keep forever)", "Automatically archive received/viewed Instants locally and add a Vault button next to Download", PKG_MESSENGER),
        Tweak(MESSENGER_VIEW_ONCE_DOWNLOAD, "Messenger: download View-Once media", "Add a download button when viewing View-Once photos and videos in chat", PKG_MESSENGER),
        Tweak(MESSENGER_NOTES_DOWNLOAD, "Messenger: download Note photos", "Add a download button when viewing someone else's Note with a photo", PKG_MESSENGER),
        Tweak(INSTAGRAM_INSTANTS_DOWNLOAD, "Instagram: download Instants", "Add a download button when viewing someone's Instant on Instagram", PKG_INSTAGRAM),
        Tweak(INSTAGRAM_INSTANTS_UPLOAD, "Instagram: upload Instant from gallery", "Add a gallery button in Instagram's Instant camera to pick and upload a photo", PKG_INSTAGRAM),
        Tweak(INSTAGRAM_INSTANTS_VAULT, "Instagram: Instants vault (keep forever)", "Automatically archive other people's Instagram Instants locally and add a Vault button", PKG_INSTAGRAM),
        Tweak(ZALO_STICKER, "Zalo: stickers", "Send keyboard, pasted and dragged stickers as stickers", PKG_ZALO),
        Tweak(ZALO_NATIVE_PICKER, "Zalo: Android photo picker", "The image button opens Android's own photo picker (photos and videos, single or multiple) instead of Zalo's gallery", PKG_ZALO),
    )
    fun defaultValue(key: String): Boolean = key != MESSENGER_INSTANTS_VIDEO_UPLOAD
}

/** Hook side: reads the module's prefs file from inside the target app, re-reading on every call. */
object HookPrefs {
    private val xprefs by lazy { XSharedPreferences(Prefs.MODULE_PKG, Prefs.FILE) }

    fun enabled(key: String): Boolean = try {
        xprefs.reload()
        xprefs.getBoolean(key, Prefs.defaultValue(key))
    } catch (_: Throwable) {
        Prefs.defaultValue(key)
    }
}
