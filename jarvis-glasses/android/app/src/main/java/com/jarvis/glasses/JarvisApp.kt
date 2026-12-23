package com.jarvis.glasses

import android.app.Application
import com.jarvis.glasses.core.JarvisCore

class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        JarvisCore.init(this)
    }
}
