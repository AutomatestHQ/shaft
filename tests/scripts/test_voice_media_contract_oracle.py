"""Deterministic unittest suite for voice_media_contract_oracle ([VST-SH-E1])."""
from __future__ import annotations

import hashlib
import importlib.util
import math
import struct
import sys
import unittest
from pathlib import Path

MOD_PATH = Path(__file__).resolve().parents[2] / "scripts" / "ci" / "voice_media_contract_oracle.py"
_SPEC = importlib.util.spec_from_file_location("voice_media_contract_oracle", MOD_PATH)
assert _SPEC and _SPEC.loader
vmo = importlib.util.module_from_spec(_SPEC)
sys.modules[_SPEC.name] = vmo
_SPEC.loader.exec_module(vmo)


def _tone_wav(duration_s: float = 1.0, amplitude: int = 2000, sr: int = 16000) -> bytes:
    n = int(duration_s * sr)
    samples = [int(amplitude * math.sin(2.0 * math.pi * 440.0 * i / sr)) for i in range(n)]
    pcm = struct.pack(f"<{n}h", *samples)
    hdr = struct.pack("<4sI4s4sIHHIIHH4sI", b"RIFF", 36 + len(pcm), b"WAVE", b"fmt ", 16, 1, 1, sr, sr * 2, 2, 16, b"data", len(pcm))
    return hdr + pcm


class VoiceMediaContractOracleTests(unittest.TestCase):
    def test_pcm16_wav_sha256_quiet_speech_and_chunk_validation(self) -> None:
        tone = _tone_wav(1.0, amplitude=1500)
        self.assertTrue(vmo.verify_pcm16_wav_fixture(tone, expected_sha256=hashlib.sha256(tone).hexdigest())["ok"])

        silent = _tone_wav(1.0, amplitude=0)
        self.assertIn("SILENT_OR_DROPPED_QUIET_SPEECH", vmo.verify_pcm16_wav_fixture(silent)["errors"])

        meta = b"metadata!"
        padded_meta = meta + (b"\x00" if len(meta) % 2 else b"")
        list_chunk = b"LIST" + struct.pack("<I", len(meta)) + padded_meta
        wav_with_meta = b"RIFF" + struct.pack("<I", len(tone) - 8 + len(list_chunk)) + b"WAVE" + list_chunk + tone[12:]
        self.assertTrue(vmo.verify_pcm16_wav_fixture(wav_with_meta)["ok"])

        bad_size = bytearray(tone)
        struct.pack_into("<I", bad_size, 4, 999999)
        self.assertIn("INVALID_RIFF_SIZE", vmo.verify_pcm16_wav_fixture(bytes(bad_size))["errors"])

        bad_align = bytearray(tone)
        struct.pack_into("<H", bad_align, 32, 0)
        self.assertIn("UNSUPPORTED_PCM_FORMAT", vmo.verify_pcm16_wav_fixture(bytes(bad_align))["errors"])

        self.assertIn("INVALID_DURATION_BOUNDS", vmo.verify_pcm16_wav_fixture(tone, min_duration_s=float("nan"))["errors"])
        odd_pcm = tone[44:-1]
        odd_wav = struct.pack("<4sI4s4sIHHIIHH4sI", b"RIFF", 36 + len(odd_pcm) + 1, b"WAVE", b"fmt ", 16, 1, 1, 16000, 32000, 2, 16, b"data", len(odd_pcm)) + odd_pcm + b"\x00"
        self.assertIn("UNALIGNED_PCM_DATA", vmo.verify_pcm16_wav_fixture(odd_wav)["errors"])
        self.assertIn("INVALID_DURATION_BOUNDS", vmo.verify_pcm16_wav_fixture(tone, min_duration_s=10**400)["errors"])

    def test_dub_timeline_overlap_falsy_speaker_and_4944_stream_window(self) -> None:
        ok = vmo.verify_dub_timeline_and_ttfa(
            [{"start_s": 0.0, "end_s": 1.5, "speaker_id": 0}, {"start_s": 1.0, "end_s": 2.5, "speaker_id": None}],
            stream_first_chunk_chars=240,
            stream_ttfa_ms=380.0,
        )
        self.assertTrue(ok["ok"], ok)

        bad = vmo.verify_dub_timeline_and_ttfa(
            [{"start_s": 0.0, "end_s": 2.0, "speaker_id": "s1"}, {"start_s": 1.5, "end_s": 3.0, "speaker_id": "s1"}],
            stream_first_chunk_chars=800,
        )
        self.assertIn("STREAM_FIRST_CHUNK_EXCEEDS_SENTENCE_WINDOW_4944", bad["errors"])
        self.assertIn("SPEAKER_SELF_OVERLAP:s1:1", bad["errors"])

        nested = vmo.verify_dub_timeline_and_ttfa(
            [{"start_s": 0.0, "end_s": 5.0, "speaker_id": "s1"}, {"start_s": 1.0, "end_s": 2.0, "speaker_id": "s1"}, {"start_s": 2.5, "end_s": 3.0, "speaker_id": "s1"}],
        )
        self.assertIn("SPEAKER_SELF_OVERLAP:s1:2", nested["errors"])

        cascade = vmo.verify_dub_timeline_and_ttfa(
            [{"start_s": 5.0, "end_s": 2.0, "speaker_id": "s1"}, {"start_s": 2.5, "end_s": 3.5, "speaker_id": "s2"}],
        )
        self.assertEqual(cascade["errors"], ["INVALID_SEGMENT_SPAN:0"])
        self.assertIn("STREAM_TTFA_SLA_BREACHED", vmo.verify_dub_timeline_and_ttfa([], stream_ttfa_ms=10**400)["errors"])

    def test_calltime_sysmodules_binding_detector_static_relative_and_dynamic(self) -> None:
        leaky = (
            "import builtins, importlib\n"
            "def f():\n"
            "    from core import job_store\n"
            "    from .core import db\n"
            "    from . import services\n"
            "    importlib.import_module('core.cache')\n"
            "    importlib.import_module(name='core.cfg')\n"
            "    importlib.import_module('.core', __package__)\n"
            "    builtins.__import__('services.auth')\n"
            "    fn = lambda: __import__('services.jobs')\n"
            "    return job_store, db, services, fn\n"
        )
        r = vmo.detect_calltime_sysmodules_binding_hazard(leaky)
        self.assertFalse(r["ok"])
        self.assertEqual(r["calltime_import_lines"], [3, 4, 5, 6, 7, 8, 9, 10])

        clean = (
            "from core import job_store\n"
            "def doc_only():\n"
            '    """from core import fake"""\n'
            "    from core_utils import helper\n"
            "    return job_store, helper\n"
        )
        self.assertTrue(vmo.detect_calltime_sysmodules_binding_hazard(clean)["ok"])


if __name__ == "__main__":
    unittest.main()
