package com.devsstream.pos.platform

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import com.devsstream.pos.domain.time.DeviceTime
import com.devsstream.pos.domain.time.KeyValueStore

class AndroidDeviceTime(private val context: Context) : DeviceTime {
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
    override fun wallClockMs(): Long = System.currentTimeMillis()

    override fun bootId(): String =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT).toString() }
            .getOrDefault("unknown")
}

class PrefsKeyValueStore(private val prefs: SharedPreferences) : KeyValueStore {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit(commit = true) { putString(key, value) }
    }
}
