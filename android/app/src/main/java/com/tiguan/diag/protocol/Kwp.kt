package com.tiguan.diag.protocol

import java.util.Locale

class KwpException(message: String, val nrc: Int? = null) : Exception(message)

/** Службы KWP2000 (ISO 14230-3) поверх канала TP2.0: коды, стирание, сессия. */
object Kwp {
    private val NRC_TEXT = mapOf(
        0x10 to "общий отказ",
        0x11 to "служба не поддерживается",
        0x12 to "подфункция не поддерживается",
        0x13 to "неверная длина запроса",
        0x21 to "блок занят, нужен повтор",
        0x22 to "условия не выполнены",
        0x31 to "запрос вне диапазона",
        0x33 to "требуется доступ по паролю",
        0x78 to "ответ будет позже",
    )

    private fun negative(answer: ByteArray): KwpException {
        val nrc = if (answer.size > 2) u8(answer[2]) else null
        val text = when {
            nrc == null -> "нет кода"
            NRC_TEXT.containsKey(nrc) -> NRC_TEXT.getValue(nrc)
            else -> "код 0x%02X".format(Locale.ROOT, nrc)
        }
        return KwpException("блок отказал: $text", nrc)
    }

    /** VAG-сессия KWP2000 (0x10 0x89): некоторые блоки без неё не стирают коды. */
    fun startSession(channel: Tp20Channel, level: Int = 0x89): Boolean {
        val answer = channel.request(byteArrayOf(0x10, level.toByte()))
        return answer.isNotEmpty() && u8(answer[0]) == 0x50
    }

    /** Чтение кодов: 18 02 FF 00 -> 58 <кол-во> [код(2) статус(1)]... */
    fun readDtcs(channel: Tp20Channel): Pair<List<Pair<Int, Int>>, Int> {
        fun attempt(): Pair<List<Pair<Int, Int>>, Int> {
            val answer = channel.request(byteArrayOf(0x18, 0x02, 0xFF.toByte(), 0x00))
            if (answer.isEmpty()) throw KwpException("пустой ответ")
            if (u8(answer[0]) == 0x7F) throw negative(answer)
            if (u8(answer[0]) != 0x58) {
                throw KwpException("неожиданный ответ 0x%02X".format(Locale.ROOT, u8(answer[0])))
            }
            val count = if (answer.size > 1) u8(answer[1]) else 0
            val body = answer.copyOfRange(2, answer.size)
            val records = ArrayList<Pair<Int, Int>>()
            val limit = minOf(body.size - 2, count * 3)
            var offset = 0
            while (offset < limit) {
                val code = (u8(body[offset]) shl 8) or u8(body[offset + 1])
                records.add(code to u8(body[offset + 2]))
                offset += 3
            }
            return records to count
        }
        return try {
            attempt()
        } catch (first: KwpException) {
            if (first.nrc == null) throw first
            if (startSession(channel)) attempt() else throw first
        }
    }

    /** Стирание кодов: 14 FF 00 -> 54. Если блок требует сессию — открываем и повторяем. */
    fun clearDtcs(channel: Tp20Channel): Boolean {
        fun attempt() {
            val answer = channel.request(byteArrayOf(0x14, 0xFF.toByte(), 0x00))
            if (answer.isNotEmpty() && u8(answer[0]) == 0x54) return
            if (answer.isNotEmpty() && u8(answer[0]) == 0x7F) throw negative(answer)
            val hex = if (answer.isNotEmpty()) answer.hexSpaced() else "пусто"
            throw KwpException("неожиданный ответ на стирание: $hex")
        }
        try {
            attempt()
        } catch (first: KwpException) {
            if (first.nrc == null) throw first
            if (startSession(channel)) attempt() else throw first
        }
        return true
    }
}