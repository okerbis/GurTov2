package com.jarvis.glasses.glasses

/**
 * Simulated glasses for development before the hardware arrives. Each capture returns the next
 * scene from [frames] (JPEG bytes). Everything it reports is SIMULATED.
 */
class MockGlasses(
    private val frames: () -> ByteArray,
    private val latencyMs: Long = 300,
) : GlassesAdapter {
    override val family = Family.MOCK
    override val displayName = "Mock glasses"
    override var onEvent: (GlassesEvent) -> Unit = {}
    @Volatile override var connected = false
        private set
    var battery = 87
    var failNextCapture = false

    override fun connect() { Thread.sleep(latencyMs); connected = true; onEvent(GlassesEvent.Status("משקפיים מדומים מחוברים")) }
    override fun disconnect() { connected = false }

    override fun capturePhoto(): ByteArray {
        if (!connected) throw GlassesException("המשקפיים לא מחוברים")
        Thread.sleep(latencyMs)
        if (failNextCapture) { failNextCapture = false; throw GlassesException("צילום מדומה נכשל (הזרקת תקלה)") }
        battery = maxOf(0, battery - 1)
        return frames()
    }

    override fun battery(): Int? = if (connected) battery else null
    override fun capabilities() = GlassesProfiles.forFamily(Family.MOCK)

    fun pressAiButton() = onEvent(GlassesEvent.AiButton)
}
