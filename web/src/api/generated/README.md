# API 生成代码隔离目录

本目录专门存放由 `docs/openapi.yaml`（唯一契约真相源）离线自动生成的前端类型与客户端代码，**严禁人工修改本目录下的任何生成文件**。

## 隔离红线

- **生成命令**：`node scripts/codegen/gen-api.mjs`
- **受控文件**：`schema.ts`、`client.ts`（以及后续由生成器声明的产物）均由 OpenAPI 代码生成管线维护，禁止业务切片手改或覆盖。
- **兼容性边界**：既有业务代码继续从 `../index`、`../types` 或 `../modules/<domain>` 引入，迁移期间保持 `web/src/api/types.ts` 100% 向后兼容。
- **变更与校验流程**：仅在 `docs/openapi.yaml` 经人工确认更新后，重新执行生成命令并运行 `git diff --exit-code web/src/api/generated` 确认生成产物一致。
