# Task Delivery Template

**Task:** `<task id>`
**Owner authorization:** `<bounded authorization statement>`
**Applicable Owner decisions:** `<OD-xxx, ...>`
**Shared-model comparison** ([OD-032](OWNER_DECISIONS.md#od-032-applicability-and-evidence)): New comparison / Reuse / Outside scope — link and scope or one-sentence reason.

[Version dependencies and selective updates](OWNER_DECISIONS.md#od-033-dependencies-and-updates) · Identify the changed edge, current and historical uses, owning receipt, uncertainty, authorization and chosen update scope when applicable.

**Frozen baseline:** `<commit>` / tree `<tree>`
**Branch/worktree/evidence:** `<branch>` / `<path>` / `<evidence path>`
**Writing Agent / independent reviewer:** `<agent>` / `<reviewer>`

## Product goal

<one short paragraph; no implementation history>

## Authorized scope

- <allowed change>
- <required validation>

For parallel work under OD-008, record the following.

- <coordinator, shared paths and resources reserved for serial use>
- <per subtask — sole writer, branch, worktree, pinned base, disjoint write scope, isolated resources and dependencies>
- <per frozen commit and tree — independent reviewer, decision and evidence>
- <OD-009 authorization, integration order, combined commit and tree, fresh combined tests and independent review>

## Not authorized

- Merge / push / other worktree cleanup unless explicitly stated.
- <scope boundary>

## Required real acceptance gates

- <canonical operation/revision test>
- <browser E2E>
- <formal provider render and artifact analysis>
- <independent review A-D>

## Stop conditions

- Baseline/identity mismatch.
- Real defect requiring out-of-scope domain/database/identity change.
- Missing real credentials/runtime; report exact blocker without self-approval.

## Evidence to return

Follow the [packaging and retention policy](review-evidence-packaging.md). Identify the default review ZIP, required companions, complete retained set and custodian, frozen identities, regression scope, fresh and reused runs, restoration checks and external receipts. List what the Owner must upload, watch and retain.


## Storage closeout

- At kickoff record permanent evidence, pinned restore inputs, disposable scratch, peak bytes, reserve and cleanup scope.
- At sealing and after approved integration record available bytes, measured net change, estimated savings and transfer bytes separately. List the largest retained consumers, holds and worktree retirement eligibility.
- Identify the complete pinned restoration closure, proof of fresh restore, custodians, exact removal paths and restoration commands. Follow the [retention checklist](review-evidence-packaging.md#end-of-task-storage-checklist).

## 架构与债务差异复核

按[有效决定](../governance/OWNER_DECISIONS.md)核对前后树及实际装配。可运行 `python3 -B scripts/dev/architecture_delta.py BASE HEAD` 保存辅助报告。逐项记录规则、路径、符号、原始证据、风险、责任方、原因、期限及复查命令。区分静态疑点、可复现缺陷、已验证清退、合法保留与未知。总数相同也要比较身份。

- 哪个入口有权写入，哪些只读或准备提案？记录版本、权限变化、重试、审批与独立数据库观察。
- 哪个构建、服务描述、插件、外部模板或旧执行仍引用目标？关联隔离试验、负例、回放与恢复材料。
- 核对历史、主线、候选的能力和残余限制。新增强制检查单列 OD-019 决定，报告不替代已有验收。
