#!/usr/bin/env python3
"""Partial manuscript selection and completion without fabricated assets or WeChat writes."""
import argparse,hashlib,json,os,pathlib,re,socket,subprocess,tempfile,time,urllib.request,urllib.error
parser=argparse.ArgumentParser();parser.add_argument('archive',type=pathlib.Path);args=parser.parse_args();archive=args.archive.resolve();sha=hashlib.sha256(archive.read_bytes()).hexdigest()
with tempfile.TemporaryDirectory(prefix='airing-partial-') as temporary:
    root=pathlib.Path(temporary);workspace=root/'workspace';workspace.mkdir();library=root/'library';library.mkdir();partial=library/'partial';partial.mkdir();original='# Partial article\n\nReal text kept.\n\n![Missing diagram](missing.png)\n';(partial/'article.md').write_text(original)
    subprocess.run(['java','-jar','java/target/ai-ring-workflow-0.2.0.jar','ingest',str(workspace),'partial-test',str(archive),sha],check=True,capture_output=True)
    with socket.socket() as sock:sock.bind(('127.0.0.1',0));port=sock.getsockname()[1]
    env={k:v for k,v in os.environ.items() if k not in ('WECHAT_APP_ID','WECHAT_APP_SECRET','SENSENOVA_API_KEY')};env['AIRING_ARTICLE_DIR']=str(library)
    proc=subprocess.Popen(['java','-jar','java/target/ai-ring-workflow-0.2.0.jar','studio',str(workspace),'partial-test',sha,str(port)],env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
    base=f'http://127.0.0.1:{port}'
    try:
        for _ in range(600):
            try:page=urllib.request.urlopen(base,timeout=2).read().decode();break
            except OSError:
                if proc.poll() is not None:raise AssertionError(proc.stderr.read().decode())
                time.sleep(.05)
        else:raise AssertionError('server startup failed')
        token=re.search("const bridgeToken='([^']+)'",page)[1]
        def call(path,payload=None):
            req=urllib.request.Request(base+path,headers={'X-Studio-Token':token,'Origin':base,'Content-Type':'application/json'},data=json.dumps(payload).encode() if payload is not None else None)
            try:
                with urllib.request.urlopen(req,timeout=30) as response:return response.status,json.load(response)
            except urllib.error.HTTPError as error:return error.code,json.load(error)
        _,full=call('/api/project');_,listing=call('/api/library');item=listing['items'][0];assert item['complete'] is False
        status,selected=call('/api/library/select',{'id':item['id']});assert status==200 and selected['_partialSource']
        assert 'Real text kept.' in selected['_markdown'] and '【待补正文图 1】' in selected['_markdown'] and selected['cover']==''
        status,blocked=call('/api/draft',selected);assert status==400 and blocked['code']=='IMAGE_INPUT'
        # Complete with real fixture assets only, then save locally; no generation or WeChat endpoint is called.
        full['title']=selected['title'];full['_libraryId']=item['id'];status,record=call('/api/archive',full)
        assert status==200 and record['state']=='edited-pending' and record['parent_sha256']=='-'
        assert (pathlib.Path(record['archive_directory'])/'revision_FULL.zip').is_file()
        status,reopened=call('/api/library/select',{'id':item['id']});assert status==200 and reopened['cover']==full['cover']
        assert (partial/'article.md').read_text()==original and len(list(partial.iterdir()))==1
        print('PASS: partial selection, visible missing images, send blocking, completed local snapshot, original untouched; no WeChat writes')
    finally:proc.terminate();proc.wait(timeout=10)
