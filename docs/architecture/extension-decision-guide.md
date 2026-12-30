# 如何定位能力和插件

应用与工作流使用[能力读取契约](../../media-capability-contracts/src/main/java/com/example/platform/extension/api/port/CapabilityRegistryPort.java)，通过能力标识与版本查找实现。对外只显示能力与受支持的输入输出，不返回提供方、清单、运行后端或机器身份。

## 注册和退出

[ProviderPluginHost](../../provider-plugin-runtime-module/src/main/java/com/example/platform/providerplugin/ProviderPluginHost.java) 负责加载可信贡献、验证声明并持有注册句柄。启动失败要撤销本次注册，保留原始失败和清理错误。旧句柄不能撤销后来注册的实现。内嵌贡献和外部包使用同一宿主目录。原有扩展管理、通用执行与命令工具接口均已退出。

## 选择和执行

[组合目录](../../composition-module/src/main/java/com/example/platform/composition/app/RegistryAvailabilityProjection.java) 确定平台是否具备对应的类型适配器。[宿主查询](../../provider-plugin-runtime-module/src/main/java/com/example/platform/extension/api/port/PluginRegistries.java) 按实现标识排序，查找符合契约版本、输入输出和健康要求的声明，并重新核对实现与清单。内部绑定仅供规划使用。注册成功不能证明工作节点可用或执行成功。执行前仍要完成授权、额度、工作节点和内容绑定检查。

完整调用路径和负例见[架构与能力检索](../../ARCHITECTURE_AND_CAPABILITIES.md#怎样判断能力是否可用)。
