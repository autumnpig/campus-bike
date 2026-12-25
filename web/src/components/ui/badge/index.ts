import { cva, type VariantProps } from "class-variance-authority";

export { default as Badge } from "./Badge.vue";

export const badgeVariants = cva(
  "inline-flex items-center gap-1 rounded-[16px] border px-2.5 py-0.5 text-xs font-medium leading-[18px] whitespace-nowrap transition-colors",
  {
    variants: {
      variant: {
        default: "border-[#171717] bg-[#171717] text-white",
        secondary: "border-[#DDDDDD] bg-[#F5F5F5] text-[#171717]",
        outline: "border-[#DDDDDD] bg-white text-[#525252]",
        shortage: "border-[#F5C2BE] bg-[#FEF2F2] text-[#B42318]",
        normal: "border-[#BBF7D0] bg-[#F0FDF4] text-[#166534]",
        backlog: "border-[#FDE68A] bg-[#FFFBEB] text-[#92400E]",
        transit: "border-[#BFDBFE] bg-[#EFF6FF] text-[#1D4ED8]",
        fault: "border-[#F0ABFC] bg-[#FDF4FF] text-[#86198F]",
      },
    },
    defaultVariants: {
      variant: "secondary",
    },
  },
);

export type BadgeVariants = VariantProps<typeof badgeVariants>;
