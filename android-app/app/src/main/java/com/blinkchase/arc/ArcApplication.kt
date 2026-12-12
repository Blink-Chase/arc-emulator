package com.blinkchase.arc

import android.app.Application

class ArcApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Runs before MainActivity's static native-library initializer.
        Diagnostics.initialize(this)
        val pageSize = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)
        android.util.Log.i("Arc", "startup version=${BuildConfig.VERSION_NAME} build=${BuildConfig.VERSION_CODE} " +
            "android=${android.os.Build.VERSION.RELEASE} api=${android.os.Build.VERSION.SDK_INT} " +
            "abi=${android.os.Build.SUPPORTED_ABIS.firstOrNull()} pageSize=$pageSize")
    }
}
