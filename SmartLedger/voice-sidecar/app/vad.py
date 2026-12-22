"""Adaptive energy VAD + Silero neural VAD wrapper."""
from __future__ import annotations

from pathlib import Path

import numpy as np


class SileroVAD:
    """Frame-accumulating wrapper around sherpa-onnx VoiceActivityDetector."""

    def __init__(
        self,
        model_path: str | Path,
        *,
        threshold: float = 0.5,
        min_silence_duration: float = 0.2,
        min_speech_duration: float = 0.1,
        window_size: int = 512,
    ) -> None:
        import sherpa_onnx

        cfg = sherpa_onnx.VadModelConfig()
        cfg.silero_vad.model = str(model_path)
        cfg.silero_vad.threshold = float(threshold)
        cfg.silero_vad.min_silence_duration = float(min_silence_duration)
        cfg.silero_vad.min_speech_duration = float(min_speech_duration)
        cfg.silero_vad.window_size = int(window_size)
        cfg.sample_rate = 16000
        cfg.num_threads = 1
        cfg.provider = "cpu"
        self.window_size = int(window_size)
        self._buf = np.zeros(0, dtype=np.float32)
        self._vad = sherpa_onnx.VoiceActivityDetector(cfg, buffer_size_in_seconds=30)

    def feed(self, samples: np.ndarray) -> bool:
        arr = np.asarray(samples, dtype=np.float32).reshape(-1)
        if arr.size:
            self._buf = np.concatenate([self._buf, arr])
        speech = False
        while self._buf.size >= self.window_size:
            win = self._buf[: self.window_size]
            self._buf = self._buf[self.window_size :]
            self._vad.accept_waveform(win)
            if self._vad.is_speech_detected():
                speech = True
            # Only the frame-level flag is used; discard emitted segments.
            while not self._vad.empty():
                self._vad.pop()
        return speech


def frame_rms(samples: np.ndarray) -> float:
    if samples.size == 0:
        return 0.0
    arr = np.asarray(samples, dtype=np.float32)
    return float(np.sqrt(np.mean(arr * arr)))


class EnergyVAD:
    def __init__(
        self,
        speech_rms_min: float = 0.010,
        barge_rms_min: float = 0.035,
        continue_ratio: float = 0.65,
    ) -> None:
        self.speech_rms_min = speech_rms_min
        self.barge_rms_min = barge_rms_min
        self.continue_ratio = continue_ratio
        self.noise_floor = 0.003

    def normal_threshold(self) -> float:
        return max(self.speech_rms_min, self.noise_floor * 3.0)

    def barge_threshold(self) -> float:
        return max(self.barge_rms_min, self.noise_floor * 6.0)

    def continue_threshold(self, active_threshold: float) -> float:
        return max(0.004, active_threshold * self.continue_ratio)

    def update_noise_floor(self, rms: float) -> None:
        clipped = min(rms, 0.02)
        self.noise_floor = max(0.0005, min(0.02, 0.98 * self.noise_floor + 0.02 * clipped))
