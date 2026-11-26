import { createApp } from "vue";
// Element Plus 按需引入：组件与其样式由 unplugin-vue-components/resolvers 在编译时注入，
// 这里只保留基础样式打底，不再整包引入 element-plus 与 dist/index.css（原来 ~940KB）。
import "element-plus/theme-chalk/base.css";
import "./styles/variables.css";
import App from "./App.vue";

createApp(App).mount("#app");
