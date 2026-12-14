package app.neokit.bridge

/**
 * Minimal JSON for the bridge messages (no library: the protocol module stays dependency free and
 * the same file is used in the phone app). Values: null, Boolean, Long/Double, String, List, Map.
 */
object Json {
    fun write(v: Any?): String = StringBuilder().also { w(it, v) }.toString()

    private fun w(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v)
            is Int, is Long -> sb.append(v)
            is Float, is Double -> { val d = (v as Number).toDouble(); require(!d.isNaN() && !d.isInfinite()); sb.append(if (d == Math.floor(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else d.toString()) }
            is String -> str(sb, v)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, x) in v) { if (!first) sb.append(','); first = false; str(sb, k.toString()); sb.append(':'); w(sb, x) }
                sb.append('}')
            }
            is Iterable<*> -> { sb.append('['); var first = true; for (x in v) { if (!first) sb.append(','); first = false; w(sb, x) }; sb.append(']') }
            else -> str(sb, v.toString())
        }
    }

    private fun str(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) when (c) {
            '"' -> sb.append("\\\""); '\\' -> sb.append("\\\\"); '\n' -> sb.append("\\n"); '\r' -> sb.append("\\r"); '\t' -> sb.append("\\t")
            else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
        }
        sb.append('"')
    }

    class ParseError(msg: String) : Exception(msg)

    fun parse(s: String): Any? {
        val p = P(s)
        val v = p.value()
        p.ws()
        if (p.i != s.length) throw ParseError("trailing data at ${p.i}")
        return v
    }

    private class P(val s: String) {
        var i = 0
        var depth = 0
        fun ws() { while (i < s.length && s[i] in " \t\r\n") i++ }
        fun err(m: String): Nothing = throw ParseError("$m at $i")
        fun value(): Any? {
            ws()
            if (i >= s.length) err("end")
            return when (val c = s[i]) {
                '{' -> obj(); '[' -> arr(); '"' -> string()
                't' -> lit("true", true); 'f' -> lit("false", false); 'n' -> lit("null", null)
                else -> if (c == '-' || c.isDigit()) num() else err("unexpected '$c'")
            }
        }
        fun lit(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) err("bad literal"); i += w.length; return v }
        fun num(): Any {
            val st = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            val t = s.substring(st, i)
            return t.toLongOrNull() ?: t.toDoubleOrNull() ?: err("bad number")
        }
        fun string(): String {
            i++
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) err("open string")
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) err("escape")
                        when (val e = s[i++]) {
                            'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t'); 'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                            'u' -> { if (i + 4 > s.length) err("escape"); sb.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: err("escape")); i += 4 }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }
        fun obj(): Map<String, Any?> {
            if (++depth > 32) err("too deep")
            i++
            val m = LinkedHashMap<String, Any?>()
            ws()
            if (i < s.length && s[i] == '}') { i++; depth--; return m }
            while (true) {
                ws(); if (i >= s.length || s[i] != '"') err("key")
                val k = string(); ws()
                if (i >= s.length || s[i] != ':') err("colon"); i++
                m[k] = value(); ws()
                if (i >= s.length) err("end")
                if (s[i] == ',') { i++; continue }
                if (s[i] == '}') { i++; depth--; return m }
                err("comma")
            }
        }
        fun arr(): List<Any?> {
            if (++depth > 32) err("too deep")
            i++
            val l = ArrayList<Any?>()
            ws()
            if (i < s.length && s[i] == ']') { i++; depth--; return l }
            while (true) {
                l += value(); ws()
                if (i >= s.length) err("end")
                if (s[i] == ',') { i++; continue }
                if (s[i] == ']') { i++; depth--; return l }
                err("comma")
            }
        }
    }
}

/** Typed reads from a parsed JSON object. */
fun Map<String, Any?>.num(k: String): Double? = (this[k] as? Number)?.toDouble()
fun Map<String, Any?>.str(k: String): String? = this[k] as? String
@Suppress("UNCHECKED_CAST") fun Map<String, Any?>.obj(k: String): Map<String, Any?>? = this[k] as? Map<String, Any?>
fun Map<String, Any?>.list(k: String): List<Any?>? = this[k] as? List<Any?>
