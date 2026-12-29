# 媒体平台使用路线

[开发导航 · 从上传、剪辑、导出到私有下载](architecture/current/current-module-status.md)

[技术索引](documentation/documentation-index.md)统一维护契约、实施说明和历史材料的入口。

1. 按[本地构建指南](development/canonical-baseline.md)配置 JDK 25、Gradle 包装器、Podman 和 PostgreSQL 18。先用独立目录跑一次 CPU 渲染，按[验证指南](dev/verify.md)排查缺失的编码器、身份服务和工作进程。
2. 在配置好 OIDC 的项目中登录。用简报选择项目图片和视频关注区间，分别审阅并采纳图文及分镜。打开图文编辑器，修改正文、保存并下载 HTML，断网检查文字和图片。
3. 在分镜中选择一个出现位置和对应素材，在剪辑器预览并确认提案。重新打开保存的版本，按该版本渲染，下载并核对 MP4。
4. [主线记录](architecture/governance/project-state/current-state.yaml)和[能力表](architecture/governance/project-state/creation-capabilities.md)区分已集成能力和本地候选。暂存环境未就绪。结束本地验证仅停止自己启动的进程，保留数据库卷和回执。

修改前先读[仓库规则](../AGENTS.md)、[有效决定](governance/OWNER_DECISIONS.md)与[开发原则](engineering/functional-development-and-module-principles.md)。
