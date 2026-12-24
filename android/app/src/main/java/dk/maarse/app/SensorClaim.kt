package dk.maarse.app

/**
 * The owner list of a sensor board, and what claiming it means for one person. Pure logic, no Android.
 * The board answers its owner list (op 4) in records of 22 bytes: byte 0 is the slot, bytes 1..16 the person's address.
 */
object SensorClaim {
    const val RECORD = 22
    const val SLOTS = 4

    /** What claiming a board takes: nothing, adding the person in a free slot, or nothing possible. */
    sealed interface Plan {
        /** The person already owns the board, in this slot. Nothing to send. */
        data class Already(val slot: Int) : Plan
        /** The person is added in this free slot. */
        data class Add(val slot: Int) : Plan
        /** All four slots are taken by other people. */
        object Full : Plan
    }

    /** Lower case hex of the bytes from `from` up to `to`. */
    private fun hex(b: ByteArray, from: Int, to: Int) = (from until to).joinToString("") { "%02x".format(b[it].toInt() and 0xff) }

    /** [list] is the data of the board's owner answer; [person] the address (32 hex digits) of the account person. */
    fun plan(list: ByteArray, person: String): Plan {
        val used = HashSet<Int>()
        var mine = -1
        var i = 0
        while (i + RECORD <= list.size) {
            val slot = list[i].toInt() and 0xff
            used += slot
            if (hex(list, i + 1, i + 17).equals(person, ignoreCase = true)) mine = slot
            i += RECORD
        }
        if (mine >= 0) return Plan.Already(mine)
        val free = (0 until SLOTS).firstOrNull { it !in used } ?: return Plan.Full
        return Plan.Add(free)
    }

    /** The board's answer to "add this owner": it must hold at least one owner record, else it refused. */
    fun accepted(answer: ByteArray) = answer.size >= RECORD

    /** The setup goes to the board in pieces of this many bytes. */
    const val PIECE = 180

    /** One frame's data of a setup upload: [payload] is offset (2 bytes), total (2 bytes) and the piece itself. */
    class Piece(val payload: ByteArray, val last: Boolean)

    /** Cuts the compiled setup into pieces of at most [PIECE] bytes, each with its offset and the total length (little endian). */
    fun pieces(setup: ByteArray): List<Piece> {
        val out = ArrayList<Piece>()
        var off = 0
        while (off < setup.size) {
            val end = minOf(setup.size, off + PIECE)
            val head = byteArrayOf((off and 255).toByte(), (off shr 8).toByte(), (setup.size and 255).toByte(), (setup.size shr 8).toByte())
            out += Piece(head + setup.copyOfRange(off, end), end >= setup.size)
            off = end
        }
        return out
    }

    /** The compiled setup (hex text from the host) as bytes. */
    fun fromHex(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** The board's answer to the last piece: the error code (0 = none) and the checksum of the setup it now holds. */
    class Status(val error: Int, val crc: Int)

    /**
     * Null when the answer is under 6 bytes; byte 0 is the error code and bytes 4 and 5 the checksum (little endian).
     */
    fun status(data: ByteArray): Status? {
        if (data.size < 6) return null
        return Status(data[0].toInt() and 255, (data[4].toInt() and 255) or ((data[5].toInt() and 255) shl 8))
    }
}
