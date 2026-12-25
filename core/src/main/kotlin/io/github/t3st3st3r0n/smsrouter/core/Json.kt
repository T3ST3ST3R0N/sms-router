package io.github.t3st3st3r0n.smsrouter.core

/** The text is not valid JSON. The message never quotes the text, because it can be private. */
class JsonException(message: String, val position: Int) : Exception("$message at position $position")

/**
 * A small strict JSON codec.
 *
 * Objects are [LinkedHashMap] with keys in their original order, arrays are [List], integers are [Long]
 * and other numbers are [Double]. An integer too large for a [Long] becomes the nearest [Double], and `-0`
 * becomes 0.
 *
 * An object that repeats a key is refused: programs disagree on which value counts, so a text could show one thing
 * to one program and mean another here.
 */
object Json {
    private const val MAX_DEPTH = 32

    /** Throws [JsonException] if [s] is not exactly one JSON value, or is nested too deeply. */
    fun parse(s: String): Any? = Parser(s).document()

    /** Throws [IllegalArgumentException] if [v] has a type JSON cannot hold, or is nested too deeply. */
    fun write(v: Any?): String = StringBuilder().also { writeValue(it, v, 0) }.toString()

    private fun writeValue(out: StringBuilder, v: Any?, depth: Int) {
        when (v) {
            null, is Boolean, is Int, is Long -> out.append(v)
            is Double -> {
                require(v.isFinite()) { "JSON cannot hold NaN or infinity" }
                out.append(v)
            }
            is String -> writeString(out, v)
            is Map<*, *> -> {
                require(depth < MAX_DEPTH) { "Nested too deeply" }
                out.append('{')
                var first = true
                for ((key, value) in v) {
                    require(key is String) { "JSON keys must be strings" }
                    if (!first) out.append(',')
                    first = false
                    writeString(out, key)
                    out.append(':')
                    writeValue(out, value, depth + 1)
                }
                out.append('}')
            }
            is List<*> -> {
                require(depth < MAX_DEPTH) { "Nested too deeply" }
                out.append('[')
                v.forEachIndexed { i, item ->
                    if (i > 0) out.append(',')
                    writeValue(out, item, depth + 1)
                }
                out.append(']')
            }
            else -> throw IllegalArgumentException("JSON cannot hold ${v.javaClass.name}")
        }
    }

    private fun writeString(out: StringBuilder, s: String) {
        out.append('"')
        for ((i, c) in s.withIndex()) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' || isLoneSurrogate(s, i) -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    /** UTF-8 cannot encode half of a surrogate pair, so it would be lost if sent as is. */
    private fun isLoneSurrogate(s: String, i: Int): Boolean = when {
        s[i].isHighSurrogate() -> i + 1 == s.length || !s[i + 1].isLowSurrogate()
        s[i].isLowSurrogate() -> i == 0 || !s[i - 1].isHighSurrogate()
        else -> false
    }

    private class Parser(private val s: String) {
        private var pos = 0

        fun document(): Any? {
            val v = value(0)
            skipSpace()
            if (pos < s.length) fail("Unexpected text after the value")
            return v
        }

        /** Reads a value and the space before it. [depth] is the number of containers around it. */
        private fun value(depth: Int): Any? {
            skipSpace()
            return when (peek()) {
                '{' -> obj(depth)
                '[' -> array(depth)
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                '-', in '0'..'9' -> number()
                else -> fail("Expected a value")
            }
        }

        private fun obj(depth: Int): Map<String, Any?> {
            open(depth)
            val map = LinkedHashMap<String, Any?>()
            skipSpace()
            if (take('}')) return map
            do {
                skipSpace()
                if (peek() != '"') fail("Expected a key")
                val key = string()
                if (key in map) fail("Repeated key")
                skipSpace()
                if (!take(':')) fail("Expected a colon")
                map[key] = value(depth + 1)
                skipSpace()
            } while (take(','))
            if (!take('}')) fail("Expected a comma or closing brace")
            return map
        }

        private fun array(depth: Int): List<Any?> {
            open(depth)
            val list = ArrayList<Any?>()
            skipSpace()
            if (take(']')) return list
            do {
                list.add(value(depth + 1))
                skipSpace()
            } while (take(','))
            if (!take(']')) fail("Expected a comma or closing bracket")
            return list
        }

        private fun open(depth: Int) {
            if (depth == MAX_DEPTH) fail("Nested too deeply")
            pos++
        }

        private fun string(): String {
            pos++
            val out = StringBuilder()
            while (true) {
                val c = peek() ?: fail("Unfinished string")
                if (c < ' ') fail("Unescaped control character")
                pos++
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> out.append(escape())
                    else -> out.append(c)
                }
            }
        }

        private fun escape(): Char {
            val c = when (peek()) {
                '"' -> '"'
                '\\' -> '\\'
                '/' -> '/'
                'b' -> '\b'
                'f' -> '\u000c'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    pos++
                    return unicode()
                }
                else -> fail("Bad escape")
            }
            pos++
            return c
        }

        private fun unicode(): Char {
            var code = 0
            repeat(4) {
                val digit = when (val c = peek()) {
                    in '0'..'9' -> c!! - '0'
                    in 'a'..'f' -> c!! - 'a' + 10
                    in 'A'..'F' -> c!! - 'A' + 10
                    else -> fail("Bad unicode escape")
                }
                code = code * 16 + digit
                pos++
            }
            return code.toChar()
        }

        private fun number(): Any {
            val start = pos
            take('-')
            if (!take('0')) digits()
            var whole = true
            if (take('.')) {
                whole = false
                digits()
            }
            if (take('e') || take('E')) {
                whole = false
                if (!take('+')) take('-')
                digits()
            }
            val text = s.substring(start, pos)
            if (whole) text.toLongOrNull()?.let { return it }
            val number = text.toDouble()
            if (!number.isFinite()) fail("Number out of range")
            return number
        }

        // Only ASCII digits: Char.isDigit also accepts Persian ones.
        private fun digits() {
            val start = pos
            while (pos < s.length && s[pos] in '0'..'9') pos++
            if (pos == start) fail("Expected a digit")
        }

        private fun <T> word(word: String, v: T): T {
            if (!s.startsWith(word, pos)) fail("Expected a value")
            pos += word.length
            return v
        }

        private fun skipSpace() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\n' || s[pos] == '\r')) pos++
        }

        private fun peek(): Char? = s.getOrNull(pos)

        private fun take(c: Char): Boolean {
            if (peek() != c) return false
            pos++
            return true
        }

        private fun fail(message: String): Nothing = throw JsonException(message, pos)
    }
}
