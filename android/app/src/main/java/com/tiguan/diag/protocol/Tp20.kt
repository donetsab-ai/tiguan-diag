package com.tiguan.diag.protocol

import java.io.ByteArrayOutputStream
import java.util.Locale

class Tp20Exception(message: String) : Exception(message)

/** Канал VAG TP 2.0 поверх сырых CAN-кадров ELM327 (диагностика PQ35: Tiguan 5N и др.). */
object Tp20 {
    const val SETUP_ID = 0x200
    const val TESTER_RX = 0x300
    val PARAMS = byteArrayOf(0xA0.toByte(), 0x0F, 0x8A.toByte(), 0xFF.toByte(), 0x4A, 0xFF.toByte())

    fun timingMs(byte: Int): Double {
        val v = byte and 0xFF
        val units = doubleArrayOf(0.1, 1.0, 10.0, 100.0)[(v shr 6) and 0x03]
        return units * (v and 0x3F)
    }

    /** KWP-сообщение -> список (op, chunk) по 7 байт; последний кадр блока просит ACK. */
    fun splitMessage(payload: ByteArray, blockSize: Int): List<Pair<Int, ByteArray>> {
        val body = ByteArray(2 + payload.size)
        body[0] = ((payload.size shr 8) and 0xFF).toByte()
        body[1] = (payload.size and 0xFF).toByte()
        System.arraycopy(payload, 0, body, 2, payload.size)
        val chunks = ArrayList<ByteArray>()
        var i = 0
        while (i < body.size) {
            val end = minOf(i + 7, body.size)
            chunks.add(body.copyOfRange(i, end))
            i = end
        }
        val frames = ArrayList<Pair<Int, ByteArray>>()
        for ((index, chunk) in chunks.withIndex()) {
            val last = index == chunks.size - 1
            val blockEnd = (index + 1) % blockSize == 0
            frames.add((if (last || blockEnd) 1 else 0) to chunk)
        }
        return frames
    }
}

