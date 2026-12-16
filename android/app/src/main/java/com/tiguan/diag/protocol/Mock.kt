package com.tiguan.diag.protocol

import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.sin

const val MOCK_VIN = "WVGZZZ5NZ9W013868"

data class MockModuleDef(val addr: Int, val name: String, val dtcs: List<Pair<Int, Int>>)

/** Блоки виртуального автомобиля: адрес, имя, коды (16-битный код, статус). */
val TIGUAN_MODULES: List<MockModuleDef> = listOf(
    MockModuleDef(0x01, "Двигатель (J623)", emptyList()),
    MockModuleDef(0x02, "АКПП (J217)", emptyList()),
    MockModuleDef(0x03, "ABS / ESP (J104)", emptyList()),
    MockModuleDef(0x08, "Climatronic / отопитель (J255)", emptyList()),
    MockModuleDef(0x09, "Бортовая сеть (J519)", emptyList()),
    MockModuleDef(0x15, "Подушки безопасности (J234)", emptyList()),
    MockModuleDef(0x16, "Рулевое колесо (J527)", emptyList()),
    MockModuleDef(0x17, "Комбинация приборов (J285)", listOf(0x0232 to 0x29)), // 00562: датчик G266, активна
    MockModuleDef(0x19, "Гейтвей (J533)", emptyList()),
    MockModuleDef(0x25, "Иммобилайзер (J334)", emptyList()),
    MockModuleDef(0x2E, "Медиаплеер 3 (J650)", emptyList()),
    MockModuleDef(0x36, "Сиденье водителя (J136)", emptyList()),
    MockModuleDef(0x42, "Дверь водителя (J386)", emptyList()),
    MockModuleDef(0x44, "Усилитель рулевого управления (J500)", emptyList()),
    MockModuleDef(0x46, "Центральная система комфорта (J393)", emptyList()),
    MockModuleDef(0x52, "Дверь переднего пассажира (J387)", emptyList()),
    MockModuleDef(0x53, "Стояночный тормоз (J540)", emptyList()),
    MockModuleDef(0x55, "Корректор фар (J431)", emptyList()),
    MockModuleDef(0x56, "Магнитола (J503)", emptyList()),
    MockModuleDef(0x62, "Дверь задняя левая (J388)", emptyList()),
    MockModuleDef(0x65, "Контроль давления в шинах (J502)", emptyList()),
    MockModuleDef(0x72, "Дверь задняя правая (J389)", emptyList()),
    MockModuleDef(0x76, "Парктроник (J446)", emptyList()),
    MockModuleDef(0x77, "Телефон (J412)", emptyList()),
)

/** Один блок за шлюзом: канал TP2.0 + службы KWP2000. */
class MockModule(val addr: Int, val name: String, dtcs: List<Pair<Int, Int>> = emptyList()) {
    val dtcs = dtcs.toMutableList()
    var txId: Int? = null
        private set
    private var txSeq = 0
    private var rxSeq = 0
    private val rxBuf = ByteArrayOutputStream()
    private var rxLen: Int? = null
    private val pending = ArrayList<ByteArray>()

    fun openChannel(): ByteArray {
        val id = 0x740 + addr
        txId = id
        txSeq = 0
        rxSeq = 0
        rxBuf.reset()
        rxLen = null
        pending.clear()
        val low = id and 0xFF
        val high = (id shr 8) and 0x0F
        return byteArrayOf(0x00, 0xD0.toByte(), 0x00, 0x03, low.toByte(), high.toByte(), 0x01)
    }

    fun close() {
        txId = null
        pending.clear()
    }

    private fun queueResponse(payload: ByteArray) {
        val body = ByteArray(2 + payload.size)
        body[0] = ((payload.size shr 8) and 0xFF).toByte()
        body[1] = (payload.size and 0xFF).toByte()
        System.arraycopy(payload, 0, body, 2, payload.size)
        var i = 0
        while (i < body.size) {
            val end = minOf(i + 7, body.size)
            val chunk = body.copyOfRange(i, end)
            val last = end == body.size
            val op = if (last) 1 else 2
            val frame = ByteArray(1 + chunk.size)
            frame[0] = (((op shl 4) or (txSeq and 0x0F)) and 0xFF).toByte()
            System.arraycopy(chunk, 0, frame, 1, chunk.size)
            pending.add(frame)
            txSeq = (txSeq + 1) and 0x0F
            i = end
        }
    }

