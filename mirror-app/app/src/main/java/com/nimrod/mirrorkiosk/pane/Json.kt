package com.nimrod.mirrorkiosk.pane

/**
 * A small JSON reader for the native pane: text in, plain Kotlin values out (Map<String, Any?>, List<Any?>, String, Double, Boolean,
 * null). Pure Kotlin, so the pane rules that use it are unit-tested on a computer, not only on the mirror (Android's own org.json
 * does nothing in plain unit tests). Numbers are always Double, as in JavaScript, so the ported rules compare the same way.
 */
object Json {
    /** Plain values to JSON text (maps, lists, strings, numbers, booleans, null), for request bodies. */
    fun write(v: Any?): String = when (v) {
        null -> "null"
        is String -> "\"" + v.flatMap { c ->
            when (c) {
                '"' -> listOf('\\', '"'); '\\' -> listOf('\\', '\\'); '\n' -> listOf('\\', 'n'); '\r' -> listOf('\\', 'r'); '\t' -> listOf('\\', 't')
                else -> if (c < ' ') "\\u%04x".format(c.code).toList() else listOf(c)
            }
        }.joinToString("") + "\""
        is Boolean -> v.toString()
        is Double -> if (v == Math.floor(v) && !v.isInfinite() && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        is Number -> v.toString()
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { write(it.key.toString()) + ":" + write(it.value) }
        is List<*> -> v.joinToString(",", "[", "]") { write(it) }
        else -> write(v.toString())
    }

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value()
        p.ws()
        if (p.i != text.length) throw IllegalArgumentException("extra text at " + p.i)
        return v
    }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            if (i >= s.length) throw IllegalArgumentException("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw IllegalArgumentException("unexpected '$c' at $i")
            }
        }
        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("bad word at $i")
            i += word.length
            return v
        }
        fun num(): Double {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            return s.substring(start, i).toDouble()
        }
        fun str(): String {
            i++
            val b = StringBuilder()
            while (true) {
                if (i >= s.length) throw IllegalArgumentException("unterminated string")
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        when (val e = s[i++]) {
                            '"' -> b.append('"'); '\\' -> b.append('\\'); '/' -> b.append('/')
                            'b' -> b.append('\b'); 'f' -> b.append('\u000c'); 'n' -> b.append('\n'); 'r' -> b.append('\r'); 't' -> b.append('\t')
                            'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> throw IllegalArgumentException("bad escape \\$e")
                        }
                    }
                    else -> b.append(c)
                }
            }
        }
        fun arr(): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            ws()
            if (s[i] == ']') { i++; return out }
            while (true) {
                ws(); out.add(value()); ws()
                when (s[i++]) { ',' -> continue; ']' -> return out; else -> throw IllegalArgumentException("expected , or ] at ${i - 1}") }
            }
        }
        fun obj(): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            ws()
            if (s[i] == '}') { i++; return out }
            while (true) {
                ws(); val k = str(); ws()
                if (s[i++] != ':') throw IllegalArgumentException("expected : at ${i - 1}")
                ws(); out[k] = value(); ws()
                when (s[i++]) { ',' -> continue; '}' -> return out; else -> throw IllegalArgumentException("expected , or } at ${i - 1}") }
            }
        }
    }
}

// Small readers for the parsed values, so the rules below read like the JavaScript they were ported from.
@Suppress("UNCHECKED_CAST")
internal fun Any?.obj(): Map<String, Any?> = this as? Map<String, Any?> ?: emptyMap()
internal fun Any?.list(): List<Any?> = this as? List<Any?> ?: emptyList()
internal fun Map<String, Any?>.str(k: String): String? = this[k] as? String
internal fun Map<String, Any?>.num(k: String): Double? = this[k] as? Double
internal fun Map<String, Any?>.bool(k: String): Boolean = this[k] == true

/** JavaScript's String(v) for the values a state or a rule can hold (5.0 prints as "5", like JavaScript). */
internal fun jsString(v: Any?): String = when (v) {
    null -> "null"
    is Double -> if (v == Math.floor(v) && !v.isInfinite() && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    is List<*> -> v.joinToString(",") { jsString(it) }
    else -> v.toString()
}
