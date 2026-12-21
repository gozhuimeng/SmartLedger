# SmartLedger Frontend

SmartLedger 智能记账前端，基于 Vue 3 + TypeScript + Vite 8 + Element Plus。

## 技术栈

- Vue 3 + TypeScript
- Vite 8
- Element Plus + `@element-plus/icons-vue`
- Vue Router
- Pinia
- Axios

## 常用命令

```bash
npm install       # 安装依赖
npm run dev       # 启动开发服务器（http://localhost:5175，监听 0.0.0.0）
npm run build     # 类型检查并构建生产包
npm run preview   # 预览生产构建
```

## 目录结构

```text
src/
├── api/          # Axios 实例与接口（请求前缀 /api）
├── router/       # 路由配置
├── views/        # 页面组件
├── App.vue
├── main.ts       # 应用入口，注册 Pinia、Router、Element Plus
└── style.css     # 全局样式
```

开发环境下，`/api` 请求会被 Vite 代理到 `http://localhost:8080`（见 `vite.config.ts`）。
