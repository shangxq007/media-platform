# Media Platform

[中文使用路线](docs/README-ZH.md) · [Technical index](docs/documentation/documentation-index.md) · [Project state and creation planning](docs/architecture/governance/project-state/current-state.yaml)

Media Platform lets creators edit an illustrated article and assemble a film in the same project. Editors choose when a reviewed proposal changes a timeline. Earlier revisions remain available for comparison and recovery. The local Production workspace in this checkout is under review.

## Quick Start

Use a clean checkout, a Linux workstation with JDK 25, Node 22 and npm, Python 3, Git and a C11 compiler. Run from the repository root. Use an empty, privately owned directory for evidence. The wrapper downloads Gradle 9.1.0 and Maven dependencies. npm uses the frontend lockfile.

```sh
python3 -I -B scripts/dev/verify preflight --level l1
(cd frontend && npm ci && npm run typecheck)
./gradlew --no-daemon --max-workers=2 :platform-app:bootJar :platform-app:ffmpegWorkerBootJar
```

The API includes the checked-in UI. To rebuild it, run `npm run build` under `frontend` and then rebuild the API. Check the resulting static files before committing. For a disposable first render, follow the [clean CPU walkthrough](docs/development/canonical-baseline.md). It needs rootless Podman, bubblewrap, FFmpeg, OpenSSL, curl and nsenter. It downloads the pinned tooling and images, prepares an isolated PostgreSQL 18 and Temporal run, authenticates test actors and shuts down its own resources. Choose a new non-existent output path. Inspect its result before removing any evidence.

```sh
python3 -I -B scripts/dev/first-render --output "$HOME/media-first-render-new"
```

For interactive use, sign in through the configured OIDC issuer with project write access. A database alone cannot supply identity, workflow scheduling or media workers. Keep credentials outside Git. Check [verification prerequisites](docs/dev/verify.md) and [worker runtime](docs/dev/ffmpeg-worker-runtime-contract.md) when a service is unavailable. Stop foreground services with Ctrl+C. For a private Compose project, use the same project name, environment and file with `down` and retain volumes.

## Two creator tasks

1. In Workflows open **One brief**, select the project JPEG, video interest and workflow template, prepare both outputs, then review and adopt each separately. Open the article editor, change a paragraph, save and download the HTML. Open it offline and check the text and picture.
2. In Storyboard select a candidate for one occurrence. Prepare a shared proposal and confirm it in the editor. Open **Production / 创作集合**, select the brief, article, board and saved timeline, choose the video end time, name a delivery set and review pins before approving. Choose **生成 HTML** and **生成 MP4** separately. If the browser closes, sign back in with the same account, open the project, choose the approval by name in 集合历史 and click 刷新交付状态. A pending job keeps its ID. Use 继续准备 to finish an existing delivery, or 重试失败的 MP4 only after a terminal failure. Download both ready files and the manifest. Check the files on disk against the manifest lengths and SHA-256 values. The manifest separates server readiness from byte verification on this page. Restore old choices to a new draft to change a single selection. These actions do not publish content.

The collection currently supports one slot per type and 320×240 video at 24 fps. The editor supports more output options. Automated deployment, unrestricted generation and model access are outside this walkthrough. Staging is not ready.

## Architecture Overview

- `frontend/src/product` contains the mounted editors. `platform-app` owns application wiring and the creative workspace.
- Domain modules own permissions, revisions, assets, execution and delivery. See the [architecture entry](docs/architecture/current/architecture-entrypoint.md) and [development principles](docs/engineering/functional-development-and-module-principles.md).
- [Build and storage baseline](docs/development/canonical-baseline.md) covers project counts, database migrations and image contexts.

## Documentation Entry Point

Start with the [technical index](docs/documentation/documentation-index.md) for current contracts and the [creation roadmap](docs/architecture/governance/project-state/creation-roadmap.md) for future work. Find existing implementations in the [capability map](docs/architecture/ARCHITECTURE_AND_CAPABILITIES.md). Review [AGENTS.md](AGENTS.md) before repository changes. Use [supported startup, verification and recovery](docs/deployment/DEPLOY.md).

## 测试

Run `python3 -I -B scripts/dev/verify guards` and `(cd frontend && npm run architecture:guard && npm run test -- --maxWorkers=2)`. Follow the [database test guide](scripts/testinfra/README.md) for integration tests. An unavailable host preflight and a separately verified isolated run are distinct results.
