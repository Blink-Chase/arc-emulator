package com.blinkchase.arc

import android.app.Application

class ArcApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Runs before MainActivity's static native-library initializer.
        Diagnostics.initialize(this)
        val appInfo = packageManager.getPackageInfo(packageName, 0)
        val pageSize = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)
        android.util.Log.i("Arc", "startup version=${appInfo.versionName} build=${appInfo.longVersionCode} " +
            "android=${android.os.Build.VERSION.RELEASE} api=${android.os.Build.VERSION.SDK_INT} " +
            "abi=${android.os.Build.SUPPORTED_ABIS.firstOrNull()} pageSize=$pageSize")
    }
}
