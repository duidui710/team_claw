"""Ciphertext-only gateway frames -> durable encrypted event spool. No forwarding control."""
import base64,hashlib,json,os,pathlib,re,shutil,time,logging
LOG=logging.getLogger("platform.collector")
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
PREFIX='PLATFORM_CAPTURE_V1|'
class EncryptedFrames:
 def __init__(self,root,key,spool,max_bytes=64*1024*1024):
  self.root=pathlib.Path(root);self.root.mkdir(parents=True,exist_ok=True);os.chmod(self.root,0o700)
  self.aes=AESGCM(bytes.fromhex(key));self.spool=spool;self.max_bytes=max_bytes
  self.counters={'frames':0,'events':0,'gaps':0,'duplicates':0}
  state=self.root/'counters.json'
  if state.exists():
   saved=json.loads(state.read_text());self.counters.update({k:int(saved.get(k,0)) for k in self.counters})
 def _sync(self,path):
  fd=os.open(path,os.O_RDONLY)
  try:os.fsync(fd)
  finally:os.close(fd)
 def _counter(self,name):
  self.counters[name]+=1
  p=self.root/'counters.json';tmp=self.root/'counters.tmp'
  with os.fdopen(os.open(tmp,os.O_CREAT|os.O_TRUNC|os.O_WRONLY,0o600),'w') as f:json.dump(self.counters,f);f.flush();os.fsync(f.fileno())
  os.replace(tmp,p);self._sync(self.root)
 def accept(self,line):
  if 'PLATFORM_CAPTURE_GAP|' in line:self._counter('gaps');return False
  if PREFIX not in line:return False
  try:
   identity,index,count,data=line.split(PREFIX,1)[1].strip().split('|',3)
   index=int(index);count=int(count)
   if not re.fullmatch('[a-f0-9]{64}',identity) or not 1<=count<=256 or not 0<=index<count or not 1<=len(data)<=12000 or not re.fullmatch('[A-Za-z0-9+/=.]+',data):raise ValueError()
   folder=self.root/identity
   if not folder.exists() and sum(p.is_dir() for p in self.root.iterdir())>=1024:self._counter('gaps');return False
   folder.mkdir(exist_ok=True);os.chmod(folder,0o700);meta=folder/'count'
   if meta.exists() and int(meta.read_text())!=count:raise ValueError()
   if not meta.exists():
    with os.fdopen(os.open(meta,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600),'w') as f:f.write(str(count));f.flush();os.fsync(f.fileno())
   target=folder/str(index)
   if target.exists():
    if target.read_text()!=data:raise ValueError()
    self._counter('duplicates')
   else:
    files=[p for p in self.root.glob('*/*') if p.is_file()]
    used=sum(p.stat().st_size for p in files)
    if used+len(data)>self.max_bytes or len(files)>=8192:self._counter('gaps');return False
    tmp=folder/'part.tmp'
    with os.fdopen(os.open(tmp,os.O_CREAT|os.O_TRUNC|os.O_WRONLY,0o600),'w') as f:f.write(data);f.flush();os.fsync(f.fileno())
    os.replace(tmp,target);self._sync(folder);self._sync(self.root);self._counter('frames')
   return self._finish(folder,count)
  except Exception:self._counter('gaps');return False
 def _finish(self,folder,count):
  if not all((folder/str(i)).exists() for i in range(count)):return True
  wire=''.join((folder/str(i)).read_text() for i in range(count))
  if hashlib.sha256(wire.encode()).hexdigest()!=folder.name:raise ValueError('frame integrity')
  nonce,cipher=wire.split('.',1);plain=self.aes.decrypt(base64.b64decode(nonce,validate=True),base64.b64decode(cipher,validate=True),b'platform-capture-v1')
  if len(plain)>1048576:raise ValueError('event bound')
  event=json.loads(plain)
  if not isinstance(event,dict) or not isinstance(event.get('eventId'),str) or event.get('type') not in ('START','IDENTITY','BODY_PART','FINAL'):raise ValueError('event type')
  if not self.spool.offer(event):return False
  shutil.rmtree(folder);self._sync(self.root);self._counter('events');return True
 def resume(self):
  for folder in self.root.iterdir():
   if not folder.is_dir():continue
   try:
    count=int((folder/'count').read_text())
    if not 1<=count<=256:raise ValueError()
    if all((folder/str(i)).exists() for i in range(count)):self._finish(folder,count)
    elif time.time()-folder.stat().st_mtime>600:shutil.rmtree(folder);self._counter('gaps')
   except Exception:shutil.rmtree(folder);self._counter('gaps')
 def status(self):return {**self.counters,'partialFrames':sum(p.is_dir() for p in self.root.iterdir()),'maximumCiphertextBytes':self.max_bytes}
