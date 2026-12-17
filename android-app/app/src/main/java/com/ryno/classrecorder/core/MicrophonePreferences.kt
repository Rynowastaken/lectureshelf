package com.ryno.classrecorder.core

import android.content.Context
import com.ryno.classrecorder.core.audio.AudioInputSelection
import com.ryno.classrecorder.core.audio.MicrophonePreferencesSerializer

/**
 * SharedPreferences-backed persistence for the user's microphone selection.
 * Lives in `core` so both [com.ryno.classrecorder.ui.MainViewModel] and
 * [com.ryno.classrecorder.service.RecordingService] read/write the same in-process store
 * without race conditions or Rust/JNI changes.
 */
object MicrophonePreferences {
    private const val PREFS_NAME = "microphone_preferences"

    fun load(context: Context): AudioInputSelection {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return MicrophonePreferencesSerializer.parseFromMap(prefs.all)
    }

    fun save(context: Context, selection: AudioInputSelection) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val map = MicrophonePreferencesSerializer.toMap(selection)
        val editor = prefs.edit()
        editor.putInt(
            MicrophonePreferencesSerializer.KEY_SCHEMA_VERSION,
            (map[MicrophonePreferencesSerializer.KEY_SCHEMA_VERSION] as? Int)
                ?: MicrophonePreferencesSerializer.CURRENT_SCHEMA_VERSION
        )
        editor.putString(
            MicrophonePreferencesSerializer.KEY_MODE,
            map[MicrophonePreferencesSerializer.KEY_MODE] as? String
                ?: MicrophonePreferencesSerializer.MODE_AUTO
        )
        if (selection is AudioInputSelection.Specific) {
            editor.putInt(
                MicrophonePreferencesSerializer.KEY_DEVICE_TYPE,
                map[MicrophonePreferencesSerializer.KEY_DEVICE_TYPE] as Int
            )
            editor.putString(
                MicrophonePreferencesSerializer.KEY_ADDRESS,
                map[MicrophonePreferencesSerializer.KEY_ADDRESS] as String
            )
            editor.putString(
                MicrophonePreferencesSerializer.KEY_PRODUCT_NAME,
                map[MicrophonePreferencesSerializer.KEY_PRODUCT_NAME] as String
            )
            editor.putString(
                MicrophonePreferencesSerializer.KEY_DISPLAY_NAME,
                map[MicrophonePreferencesSerializer.KEY_DISPLAY_NAME] as String
            )
        } else {
            editor.remove(MicrophonePreferencesSerializer.KEY_DEVICE_TYPE)
            editor.remove(MicrophonePreferencesSerializer.KEY_ADDRESS)
            editor.remove(MicrophonePreferencesSerializer.KEY_PRODUCT_NAME)
            editor.remove(MicrophonePreferencesSerializer.KEY_DISPLAY_NAME)
        }
        editor.apply()
    }
}
