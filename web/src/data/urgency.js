export const URGENCY_LABELS = {
  HIGH: "高紧急",
  NORMAL: "普通",
  LOW: "低紧急",
};

export const URGENCY_OPTIONS = Object.entries(URGENCY_LABELS).map(([value, label]) => ({
  value,
  label,
}));
