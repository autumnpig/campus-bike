import type { AdminPageDefinition } from "../../router/registry";
import StationManagementView from "../StationManagementView.vue";

const page: AdminPageDefinition = {
  id: "stations",
  name: "站点管理",
  path: "/stations",
  order: 20,
  component: StationManagementView,
};

export default page;
