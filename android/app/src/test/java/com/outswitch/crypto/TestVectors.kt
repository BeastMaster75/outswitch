package com.outswitch.crypto

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File

internal object TestVectors {
    fun load(): JsonObject {
        val path = System.getProperty("outswitch.testVectorsPath")
            ?: error("System property outswitch.testVectorsPath is not set")
        val file = File(path)
        require(file.isFile) { "Test vectors file not found at $path" }
        return Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
    }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Odd hex length: ${hex.length}" }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
