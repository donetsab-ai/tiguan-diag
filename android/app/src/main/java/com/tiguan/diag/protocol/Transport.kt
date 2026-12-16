package com.tiguan.diag.protocol

open class TransportException(message: String) : Exception(message)

interface Transport {
    fun write(text: String)
    fun read(timeoutMs: Long): ByteArray
    fun drain()
    fun close()
    fun describe(): String
}