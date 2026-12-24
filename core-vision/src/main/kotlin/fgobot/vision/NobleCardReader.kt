package fgobot.vision

object NobleCardReader {

    const val EDGE_THRESHOLD = 10.0f

    fun readAll(frame: Frame): List<Card> = (1..3).mapNotNull { slot ->
        if (!hasCard(frame, slot)) return@mapNotNull null
        val (type, confidence) = readType(frame, slot)
        Card(slot = slot, type = type, owner = slot, isNoble = true, confidence = confidence)
    }

    private fun hasCard(frame: Frame, slot: Int): Boolean =
        frame.crop(Rois.nobleCardProbe(slot)).horizontalGradientEnergy() >= EDGE_THRESHOLD

    private fun readType(frame: Frame, slot: Int): Pair<CardType, Float> {
        val hue = frame.meanHsv(Rois.nobleCardTypeProbe(slot)).h
        return CardTypeReader.classifyHue(hue)
    }
}
