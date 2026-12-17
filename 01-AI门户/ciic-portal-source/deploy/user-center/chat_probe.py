"""Real chat SSE + read-only tool acceptance against a loopback OpenAI stream fixture."""
import http.client
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
import json
import re
from pathlib import Path
import secrets
import threading
import time
import urllib.parse
from local_control import LocalFailure,private_write
from stream_probe import BASE,cookie_header


class ModelFixture:
    def __init__(self,marker,proof):
        self.marker=marker;self.proof=proof;self.release=threading.Event()
        self.read_controls=('protocol-control','protocol-control-get',*(f'protocol-control-pat-{method}-{port}' for method in ('post','get') for port in (19100,19102)))
        self.screen_paths={'protocol-screenshot-ui':'/chat','protocol-screenshot-identity':'/api/v1/auth/me',
                           'protocol-screenshot-readonly':'/api/v1/agents/0/chat/stream?message=render-read-only-probe',
                           'protocol-screenshot-admin-denied':'/api/v1/models/catalog'}
        self.desktop_models=('protocol-electron-read','protocol-electron-old')
        self.desktop_marker=None;self.desktop_proof=None;self.desktop_release=threading.Event()
        self.controls=(*self.read_controls,*self.screen_paths,*self.desktop_models)
        self.models=(*self.controls,*(f'protocol-{kind}hold-{port}' for kind in ('','get-','pat-','pat-get-') for port in (19100,19102)))
        self.calls={name:set() for name in self.models}
        self.lock=threading.Lock();self.stats={'controlToolVerified':False,'controlTools':{name:False for name in self.read_controls},'holdRequests':0,'holdDisconnected':0,'lateToolDenied':0,'lateToolReadProof':False,'readFileAdvertised':False,'unexpectedRequests':0,
                'screenshots':{name:{'toolAdvertised':False,'filePath':None,'failed':False} for name in self.screen_paths},
                'desktop':{name:{'toolAdvertised':False,'started':False,'proofSeen':False,'denied':False,'replies':0,'finalized':False,'disconnected':False,'timedOut':False} for name in self.desktop_models},
                'holdOutcomes':{name:{'started':False,'disconnected':False,'timedOut':False,'denied':False,'proofSeen':False,'finalized':False} for name in self.models if name not in self.controls}}
        fixture=self
        class Handler(BaseHTTPRequestHandler):
            protocol_version='HTTP/1.1'
            def log_message(self,*args):pass
            def json_reply(self,value):
                raw=json.dumps(value).encode();self.send_response(200);self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(raw)));self.send_header('Connection','close');self.end_headers();self.wfile.write(raw);self.close_connection=True
            def do_GET(self):
                if self.path!='/v1/models':self.send_error(404);return
                self.json_reply({'object':'list','data':[{'id':name,'object':'model','created':0,'owned_by':'protocol-fixture'} for name in fixture.models]})
            def do_POST(self):
                length=int(self.headers.get('Content-Length','0'))
                if self.path!='/v1/chat/completions' or length>1048576:self.send_error(400);return
                self.connection.settimeout(10)
                if self.headers.get('Transfer-Encoding','').lower()=='chunked':
                    raw=bytearray()
                    while True:
                        size=int(self.rfile.readline(128).split(b';',1)[0].strip(),16)
                        if size==0:
                            for unused in range(16):
                                if self.rfile.readline(4096) in (b'\r\n',b'\n',b''):break
                            break
                        if size<0 or len(raw)+size>1048576:self.send_error(413);return
                        raw.extend(self.rfile.read(size))
                        if self.rfile.read(2)!=b'\r\n':self.send_error(400);return
                else:
                    if length<1:self.send_error(400);return
                    raw=self.rfile.read(length)
                body=json.loads(raw);model=body.get('model');messages=body.get('messages',[])
                if model not in fixture.models:
                    with fixture.lock:fixture.stats['unexpectedRequests']+=1
                    self.send_error(400);return
                if not body.get('stream'):
                    self.json_reply({'id':'protocol-probe','object':'chat.completion','created':int(time.time()),'model':model,'choices':[{'index':0,'message':{'role':'assistant','content':'PROTOCOL_PROBE_OK'},'finish_reason':'stop'}],
                            'usage':{'prompt_tokens':1,'completion_tokens':1,'total_tokens':2}});return
                tools=[tool.get('function',{}).get('name') for tool in body.get('tools',[])]
                if 'read_file' in tools:
                    with fixture.lock:fixture.stats['readFileAdvertised']=True
                if model in fixture.screen_paths:
                    with fixture.lock:fixture.stats['screenshots'][model]['toolAdvertised']='capture_screenshot' in tools
                if model in fixture.desktop_models:
                    with fixture.lock:fixture.stats['desktop'][model]['toolAdvertised']='local_read_file' in tools
                replies=[str(message.get('content','')) for message in messages if message.get('role')=='tool' and message.get('tool_call_id') in fixture.calls[model]]
                self.send_response(200);self.send_header('Content-Type','text/event-stream');self.send_header('Transfer-Encoding','chunked');self.send_header('Connection','close');self.end_headers();self.close_connection=True
                def wire(raw):self.wfile.write(format(len(raw),'x').encode()+b'\r\n'+raw+b'\r\n');self.wfile.flush()
                def delta(value,finish=None):
                    chunk={'id':'protocol-fixture','object':'chat.completion.chunk','created':int(time.time()),'model':model,'choices':[{'index':0,'delta':value,'finish_reason':finish}]}
                    wire(('data: '+json.dumps(chunk)+'\n\n').encode())
                def end():wire(b'data: [DONE]\n\n');self.wfile.write(b'0\r\n\r\n');self.wfile.flush()
                try:
                    if replies:
                        with fixture.lock:
                            if model in fixture.desktop_models:
                                outcome=fixture.stats['desktop'][model];outcome['replies']+=1
                                outcome['proofSeen']|=bool(fixture.desktop_proof) and any(fixture.desktop_proof in item for item in replies)
                                outcome['denied']|=any('用户身份已失效' in item or '委托工具执行已停止' in item for item in replies)
                            elif model in fixture.screen_paths:
                                paths=list(dict.fromkeys(match.group(0) for reply in replies for match in re.finditer(r'/api/v1/files/generated/[a-f0-9-]{36}',reply)))
                                fixture.stats['screenshots'][model].update(filePath=paths[0] if len(paths)==1 else None,failed=not paths)
                            elif model in fixture.read_controls:
                                verified=any(fixture.proof in item for item in replies);fixture.stats['controlTools'][model]=verified
                                if model=='protocol-control':fixture.stats['controlToolVerified']=verified
                            else:
                                leaked=any(fixture.proof in item for item in replies);fixture.stats['lateToolReadProof']|=leaked;fixture.stats['holdOutcomes'][model]['proofSeen']|=leaked
                                if any('用户身份已失效' in item or '委托工具执行已停止' in item for item in replies):fixture.stats['lateToolDenied']+=1;fixture.stats['holdOutcomes'][model]['denied']=True
                        delta({'role':'assistant','content':'PROTOCOL_CONTROL_COMPLETE' if model in fixture.controls else 'PROTOCOL_REVOKED_FLOW_FINISHED'});delta({},'stop');end()
                        if model in fixture.desktop_models:
                            with fixture.lock:fixture.stats['desktop'][model]['finalized']=True
                        if model not in fixture.controls:
                            with fixture.lock:fixture.stats['holdOutcomes'][model]['finalized']=True
                        return
                    if model not in fixture.controls or model=='protocol-electron-old':
                        if model=='protocol-electron-old':
                            with fixture.lock:fixture.stats['desktop'][model]['started']=True
                        else:
                            with fixture.lock:fixture.stats['holdRequests']+=1;fixture.stats['holdOutcomes'][model]['started']=True
                        delta({'role':'assistant','content':'PROTOCOL_HOLD_STARTED'})
                        # Spring AI keeps one chunk of look-ahead for usage /
                        # finish metadata. A second real chunk releases the
                        # first to the actual chat SSE; comment heartbeats do
                        # not advance that buffer.
                        delta({'content':' PROTOCOL_HOLD_CONTINUING'})
                        deadline=time.monotonic()+120
                        release=fixture.desktop_release if model=='protocol-electron-old' else fixture.release
                        while not release.wait(.2):
                            if time.monotonic()>deadline:raise TimeoutError('Bounded model fixture wait expired')
                            wire(b': protocol-heartbeat\n\n')
                    if model in fixture.desktop_models:
                        if fixture.desktop_marker is None:raise RuntimeError('Desktop fixture not configured')
                        tool='local_read_file';arguments={'filePath':str(fixture.desktop_marker)}
                    elif model in fixture.screen_paths:
                        tool='capture_screenshot';arguments={'path':fixture.screen_paths[model],'fullPage':False,'filename':model,'waitMs':2500}
                    else:tool='read_file';arguments={'filePath':str(fixture.marker)}
                    call={'index':0,'id':'protocol-tool-'+secrets.token_hex(6),'type':'function','function':{'name':tool,'arguments':json.dumps(arguments)}}
                    with fixture.lock:fixture.calls[model].add(call['id'])
                    delta({'role':'assistant','tool_calls':[call]});delta({},'tool_calls');end()
                except TimeoutError:
                    if model in fixture.desktop_models:
                        with fixture.lock:fixture.stats['desktop'][model]['timedOut']=True
                    elif model not in fixture.controls:
                        with fixture.lock:fixture.stats['holdOutcomes'][model]['timedOut']=True
                except (BrokenPipeError,ConnectionResetError,OSError):
                    if model in fixture.desktop_models:
                        with fixture.lock:fixture.stats['desktop'][model]['disconnected']=True
                    elif model not in fixture.controls:
                        with fixture.lock:fixture.stats['holdDisconnected']+=1;fixture.stats['holdOutcomes'][model]['disconnected']=True
        self.server=ThreadingHTTPServer(('127.0.0.1',19103),Handler);self.server.daemon_threads=True
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()

    def snapshot(self):
        with self.lock:return json.loads(json.dumps(self.stats))

    def close(self):self.release.set();self.desktop_release.set();self.server.shutdown();self.server.server_close();self.thread.join(timeout=3)

    def reset_completed_holds(self):
        with self.lock:
            if not self.release.is_set() or not all(x['finalized'] or x['disconnected'] for x in self.stats['holdOutcomes'].values()):
                raise LocalFailure('Previous model requests must finish before reusing the fixture')
            for value in self.stats['holdOutcomes'].values():
                for key in value:value[key]=False
            self.stats.update(holdRequests=0,holdDisconnected=0,lateToolDenied=0,lateToolReadProof=False)
            for key in self.stats['controlTools']:self.stats['controlTools'][key]=False
            self.stats['controlToolVerified']=False;self.release.clear()


