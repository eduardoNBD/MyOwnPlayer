package com.myownplayer.app

import android.os.Build
import android.os.SystemClock
import com.myownplayer.app.data.Tab

/** Lo que el código común necesita de cada sistema. La app de PC define estas mismas funciones. */
fun systemDeviceName(): String = Build.MODEL ?: "Teléfono"
fun elapsedMs(): Long = SystemClock.elapsedRealtime()
val MISSING_TABS = emptySet<Tab>()
