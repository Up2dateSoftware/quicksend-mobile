package ro.quicksend.sdk

import org.json.JSONObject

/** Writes JSON, with the keys in order; null for what JSON can't hold. */
internal object Json {
    fun write(value: Any?): String? = StringBuilder().let { if (put(it, value)) it.toString() else null }

    fun quoted(value: String): String = StringBuilder().also { text(it, value) }.toString()

    fun read(text: String?): JSONObject? = try {
        if (text.isNullOrEmpty()) null else JSONObject(text)
    } catch (_: Exception) {
        null
    }

    private fun put(out: StringBuilder, value: Any?): Boolean {
        when (value) {
            null -> out.append("null")
            is String -> text(out, value)
            is Boolean, is Int, is Long, is Short, is Byte, is java.math.BigDecimal, is java.math.BigInteger -> out.append(value.toString())
            is Double -> if (value.isNaN() || value.isInfinite()) return false else out.append(value.toString())
            is Float -> if (value.isNaN() || value.isInfinite()) return false else out.append(value.toString())
            is Enum<*> -> text(out, value.name)
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, item) in value.entries.sortedBy { it.key.toString() }) {
                    if (key !is String) return false
                    if (!first) out.append(',')
                    first = false
                    text(out, key)
                    out.append(':')
                    if (!put(out, item)) return false
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                value.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    if (!put(out, item)) return false
                }
                out.append(']')
            }
            is Array<*> -> return put(out, value.asList())
            else -> return false
        }
        return true
    }

    private fun text(out: StringBuilder, value: String) {
        out.append('"')
        for (c in value) {
            when {
                c == '"' || c == '\\' -> out.append('\\').append(c)
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' || c == ' ' || c == ' ' -> out.append(String.format(java.util.Locale.ROOT, "\\u%04x", c.code))
                else -> out.append(c)
            }
        }
        out.append('"')
    }
}
