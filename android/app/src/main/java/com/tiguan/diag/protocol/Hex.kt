package com.tiguan.diag.protocol

private const val HEX_DIGITS = "0123456789ABCDEF"

fun ByteArray.toHex(): String {
    val sb = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        sb.append(HEX_DIGITS[v ushr 4]).append(HEX_DIGITS[v and 0x0F])
    }
    return sb.toString()
}

fun ByteArray.hexSpaced(): String = joinToString(" ") { b ->
    val v = b.toInt() and 0xFF
    "${HEX_DIGITS[v ushr 4]}${HEX_DIGITS[v and 0x0F]}"
}

fun hexToBytes(text: String): ByteArray {
    val clean = text.trim()
    require(clean.length % 2 == 0) { "нечётная длина hex-строки" }
    val out = ByteArray(clean.length / 2)
    for (i in out.indices) {
        out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
    return out
}

fun u8(b: Byte): Int = b.toInt() and 0xFF