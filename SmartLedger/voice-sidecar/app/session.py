"""Per-connection VAD -> ASR streaming session.

The browser/Java side sends 16kHz mono PCM16 frames (100ms recommended) and a
small JSON control protocol. This sidecar never calls LLM/TTS; it only owns
VAD, endpointing and X-ASR streaming recognition.
"""
from __future__ import annotations

import json
import logging
import re
import time
from collections import deque
from typing import Any

import numpy as np

from .asr import LocalStreamingASR
from .config import Settings
from .vad import EnergyVAD, SileroVAD, frame_rms

logger = logging.getLogger("smartledger.voice.sidecar")

_TERMINAL_PUNCT_RE = re.compile(r"[。！？!?](?:[”’」』）)\]】\"']*)$")


def _short(text: str, limit: int = 120) -> str:
    text = (text or "").replace("\n", " ")
    return text if len(text) <= limit else text[:limit] + "…"


class VoiceSidecarSession:
    def __init__(self, websocket: Any, asr: LocalStreamingASR, settings: Settings) -> None:
        self.ws = websocket
        self.asr = asr
        self.settings = settings
        self.closed = False

        self._audio_buf = bytearray()
        self.frame_samples = settings.frame_samples
        self.frame_bytes = settings.frame_bytes

        self.vad = EnergyVAD(
            speech_rms_min=settings.vad_speech_rms,
            barge_rms_min=settings.vad_barge_rms,
            continue_ratio=settings.vad_continue_ratio,
        )
        self.silero_vad: SileroVAD | None = None
        self.vad_backend = "energy"
        self._setup_vad_backend(settings.vad_backend)

        self.pre_roll: deque[np.ndarray] = deque(
            maxlen=max(1, settings.vad_preroll_ms // settings.frame_ms)
        )
        self.candidate_ms = 0

        self.busy = False
        self.ptt_mode = False
        self.user_active = False
        self.asr_stream = None
        self.asr_turn_id = 0
        self._turn_counter = 0
        self.user_partial = ""
        self.turn_elapsed_ms = 0
        self.trailing_silence_ms = 0
        self.continue_threshold = self.vad.continue_threshold(self.vad.normal_threshold())
        self._user_started_at: float | None = None
        self._first_partial_at: float | None = None
        self._endpoint_reason = ""

    def _setup_vad_backend(self, requested: str) -> None:
        requested = requested if requested in {"auto", "silero", "energy"} else "auto"
        actual = "energy"
        vad_obj: SileroVAD | None = None
        if requested in {"auto", "silero"}:
            model_path = self.settings.silero_vad_model
            if model_path.is_file():
                try:
                    vad_obj = SileroVAD(
                        model_path,
                        threshold=self.settings.silero_threshold,
                        min_silence_duration=self.settings.silero_min_silence_s,
                        min_speech_duration=self.settings.silero_min_speech_s,
                    )
                    actual = "silero"
                except Exception as exc:  # noqa: BLE001
                    logger.warning("failed to init Silero VAD (%s); falling back to energy", exc)
            elif requested == "silero":
                logger.warning("Silero VAD requested but model missing: %s", model_path)
        self.vad_backend = actual
        self.silero_vad = vad_obj
        logger.info("VAD backend: requested=%s actual=%s model=%s", requested, actual, self.settings.silero_vad_model)

    async def send_json(self, obj: dict) -> None:
        if self.closed:
            return
        try:
            await self.ws.send(json.dumps(obj, ensure_ascii=False))
        except Exception as exc:  # noqa: BLE001
            if not self.closed:
                logger.warning("sidecar send failed: %s", exc)
            self.closed = True

    async def send_ready(self) -> None:
        await self.send_json(
            {
                "type": "ready",
                "sampleRate": self.settings.sample_rate,
                "ttsSampleRate": self.settings.tts_sample_rate,
                "frameMs": self.settings.frame_ms,
                "vadBackend": self.vad_backend,
                "asrModel": self.settings.asr_model_dir.name,
            }
        )

    async def handle_control(self, payload: dict) -> None:
        msg_type = payload.get("type")
        if msg_type == "ping":
            await self.send_json({"type": "pong"})
            return
        if msg_type == "set_busy":
            self.busy = bool(payload.get("busy"))
            logger.debug("busy -> %s", self.busy)
            return
        if msg_type == "set_ptt":
            self.ptt_mode = bool(payload.get("enabled"))
            logger.info("push-to-talk mode -> %s", self.ptt_mode)
            return
        if msg_type == "asr_finalize":
            if self.user_active:
                self._endpoint_reason = "finalize"
                await self._end_user_turn()
            else:
                # 通知客户端当前没有可收尾的语音，避免语音输入按钮停在等待状态。
                await self.send_json({"type": "asr_final", "turnId": self.asr_turn_id, "text": ""})
            return
        if msg_type == "reset":
            await self._reset_audio_state()
            return
        logger.debug("unknown sidecar control: %s", msg_type)

    async def _reset_audio_state(self) -> None:
        self.pre_roll.clear()
        self._audio_buf.clear()
        self.candidate_ms = 0
        self.user_active = False
        self.asr_stream = None
        self.user_partial = ""
        self.turn_elapsed_ms = 0
        self.trailing_silence_ms = 0
        self._endpoint_reason = ""
        self._first_partial_at = None

    async def feed_audio(self, data: bytes) -> None:
        if self.closed or not data:
            return
        self._audio_buf.extend(data)
        while len(self._audio_buf) >= self.frame_bytes:
            raw = bytes(self._audio_buf[: self.frame_bytes])
            del self._audio_buf[: self.frame_bytes]
            samples = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
            await self._process_frame(samples)

    async def _process_frame(self, samples: np.ndarray) -> None:
        rms = frame_rms(samples)
        now = time.monotonic()
        silero_speech = False
        if self.vad_backend == "silero" and self.silero_vad is not None:
            try:
                silero_speech = self.silero_vad.feed(samples)
            except Exception as exc:  # noqa: BLE001
                logger.error("Silero VAD failed, falling back to energy: %s", exc)
                self.vad_backend = "energy"
                self.silero_vad = None

        if not self.user_active:
            self.pre_roll.append(samples.copy())
            using_barge = self.busy
            threshold = self.vad.barge_threshold() if using_barge else self.vad.normal_threshold()
            if self.vad_backend == "silero":
                speech_flag = bool(silero_speech)
                if using_barge:
                    speech_flag = speech_flag and rms >= threshold
            else:
                speech_flag = rms >= threshold

            if speech_flag:
                self.candidate_ms += self.settings.frame_ms
            else:
                self.candidate_ms = 0
                if not self.busy:
                    self.vad.update_noise_floor(rms)

            min_ms = self.settings.vad_barge_min_speech_ms if using_barge else self.settings.vad_min_speech_ms
            if self.candidate_ms >= min_ms:
                if self.busy:
                    await self.send_json({"type": "barge_in"})
                await self._begin_user_turn(now=now, preroll_chunks=list(self.pre_roll))
            return

        # A user turn is in progress: feed its private ASR stream.
        assert self.asr_stream is not None
        self.asr.accept(self.asr_stream, samples)
        self.turn_elapsed_ms += self.settings.frame_ms
        if self.vad_backend == "silero":
            is_speech = bool(silero_speech)
        else:
            is_speech = rms >= self.continue_threshold
        if not is_speech:
            self.trailing_silence_ms += self.settings.frame_ms
        else:
            self.trailing_silence_ms = 0
            self._endpoint_reason = ""

        partial = self.asr.decode(self.asr_stream)
        if partial and partial != self.user_partial:
            self.user_partial = partial
            if self._first_partial_at is None:
                self._first_partial_at = time.monotonic()
            await self.send_json({"type": "asr_partial", "turnId": self.asr_turn_id, "text": partial})

        if self.turn_elapsed_ms >= self.settings.vad_max_turn_ms:
            self._endpoint_reason = "max_turn"
            await self._end_user_turn()
        elif not self.ptt_mode and self.trailing_silence_ms >= self.settings.vad_endpoint_silence_ms:
            current_partial = partial or self.user_partial
            if current_partial and _TERMINAL_PUNCT_RE.search(current_partial.rstrip()):
                self._endpoint_reason = "punctuation"
                await self._end_user_turn()
            elif self.trailing_silence_ms >= (
                self.settings.vad_endpoint_silence_ms + max(0, self.settings.vad_endpoint_grace_ms)
            ):
                self._endpoint_reason = (
                    "grace_timeout" if self.settings.vad_endpoint_grace_ms > 0 else "silence"
                )
                await self._end_user_turn()

    async def _begin_user_turn(self, *, now: float, preroll_chunks: list[np.ndarray]) -> None:
        self._turn_counter += 1
        self.asr_turn_id = self._turn_counter
        self.asr_stream = self.asr.create_stream()
        self.user_active = True
        self.user_partial = ""
        self.turn_elapsed_ms = 0
        self.trailing_silence_ms = 0
        self.candidate_ms = 0
        self._endpoint_reason = ""
        self._user_started_at = now
        self._first_partial_at = None
        self.continue_threshold = self.vad.continue_threshold(self.vad.normal_threshold())
        logger.info(
            "user turn %s start: vad=%s busy=%s preroll=%s",
            self.asr_turn_id,
            self.vad_backend,
            self.busy,
            len(preroll_chunks),
        )
        await self.send_json({"type": "user_start", "turnId": self.asr_turn_id})
        for chunk in preroll_chunks:
            self.asr.accept(self.asr_stream, chunk)
            self.turn_elapsed_ms += self.settings.frame_ms
        partial = self.asr.decode(self.asr_stream)
        if partial:
            self.user_partial = partial
            self._first_partial_at = time.monotonic()
            await self.send_json({"type": "asr_partial", "turnId": self.asr_turn_id, "text": partial})

    async def _end_user_turn(self) -> None:
        stream = self.asr_stream
        if stream is None:
            return
        turn_id = self.asr_turn_id
        endpoint_reason = self._endpoint_reason or "unknown"
        endpoint_t0 = time.monotonic()

        tail_chunks = max(0, self.settings.vad_tail_pad_ms // self.settings.frame_ms)
        for _ in range(tail_chunks):
            self.asr.accept(stream, np.zeros(self.frame_samples, dtype=np.float32))
            partial = self.asr.decode(stream)
            if partial and partial != self.user_partial:
                self.user_partial = partial
                await self.send_json({"type": "asr_partial", "turnId": turn_id, "text": partial})

        final_text = self.asr.finish(stream).strip()
        if not final_text:
            final_text = (self.user_partial or "").strip()
        if final_text and not any(ch.isalnum() for ch in final_text):
            final_text = ""

        finalize_ms = round((time.monotonic() - endpoint_t0) * 1000, 1)
        speech_ms = self.turn_elapsed_ms
        partials_latency = (
            round((self._first_partial_at - self._user_started_at) * 1000, 1)
            if self._first_partial_at is not None and self._user_started_at is not None
            else None
        )

        self.user_active = False
        self.asr_stream = None
        self.user_partial = ""
        self.turn_elapsed_ms = 0
        self.trailing_silence_ms = 0
        self.candidate_ms = 0
        self.pre_roll.clear()

        logger.info(
            "user turn %s final: text=%r speech_ms=%s first_partial_ms=%s tail_ms=%s reason=%s",
            turn_id,
            _short(final_text, 160),
            speech_ms,
            partials_latency,
            finalize_ms,
            endpoint_reason,
        )
        await self.send_json(
            {
                "type": "asr_final",
                "turnId": turn_id,
                "text": final_text,
                "metrics": {
                    "firstPartialMs": partials_latency,
                    "speechAudioMs": speech_ms,
                    "finalizeTailMs": finalize_ms,
                    "endpointSilenceMs": self.settings.vad_endpoint_silence_ms,
                    "endpointGraceMs": self.settings.vad_endpoint_grace_ms,
                    "endpointReason": endpoint_reason,
                    "vadBackend": self.vad_backend,
                    "tailPadMs": self.settings.vad_tail_pad_ms,
                },
            }
        )
