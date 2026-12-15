# Spring Modulith 技术债登记

> **预算:** `0`（`ModularityTest` 要求零意外违规）
> **测试:** `platform-app/src/test/java/com/example/platform/ModularityTest.java`
> **Last Validated:** 2026-12-16（G-ARCHITECTURE-R2，未通过）

## 策略

- CI 在**精确声明**的 `@ApplicationModule` / `@NamedInterface` / `allowedDependencies` 之上断言零意外违规。
- 新增跨模块依赖必须显式声明；不得用 `filter()`、宽泛豁免或开放整模块掩盖。
- 新违规必须失败；仅保留 graph kernel 的 3 条精确豁免（见下）。

## 2026-12-16 全局复核（G-ARCHITECTURE-R2）

在相同的隔离 Gradle 构建目录布局中，原版 `ModularityTest.modularityViolationsWithinBudget` 仍失败。
基线 `f02450d5` 的 1,024 条原始消息全部未豁免，包含 100 条环路样本。样本上限不能用来推断实际环数。
本轮代码 `699ac324` 报告 215 条原始消息、215 条意外违规。D4 三条 graph 策略标记各命中 0 条，预算仍为 0。

- 从应用类直接依赖按模块合并，生产边从 293 条变为 299 条。原有的 Config、Runtime、Web 环和 Shared、Observability 环均已拆除。
- 发现的模块从 68 个增加到 69 个，新增 Creative。完整发现范围包含平台测试类，共 392 条模块边，也没有非平凡强连通分量。
- 剩余 28 个测试源文件中，132 条依赖不符合声明，83 条访问未公开实现。根包的 `H7V2CanonicalOwnershipInvariantTest` 占 96 条。组件装配、渲染生命周期和数据库集成仍直接依赖其他模块的实现类。
- 继续按各模块的构造与事务边界修复测试装配。保留固定数据库目标、断言和原始发现范围，不能据生产图无环判定全局通过。

## 2026-11-17 历史实测（MEDIA_PLATFORM_MODULITH_CONTRACT_CLOSURE_R1）

- **ModularityTest:** PASS
- **ACTIVE_ALLOWED_VIOLATIONS:** **3**
- **STALE_RULES_REMOVED:** **7**（AV-008/015/022/028/031/032/033，均 0 匹配）
- **CONTRACT_RULES_REPLACED:** **23**（AV-001…029 中的契约项，全部替换为正式声明）
- **意外违规:** 0
- **依赖环:** 0
- **KNOWN_ILLEGAL_WEB_TO_TIMELINE_ADAPTER:** RESOLVED（ProjectDashboardController 不再引用
  `timeline.adapter.TimelineRevisionRepository`；该 Repository 未作为公共契约暴露）
- **MODULITH_GATE:** PASS

> 历史记录：2026-08-19 的状态（1 641 条总违规、39 条 pattern）已被本轮取代，仅为历史身份保留。

## 当前唯一保留的豁免（graph kernel）

| 规则 | 范围 | Owner | 理由 | 退出条件 |
|------|------|-------|------|----------|
| `workflow' depends on module 'graph` | workflow → graph.api/result（3 条边） | Backend / Architecture | `platform-algorithms:graph` 是刻意的非 Spring 纯算法内核，未加 `@ApplicationModule` | 未来以对等契约或等价的准确模块模型替代三条规则，且不污染 graph 内核 |
| `render' depends on module 'graph` | render → graph.api/result（9 条边） | Backend / Architecture | 同上 | 同上 |
| `execution' depends on non-exposed type com.example.platform.graph` | execution → graph.api/result（7 条边） | Backend / Architecture | 同上 | 同上 |

保留规则文本与本轮审计前完全一致，未放宽匹配范围。

**当前匹配状态（实测）：3 条规则当前匹配 0 条诊断。** 原因：本轮为 render / workflow / execution
补写根 `@ApplicationModule` 后，它们对 graph 的合法依赖以
`graph :: api` / `graph :: result` 的形式显式声明（graph 模块本身仍未标注、未引入 Spring 依赖），
因此 Modulith 报告形态从旧的 module/non-exposed 文本变为 named interface 文本。
Owner 决定 D4 明确保留这三条规则作为 graph 政策标记；它们不是"当前有效过滤"，而是
"未来若以旧形态出现 graph 依赖时必须失败"的精确约束。三条规则将在 graph 内核被正式建模
（或等价 peer contract）时删除。

## TypedSchema Generated Records

```text
DECISION:  PACKAGE_LEVEL_NAMED_INTERFACE
SCOPE:     CURRENT_APPROVED_CONSUMERS_ONLY（artifact / ingest / media / outbox / persistence）
RISK:      GENERATED_PERSISTENCE_TYPES_SHARED_ACROSS_MODULES
FOLLOW_UP: ONLY_IF_ACTUAL_MAINTENANCE_PROBLEMS_APPEAR
```

声明放在生成器免疫的 `typed-schema-module/src/main/modulith/java` 源根
（与既有 `jooq-tables` 接口同一约定，JOOQ 再生成不会删除）；未修改生成的 Records 源文件。

## 验证

- `ModularityTest`：PASS，0 unexpected，0 cycles，3 条规则。
- 负例 1：移除 `artifact` 的 `typedschema :: records` 声明 → 测试 FAIL（3 条消息）。
- 负例 2：让 `web` 控制器重新引入 `timeline.adapter.TimelineRevisionRepository` → 测试 FAIL
  （`web → timeline` 违规）。
- 完整证据与本轮 Closeout：`ModulithContractClosureR1.md`（仓库外审计/收尾目录）。
