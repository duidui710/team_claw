"""Loopback-only WebSocket/SSE acceptance probes, using Python's standard library.

No media, model calls, desktop tools or remote connections are initiated.
"""
import base64
import hashlib
import http.client
import json
import secrets
import socket
import struct
import threading
import time
import urllib.parse
import urllib.request
from http.cookiejar import CookieJar
from types import SimpleNamespace
from local_control import LocalFailure

BASE='http://localhost:19100'


def cookie_header(browser,path):
    request=urllib.request.Request(BASE+path);browser.cookies.add_cookie_header(request)
    return request.get_header('Cookie','')


class WebSocket:
    def __init__(self,browser,purpose,ticket,origin=BASE,port=19100):
        if purpose not in ('talk','desktop'):raise LocalFailure('Unknown loopback WebSocket probe')
        if port not in (19100,19102):raise LocalFailure('Unknown isolated portal node')
        self.sock=socket.create_connection(('localhost',port),timeout=8);self.buffer=bytearray();self.closed_at=None;self.close_code=None;self.failure=None
        path='/api/v1/'+purpose+'/ws?ticket='+urllib.parse.quote(ticket,safe='')
        key=base64.b64encode(secrets.token_bytes(16)).decode()
        headers=[f'GET {path} HTTP/1.1','Host: localhost:19100','Upgrade: websocket','Connection: Upgrade','Sec-WebSocket-Version: 13','Sec-WebSocket-Key: '+key,'Origin: '+origin]
        cookies=cookie_header(browser,path)
        if cookies:headers.append('Cookie: '+cookies)
        headers.extend(['',''])
        self.sock.sendall('\r\n'.join(headers).encode())
        raw=bytearray()
        while b'\r\n\r\n' not in raw:
            chunk=self.sock.recv(4096)
            if not chunk or len(raw)>65536:self.close();raise LocalFailure('WebSocket handshake did not return bounded headers')
            raw.extend(chunk)
        header,extra=bytes(raw).split(b'\r\n\r\n',1);self.buffer.extend(extra)
        lines=header.decode('iso-8859-1').split('\r\n');self.status=int(lines[0].split()[1])
        if self.status!=101:self.close();return
        fields={line.split(':',1)[0].lower():line.split(':',1)[1].strip() for line in lines[1:] if ':' in line}
        expected=base64.b64encode(hashlib.sha1((key+'258EAFA5-E914-47DA-95CA-C5AB0DC85B11').encode()).digest()).decode()
        if fields.get('sec-websocket-accept')!=expected:self.close();raise LocalFailure('WebSocket accept proof did not match')

    def send(self,opcode,payload):
        mask=secrets.token_bytes(4);size=len(payload)
        if size>65535:raise LocalFailure('Probe frame exceeds bounded size')
        header=bytes([0x80|opcode,0x80|size]) if size<126 else bytes([0x80|opcode,0x80|126])+struct.pack('!H',size)
        self.sock.sendall(header+mask+bytes(value^mask[index%4] for index,value in enumerate(payload)))

    def send_json(self,value):self.send(1,json.dumps(value).encode())

    def receive(self,timeout=8):
        deadline=time.monotonic()+timeout
        while True:
            if len(self.buffer)>=2:
                first,second=self.buffer[:2];length=second&127;offset=2
                if second&128:raise LocalFailure('Server sent an invalid masked frame')
                if length==126:
                    if len(self.buffer)>=4:length=struct.unpack('!H',self.buffer[2:4])[0];offset=4
                    else:length=None
                elif length==127:
                    if len(self.buffer)>=10:length=struct.unpack('!Q',self.buffer[2:10])[0];offset=10
                    else:length=None
                if length is not None:
                    if length>1024*1024:raise LocalFailure('Server frame exceeds probe bound')
                    if len(self.buffer)>=offset+length:
                        payload=bytes(self.buffer[offset:offset+length]);del self.buffer[:offset+length]
                        return first&15,payload
            remaining=deadline-time.monotonic()
            if remaining<=0:raise TimeoutError()
            self.sock.settimeout(remaining);chunk=self.sock.recv(4096)
            if not chunk:return 8,b''
            self.buffer.extend(chunk)

    def expect(self,kind):
        opcode,payload=self.receive()
        if opcode!=1 or json.loads(payload).get('type')!=kind:raise LocalFailure('WebSocket did not reach its expected application state')

    def watch(self):
        def run():
            try:
                while self.closed_at is None:
                    try:opcode,payload=self.receive(timeout=1)
                    except (TimeoutError,socket.timeout):continue
                    if opcode==8:
                        self.close_code=struct.unpack('!H',payload[:2])[0] if len(payload)>=2 else None
                        try:self.send(8,payload)
                        except OSError:pass
                        self.closed_at=time.monotonic();return
                    if opcode==9:self.send(10,payload)
            except Exception:
                self.failure='websocket_transport_failure';self.closed_at=time.monotonic()
        self.thread=threading.Thread(target=run,daemon=True);self.thread.start()

    def close(self):
        try:self.sock.shutdown(socket.SHUT_RDWR)
        except OSError:pass
        self.sock.close()


