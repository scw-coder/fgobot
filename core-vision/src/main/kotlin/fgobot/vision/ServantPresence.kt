package fgobot.vision

object ServantPresence {

    const val GRADIENT_THRESHOLD = 6.0f

    fun isPresent(frame: Frame, servant: Int): Boolean =
        frame.crop(Rois.servantSkillRow(servant)).horizontalGradientEnergy() >= GRADIENT_THRESHOLD
}
