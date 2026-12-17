package com.ryno.classrecorder.core

import android.content.Context
import android.util.Log
import com.ryno.classrecorder.core.audio.AudioInputClassifier
import com.ryno.classrecorder.core.audio.AudioInputSelection
import com.ryno.classrecorder.core.audio.MicrophonePreferencesSerializer

/**
 * SharedPreferences-backed persistence for the user's microphone selection.
 * Lives in `core` so both [com.ryno.classrecorder.ui.MainViewModel] and
 * [com.ryno.classrecorder.service.RecordingService] read/write the same in-process store
 * without race conditions or Rust/JNI changes.
 */
object MicrophonePreferences {
    private const val TAG = "MicrophonePreferences"
    private const val PREFS_NAME = "microphone_preferences"

    fun load(context: Context): AudioInputSelection = runCatching {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        MicrophonePreferencesSerializer.parseFromMap(prefs.all)
    }.onFailure { e ->
        Log.w(TAG, "Failed to load microphone preferences: ${e.message}")
    }.getOrDefault(AudioInputSelection.Auto)

    fun save(context: Context, selection: AudioInputSelection) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            editor.putInt(
                MicrophonePreferencesSerializer.KEY_SCHEMA_VERSION,
                MicrophonePreferencesSerializer.CURRENT_SCHEMA_VERSION
            )
            when (selection) {
                AudioInputSelection.Auto -> {
                    editor.putString(
                        MicrophonePreferencesSerializer.KEY_MODE,
                        MicrophonePreferencesSerializer.MODE_AUTO
                    )
                    editor.remove(MicrophonePreferencesSerializer.KEY_DEVICE_TYPE)
                    editor.remove(MicrophonePreferencesSerializer.KEY_ADDRESS)
                    editor.remove(MicrophonePreferencesSerializer.KEY_PRODUCT_NAME)
                    editor.remove(MicrophonePreferencesSerializer.KEY_DISPLAY_NAME)
                }
                is AudioInputSelection.Specific -> {
                    val descriptor = selection.descriptor
                    editor.putString(
                        MicrophonePreferencesSerializer.KEY_MODE,
                        MicrophonePreferencesSerializer.MODE_SPECIFIC
                    )
                    editor.putInt(
                        MicrophonePreferencesSerializer.KEY_DEVICE_TYPE,
                        descriptor.deviceType
                    )
                    editor.putString(
                        MicrophonePreferencesSerializer.KEY_ADDRESS,
                        AudioInputClassifier.normalizeAddress(descriptor.address)
                    )
                    editor.putString(
                        MicrophonePreferencesSerializer.KEY_PRODUCT_NAME,
                        AudioInputClassifier.normalizeProductName(descriptor.productName)
                    )
                    editor.putString(
                        MicrophonePreferencesSerializer.KEY_DISPLAY_NAME,
                        descriptor.displayName.trim()
                    )
                }
            }
            editor.apply()
        }.onFailure { e ->
            Log.w(TAG, "Failed to save microphone preferences: ${e.message}")
        }
    }
}
