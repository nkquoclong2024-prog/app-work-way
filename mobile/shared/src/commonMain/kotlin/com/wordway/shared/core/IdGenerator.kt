package com.wordway.shared.core

import kotlin.random.Random

fun interface IdGenerator {
    fun nextId(): String
}

object RandomUuidGenerator : IdGenerator {
    private val hexChars = "0123456789abcdef".toCharArray()

    override fun nextId(): String {
        val bytes = Random.nextBytes(16)
        // RFC 4122 version 4 UUID bits
        bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x40).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()

        val out = CharArray(36)
        var outIndex = 0
        for (i in bytes.indices) {
            if (i == 4 || i == 6 || i == 8 || i == 10) {
                out[outIndex++] = '-'
            }
            val value = bytes[i].toInt() and 0xff
            out[outIndex++] = hexChars[value ushr 4]
            out[outIndex++] = hexChars[value and 0x0f]
        }
        return out.concatToString()
    }
}
