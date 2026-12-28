# 个人 Agent 与独立 HTTP 客户端

需要 Node.js 22 或更高版本、Python 3，以及已被授权访问目标项目的短期凭证。应用的 MCP 端点是同一服务的 `/api/mcp/media`。本地模型示例只为已授权且已有变换支点的画面创建水平居中提案。请仅用已获许可的本地模型及非敏感测试描述。

```bash
npm install
export MEDIA_API_URL='https://<platform-host>'
export MEDIA_MCP_URL="$MEDIA_API_URL/api/mcp/media"
export MEDIA_TENANT='<tenant>'
export MEDIA_PROJECT='<project>'
read -rs -p 'Access token ' MEDIA_ACCESS_TOKEN
export MEDIA_ACCESS_TOKEN
node client.mjs tools
node client.mjs proposal.context <<< '{}'
node client.mjs proposal.list <<< '{}'
python3 openapi.py GET
```

在个人 Agent 中选择 Streamable HTTP 传输、上述 URL 和 Bearer 凭证。授权本地运行 Ollama 后，把具体目标交给示例的 `agent` 模式。模型每轮从实际工具目录与当前已发现的选项作选择。此模式只创建提案。输出的版本 ID 可以交给浏览器中同一项目的创作者。

```bash
export MEDIA_LOCAL_MODEL='<installed-local-model>'
node client.mjs agent <<< '发现当前项目的放置，为我选择的片段创建水平居中提案。'
export MEDIA_PROPOSAL='<proposal-id>'
export MEDIA_VERSION='1'
python3 openapi.py GET '/{id}/versions'
python3 openapi.py POST '/{id}/versions/{number}/preview'
```

独立客户端从运行服务发布的 OpenAPI 中查找路径、动词和 If-Match 参数。调用者检查基线、槽、完整操作顺序、单位、候选画面和摘要后，使用同一个主体提交明确批准。改稿用当前版本作为条件，并从上一版本的 draft 生成新的正文。确认条件使用该主体的 reviewDigest。

```bash
export MEDIA_IF_MATCH='<reviewDigest>'
python3 openapi.py POST '/{id}/versions/{number}/confirm'
python3 openapi.py GET '/{id}/outcome'
python3 openapi.py POST '/{id}/undo/preview'
export MEDIA_IF_MATCH='<undo-preview-batchDigest>'
python3 openapi.py POST '/{id}/undo/confirm'
```

在编辑器中打开 Shared proposals，按标题找到同一项目提案。选择版本，查看与上一版的变化；输入中文修改请求，查看建议，选择保存或拒绝。Review shared proposal 展示候选画面，Confirm shared proposal 才提交时间线。响应中断时先查看 outcome。只读凭证可把项目、提案 ID 和版本交回有写权限的用户。正式渲染另行选择已采用修订及输出范围。
