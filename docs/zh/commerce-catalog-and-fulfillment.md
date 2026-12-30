# 历史履约与账务排查

从[开发导航第 10 组](../architecture/current/current-module-status.md#10-用量成本与商业功能)进入。普通上传和渲染的准入由成员身份、授权、额度和预算决定。排查时先带上已认证的租户与工作区、主体、原操作键和请求时间，在各自的授权范围内核对。无须先创建订单。

## 哪些入口仍会处理历史交易？

公开确认和退款写入口已退出。旧请求中的租户、工作区和主体字段不能授权交易。历史核对仍由 [PaymentTransactionAuthority](../../payment-module/src/main/java/com/example/platform/payment/app/PaymentTransactionAuthority.java) 处理，按原主体、捕获引用、金额、币种、版本和幂等键追查。不要从浏览器重发退款或手工改库。退款与撤销权益分别核证。

已停用的渠道不再模拟下单、核验或退款。即使没有出站适配器，已配置签名验证的渠道仍能接收历史回调。只有验签通过且能定位原交易的回调才能进入处理。成功响应不包含交易、主体和跳转地址。相关装配、签名和拒绝用例见 [PaymentWebhookAdapterTest](../../payment-module/src/test/java/com/example/platform/payment/infrastructure/PaymentWebhookAdapterTest.java)。

## 为什么已有付款记录，订单仍在等待？

按原交易沿以下顺序查找最后一条已提交的事实。保留未决结果和原幂等键，避免重复扣款、重复发放或跳过待投递事件。

1. 在 [PaymentWebhookAdapter.handle](../../payment-module/src/main/java/com/example/platform/payment/infrastructure/PaymentWebhookAdapter.java) 核对原支付渠道、签名校验及解析结果，再看 [PaymentTransactionAuthority.applyWebhook](../../payment-module/src/main/java/com/example/platform/payment/app/PaymentTransactionAuthority.java) 的交易状态、版本及事件身份。退款、争议和不确定的结果需要保留原始审计依据。
2. 在 [PaymentOutboxDispatcher.dispatchNext](../../payment-module/src/main/java/com/example/platform/payment/app/PaymentOutboxDispatcher.java) 核对支付和发件箱是否指向同一租户、交易、渠道、渠道引用及结账会话。实收金额与原交易不符、已退款或退款结果未明时保留待投递事件。没有可投递项时仍应核对待处理记录。[PaymentSettledCheckoutProjectionHandler.onPaymentSettled](../../platform-app/src/main/java/com/example/platform/payment/PaymentSettledCheckoutProjectionHandler.java) 使用事件的租户范围进入订单处理，退出时恢复之前的上下文。
3. [CheckoutOrchestrator.confirmCheckout](../../commerce-module/src/main/java/com/example/platform/commerce/app/CheckoutOrchestrator.java) 从已保存的结账会话取得主体。付款主体只用于比对。核对租户、原用户、购物车、价格版本和币种。购物车按所有行项目的原价和数量核算实收总额，单项按原报价核算。已提交订单仅可返回匹配的原收据，冲突留待核实。
4. [PurchaseFulfillmentService.fulfill](../../platform-app/src/main/java/com/example/platform/commerce/PurchaseFulfillmentService.java) 按原订单处理基础合同、附加合同或钱包入账。套餐按原报价中的方案、权益包和额度引用处理。运行期只读历史订阅方案，合同命令不得创建或改写方案。缺少方案或一个合同标识对应多份订阅时，保留未决事件。积分数量与实付金额独立，按订单和币种汇总入账。席位包缺少明确的工作区分配合同时会拒绝。该服务写入的零金额 `PURCHASE` 账目只标记履约，实付金额应查原交易与订单快照。

[CommercePaymentPortIntegrationTest](../../platform-app/src/test/java/com/example/platform/payment/CommercePaymentPortIntegrationTest.java) 覆盖下游失败后保留事件、重试只生成一张订单、拒绝匿名归属以及已退出的写入口未挂载。结算重试用例在实际写入后注入异常，分别核对回滚、重试及重放后的合同、权益与账本。

## 如何核对合同、额度与账本？

- [MeBillingController](../../platform-app/src/main/java/com/example/platform/web/MeBillingController.java) 提供当前套餐、合同、包含量、余额、交易与历史读取。区分组织合同和个人钱包。订单发生过、合同有效、资源可访问是三个独立判断。
- [SubscriptionBillingService](../../billing-module/src/main/java/com/example/platform/billing/app/SubscriptionBillingService.java) 通过持久化记录读取有效合同。按主体、租户、合同版本及命令键追查原始结果。[SubscriptionCommandAuthorityPostgresTest](../../billing-module/src/test/java/com/example/platform/billing/app/SubscriptionCommandAuthorityPostgresTest.java) 覆盖重复命令、跨租户拒绝、过期、并发和替换失败回滚。
- [UsageMeteringService.meter](../../billing-module/src/main/java/com/example/platform/billing/app/UsageMeteringService.java) 从观测产生计量事实。按计量表、数量单位、规则版本和时点查 [PricingRuleService](../../billing-module/src/main/java/com/example/platform/billing/app/PricingRuleService.java)。基础金额由 [PricingRule.baseAmount](../../billing-module/src/main/java/com/example/platform/billing/domain/PricingRule.java) 计算。[RatingEngine](../../billing-module/src/main/java/com/example/platform/billing/app/RatingEngine.java) 保存计价记录，报价中的覆盖价与折扣应单独核对。
- [UsageBillingController.getLedger](../../billing-module/src/main/java/com/example/platform/billing/api/UsageBillingController.java) 读取历史账本。旧 `USAGE_CYCLE` 记录保留原引用、主体、金额与币种。核对历史账目无需重跑周期扣费。[BillingCycleServiceTest](../../billing-module/src/test/java/com/example/platform/billing/app/BillingCycleServiceTest.java) 保留超量与包含量内的金额检查，并验证历史账目重读不会新增钱包交易。

## 已退出的入口和仍需保留的职责

商城、购物车、新结账、公开取消付费订阅、手工周期扣费和批量到期扣费入口已经退出。既有结账会话的取消与付费订阅取消是两种不同操作。订单查询、历史支付验证、受保护回调、退款、结算事件、既得权益与钱包记录仍有独立职责。恢复销售前需要重新确认履约归属、金额与币种、真实渠道配置、签名、重放保护、对账及未结事件处理。

返回[中文索引](README.md)。
