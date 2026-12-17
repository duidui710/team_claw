"""Real idle streams for one credential, confined to the private protocol portals.

PATs mint purpose-bound one-use tickets via Bearer-only HTTP. The WebSocket
upgrade carries only the ticket, with no Cookie or raw PAT in its URL/headers.
No audio or desktop RPC is sent. A user has one registered desktop per node,
so surviving controls open desktop only after the target desktop has closed.
"""
import time
from http.cookiejar import CookieJar
from types import SimpleNamespace
from local_control import LocalFailure
from stream_probe import BASE,Streams,WebSocket,Sse,cookie_header


class CredentialStreams(Streams):
    def __init__(self,browser,tag,port,pat=None,desktop=True):
        self.items={};self.browser=browser;self.port=port;self.tag=tag;self.pat=pat
        self.base=f'http://localhost:{port}';self.reserved={};self.csrf={}
        self.upgrade_browser=browser if pat is None else SimpleNamespace(cookies=CookieJar())
        try:
            if pat is None:
                csrf=self.call('/api/v1/auth/csrf')['data'];self.csrf={csrf['headerName']:csrf['token']}
            agents=self.call('/api/v1/agents?enabled=true')['data']
            kbs=self.call('/api/v1/wiki/knowledge-bases')['data']
            if not agents or not kbs:raise LocalFailure('Credential streams need the existing private agent and Wiki fixtures')
            self.agent_id=str(agents[0]['id']);self.wiki_path='/api/v1/wiki/knowledge-bases/'+str(kbs[0]['id'])+'/progress'
            self.open_socket('talk')
            if desktop:self.open_socket('desktop')
            stream=Sse(self.upgrade_browser,self.wiki_path,pat,port=port);self.items['wiki']=stream;stream.watch()
            self.require_open()
        except Exception:self.close();raise

    def call(self,path,method='GET',data=None):
        headers={}
        if self.pat is not None:
            if cookie_header(self.browser,path):raise LocalFailure('PAT stream probe must not fall back to Cookie authentication')
            headers['Authorization']='Bearer '+self.pat
        elif method!='GET':headers={**self.csrf,'Origin':BASE}
        result=self.browser.json(self.base+path,method=method,data=data,headers=headers)
        if self.pat is not None and cookie_header(self.browser,path):raise LocalFailure('PAT stream probe unexpectedly acquired a session Cookie')
        return result

    def ticket(self,purpose):
        return self.call('/api/v1/identity/connection-tickets',method='POST',data={'purpose':purpose})['data']['ticket']

    def open_socket(self,purpose):
        if purpose in self.items:raise LocalFailure('Do not replace an existing probe socket')
        ticket=self.ticket(purpose)
        # A failed purpose/origin check must not consume a PAT ticket.
        if self.pat is not None:
            for target,origin,expected in [('desktop' if purpose=='talk' else 'talk',BASE,401),(purpose,'http://localhost:19101',403)]:
                rejected=WebSocket(self.upgrade_browser,target,ticket,origin=origin,port=self.port)
                status=rejected.status;rejected.close()
                if status!=expected:raise LocalFailure('PAT ticket crossed purpose or origin boundaries')
        ws=WebSocket(self.upgrade_browser,purpose,ticket,port=self.port)
        if ws.status!=101:ws.close();raise LocalFailure('Credential-bound WebSocket upgrade rejected')
        self.items[purpose]=ws
        if purpose=='talk':
            ws.send_json({'type':'init','agentId':self.agent_id,'conversationId':'protocol-stream-'+self.tag});ws.expect('ready')
        else:
            ws.send_json({'type':'hello','protocolVersion':1,'platform':'protocol-fixture','capabilities':[]});ws.expect('hello-ack')
        replay=WebSocket(self.upgrade_browser,purpose,ticket,port=19102 if self.port==19100 else 19100)
        status=replay.status;replay.close()
        if status!=401:raise LocalFailure('Credential ticket replay succeeded on the other portal node')
        ws.watch()

    def require_open(self):
        if not self.items or any(x.closed_at is not None or x.failure for x in self.items.values()):
            raise LocalFailure('A valid credential control stream closed unexpectedly')
        return {name:True for name in self.items}

    def reserve_tickets(self):
        self.reserved={purpose:(self.ticket(purpose),time.monotonic()) for purpose in ('talk','desktop')}

    def reject_reserved_tickets(self):
        results={}
        for purpose,(ticket,issued_at) in self.reserved.items():
            elapsed=time.monotonic()-issued_at
            if elapsed>=29:raise LocalFailure('Reserved ticket expired before the revocation assertion; cannot prove revocation')
            ws=WebSocket(self.upgrade_browser,purpose,ticket,port=self.port);status=ws.status;ws.close()
            if status!=401:raise LocalFailure('An unused ticket survived its parent PAT revocation')
            results[purpose]={'status':status,'ageSeconds':round(elapsed,3),'withinOriginal30SecondLifetime':True}
        return results

    def transport(self):
        return {'ticketMint':{'bearerSupplied':self.pat is not None,'cookieSupplied':self.pat is None,'csrfSupplied':self.pat is None},
                'webSocketUpgrade':{'oneUseTicketSupplied':True,'bearerSupplied':False,'cookieSupplied':self.pat is None},
                'wiki':{'bearerSupplied':self.pat is not None,'cookieSupplied':self.pat is None}}

