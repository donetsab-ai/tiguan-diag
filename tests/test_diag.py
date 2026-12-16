import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))

from tgdiag import obd, vagcodes  # noqa: E402
from tgdiag.diag import DiagSession  # noqa: E402
from tgdiag.elm import parse_frames  # noqa: E402
from tgdiag.tp20 import split_message, timing_ms  # noqa: E402


class CodeTests(unittest.TestCase):
    def test_vag_code_format(self):
        self.assertEqual(vagcodes.vag_code(0x0232), "00562")
        self.assertEqual(vagcodes.vag_code(0x412C), "16684")

    def test_sae_from_vag(self):
        self.assertEqual(vagcodes.sae_from_vag(16684), "P0300")
        self.assertEqual(vagcodes.sae_from_vag(16804), "P0420")
        self.assertEqual(vagcodes.sae_from_vag(16916), "P0532")
        self.assertIsNone(vagcodes.sae_from_vag(562))

    def test_decode_oil_sensor(self):
        d = vagcodes.decode(0x0232, 0x29)
        self.assertEqual(d["vag"], "00562")
        self.assertIsNone(d["sae"])
        self.assertTrue(d["active"])
        self.assertIn("G266", d["title"])
        self.assertIn("Torque", d["hint"])
        self.assertIn("активна сейчас", d["status_flags"])
        self.assertIn("подтверждена", d["status_flags"])

    def test_decode_intermittent(self):
        d = vagcodes.decode(0x0232, 0x20)
        self.assertFalse(d["active"])
        self.assertIn("была ранее", d["status_flags"][0])

    def test_parse_frames(self):
        frames = parse_frames([
            "219 00 D0 00 03 B9 04 01",
            "NO DATA",
            "7E8 06 41 00 18 3F 80 01",
            "SEARCHING...",
            "?",
        ])
        self.assertEqual(len(frames), 2)
        self.assertEqual(frames[0][0], 0x219)
        self.assertEqual(len(frames[0][1]), 7)
        self.assertEqual(frames[1][0], 0x7E8)

    def test_split_single_frame(self):
        frames = split_message(b"\x18\x02\xFF\x00", 15)
        self.assertEqual(frames, [(1, b"\x00\x04\x18\x02\xFF\x00")])

    def test_split_multiblock(self):
        payload = bytes(range(20))
        frames = split_message(payload, 2)
        self.assertEqual(len(frames), 4)          # 22 байта -> 4 кадра по 7
        self.assertEqual(frames[1][0], 1)          # конец блока из 2 кадров
        self.assertEqual(frames[3][0], 1)          # последний кадр

    def test_timing(self):
        self.assertAlmostEqual(timing_ms(0x8A), 100.0)
        self.assertAlmostEqual(timing_ms(0x4A), 10.0)
        self.assertAlmostEqual(timing_ms(0xFF & 0x3F), 6.3)

    def test_iso_tp_multiframe(self):
        frames = [
            (0x7E8, bytes.fromhex("1014490201" + "575647")),
            (0x7E8, bytes.fromhex("215A5A5A354E5A39")),
            (0x7E8, bytes.fromhex("2257303133383638")),
        ]
        msg = obd.iso_tp_message(frames)
        self.assertEqual(msg[:3], b"\x49\x02\x01")
        self.assertEqual(msg[3:].decode("ascii"), "WVGZZZ5NZ9W013868")


