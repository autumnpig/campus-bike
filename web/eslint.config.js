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
    rules: {
      "vue/singleline-html-element-content-newline": "off",
      "vue/max-attributes-per-line": ["warn", { singleline: 3 }],
      "vue/html-self-closing": ["warn", { html: { void: "always" } }],
    },
    files: ["**/*.vue"],
    languageOptions: {
      parserOptions: { parser: typescript.parser },
    },
  },
  {
    files: ["src/components/ui/**/*.vue"],
    rules: {
      "vue/multi-word-component-names": "off",
    },
  },
);
