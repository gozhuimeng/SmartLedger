# SmartLedger

智能记账应用，包含 Spring Boot 后端、Vue 3 前端与本地实时语音 sidecar。支持多用户记账、分类统计、AI 文字/实时语音助手、多草稿确认与上下文历史持久化。

## 主要功能

- 用户注册、登录与 JWT 鉴权，多用户数据按账户隔离
- 账单增删改查、筛选分页、收支统计与趋势分析
- 系统预置分类与用户自定义分类
- AI 文字助手：SSE 流式回复、工具调用、多草稿生成/修改/确认、上下文摘要压缩
- 实时语音助手：按住说话、流式 ASR、流式 LLM 与流式 TTS 播报
- 草稿与已入账账单卡片随聊天消息持久化，刷新或跨设备后可恢复
- 移动端适配、HTTPS 开发证书与局域网访问代理

## 项目结构

```text
SmartLedger/
├── SmartLedger/              # 后端：Spring Boot 4.2 + MyBatis-Plus + Spring AI
│   └── voice-sidecar/        # 本地语音 sidecar：X-ASR + Silero VAD
├── frontend/                 # 前端：Vue 3 + TypeScript + Vite 8 + Element Plus
└── docs/                     # 本地分析与设计文档（未纳入版本控制）
```

## 环境要求

- Java 17+
- Maven（可使用项目自带 `./mvnw`）
- Node.js 20.19+ 与 npm
- MySQL 8+
- Python 3.12 + `uv`（仅实时语音 sidecar 需要）
- 可用的 OpenAI 兼容 LLM / TTS 服务与本地 X-ASR 模型目录

## 后端启动

1. 复制环境变量模板并填写本地配置：

```bash
cp SmartLedger/.env.example SmartLedger/.env
```

`SmartLedger/.env` 会被后端自动按 UTF-8 加载，至少需要配置 `AI_BASE_URL`、`AI_API_KEY`、`DB_URL`、`DB_USERNAME`、`DB_PASSWORD`。
数据库首次启动时会自动执行 `db/schema.sql`、`db/data.sql` 与 `db/dev-data.sql`。

2. 启动后端：

```bash
cd SmartLedger
./mvnw spring-boot:run
```

默认监听 `http://localhost:8080`。开发环境会初始化测试账号 `test1`~`test4`（默认密码 `123456`）与示例数据。

3. 运行后端测试：

```bash
cd SmartLedger
./mvnw test
```

## 实时语音 sidecar

实时语音依赖本地 Python sidecar，Java 后端通过 `ws://127.0.0.1:8767` 调用，浏览器不直接访问 sidecar。

```bash
cd SmartLedger/voice-sidecar
uv sync --python 3.12
uv run python -m app.main
```

本地 X-ASR 模型目录可通过 `ASR_MODEL_DIR` 配置；VAD 默认使用 `models/silero_vad.onnx`。更多参数与 WebSocket 协议见 [`SmartLedger/voice-sidecar/README.md`](SmartLedger/voice-sidecar/README.md)。

## 前端启动

```bash
cd frontend
npm install
npm run dev
```

开发服务器默认监听 `0.0.0.0:5175`，并将 `/api` 与 `/ws` 代理到 `http://127.0.0.1:8080`。

如需局域网 HTTPS 访问，可生成本地自签证书（`frontend/certs/` 已被忽略）：

```bash
./frontend/scripts/generate-dev-cert.sh
```

生产构建与预览：

```bash
cd frontend
npm run build
npm run preview
```

## 配置说明

- 所有模型请求均由后端代理，API Key 只保存在本地 `SmartLedger/.env`，不要提交到仓库
- 语音模型相关配置位于 `SmartLedger/.env`（如 `VOICE_LLM_MODEL`、`VOICE_LLM_THINKING`、`VOICE_TTS_MODEL`、`VOICE_TTS_VOICE`）
- 语音打断仅在 LLM 尚未完成输出时记录“用户打断”；LLM 已完成、仅 TTS 播报被打断时保存完整回复
- 数据表结构与上下文压缩参数见 `SmartLedger/src/main/resources` 与 `SmartLedger/src/main/resources/application.yml`
