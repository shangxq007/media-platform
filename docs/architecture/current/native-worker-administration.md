# 直接管理 Worker 的登记、授权与派发

管理员从管理区打开 **Workers**（`/admin/workers`），选择获准的工作区。身份系统分别检查 `worker.nodes.read` 和 `worker.nodes.manage`。为操作员分配两项，为值班观察员只分配读取。每次创作或提交仍使用原有项目权限。独立登录的 Creator、Agent、MCP 和公开 OpenAPI 使用平台能力名称。节点名称、实现、设备和进程队列只出现在内部管理与执行面。

## 首次安装与无人值守加入

数据库所有者在安装阶段用原有基础设施信任链创建独立 PostgreSQL LOGIN，凭据通过现有 Worker 凭据交付方式安装。登录继承 `mp_worker` 的运行权限；禁止提升权限与切换角色。示例中的标识须替换成安装方分配的值。先确认工作区确属该租户。一个物理资源域只分配一个稳定 host_id，每个独立安装分配自己的 node_id 和凭据。显示名可重复。硬件型号和主机自报的标签均不能选择预设。安装端先配置展示及运行范围，再启动打包的 WORKER。

```sql
-- 平台基础设施所有者在受控安装事务中执行。LOGIN 的认证材料由安装方单独配置。
CREATE ROLE studio_worker_a LOGIN INHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
GRANT mp_worker TO studio_worker_a WITH INHERIT TRUE, SET FALSE;
ALTER ROLE studio_worker_a SET search_path = pg_catalog;

INSERT INTO worker_fabric.wf_native_host (host_id, concurrent_jobs) VALUES ('studio-host', 1);
INSERT INTO worker_fabric.wf_native_enrollment (node_id, login_name, host_id, tenant_id, workspace_id, label)
SELECT 'studio-a', 'studio_worker_a', 'studio-host', w.tenant_id, w.id, 'Studio'
FROM identity.workspace w WHERE w.id = 'approved-workspace' AND w.tenant_id = 'approved-tenant';
```

检查安装事务确实写入一行。另一进程共用物理主机时沿用同一 host_id。无人值守安装可在同一事务设置 `preset_version`、`policy_version=1` 与完整 `desired`，其中 `enabled` 是已审查的 `能力@绑定SHA256` 明确集合。可以从相同发行版已核准的安装导出这些键，部署审批人逐项确认。新安装的软件或新版本绑定需要另行授权。单机升级先停止接受新工作，等现有 Temporal 作业终结，在 V7 安装时把既有可信登录绑定到原来的 `local` / `local-ffmpeg` 和明确批准的工作区与预设，然后重启。历史租约、收据、旧迁移及内容标识继续沿原链查阅。COMBINED 使用它自己的登录和登记。远端池的机器无需执行本节。

## 机器所有者的本地限制

`platform.worker.approved-implementations` 明确部署批准的实现。其初始集合为本平台已有的两个 CPU 实现。安装方可进一步收窄。`platform.worker.local-policy` 指向 Worker 能读取的 JSON 文件。通过同目录临时文件原子更名更新，心跳及新领取会重新读取。更换登录、安装 JAR、挂载运行时、物理主机绑定或部署批准名单需要重新启动相应进程。使用新进程完成资格检查后才能使用新绑定。

| 配置实例 | 本地文件内容 | 运行结果 |
| --- | --- | --- |
| CPU 自动发现 | `{"mode":"automatic","slots":1,"devices":[]}` | 根据已安装并实际通过探测的获批实现显示能力，由工作区批准执行 |
| 同机受限 | `{"mode":"allowlist","allow":["media.thumbnail"],"disclose":["media.thumbnail"],"devices":[],"slots":1,"maxWidth":640,"scratchBytes":3221225472}` | 只披露该能力，约束绑定栅格宽度与临时空间；任一资格条件不满足即拒绝 |
| 清空允许集 | `{"mode":"allowlist","allow":[]}` | 已披露的能力可以用于诊断，可领取集合为空 |
| 排空 | `{"drain":true,"slots":1}` | 停止新领取，已通过准入的图可在原有撤销和围栏下结束 |
| 未来混合设备 | `{"devices":["renderD128"],"allowCpuFallback":false,"exclude":["media.thumbnail"],"slots":1}` | 只报告在进程中实际可见、且允许披露的设备。对偏好加速的绑定禁止 CPU 回退；本版本无合格的加速实现 |

`disclose` 省略时可报告已知实现，显式空集隐藏全部；`hosts` 进一步限制哪些可信主机允许工作。`devices` 只缩小可见设备。CPU、内存、scratch 和并发都取本机上限与工作区上限的较小值。声明设备、安装插件、把上限调高都不能获得额外执行权。本地探测或配置读取失败会撤回该次可用集合。页面显示上一观测时间、版本及原因。只在 Linux 实测支持的环境运行。NVDEC、CUDA 和 NVENC 各需单独资格和测量。

