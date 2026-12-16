package com.tiguan.diag

import com.tiguan.diag.protocol.MOCK_VIN
import com.tiguan.diag.protocol.MockTransport
import com.tiguan.diag.protocol.Obd
import com.tiguan.diag.protocol.Tp20
import com.tiguan.diag.protocol.VagCodes
import com.tiguan.diag.protocol.hexToBytes
import com.tiguan.diag.protocol.parseFrames
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class CodeTests {
    @Test
    fun vagCodeFormat() {
        assertEquals("00562", VagCodes.vagCode(0x0232))
        assertEquals("16684", VagCodes.vagCode(0x412C))
    }

    @Test
    fun saeFromVag() {
        assertEquals("P0300", VagCodes.saeFromVag(16684))
        assertEquals("P0420", VagCodes.saeFromVag(16804))
        assertEquals("P0532", VagCodes.saeFromVag(16916))
        assertNull(VagCodes.saeFromVag(562))
    }

    @Test
    fun decodeOilSensor() {
        val d = VagCodes.decode(0x0232, 0x29)
        assertEquals("00562", d.vag)
        assertNull(d.sae)
        assertTrue(d.active)
        assertTrue(d.title.contains("G266"))
        assertTrue(d.hint.contains("Torque"))
        assertTrue(d.statusFlags.contains("активна сейчас"))
        assertTrue(d.statusFlags.contains("подтверждена"))
    }

    @Test
    fun decodeIntermittent() {
        val d = VagCodes.decode(0x0232, 0x20)
        assertFalse(d.active)
        assertTrue(d.statusFlags.first().contains("была ранее"))
    }

    @Test
    fun parseFramesTest() {
        val frames = parseFrames(
            listOf(
                "219 00 D0 00 03 B9 04 01",
                "NO DATA",
                "7E8 06 41 00 18 3F 80 01",
                "SEARCHING...",
                "?",
            )
        )
        assertEquals(2, frames.size)
        assertEquals(0x219, frames[0].id)
        assertEquals(7, frames[0].data.size)
        assertEquals(0x7E8, frames[1].id)
    }

    @Test
    fun splitSingleFrame() {
        val frames = Tp20.splitMessage(byteArrayOf(0x18, 0x02, 0xFF.toByte(), 0x00), 15)
        assertEquals(1, frames.size)
        assertEquals(1, frames[0].first)
        assertTrue(frames[0].second.contentEquals(hexToBytes("00041802FF00")))
    }

    @Test
    fun splitMultiblock() {
        val payload = ByteArray(20) { it.toByte() }
        val frames = Tp20.splitMessage(payload, 2)
        assertEquals(4, frames.size)
        assertEquals(1, frames[1].first)
        assertEquals(1, frames[3].first)
    }

    @Test
    fun timing() {
        assertEquals(100.0, Tp20.timingMs(0x8A), 0.001)
        assertEquals(10.0, Tp20.timingMs(0x4A), 0.001)
        assertEquals(6.3, Tp20.timingMs(0x3F), 0.001)
    }

    @Test
    fun isoTpMultiframe() {
        val frames = listOf(
            com.tiguan.diag.protocol.CanFrame(0x7E8, hexToBytes("1014490201575647")),
            com.tiguan.diag.protocol.CanFrame(0x7E8, hexToBytes("215A5A5A354E5A39")),
            com.tiguan.diag.protocol.CanFrame(0x7E8, hexToBytes("2257303133383638")),
        )
        val msg = Obd.isoTpMessage(frames)!!
        assertTrue(msg.copyOfRange(0, 3).contentEquals(byteArrayOf(0x49, 0x02, 0x01)))
        assertEquals("WVGZZZ5NZ9W013868", String(msg.copyOfRange(3, msg.size), Charsets.US_ASCII))
    }
}

class MockSessionTests {
    private lateinit var s: DiagSession

    private fun mockElm() = (s.elm!!.transport as MockTransport).elm

    @Before
    fun setUp() {
        s = DiagSession()
        s.connect(MockTransport(), "mock")
    }

    @After
    fun tearDown() {
        s.disconnect()
    }

