#!/usr/bin/env python3
"""Verify actionable error mapping and write-stage uncertainty without contacting WeChat."""
import json,pathlib,subprocess,tempfile
jar=pathlib.Path('java/target/ai-ring-workflow-0.2.0.jar').resolve()
with tempfile.TemporaryDirectory(prefix='airing-errors-') as directory:
    source=pathlib.Path(directory)/'SendErrorHarness.java'
    source.write_text('''public class SendErrorHarness {public static void main(String[] args){System.out.println(SendErrors.describe(args[0],Boolean.parseBoolean(args[1])));}}''')
    subprocess.run(['javac','-cp',str(jar),str(source)],check=True)
    def describe(message,writing=False):
        output=subprocess.check_output(['java','-cp',directory+':'+str(jar),'SendErrorHarness',message,str(writing).lower()],text=True)
        return json.loads(output)
    ip=describe('WECHAT_IP_NOT_WHITELISTED:203.0.113.8')
    assert ip['code']=='40164' and '203.0.113.8' in ip['action'] and ip['retryable']
    assert '尚未进入' in ip['write_status']
    uncertain=describe('WECHAT_SEND_NEEDS_REVIEW',True)
    assert uncertain['retryable'] is False and '核对' in uncertain['write_status']
    expired=describe('WECHAT_API_40001',True)
    assert expired['retryable'] is False and '可能已创建' in expired['write_status']
    for raw in ['WECHAT_API_48001','WECHAT_API_45009','WECHAT_ACCOUNT_NOT_CONFIGURED','expected four project images','parent conflict','DUPLICATE']:
        result=describe(raw)
        assert result['code']!='SEND_FAILED' and result['action'] and result['reason']
    secret=describe('unrecognized token=private secret=value')
    assert 'private' not in json.dumps(secret) and 'secret=value' not in json.dumps(secret)
print('PASS: actionable send errors, dynamic whitelist IP, uncertainty handling and safe fallback')