    private fun flush(): List<CanFrame> {
        val frames = pending.map { CanFrame(0x300, it) }
        pending.clear()
        return frames
    }

    private fun kwp(message: ByteArray): ByteArray {
        if (message.isEmpty()) return ByteArray(0)
        val sid = u8(message[0])
        if (sid == 0x18 && message.size >= 2 && u8(message[1]) == 0x02) {
            val out = ByteArrayOutputStream()
            out.write(0x58)
            out.write(dtcs.size and 0xFF)
            for ((code, status) in dtcs) {
                out.write((code shr 8) and 0xFF)
                out.write(code and 0xFF)
                out.write(status and 0xFF)
            }
            return out.toByteArray()
        }
        if (sid == 0x14) {
            dtcs.clear()
            return byteArrayOf(0x54)
        }
        if (sid == 0x10) {
            return byteArrayOf(0x50, if (message.size > 1) message[1] else 0)
        }
        if (sid == 0x3E) return byteArrayOf(0x7E)
        if (sid == 0x1A) return byteArrayOf(0x7F, 0x1A, 0x12)
        return byteArrayOf(0x7F, sid.toByte(), 0x11)
    }

    fun process(frame: ByteArray): List<CanFrame> {
        if (frame.isEmpty()) return emptyList()
        val op = u8(frame[0])
        if (op == 0xA0) return listOf(CanFrame(0x300, hexToBytes("A10F8AFF4AFF")))
        if (op == 0xA3) return listOf(CanFrame(0x300, hexToBytes("A10F8AFF4AFF"))) + flush()
        if (op == 0xA8) {
            txId = null
            return listOf(CanFrame(0x300, byteArrayOf(0xA8.toByte())))
        }
        val top = op ushr 4
        if (top == 0xB || top == 0x9) return emptyList() // ACK тестера
        if (top !in 0..3) return emptyList()
        val seq = op and 0x0F
        if (seq != rxSeq) {
            if (seq == ((rxSeq - 1) and 0x0F)) {
                return listOf(CanFrame(0x300, byteArrayOf((0xB0 or rxSeq).toByte())))
            }
            return emptyList()
        }
        rxSeq = (rxSeq + 1) and 0x0F
        var chunk = frame.copyOfRange(1, frame.size)
        if (rxLen == null) {
            if (chunk.size < 2) return emptyList()
            rxLen = (((u8(chunk[0]) shl 8) or u8(chunk[1])) and 0x7FFF)
            chunk = chunk.copyOfRange(2, chunk.size)
        }
        rxBuf.write(chunk)
        val out = ArrayList<CanFrame>()
        if ((top and 0x2) == 0) out.add(CanFrame(0x300, byteArrayOf((0xB0 or rxSeq).toByte())))
        if ((top and 0x1) != 0) {
            val len = rxLen ?: 0
            val bytes = rxBuf.toByteArray()
            val message = bytes.copyOf(minOf(len, bytes.size))
            rxBuf.reset()
            rxLen = null
            val response = kwp(message)
            if (response.isNotEmpty()) {
                queueResponse(response)
                out.addAll(flush())
            }
        }
        return out
    }
}

/** Блок двигателя по универсальному OBD-II (SAE J1979). */
class MockEngineObd {
    val dtcs = ArrayList<Pair<Int, Int>>()
    private val startNs = System.nanoTime()

    fun handle(payload: ByteArray): ByteArray? {
        if (payload.isEmpty()) return null
        return when (u8(payload[0])) {
            0x01 -> mode01(payload)
            0x03 -> {
                val out = ByteArrayOutputStream()
                out.write(0x43)
                out.write(dtcs.size and 0xFF)
                for ((hi, lo) in dtcs) {
                    out.write(hi and 0xFF)
                    out.write(lo and 0xFF)
                }
                out.toByteArray()
            }
            0x07 -> byteArrayOf(0x47, 0x00)
            0x0A -> byteArrayOf(0x4A, 0x00)
            0x04 -> {
                dtcs.clear()
                byteArrayOf(0x44)
            }
            0x09 -> if (payload.size > 1 && u8(payload[1]) == 0x02) {
                byteArrayOf(0x49, 0x02, 0x01) + MOCK_VIN.toByteArray(Charsets.US_ASCII)
            } else {
                null
            }
            else -> null
        }
    }

    private fun u16Response(pid: Int, value: Int): ByteArray = byteArrayOf(
        0x41, pid.toByte(), ((value shr 8) and 0xFF).toByte(), (value and 0xFF).toByte()
    )

