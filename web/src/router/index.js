import { createRouter, createWebHistory } from "vue-router";
import { getMe, setUnauthorizedHandler } from "../api";
import { appState } from "../stores/appState";

import LoginView from "../views/LoginView.vue";
import DashboardView from "../views/DashboardView.vue";
import StationsView from "../views/StationsView.vue";
import RecordsView from "../views/RecordsView.vue";

const routes = [
  {
    path: "/login",
    name: "login",
    component: LoginView,
    meta: { title: "管理员登录", public: true },
  },
  {
    path: "/",
    name: "dashboard",
    component: DashboardView,
    meta: { title: "调度首页" },
  },
  {
    path: "/stations",
    name: "stations",
    component: StationsView,
    meta: { title: "站点与配置" },
  },
  {
    path: "/records",
    name: "records",
    component: RecordsView,
    meta: { title: "调度记录" },
  },
  {
    path: "/:pathMatch(.*)*",
    redirect: "/",
  },
];

const router = createRouter({
  history: createWebHistory(),
  routes,
});

// 任意接口返回 401 时清理本地登录态并回到登录页
setUnauthorizedHandler(() => {
  appState.user = null;
  appState.authChecked = true;
  if (router.currentRoute.value.path !== "/login") {
    router.replace("/login");
  }
});

// 路由守卫：首次进入时调用 /api/auth/me 校验登录态
router.beforeEach(async (to) => {
  if (!appState.authChecked) {
    try {
      appState.user = await getMe({ skipAuthRedirect: true });
    } catch {
      appState.user = null;
    } finally {
      appState.authChecked = true;
    }
  }

  if (to.meta.public) {
    // 已登录访问 /login 直接回首页
    if (appState.user) {
      return "/";
    }
    return true;
  }

  if (!appState.user) {
    return "/login";
  }

  return true;
});

router.afterEach((to) => {
  const pageTitle = to.meta?.title ? `${to.meta.title} · 校骑潮汐` : "校骑潮汐";
  document.title = pageTitle;
});

export default router;
