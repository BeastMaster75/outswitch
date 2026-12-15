package com.outswitch.crypto

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

object CanonicalJson {
    private const val HEX_DIGITS = "0123456789abcdef"

    private val CODE_POINT_ORDER = Comparator<String> { a, b ->
        val lenA = a.length
        val lenB = b.length
        var i = 0
        var j = 0
        while (i < lenA && j < lenB) {
            val cpA = a.codePointAt(i)
            val cpB = b.codePointAt(j)
            if (cpA != cpB) return@Comparator cpA.compareTo(cpB)
            i += Character.charCount(cpA)
            j += Character.charCount(cpB)
        }
        lenA.compareTo(lenB)
    }

    fun canonicalize(rawJson: String): String =
        canonicalize(Json.parseToJsonElement(rawJson))

    fun canonicalize(element: JsonElement): String =
        StringBuilder().also { writeElement(it, element) }.toString()

    fun policyHash(rawJson: String): String =
        Hashing.sha256Hex(canonicalize(rawJson).toByteArray(Charsets.UTF_8))

    private fun writeElement(sb: StringBuilder, element: JsonElement) {
        when (element) {
            is JsonNull -> sb.append("null")
            is JsonPrimitive -> writePrimitive(sb, element)
            is JsonArray -> {
                sb.append('[')
                for (i in element.indices) {
                    if (i > 0) sb.append(',')
                    writeElement(sb, element[i])
                }
                sb.append(']')
            }
            is JsonObject -> {
                sb.append('{')
                val keys = element.keys.sortedWith(CODE_POINT_ORDER)
                for (i in keys.indices) {
                    if (i > 0) sb.append(',')
                    val key = keys[i]
                    appendEscapedString(sb, key)
                    sb.append(':')
                    writeElement(sb, element.getValue(key))
                }
                sb.append('}')
            }
        }
    }

    private fun writePrimitive(sb: StringBuilder, primitive: JsonPrimitive) {
        if (primitive.isString) {
            appendEscapedString(sb, primitive.content)
            return
        }
        val bool = primitive.booleanOrNull
        if (bool != null) {
            sb.append(if (bool) "true" else "false")
            return
        }
        val content = primitive.content
        require(!content.contains('.') && !content.contains('e') && !content.contains('E')) {
            "Floats are not allowed in canonical JSON: $content"
        }
        val integer = content.toBigIntegerOrNull()
            ?: throw IllegalArgumentException("Non-integer number not allowed: $content")
        sb.append(integer.toString())
    }

    private fun appendEscapedString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u00")
                    sb.append(HEX_DIGITS[(ch.code ushr 4) and 0xF])
                    sb.append(HEX_DIGITS[ch.code and 0xF])
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }
}
