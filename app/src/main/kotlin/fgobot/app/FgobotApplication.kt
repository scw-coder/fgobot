package fgobot.app

import android.app.Application
import fgobot.vision.TemplateIO

class FgobotApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        TemplateIO.setResourceOpener(assets::open)
    }
}
