package dev.astradrop

import android.app.Application
import android.content.res.Configuration

/** Starts loading the wallpaper as soon as the process exists, before the screen is built. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        I18n.init(this)
        GlassBackdrop.preload(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        I18n.refresh(this)
    }
}
