package fgobot.app

import fgobot.vision.Frame

interface ScreenCapturer {
    fun start(): Boolean
    fun capture(): Frame?
    fun stop()
}