class Sse:
    def __init__(self,browser,path,pat=None,port=19100):
        if not path.startswith('/api/v1/wiki/knowledge-bases/') or not path.endswith('/progress'):
            raise LocalFailure('SSE probe is restricted to real Wiki progress subscriptions')
        if port not in (19100,19102):raise LocalFailure('Unknown isolated portal node')
        self.connection=http.client.HTTPConnection('localhost',port,timeout=8)
        headers={'Host':'localhost:19100','Accept':'text/event-stream','Cookie':cookie_header(browser,path)}
        if pat is not None:headers={'Host':'localhost:19100','Accept':'text/event-stream','Authorization':'Bearer '+pat}
        self.connection.request('GET',path,headers=headers);self.response=self.connection.getresponse()
        self.socket=self.connection.sock
        self.closed_at=None;self.close_code=None;self.failure=None
        if self.response.status!=200 or 'text/event-stream' not in self.response.getheader('Content-Type',''):
            self.close();raise LocalFailure('Real SSE subscription did not return an event stream')
        greeting=bytearray()
        while len(greeting)<65536:
            line=self.response.readline();greeting.extend(line)
            if line in (b'\n',b'\r\n',b''):break
        if b'hello' not in greeting:self.close();raise LocalFailure('Real SSE subscription did not deliver its initial heartbeat')
        if self.connection.sock:self.connection.sock.settimeout(75)

    def watch(self):
        def run():
            try:
                while self.response.readline():pass
                self.close_code='eof'
            except (http.client.IncompleteRead,ConnectionResetError):self.close_code='transport_closed'
            except Exception:self.failure='sse_transport_failure'
            finally:self.closed_at=time.monotonic()
        self.thread=threading.Thread(target=run,daemon=True);self.thread.start()

    def close(self):
        if self.socket is not None:
            try:self.socket.shutdown(socket.SHUT_RDWR)
            except OSError:pass
        self.response.close();self.connection.close()


class Streams:
    def __init__(self,browser,pat,run_tag,port=19100):
        self.items={};self.tickets={};self.browser=browser
        try:
            csrf=browser.json(BASE+'/api/v1/auth/csrf')['data']
            def ticket(purpose):return browser.json(BASE+'/api/v1/identity/connection-tickets',method='POST',data={'purpose':purpose},headers={csrf['headerName']:csrf['token'],'Origin':BASE})['data']['ticket']
            agents=browser.json(BASE+'/api/v1/agents?enabled=true')['data']
            if not agents:raise LocalFailure('The private portal copy needs an enabled agent for Talk readiness')
            agent=agents[0]
            for purpose in ('talk','desktop'):
                value=ticket(purpose);self.tickets[purpose]=value
                for requester,target,origin,expected in (
                        (browser,'desktop' if purpose=='talk' else 'talk',BASE,401),
                        (browser,purpose,'http://localhost:19101',403),
                        (SimpleNamespace(cookies=CookieJar()),purpose,BASE,401)):
                    rejected=WebSocket(requester,target,value,origin,port=port)
                    if rejected.status!=expected:rejected.close();raise LocalFailure('WebSocket ticket crossed its purpose, origin or session boundary')
                ws=WebSocket(browser,purpose,value,port=port)
                if ws.status!=101:raise LocalFailure('Authenticated WebSocket upgrade failed')
                self.items[purpose]=ws
                if purpose=='talk':ws.send_json({'type':'init','agentId':str(agent['id']),'conversationId':'protocol-stream-'+run_tag});ws.expect('ready')
                else:ws.send_json({'type':'hello','protocolVersion':1,'platform':'protocol-fixture','capabilities':[]});ws.expect('hello-ack')
                replay=WebSocket(browser,purpose,value,port=19102 if port==19100 else 19100)
                if replay.status!=401:replay.close();raise LocalFailure('Consumed WebSocket ticket was accepted again')
                ws.watch()
            kbs=browser.json(BASE+'/api/v1/wiki/knowledge-bases')['data']
            if not kbs:raise LocalFailure('The private portal copy needs a knowledge base for real progress SSE')
            path='/api/v1/wiki/knowledge-bases/'+str(kbs[0]['id'])+'/progress'
            for name,credential in (('sse-cookie',None),('sse-pat',pat)):
                stream=Sse(browser,path,credential,port=port);self.items[name]=stream;stream.watch()
            # Require a short positive observation before revocation; an
            # immediate application error must not count as security closure.
            deadline=time.monotonic()+2
            while time.monotonic()<deadline:
                if any(item.closed_at is not None for item in self.items.values()):raise LocalFailure('A positive stream closed before revocation')
                time.sleep(.1)
        except Exception:self.close();raise

    def revoked(self,started):
        deadline=started+60
        while time.monotonic()<deadline and any(item.closed_at is None for item in self.items.values()):time.sleep(.1)
        result={}
        for name,item in self.items.items():
            if item.closed_at is None or item.closed_at<started or item.failure:raise LocalFailure('Authenticated stream did not close within 60 seconds after revocation')
            if name in ('talk','desktop') and item.close_code!=1008:raise LocalFailure('WebSocket closure did not carry policy-violation status')
            result[name]={'seconds':round(item.closed_at-started,3),'closeCode':item.close_code}
        return result

    def close(self):
        for item in self.items.values():item.close()
