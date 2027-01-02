package dhp.tpl.groupstickerfix

import android.annotation.SuppressLint
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * Read-only exported ContentProvider allowing non-root (LSPatch) target apps to read
 * module preferences when XSharedPreferences is unavailable.
 */
class PrefsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    @SuppressLint("WorldReadableFiles")
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        val prefs = try {
            @Suppress("DEPRECATION")
            ctx.getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE)
        } catch (_: SecurityException) {
            ctx.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        }
        if (method == Prefs.METHOD_REPORT_SEEDS) {
            if (!arg.isNullOrEmpty()) {
                prefs.edit().putString(Prefs.KEY_AR_SEED_STATUS, arg).commit()
            }
            return Bundle.EMPTY
        }
        if (method == Prefs.METHOD_SET_AUTO_DELETE) {
            if (arg != null && arg in Prefs.AUTO_DELETE_KEYS) {
                val days = (extras?.getInt("days", 0) ?: 0).coerceIn(0, Prefs.AUTO_DELETE_MAX_DAYS)
                prefs.edit().putInt(arg, days).commit()
            }
            return Bundle.EMPTY
        }
        if (method != Prefs.METHOD_GET_ALL) return null
        val out = Bundle()
        for ((k, v) in prefs.all) {
            when (v) {
                is Boolean -> out.putBoolean(k, v)
                is String -> out.putString(k, v)
                is Long -> out.putLong(k, v)
                is Int -> out.putInt(k, v)
                is Float -> out.putFloat(k, v)
                else -> Unit
            }
        }
        runCatching {
            val ver = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
            if (!ver.isNullOrEmpty()) out.putString(Prefs.KEY_MODULE_VERSION, ver)
        }
        return out
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
