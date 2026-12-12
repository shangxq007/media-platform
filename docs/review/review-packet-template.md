# Review Packet Template

**TASK_ID:** [TASK_ID]
**Generated:** [TIMESTAMP]

---

## 1. Task Summary

| Field | Value |
|-------|-------|
| TASK_ID | [TASK_ID] |
| Objective | [OBJECTIVE] |
| [OD-032 applicability](../governance/OWNER_DECISIONS.md#od-032-applicability-and-evidence) | New comparison / Reuse / Outside scope. Verify the stated scope, mapping conditions and evidence, or record one sentence for Outside scope. |
| Dependency review | [Version dependencies and selective updates](../governance/OWNER_DECISIONS.md#od-033-dependencies-and-updates) · Identify the changed edge, current and historical uses, owning receipt, uncertainty, authorization and chosen update scope when applicable. |
| Agent | [AGENT] |
| Model | [MODEL] |
| Worktree | [WORKTREE] |
| Branch | [BRANCH] |

## 2. Changes

### Diffstat
```
[git diff --stat]
```

### Changed Files
```
[git diff --name-only]
```

## 3. Test Results

| Test | Result |
|------|--------|
| Compile | [PASS/FAIL] |
| Domain tests | [PASS/FAIL] |

## 4. Safety Checks

### Forbidden Paths

| Path | Touched? |
|------|----------|
| *Controller.java | [YES/NO] |
| *Provider*.java | [YES/NO] |
| *Artifact*.java | [YES/NO] |
| spring-ai-adapter/ | [YES/NO] |

### Architecture Boundaries

- [ ] Timeline canonical editing model
- [ ] Product canonical result object
- [ ] StorageRuntime/ProductRuntime boundaries
- [ ] OpenCue = ExecutionEnvironment
- [ ] No Remotion production dispatch
- [ ] FFmpeg/libass baseline
- [ ] No Spring AI
- [ ] No raw commands from templates
- [ ] No secrets exposure

## 5. AI Reviewer Findings

[Findings from Claude Code]

## 6. Human Review Checklist

- [ ] Task objective met
- [ ] No architecture violations
- [ ] Tests cover changes
- [ ] No secrets in code
- [ ] Code follows conventions

## 7. Merge Recommendation

| Decision | Rationale |
|----------|----------|
| [MERGE/REQUEST_CHANGES/BLOCK] | [RATIONALE] |

## 8. Blockers

[List blockers]

## 9. Next Action

[Next action]

## 架构与债务差异复核

按[有效决定](../governance/OWNER_DECISIONS.md)核对前后树及实际装配。可运行 `python3 -B scripts/dev/architecture_delta.py BASE HEAD` 保存辅助报告。逐项记录规则、路径、符号、原始证据、风险、责任方、原因、期限及复查命令。区分静态疑点、可复现缺陷、已验证清退、合法保留与未知。总数相同也要比较身份。

- 哪个入口有权写入，哪些只读或准备提案？记录版本、权限变化、重试、审批与独立数据库观察。
- 哪个构建、服务描述、插件、外部模板或旧执行仍引用目标？关联隔离试验、负例、回放与恢复材料。
- 核对历史、主线、候选的能力和残余限制。新增强制检查单列 OD-019 决定，报告不替代已有验收。
