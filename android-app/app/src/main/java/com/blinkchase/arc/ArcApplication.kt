package com.blinkchase.arc

import android.app.Application

class ArcApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Runs before MainActivity's static native-library initializer.
        Diagnostics.initialize(this)
    }
}