    @Test
    fun connectStatus() {
        val st = s.status()
        assertTrue(st.connected)
        assertTrue(st.version.contains("ELM327"))
        assertNotNull(st.voltage)
        assertEquals(14.2, st.voltage!!, 0.01)
    }

    @Test
    fun scanFindsModules() {
        val mods = s.scan()
        val addrs = mods.map { it.addr }
        assertEquals(24, mods.size)
        assertTrue(addrs.contains(0x01))
        assertTrue(addrs.contains(0x17))
        assertTrue(addrs.contains(0x19))
    }

    @Test
    fun readClusterDtcs() {
        val res = s.readDtcs(listOf(0x17))[0]
        assertNull(res.error)
        assertEquals(1, res.count)
        assertEquals(1, res.dtcs.size)
        assertEquals("00562", res.dtcs[0].vag)
        assertTrue(res.dtcs[0].active)
    }

    @Test
    fun clearClusterDtcs() {
        val res = s.clearDtcs(listOf(0x17))[0]
        assertTrue(res.error, res.ok)
        assertTrue(res.remaining.isEmpty())
        val after = s.readDtcs(listOf(0x17))[0]
        assertEquals(0, after.count)
        assertTrue(after.dtcs.isEmpty())
    }

    @Test
    fun clearOnlyRequestedModule() {
        val engineModule = mockElm().modules.getValue(0x01)
        engineModule.dtcs.add(0x41A4 to 0x29) // VAG 16804 = P0420
        s.clearDtcs(listOf(0x17))
        val engine = s.readDtcs(listOf(0x01))[0]
        assertEquals(listOf("16804"), engine.dtcs.map { it.vag })
        assertEquals("P0420", engine.dtcs[0].sae)
    }

    @Test
    fun readAllModules() {
        val results = s.readDtcs()
        assertEquals(24, results.size)
        assertTrue(results.none { it.error != null })
        val withCodes = results.filter { it.dtcs.isNotEmpty() }
        assertEquals(listOf(0x17), withCodes.map { it.addr })
    }

    @Test
    fun multiframeDtcResponse() {
        val cluster = mockElm().modules.getValue(0x17)
        cluster.dtcs.clear()
        for (i in 0 until 8) cluster.dtcs.add((0x0200 + i) to 0x29)
        val res = s.readDtcs(listOf(0x17))[0]
        assertNull(res.error)
        assertEquals(8, res.count)
        assertEquals(8, res.dtcs.size)
        assertFalse(res.truncated)
        val expected = (0 until 8).map { String.format(Locale.ROOT, "%05d", 0x0200 + it) }
        assertEquals(expected, res.dtcs.map { it.vag })
    }

    @Test
    fun clearAll() {
        val res = s.clearDtcs()
        assertEquals(24, res.size)
        assertTrue(res.all { it.ok })
        assertEquals(0, s.readDtcs(listOf(0x17))[0].count)
    }

    @Test
    fun obdPoll() {
        val out = s.obdPoll()
        assertEquals(MOCK_VIN, out.vin)
        val values = out.values.associateBy { it.key }
        assertTrue(values.containsKey("oil_temp"))
        assertTrue(values.containsKey("rpm"))
        assertTrue(values.containsKey("coolant"))
        assertEquals(800.0, values.getValue("rpm").value, 1.0)
        assertEquals(90.0, values.getValue("coolant").value, 0.1)
        assertEquals(88.0, values.getValue("oil_temp").value, 3.0)
        assertEquals(14.1, values.getValue("vbat").value, 0.05)
    }

    @Test
    fun obdDtcsAndClear() {
        mockElm().engine.dtcs.add(0x04 to 0x20)
        val d = s.obdDtcs()
        assertEquals(listOf("P0420"), d.stored)
        val out = s.obdClear()
        assertTrue(out.ok)
        assertTrue(out.stored.isEmpty())
    }

    @Test
    fun logRecordsExchange() {
        s.scan()
        val text = s.logText()
        assertTrue(text.contains(">> ATZ"))
        assertTrue(text.contains("ATSP6"))
        assertTrue(text.contains("<<"))
    }
}