import vue from "eslint-plugin-vue";
import typescript from "typescript-eslint";

export default typescript.config(
  {
    ignores: [
      "coverage/**",
      "dist/**",
      "playwright-report/**",
      "test-results/**",
    ],
  },
  ...typescript.configs.recommended,
  ...vue.configs["flat/recommended"],
  {
    rules: { "vue/singleline-html-element-content-newline": "off" },
    files: ["**/*.vue"],
    languageOptions: {
      parserOptions: { parser: typescript.parser },
    },
  },
);
