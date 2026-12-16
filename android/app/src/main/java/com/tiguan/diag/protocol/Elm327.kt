package com.tiguan.diag.protocol

import java.io.ByteArrayOutputStream
import java.util.Locale

const val MAX_LOG = 6000

class ElmException(message: String) : Exception(message)

data class CanFrame(val id: Int, val data: ByteArray)

/** Строки ответа адаптера ('219 00 D0 00 03 B9 04 01') -> кадры CAN. */
fun parseFrames(lines: List<String>): List<CanFrame> {
    val frames = ArrayList<CanFrame>()
    for (line0 in lines) {
        val up = line0.uppercase(Locale.ROOT).trim()
        if (up.isEmpty() || up == "NO DATA") continue
        val parts = up.split(Regex("\\s+"))
        if (parts.size < 2) continue
        val head = parts[0]
        if (head.length != 3) continue
        val canId = head.toIntOrNull(16) ?: continue
        val data = ArrayList<Byte>()
        var bad = false
        for (p in parts.drop(1)) {
            if (p.length != 2) continue
            val v = p.toIntOrNull(16)
            if (v == null) {
                bad = true
                break
            }
            data.add(v.toByte())
        }
        if (bad || data.isEmpty()) continue
        frames.add(CanFrame(canId, data.toByteArray()))
    }
    return frames
}

/** Слой AT-команд ELM327: инициализация, настройки, сырые кадры CAN, журнал обмена. */
class Elm327(val transport: Transport) {
    private val logLines = ArrayDeque<String>()
    private val settings = HashMap<String, String>()
    private var emptyStreak = 0
    private var recoveries = 0
    var version: String = ""
        private set
    var craSupported: Boolean = true
        private set

    private fun logLine(direction: String, text: String) {
        logLines.addLast("$direction $text")
        while (logLines.size > MAX_LOG) logLines.removeFirst()
    }

    fun logText(): String = logLines.joinToString("\n")

    fun clearLog() = logLines.clear()

    private fun containsPrompt(buf: ByteArrayOutputStream): Boolean {
        val bytes = buf.toByteArray()
        for (b in bytes) if (b == '>'.code.toByte()) return true
        return false
    }

    /** Отправить команду, дождаться приглашения '>', вернуть строки ответа. */
    fun cmd(text: String, timeoutMs: Long = 1200): List<String> {
        val isAt = text.uppercase(Locale.ROOT).startsWith("AT")
        logLine(">>", text)
        val buf = ByteArrayOutputStream()
        try {
            transport.drain()
            transport.write(text + "\r")
            var deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (System.nanoTime() < deadline) {
                val chunk = transport.read(50)
                if (chunk.isNotEmpty()) {
                    buf.write(chunk)
                    if (containsPrompt(buf)) break
                }
            }
            if (buf.size() == 0 && !isAt) {
                // дешёвые клоны иногда отвечают с задержкой
                deadline = System.nanoTime() + 1200L * 1_000_000
                while (System.nanoTime() < deadline) {
                    val chunk = transport.read(50)
                    if (chunk.isNotEmpty()) {
                        buf.write(chunk)
                        if (containsPrompt(buf)) break
                    }
                }
            }
        } catch (e: TransportException) {
            throw ElmException(e.message ?: "ошибка транспорта")
        }

        val raw = String(buf.toByteArray(), Charsets.US_ASCII)
        val clean = raw.replace(">", " ").replace("\r", " ").replace("\n", " ").trim()
        logLine("<<", if (clean.isEmpty()) "(нет ответа)" else clean)

        val lines = ArrayList<String>()
        for (line0 in raw.replace(">", "\n").replace("\r", "\n").split("\n")) {
            val line = line0.trim()
            if (line.isEmpty()) continue
            if (line.uppercase(Locale.ROOT) == text.trim().uppercase(Locale.ROOT)) continue // эхо команды
            if (line.uppercase(Locale.ROOT).startsWith("SEARCHING")) continue
            lines.add(line)
        }

        if (raw.isEmpty() && !isAt) {
            emptyStreak++
            if (emptyStreak >= 3) {
                emptyStreak = 0
                recover()
            }
        } else if (raw.isNotEmpty()) {
            emptyStreak = 0
        }
        return lines
    }