/** Один канал TP2.0 до блока с логическим адресом dest (0x01 — двигатель, 0x17 — приборка...). */
class Tp20Channel(
    private val elm: Elm327,
    val dest: Int,
    private val setupMs: Int = 100,
    private val maxPolls: Int = 40,
) {
    var dataMs: Int = 100
        private set
    private var txId: Int? = null
    private var rxId: Int? = null
    private var blockSize: Int = 15
    private var txSeq: Int = 0
    private var rxSeq: Int = 0
    private val backlog = ArrayList<CanFrame>()
    private var last: Long = 0L
    private var closed: Boolean = true

    fun open(): Tp20Channel {
        val setup = byteArrayOf(dest.toByte(), 0xC0.toByte(), 0x00, 0x10, 0x00, 0x03, 0x01)
        val frames = elm.rawSend(Tp20.SETUP_ID, setup, setupMs, Tp20.SETUP_ID + dest)
        var answer: ByteArray? = null
        var refused: ByteArray? = null
        for (f in frames) {
            if (f.id != Tp20.SETUP_ID + dest || f.data.size < 7) continue
            when (u8(f.data[1])) {
                0xD0 -> {
                    answer = f.data
                    break
                }
                in 0xD6..0xD8 -> refused = f.data
            }
        }
        if (answer == null) {
            if (refused != null) {
                throw Tp20Exception("блок 0x%02X отклонил канал (%s)".format(Locale.ROOT, dest, refused.hexSpaced()))
            }
            throw Tp20Exception("блок не ответил на запрос канала")
        }
        val rx = u8(answer[2]) or ((u8(answer[3]) and 0x0F) shl 8)
        val tx = u8(answer[4]) or ((u8(answer[5]) and 0x0F) shl 8)
        if (rx != Tp20.TESTER_RX || (u8(answer[3]) and 0xF0) != 0 || (u8(answer[5]) and 0xF0) != 0) {
            throw Tp20Exception("неожиданные идентификаторы канала: ${answer.hexSpaced()}")
        }
        rxId = rx
        txId = tx
        txSeq = 0
        rxSeq = 0
        backlog.clear()
        closed = false

        val paramsFrames = elm.rawSend(tx, Tp20.PARAMS, setupMs, Tp20.TESTER_RX)
        val a1 = paramsFrames.firstOrNull {
            it.id == Tp20.TESTER_RX && it.data.isNotEmpty() && u8(it.data[0]) == 0xA1 && it.data.size >= 6
        }?.data
        if (a1 == null) {
            try {
                close()
            } catch (_: Tp20Exception) {
            }
            throw Tp20Exception("блок не принял параметры канала")
        }
        blockSize = u8(a1[1]).coerceIn(1, 0x0F)
        val t1 = if (u8(a1[2]) != 0xFF) Tp20.timingMs(u8(a1[2])) else 0.0
        dataMs = if (t1 > 0.0) Math.round(maxOf(60.0, minOf(150.0, t1 * 0.7))).toInt() else 100
        last = System.nanoTime()
        return this
    }

    fun close() {
        if (closed || txId == null) return
        val tx = txId!!
        closed = true
        txId = null
        try {
            elm.rawSend(tx, byteArrayOf(0xA8.toByte()), 60, Tp20.TESTER_RX)
        } catch (_: Exception) {
        }
    }

    private fun send(frame: ByteArray, timeoutMs: Int = 0): List<CanFrame> {
        last = System.nanoTime()
        return elm.rawSend(txId!!, frame, if (timeoutMs > 0) timeoutMs else dataMs, rxId)
    }

    private fun keepalive() {
        if (closed) throw Tp20Exception("канал закрыт")
        if ((System.nanoTime() - last) / 1_000_000 < 500) return
        for (f in send(byteArrayOf(0xA3.toByte()))) {
            if (f.data.isEmpty()) continue
            val b0 = u8(f.data[0])
            if (b0 == 0xA8) {
                closed = true
                throw Tp20Exception("блок закрыл канал")
            }
            if ((b0 ushr 4) in 0..3) backlog.add(f)
        }
    }

    /** Отправить KWP-сообщение и вернуть ответ блока (целиком, без «response pending»). */
    fun request(payload: ByteArray): ByteArray {
        if (closed) throw Tp20Exception("канал закрыт")
        keepalive()
        val frames = Tp20.splitMessage(payload, blockSize)
        val received = ArrayList<CanFrame>()
        var i = 0
        while (i < frames.size) {
            var j = i
            while (j < frames.size - 1 && frames[j].first != 1) j++
            received.addAll(transmitBlock(frames.subList(i, j + 1)))
            i = j + 1
        }
        var message = receive(received)
        var guard = 0
        while (guard < 30) {
            if (message.size >= 3 && u8(message[0]) == 0x7F && u8(message[2]) == 0x78) {
                message = receive(ArrayList())
                guard++
            } else {
                break
            }
        }
        return message
    }

    private fun transmitBlock(block: List<Pair<Int, ByteArray>>): List<CanFrame> {
        val start = txSeq
        for (attempt in 0 until 3) {
            val got = ArrayList<CanFrame>()
            for ((k, pair) in block.withIndex()) {
                val (op, chunk) = pair
                val frame = ByteArray(1 + chunk.size)
                frame[0] = (((op shl 4) or ((start + k) and 0x0F)) and 0xFF).toByte()
                System.arraycopy(chunk, 0, frame, 1, chunk.size)
                got.addAll(send(frame))
            }
            txSeq = (start + block.size) and 0x0F
            var acked = false
            val extra = ArrayList<CanFrame>()

            fun eat(frames: List<CanFrame>) {
                for (f in frames) {
                    if (f.data.isEmpty()) continue
                    val b0 = u8(f.data[0])
                    if (b0 == 0xA8) {
                        closed = true
                        throw Tp20Exception("блок закрыл канал")
                    }
                    val top = b0 ushr 4
                    if (top == 0xB || top == 0x9) {
                        if ((b0 and 0x0F) == txSeq) acked = true
                    } else if (top in 0..3) {
                        extra.add(f)
                    }
                }
            }

            eat(got)
            if (!acked && extra.isEmpty()) {
                for (poll in 0 until 3) {
                    eat(send(byteArrayOf(0xA3.toByte())))
                    if (acked || extra.isNotEmpty()) break
                }
            }
            if (acked || extra.isNotEmpty()) return extra
        }
        throw Tp20Exception("блок не подтвердил приём запроса (нет ACK)")
    }

    private fun receive(frames: List<CanFrame>): ByteArray {
        val data = ByteArrayOutputStream()
        var length: Int? = null
        val pending = ArrayList<CanFrame>()
        pending.addAll(backlog)
        pending.addAll(frames)
        backlog.clear()
        var polls = 0
        while (true) {
            while (pending.isNotEmpty()) {
                val frame = pending.removeAt(0)
                val d = frame.data
                if (d.isEmpty()) continue
                val b0 = u8(d[0])
                val top = b0 ushr 4
                if (b0 == 0xA8) {
                    closed = true
                    throw Tp20Exception("блок закрыл канал")
                }
                if (top == 0xB || top == 0x9 || b0 == 0xA0 || b0 == 0xA1 || b0 == 0xA3) continue
                if (top > 3) continue
                val seq = b0 and 0x0F
                if (seq != rxSeq) {
                    if (seq == ((rxSeq - 1) and 0x0F)) {
                        // блок повторил кадр, не дождавшись ACK — подтверждаем ещё раз
                        if ((top and 0x2) == 0) pending.addAll(send(byteArrayOf((0xB0 or rxSeq).toByte())))
                        continue
                    }
                    throw Tp20Exception("сбой последовательности кадров ответа")
                }
                rxSeq = (rxSeq + 1) and 0x0F
                var chunk = d.copyOfRange(1, d.size)
                if (length == null) {
                    if (chunk.size < 2) throw Tp20Exception("короткий первый кадр ответа")
                    length = (((u8(chunk[0]) shl 8) or u8(chunk[1])) and 0x7FFF)
                    chunk = chunk.copyOfRange(2, chunk.size)
                }
                data.write(chunk)
                if ((top and 0x2) == 0) pending.addAll(send(byteArrayOf((0xB0 or rxSeq).toByte())))
                if ((top and 0x1) != 0) {
                    val len = length
                    if (len == null || data.size() < len) throw Tp20Exception("ответ оборван")
                    backlog.addAll(pending)
                    val all = data.toByteArray()
                    return all.copyOf(len)
                }
            }
            polls++
            if (polls > maxPolls) throw Tp20Exception("блок не прислал ответ")
            pending.addAll(send(byteArrayOf(0xA3.toByte())))
        }
    }
}