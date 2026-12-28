package com.jarvis.glasses.glasses

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * LensMoo / XKOENPRO glasses over Classic Bluetooth SPP (PR #32 transport). UNVERIFIED on the user's unit.
 * [open] returns a fresh byte transport (an RFCOMM socket in the app, a simulator in tests).
 */
class LensMooGlasses(
    override val displayName: String,
    private val ownerId: String,
    private val open: () -> ByteTransport,
) : GlassesAdapter {
    override val family = Family.LENSMOO
    override var onEvent: (GlassesEvent) -> Unit = {}
    @Volatile private var session: LensMooSession? = null
    @Volatile var info: LensMooSession.Info? = null
        private set

    override val connected: Boolean get() = session?.isOpen == true

    /**
     * PR #32 opens a fresh authenticated SPP session before each capture, as a conservative workaround
     * for intermittent media-list failures on the tested firmware. Kept on by default.
     */
    var freshSessionPerCapture = true

    internal var transportFailure = false
        private set

    private fun openSession(): LensMooSession {
        if (ownerId.isBlank()) throw GlassesException("חסר מזהה בעלים (Owner ID) למשקפי LensMoo. הזן אותו בהגדרות.")
        val transport = try { open() } catch (e: Exception) {
            transportFailure = e is java.io.IOException || e.cause is java.io.IOException
            throw e
        }
        val s = LensMooSession(transport, onAiButton = { onEvent(GlassesEvent.AiButton) },
            onDisconnected = { onEvent(GlassesEvent.Disconnected(it)) })
        s.startReader()
        try { info = s.handshake(ownerId) } catch (e: Exception) {
            transportFailure = e is java.io.IOException || e.cause is java.io.IOException || e is LinkTimeout
            throw e
        }
        return s
    }

    override fun connect() {
        session = openSession()
        onEvent(GlassesEvent.Status("מחובר: ${info?.model} ${info?.version}"))
    }

    override fun disconnect() { session?.close(); session = null }

    /** Fragments received and pictures lost in reassembly during the last preview. */
    internal val previewCounts: Pair<Int, Int> get() = session?.let { it.previewChunks to it.previewExpired } ?: (0 to 0)

    internal fun samplePreview(deliver: (ByteArray) -> Unit, active: () -> Boolean) {
        val s = session ?: throw GlassesException("המשקפיים לא מחוברים")
        try {
            s.samplePreview(deliver, active)
        } finally {
            if (session === s && !s.isOpen) {
                session = null
                onEvent(GlassesEvent.Disconnected("preview closed"))
            }
        }
    }

    /** The paired device this link uses, or null for a test transport. */
    internal var address: String? = null
        private set

    override fun capturePhoto(): ByteArray = capturePhoto {}

    /** [onShutter] runs when the glasses reported that the picture was taken, before its transfer. */
    internal fun capturePhoto(onShutter: () -> Unit): ByteArray {
        var s = session ?: throw GlassesException("המשקפיים לא מחוברים")
        if (freshSessionPerCapture) {
            s.close()
            session = null
            s = try { openSession() } catch (e: Exception) {
                onEvent(GlassesEvent.Disconnected("reconnect before capture failed"))
                throw e
            }
            session = s
        }
        return s.capture(onShutter)
    }

    override fun battery(): Int? = session?.battery()

    override fun capabilities() = GlassesProfiles.forFamily(Family.LENSMOO)

    private class SocketTransport(private val socket: BluetoothSocket) : ByteTransport {
        override val input: InputStream get() = socket.inputStream
        override val output: OutputStream get() = socket.outputStream
        override fun close() = socket.close()
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")

        /** Real glasses: a new RFCOMM socket per session, with a 20 s connect watchdog. */
        @SuppressLint("MissingPermission")
        fun bluetooth(device: BluetoothDevice, ownerId: String): LensMooGlasses {
            val name = runCatching { device.name }.getOrNull() ?: device.address
            return LensMooGlasses(name, ownerId) { openTransport(device) }.also { it.address = device.address }
        }

        @SuppressLint("MissingPermission")
        internal fun openTransport(device: BluetoothDevice): ByteTransport {
            val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            val watchdog = Executors.newSingleThreadScheduledExecutor()
            val timeout = watchdog.schedule({ runCatching { socket.close() } }, 20, TimeUnit.SECONDS)
            try {
                socket.connect()
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw GlassesException("לא הצלחתי להתחבר למשקפיים בבלוטות'. ודא שהם דלוקים, מצומדים לטלפון ושאפליקציית LensMoo סגורה.", e)
            } finally {
                timeout.cancel(false); watchdog.shutdownNow()
            }
            return SocketTransport(socket)
        }
    }
}
