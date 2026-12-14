# 多用户协作与资源授权功能文档

**最后更新:** 2026-05-19T22:30:00+08:00
**状态标记:** ✅ 已实现 / ⚠️ 部分实现 / 🔧 Stub / 📋 Future / 🔴 Blocker / 🧪 需人工复核

---

## 概述

本文介绍工作区协作与权限模型。共享关系的调用方式和可见范围以本文「共享记录」一节为准。其他设计示例不构成可委托权限清单或审计保证。

### 核心特性

- **工作区协作**: 基于工作区的团队项目管理
- **资源授权**: 所有者、团队、组和ACL模型
- **决策链**: 完整的身份验证到访问决策流程
- **管理控制台**: 全面的策略管理界面
- **用户门户**: MyCapabilities页面显示可用资源和权限
- **审计日志**按操作核对。共享管理操作使用管理审计发布器，普通共享操作保留关系记录。

---

## 架构设计

### 整体架构

```
┌─────────────────┐    ┌──────────────────┐    ┌─────────────────┐
│   用户认证      │───▶│ ACL/组/角色检查  │───▶│ ABAC条件判断    │
└─────────────────┘    └──────────────────┘    └─────────────────┘
                                                         │
┌─────────────────┐    ┌──────────────────┐           ▼
│ Feature Flags   │───▶│ Entitlements     │───▶ ABAC决策结果
└─────────────────┘    └──────────────────┘           │
                                                         │
┌─────────────────┐    ┌──────────────────┐           ▼
│ Quota Policy    │───▶│ Budget Guard     │───▶ AccessDecision
└─────────────────┘    └──────────────────┘    ┌───────────────┐
                                                   │ 最终决策结果  │
                                                   └───────────────┘
```

### 主要模块

- **identity-access-module**: 身份验证和访问控制
- **policy-governance-module**: 策略治理和Feature Flag
- **entitlement-module**: 权益管理和配额
- **audit-compliance-module**: 审计和合规模块
- **frontend**: Admin Console和MyCapabilitiesPage

---

## 工作区协作功能

### ✅ 已实现的功能

#### 工作区管理
```java
// 工作区成员管理
public record WorkspaceMember(
    String id,
    String workspaceId,
    String userId,
    String role,          // OWNER, ADMIN, MEMBER, VIEWER
    MemberStatus status,  // ACTIVE, INACTIVE, REMOVED
    Instant joinedAt,
    Instant updatedAt
)

// 工作区组管理
public record WorkspaceGroup(
    String id,
    String workspaceId,
    String name,
    String description,
    Instant createdAt
)
```

#### API端点
- `GET /api/v1/workspaces` - 列出用户的所有工作区
- `POST /api/v1/workspaces/{id}/members` - 添加工作区成员
- `PUT /api/v1/workspaces/{id}/members/{userId}/role` - 更新成员角色
- `DELETE /api/v1/workspaces/{id}/members/{userId}` - 移除成员

#### 前端组件
- **WorkspaceMembersPage**: 工作区成员管理界面
- **WorkspaceGroupGrantPanel**: 工作组权限分配
- **AccessDecisionDebugPanel**: 访问决策调试面板

---

## 资源授权模型

### ✅ 已实现的模式

#### 1. 所有者模型 (Owner Model)
- 资源创建者自动成为所有者
- 所有者可以转让所有权
- 所有者有完全控制权

#### 2. 团队模型 (Team Model)
- 工作区级别的团队协作
- 基于角色的权限继承
- 支持多个团队成员

#### 3. 组模型 (Group Model)
- 嵌套的组层次结构
- 组内权限继承
- 批量组成员管理

#### 4. ACL模型 (Access Control List)
- 细粒度的资源级权限控制
- 支持READ, WRITE, DELETE等操作
- 可配置的时间限制

### 权限类型

| 权限类型 | 描述 | 范围 |
|---------|------|------|
| READ | 查看资源内容 | 全局/工作区/项目/资源 |
| WRITE | 修改资源内容 | 全局/工作区/项目/资源 |
| DELETE | 删除资源 | 全局/工作区/项目/资源 |
| ADMIN | 管理权限 | 全局/工作区/项目 |

---

## 后端决策链

### ✅ 完整的决策流程