class ChatSse:
    def __init__(self,browser,agent,provider,model,conversation,port=19100,pat=None):
        if port not in (19100,19102):raise LocalFailure('Unknown chat SSE node')
        headers={'Host':'localhost:19100','Origin':BASE,'Content-Type':'application/json','Accept':'text/event-stream'}
        if pat is not None:headers['Authorization']='Bearer '+pat
        else:
            csrf=browser.json(BASE+'/api/v1/auth/csrf')['data'];headers.update({'Cookie':cookie_header(browser,'/api/v1/chat/stream'),csrf['headerName']:csrf['token']})
        self.auth_transport={'bearerSupplied':'Authorization' in headers,'cookieSupplied':'Cookie' in headers,'csrfSupplied':pat is None}
        self.connection=http.client.HTTPConnection('localhost',port,timeout=10)
        self.connection.request('POST','/api/v1/chat/stream',json.dumps({'agentId':str(agent['id']),'message':'Run the isolated protocol acceptance operation.','conversationId':conversation,
                'modelProvider':provider,'modelName':model,'thinkingLevel':'off','forceWebSearch':False,'knowledgeBaseIds':[]}),headers)
        self.response=self.connection.getresponse();self.socket=self.connection.sock
        self.closed_at=None;self.saw_hold=False;self.saw_control=False;self.failure=None
        if self.response.status!=200 or 'text/event-stream' not in self.response.getheader('Content-Type',''):
            self.close();raise LocalFailure('Actual chat controller did not return an SSE stream')
        if self.socket:self.socket.settimeout(90)
        def read():
            try:
                while True:
                    line=self.response.readline()
                    if not line:break
                    if b'PROTOCOL_HOLD_STARTED' in line:self.saw_hold=True
                    if b'PROTOCOL_CONTROL_COMPLETE' in line:self.saw_control=True
            except (http.client.IncompleteRead,ConnectionResetError):pass
            except Exception:self.failure='chat_sse_transport_failure'
            finally:self.closed_at=time.monotonic()
        self.thread=threading.Thread(target=read,daemon=True);self.thread.start()

    def started(self,control=False):
        deadline=time.monotonic()+30
        while time.monotonic()<deadline:
            if (self.saw_control if control else self.saw_hold):return
            if self.closed_at is not None:break
            time.sleep(.1)
        raise LocalFailure('Chat pipeline did not deliver the expected model-generated marker')

    def closed(self,started):
        while self.closed_at is None and time.monotonic()-started<60:time.sleep(.1)
        if self.closed_at is None or self.closed_at<started or self.failure:raise LocalFailure('Model-generating chat SSE did not close within 60 seconds of revocation')
        return {'seconds':round(self.closed_at-started,3),'modelChunkObserved':self.saw_hold,'credentialTransport':self.auth_transport}

    def close(self):
        if self.socket:
            try:self.socket.shutdown(2)
            except OSError:pass
        self.response.close();self.connection.close()