    private fun mode01(payload: ByteArray): ByteArray? {
        val pid = if (payload.size > 1) u8(payload[1]) else 0x00
        val t = (System.nanoTime() - startNs) / 1_000_000_000.0
        return when (pid) {
            0x00 -> hexToBytes("4100183F8001")
            0x20 -> hexToBytes("412000022001")
            0x40 -> hexToBytes("414040000010")
            0x04 -> byteArrayOf(0x41, pid.toByte(), (21 + 2 * sin(t)).toInt().toByte())
            0x05 -> byteArrayOf(0x41, pid.toByte(), 130.toByte())
            0x0B -> byteArrayOf(0x41, pid.toByte(), 32)
            0x0C -> u16Response(pid, 800 * 4)
            0x0D -> byteArrayOf(0x41, pid.toByte(), 0)
            0x0E -> byteArrayOf(0x41, pid.toByte(), ((8 + 64) * 2).toByte())
            0x0F -> byteArrayOf(0x41, pid.toByte(), (35 + 40).toByte())
            0x10 -> u16Response(pid, (3.2 * 100).toInt())
            0x11 -> byteArrayOf(0x41, pid.toByte(), (14.5 * 255 / 100).toInt().toByte())
            0x2F -> byteArrayOf(0x41, pid.toByte(), (55 * 255 / 100).toInt().toByte())
            0x33 -> byteArrayOf(0x41, pid.toByte(), 100)
            0x42 -> u16Response(pid, 14100)
            0x46 -> byteArrayOf(0x41, pid.toByte(), (22 + 40).toByte())
            0x5C -> byteArrayOf(0x41, pid.toByte(), ((88 + 2 * sin(t / 3)) + 40).toInt().toByte())
            0x5E -> u16Response(pid, (0.9 * 20).toInt())
            else -> null
        }
    }
}

/** Эмуляция AT-команд ELM327 и шины виртуального автомобиля. */
class MockElm {
    val modules = LinkedHashMap<Int, MockModule>()
    val engine = MockEngineObd()
    private val txIndex = HashMap<Int, MockModule>()
    var echo = true
        private set
    private var spaces = true
    private var headers = true
    private var caf = 1
    private var v = 0
    private var sh = 0x7DF
    private var cra: Int? = null
    private var steps = 0x32
    private var adaptive = 0

    init {
        for (def in TIGUAN_MODULES) modules[def.addr] = MockModule(def.addr, def.name, def.dtcs)
        reset()
    }

    private fun reset() {
        echo = true
        spaces = true
        headers = true
        caf = 1
        v = 0
        sh = 0x7DF
        cra = null
        steps = 0x32
        adaptive = 0
        txIndex.clear()
        for (m in modules.values) m.close()
    }

    private fun at(up: String): String {
        if (up == "ATZ") {
            reset()
            return "ELM327 v1.5"
        }
        if (up == "ATI") return "ELM327 v1.5"
        if (up == "ATRV") return "14.2V"
        if (up == "ATE0" || up == "ATE1") {
            echo = up.endsWith("1")
            return "OK"
        }
        if (up in listOf("ATL0", "ATL1", "ATD0", "ATD1", "ATM0", "ATM1")) return "OK"
        if (up == "ATS0" || up == "ATS1") {
            spaces = up.endsWith("1")
            return "OK"
        }
        if (up == "ATH0" || up == "ATH1") {
            headers = up.endsWith("1")
            return "OK"
        }
        if (up.startsWith("ATSP")) return if (up == "ATSP6") "OK" else "?"
        if (up.startsWith("ATST")) {
            val value = if (up.length >= 6) up.substring(4, 6).toIntOrNull(16) else null
            if (value == null) return "?"
            steps = value
            return "OK"
        }
        if (up == "ATCAF0" || up == "ATCAF1") {
            caf = up.last().digitToInt()
            return "OK"
        }
        if (up == "ATV0" || up == "ATV1") {
            v = up.last().digitToInt()
            return "OK"
        }
        if (up.startsWith("ATAT")) return "OK"
        if (up.startsWith("ATSH")) {
            val id = up.substring(4).toIntOrNull(16) ?: return "?"
            sh = id
            return "OK"
        }
        if (up.startsWith("ATCRA")) {
            val id = up.substring(5).toIntOrNull(16) ?: return "?"
            cra = id
            return "OK"
        }
        if (up.startsWith("ATCM")) {
            if (up.substring(4).trim('0').isEmpty()) cra = null
            return "OK"
        }
        if (up.startsWith("ATCF") || up.startsWith("ATFCSH") || up.startsWith("ATFCSD") || up.startsWith("ATFCSM")) return "OK"
        return "?"
    }

