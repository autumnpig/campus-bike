import { cva, type VariantProps } from "class-variance-authority";

export { default as Alert } from "./Alert.vue";

export const alertVariants = cva(
  "rounded-[10px] border px-3 py-2.5 text-xs leading-[18px] break-words",
  {
    variants: {
      variant: {
        default: "border-[#DDDDDD] bg-[#F5F5F5] text-[#171717]",
        destructive: "border-[#F5C2BE] bg-[#FEF2F2] text-[#B42318]",
        warning: "border-[#FDE68A] bg-[#FFFBEB] text-[#92400E]",
        success: "border-[#BBF7D0] bg-[#F0FDF4] text-[#166534]",
        info: "border-[#BFDBFE] bg-[#EFF6FF] text-[#1D4ED8]",
      },
    },
    defaultVariants: {
      variant: "default",
    },
  },
);

export type AlertVariants = VariantProps<typeof alertVariants>;
