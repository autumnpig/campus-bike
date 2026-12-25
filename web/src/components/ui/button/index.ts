import { cva, type VariantProps } from "class-variance-authority";

export { default as Button } from "./Button.vue";

export const buttonVariants = cva(
  "inline-flex items-center justify-center gap-1.5 whitespace-nowrap rounded-[10px] text-sm font-medium transition-colors duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#1D4ED8] disabled:pointer-events-none disabled:opacity-55 cursor-pointer select-none",
  {
    variants: {
      variant: {
        default:
          "bg-[#171717] text-white border border-[#171717] hover:bg-[#2c2c2c] active:bg-[#0a0a0a]",
        outline:
          "bg-white text-[#171717] border border-[#8A8A8A] hover:bg-[#F5F5F5] hover:border-[#525252] active:bg-[#EBEBEB]",
        secondary:
          "bg-[#F5F5F5] text-[#171717] border border-[#DDDDDD] hover:bg-[#EAEAEA]",
        ghost:
          "bg-transparent text-[#525252] border border-transparent hover:bg-[#F5F5F5] hover:text-[#171717]",
        destructive:
          "bg-[#FEF2F2] text-[#B42318] border border-[#F5B5B0] hover:bg-[#FEE2E2]",
      },
      size: {
        default: "h-10 px-4",
        sm: "h-8 px-3 text-xs rounded-[8px]",
        icon: "h-8 w-8 p-0 rounded-[8px]",
      },
    },
    defaultVariants: {
      variant: "outline",
      size: "default",
    },
  },
);

export type ButtonVariants = VariantProps<typeof buttonVariants>;
