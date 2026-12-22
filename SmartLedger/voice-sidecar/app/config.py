"""Configuration for the local voice sidecar (ASR + VAD + endpointing)."""
from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def _env_int(name: str, default: int) -> int:
    try:
        return int(float(os.environ.get(name, default)))
    except ValueError:
        return default


def _env_float(name: str, default: float) -> float:
    try:
        return float(os.environ.get(name, default))
    except ValueError:
        return default


@dataclass
class Settings:
    host: str = os.environ.get("VOICE_SIDECAR_HOST", "127.0.0.1")
    port: int = _env_int("VOICE_SIDECAR_PORT", 8767)

    # Model files are intentionally kept outside Git (large external asset).
    # Can be pointed to the existing ASR research deployment or a local copy.
    asr_model_dir: Path = Path(
        os.environ.get(
            "ASR_MODEL_DIR",
            "/home/zephyr/Projects/Agent/test/asr-test/instance/X-ASR/X-ASR-zh-en/"
            "deployment/models/x-asr-480ms",
        )
    )
    asr_num_threads: int = _env_int("ASR_NUM_THREADS", 4)

    vad_backend: str = os.environ.get("VAD_BACKEND", "auto")
    silero_vad_model: Path = Path(
        os.environ.get("SILERO_VAD_MODEL", str(ROOT / "models" / "silero_vad.onnx"))
    )
    silero_threshold: float = _env_float("SILERO_VAD_THRESHOLD", 0.5)
    silero_min_silence_s: float = _env_float("SILERO_MIN_SILENCE_S", 0.2)
    silero_min_speech_s: float = _env_float("SILERO_MIN_SPEECH_S", 0.1)

    vad_speech_rms: float = _env_float("VAD_SPEECH_RMS", 0.010)
    vad_continue_ratio: float = _env_float("VAD_CONTINUE_RATIO", 0.65)
    vad_barge_rms: float = _env_float("VAD_BARGE_RMS", 0.035)
    vad_min_speech_ms: int = _env_int("VAD_MIN_SPEECH_MS", 200)
    vad_barge_min_speech_ms: int = _env_int("VAD_BARGE_MIN_SPEECH_MS", 300)
    vad_endpoint_silence_ms: int = _env_int("VAD_ENDPOINT_SILENCE_MS", 600)
    vad_endpoint_grace_ms: int = _env_int("VAD_ENDPOINT_GRACE_MS", 300)
    vad_preroll_ms: int = _env_int("VAD_PREROLL_MS", 400)
    vad_tail_pad_ms: int = _env_int("VAD_TAIL_PAD_MS", 800)
    vad_max_turn_ms: int = _env_int("VAD_MAX_TURN_MS", 20000)

    frame_ms: int = 100
    sample_rate: int = 16000
    tts_sample_rate: int = 24000

    @property
    def frame_samples(self) -> int:
        return self.sample_rate * self.frame_ms // 1000

    @property
    def frame_bytes(self) -> int:
        return self.frame_samples * 2


settings = Settings()