```java
public AccessDecision makeDecision(AccessCheckRequest request) {
    // 1. 用户身份验证
    User user = authenticationService.verify(request.userId());

    // 2. ACL/组/角色检查
    Set<String> permissions = permissionService.resolvePermissions(
        user.id(), request.workspaceId());

    // 3. ABAC属性检查
    boolean abacResult = abacEngine.evaluate(request);

    // 4. Feature Flag检查
    FeatureFlagAccessResult ffResult =
        featureFlagService.evaluateForAccessDecision(request);

    // 5. 权益验证
    ExportValidationResult entitlementResult =
        entitlementPort.validateExport(...);

    // 6. 配额和预算检查
    QuotaResult quotaResult = quotaService.checkQuota(...);
    BudgetStatus budgetStatus = budgetGuardService.checkBudget(...);

    // 7. 最终决策
    return new AccessDecision(
        permissions, abacResult, ffResult,
        entitlementResult, quotaResult, budgetStatus);
}
```

### 决策服务组件

- **AuthenticationService**: 用户身份验证
- **PermissionService**: ACL和权限解析
- **ABACPolicyEngine**: 属性基访问控制
- **FeatureFlagService**: Feature Flag评估
- **EntitlementService**: 权益策略评估
- **QuotaPolicyService**: 配额策略检查
- **BudgetGuardService**: 预算和成本检查
- **AccessDecisionService**: 最终决策聚合

---

## 管理控制台

### ✅ 已实现的管理功能

#### 1. 角色管理
```typescript
interface RoleManagement {
    createRole(key: string, name: string, scope: 'GLOBAL' | 'WORKSPACE');
    assignRole(userId: string, roleKey: string);
    revokeRole(userId: string, roleKey: string);
    listRoles(): Role[];
}
```

#### 2. 权限管理
```typescript
interface PermissionManagement {
    grantPermission(resourceId: string, permission: string);
    revokePermission(resourceId: string, permission: string);
    checkPermission(resourceId: string): boolean;
}
```

#### 3. 团队管理
```typescript
interface TeamManagement {
    addMember(workspaceId: string, userId: string);
    removeMember(workspaceId: string, userId: string);
    updateMemberRole(workspaceId: string, userId: string, role: string);
}
```

#### 4. ACL管理
```typescript
interface ACLManagement {
    setResourceACL(resourceId: string, acl: AclEntry[]);
    getResourceACL(resourceId: string): AclEntry[];
    auditACLChanges(resourceId: string): AuditLog[];
}
```

### 前端管理页面

- **AdminConsole**: 主管理控制台
- **RoleManagementPanel**: 角色管理面板
- **PermissionEditor**: 权限编辑器
- **TeamManager**: 团队管理器
- **ACLViewer**: ACL查看器
- **AuditLogger**: 审计日志查看器
- **AccessDecisionDebugger**: 访问决策调试器

---

## 用户门户 (MyCapabilitiesPage)

### ✅ 已实现的用户体验

#### 数据模型
```typescript
interface MyCapabilities {
    tier: 'FREE' | 'PRO' | 'TEAM' | 'ENTERPRISE';
    entitlementPolicy: EntitlementPolicy;
    exportCapabilities: ExportCapabilities;
    featureFlags: FeatureFlag[];
    accessibleResources: Resource[];
    permissionStatus: PermissionStatus[];
}

interface EntitlementPolicy {
    monthlyRenderMinutes: number;
    maxConcurrentJobs: number;
    maxResolutionWidth: number;
    maxResolutionHeight: number;
    gpuAllowed: boolean;
    remoteWorkerAllowed: boolean;
    customFontsAllowed: boolean;
    watermark: boolean;
}
```

#### UI组件
- **CurrentPlanPanel**: 当前计划展示
- **UsageSummaryPanel**: 使用量统计
- **UpgradeSuggestionPanel**: 升级建议
- **FeatureFlagsSection**: Feature Flag状态
- **EntitlementPolicySection**: 权益策略详情
- **ExportCapabilitiesSection**: 导出能力展示

#### API接口
- `GET /api/v1/entitlements/me/capabilities` - 获取用户能力信息
- `POST /api/v1/access/check` - 检查特定访问权限
- `GET /api/v1/audit/recent` - 获取最近的审计记录

