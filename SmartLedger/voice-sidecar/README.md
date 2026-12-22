# SmartLedger voice sidecar

本地 Python sidecar，仅负责 **X-ASR-zh-en 480ms 流式识别 + Silero VAD/端点检测**。
Java 后端通过本地 WebSocket（默认 `ws://127.0.0.1:8767`）调用，不直接暴露给浏览器。

## 启动

```bash
cd SmartLedger/voice-sidecar
uv sync --python 3.12
uv run python -m app.main
```

模型在进程启动时加载一次并预热，之后每个用户语音轮次只创建新的 ASR stream，避免每轮重新加载约 0.8s 的冷启动开销。

## 配置（环境变量）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `VOICE_SIDECAR_HOST` | `127.0.0.1` | 监听地址，仅本机 Java 后端访问 |
| `VOICE_SIDECAR_PORT` | `8767` | 监听端口 |
| `ASR_MODEL_DIR` | `/home/zephyr/Projects/Agent/test/asr-test/instance/X-ASR/X-ASR-zh-en/deployment/models/x-asr-480ms` | X-ASR 480ms int8 模型目录（外部大模型资产，不提交仓库） |
| `ASR_NUM_THREADS` | `4` | CPU 推理线程数 |
| `VAD_BACKEND` | `auto` | `auto` / `silero` / `energy` |
| `SILERO_VAD_MODEL` | `models/silero_vad.onnx` | Silero VAD 权重（项目内已包含） |
| `VAD_ENDPOINT_SILENCE_MS` | `600` | 判停静音 |
| `VAD_ENDPOINT_GRACE_MS` | `300` | 非句末标点时的额外宽限 |
| `VAD_TAIL_PAD_MS` | `800` | 判停后尾部补静音，避免吞末字 |
| `VAD_MIN_SPEECH_MS` | `200` | 常规开始说话最短语音 |
| `VAD_BARGE_MIN_SPEECH_MS` | `300` | 助手回复/播放中自动打断的最短语音 |
| `VAD_PREROLL_MS` | `400` | 句首回补缓冲 |
| `VAD_MAX_TURN_MS` | `20000` | 单轮最长语音 |

Java 侧通过 `application.yml` 的 `app.voice.*` 配置 sidecar 地址、TTS 与语音 LLM 参数；`VOICE_SIDECAR_URL` 可覆盖 sidecar 地址。

## WebSocket 协议（Java <-> sidecar）

Java 发送：

- 二进制帧：16kHz 单声道 PCM16（浏览器每 100ms 一帧 3200 字节）
- 文本 JSON：`{"type":"set_busy","busy":true|false}`、`{"type":"asr_finalize"}`、`{"type":"ping"}`

sidecar 返回文本 JSON：

- `ready`、`user_start`、`asr_partial`、`asr_final`
- `barge_in`：`set_busy=true` 时检测到用户持续说话，Java 取消当前 LLM/TTS 并进入新一轮
