package com.tiguan.diag.protocol

import java.io.ByteArrayOutputStream
import java.util.Locale

data class PidValue(val pid: Int, val key: String, val title: String, val unit: String, val value: Double)

/** Универсальные службы OBD-II (SAE J1979) через ELM327 с автоформатированием ISO-TP. */
object Obd {
    /** Собрать сообщение из кадров с PCI-байтами (режим CAF1). */
    fun isoTpMessage(frames: List<CanFrame>): ByteArray? {
        var source: Int? = null
        var firstLen: Int? = null
        var single: ByteArray? = null
        val data = ByteArrayOutputStream()
        for (f in frames) {
            val raw = f.data
            if (raw.isEmpty()) continue
            if (source == null) source = f.id else if (f.id != source) continue
            when (u8(raw[0]) ushr 4) {
                0 -> {
                    val len = u8(raw[0]) and 0x0F
                    single = raw.copyOfRange(1, minOf(1 + len, raw.size))
                }
                1 -> if (raw.size >= 2) {
                    firstLen = ((u8(raw[0]) and 0x0F) shl 8) or u8(raw[1])
                    data.write(raw, 2, raw.size - 2)
                }
                2 -> data.write(raw, 1, raw.size - 1)
            }
        }
        single?.let { return it }
        firstLen?.let { len ->
            val all = data.toByteArray()
            return all.copyOf(minOf(len, all.size))
        }
        return null
    }

    fun query(elm: Elm327, payload: ByteArray, timeoutMs: Int = 250): ByteArray? =
        isoTpMessage(elm.obdRequest(payload, timeoutMs))

    private fun pct(a: Int): Double = (a and 0xFF) * 100.0 / 255.0

    private fun trim(a: Int): Double = ((a and 0xFF) - 128) * 100.0 / 128.0

    private fun word(d: ByteArray): Int = (u8(d[0]) shl 8) or u8(d[1])

    private class PidInfo(val key: String, val title: String, val unit: String, val decoder: (ByteArray) -> Double)

    private val PID_INFO: Map<Int, PidInfo> = mapOf(
        0x04 to PidInfo("load", "Нагрузка на двигатель", "%") { pct(it[0].toInt()) },
        0x05 to PidInfo("coolant", "Температура охлаждающей жидкости", "°C") { u8(it[0]) - 40.0 },
        0x06 to PidInfo("stft1", "Краткосрочная коррекция топлива, банк 1", "%") { Math.round(trim(it[0].toInt()) * 10.0) / 10.0 },
        0x07 to PidInfo("ltft1", "Долгосрочная коррекция топлива, банк 1", "%") { Math.round(trim(it[0].toInt()) * 10.0) / 10.0 },
        0x08 to PidInfo("stft2", "Краткосрочная коррекция топлива, банк 2", "%") { Math.round(trim(it[0].toInt()) * 10.0) / 10.0 },
        0x09 to PidInfo("ltft2", "Долгосрочная коррекция топлива, банк 2", "%") { Math.round(trim(it[0].toInt()) * 10.0) / 10.0 },
        0x0A to PidInfo("fuel_p", "Давление топлива", "кПа") { u8(it[0]) * 3.0 },
        0x0B to PidInfo("map", "Давление во впускном коллекторе", "кПа") { u8(it[0]).toDouble() },
        0x0C to PidInfo("rpm", "Обороты двигателя", "об/мин") { word(it) / 4.0 },
        0x0D to PidInfo("speed", "Скорость автомобиля", "км/ч") { u8(it[0]).toDouble() },
        0x0E to PidInfo("timing", "Опережение зажигания", "°") { u8(it[0]) / 2.0 - 64.0 },
        0x0F to PidInfo("iat", "Температура воздуха на впуске", "°C") { u8(it[0]) - 40.0 },
        0x10 to PidInfo("maf", "Массовый расход воздуха", "г/с") { word(it) / 100.0 },
        0x11 to PidInfo("throttle", "Положение дроссельной заслонки", "%") { pct(it[0].toInt()) },
        0x1F to PidInfo("runtime", "Время работы двигателя", "с") { word(it).toDouble() },
        0x21 to PidInfo("mil_dist", "Пробег с горящим Check Engine", "км") { word(it).toDouble() },
        0x2F to PidInfo("fuel_level", "Уровень топлива", "%") { pct(it[0].toInt()) },
        0x33 to PidInfo("baro", "Атмосферное давление", "кПа") { u8(it[0]).toDouble() },
        0x42 to PidInfo("vbat", "Напряжение бортовой сети", "В") { word(it) / 1000.0 },
        0x46 to PidInfo("ambient", "Температура окружающего воздуха", "°C") { u8(it[0]) - 40.0 },
        0x5C to PidInfo("oil_temp", "Температура масла в двигателе", "°C") { u8(it[0]) - 40.0 },
        0x5E to PidInfo("fuel_rate", "Расход топлива", "л/ч") { word(it) / 20.0 },
    )

