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
    const val MESSENGER_UNLOCK_APP_ICONS = "messenger_unlock_app_icons"
    const val MESSENGER_ANTI_RECALL = "messenger_anti_recall"
    const val INSTAGRAM_INSTANTS_DOWNLOAD = "instagram_instants_download"
    const val INSTAGRAM_INSTANTS_UPLOAD = "instagram_instants_upload"
    const val INSTAGRAM_INSTANTS_VAULT = "instagram_instants_vault"
    const val INSTAGRAM_UNLOCK_APP_ICONS = "instagram_unlock_app_icons"
    const val FACEBOOK_UNLOCK_APP_ICONS = "facebook_unlock_app_icons"
    const val ZALO_STICKER = "zalo_sticker"
    const val ZALO_NATIVE_PICKER = "zalo_native_picker"
    const val ZALO_ORIGINAL_QUALITY = "zalo_original_quality"
    const val ZALO_PICKER_ORIGINAL = "zalo_picker_original"
    const val ZALO_CUSTOM_REACTION = "zalo_custom_reaction"

    const val PKG_FACEBOOK = "com.facebook.katana"
    const val PKG_MESSENGER = "com.facebook.orca"
    const val PKG_INSTAGRAM = "com.instagram.android"
    const val PKG_ZALO = "com.zing.zalo"

    val TARGET_APPS = mapOf(
        PKG_FACEBOOK to "Facebook",
        PKG_MESSENGER to "Messenger",
        PKG_INSTAGRAM to "Instagram",
        PKG_ZALO to "Zalo",
    )

    class Tweak(val key: String, val title: String, val summary: String, val targetPkg: String)

    val TWEAKS = listOf(
        Tweak(FACEBOOK_UNLOCK_APP_ICONS, "Facebook: unlock app icons", "Unlock hidden/subscription-gated custom app icons in Facebook", PKG_FACEBOOK),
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
        Tweak(MESSENGER_UNLOCK_APP_ICONS, "Messenger: unlock app icons", "Unlock hidden/subscription-gated custom app icons and prevent auto-revert", PKG_MESSENGER),
        Tweak(MESSENGER_ANTI_RECALL, "Messenger: keep recalled messages", "Disable recalled/unsent message hiding so unsent texts, photos, videos, voice notes, files, stickers, and links stay visible", PKG_MESSENGER),
        Tweak(INSTAGRAM_INSTANTS_DOWNLOAD, "Instagram: download Instants", "Add a download button when viewing someone's Instant on Instagram", PKG_INSTAGRAM),
        Tweak(INSTAGRAM_INSTANTS_UPLOAD, "Instagram: upload Instant from gallery", "Add a gallery button in Instagram's Instant camera to pick and upload a photo", PKG_INSTAGRAM),
        Tweak(INSTAGRAM_INSTANTS_VAULT, "Instagram: Instants vault (keep forever)", "Automatically archive other people's Instagram Instants locally and add a Vault button", PKG_INSTAGRAM),
        Tweak(INSTAGRAM_UNLOCK_APP_ICONS, "Instagram: unlock app icons", "Unlock hidden/subscription-gated custom app icons in Instagram", PKG_INSTAGRAM),
        Tweak(ZALO_STICKER, "Zalo: stickers", "Send keyboard, pasted and dragged stickers as stickers", PKG_ZALO),
        Tweak(ZALO_NATIVE_PICKER, "Zalo: Android photo picker", "The image button opens Android's own photo picker (photos and videos, single or multiple) instead of Zalo's gallery", PKG_ZALO),
        Tweak(ZALO_ORIGINAL_QUALITY, "Zalo: send photos in original quality", "Default to Original/HD quality when sending photos from Zalo (ported from ElectroHeavenVN/ZaloXposed)", PKG_ZALO),
        Tweak(ZALO_PICKER_ORIGINAL, "Zalo: always send original photo via photo picker", "Force Original quality and skip re-encoding upright JPEG/PNGs when sending from the Android photo picker", PKG_ZALO),
        Tweak(ZALO_CUSTOM_REACTION, "Zalo: custom emoji reactions", "Add an Emoji button to Zalo's reaction bar to react with any Unicode emoji (ported from zalo-patch)", PKG_ZALO),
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

    fun string(key: String, def: String): String = try {
        xprefs.reload()
        xprefs.getString(key, def) ?: def
    } catch (_: Throwable) {
        def
    }

    fun long(key: String, def: Long = 0L): Long = try {
        xprefs.reload()
        xprefs.getLong(key, def)
    } catch (_: Throwable) {
        def
    }
}
