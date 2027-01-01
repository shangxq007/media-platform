# 本地容器入口与恢复

从仓库根目录选择一个场景。先读[部署架构](../architecture/08-deployment-architecture.md)与[开发基线](../development/canonical-baseline.md)。以下入口不会授予发布、推广或部署权限。

## 开发环境

本地编译使用 JDK 25 和 Gradle Wrapper 9.1.0。可选的 JDK 管理方式见[开发基线](../development/canonical-baseline.md#repository-root)。按场景准备无根 Podman 和受支持的 Compose 命令。检查 API 的 HTTP 8080 和应用 PostgreSQL 18 的 TCP 5432 端口。Authentik 使用独立的 PostgreSQL 16 数据库，不能共享应用数据库卷。

## 配置检查

```sh
./scripts/infra-validate.sh
./scripts/local-docker-test.sh
./scripts/validate-production-readiness.sh
./scripts/verify-egress-smoke-config.sh
```

使用 rootless Podman 运行隔离工作负载。前两项默认只检查 Compose 配置，需要 Docker Compose v2。后两项均无参数。逐项检查退出状态，失败即停。配置检查不能证明出站限制或服务可用。

配置检查还需要 Python 3 和 PyYAML。脚本检查根应用、开发默认与 s3、独立 PG18、登录和 RustFS 实验环境六种配置，并用独立项目名和端口验证并用时的分配。按 Linux 直接绑定模型判断初始化 SQL 与蓝图的访问权限。宿主能读取文件，不代表容器账号能读取。先核对镜像用户及组、用户命名空间、访问控制和实际挂载范围。若角色脚本仅限其属主读取且初始化用户不同，应停止并交由环境负责人核准访问方式。工作器还需核实健康脚本在最终镜像中可由运行用户读取。若构建上下文保留仅属主可读模式且复制时文件归 root 所有，这项检查会失败。不要为通过检查而放宽私有目录权限。

## 选择服务

| 目的 | 文件和约束 |
| --- | --- |
| API 与数据库 | docker-compose.yml 使用 prod 配置。docker-compose.dev.yml 为独立开发入口，附带 8090 远端渲染与 8091 沙箱，s3 为可选配置。不要叠加两个文件 |
| 独立数据库 | docker-compose.local-postgres.yml 使用 PG18。与应用数据库默认争用 5432，可用 POSTGRES_PORT 分开 |
| 登录 | docker-compose.authentik.yml 独立管理 PG16、Redis 和私密配置。不得复用为应用卷 |
| 对象存储 | 开发 s3 或 infra/lab/rustfs/docker-compose.yml。分别指定项目名、卷和密钥。9000 与 Authentik 冲突，预先调整 RUSTFS_API_PORT 和 RUSTFS_CONSOLE_PORT |

各项目使用独立名称，先核对端口、数据目录、镜像、宿主挂载权限和运行用户。通过受控环境提供各文件要求的密钥。根应用的初始化、迁移、API、工作器密码分开管理。开发配置在解析时就需要 RustFS 凭据。工作器每次启动需要新的实例身份。外部登录需要容器与浏览器均可访问的签发方。不要把展开后的配置、凭据或访问令牌写入日志。

## 启停和数据

仅在获准的独立主机上按开发基线操作。首次启动在空 PG18 卷执行 scripts/database/compose-roles.sql，数据库健康后由 mp_migrator 迁移，成功后 API 使用 mp_api。旧卷不会自动重跑初始化。先核验版本、角色、迁移与备份，再恢复原项目。禁止把 PG16 卷直接挂到 PG18。

scripts/local-docker-test.sh 的 --run 参数专用于 Docker，会连接宿主 Docker 套接字并启动 app 及依赖。无根 Podman 隔离验证只使用脚本的默认配置检查，禁止使用该参数或接入宿主引擎。确认已授权环境的 Compose 提供程序、命名空间、资源限制、项目名和卷归属后，再由该环境启动所需角色。身份不明时保留现场，仅停止自己的项目。scripts/smoke-local.sh 仅接受回环 HTTP 地址，默认 8080。健康探测不能证明实际编辑、调度或成片。

根镜像、远端工作器和沙箱从根上下文构建。React/Vite 在 frontend 下单独开发。独立 Temporal FFmpeg 工作器的构建目录和运行要求见[工作器契约](../dev/ffmpeg-worker-runtime-contract.md)。旧的 PG16 应用组合已退役。jOOQ 由 scripts/generate-jooq.sh 转交 typed-schema-module 的受控生成器。OpenTofu 本地示例仅供检查输入关系，不提供生效的变量覆盖。

## 工作器准入和恢复

按[工作流启动说明](../workflow/workflow-foundation.md)单独启动非 Web 工作流进程，确认 workflow-process、shot-delivery-v1、creative-process-v1 三条队列的轮询。API 和媒体 WORKER 均不得接管这些队列。仅有轮询不能证明工作流已执行。

独立 HTTP 渲染器和 Temporal 媒体 WORKER 按一对进程启动。先为渲染器提供全新的 APP_REMOTE_WORKER_INCARNATION_ID、独立密钥、受信任的 TLS 证书以及与安装登记一致的节点和物理主机。确认 HTTPS 8090 健康后再启动 WORKER，配置 platform.ffmpeg-worker.remote 下的 endpoint、api-key 和已审批 binding。仅启用开发组合的 HTTP 服务不能证明该链路可用。

WORKER 使用独立随机进程队列。它在注册前通过认证连接认领渲染器，随后每次续约前复查同一配对。健康探测不授予执行资格。复查失败时停止续约并立即拒绝该绑定的新任务，已发出的观测按原有效期过期。恢复原连接可继续复查。任何一方换代时，先排空、停止旧进程对，按上述次序启动两端并确认新观测及策略应答。不得把登记结果复制给渲染器。

管理员登录 /admin/workers，核对工作区、主机、节点、获批预设和本地限额。WORKER/COMBINED 启动后登记实例、报告能力并发送心跳。核对已批准版本、策略确认、当前进程和共享主机容量后，方可由 Temporal 按绑定分派。区分无合格节点与容量繁忙。重启须换实例，旧实例过期后不得接单。见[工作器管理](../architecture/current/native-worker-administration.md)。

API 默认 8080。独立 HTTP 渲染进程使用 8090，沙箱使用 8091，两者由受控配置定位，不加入上述登记循环。远程渲染须验证 TLS、认证、实例和绑定，关联流式响应，拒绝过期实例、误路由和旧回调。独立验证沙箱隔离与代理出站拒绝。健康失败先停止分派并保留现场。

升级前保存同一恢复点的镜像摘要、配置、数据库与迁移、对象版本、身份和队列。隔离不兼容写入，在独立环境恢复已核准的完整基线，核对健康、认证读写、渲染结果、单次提交和结算，再验证前向恢复。保留上一个可用集。未经授权不得发布或部署。

## 本地验证空间

由监督器指定同一私有状态目录和互不嵌套的作业目录，均在仓库外。先核对所有历史保留量、可用空间、元数据、缓存、数据库、恢复集、镜像解包和验证输出。仅在首次建账时对空目录执行 python3 -IB scripts/dev/storage_guard.py --state "$STATE" --initialize。中断、丢账、路径变更或无法确认进程占用时暂停，禁止重建状态来绕过保留。

重型 verify 和 first-render 通过 python3 -IB scripts/dev/storage_guard.py --state "$STATE" --root "$JOB" "$PEAK_MIB" "$TOTAL_MIB" -- COMMAND 启动。每个写入根单列一组 --root。增量峰值和总量上限以 MiB 计，另保留本机规定的空间下限和安全余量。证据、缓存和输出必须位于受控目录。监督器从外层限制写入，分别核对进程、挂载、容器、存储层、导出及保留物后才允许下一作业。测量记录不授予删除权限。
