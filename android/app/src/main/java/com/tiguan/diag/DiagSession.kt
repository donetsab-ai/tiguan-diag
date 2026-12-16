package com.tiguan.diag

import com.tiguan.diag.protocol.DtcInfo
import com.tiguan.diag.protocol.Elm327
import com.tiguan.diag.protocol.ElmException
import com.tiguan.diag.protocol.Kwp
import com.tiguan.diag.protocol.KwpException
import com.tiguan.diag.protocol.Modules
import com.tiguan.diag.protocol.Obd
import com.tiguan.diag.protocol.PidValue
import com.tiguan.diag.protocol.Tp20Channel
import com.tiguan.diag.protocol.Tp20Exception
import com.tiguan.diag.protocol.Transport
import com.tiguan.diag.protocol.TransportException
import com.tiguan.diag.protocol.VagCodes
import java.util.Locale

class DiagException(message: String) : Exception(message)

data class ModuleInfo(val addr: Int, val addrHex: String, val name: String)

data class ReadResult(
    val addr: Int,
    val addrHex: String,
    val name: String,
    val dtcs: List<DtcInfo>,
    val count: Int,
    val truncated: Boolean,
    val error: String?,
)

data class ClearResult(
    val addr: Int,
    val addrHex: String,
    val name: String,
    val ok: Boolean,
    val error: String?,
    val remaining: List<DtcInfo>,
    val remainingError: String?,
)

data class StatusInfo(
    val connected: Boolean,
    val adapter: String,
    val spec: String?,
    val version: String,
    val voltage: Double?,
)

data class ObdPollResult(val supported: List<Int>, val values: List<PidValue>, val vin: String?)

data class ObdDtcResult(val stored: List<String>, val pending: List<String>, val permanent: List<String>)

data class ObdClearResult(val ok: Boolean, val stored: List<String>)

private fun hexAddr(addr: Int): String = "0x%02X".format(Locale.ROOT, addr)

private fun moduleInfo(addr: Int) = ModuleInfo(addr, hexAddr(addr), Modules.name(addr))

/** Высокоуровневые операции диагностики Tiguan 5N: TP2.0/KWP2000 + OBD-II. */
class DiagSession {
    private val lock = Any()

    var elm: Elm327? = null
        private set
    var spec: String? = null
        private set
    var adapterDesc: String = ""
        private set
    var modules: List<ModuleInfo> = emptyList()
        private set

    private var obdSupported: List<Int>? = null
    private var obdVin: String? = null

    fun connect(transport: Transport, spec: String): StatusInfo {
        synchronized(lock) {
            disconnect()
            val elm = Elm327(transport)
            try {
                elm.init()
            } catch (e: Exception) {
                transport.close()
                throw e
            }
            this.elm = elm
            this.spec = spec
            this.adapterDesc = transport.describe()
            modules = emptyList()
            obdSupported = null
            obdVin = null
            return status()
        }
    }

    fun disconnect() {
        synchronized(lock) {
            try {
                elm?.transport?.close()
            } catch (_: Exception) {
            }
            elm = null
            spec = null
            adapterDesc = ""
        }
    }

    private fun requireElm(): Elm327 = elm ?: throw DiagException("Адаптер не подключён")

    private fun readVoltage(): Double? {
        val e = elm ?: return null
        return try {
            for (line in e.cmd("ATRV", 1000)) {
                val digits = line.filter { it.isDigit() || it == '.' || it == ',' }.replace(',', '.')
                val value = digits.toDoubleOrNull()
                if (value != null) return value
            }
            null
        } catch (_: ElmException) {
            null
        }
    }

    fun status(): StatusInfo {
        synchronized(lock) {
            val connected = elm != null
            return StatusInfo(
                connected = connected,
                adapter = adapterDesc,
                spec = spec,
                version = elm?.version ?: "",
                voltage = if (connected) readVoltage() else null,
            )
        }
    }

    fun logText(): String = elm?.logText() ?: ""

    fun clearLog() {
        elm?.clearLog()
    }

    // -- поиск блоков --------------------------------------------------------

