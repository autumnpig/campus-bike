import type { AdminPageDefinition } from "../../router/registry";
import DispatchRecordsView from "../DispatchRecordsView.vue";

const page: AdminPageDefinition = {
  id: "dispatch-records",
  name: "调度记录",
  path: "/dispatch-records",
  order: 30,
  component: DispatchRecordsView,
};

export default page;
