package app.neokit.net

/**
 * Network streams inside binary bridge frames: [op u8][id u16][body]. The radio opens TCP streams
 * and asks DNS questions; the phone makes the real connections.
 */
object Mux {
    const val OPEN = 1        // radio→phone: body = ipv4(4) + port(2)
    const val OPEN_OK = 2     // phone→radio
    const val FAIL = 3        // phone→radio: connect failed / refused target
    const val DATA = 4        // both ways: body = bytes
    const val SHUT = 5        // radio→phone: app finished sending (half close)
    const val CLOSE = 6       // both ways: stream over
    const val DNS_Q = 7       // radio→phone: body = raw DNS query
    const val DNS_R = 8       // phone→radio: body = raw DNS answer
    const val MAX_DATA = 16 * 1024

    fun frame(op: Int, id: Int, body: ByteArray = EMPTY, off: Int = 0, len: Int = body.size): ByteArray {
        val b = ByteArray(3 + len)
        b[0] = op.toByte(); b[1] = (id ushr 8).toByte(); b[2] = id.toByte()
        System.arraycopy(body, off, b, 3, len)
        return b
    }

    fun op(b: ByteArray) = b[0].toInt() and 255
    fun id(b: ByteArray) = ((b[1].toInt() and 255) shl 8) or (b[2].toInt() and 255)
    fun body(b: ByteArray): ByteArray = b.copyOfRange(3, b.size)

    fun open(id: Int, ip: ByteArray, port: Int) = frame(OPEN, id, ip + byteArrayOf((port ushr 8).toByte(), port.toByte()))

    val EMPTY = ByteArray(0)
}