    private fun formatFrames(frames: List<CanFrame>): String {
        val filter = cra
        val fs = if (filter != null) frames.filter { it.id == filter } else frames
        if (fs.isEmpty()) return "NO DATA"
        return fs.joinToString("\r") { f ->
            val body = f.data.joinToString(if (spaces) " " else "") { b ->
                "%02X".format(Locale.ROOT, u8(b))
            }
            if (headers) {
                val head = "%03X".format(Locale.ROOT, f.id)
                if (spaces) "$head $body" else "$head$body"
            } else {
                body
            }
        }
    }

    private fun isoTpFrames(payload: ByteArray): List<ByteArray> {
        if (payload.size <= 7) {
            val frame = ByteArray(8)
            frame[0] = payload.size.toByte()
            System.arraycopy(payload, 0, frame, 1, payload.size)
            return listOf(frame)
        }
        val frames = ArrayList<ByteArray>()
        val first = ByteArray(8)
        first[0] = (0x10 or ((payload.size shr 8) and 0x0F)).toByte()
        first[1] = (payload.size and 0xFF).toByte()
        System.arraycopy(payload, 0, first, 2, 6)
        frames.add(first)
        var offset = 6
        var seq = 1
        while (offset < payload.size) {
            val frame = ByteArray(8)
            val chunkLen = minOf(7, payload.size - offset)
            frame[0] = (0x20 or (seq and 0x0F)).toByte()
            System.arraycopy(payload, offset, frame, 1, chunkLen)
            frames.add(frame)
            offset += 7
            seq++
        }
        return frames
    }

    private fun parseDataCommand(command: String): ByteArray? {
        return try {
            if (command.contains(" ")) {
                val parts = command.trim().split(Regex("\\s+"))
                if (parts.any { it.isEmpty() }) return null
                ByteArray(parts.size) { parts[it].toInt(16).toByte() }
            } else {
                if (command.length % 2 != 0) return null
                ByteArray(command.length / 2) { i ->
                    command.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
            }
        } catch (_: NumberFormatException) {
            null
        }
    }

    fun handle(text: String): String {
        val command = text.trim()
        if (command.isEmpty()) return ""
        if (command.uppercase(Locale.ROOT).startsWith("AT")) {
            return at(command.uppercase(Locale.ROOT).replace(" ", ""))
        }
        val data = parseDataCommand(command) ?: return "?"
        if (caf == 1) {
            val response = engine.handle(data) ?: return "NO DATA"
            return formatFrames(isoTpFrames(response).map { CanFrame(0x7E8, it) })
        }
        val header = sh
        val out = ArrayList<CanFrame>()
        if (header == 0x200) {
            if (data.size >= 7 && u8(data[1]) == 0xC0) {
                val dest = u8(data[0])
                val module = modules[dest]
                if (module != null) {
                    module.txId?.let { txIndex.remove(it) }
                    val response = module.openChannel()
                    txIndex[module.txId!!] = module
                    out.add(CanFrame(0x200 + dest, response))
                }
            }
        } else {
            val module = txIndex[header]
            if (module != null) {
                out.addAll(module.process(data))
                if (module.txId == null) txIndex.remove(header)
            }
        }
        return formatFrames(out)
    }
}

/** Транспорт поверх MockElm (для тестов и демо-режима интерфейса). */
class MockTransport : Transport {
    val elm = MockElm()
    private val buf = ByteArrayOutputStream()

    override fun write(text: String) {
        for (part in text.replace("\n", "\r").split("\r")) {
            if (part.trim().isEmpty()) continue
            val response = elm.handle(part)
            if (elm.echo) buf.write((part + "\r").toByteArray(Charsets.US_ASCII))
            buf.write((response + "\r\r>").toByteArray(Charsets.US_ASCII))
        }
    }

    override fun read(timeoutMs: Long): ByteArray {
        if (buf.size() == 0) return ByteArray(0)
        val out = buf.toByteArray()
        buf.reset()
        return out
    }

    override fun drain() = buf.reset()

    override fun close() {}

    override fun describe(): String = "Демо-режим (симулятор Tiguan 5N)"
}