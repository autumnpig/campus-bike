/**
 * 向后兼容入口：既有代码从 "./api" 引入的符号继续可用。
 * 新代码可直接从 "./api" 或 "./api/index" 引入模块化客户端。
 */
export * from "./api/index";
