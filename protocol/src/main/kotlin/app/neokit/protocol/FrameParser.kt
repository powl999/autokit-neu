package app.neokit.protocol

/**
 * Streaming parser: feed arbitrary chunks, get complete messages.
 * Survives garbage by scanning for the next valid header (resync), which the native
 * reader mirrors (native/src/framing.h). Buffer is reused; no allocation per message
 * except the payload copy handed to [onMessage].
 */
class FrameParser(capacity: Int = 256 * 1024, private val onMessage: (type: Int, payload: ByteArray) -> Unit) {
    private var buf = ByteArray(capacity)
    private var start = 0
    private var end = 0

    var resyncs = 0
        private set
    var messages = 0L
        private set

    fun feed(data: ByteArray, off: Int = 0, len: Int = data.size) {
        ensure(len)
        System.arraycopy(data, off, buf, end, len)
        end += len
        drain()
    }

    private fun ensure(extra: Int) {
        if (end + extra <= buf.size) return
        // compact first
        System.arraycopy(buf, start, buf, 0, end - start)
        end -= start
        start = 0
        if (end + extra > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, end + extra))
    }

    private fun drain() {
        while (end - start >= Wire.HEADER_SIZE) {
            val h = Wire.checkHeader(buf, start)
            if (h == null) {
                // resync: skip to next possible magic
                resyncs++
                var i = start + 1
                while (i <= end - 4 && !isMagic(i)) i++
                start = if (i <= end - 4) i else end - 3
                continue
            }
            if (end - start < Wire.HEADER_SIZE + h.length) {
                ensure(Wire.HEADER_SIZE + h.length)
                return
            }
            val p = buf.copyOfRange(start + Wire.HEADER_SIZE, start + Wire.HEADER_SIZE + h.length)
            start += Wire.HEADER_SIZE + h.length
            messages++
            onMessage(h.type, p)
        }
        if (start == end) { start = 0; end = 0 }
    }

    private fun isMagic(i: Int) = buf[i] == 0xAA.toByte() && buf[i + 1] == 0x55.toByte() &&
        buf[i + 2] == 0xAA.toByte() && buf[i + 3] == 0x55.toByte()
}
