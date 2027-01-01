# 本地 Compose 服务

在私有 Linux 主机的仓库根目录使用 Docker Compose v2。先看[开发基线](../development/canonical-baseline.md#private-startup-and-recovery)了解离线验证、进程职责和恢复条件。需要交互式登录时请使用已配置 OIDC 的安装和项目账户。以下组合均不提供完整的登录、Temporal 和成片验证环境。

## 选择一个组合

| 文件 | 启动范围和宿主端口 | 持久数据 |
| --- | --- | --- |
| [docker-compose.yml](../../docker-compose.yml) | PostgreSQL 18 使用 5432。迁移成功后 API 以 prod 配置使用 8080。生产检查和身份服务仍需单独满足 | pgdata18 挂到 /var/lib/postgresql，app-storage 挂到 /data/storage |
| [docker-compose.dev.yml](../../docker-compose.dev.yml) | 同样的数据库、迁移和 API，另有仅回环可见的渲染 8090 和沙箱 8091。s3 配置可选 | pgdata18 同上，mediadata 挂到 /data/platform。RustFS 使用 objectdata |
| [docker-compose.local-postgres.yml](../../docker-compose.local-postgres.yml) | 仅 PostgreSQL 18，固定容器名 media-platform-postgres 和 5432。无应用角色初始化 | media-platform-postgres18-data 挂到 /var/lib/postgresql |
| [docker-compose.authentik.yml](../../docker-compose.authentik.yml) | 独立身份服务，9000，含 Authentik 后台任务、Redis 和独立 PostgreSQL 16 | authentik-pg 挂到 /var/lib/postgresql/data，authentik-redis 挂到 /data。两项身份服务只读挂载 [蓝图](../authentik/blueprint-media-platform-claims.yaml) |

前三个组合占用同一数据库端口。开发组合的 `--profile s3` 会启用 9000 和 9001，与 Authentik 冲突。固定端口和固定 Worker 身份不支持直接扩副本。不同工程名不能解决端口冲突。仅在隔离网络使用这些文件，特别注意未限定回环的映射和示例默认值。

## 启动前

- 使用私有输入填写[环境模板](../../.env.example)中的相应项。不要提交本地环境文件、打印展开后的 Compose 配置或分享未经脱敏的日志。示例和默认值不能用作实际凭据。
- 前两个组合分别提供 POSTGRES_PASSWORD、SPRING_FLYWAY_PASSWORD、SPRING_DATASOURCE_PASSWORD、WORKER_DATASOURCE_PASSWORD 和 APP_JWT_SECRET。[初始化脚本](../../scripts/database/compose-roles.sql)仅在新库运行。mp_migrator 负责迁移，mp_api 只在启动时验证版本，mp_worker 供媒体进程使用。保持 COMBINED_DATASOURCE_PASSWORD 为空，使 mp_combined 保持禁止登录。现有库需核对实际角色与授权。
- 默认组合必须提供 SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI。使用获准的 OIDC 发行者，核实 API 容器可达其发现端点且令牌发行者完全一致。缺少时配置检查会拒绝启动。保留生产认证和权限校验。
- 开发组合另需 APP_REMOTE_WORKER_API_KEY 和每次启动都不同的 APP_REMOTE_WORKER_INCARNATION_ID。SPRING_PROFILES_ACTIVE 缺省为 dev。渲染和沙箱进程不会替代工作流进程，API 不启动 Worker。启用 s3 前核对 RUSTFS_ACCESS_KEY 和 RUSTFS_SECRET_KEY，新建服务不会自动切换已有对象的位置。
- Authentik 需独立的 AUTHENTIK_SECRET_KEY 和受保护的身份数据。请单独核对发行者、回调地址及客户端，启动服务本身不会配置平台登录。

## 启停与恢复

先确认本机 Docker 上下文、专属工程名、文件和端口。为新环境使用尚未占用的工程名，恢复时使用原工程名和卷。构建上下文均为仓库根目录。以下以开发组合为例。

```bash
: "${PRIVATE_PROJECT:?请指定本人的本地工程名}"
docker compose -p "$PRIVATE_PROJECT" -f docker-compose.dev.yml config --quiet
docker compose -p "$PRIVATE_PROJECT" -f docker-compose.dev.yml up -d --build
docker compose -p "$PRIVATE_PROJECT" -f docker-compose.dev.yml ps -a
bash scripts/smoke-local.sh
docker compose -p "$PRIVATE_PROJECT" -f docker-compose.dev.yml down
```

若启动失败，先看 db 健康和 migrate 退出码，再核对角色、挂载、磁盘和端口。已有数据须先保护数据库、媒体卷和对应版本。按 [Flyway 升级与恢复指南](../database/flyway-migration-baseline.md)处理版本不符，保留原卷和失败记录。旧版 PG 的数据目录不能直接挂给 PG18。更多检查见[本地排障](../runbook-local-docker.md)。

[开发环境与资源要求](environment-resource-requirements.md)
