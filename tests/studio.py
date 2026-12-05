#!/usr/bin/env python3
"""HTTP integration: localhost session/origin boundaries, project load, malformed edits; no WeChat calls."""
import argparse, json, os, re, socket, subprocess, time, urllib.request, urllib.error
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument("workspace");parser.add_argument("source");parser.add_argument("sha256")
args=parser.parse_args()
with socket.socket() as sock:
    sock.bind(('127.0.0.1', 0)); port = sock.getsockname()[1]
env={k:v for k,v in os.environ.items() if k not in ('WECHAT_APP_ID','WECHAT_APP_SECRET')}
proc=subprocess.Popen(['java','-jar','java/target/ai-ring-workflow-0.2.0.jar','studio',args.workspace,args.source,args.sha256,str(port)],env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
base=f'http://127.0.0.1:{port}'
def request(path,headers=None,data=None):
    req=urllib.request.Request(base+path,headers=headers or {},data=data)
    try:
        with urllib.request.urlopen(req,timeout=10) as response:return response.status,response.read()
    except urllib.error.HTTPError as error:return error.code,error.read()
try:
    for _ in range(100):
        try:status,page=request('/');break
        except OSError:time.sleep(.05)
    else:raise AssertionError('studio did not start')
    assert status==200 and '发送到公众号草稿箱'.encode() in page
    assert b"connect-src 'self'" in page and b"connect-src 'none'" not in page
    token=re.search(rb"const bridgeToken='([^']+)'",page)[1].decode()
    assert request('/api/project')[0]==400
    headers={'X-Studio-Token':token}
    code,project=request('/api/project',headers)
    assert code==200 and json.loads(project)['version']==2
    bad={**headers,'Origin':'https://untrusted.example','Content-Type':'application/json'}
    assert request('/api/draft',bad,b'{}')[0]==400
    assert request('/api/draft',{**headers,'Content-Type':'application/json'},b'{}')[0]==400
    code,result=request('/api/draft',{**headers,'Origin':base,'Content-Type':'application/json'},b'{}')
    assert code==400 and 'expected V2 project' in json.loads(result)['message']
    assert b'WECHAT_APP_SECRET' not in page and b'__BRIDGE_TOKEN__' not in page
    print('PASS: Java studio page/project/session/origin/invalid revision; no WeChat writes')
finally:
    proc.terminate();proc.wait(timeout=10)
