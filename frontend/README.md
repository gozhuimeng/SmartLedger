# SmartLedger Frontend

SmartLedger 智能记账前端，基于 Vue 3 + TypeScript + Vite 8 + Element Plus。

## 技术栈

- Vue 3 + TypeScript
- Vite 8
- Element Plus + `@element-plus/icons-vue`
- Vue Router、Pinia、Axios

## 常用命令

```bash
npm install       # 安装依赖
npm run dev       # 启动开发服务器（0.0.0.0:5175）
npm run build     # 类型检查并构建生产包
npm run preview   # 预览生产构建（0.0.0.0:5175）
```

开发与预览环境会将 `/api` 和 `/ws` 代理到 `http://127.0.0.1:8080`。

如需局域网 HTTPS，可执行：

```bash
./scripts/generate-dev-cert.sh
```

证书生成到 `frontend/certs/`（已被 git 忽略）。

## 目录结构

```text
src/
├── api/          # Axios 实例与后端接口封装（含 SSE 流式对话）
├── audio/        # 实时语音 WebSocket 客户端与音频播放/采集
├── layouts/      # 应用整体布局与侧边栏
├── router/       # 路由配置
├── stores/       # Pinia 状态（用户、账单与分类）
├── types/        # TypeScript 类型定义
├── utils/        # 格式化与本地存储工具
├── views/        # 登录、概览、账单、分类、AI 助手页面
├── App.vue
├── main.ts       # 应用入口
└── style.css     # 全局样式
```

实时语音功能需要同时启动后端 `8080` 与 `SmartLedger/voice-sidecar`。
