package com.tiguan.diag.ui

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tiguan.diag.ClearResult
import com.tiguan.diag.DiagSession
import com.tiguan.diag.ModuleInfo
import com.tiguan.diag.ObdDtcResult
import com.tiguan.diag.ObdPollResult
import com.tiguan.diag.ReadResult
import com.tiguan.diag.StatusInfo
import com.tiguan.diag.bt.BluetoothElmTransport
import com.tiguan.diag.protocol.MockTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Состояние экрана и выполнение операций с адаптером в фоновом потоке. */
class DiagController {
    private val session = DiagSession()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    var connected by mutableStateOf(false)
        private set
    var adapterDesc by mutableStateOf("")
        private set
    var version by mutableStateOf("")
        private set
    var voltage by mutableStateOf<Double?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var statusText by mutableStateOf("")
        private set
    var message by mutableStateOf<String?>(null)
        private set

    var modules by mutableStateOf<List<ModuleInfo>>(emptyList())
        private set
    var readResults by mutableStateOf<List<ReadResult>>(emptyList())
        private set
    var clearResults by mutableStateOf<List<ClearResult>>(emptyList())
        private set

    var obd by mutableStateOf<ObdPollResult?>(null)
        private set
    var obdDtcs by mutableStateOf<ObdDtcResult?>(null)
        private set
    var obdClearInfo by mutableStateOf<String?>(null)
        private set

    var logText by mutableStateOf("")
        private set

    private fun postStatus(text: String) {
        mainHandler.post { if (busy) statusText = text }
    }

    private fun applyStatus(st: StatusInfo) {
        connected = st.connected
        adapterDesc = st.adapter
        version = st.version
        voltage = st.voltage
    }

    private fun resetData() {
        modules = emptyList()
        readResults = emptyList()
        clearResults = emptyList()
        obd = null
        obdDtcs = null
        obdClearInfo = null
    }

    private fun <T> runOp(label: String, work: () -> T, onDone: (T) -> Unit = {}) {
        if (busy) return
        busy = true
        statusText = label
        message = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { work() }
                onDone(result)
            } catch (e: Exception) {
                message = e.message ?: e.javaClass.simpleName
            } finally {
                val info = withContext(Dispatchers.IO) { runCatching { session.status() }.getOrNull() }
                if (info != null) {
                    applyStatus(info)
                    if (!info.connected) resetData()
                }
                logText = session.logText()
                statusText = ""
                busy = false
            }
        }
    }

    // -- подключение ---------------------------------------------------------

    fun connectMock() {
        resetData()
        runOp("Подключение к демо-адаптеру…", { session.connect(MockTransport(), "mock") })
    }

    @SuppressLint("MissingPermission")
    fun connectBluetooth(device: BluetoothDevice) {
        resetData()
        val label = "Подключение к ${deviceName(device)}…"
        runOp(label, {
            val transport = BluetoothElmTransport(device)
            transport.connect()
            try {
                session.connect(transport, "bt:" + device.address)
            } catch (e: Exception) {
                transport.close()
                throw e
            }
        })
    }

    fun disconnect() {
        runOp("Отключение…", {
            session.disconnect()
            session.status()
        }) { st ->
            resetData()
            applyStatus(st)
            logText = ""
        }
    }

    // -- поиск блоков --------------------------------------------------------

    fun scan(deep: Boolean) {
        val prefix = if (deep) "Глубокий поиск блоков" else "Поиск блоков"
        runOp("$prefix…", {
            session.scan(deep) { done, total -> postStatus("$prefix… $done/$total") }
        }) { found ->
            modules = found
            readResults = emptyList()
            clearResults = emptyList()
            if (found.isEmpty()) {
                message = "Блоки не найдены: проверьте зажигание, подключение адаптера и попробуйте глубокий поиск."
            }
        }
    }

    // -- ошибки блоков -------------------------------------------------------

    fun readAll() {
        runOp("Чтение ошибок всех блоков…", {
            session.readDtcs(null) { done, total -> postStatus("Чтение ошибок… $done/$total") }
        }) { results ->
            readResults = results
            if (results.isNotEmpty()) modules = results.map { ModuleInfo(it.addr, it.addrHex, it.name) }
            clearResults = emptyList()
        }
    }

    fun readModule(addr: Int) {
        runOp("Чтение блока 0x%02X…".format(Locale.ROOT, addr), { session.readDtcs(listOf(addr)) }) { results ->
            val map = LinkedHashMap<Int, ReadResult>()
            for (r in readResults) map[r.addr] = r
            for (r in results) map[r.addr] = r
            readResults = map.values.toList()
        }
    }

    fun clearAll() {
        runOp("Стирание ошибок во всех блоках…", {
            session.clearDtcs(null) { done, total -> postStatus("Стирание ошибок… $done/$total") }
        }) { results -> applyClearResults(results) }
    }

    fun clearModule(addr: Int) {
        runOp("Стирание ошибок блока 0x%02X…".format(Locale.ROOT, addr), { session.clearDtcs(listOf(addr)) }) { results ->
            applyClearResults(results)
        }
    }

    private fun applyClearResults(results: List<ClearResult>) {
        clearResults = results
        val map = LinkedHashMap<Int, ReadResult>()
        for (r in readResults) map[r.addr] = r
        for (cl in results) {
            if (!cl.ok) continue
            if (modules.none { it.addr == cl.addr }) {
                modules = modules + ModuleInfo(cl.addr, cl.addrHex, cl.name)
            }
            map[cl.addr] = ReadResult(
                addr = cl.addr,
                addrHex = cl.addrHex,
                name = cl.name,
                dtcs = cl.remaining,
                count = cl.remaining.size,
                truncated = false,
                error = cl.remainingError ?: cl.error,
            )
        }
        readResults = map.values.toList()
    }

    // -- OBD-II --------------------------------------------------------------

    fun obdPoll() {
        runOp("Опрос OBD-II…", { session.obdPoll() }) { obd = it }
    }

    fun obdReadDtcs() {
        runOp("Чтение кодов OBD-II…", { session.obdDtcs() }) {
            obdDtcs = it
            obdClearInfo = null
        }
    }

    fun obdClear() {
        runOp("Стирание кодов OBD-II (режим 04)…", {
            val res = session.obdClear()
            val dtcs = session.obdDtcs()
            res to dtcs
        }) { (res, dtcs) ->
            obdDtcs = dtcs
            obdClearInfo = if (res.ok) {
                if (dtcs.stored.isEmpty()) {
                    "Режим 04 выполнен: сохранённых кодов блока двигателя нет."
                } else {
                    "Режим 04 выполнен, но коды остались: ${dtcs.stored.joinToString(", ")}"
                }
            } else {
                "Блок двигателя не подтвердил стирание (режим 04)."
            }
        }
    }

    // -- журнал и прочее -----------------------------------------------------

    fun refreshLog() {
        logText = session.logText()
    }

    fun clearLog() {
        session.clearLog()
        logText = ""
    }

    fun dismissMessage() {
        message = null
    }

    fun dispose() {
        try {
            session.disconnect()
        } catch (_: Exception) {
        }
        scope.cancel()
    }
}