---

## 审计和日志记录

### ✅ 完整的审计系统

#### 审计事件类型
```java
public enum AuditCategory {
    ACCESS_DECISION,      // 访问决策
    RESOURCE_ACCESS,      // 资源访问
    PERMISSION_CHANGE,    // 权限变更
    ROLE_ASSIGNMENT,      // 角色分配
    TEAM_MANAGEMENT,      // 团队管理
    POLICY_UPDATE,        // 策略更新
    USER_LOGIN,           // 用户登录
    USER_LOGOUT           // 用户登出
}
```

#### 审计记录结构
```java
public class AuditRecord {
    String id;                    // 审计记录ID
    String actorType;             // 执行者类型 (USER, SYSTEM, API_KEY)
    String actorId;               // 执行者ID
    String action;                // 执行的操作
    String resourceType;          // 资源类型
    String resourceId;            // 资源ID
    Object payload;               // 操作负载
    AuditCategory category;       // 审计类别
    OffsetDateTime createdAt;     // 创建时间
}
```

#### 审计服务
```java
@Service
public class AuditService {
    public String record(String actorType, String actorId, String action,
                        String resourceType, String resourceId, Object payload);
    public List<Map<String, Object>> recent(int limit);
    public List<Map<String, Object>> findByCategory(AuditCategory category, int limit);
    public List<Map<String, Object>> findByResource(String resourceType, String resourceId);
}
```

#### 前端审计界面
- **AuditLogViewer**: 审计日志查看器
- **AuditFilterPanel**: 审计筛选面板
- **AuditExportButton**: 审计导出功能
- **RealTimeAuditFeed**: 实时审计流

---

## API接口文档

### 协作API

#### 工作区API
```http
GET /api/v1/workspaces
Authorization: Bearer <token>
Response: Workspace[]

POST /api/v1/workspaces/{id}/members
{
  "userId": "string",
  "role": "OWNER|ADMIN|MEMBER|VIEWER"
}
```

#### 共享记录

操作主体来自认证后的当前租户成员。共享请求可省略租户与授予人。提供了这些声明或历史调用的用户头时，必须与认证结果一致。用户头、请求体与可选租户筛选都不能切换身份。

| 操作 | 当前 HTTP 契约 | 作用范围 |
|---|---|---|
| 查看收到的共享 | `GET /api/me/shared-resources` | 当前租户内本人的有效记录，项目与导出分列。到期记录退出清单，保留原关系状态 |
| 建立一条记录 | `POST /api/me/shared-resources/grants` | 必填 `resourceId`、`sharedWithUserId`。缺省类型为 `project`，缺省权限为 `READ`。调用成功后以返回的 `grantId` 标识这一条关系 |
| 撤回本人建立的关系 | `DELETE /api/me/shared-resources/grants/{grantId}` | 当前授予人在同一租户内按关系标识撤销，须重新满足相应项目范围检查 |
| 管理查询 | `GET /api/admin/shared-resources/grants` | 管理入口与当前管理成员双重核对。缺省只查当前租户状态为 ACTIVE 的记录，含历史状态需显式指定 `includeRevoked=true`。记录状态与是否仍在有效期内分开判断 |
| 管理撤销 | `DELETE /api/admin/shared-resources/grants/{grantId}` | 操作时重新核对管理成员和租户，只更新目标关系。查询结果不作为后续授权凭据 |

服务端通过 `AuthorizationDecisionPort` 对每个共享动作单独决策。身份模块从账户、成员、项目及有效角色分配核对权限。协作模块提供资源实例、签发资格和共享关系的当前事实，写入时再次核对绑定版本。请求中的所有者或受托人声明没有授权效力。接收者清单与权益匹配须对应当前认证成员，权益匹配只接受 READ。管理列表按本次动作的有效范围筛选，不能用列表结果替代撤销决策。

项目详情和配方继续使用项目授权。客户端导出会话可按会话标识查询状态，另需项目读权。共享的 `export` 标识须绑定到一个可确定的现有来源，不能把会话、渲染任务、项目导出、交付和媒体产物视为同一对象。清单里的 READ 不承诺打开项目、获取文件、下载、编辑或再次分享。撤销一条关系保留其余合法来源。

