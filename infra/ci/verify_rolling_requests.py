"""Only synthetic users in the internal integration fixture; never production."""
import json
from pathlib import Path
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid

BASE='http://127.0.0.1:28188/api'
LOGIN={'email':'rollcheck@example.invalid','password':'IsolatedOnly1234!'}


def request(path, body=None, token=None, content_type='application/json'):
    headers={'Content-Type':content_type}
    if token: headers['Authorization']='Bearer '+token
    data=body if isinstance(body,bytes) else json.dumps(body).encode() if body is not None else None
    try:
        with urllib.request.urlopen(urllib.request.Request(BASE+path,data=data,headers=headers),timeout=40) as r:
            data=r.read();return r.status,json.loads(data) if data else {}
    except urllib.error.HTTPError as e:
        return e.code,json.loads(e.read())
    except (OSError,ValueError):
        return 0,{}


def setup():
    body=dict(LOGIN,nickname='rollcheck',birthday='2000-01-01',agreements=[dict(termsType=t,version='isolated-only',agreed=True) for t in ('TERMS_OF_SERVICE','PRIVACY_POLICY')])
    boundary='verificationboundary'
    data=('--'+boundary+'\r\nContent-Disposition: form-data; name="request"\r\nContent-Type: application/json\r\n\r\n'+json.dumps(body)+'\r\n--'+boundary+'--\r\n').encode()
    status,_=request('/auth/signup',data,content_type='multipart/form-data; boundary='+boundary)
    if status not in (200,201,409): raise RuntimeError('Fixture signup failed: '+str(status))
    status,result=request('/auth/login',LOGIN)
    if status!=200: raise RuntimeError('Fixture login failed: '+str(status))
    return result['tokens']['accessToken']


def probe():
    status,result=request('/auth/login',LOGIN)
    if status!=200: raise RuntimeError('Login probe failed: '+str(status))
    token=result['tokens']['accessToken']
    status,_=request('/chats/1',{},token)
    if status not in (200,201): raise RuntimeError('Chat session failed: '+str(status))
    status,result=request('/chats/1/messages',{'text':'Isolated deployment verification','clientMessageId':str(uuid.uuid4())},token)
    if status not in (200,201):
        raise RuntimeError('Chat request failed: '+str(status)+' '+str(result.get('code','')))
    return {'login':200,'chat':status}


def monitor(root):
    root=Path(root)
    rows=[]
    while not (root/'stop-monitor').exists():
        start=time.monotonic();status,_=request('/auth/login',LOGIN)
        rows.append({'status':status,'seconds':round(time.monotonic()-start,4)})
        (root/'login-traffic.json').write_text(json.dumps(rows))
        time.sleep(1)


if __name__=='__main__':
    if sys.argv[1]=='setup':
        setup();print('ISOLATED_SIGNUP_LOGIN_PASSED')
    elif sys.argv[1]=='probe': print(json.dumps(probe()))
    elif sys.argv[1]=='monitor': monitor(sys.argv[2])