class MockSessionTests(unittest.TestCase):
    def setUp(self):
        self.s = DiagSession()
        self.s.connect("mock")

    def tearDown(self):
        self.s.disconnect()

    def test_connect_status(self):
        st = self.s.status()
        self.assertTrue(st["connected"])
        self.assertIn("ELM327", st["version"])
        self.assertAlmostEqual(st["voltage"], 14.2)

    def test_scan_finds_modules(self):
        mods = self.s.scan()
        addrs = [m["addr"] for m in mods]
        self.assertEqual(len(mods), 24)
        self.assertIn(0x01, addrs)
        self.assertIn(0x17, addrs)
        self.assertIn(0x19, addrs)

    def test_read_cluster_dtcs(self):
        res = self.s.read_dtcs([0x17])[0]
        self.assertIsNone(res["error"])
        self.assertEqual(res["count"], 1)
        self.assertEqual(len(res["dtcs"]), 1)
        self.assertEqual(res["dtcs"][0]["vag"], "00562")
        self.assertTrue(res["dtcs"][0]["active"])

    def test_clear_cluster_dtcs(self):
        res = self.s.clear_dtcs([0x17])[0]
        self.assertTrue(res["ok"], res["error"])
        self.assertEqual(res["remaining"], [])
        after = self.s.read_dtcs([0x17])[0]
        self.assertEqual(after["count"], 0)
        self.assertEqual(after["dtcs"], [])

    def test_clear_only_requested_module(self):
        mock_elm = self.s.elm.t.elm
        mock_elm.modules[0x01].dtcs = [(0x41A4, 0x29)]   # VAG 16804 = P0420
        self.s.clear_dtcs([0x17])
        engine = self.s.read_dtcs([0x01])[0]
        self.assertEqual([d["vag"] for d in engine["dtcs"]], ["16804"])
        self.assertEqual(engine["dtcs"][0]["sae"], "P0420")

    def test_read_all_modules(self):
        results = self.s.read_dtcs()
        self.assertEqual(len(results), 24)
        self.assertEqual([r for r in results if r["error"]], [])
        with_codes = [r for r in results if r["dtcs"]]
        self.assertEqual([r["addr"] for r in with_codes], [0x17])

    def test_multiframe_dtc_response(self):
        mock_elm = self.s.elm.t.elm
        mock_elm.modules[0x17].dtcs = [(0x0200 + i, 0x29) for i in range(8)]
        res = self.s.read_dtcs([0x17])[0]
        self.assertIsNone(res["error"])
        self.assertEqual(res["count"], 8)
        self.assertEqual(len(res["dtcs"]), 8)
        self.assertFalse(res["truncated"])
        self.assertEqual([d["vag"] for d in res["dtcs"]], [f"{0x0200 + i:05d}" for i in range(8)])

    def test_clear_all(self):
        res = self.s.clear_dtcs()
        self.assertEqual(len(res), 24)
        self.assertTrue(all(r["ok"] for r in res))
        self.assertEqual(self.s.read_dtcs([0x17])[0]["count"], 0)

    def test_obd_poll(self):
        out = self.s.obd_poll()
        self.assertEqual(out["vin"], "WVGZZZ5NZ9W013868")
        values = {v["key"]: v for v in out["values"]}
        self.assertIn("oil_temp", values)
        self.assertIn("rpm", values)
        self.assertIn("coolant", values)
        self.assertAlmostEqual(values["rpm"]["value"], 800.0, delta=1.0)
        self.assertAlmostEqual(values["coolant"]["value"], 90.0, delta=0.1)
        self.assertAlmostEqual(values["oil_temp"]["value"], 88.0, delta=3.0)
        self.assertAlmostEqual(values["vbat"]["value"], 14.1, delta=0.05)

    def test_obd_dtcs_and_clear(self):
        mock_elm = self.s.elm.t.elm
        mock_elm.engine.dtcs = [(0x04, 0x20)]
        d = self.s.obd_dtcs()
        self.assertEqual(d["stored"], ["P0420"])
        out = self.s.obd_clear()
        self.assertTrue(out["ok"])
        self.assertEqual(out["stored"], [])

    def test_log_records_exchange(self):
        self.s.scan()
        text = self.s.log_text()
        self.assertIn(">> ATZ", text)
        self.assertIn("ATSP6", text)
        self.assertIn("<<", text)


if __name__ == "__main__":
    unittest.main(verbosity=2)