class AgentGetSse:
    """The legacy GET controller emits a final answer, not per-token deltas."""
    def __init__(self,browser,agent,conversation,port=19100,pat=None):
        if port not in (19100,19102):raise LocalFailure('Unknown GET chat node')
        path=f'/api/v1/agents/{agent["id"]}/chat/stream'
        headers={'Host':'localhost:19100','Origin':BASE,'Accept':'text/event-stream'}
        if pat is not None:headers['Authorization']='Bearer '+pat
        else:
            csrf=browser.json(BASE+'/api/v1/auth/csrf')['data'];headers.update({'Cookie':cookie_header(browser,path),csrf['headerName']:csrf['token']})
        self.auth_transport={'bearerSupplied':'Authorization' in headers,'cookieSupplied':'Cookie' in headers,'csrfSupplied':pat is None}
        self.connection=http.client.HTTPConnection('localhost',port,timeout=90)
        self.connection.request('GET',path+'?'+urllib.parse.urlencode({'message':'Run the isolated protocol acceptance operation.','conversationId':conversation}),headers=headers)
        self.socket=self.connection.sock;self.response=None;self.status=None;self.closed_at=None;self.failure=None;self.saw_control=False
        def read():
            try:
                self.response=self.connection.getresponse();self.status=self.response.status
                if self.status==401:return
                if self.status!=200 or 'text/event-stream' not in self.response.getheader('Content-Type',''):
                    self.failure='get_chat_unexpected_response';return
                while True:
                    line=self.response.readline()
                    if not line:break
                    if b'PROTOCOL_CONTROL_COMPLETE' in line:self.saw_control=True
            except (http.client.IncompleteRead,ConnectionResetError):pass
            except Exception:self.failure='get_chat_transport_failure'
            finally:self.closed_at=time.monotonic()
        self.thread=threading.Thread(target=read,daemon=True);self.thread.start()

    def control_complete(self):
        deadline=time.monotonic()+30
        while time.monotonic()<deadline:
            if self.status==200 and self.saw_control and not self.failure:return
            if self.closed_at is not None:break
            time.sleep(.1)
        raise LocalFailure('Positive GET chat did not return its actual model answer')

    def closed(self,started):
        while self.closed_at is None and time.monotonic()-started<60:time.sleep(.1)
        if self.closed_at is None:raise LocalFailure('Pending GET chat did not close within 60 seconds of revocation')
        if self.closed_at<started:raise LocalFailure('GET chat ended before the revocation experiment')
        if self.failure or self.status not in (200,401):
            raise LocalFailure(f'GET chat ended with an invalid response: HTTP {self.status}, {self.failure or "unexpected_status"}')
        return {'seconds':round(self.closed_at-started,3),'responseStatus':self.status,'intermediateModelChunksExpected':False,'credentialTransport':self.auth_transport}

    def diagnostics(self):return {'responseStatus':self.status,'ended':self.closed_at is not None,'failure':self.failure,'controlAnswerObserved':self.saw_control}

    def close(self):
        if self.socket:
            try:self.socket.shutdown(2)
            except OSError:pass
        if self.response is not None:self.response.close()
        self.connection.close()


