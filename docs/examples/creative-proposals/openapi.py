"""Use the published HTTP contract with a token from the environment. Supply JSON on stdin for writes."""
import json, os, sys, urllib.request, urllib.parse

base=os.environ['MEDIA_API_URL'].rstrip('/')
url=urllib.parse.urlparse(base)
if url.scheme!='https' and (url.scheme!='http' or url.hostname!='127.0.0.1'):
    raise ValueError('HTTPS or workstation loopback required')
headers={'Authorization':'Bearer '+os.environ['MEDIA_ACCESS_TOKEN'],'Accept':'application/json'}
def request(path,method='GET',body=None,match=None):
    h={**headers,'Content-Type':'application/json'}
    if match is not None: h['If-Match']='"'+match+'"'
    data=json.dumps(body).encode() if body is not None else None
    with urllib.request.urlopen(urllib.request.Request(base+path,data=data,headers=h,method=method),timeout=90) as r:
        return json.load(r)
spec=request('/v3/api-docs')
root='/api/tenants/{tenant}/projects/{project}/creative-proposals'
paths={p:s for p,s in spec['paths'].items() if p.startswith(root)}
if len(paths)<10: raise ValueError('Missing published proposal lifecycle')
method=(sys.argv[1] if len(sys.argv)>1 else 'GET').upper()
template=root+(sys.argv[2] if len(sys.argv)>2 else '')
op=paths[template][method.lower()]
values={'tenant':os.environ['MEDIA_TENANT'],'project':os.environ['MEDIA_PROJECT'],'id':os.getenv('MEDIA_PROPOSAL',''),'number':os.getenv('MEDIA_VERSION','')}
match=os.getenv('MEDIA_IF_MATCH')
for field in op.get('parameters',[]):
    if field['in']=='header' and field['required'] and field['name']=='If-Match' and not match:
        raise ValueError('Supply the current version or exact review digest in MEDIA_IF_MATCH')
body=json.load(sys.stdin) if op.get('requestBody',{}).get('required') else None
print(json.dumps(request(template.format(**{k:urllib.parse.quote(v,safe='') for k,v in values.items()}),method,body,match),ensure_ascii=False))
