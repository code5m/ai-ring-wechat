#!/usr/bin/env python3
"""Launch the Java studio with the existing unlocked local account; no draft is sent at startup."""
import json
import os
import subprocess
import sys
import dbus
bus = dbus.SessionBus()
service = dbus.Interface(bus.get_object('org.freedesktop.secrets', '/org/freedesktop/secrets'), 'org.freedesktop.Secret.Service')
unlocked, _ = service.SearchItems(dbus.Dictionary({'service': 'com.jizhijiandan.mvp', 'username': 'wechat:official:account-v1'}, signature='ss'))
if len(unlocked) != 1:
    raise SystemExit('Exactly one unlocked WeChat account is required')
_, session = service.OpenSession('plain', dbus.String('', variant_level=1))
try:
    item = dbus.Interface(bus.get_object('org.freedesktop.secrets', unlocked[0]), 'org.freedesktop.Secret.Item')
    account = json.loads(bytes(item.GetSecret(session)[2]).decode())
finally:
    dbus.Interface(bus.get_object('org.freedesktop.secrets', session), 'org.freedesktop.Secret.Session').Close()
environment = os.environ.copy()
environment.update(WECHAT_APP_ID=account['app_id'], WECHAT_APP_SECRET=account['secret'])
# Reuse the existing local SenseNova image configuration without printing or persisting its key.
if not environment.get('SENSENOVA_API_KEY'):
    import pathlib
    config = pathlib.Path.home()/'.codebuddy/models.json'
    def image_config(value):
        if isinstance(value,dict):
            if value.get('id')=='sensenova-u1.5-lite' and value.get('apiKey'):
                return value
            for child in value.values():
                found=image_config(child)
                if found:return found
        elif isinstance(value,list):
            for child in value:
                found=image_config(child)
                if found:return found
    if config.is_file():
        found=image_config(json.loads(config.read_text()))
        if found:
            environment.update(SENSENOVA_API_KEY=found['apiKey'],SENSENOVA_BASE_URL=found['url'].rstrip('/'),SENSENOVA_IMAGE_MODEL=found['id'])
raise SystemExit(subprocess.call(['java', '-jar', 'java/target/ai-ring-workflow-0.2.0.jar', 'studio', *sys.argv[1:]], env=environment))