服务会核对接收者当前租户成员资格、资源范围及已识别的权限值。项目范围检查只是前置条件。READ、WRITE、ADMIN 是关系存储识别的取值，不能据此推定哪些成员有权授予它们。

依据 2026-12-14 Owner 对 D03 的补充，个人客户端和管理客户端发起的创建共用普通入口。每次须由服务端确认当前项目所有者的可授范围或独立有效的分享授权，覆盖操作者、租户、工作区、项目、具体对象与来源、接收者和请求权限。缺省 READ 同样核验。只读、可写、收到共享、工作区 OWNER、创建记录和 ADMIN 标签均不足以证明该资格。ADMIN 共享不赋予管理角色和管理操作。

新建只支持 READ。项目服务在授权创建时明确登记所有者，移交须由仍有项目读权及 SHARE_TRANSFER 权限的现任所有者发起，接任人须为有效成员。存量未登记项目保持未认领。项目或工作区范围内有独立 SHARE_ISSUE 和读权的成员可在内部签发及撤回到期受限的 READ 资格。签发、移交和复核都没有新增公开入口。收件人须为当前租户有效成员，无需仅为收件加入工作区。

对象按来源种类、租户、工作区、项目、业务编号和实例标识绑定。普通重建或改挂父级会更换实例标识。旧记录缺乏可靠绑定时，保留历史，暂停清单和派生权益，实名核对后须重新发起合法分享。已绑定关系在所有权、支持角色、受托资格或成员依据失效时停止生效。恢复角色或重签不会自动追认，原授予者须有当前资格并对同一实例明确复核。复核追加版本，保留先前记录。

管理成员还须在每次使用时持有对应动作的明确授权。SHARE_CURRENT、SHARE_HISTORY、SHARE_REVOKE 分别用于当前、历史和撤销。限定范围只覆盖相应项目或工作区，跨工作区须有该动作的租户级资格。原目标无法确定时，仅接纳租户级 SHARE_CUSTODY_CURRENT、SHARE_CUSTODY_HISTORY、SHARE_CUSTODY_REVOKE 中对应的一项。该处置不提供内容访问。普通撤回按原授予者、项目读权、同一对象实例及关系编号核验，无需仍有创建资格。服务故障不能作为业务拒绝或空清单处理。

默认查询需要 CURRENT。显式请求历史需要 HISTORY，仅列出其范围内的 REVOKED 行，同时持有 CURRENT 时加上该动作范围内的 ACTIVE 行。过期或暂停不改变行的管理状态。未知实例按相应的接管权限另行判断。管理撤销在同一事务记录唯一成功事实。最低审计写入失败返回 503 与 SHARE_AUDIT_UNAVAILABLE，关系可能仍有效。重新核权后才可重试。未命中返回 404，入口审计、失败诊断与已提交的成功事实分别处理。

#### 本人操作回执

工作区首页的“我的共享操作”支持只读创建和本人撤回。支持连续会话标识的 OIDC 客户端在发出请求前生成操作号。当前标签页仅暂存操作号和会话摘要。丢失响应可刷新后点“核对原操作”。离开或退出前另存操作号，换会话后须以同一租户和同一实际发起人重新登录并输入原号。结果未知时不要自动重发或改用新号。清除本页记录不改变服务端关系。

- 普通 POST 和本人 DELETE 可选 Idempotency-Key 请求头，格式为 13 位毫秒时间戳、连字符和小写 UUID v4。初次提交允许过去 10 分钟至未来 2 分钟的时钟误差。未带键时保留原响应及行为，重复创建可能产生不同关系，无法按操作号追溯。
- 同一认证租户、操作者与操作号绑定动作、规范化参数和原关系的确认版本及实例。默认类型为 project，默认名称为资源编号，默认权限为 READ。变更意图返回 409，不同操作号可独立创建。已提交请求在窗口内精确重试返回原回执，不重建关系，不更新完成时间。命令未提交时没有成功凭据。
- 带键成功及 GET /api/me/shared-resources/operations/{operationId} 只返回 action（CREATE 或 WITHDRAW）、result（COMMITTED）、completedAt 和 grantId。原提交不证明关系当前有效，不提供资源内容或更多访问权。仅支持单号核对。无记录或满期返回 404，不能推断失败。
- 服务端完成时刻起满 168 小时停止回查和去重保证。过期旧号不能当新号提交。每十分钟调度一次，每批至多清退一千条过期回执。积压不延长可见期。共享关系、确认历史和管理审计不在清退范围。

