package com.ryno.classrecorder.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.ryno.classrecorder.core.audio.AudioInputClassifier
import com.ryno.classrecorder.core.audio.AudioInputDevice
import com.ryno.classrecorder.core.audio.RawAudioInputDevice
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thin Android AudioManager adapter for enumerating input devices, resolving platform
 * [AudioDeviceInfo] instances, and observing live plug/unplug events safely.
 */
object AndroidAudioInputMonitor {
    private const val TAG = "AndroidAudioInputMonitor"

    fun hasRecordAudioPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun hasBluetoothConnectPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED

    fun toRawInputDevice(info: AudioDeviceInfo): RawAudioInputDevice = RawAudioInputDevice(
        id = info.id,
        type = info.type,
        productName = runCatching { info.productName?.toString().orEmpty() }.getOrDefault(""),
        address = runCatching { info.address.orEmpty() }.getOrDefault(""),
        isSource = info.isSource
    )

    /**
     * Queries connected audio input devices defensively (never throws on restricted OEMs or
     * revoked Bluetooth permissions).
     */
    fun queryInputDevices(context: Context): List<AudioInputDevice> {
        val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
            ?: return emptyList()
        val raw = runCatching {
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).map(::toRawInputDevice)
        }.onFailure { e ->
            Log.w(TAG, "Failed to query audio input devices: ${e.message}")
        }.getOrDefault(emptyList())

        return AudioInputClassifier.classifyDevices(
            rawDevices = raw,
            sdkInt = Build.VERSION.SDK_INT,
            buildModel = Build.MODEL.orEmpty(),
            buildDevice = Build.DEVICE.orEmpty(),
            buildProduct = Build.PRODUCT.orEmpty()
        )
    }

    /**
     * Re-resolves a live [AudioDeviceInfo] instance by ID (or alias IDs) right before
     * calling MediaRecorder.setPreferredDevice().
     */
    fun resolvePlatformInputDevice(context: Context, device: AudioInputDevice): AudioDeviceInfo? {
        val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
            ?: return null
        val inputs = runCatching {
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        }.getOrDefault(emptyArray())
        return inputs.firstOrNull { it.isSource && it.id == device.id }
            ?: inputs.firstOrNull { it.isSource && it.id in device.aliasIds }
    }

    /**
     * Registers an [AudioDeviceCallback] on the main looper and returns an idempotent
     * unregister handle.
     */
    fun registerDeviceCallback(
        context: Context,
        onDevicesChanged: () -> Unit
    ): () -> Unit {
        val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
            ?: return {}
        val unregistered = AtomicBoolean(false)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                if (unregistered.get()) return
                if (addedDevices != null && addedDevices.none { it.isSource }) return
                onDevicesChanged()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                if (unregistered.get()) return
                if (removedDevices != null && removedDevices.none { it.isSource }) return
                onDevicesChanged()
            }
        }
        val mainHandler = Handler(Looper.getMainLooper())
        val registered = runCatching {
            audioManager.registerAudioDeviceCallback(callback, mainHandler)
            true
        }.onFailure { e ->
            Log.w(TAG, "Failed to register AudioDeviceCallback: ${e.message}")
        }.getOrDefault(false)

        if (!registered) return {}
        return {
            if (unregistered.compareAndSet(false, true)) {
                runCatching { audioManager.unregisterAudioDeviceCallback(callback) }
            }
        }
    }
}
