package fgobot.app

import android.app.Application
import fgobot.vision.TemplateIO

class FgobotApplication : Application() {
    internal val updates by lazy { ResourceUpdates(this) }

    override fun onCreate() {
        super.onCreate()
        TemplateIO.setResourceOpener(updates::open)
    }
}