### 授权API

#### 访问检查API
```http
POST /api/v1/access/check
{
  "userId": "string",
  "resourceType": "PROJECT|RENDER_JOB|ARTIFACT",
  "resourceId": "string",
  "action": "READ|WRITE|DELETE"
}

Response: {
  "allowed": boolean,
  "reasonCode": "string",
  "recommendedActions": string[]
}
```

#### 能力查询API
```http
GET /api/v1/entitlements/me/capabilities
Authorization: Bearer <token>

Response: MyCapabilities
```

---

## 错误代码和审计事件

### 常见错误代码

| 错误码 | 描述 | 解决方案 |
|-------|------|----------|
| ACCESS_DENIED_403 | 访问被拒绝 | 联系管理员获取权限 |
| RESOURCE_NOT_FOUND_404 | 资源不存在 | 检查资源ID是否正确 |
| QUOTA_EXCEEDED_429 | 配额超出限制 | 升级计划或等待重置 |
| BUDGET_EXCEEDED_402 | 预算超出限制 | 联系财务部门 |

### 审计事件参考

| 事件类型 | 描述 | 包含字段 |
|---------|------|----------|
| ACCESS_GRANTED | 访问被授予 | userId, resourceId, action |
| ACCESS_DENIED | 访问被拒绝 | userId, resourceId, reason |
| ROLE_CHANGED | 角色变更 | userId, oldRole, newRole |
| PERMISSION_UPDATED | 权限更新 | resourceId, permissions |
| WORKSPACE_CREATED | 工作区创建 | workspaceId, creatorId |

---

## 性能考虑

### 决策性能优化

- **缓存策略**: Redis-backed权限缓存
- **批处理**: 批量权限检查
- **异步处理**: 后台审计日志记录
- **索引优化**: 数据库查询索引

### 可扩展性

- **水平扩展**: 支持多实例部署
- **分片**: 按租户分片数据
- **负载均衡**: 分布式部署支持
- **监控**: Prometheus指标集成

---

## 安全考虑

### 安全措施

- **输入验证**: 全面的数据验证
- **输出编码**: XSS防护
- **CSRF保护**: 跨站请求伪造防护
- **速率限制**: API调用频率限制
- **加密**: 敏感数据加密存储

### 合规性

- **GDPR**: 数据隐私保护
- **SOC2**: 安全合规
- **审计跟踪**: 完整的操作日志
- **访问控制**: 最小权限原则

---

## 未来扩展

### 📋 计划中的功能

#### 高级协作功能
- [ ] 实时协同编辑
- [ ] 冲突解决机制
- [ ] @提及和通知系统
- [ ] 版本控制和历史记录

#### 高级授权功能
- [ ] Casbin/OpenFGA集成
- [ ] 动态策略引擎
- [ ] 机器学习驱动的权限推荐
- [ ] 基于行为的访问控制

#### 移动端支持
- [ ] 移动应用协作
- [ ] 离线同步
- [ ] 推送通知
- [ ] 移动SDK

---

## 故障排除

### 常见问题

#### 1. 无法访问共享资源
**症状**: 收到"Access Denied"错误
**解决方案**:
1. 检查工作区邀请状态
2. 确认用户角色权限
3. 验证资源ACL设置
4. 检查Feature Flag状态

#### 2. 权限变更不生效
**症状**: 权限更新后仍无法访问
**解决方案**:
1. 清除权限缓存
2. 重启相关服务
3. 检查策略继承关系
4. 验证ABAC规则

#### 3. 审计日志缺失
**症状**: 某些操作未记录到审计日志
**解决方案**:
1. 检查审计服务状态
2. 验证数据库连接
3. 检查磁盘空间
4. 查看服务日志

---

## 参考链接

- [工作区管理API文档](../api/03-graphql.md)
- [Feature Flag治理](03-feature-flag-governance.md)
- [访问决策服务](../rbac-abac-access-control.md)
- [错误代码参考](../error-handling-design.md)