## 值班操作

| 角色 | 检查范围 | 可以更改 |
| --- | --- | --- |
| 机器所有者 | 本地安装、可见设备、CPU、内存、scratch、准入范围 | 本地配置与部署批准范围 |
| 读取操作员 | 工作区内节点列表、配置、资格、最近观测和活动任务 | 读取 |
| 管理操作员 | 相同范围内的节点和当前策略版本 | 能力、设备、资源上限、排空与恢复 |
| 项目创作者 | 本项目的中性能力、输出、可操作诊断 | 在项目权限内提交编辑和作业 |

首次登记后打开节点，检查版本范围、依赖和本地限制，选中一项并保存。观察期望及确认版本相同后提交匹配的项目作业。中央禁用或暂停会马上挡住新准入。节点离线时仍可修改已知策略，回归时由新进程确认。旧浏览器的保存会被版本检查拒绝，草稿保留；重复同一请求 ID 不会增加审计行。排空期间查看活动作业，必要时由项目授权者使用原有取消接口。恢复时检查每个实现的当前资格与中央批准。

```mermaid
stateDiagram-v2
    [*] --> Pending: 可信登录首次登记
    Pending --> AwaitingAck: 管理员保存或安装方预设
    AwaitingAck --> Available: 当前进程确认版本且资格通过
    Available --> Busy: 原子占用活动槽和原生任务资源
    Busy --> Available: 已释放且仍获准
    Available --> Draining: 停止新准入
    Busy --> Draining: 保留已准入工作
    Draining --> AwaitingAck: 恢复并核对当前策略
    Available --> Offline: 登记到期
    Offline --> AwaitingAck: 重新登记与确认
```

## 责任与故障边界

Temporal 的共享工作队列处理工作流和轻量定位活动。已绑定的图按项目范围、版本化绑定、栅格、策略、资格与容量匹配。原生执行活动投递到一个进程专属的队列。领取者重读本地策略，校验进程、工作区、有效期及确认版本，并在数据库事务中按主机及节点串行领取图槽。图内每项仍须取得既有 Native Pull 原子授予和物理预留。真实发布走已有代际围栏。状态和租约过期不会作为物理进程已退出的凭据。旧图槽在进程更替且无未释放原生预留时回收；不确定的物理状态继续保留既有恢复约束。控制面分区时新领取无法通过。心跳每 10 秒刷新，有效期 30 秒；新工作最多进行 90 次有界选址，忙时等待 2 秒，私有队列无人领取时单次调度等待至多 10 秒。满载与永久不匹配采用不同处理。

版本化能力及产品图属于 Capability Registry 和平台绑定流程。直接管理的 Worker 使用本章的登录和进程队列。OpenCue Role V2 的未来适配器可向同一能力/绑定边界报告池级合同与可用性，农场内部负责物理放置及独占资源。该池的物理资源必须排除在本地 Worker 可分配预算之外。Temporal、正式输出提交、项目权限、时间线与创作操作标识仍由原有所有者控制。

## 能力、报价与作业资格（OD-031）

平台注册可独立验收的结果合同。解码、缩略图、合成、输出各有消费方、输入、结果和发布条件。媒体格式、尺寸、alpha、时序及精度适合作为合同边界内的特性。算子内部采样和插值共享每帧数据，拆为独立任务会增加传输和重采样误差。可缓存、可重试且具有独立消费者的分析结果或三维预览则适合在将来的版本化产物边界交接。数据归属、复制成本、项目授权和新绑定必须在放置前验证。风格、行业和创作意图由配方及工作流承载。

安装方可以在首次注册前绑定登录、物理资源和明确的预设。在线后，在管理区 Workers 查看每个版本与实现的独立报价及其资源需求。中央授权精确匹配绑定；同名的另一实现或后续版本需单独批准。离线时可收紧既有政策。设备消失后的暂停和禁用可保留原设备限制，也可明确移除失效选择；重新出现的设备不能自行获得新审批。设备限制只约束执行信封。当前加速实现均需后续资格测量。

后台按当前生效策略显示单项可用性与预留。草稿到保存后才生效。具体项目还须通过数据、阶段、绑定、输入和资源约束。派发检查整个图的全部精确绑定，按节点和物理主机共享预算限制并发。部分节点的互补批准不能拼成一个可执行节点。Temporal 负责等待，Worker Fabric 原子准入与围栏，Timeline 仍由 Operation 写入。将来可在绑定前考虑获准的实现，但必须记录新物理选择及缓存来源，语义变化需要重新审查。
