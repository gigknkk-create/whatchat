package com.example.crypto

/**
 * Pure-Kotlin RFC 8259 JSON codec for encrypted vault state and E2EE payload serialization.
 * Avoids Android framework org.json runtime stub limitations so cryptographic protocol
 * serialization runs identically on Android devices and JVM unit tests with zero extra APK bloat.
 */
class VaultJsonObject(raw: String? = null) {
    private val map = LinkedHashMap<String, Any?>()

    init {
        if (raw != null) {
            val parsed = VaultJsonParser(raw).parseValue()
            require(parsed is VaultJsonObject) { "Expected JSON object" }
            map.putAll(parsed.map)
        }
    }

    fun put(key: String, value: Any?): VaultJsonObject {
        map[key] = value
        return this
    }

    fun has(key: String): Boolean = map.containsKey(key)

    fun remove(key: String): Any? = map.remove(key)

    fun keys(): Iterator<String> = map.keys.toList().iterator()

    fun getString(key: String): String =
        map[key]?.toString() ?: throw NoSuchElementException("Missing key: $key")

    fun optString(key: String, fallback: String = ""): String =
        map[key]?.toString() ?: fallback

    fun getInt(key: String): Int {
        val v = map[key] ?: throw NoSuchElementException("Missing key: $key")
        return when (v) {
            is Number -> v.toInt()
            is String -> v.toInt()
            else -> throw IllegalArgumentException("Not an int for $key")
        }
    }

    fun optInt(key: String, fallback: Int = 0): Int {
        val v = map[key] ?: return fallback
        return when (v) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: fallback
            else -> fallback
        }
    }

    fun getLong(key: String): Long {
        val v = map[key] ?: throw NoSuchElementException("Missing key: $key")
        return when (v) {
            is Number -> v.toLong()
            is String -> v.toLong()
            else -> throw IllegalArgumentException("Not a long for $key")
        }
    }

    fun optLong(key: String, fallback: Long = 0L): Long {
        val v = map[key] ?: return fallback
        return when (v) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: fallback
            else -> fallback
        }
    }

    fun optBoolean(key: String, fallback: Boolean = false): Boolean {
        val v = map[key] ?: return fallback
        return when (v) {
            is Boolean -> v
            is String -> v.equals("true", ignoreCase = true)
            else -> fallback
        }
    }

    fun getJSONObject(key: String): VaultJsonObject =
        map[key] as? VaultJsonObject ?: throw NoSuchElementException("Missing JSONObject: $key")

    fun optJSONObject(key: String): VaultJsonObject? = map[key] as? VaultJsonObject

    fun optJSONArray(key: String): VaultJsonArray? = map[key] as? VaultJsonArray

    override fun toString(): String {
        val sb = StringBuilder()
        appendJson(sb, this)
        return sb.toString()
    }

    internal fun entries(): Set<Map.Entry<String, Any?>> = map.entries
}

class VaultJsonArray {
    private val list = ArrayList<Any?>()

    fun put(value: Any?): VaultJsonArray {
        list.add(value)
        return this
    }

    fun length(): Int = list.size

    fun getString(index: Int): String =
        list[index]?.toString() ?: throw IndexOutOfBoundsException("Null at $index")

    fun optJSONObject(index: Int): VaultJsonObject? =
        list.getOrNull(index) as? VaultJsonObject

    internal fun items(): List<Any?> = list

    override fun toString(): String {
        val sb = StringBuilder()
        appendJson(sb, this)
        return sb.toString()
    }
}

