package app.neokit.net

import java.util.concurrent.ThreadLocalRandom

/**
 * Minimal user-space IPv4 stack for the radio's VPN: ends the apps' TCP connections locally and
 * carries the byte streams over the bridge ([Mux]); DNS (UDP 53) is forwarded as a whole packet.
 * Other UDP, ICMP, IPv6 and IP fragments are dropped (apps fall back to TCP / IPv4).
 * The tun interface is local and lossless, so retransmission is simple go-back-N on timeout.
 * Thread safety: all entry points are synchronized.
 */
class TunStack(
    private val toTun: (ByteArray) -> Unit,
    private val toPhone: (ByteArray) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val MSS = 1360
        const val MY_WINDOW = 65535
        private const val SYN = 0x02; private const val ACK = 0x10; private const val FIN = 0x01; private const val RST = 0x04; private const val PSH = 0x08
    }

    private class Queue {
        var buf = ByteArray(8192); var start = 0; var end = 0
        val size get() = end - start
        fun add(b: ByteArray) {
            if (end + b.size > buf.size) {
                val live = size
                val nb = if (live + b.size > buf.size / 2) ByteArray(maxOf(buf.size * 2, live + b.size)) else buf
                System.arraycopy(buf, start, nb, 0, live); buf = nb; start = 0; end = live
            }
            System.arraycopy(b, 0, buf, end, b.size); end += b.size
        }
        fun drop(n: Int) { start += minOf(n, size); if (start == end) { start = 0; end = 0 } }
    }

    private inner class Flow(val id: Int, val cIp: ByteArray, val cPort: Int, val sIp: ByteArray, val sPort: Int, val isn: Int, var cNext: Int) {
        var established = false
        var acked = isn + 1          // oldest unacknowledged own sequence number
        var sent = isn + 1           // next own sequence number to send
        val out = Queue()            // data from acked onwards (sent or not)
        var cWindow = 65535
        var remoteClosed = false
        var finSent = false
        var finAcked = false
        var clientFin = false
        var progressAt = now()
        var activeAt = now()
        val createdAt = now()
    }

    private val flows = HashMap<Long, Flow>()
    private val byId = HashMap<Int, Flow>()
    private class DnsAsk(val cIp: ByteArray, val cPort: Int, val sIp: ByteArray, val at: Long)
    private val dns = HashMap<Int, DnsAsk>()
    private var nextId = 1
    private var ipId = 1
    var dropped = 0L; private set
    val flowCount @Synchronized get() = flows.size

    private fun key(cPort: Int, sIp: ByteArray, sPort: Int): Long =
        (cPort.toLong() shl 48) or (sPort.toLong() shl 32) or (int(sIp, 0).toLong() and 0xffffffffL)

    private fun newId(): Int {
        repeat(65535) { nextId = if (nextId >= 65535) 1 else nextId + 1; if (!byId.containsKey(nextId) && !dns.containsKey(nextId)) return nextId }
        return -1
    }

    // ------------------------------------------------------------------ from the apps (tun)
    @Synchronized
    fun fromTun(p: ByteArray, len: Int) {
        if (len < 20 || (p[0].toInt() ushr 4) != 4) { dropped++; return }
        val ihl = (p[0].toInt() and 15) * 4
        val total = minOf(len, u16(p, 2))
        if ((u16(p, 6) and 0x3fff) != 0) { dropped++; return }      // fragment
        val src = p.copyOfRange(12, 16); val dst = p.copyOfRange(16, 20)
        when (p[9].toInt()) {
            6 -> tcp(p, ihl, total, src, dst)
            17 -> udp(p, ihl, total, src, dst)
            else -> dropped++
        }
    }

    private fun udp(p: ByteArray, o: Int, total: Int, src: ByteArray, dst: ByteArray) {
        if (total < o + 8) return
        val sport = u16(p, o); val dport = u16(p, o + 2)
        if (dport != 53) { dropped++; return }
        if (isAaaa(p, o + 8, total - o - 8)) {
            // IPv4-only tunnel: answer "no IPv6 address" at once, so apps use IPv4
            val r = p.copyOfRange(o + 8, total)
            r[2] = (r[2].toInt() or 0x80).toByte()                 // QR = response
            r[3] = 0x80.toByte()                                   // RA, RCODE 0
            for (i in 6..11) r[i] = 0                              // no answer/authority/additional records
            udpOut(dst, 53, src, sport, r, 0, r.size)
            return
        }
        val id = newId(); if (id < 0) return
        dns[id] = DnsAsk(src, sport, dst, now())
        toPhone(Mux.frame(Mux.DNS_Q, id, p, o + 8, total - o - 8))
    }

    /** DNS query with exactly one question of type AAAA (28)? Additional records (EDNS) may follow. */
    private fun isAaaa(p: ByteArray, o: Int, len: Int): Boolean {
        if (len < 17 || u16(p, o + 4) != 1) return false
        var i = o + 12
        while (i < o + len) {
            val l = p[i].toInt() and 255
            if (l == 0) break
            if (l and 0xc0 != 0) return false
            i += l + 1
        }
        return i + 3 < o + len && u16(p, i + 1) == 28
    }

    private fun tcp(p: ByteArray, o: Int, total: Int, src: ByteArray, dst: ByteArray) {
        if (total < o + 20) return
        val sport = u16(p, o); val dport = u16(p, o + 2)
        val seq = int(p, o + 4); val ackNo = int(p, o + 8)
        val doff = ((p[o + 12].toInt() ushr 4) and 15) * 4
        val flags = p[o + 13].toInt() and 0x3f
        val win = u16(p, o + 14)
        val dataOff = o + doff; val dataLen = total - dataOff
        if (dataLen < 0) return
        val k = key(sport, dst, dport)
        var f = flows[k]
        if (flags and RST != 0) { f?.let { toPhone(Mux.frame(Mux.CLOSE, it.id)); remove(it) }; return }
        if (f == null) {
            if (flags and SYN != 0 && flags and ACK == 0) {
                val id = newId(); if (id < 0) return
                f = Flow(id, src, sport, dst, dport, ThreadLocalRandom.current().nextInt(), seq + 1)
                f.cWindow = win
                flows[k] = f; byId[id] = f
                toPhone(Mux.open(id, dst, dport))
            } else if (flags and RST == 0) {
                // unknown connection: reset it
                segment(src, sport, dst, dport, if (flags and ACK != 0) ackNo else 0, seq + dataLen + (if (flags and (SYN or FIN) != 0) 1 else 0), RST or ACK, null, 0, 0)
            }
            return
        }
        f.activeAt = now()
        if (!f.established) return                       // SYN repeats while the phone connects
        f.cWindow = win
        if (flags and ACK != 0) {
            val adv = ackNo - f.acked
            val maxAdv = f.sent - f.acked
            if (adv in 1..maxAdv) {
                f.out.drop(minOf(adv, f.out.size))
                f.acked = ackNo; f.progressAt = now()
                if (f.finSent && ackNo == f.sent) f.finAcked = true
            }
        }
        var needAck = false
        if (dataLen > 0) {
            if (seq == f.cNext) {
                var off = dataOff
                while (off < dataOff + dataLen) {
                    val n = minOf(Mux.MAX_DATA, dataOff + dataLen - off)
                    toPhone(Mux.frame(Mux.DATA, f.id, p, off, n)); off += n
                }
                f.cNext += dataLen
            }
            needAck = true                                // in order: ack; out of order: duplicate ack
        }
        if (flags and FIN != 0 && seq + dataLen == f.cNext && !f.clientFin) {
            f.cNext += 1; f.clientFin = true; needAck = true
            toPhone(Mux.frame(Mux.SHUT, f.id))
        }
        if (needAck) ack(f)
        pump(f)
        if (f.clientFin && f.finAcked) remove(f)
    }

    // ------------------------------------------------------------------ from the phone
    @Synchronized
    fun fromPhone(b: ByteArray) {
        if (b.size < 3) return
        val id = Mux.id(b)
        when (Mux.op(b)) {
            Mux.DNS_R -> dns.remove(id)?.let { a -> udpOut(a.sIp, 53, a.cIp, a.cPort, b, 3, b.size - 3) }
            Mux.OPEN_OK -> byId[id]?.let { f ->
                if (f.established) return
                f.established = true; f.progressAt = now()
                segment(f.cIp, f.cPort, f.sIp, f.sPort, f.isn, f.cNext, SYN or ACK, null, 0, 0, mssOption = true)
            }
            Mux.FAIL -> byId[id]?.let { f -> segment(f.cIp, f.cPort, f.sIp, f.sPort, 0, f.cNext, RST or ACK, null, 0, 0); remove(f) }
            Mux.DATA -> byId[id]?.let { f -> f.out.add(Mux.body(b)); f.activeAt = now(); pump(f) }
            Mux.CLOSE -> byId[id]?.let { f -> f.remoteClosed = true; pump(f) }
        }
    }

    private fun pump(f: Flow) {
        if (!f.established) return
        val dataEnd = f.acked + f.out.size
        while (!f.finSent) {
            val inFlight = f.sent - f.acked
            val room = minOf(f.cWindow, 65535) - inFlight
            val unsent = dataEnd - f.sent
            if (unsent <= 0 || room <= 0) break
            val n = minOf(MSS, unsent, room)
            val at = f.out.start + (f.sent - f.acked)
            segment(f.cIp, f.cPort, f.sIp, f.sPort, f.sent, f.cNext, ACK or PSH, f.out.buf, at, n)
            f.sent += n
        }
        if (f.remoteClosed && !f.finSent && f.sent == dataEnd) {
            segment(f.cIp, f.cPort, f.sIp, f.sPort, f.sent, f.cNext, FIN or ACK, null, 0, 0)
            f.sent += 1; f.finSent = true
        }
    }

    private fun ack(f: Flow) = segment(f.cIp, f.cPort, f.sIp, f.sPort, f.sent, f.cNext, ACK, null, 0, 0)

    private fun remove(f: Flow) { flows.remove(key(f.cPort, f.sIp, f.sPort)); byId.remove(f.id) }

    /** Once a second: resend after 1.5 s without progress, end dead flows, forget old DNS questions. */
    @Synchronized
    fun tick() {
        val t = now()
        for (f in flows.values.toList()) {
            if (!f.established && t - f.createdAt > 15_000) { segment(f.cIp, f.cPort, f.sIp, f.sPort, 0, f.cNext, RST or ACK, null, 0, 0); toPhone(Mux.frame(Mux.CLOSE, f.id)); remove(f); continue }
            if (t - f.activeAt > 10 * 60_000) { segment(f.cIp, f.cPort, f.sIp, f.sPort, f.sent, f.cNext, RST or ACK, null, 0, 0); toPhone(Mux.frame(Mux.CLOSE, f.id)); remove(f); continue }
            if (f.established && f.sent != f.acked && t - f.progressAt > 1500) {
                f.sent = f.acked; if (f.finSent && !f.finAcked) f.finSent = false
                f.progressAt = t
                pump(f)
            }
        }
        dns.entries.removeIf { t - it.value.at > 10_000 }
    }

    /** Bridge lost: reset every connection so the apps notice at once. */
    @Synchronized
    fun reset() {
        for (f in flows.values) segment(f.cIp, f.cPort, f.sIp, f.sPort, f.sent, f.cNext, RST or ACK, null, 0, 0)
        flows.clear(); byId.clear(); dns.clear()
    }

    // ------------------------------------------------------------------ packet building
    private fun segment(cIp: ByteArray, cPort: Int, sIp: ByteArray, sPort: Int, seq: Int, ackNo: Int, flags: Int, data: ByteArray?, off: Int, len: Int, mssOption: Boolean = false) {
        val opt = if (mssOption) 4 else 0
        val th = 20 + opt
        val total = 20 + th + len
        val b = ByteArray(total)
        ipHeader(b, total, 6, sIp, cIp)
        val o = 20
        put16(b, o, sPort); put16(b, o + 2, cPort)
        put32(b, o + 4, seq); put32(b, o + 8, ackNo)
        b[o + 12] = ((th / 4) shl 4).toByte(); b[o + 13] = flags.toByte()
        put16(b, o + 14, MY_WINDOW)
        if (mssOption) { b[o + 20] = 2; b[o + 21] = 4; put16(b, o + 22, MSS) }
        if (len > 0) System.arraycopy(data!!, off, b, o + th, len)
        put16(b, o + 16, checksum(b, o, th + len, sIp, cIp, 6))
        toTun(b)
    }

    private fun udpOut(sIp: ByteArray, sPort: Int, cIp: ByteArray, cPort: Int, data: ByteArray, off: Int, len: Int) {
        val total = 28 + len
        val b = ByteArray(total)
        ipHeader(b, total, 17, sIp, cIp)
        put16(b, 20, sPort); put16(b, 22, cPort); put16(b, 24, 8 + len)
        System.arraycopy(data, off, b, 28, len)
        put16(b, 26, checksum(b, 20, 8 + len, sIp, cIp, 17).let { if (it == 0) 0xffff else it })
        toTun(b)
    }

    private fun ipHeader(b: ByteArray, total: Int, proto: Int, src: ByteArray, dst: ByteArray) {
        b[0] = 0x45; put16(b, 2, total); put16(b, 4, ipId++ and 0xffff); b[6] = 0x40   // don't fragment
        b[8] = 64; b[9] = proto.toByte()
        System.arraycopy(src, 0, b, 12, 4); System.arraycopy(dst, 0, b, 16, 4)
        put16(b, 10, sum(b, 0, 20, 0).inv() and 0xffff)
    }

    private fun checksum(b: ByteArray, o: Int, len: Int, src: ByteArray, dst: ByteArray, proto: Int): Int {
        var s = 0L
        s += u16(src, 0) + u16(src, 2) + u16(dst, 0) + u16(dst, 2) + proto + len
        return (sum(b, o, len, s).inv()) and 0xffff
    }

    private fun sum(b: ByteArray, o: Int, len: Int, start: Long): Int {
        var s = start
        var i = 0
        while (i + 1 < len) { s += u16(b, o + i); i += 2 }
        if (i < len) s += (b[o + i].toInt() and 255) shl 8
        while (s ushr 16 != 0L) s = (s and 0xffff) + (s ushr 16)
        return s.toInt()
    }

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 255) shl 8) or (b[o + 1].toInt() and 255)
    private fun int(b: ByteArray, o: Int) = (u16(b, o) shl 16) or u16(b, o + 2)
    private fun put16(b: ByteArray, o: Int, v: Int) { b[o] = (v ushr 8).toByte(); b[o + 1] = v.toByte() }
    private fun put32(b: ByteArray, o: Int, v: Int) { put16(b, o, v ushr 16); put16(b, o + 2, v) }
}
