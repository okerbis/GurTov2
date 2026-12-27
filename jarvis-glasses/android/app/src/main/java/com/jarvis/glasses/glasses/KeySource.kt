package com.jarvis.glasses.glasses

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.view.InputDevice

/**
 * Whether a media key could only have come from the glasses. Android does not name the sender, so this looks at
 * every other device that could have sent one. Anything unknown or unreadable counts as another device.
 */
internal class KeySource(private val context: Context) {
    private val proxies = HashMap<Int, BluetoothProfile>()
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (open) proxies[profile] = proxy else runCatching { adapter?.closeProfileProxy(profile, proxy) }
        }
        override fun onServiceDisconnected(profile: Int) { proxies.remove(profile) }
    }
    private var open = false

    fun start() {
        if (open) return
        open = true
        for (p in PROFILES) runCatching { adapter?.getProfileProxy(context, listener, p) }
    }

    fun stop() {
        open = false
        proxies.forEach { (p, proxy) -> runCatching { adapter?.closeProfileProxy(p, proxy) } }
        proxies.clear()
    }

    fun current(glasses: String?): ShutterKeys.Source = runCatching {
        if (glasses == null || PROFILES.any { it !in proxies }) return ShutterKeys.Source.UNKNOWN
        if (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            return ShutterKeys.Source.UNKNOWN
        @android.annotation.SuppressLint("MissingPermission")
        val audio = proxies.values.flatMap { it.connectedDevices }.map { it.address }.toSet()
        val wired = context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_ALL).count { it.type in WIRED }
        val keyboards = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
            .count { it.isExternal && !it.isVirtual && it.sources and InputDevice.SOURCE_KEYBOARD == InputDevice.SOURCE_KEYBOARD }
        ShutterKeys.source(glasses in audio, audio.count { it != glasses } + wired + keyboards)
    }.getOrDefault(ShutterKeys.Source.UNKNOWN)

    private companion object {
        val PROFILES = listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)
        val WIRED = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_BLE_HEADSET)
    }
}
