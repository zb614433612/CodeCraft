/**
 * 工具渲染门面（兼容入口，2026-12-07 拆分）
 * ----------------------------------------------------------------------------
 * 实现已移到 `./tool-render/` 目录：
 *   - types.ts        领域模型（ToolModel / ToolHeadline / ToolStrategy）
 *   - shared.ts       公共工具（清理 / 错误前缀表 / JSON → 表格）
 *   - strategies/*    逐工具策略（file / exec / net / git / agent / memory / admin / gui / fallback）
 *   - registry.ts     策略注册表（含 MCP 兜底）
 *   - index.ts        对外 API（toolHeadline / renderToolModel / inferToolState）
 *
 * 保留本文件是为了不打断既有 import 路径；旧 API 名称与签名保持兼容。
 */
export * from './tool-render/index'