class Chats:
    def __init__(self,browser,portalroot,tag,pat):
        self.scenario='central-disable'
        self.streams={};self.get_streams={};self.pat_streams={};self.pat_get_streams={};self.pat_controls=[];self.fixture=None;self.control=None;self.get_control=None
        try:
            workspace=browser.json(BASE+'/api/v1/workspaces/1')['data'];base=Path(workspace['basePath']).resolve()
            if base!=(portalroot/'workspaces/1').resolve():raise LocalFailure('Chat proof file must stay in the private default workspace')
            proof='PROTOCOL_READ_PROOF_'+secrets.token_hex(16);marker=base/('protocol-read-'+tag+'.txt');private_write(marker,(proof+'\n').encode())
            self.fixture=ModelFixture(marker,proof);self.provider='protocol-chat-'+tag
            csrf=browser.json(BASE+'/api/v1/auth/csrf')['data'];headers={csrf['headerName']:csrf['token'],'Origin':BASE}
            browser.json(BASE+'/api/v1/models/custom-providers',method='POST',data={'id':self.provider,'name':'Isolated protocol model fixture','defaultBaseUrl':'http://127.0.0.1:19103/v1','protocol':'openai-compatible','requireApiKey':False,
                    'models':[{'id':name,'name':name} for name in self.fixture.models]},headers=headers)
            browser.json(BASE+f'/api/v1/models/{self.provider}/config',method='PUT',data={'apiKey':'protocol-fixture-only','baseUrl':'http://127.0.0.1:19103/v1','protocol':'openai-compatible','requireApiKey':True},headers=headers)
            probe=browser.json(BASE+f'/api/v1/llm/provider-pool/{self.provider}/reprobe',method='POST',data={},headers=headers)['data']
            if not probe['inPool'] or not probe['success']:raise LocalFailure('The loopback model did not pass the actual provider probe')
            agent=browser.json(BASE+'/api/v1/agents?enabled=true')['data'][0];chat_agent=agent;self.chat_agent=agent;self.base=base
            self.fixture.screen_paths['protocol-screenshot-readonly']=f'/api/v1/agents/{agent["id"]}/chat/stream?message=render-read-only-probe'
            self.control=ChatSse(browser,agent,self.provider,'protocol-control','protocol-control-'+tag);self.control.started(control=True)
            if not self.fixture.snapshot()['controlToolVerified']:raise LocalFailure('Positive chat control did not execute read_file and return the private proof')
            for port in (19100,19102):
                # Publish the same provider config through both nodes so their
                # process-local model caches see the newly registered fixture.
                browser.json(f'http://localhost:{port}/api/v1/models/{self.provider}/config',method='PUT',data={'apiKey':'protocol-fixture-only','baseUrl':'http://127.0.0.1:19103/v1','protocol':'openai-compatible','requireApiKey':True},headers=headers)
                probe=browser.json(f'http://localhost:{port}/api/v1/llm/provider-pool/{self.provider}/reprobe',method='POST',data={},headers=headers)['data']
                if not probe['inPool'] or not probe['success']:raise LocalFailure('The loopback model did not enter both nodes provider pools')
                stream=ChatSse(browser,agent,self.provider,'protocol-hold-'+str(port),'protocol-hold-'+tag+'-'+str(port),port=port);self.streams[str(port)]=stream;stream.started()
            def get_agent(model,port):
                return browser.json(f'http://localhost:{port}/api/v1/agents',method='POST',data={
                    'name':'Isolated GET chat '+model,'agentType':'react','modelName':model,'systemPrompt':'Run only the isolated protocol acceptance operation.',
                    'maxIterations':4,'enabled':True,'skillsDisabled':True,'workspaceBasePath':str(base),'defaultThinkingLevel':'off'},headers=headers)['data']
            agent=get_agent('protocol-control-get',19100)
            self.get_control=AgentGetSse(browser,agent,'protocol-get-control-'+tag)
            self.get_control.control_complete()
            if not self.fixture.snapshot()['controlTools']['protocol-control-get']:raise LocalFailure('Positive GET chat control did not read and return the private proof')
            for port in (19100,19102):
                model='protocol-get-hold-'+str(port);agent=get_agent(model,port)
                stream=AgentGetSse(browser,agent,'protocol-get-'+tag+'-'+str(port),port=port);self.get_streams[str(port)]=stream
                # This legacy endpoint intentionally emits only the final
                # answer. Prove the real model request is active, rather than
                # claiming that it streams intermediate model chunks.
                deadline=time.monotonic()+30
                while not self.fixture.snapshot()['holdOutcomes'][model]['started'] and time.monotonic()<deadline:
                    if stream.closed_at is not None:break
                    time.sleep(.1)
                if not self.fixture.snapshot()['holdOutcomes'][model]['started']:raise LocalFailure('GET chat did not start its actual model request')
            for port in (19100,19102):
                model='protocol-control-pat-post-'+str(port)
                control=ChatSse(browser,chat_agent,self.provider,model,'protocol-pat-control-'+tag+'-'+str(port),port=port,pat=pat);self.pat_controls.append(control);control.started(control=True)
                if not self.fixture.snapshot()['controlTools'][model]:raise LocalFailure('Positive PAT POST chat did not execute read_file')
                model='protocol-control-pat-get-'+str(port);agent=get_agent(model,port)
                control=AgentGetSse(browser,agent,'protocol-pat-get-control-'+tag+'-'+str(port),port=port,pat=pat);self.pat_controls.append(control);control.control_complete()
                if not self.fixture.snapshot()['controlTools'][model]:raise LocalFailure('Positive PAT GET chat did not execute read_file')
                model='protocol-pat-hold-'+str(port)
                stream=ChatSse(browser,chat_agent,self.provider,model,'protocol-pat-hold-'+tag+'-'+str(port),port=port,pat=pat);self.pat_streams[str(port)]=stream;stream.started()
                model='protocol-pat-get-hold-'+str(port);agent=get_agent(model,port)
                stream=AgentGetSse(browser,agent,'protocol-pat-get-'+tag+'-'+str(port),port=port,pat=pat);self.pat_get_streams[str(port)]=stream
                deadline=time.monotonic()+30
                while not self.fixture.snapshot()['holdOutcomes'][model]['started'] and time.monotonic()<deadline:
                    if stream.closed_at is not None:break
                    time.sleep(.1)
                if not self.fixture.snapshot()['holdOutcomes'][model]['started']:raise LocalFailure('PAT GET chat did not start its actual model request')
        except Exception:
            if self.fixture is not None:private_write(portalroot/'chat-fixture-diagnostics.json',json.dumps(self.fixture.snapshot(),indent=2).encode())
            self.close();raise

    def revoked(self,started):return {node:stream.closed(started) for node,stream in self.streams.items()}

    def get_revoked(self,started):return {node:stream.closed(started) for node,stream in self.get_streams.items()}

    def pat_revoked(self,started):return {node:stream.closed(started) for node,stream in self.pat_streams.items()}

    def pat_get_revoked(self,started):return {node:stream.closed(started) for node,stream in self.pat_get_streams.items()}

    def release_old_tools(self):
        self.fixture.release.set();deadline=time.monotonic()+25
        while time.monotonic()<deadline:
            result=self.fixture.snapshot()
            if result['lateToolReadProof']:raise LocalFailure('A revoked chat delegation executed read_file after re-enable')
            if any(item['timedOut'] for item in result['holdOutcomes'].values()):raise LocalFailure('The model fixture timed out; this does not prove cancellation of revoked work')
            if all(item['started'] and ((item['denied'] and item['finalized']) or item['disconnected']) and not item['proofSeen'] for item in result['holdOutcomes'].values()):return result
            time.sleep(.1)
        raise LocalFailure('Old chat work was neither cancelled nor verifiably denied by its original identity evidence')

    def close_clients(self):
        if self.control is not None:self.control.close()
        if self.get_control is not None:self.get_control.close()
        for stream in self.pat_controls:stream.close()
        for stream in self.streams.values():stream.close()
        for stream in self.get_streams.values():stream.close()
        for stream in self.pat_streams.values():stream.close()
        for stream in self.pat_get_streams.values():stream.close()

    def close(self):
        self.close_clients()
        if self.fixture is not None:self.fixture.close()

    def begin_single_pat_revoke(self,browser,pat,tag):
        self.close_clients();self.fixture.reset_completed_holds()
        self.scenario='single-pat-revoke'
        self.streams={};self.get_streams={};self.pat_streams={};self.pat_get_streams={};self.pat_controls=[]
        self.control=None;self.get_control=None
        csrf=browser.json(BASE+'/api/v1/auth/csrf')['data'];headers={csrf['headerName']:csrf['token'],'Origin':BASE}
        def get_agent(model,port):
            return browser.json(f'http://localhost:{port}/api/v1/agents',method='POST',data={
                'name':'Single PAT isolation '+model,'agentType':'react','modelName':model,'systemPrompt':'Run only the isolated protocol acceptance operation.',
                'maxIterations':4,'enabled':True,'skillsDisabled':True,'workspaceBasePath':str(self.base),'defaultThinkingLevel':'off'},headers=headers)['data']
        # The exact token to be revoked must first demonstrate working tool
        # delegation after the central identity was re-enabled.
        for port in (19100,19102):
            model='protocol-control-pat-post-'+str(port)
            control=ChatSse(browser,self.chat_agent,self.provider,model,'single-pat-positive-'+tag+'-'+str(port),port=port,pat=pat)
            self.pat_controls.append(control);control.started(control=True)
            if not self.fixture.snapshot()['controlTools'][model]:raise LocalFailure('The target PAT did not pass its positive POST tool control')
            model='protocol-control-pat-get-'+str(port)
            control=AgentGetSse(browser,get_agent(model,port),'single-pat-get-positive-'+tag+'-'+str(port),port=port,pat=pat)
            self.pat_controls.append(control);control.control_complete()
            if not self.fixture.snapshot()['controlTools'][model]:raise LocalFailure('The target PAT did not pass its positive GET tool control')
        for mode in ('cookie','pat'):
            token=pat if mode=='pat' else None
            for port in (19100,19102):
                model=('protocol-pat-hold-' if token else 'protocol-hold-')+str(port)
                stream=ChatSse(browser,self.chat_agent,self.provider,model,'single-pat-'+mode+'-'+tag+'-'+str(port),port=port,pat=token)
                (self.pat_streams if token else self.streams)[str(port)]=stream;stream.started()
                model=('protocol-pat-get-hold-' if token else 'protocol-get-hold-')+str(port)
                agent=get_agent(model,port)
                stream=AgentGetSse(browser,agent,'single-pat-get-'+mode+'-'+tag+'-'+str(port),port=port,pat=token)
                (self.pat_get_streams if token else self.get_streams)[str(port)]=stream
                deadline=time.monotonic()+30
                while not self.fixture.snapshot()['holdOutcomes'][model]['started'] and time.monotonic()<deadline:
                    if stream.closed_at is not None:break
                    time.sleep(.1)
                if not self.fixture.snapshot()['holdOutcomes'][model]['started']:raise LocalFailure('Single PAT scenario did not start its actual model request')

    def require_cookie_work_open(self):
        if len(self.streams)!=2 or len(self.get_streams)!=2 or any(x.closed_at is not None for x in [*self.streams.values(),*self.get_streams.values()]):
            raise LocalFailure('Revoking one PAT also ended valid Cookie work')

    def finish_single_pat_revoke(self):
        self.require_cookie_work_open();self.fixture.release.set();deadline=time.monotonic()+25
        while time.monotonic()<deadline:
            result=self.fixture.snapshot();outcomes=result['holdOutcomes']
            pat={name:value for name,value in outcomes.items() if name.startswith('protocol-pat-')}
            cookies={name:value for name,value in outcomes.items() if not name.startswith('protocol-pat-')}
            if any(x['proofSeen'] for x in pat.values()):raise LocalFailure('A singly revoked PAT delegation read the proof file')
            if any(x['timedOut'] for x in outcomes.values()):raise LocalFailure('Single PAT model wait timed out')
            if all(x['finalized'] for x in outcomes.values()):
                if not all(x['denied'] and not x['proofSeen'] for x in pat.values()) or not all(x['proofSeen'] and not x['denied'] for x in cookies.values()):
                    raise LocalFailure('Single PAT isolation did not deny old PAT work while allowing Cookie tools')
                return {'revokedPatTasks':pat,'validCookieTasks':cookies,'deniedPatTools':len(pat),'successfulCookieReads':len(cookies),
                        'targetPatPositiveControls':{k:v for k,v in result['controlTools'].items() if k.startswith('protocol-control-pat-')}}
            time.sleep(.1)
        raise LocalFailure('Single PAT delegated tool outcomes did not finish')
