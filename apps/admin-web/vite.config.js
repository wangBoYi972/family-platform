import { defineConfig } from "vite";
import vue from "@vitejs/plugin-vue";
import Components from "unplugin-vue-components/vite";
import AutoImport from "unplugin-auto-import/vite";
import { ElementPlusResolver } from "unplugin-vue-components/resolvers";
import { fileURLToPath, URL } from "node:url";

export default defineConfig({
  plugins: [
    vue(),
    // 按需引入 Element Plus：只打包实际用到的组件与其样式，避免整包 ~940KB 单 chunk。
    AutoImport({ resolvers: [ElementPlusResolver()] }),
    Components({ resolvers: [ElementPlusResolver()] })
  ],
  resolve: {
    // 与小程序端共用同一份请求错误文案（apps/shared/request-message.js）
    alias: { "@shared": fileURLToPath(new URL("../shared", import.meta.url)) }
  },
  server: {
    // 端口在 README 与网关 CORS 里都固定为 5173：不写死会退到默认 5174，
    // 与家庭端 H5 撞端口（一个占 IPv4、一个占 IPv6，排查起来极难）。
    port: 5173,
    strictPort: true,
    host: "127.0.0.1",
    fs: { allow: [fileURLToPath(new URL("..", import.meta.url))] },
    proxy: {
      "/api": "http://127.0.0.1:8080"
    }
  },
  build: {
    // 供应商与框架代码拆分，降低首屏单包体积，利于缓存命中。
    // 用函数式分包：Element Plus 按需引入后按组件目录再细分，避免又攒出一个大 chunk。
    rollupOptions: {
      output: {
        manualChunks(id) {
          const path = String(id).replace(/\\/g, "/");
          if (!path.includes("/node_modules/")) return;
          if (path.includes("/element-plus/")) {
            const match = path.match(/element-plus\/es\/components\/([^/]+)/);
            if (match) return "ep-" + match[1];
            if (path.includes("/icons-vue/")) return "ep-icons";
            return "element-plus";
          }
          if (path.includes("/@vue/") || path.includes("/vue/")) return "vue";
        }
      }
    }
  }
});
