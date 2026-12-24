package dk.maarse.app

import android.content.Context
import android.hardware.usb.UsbDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The phone claims a new sensor board over USB, the same steps as the web client (snClaimUsb): the local node gives
 * the person's owner record, the board is opened as a serial port, and it is told to take that person as an owner.
 * The same session also writes a setup to the board ([send], snSendUsb).
 * Texts in [FlashError] are English, translated by the screen.
 */
object SensorUsbClaim {
    private const val VENDOR = 0x1209
    private const val PRODUCT = 0x7a6e
    private const val ACTION = "dk.maarse.app.CLAIM_USB"
    private val ZERO = "0".repeat(32)

    /** Boards that can be claimed: Må:rse boards on the USB port that are not the radio the phone itself uses. */
    fun candidates(ctx: Context): List<UsbDevice> =
        UsbRadio.devices(ctx).filter { it.vendorId == VENDOR && it.productId == PRODUCT && it.deviceName !in UsbRadio.inUse }
            .also { list -> list.firstOrNull()?.let { Sensors.boardOfUsb(it) }?.let { Sensors.usbBoard = it } }

    /** Returns the address of the board that now has the person as an owner. Throws [FlashError]. */
    suspend fun claim(ctx: Context, device: UsbDevice, say: (String) -> Unit): String =
        withBoard(ctx, device, say) { _, me -> me.addr }

    /**
     * Writes a compiled setup ([hex] from the host, with checksum [crc]) to the board, the same steps as the web client
     * (snSendUsb). The person becomes an owner first when needed, so this also works on a board nobody has claimed.
     * Returns the address of the board. Throws [FlashError] when the board refuses or holds a different setup.
     */
    suspend fun send(ctx: Context, device: UsbDevice, hex: String, crc: Int, say: (String) -> Unit): String =
        withBoard(ctx, device, say) { link, me ->
            val pieces = SensorClaim.pieces(SensorClaim.fromHex(hex))
            if (pieces.isEmpty()) throw FlashError("Nothing to send")
            say("Writing the setup ...")
            var status: Ev.Sensor? = null
            // Only the last piece is answered: the board then checks and stores the whole setup (a little longer).
            for (p in pieces) {
                val frame = Cmd.sensor(3, ZERO, 2, p.payload)
                if (p.last) status = link.call(frame, 10000) { it is Ev.Sensor && it.op == 2 } as Ev.Sensor else link.send(frame)
            }
            val st = SensorClaim.status(status!!.data) ?: throw FlashError("The sensor did not answer")
            if (st.error != 0) throw FlashError(Sensors.statusWords(st.error))
            if (st.crc != crc) throw FlashError("The sensor has a different setup than sent (checksum). Try again.")
            me.addr
        }

    /** Opens the board, makes the person an owner when needed and runs [body]. The port is always closed again. */
    private suspend fun <T> withBoard(ctx: Context, device: UsbDevice, say: (String) -> Unit, body: (BoardLink, Ev.Info) -> T): T {
        val person = Node.person.value
        if (person == null || person.state != PersonState.MEMBER) throw FlashError("Make an account first (You > Profile and account): a sensor belongs to a person.")
        if (Node.conn.value.state != Conn.State.ONLINE) throw FlashError("Start Må:rse and connect to your radio first: the sensor takes your account as its owner.")
        if (device.deviceName in UsbRadio.inUse) throw FlashError("This is the radio the phone uses. Plug in the new board.")
        say("Asking your account for its owner record …")
        val owner = Sensors.awaitOwnerInfo() ?: throw FlashError("The node did not answer. Is it running Må:rse?")
        val port = UsbRadio.portOf(device) ?: throw FlashError("This USB device has no serial port Må:rse can use")
        val c = UsbRadio.openAllowed(ctx, device, ACTION) { say("Tap Allow so Må:rse can use the board.") }
        return withContext(Dispatchers.IO) {
            try {
                val cdc = Cdc(c, port)
                // DTR on, RTS off: the board only talks to an open port, and RTS could reset some boards.
                cdc.lines(true, false)
                val link = BoardLink(cdc)
                say("Talking to the board …")
                val me = link.call(Cmd.getInfo()) { it is Ev.Info } as Ev.Info
                val list = link.call(Cmd.sensor(1, ZERO, 8)) { it is Ev.Sensor && it.op == 4 } as Ev.Sensor
                when (val plan = SensorClaim.plan(list.data, person.person)) {
                    is SensorClaim.Plan.Already -> {}
                    SensorClaim.Plan.Full -> throw FlashError("This sensor already has four owners. Remove one first.")
                    is SensorClaim.Plan.Add -> {
                        say("The sensor takes you as its owner ...")
                        val r = link.call(Cmd.sensor(2, ZERO, 6, byteArrayOf(plan.slot.toByte()) + owner)) { it is Ev.Sensor && it.op == 4 } as Ev.Sensor
                        if (!SensorClaim.accepted(r.data)) throw FlashError("The sensor did not accept you as owner")
                    }
                }
                body(link, me)
            } finally {
                c.close()
            }
        }
    }

    /** One request at a time on the board's serial port: send a frame, read until the wanted event or 6 seconds. */
    private class BoardLink(private val io: Cdc) {
        private val decoder = FrameDecoder()

        /** Writes one frame to the board without waiting for an answer. */
        fun send(frame: ByteArray) = io.write(frame)

        /** Sends a frame and reads until an event matches, by default for at most 6 seconds. */
        fun call(frame: ByteArray, ms: Long = 6000, wanted: (Ev) -> Boolean): Ev {
            io.write(frame)
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) {
                for (f in decoder.push(io.read(150))) {
                    val ev = decodeEvent(f)
                    if (wanted(ev)) return ev
                }
            }
            throw FlashError("The board did not answer. Is it running Må:rse?")
        }
    }
}
