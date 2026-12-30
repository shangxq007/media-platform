# 上传和渲染的权限与额度排查

从[开发导航第 10 组](../architecture/current/current-module-status.md#10-用量成本与商业功能)进入。普通成员无需下单。商城、支付回调、付费订阅、积分和销售账单均已退役。旧迁移保留的示例数据不能授予使用资格。

## 成员为什么无法上传或渲染？

1. 核对登录主体、租户、工作区和项目成员关系，确认授权仍有效。平台管理权限不能替代内容权限。见[成员和项目隔离测试](../../platform-app/src/test/java/com/example/platform/component/workspace/AccountResourceExecutionAcceptanceTest.java)。
2. 沿 [CommercialAdmissionService](../../entitlement-module/src/main/java/com/example/platform/entitlement/app/CommercialAdmissionService.java) 检查管理员授予的权益、当前额度和预算。缺少权限、授权已撤销或额度已用尽时应拒绝请求。
3. 若请求中途断开，先核对原操作键和作业回执。结果未明时保留原始素材、编辑版本与作业身份，避免重复提交。

## 如何核对重复请求？

按主体、周期和原操作键查 [QuotaUsageAuthority](../../entitlement-module/src/main/java/com/example/platform/entitlement/app/QuotaUsageAuthority.java)。同键不同载荷应被拒绝。[并发回归用例](../../entitlement-module/src/test/java/com/example/platform/entitlement/app/QuotaUsageAuthorityPostgresTest.java)核对同键的审计行和提交结果。再按原观测、计量项和规则版本核对[用量](../../billing-module/src/main/java/com/example/platform/billing/app/UsageMeteringService.java)。成本预留和释放按渲染作业核对，详见[成本控制](../billing-access/05-cost-control.md)。