    fun readSupportedPids(elm: Elm327): List<Int> {
        val pids = sortedSetOf<Int>()
        var base = 0x00
        for (step in 0 until 8) {
            val response = query(elm, byteArrayOf(0x01, base.toByte())) ?: break
            if (response.isEmpty() || u8(response[0]) != 0x41 || response.size < 6) break
            var bitmap = 0
            for (i in 2..5) bitmap = (bitmap shl 8) or u8(response[i])
            if (bitmap == 0) break
            for (i in 0 until 32) {
                if (bitmap and (1 shl (31 - i)) != 0) pids.add(base + 1 + i)
            }
            if (bitmap and 1 == 0) break
            base += 0x20
        }
        return pids.toList()
    }

    fun readLiveValues(elm: Elm327, supported: List<Int>): List<PidValue> {
        val values = ArrayList<PidValue>()
        for (pid in supported) {
            val info = PID_INFO[pid] ?: continue
            val response = query(elm, byteArrayOf(0x01, pid.toByte())) ?: continue
            if (response.isEmpty() || u8(response[0]) != 0x41 || response.size < 2 || u8(response[1]) != pid) continue
            val value = try {
                info.decoder(response.copyOfRange(2, response.size))
            } catch (_: IndexOutOfBoundsException) {
                continue
            }
            val rounded = Math.round(value * 10.0) / 10.0
            values.add(PidValue(pid, info.key, info.title, info.unit, rounded))
        }
        return values
    }

    fun saeCode(hi: Int, lo: Int): String {
        val prefix = "PCBU"[hi ushr 6]
        return prefix.toString() + ((hi ushr 4) and 3) + "%X%02X".format(Locale.ROOT, hi and 0x0F, lo and 0xFF)
    }

    /** Коды двигателя по OBD-II: режимы 03 (сохранённые), 07 (ожидающие), 0A (постоянные). */
    fun readDtcs(elm: Elm327, mode: Int): List<String> {
        val response = query(elm, byteArrayOf(mode.toByte())) ?: return emptyList()
        if (response.isEmpty() || u8(response[0]) == 0x7F || u8(response[0]) != mode + 0x40) return emptyList()
        val body = response.copyOfRange(1, response.size)
        val records = if (body.isNotEmpty() && u8(body[0]) == (body.size - 1) / 2) {
            body.copyOfRange(1, body.size) // на CAN ответ содержит счётчик кодов
        } else {
            body
        }
        val codes = ArrayList<String>()
        var i = 0
        while (i < records.size - 1) {
            val hi = u8(records[i])
            val lo = u8(records[i + 1])
            if (hi != 0 || lo != 0) codes.add(saeCode(hi, lo))
            i += 2
        }
        return codes
    }

    /** Режим 04: стереть коды блока двигателя (то же, что делает Torque). */
    fun clearDtcs(elm: Elm327): Boolean {
        val response = query(elm, byteArrayOf(0x04)) ?: return false
        return response.isNotEmpty() && u8(response[0]) == 0x44
    }

    fun readVin(elm: Elm327): String? {
        val response = query(elm, byteArrayOf(0x09, 0x02), 600) ?: return null
        if (response.size < 2 || u8(response[0]) != 0x49 || u8(response[1]) != 0x02) return null
        val raw = if (response.size > 3) response.copyOfRange(3, response.size) else ByteArray(0)
        val text = buildString {
            for (b in raw) {
                val v = u8(b)
                if (v in 32..126) append(v.toChar())
            }
        }
        return if (text.length >= 11) text else null
    }
}