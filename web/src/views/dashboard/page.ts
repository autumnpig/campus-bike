import type { AdminPageDefinition } from "../../router/registry";
import DispatchDashboardView from "../DispatchDashboardView.vue";

const page: AdminPageDefinition = {
  id: "dashboard",
  name: "调度首页",
  path: "/",
  order: 10,
  isHome: true,
  component: DispatchDashboardView,
};

export default page;
