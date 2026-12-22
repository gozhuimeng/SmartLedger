"""SmartLedger local voice sidecar: warm X-ASR + Silero VAD/endpointing over WebSocket."""
from __future__ import annotations

import asyncio
import json
import logging
import signal
import time

from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosed

from .asr import LocalStreamingASR
from .config import settings
from .session import VoiceSidecarSession

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s: %(message)s",
)
logger = logging.getLogger("smartledger.voice.main")


async def handler(websocket) -> None:
    peer = getattr(websocket, "remote_address", "unknown")
    logger.info("sidecar client connected: %s", peer)
    session = VoiceSidecarSession(websocket, asr, settings)
    await session.send_ready()
    try:
        async for message in websocket:
            if isinstance(message, bytes):
                await session.feed_audio(message)
            else:
                try:
                    payload = json.loads(message)
                except Exception:
                    logger.warning("invalid control JSON from %s: %r", peer, message[:200])
                    continue
                if isinstance(payload, dict):
                    await session.handle_control(payload)
    except ConnectionClosed:
        pass
    except Exception as exc:  # noqa: BLE001
        logger.error("sidecar session error: %s: %s", type(exc).__name__, exc)
    finally:
        session.closed = True
        logger.info("sidecar client disconnected: %s", peer)


async def main() -> None:
    global asr
    started = time.perf_counter()
    asr = LocalStreamingASR(settings.asr_model_dir, num_threads=settings.asr_num_threads)
    asr.warmup()
    logger.info(
        "ASR loaded+warmed in %.3fs (model_load=%.3fs): %s",
        time.perf_counter() - started,
        asr.load_seconds,
        settings.asr_model_dir,
    )
    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, stop.set)
        except NotImplementedError:
            pass

    async with serve(handler, settings.host, settings.port, max_size=4 * 1024 * 1024):
        logger.info("voice sidecar listening on ws://%s:%s", settings.host, settings.port)
        await stop.wait()


asr: LocalStreamingASR

if __name__ == "__main__":
    asyncio.run(main())
