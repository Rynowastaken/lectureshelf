package com.ryno.classrecorder.ui

import android.content.Context
import android.content.SharedPreferences
import com.ryno.classrecorder.ui.theme.AppAccent
import java.io.File

enum class DshThemeMode { SYSTEM, LIGHT, DARK }

object AppearancePreferences {
    private const val PREFS_NAME = "dsh_appearance"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_ACCENT_ID = "accent_id"
    const val PHOTO_ACCENT_ID = "photo"
    private const val KEY_PHOTO_ARGB = "photo_accent_argb"
    private const val KEY_LAST_PRESET_ID = "last_preset_id"

    /**
     * Absolute path of the user's chosen background image, or null for the
     * built-in Mist gradient.
     *
     * The file is COPIED into app storage when picked (see CustomBackground),
     * so this is a stable path we own rather than a content:// URI that can be
     * revoked when the picker's permission grant expires.
     */
    private const val KEY_BACKGROUND_PATH = "background_path"

    /**
     * Wallpaper blur strength, 0f..1f, where 0 is sharp and 1 is heavily frosted.
     *
     * Stored as a normalised strength rather than a pixel radius so the same
     * setting looks identical on a 720p phone and a 1440p one - the radius is
     * derived from the stored image's size at load time.
     */
    private const val KEY_BACKGROUND_BLUR = "background_blur"

    /** Default strength: the middle of the range, which reads as frosted. */
    const val DEFAULT_BACKGROUND_BLUR = 0.45f

    private fun safeGetString(prefs: SharedPreferences, key: String): String? =
        try {
            prefs.getString(key, null)
        } catch (_: ClassCastException) {
            null
        }

    private fun safeGetFloat(prefs: SharedPreferences, key: String, defaultValue: Float): Float =
        try {
            prefs.getFloat(key, defaultValue)
        } catch (_: ClassCastException) {
            defaultValue
        }

    internal fun isInsideBackgroundDir(context: Context, file: File): Boolean =
        try {
            val allowedRoot = File(context.filesDir, "background").canonicalFile
            val candidate = file.canonicalFile
            val rootPath = allowedRoot.path
            val prefix = if (rootPath.endsWith(File.separator)) rootPath else rootPath + File.separator
            candidate.path.startsWith(prefix)
        } catch (_: Throwable) {
            false
        }

    fun loadBackgroundBlur(context: Context): Float {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = safeGetFloat(prefs, KEY_BACKGROUND_BLUR, DEFAULT_BACKGROUND_BLUR)
        return if (raw.isFinite()) raw.coerceIn(0f, 1f) else DEFAULT_BACKGROUND_BLUR
    }

    fun saveBackgroundBlur(context: Context, strength: Float) {
        val safe = if (strength.isFinite()) strength.coerceIn(0f, 1f) else DEFAULT_BACKGROUND_BLUR
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_BACKGROUND_BLUR, safe)
            .apply()
    }

    private val presetIds: Set<String> = AppAccent.presets.map { it.id }.toSet()
    private val validAccentIds: Set<String> = presetIds + AppAccent.WALLPAPER_ID + PHOTO_ACCENT_ID

    fun parseThemeMode(raw: String?): DshThemeMode {
        val cleaned = raw?.trim()?.uppercase().orEmpty()
        return DshThemeMode.entries.firstOrNull { it.name == cleaned } ?: DshThemeMode.SYSTEM
    }

    fun parseAccentId(raw: String?): String {
        val cleaned = raw?.trim()?.lowercase().orEmpty()
        return if (cleaned in validAccentIds) cleaned else AppAccent.Mist.id
    }

    fun load(context: Context): Pair<DshThemeMode, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val mode = parseThemeMode(safeGetString(prefs, KEY_THEME_MODE))
        val accentId = parseAccentId(safeGetString(prefs, KEY_ACCENT_ID))
        if (accentId == PHOTO_ACCENT_ID && loadBackgroundPath(context) == null) {
            return mode to loadLastPresetId(context)
        }
        return mode to accentId
    }

    fun loadLastPresetId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = safeGetString(prefs, KEY_LAST_PRESET_ID)?.trim()?.lowercase().orEmpty()
        return if (raw in presetIds) raw else AppAccent.Mist.id
    }

    fun saveThemeMode(context: Context, mode: DshThemeMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.name)
            .apply()
    }

    fun saveAccentId(context: Context, accentId: String) {
        val valid = parseAccentId(accentId)
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_ACCENT_ID, valid)
        if (valid in presetIds) {
            editor.putString(KEY_LAST_PRESET_ID, valid)
        }
        editor.apply()
    }

    /** The chosen background image path, or null when the Mist gradient is in use. */
    fun loadBackgroundPath(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val path = safeGetString(prefs, KEY_BACKGROUND_PATH)?.takeIf { it.isNotBlank() } ?: return null
        val file = File(path)
        // Verify canonical confinement inside filesDir/background and readability
        // so a tampered preference or deleted file never leaves a broken backdrop.
        if (!isInsideBackgroundDir(context, file) || !file.isFile || !file.canRead()) {
            saveBackgroundPath(context, null)
            return null
        }
        return runCatching { file.canonicalPath }.getOrNull()
    }

    fun loadPhotoAccentArgb(context: Context): Int? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_PHOTO_ARGB)) return null
        return runCatching { prefs.getInt(KEY_PHOTO_ARGB, 0) }.getOrNull()
    }

    /** Commit both metadata fields only after the owned image has been replaced successfully. */
    internal fun savePhoto(context: Context, path: String, accentArgb: Int, match: Boolean = false) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_BACKGROUND_PATH, path).putInt(KEY_PHOTO_ARGB, accentArgb)
            .apply { if (match) putString(KEY_ACCENT_ID, PHOTO_ACCENT_ID) }.apply()
    }

    fun saveBackgroundPath(context: Context, path: String?) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .apply {
                if (path == null) {
                    remove(KEY_BACKGROUND_PATH)
                    remove(KEY_PHOTO_ARGB)
                    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    if (safeGetString(prefs, KEY_ACCENT_ID) == PHOTO_ACCENT_ID) {
                        putString(KEY_ACCENT_ID, loadLastPresetId(context))
                    }
                } else putString(KEY_BACKGROUND_PATH, path)
            }
            .apply()
    }
}
