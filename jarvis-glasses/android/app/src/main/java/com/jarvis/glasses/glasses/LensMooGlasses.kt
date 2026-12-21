package com.jarvis.glasses.glasses

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** LensMoo / XKOENPRO glasses over Classic Bluetooth SPP (PR #32 transport). UNVERIFIED on the user's unit. */
class LensMooGlasses(
    private val device: BluetoothDevice,
    private val ownerId: String,
) : GlassesAdapter {
    override val family = Family.LENSMOO
    override val displayName: String @SuppressLint("MissingPermission") get() = runCatching { device.name }.getOrNull() ?: device.address
    override var onEvent: (GlassesEvent) -> Unit = {}
    private var session: LensMooSession? = null
    var info: LensMooSession.Info? = null
        private set

    override val connected: Boolean get() = session?.isOpen == true

    @SuppressLint("MissingPermission")
    override fun connect() {
        if (ownerId.isBlank()) throw GlassesException("חסר מזהה בעלים (Owner ID) למשקפי LensMoo. הזן אותו בהגדרות.")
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
        val s = LensMooSession(SocketTransport(socket), onAiButton = { onEvent(GlassesEvent.AiButton) },
            onDisconnected = { onEvent(GlassesEvent.Disconnected(it)) })
        s.startReader()
        info = s.handshake(ownerId)
        session = s
        onEvent(GlassesEvent.Status("מחובר: ${info?.model} ${info?.version}"))
    }

    override fun disconnect() { session?.close(); session = null }

    override fun capturePhoto(): ByteArray =
        (session ?: throw GlassesException("המשקפיים לא מחוברים")).capture()

    override fun battery(): Int? = session?.battery()

    override fun capabilities() = GlassesProfiles.forFamily(Family.LENSMOO)

    private class SocketTransport(private val socket: BluetoothSocket) : ByteTransport {
        override val input: InputStream get() = socket.inputStream
        override val output: OutputStream get() = socket.outputStream
        override fun close() = socket.close()
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
    }
}
