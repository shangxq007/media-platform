import { readFileSync } from 'node:fs'
import { Client } from '@modelcontextprotocol/sdk/client/index.js'
import { StreamableHTTPClientTransport } from '@modelcontextprotocol/sdk/client/streamableHttp.js'

const endpoint = new URL(process.env.MEDIA_MCP_URL)
const projectId = process.env.MEDIA_PROJECT
const token = process.env.MEDIA_ACCESS_TOKEN
if (!token || !projectId || (endpoint.protocol !== 'https:' && endpoint.hostname !== '127.0.0.1')) {
  throw Error('Configure an authorized project, credential and HTTPS or loopback endpoint')
}
const evidence = []
const client = new Client({ name:'creative-proposal-example',version:'1.0' },{ capabilities:{} })
const transport = new StreamableHTTPClientTransport(endpoint,{ requestInit:{ headers:{ Authorization:'Bearer ' + token } },
  fetch: async (url,init) => {
    const response = await fetch(url,init)
    const body = init?.body ? JSON.parse(init.body) : {}
    evidence.push({ rpc:body.method,tool:body.params?.name,status:response.status,protocol:response.headers.get('mcp-protocol-version') })
    return response
  } })
async function call(name,args) {
  const result = await client.callTool({ name,arguments:{ ...args,projectId } })
  if (result.isError) throw Error(JSON.stringify(result.structuredContent ?? result.content))
  return result.structuredContent ?? JSON.parse(result.content[0].text)
}
async function agent(goal,tools) {
  let context, prior = '', available
  const transcript = []
  for (let i=0;i<6;i++) {
    const recipes = (context?.recipes ?? []).filter(r => !r.archived && r.definition.slots.length === 1)
    const targets = context?.targets ?? []
    available = ['proposal.context','proposal.list',...(recipes.length && targets.length ? ['proposal.create'] : [])].filter(name => tools.some(t => t.name === name))
    const choices = { actions:available,recipes:recipes.map((r,i) => [String(i),r.name,r.version,r.definition.slots[0].name]),
      targets:targets.map((t,i) => [String(i),t.placement.clipId,t.start,t.end]),previous:prior }
    const instruction = 'Choose the next actual MCP tool to achieve the user goal. Inspect project context to find placements and recipes. Once found, create the requested proposal. Select recipe and target by their numeric index in the discovered choices. Never confirm an edit.'
    const request = { model:process.env.MEDIA_LOCAL_MODEL ?? 'qwen3:0.6b',stream:false,think:false,options:{ temperature:0 },
      messages:[{ role:'system',content:instruction },{ role:'user',content:JSON.stringify({ goal,choices }) }],
      format:{ type:'object',properties:{ tool:{ type:'string',enum:available },recipe:{ type:'integer',minimum:0,maximum:Math.max(0,recipes.length-1) },
        target:{ type:'integer',minimum:0,maximum:Math.max(0,targets.length-1) } },required:['tool','recipe','target'] } }
    const response = await fetch('http://127.0.0.1:11434/api/chat',{ method:'POST',headers:{ 'Content-Type':'application/json' },redirect:'error',body:JSON.stringify(request) })
    if (!response.ok) throw Error('Local inference unavailable')
    const output = await response.json()
    const selection = JSON.parse(output.message.content)
    transcript.push({ choices,selection,model:output.model,inputTokens:output.prompt_eval_count,outputTokens:output.eval_count,nanoseconds:output.total_duration })
    if (!available.includes(selection.tool)) throw Error('Model selected an unavailable tool')
    if (selection.tool === 'proposal.context') {
      context = await call(selection.tool,{})
      prior = 'Context discovered. Choose the requested recipe and target to create the proposal.'
    } else if (selection.tool === 'proposal.list') {
      const list = await call(selection.tool,{})
      prior = 'The project has ' + list.items.length + ' proposals. A new bound use requires context.'
    } else {
      const recipe = recipes[selection.recipe],target = targets[selection.target]
      if (!recipe || !target) throw Error('Local model selected an unavailable item')
      const draft = { title:recipe.name,refId:'main',baseRevisionId:context.revisionId,baseContentHash:context.contentHash,
        recipe:{ recipeId:recipe.recipeId,version:recipe.version,contentDigest:recipe.contentDigest,
          bindings:[{ ...target.placement,slot:recipe.definition.slots[0].name }] },adjustments:[] }
      const version = await call(selection.tool,{ draft })
      return { version,transcript }
    }
  }
  throw Error('Local model did not complete the requested handoff within six decisions')
}
try {
  await client.connect(transport)
  const catalog = (await client.listTools()).tools
  const action = process.argv[2] ?? 'tools'
  const result = action === 'tools' ? catalog : action === 'agent' ? await agent(readFileSync(0,'utf8'),catalog) :
    await call(action,JSON.parse(readFileSync(0,'utf8') || '{}'))
  console.log(JSON.stringify({ result,evidence }))
} finally { await client.close() }
