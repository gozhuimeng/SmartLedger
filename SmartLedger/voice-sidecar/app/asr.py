"""Local CPU streaming ASR using sherpa-onnx X-ASR-zh-en 480ms."""
from __future__ import annotations

import re
import time
from pathlib import Path

import numpy as np
import sherpa_onnx

_CJK_RANGE = r"\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff"
_CJK_PUNCT = re.escape("，。！？；：、（）《》〈〉【】「」『』“”‘’")
_ASCII_PUNCT_NO_LEADING_SPACE = re.escape(",.!?;:%)]}")


def _normalize_cjk_spacing(text: str) -> str:
    text = re.sub(rf"(?<=[{_CJK_RANGE}])\s+(?=[{_CJK_RANGE}])", "", text)
    text = re.sub(rf"(?<=[{_CJK_RANGE}])\s+(?=[{_CJK_PUNCT}])", "", text)
    text = re.sub(rf"(?<=[{_CJK_PUNCT}])\s+(?=[{_CJK_RANGE}])", "", text)
    text = re.sub(rf"(?<=[{_CJK_PUNCT}])\s+(?=[{_CJK_PUNCT}])", "", text)
    text = re.sub(rf"\s+(?=[{_ASCII_PUNCT_NO_LEADING_SPACE}])", "", text)
    return text


def format_asr_text(text: str) -> str:
    return _normalize_cjk_spacing((text or "").strip())


class LocalStreamingASR:
    """Loads one recognizer at startup; every user turn creates a fresh stream."""

    def __init__(self, model_dir: str | Path, num_threads: int = 4) -> None:
        model_dir = Path(model_dir)
        started = time.perf_counter()
        self.recognizer = sherpa_onnx.OnlineRecognizer.from_transducer(
            tokens=str(model_dir / "tokens.txt"),
            encoder=str(model_dir / "encoder.int8.onnx"),
            decoder=str(model_dir / "decoder.onnx"),
            joiner=str(model_dir / "joiner.int8.onnx"),
            num_threads=num_threads,
            sample_rate=16000,
            feature_dim=80,
            decoding_method="greedy_search",
            provider="cpu",
            model_type="zipformer2",
            enable_endpoint_detection=False,
        )
        self.load_seconds = round(time.perf_counter() - started, 3)

    def warmup(self) -> None:
        """Run one tiny dummy stream once so the first real turn avoids cold caches."""
        stream = self.create_stream()
        self.accept(stream, np.zeros(1600, dtype=np.float32))
        self.decode(stream)
        self.finish(stream)

    def create_stream(self):
        return self.recognizer.create_stream()

    def accept(self, stream, samples: np.ndarray) -> None:
        stream.accept_waveform(16000, np.asarray(samples, dtype=np.float32).reshape(-1))

    def decode(self, stream) -> str:
        while self.recognizer.is_ready(stream):
            self.recognizer.decode_stream(stream)
        return format_asr_text(self.recognizer.get_result(stream))

    def finish(self, stream) -> str:
        stream.input_finished()
        while self.recognizer.is_ready(stream):
            self.recognizer.decode_stream(stream)
        return format_asr_text(self.recognizer.get_result(stream))
