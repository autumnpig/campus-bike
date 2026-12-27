import { createApp } from "vue";
import App from "./App.vue";
import router from "./router";
import "./styles/main.css";

// 创建并挂载 Vue 3 应用
createApp(App).use(router).mount("#app");
