# 媒体平台使用路线

[技术索引](documentation/documentation-index.md)统一维护契约、实施说明和历史材料的入口。

1. 按[本地构建指南](development/canonical-baseline.md)配置 JDK 25、Gradle 包装器、Podman 和 PostgreSQL 18。先用独立目录跑一次 CPU 渲染，按[验证指南](dev/verify.md)排查缺失的编码器、身份服务和工作进程。
2. 在配置好 OIDC 的项目中登录。用简报选择项目图片和视频关注区间，分别审阅并采纳图文及分镜。打开图文编辑器，修改正文、保存并下载 HTML，断网检查文字和图片。
3. 在分镜中只选一个出现位置，生成共享提案并在剪辑器确认。进入创作集合，核对简报、图文、分镜和时间线版本。填写视频终点和交付集名称，核对后批准。分别生成 HTML 和 MP4。关闭浏览器后用同一账号重新登录，在集合历史按名称选择交付集，刷新交付状态。任务完成后点击“继续准备 MP4”，就绪后分别下载文件与本次清单。核对本地文件的长度和 SHA-256。清单中的核验结果只记录当前页面的下载操作。恢复历史选择后只改一个版本，旧交付集仍可读取。
4. [主线记录](architecture/governance/project-state/current-state.yaml)和[能力表](architecture/governance/project-state/creation-capabilities.md)区分已集成能力和本地候选。暂存环境未就绪。结束本地验证仅停止自己启动的进程，保留数据库卷和回执。

修改前先读[仓库规则](../AGENTS.md)、[有效决定](governance/OWNER_DECISIONS.md)与[开发原则](engineering/functional-development-and-module-principles.md)。
