package com.tiguan.diag.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import com.tiguan.diag.protocol.Transport
import com.tiguan.diag.protocol.TransportException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Транспорт ELM327 через Bluetooth Classic (SPP, RFCOMM).
 * Чтение идёт отдельным потоком в буфер, чтобы read(timeoutMs) не блокировал UI.
 */
class BluetoothElmTransport(private val device: BluetoothDevice) : Transport {
    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private val lock = java.lang.Object()
    private var buffer = ByteArray(0)
    @Volatile
    private var running = false
    @Volatile
    private var eof = false
    private var readerThread: Thread? = null

    @SuppressLint("MissingPermission")
    fun connect() {
        val uuid = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        var sock: BluetoothSocket? = null
        var lastError: Exception? = null
        try {
            sock = device.createRfcommSocketToServiceRecord(uuid)
            sock.connect()
        } catch (e: Exception) {
            lastError = e
            try {
                sock?.close()
            } catch (_: Exception) {
            }
            sock = null
            // Запасной вариант для дешёвых адаптеров: канал 1 напрямую
            try {
                val method = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                val fallback = method.invoke(device, 1) as BluetoothSocket
                fallback.connect()
                sock = fallback
            } catch (e2: Exception) {
                lastError = e2
            }
        }
        val s = sock ?: throw TransportException(
            "Не удалось подключиться к ${safeName()}: ${lastError?.message ?: "ошибка Bluetooth"}"
        )
        socket = s
        try {
            input = s.inputStream
            output = s.outputStream
        } catch (e: Exception) {
            close()
            throw TransportException("Не удалось открыть потоки Bluetooth: ${e.message}")
        }
        running = true
        eof = false
        synchronized(lock) { buffer = ByteArray(0) }
        readerThread = Thread({ readLoop() }, "elm-bt-reader").apply {
            isDaemon = true
            start()
        }
    }

    private fun readLoop() {
        val inp = input ?: return
        val chunk = ByteArray(1024)
        try {
            while (running) {
                val n = inp.read(chunk)
                if (n < 0) break
                if (n > 0) {
                    synchronized(lock) {
                        buffer += chunk.copyOf(n)
                        lock.notifyAll()
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            eof = true
            synchronized(lock) { lock.notifyAll() }
        }
    }

    override fun write(text: String) {
        val out = output ?: throw TransportException("Bluetooth-соединение не открыто")
        try {
            out.write(text.toByteArray(Charsets.US_ASCII))
            out.flush()
        } catch (e: Exception) {
            throw TransportException("Ошибка отправки по Bluetooth: ${e.message}")
        }
    }

    override fun read(timeoutMs: Long): ByteArray {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (buffer.isEmpty()) {
                if (eof) return ByteArray(0)
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return ByteArray(0)
                try {
                    lock.wait(left)
                } catch (_: InterruptedException) {
                    return ByteArray(0)
                }
            }
            val out = buffer
            buffer = ByteArray(0)
            return out
        }
    }

    override fun drain() {
        synchronized(lock) { buffer = ByteArray(0) }
    }

    override fun close() {
        running = false
        val s = socket
        socket = null
        try {
            s?.close()
        } catch (_: Exception) {
        }
        synchronized(lock) {
            buffer = ByteArray(0)
            lock.notifyAll()
        }
        eof = true
    }

    override fun describe(): String = "Bluetooth ${safeName()}"

    @SuppressLint("MissingPermission")
    private fun safeName(): String = try {
        device.name ?: device.address ?: "ELM327"
    } catch (_: Exception) {
        try {
            device.address ?: "ELM327"
        } catch (_: Exception) {
            "ELM327"
        }
    }
}