    fun init() {
        val lines = cmd("ATZ", 3000)
        Thread.sleep(300)
        settings.clear()
        emptyStreak = 0
        recoveries = 0
        craSupported = true
        version = lines.firstOrNull {
            val up = it.uppercase(Locale.ROOT)
            up.contains("ELM") || up.contains("OBD")
        } ?: ""
        initSequence()
    }

    private fun initSequence() {
        for (command in listOf("ATE0", "ATL0", "ATS1", "ATH1", "ATD0", "ATM0")) {
            try {
                cmd(command, 1000)
            } catch (_: ElmException) {
            }
        }
        val answer = cmd("ATSP6", 1000)
        if (answer.none { it.uppercase(Locale.ROOT).contains("OK") }) {
            throw ElmException("Адаптер не принял ATSP6 (CAN 11 бит, 500 кбит/с): $answer")
        }
    }

    /** Перезапуск адаптера после череды пустых ответов (дешёвые клоны «захлёбываются»). */
    fun recover() {
        if (recoveries >= 8) throw ElmException("Адаптер перестал отвечать (перезапуск не помог)")
        recoveries++
        logLine("--", "адаптер перезапускается")
        try {
            transport.drain()
            transport.write("ATZ\r")
            Thread.sleep(1000)
            transport.drain()
        } catch (_: TransportException) {
        }
        settings.clear()
        initSequence()
    }

    private fun set(key: String, command: String): Boolean {
        if (settings[key] == command) return true
        val lines = cmd(command, 1000)
        val ok = lines.any { it.uppercase(Locale.ROOT).contains("OK") }
        if (!ok && key == "cra") craSupported = false
        settings[key] = command
        return ok
    }

    private fun setTimeout(timeoutMs: Int) {
        val steps = Math.round(timeoutMs / 4.0).toInt().coerceIn(1, 0xFF)
        set("st", "ATST%02X".format(Locale.ROOT, steps))
    }

    /** Ожидать ответы только с указанного CAN ID (или со всех, если null). */
    fun setFilter(canId: Int?) {
        if (canId == null) {
            if (settings["cra"] == "ALL") return
            cmd("ATCF000", 1000)
            cmd("ATCM000", 1000)
            settings["cra"] = "ALL"
            return
        }
        val want = "ATCRA%03X".format(Locale.ROOT, canId)
        if (settings["cra"] == want) return
        val ok = set("cra", want)
        if (!ok) {
            // клоны без ATCRA: задаём фильтр и маску напрямую
            cmd("ATCF%03X".format(Locale.ROOT, canId), 1000)
            cmd("ATCM7FF", 1000)
        }
    }

    /** Сырой кадр CAN (для VAG TP2.0) без автоформатирования. */
    fun rawSend(headerId: Int, frame: ByteArray, timeoutMs: Int = 100, rxId: Int? = null): List<CanFrame> {
        set("caf", "ATCAF0")
        set("v", "ATV1")
        set("at", "ATAT0")
        set("fcsm", "ATFCSM0")
        set("sh", "ATSH%03X".format(Locale.ROOT, headerId))
        setFilter(rxId)
        setTimeout(timeoutMs)
        val text = frame.hexSpaced()
        val lines = cmd(text, maxOf(1000L, timeoutMs / 1000L + 900L))
        return parseFrames(lines)
    }

    /** Запрос к блоку двигателя (0x7E0/0x7E8) через ISO 15765-4 (стандартный OBD-II). */
    fun obdRequest(payload: ByteArray, timeoutMs: Int = 250): List<CanFrame> {
        set("caf", "ATCAF1")
        set("v", "ATV0")
        set("at", "ATAT0")
        set("sh", "ATSH7E0")
        setFilter(0x7E8)
        set("fcsh", "ATFCSH7E0")
        set("fcsd", "ATFCSD300000")
        set("fcsm", "ATFCSM1")
        setTimeout(timeoutMs)
        val lines = cmd(payload.toHex(), maxOf(1000L, timeoutMs / 1000L + 1500L))
        return parseFrames(lines)
    }
}