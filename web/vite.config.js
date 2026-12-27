import { defineConfig } from "vite";
import vue from "@vitejs/plugin-vue";

// 极简 Vite 配置：开发端口 5173，将 /api 请求代理到本地 Spring Boot 后端 8080
export default defineConfig({
  plugins: [vue()],
  server: {
    port: 5173,
    proxy: {
      "/api": {
        target: "http://127.0.0.1:8080",
        changeOrigin: true,
      },
    },
  },
});