    fun scan(deep: Boolean = false, progress: ((Int, Int) -> Unit)? = null): List<ModuleInfo> {
        val elm = requireElm()
        synchronized(lock) {
            val addrs = if (deep) (0x01..0x7F).toList() else Modules.LIST.map { it.addr }
            val found = ArrayList<ModuleInfo>()
            for ((index, addr) in addrs.withIndex()) {
                val channel = Tp20Channel(elm, addr, setupMs = if (deep) 60 else 90)
                var alive = false
                try {
                    channel.open()
                    alive = true
                } catch (_: Tp20Exception) {
                    alive = false
                } catch (_: ElmException) {
                    alive = false
                } finally {
                    try {
                        channel.close()
                    } catch (_: Exception) {
                    }
                }
                if (alive) found.add(moduleInfo(addr))
                progress?.invoke(index + 1, addrs.size)
            }
            modules = found
            return found
        }
    }

    // -- коды неисправностей -------------------------------------------------

    private fun readModuleDtcs(elm: Elm327, addr: Int): ReadResult {
        val item = ReadResult(addr, hexAddr(addr), Modules.name(addr), emptyList(), 0, false, null)
        val channel = Tp20Channel(elm, addr)
        return try {
            channel.open()
            val (records, count) = Kwp.readDtcs(channel)
            val dtcs = records.map { VagCodes.decode(it.first, it.second) }
            item.copy(dtcs = dtcs, count = count, truncated = count > records.size)
        } catch (e: Exception) {
            when (e) {
                is Tp20Exception, is KwpException, is ElmException -> item.copy(error = e.message ?: "ошибка")
                else -> throw e
            }
        } finally {
            try {
                channel.close()
            } catch (_: Exception) {
            }
        }
    }

    fun readDtcs(addrs: List<Int>? = null, progress: ((Int, Int) -> Unit)? = null): List<ReadResult> {
        val elm = requireElm()
        synchronized(lock) {
            val targets = addrs ?: run {
                if (modules.isEmpty()) scan()
                modules.map { it.addr }
            }
            val results = ArrayList<ReadResult>()
            for ((index, addr) in targets.withIndex()) {
                results.add(readModuleDtcs(elm, addr))
                progress?.invoke(index + 1, targets.size)
            }
            return results
        }
    }

    fun clearDtcs(addrs: List<Int>? = null, progress: ((Int, Int) -> Unit)? = null): List<ClearResult> {
        val elm = requireElm()
        synchronized(lock) {
            val targets = addrs ?: run {
                if (modules.isEmpty()) scan()
                modules.map { it.addr }
            }
            val results = ArrayList<ClearResult>()
            for ((index, addr) in targets.withIndex()) {
                var ok = false
                var error: String? = null
                val channel = Tp20Channel(elm, addr)
                try {
                    channel.open()
                    Kwp.clearDtcs(channel)
                    ok = true
                } catch (e: Exception) {
                    when (e) {
                        is Tp20Exception, is KwpException, is ElmException -> error = e.message ?: "ошибка"
                        else -> throw e
                    }
                } finally {
                    try {
                        channel.close()
                    } catch (_: Exception) {
                    }
                }
                var remaining: List<DtcInfo> = emptyList()
                var remainingError: String? = null
                if (ok) {
                    Thread.sleep(150)
                    val after = readModuleDtcs(elm, addr)
                    remaining = after.dtcs
                    remainingError = after.error
                }
                results.add(
                    ClearResult(
                        addr = addr,
                        addrHex = hexAddr(addr),
                        name = Modules.name(addr),
                        ok = ok,
                        error = error,
                        remaining = remaining,
                        remainingError = remainingError,
                    )
                )
                progress?.invoke(index + 1, targets.size)
            }
            return results
        }
    }

    // -- OBD-II (блок двигателя) ---------------------------------------------

    fun obdPoll(): ObdPollResult {
        val elm = requireElm()
        synchronized(lock) {
            val supported = obdSupported ?: Obd.readSupportedPids(elm).also { obdSupported = it }
            val values = Obd.readLiveValues(elm, supported)
            if (obdVin == null) {
                obdVin = try {
                    Obd.readVin(elm)
                } catch (_: ElmException) {
                    null
                } catch (_: TransportException) {
                    null
                }
            }
            return ObdPollResult(supported, values, obdVin)
        }
    }

    fun obdDtcs(): ObdDtcResult {
        val elm = requireElm()
        synchronized(lock) {
            return ObdDtcResult(
                stored = Obd.readDtcs(elm, 0x03),
                pending = Obd.readDtcs(elm, 0x07),
                permanent = Obd.readDtcs(elm, 0x0A),
            )
        }
    }

    fun obdClear(): ObdClearResult {
        val elm = requireElm()
        synchronized(lock) {
            val ok = Obd.clearDtcs(elm)
            val stored = Obd.readDtcs(elm, 0x03)
            return ObdClearResult(ok, stored)
        }
    }
}