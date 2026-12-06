#!/usr/bin/env python3
"""HTTP integration: localhost session/origin boundaries, project load, malformed edits; no WeChat calls."""
import io, zipfile, argparse, json, os, pathlib, re, socket, subprocess, time, urllib.request, urllib.error
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument("workspace");parser.add_argument("source");parser.add_argument("sha256")
args=parser.parse_args()
with socket.socket() as sock:
    sock.bind(('127.0.0.1', 0)); port = sock.getsockname()[1]
env={k:v for k,v in os.environ.items() if k not in ('WECHAT_APP_ID','WECHAT_APP_SECRET','SENSENOVA_API_KEY')}
env['AIRING_ARTICLE_DIR']=str(pathlib.Path(args.workspace)/'01_原包'/args.source/args.sha256)
proc=subprocess.Popen(['java','-jar','java/target/ai-ring-workflow-0.2.0.jar','studio',args.workspace,args.source,args.sha256,str(port)],env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
base=f'http://127.0.0.1:{port}'
def request(path,headers=None,data=None):
    req=urllib.request.Request(base+path,headers=headers or {},data=data)
    try:
        with urllib.request.urlopen(req,timeout=10) as response:return response.status,response.read()
    except urllib.error.HTTPError as error:return error.code,error.read()
try:
    for _ in range(600):
        try:status,page=request('/');break
        except OSError:
            if proc.poll() is not None:raise AssertionError(proc.stderr.read().decode())
            time.sleep(.05)
    else:raise AssertionError('studio did not start')
    assert status==200 and '发送到公众号草稿箱'.encode() in page
    assert b"connect-src 'self'" in page and b"connect-src 'none'" not in page
    token=re.search(rb"const bridgeToken='([^']+)'",page)[1].decode()
    assert request('/api/project')[0]==400
    headers={'X-Studio-Token':token}
    code,project=request('/api/project',headers)
    assert code==200 and json.loads(project)['version']==2
    post={**headers,'Origin':base,'Content-Type':'application/json'}
    code,catalog=request('/api/platforms',headers)
    catalog=json.loads(catalog)
    assert code==200 and len(catalog)==14
    payload=json.dumps({'project':json.loads(project),'platforms':[x['id'] for x in catalog]}).encode()
    code,bundle=request('/api/platforms/export',post,payload)
    assert code==200, bundle[:300]
    with zipfile.ZipFile(io.BytesIO(bundle)) as archive:
        assert len(json.loads(archive.read('platform-plan.json')))==14
        assert all(x['state']=='prepared-not-published' for x in json.loads(archive.read('platform-plan.json')))
        assert 'images/cover.png' in archive.namelist()
        assert b'../images/' in archive.read('platforms/zhihu.md')
    assert request('/api/platforms/export',post,b'{"platforms":["unknown"]}')[0]==400
    bad={**headers,'Origin':'https://untrusted.example','Content-Type':'application/json'}
    assert request('/api/engagement',bad,b'{}')[0]==400
    assert request('/api/platforms/export',bad,b'{}')[0]==400
    assert request('/api/engagement',post,project)[0]==400
    assert request('/api/draft',bad,b'{}')[0]==400
    assert request('/api/draft',{**headers,'Content-Type':'application/json'},b'{}')[0]==400
    code,result=request('/api/draft',{**headers,'Origin':base,'Content-Type':'application/json'},b'{}')
    assert code==400 and json.loads(result)['code']=='PROJECT_INPUT'
    zip_headers={**headers,'Origin':base,'Content-Type':'application/zip'}
    assert request('/api/package',{**zip_headers,'Origin':'https://untrusted.example'},b'bad')[0]==400
    assert request('/api/package',zip_headers,b'bad')[0]==400
    assert json.loads(request('/api/project',headers)[1])==json.loads(project), 'failed upload changed selected project'
    archive=pathlib.Path(args.workspace)/'01_原包'/args.source/args.sha256/'archive.zip'
    code,selected=request('/api/package',zip_headers,archive.read_bytes())
    assert code==200 and json.loads(selected)==json.loads(project), selected[:300]
    assert json.loads(request('/api/project',headers)[1])==json.loads(selected)
    code,help_data=request('/api/send-help',headers)
    assert code==200
    help_items=json.loads(help_data)
    ip_help=next(item for item in help_items if item['code']=='40164')
    assert 'IP 白名单' in ip_help['action'] and ip_help['retryable'] is True
    assert all(item.get('reason') and item.get('action') and item.get('write_status') for item in help_items)
    code,capability=request('/api/images/capabilities',headers)
    assert code==200 and json.loads(capability)['watermark'] is False
    assert request('/api/images',bad,b'{}')[0]==400
    assert request('/api/images/jobs/missing',headers)[0]==400
    code,library=request('/api/library',headers)
    assert code==200
    items=json.loads(library)['items']
    assert len(items)==1 and items[0]['complete']
    choose={**headers,'Origin':base,'Content-Type':'application/json'}
    assert request('/api/library/select',choose,b'{"id":"../outside"}')[0]==400
    code,chosen=request('/api/library/select',choose,json.dumps({'id':items[0]['id']}).encode())
    assert code==200 and json.loads(chosen)['title']==json.loads(project)['title']
    assert request('/api/archive',bad,chosen)[0]==400
    code,archived=request('/api/archive',choose,chosen)
    assert code==200, archived[:300]
    record=json.loads(archived)
    assert record['state']=='edited-pending' and record['published'] is False
    saved=pathlib.Path(record['archive_directory'])
    assert (saved/'project.json').is_file() and (saved/'revision_FULL.zip').is_file()
    updated=json.loads(request('/api/library',headers)[1])['items'][0]
    assert updated['archive']['state']=='edited-pending'
    code,reopened=request('/api/library/select',choose,json.dumps({'id':items[0]['id']}).encode())
    assert code==200 and json.loads(reopened)['title']==json.loads(chosen)['title']
    assert request('/api/library/archive',bad,b'{}')[0]==400
    assert request('/api/library/archive',choose,json.dumps({'id':items[0]['id'],'published':False}).encode())[0]==400
    before=request('/api/project',headers)[1]
    code,result=request('/api/library/archive',choose,json.dumps({'id':items[0]['id'],'published':True}).encode())
    assert code==200, result.decode()
    record=json.loads(result)
    assert record['state']=='completed' and record['published'] is True and record['completion_basis']=='user-confirmed-published'
    assert request('/api/project',headers)[1]==before, 'list archive changed active editor selection'
    assert b'WECHAT_APP_SECRET' not in page and b'__BRIDGE_TOKEN__' not in page
    print('PASS: Java studio page/project/ZIP import/session/origin/invalid revision; no WeChat writes')
finally:
    proc.terminate();proc.wait(timeout=10)