private fun appendJson(sb: StringBuilder, value: Any?) {
    when (value) {
        null -> sb.append("null")
        is Boolean -> sb.append(if (value) "true" else "false")
        is Number -> sb.append(value.toString())
        is String -> appendEscapedString(sb, value)
        is VaultJsonObject -> {
            sb.append('{')
            var first = true
            for ((k, v) in value.entries()) {
                if (!first) sb.append(',')
                first = false
                appendEscapedString(sb, k)
                sb.append(':')
                appendJson(sb, v)
            }
            sb.append('}')
        }
        is VaultJsonArray -> {
            sb.append('[')
            val items = value.items()
            for (i in items.indices) {
                if (i > 0) sb.append(',')
                appendJson(sb, items[i])
            }
            sb.append(']')
        }
        else -> appendEscapedString(sb, value.toString())
    }
}

private fun appendEscapedString(sb: StringBuilder, str: String) {
    sb.append('"')
    for (ch in str) {
        when (ch) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '\b' -> sb.append("\\b")
            '\u000C' -> sb.append("\\f")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> {
                if (ch.code < 0x20) {
                    sb.append(String.format("\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
    }
    sb.append('"')
}

private class VaultJsonParser(private val input: String) {
    private var pos = 0

    fun parseValue(): Any? {
        skipWhitespace()
        if (pos >= input.length) throw IllegalArgumentException("Unexpected end of JSON")
        return when (input[pos]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> parseLiteral("true", true)
            'f' -> parseLiteral("false", false)
            'n' -> parseLiteral("null", null)
            '-', in '0'..'9' -> parseNumber()
            else -> throw IllegalArgumentException("Unexpected char '${input[pos]}' at $pos")
        }
    }

    private fun parseObject(): VaultJsonObject {
        expect('{')
        val obj = VaultJsonObject()
        skipWhitespace()
        if (peek() == '}') {
            pos++
            return obj
        }
        while (true) {
            skipWhitespace()
            val key = parseString()
            skipWhitespace()
            expect(':')
            val value = parseValue()
            obj.put(key, value)
            skipWhitespace()
            when (peek()) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return obj
                }
                else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
            }
        }
    }

    private fun parseArray(): VaultJsonArray {
        expect('[')
        val arr = VaultJsonArray()
        skipWhitespace()
        if (peek() == ']') {
            pos++
            return arr
        }
        while (true) {
            arr.put(parseValue())
            skipWhitespace()
            when (peek()) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return arr
                }
                else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
            }
        }
    }

    private fun parseString(): String {
        expect('"')
        val sb = StringBuilder()
        while (pos < input.length) {
            val ch = input[pos++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= input.length) throw IllegalArgumentException("Unterminated escape")
                    when (val esc = input[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > input.length) throw IllegalArgumentException("Invalid unicode escape")
                            val hex = input.substring(pos, pos + 4)
                            sb.append(hex.toInt(16).toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                    }
                }
                else -> sb.append(ch)
            }
        }
        throw IllegalArgumentException("Unterminated string")
    }

    private fun parseNumber(): Number {
        val start = pos
        if (peek() == '-') pos++
        while (pos < input.length && input[pos] in '0'..'9') pos++
        var isFloat = false
        if (pos < input.length && input[pos] == '.') {
            isFloat = true
            pos++
            while (pos < input.length && input[pos] in '0'..'9') pos++
        }
        if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
            isFloat = true
            pos++
            if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
            while (pos < input.length && input[pos] in '0'..'9') pos++
        }
        val raw = input.substring(start, pos)
        return if (isFloat) raw.toDouble() else raw.toLong()
    }

    private fun parseLiteral(literal: String, value: Any?): Any? {
        if (input.startsWith(literal, pos)) {
            pos += literal.length
            return value
        }
        throw IllegalArgumentException("Expected '$literal' at $pos")
    }

    private fun expect(expected: Char) {
        if (pos >= input.length || input[pos] != expected) {
            throw IllegalArgumentException("Expected '$expected' at $pos")
        }
        pos++
    }

    private fun peek(): Char? = if (pos < input.length) input[pos] else null

    private fun skipWhitespace() {
        while (pos < input.length && input[pos] in charArrayOf(' ', '\t', '\r', '\n')) {
            pos++
        }
    }
}
