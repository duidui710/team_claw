import base64,hashlib,json,pathlib,tempfile,unittest,os
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from collector.encrypted_frames import EncryptedFrames,PREFIX
from collector.spool import Spool
class FramesTest(unittest.TestCase):
 key='77'*32
 def fragments(self,event):
  nonce=os.urandom(12);cipher=AESGCM(bytes.fromhex(self.key)).encrypt(nonce,json.dumps(event).encode(),b'platform-capture-v1');wire=base64.b64encode(nonce).decode()+'.'+base64.b64encode(cipher).decode();identity=hashlib.sha256(wire.encode()).hexdigest();parts=[wire[i:i+12000] for i in range(0,len(wire),12000)];return [PREFIX+identity+'|'+str(i)+'|'+str(len(parts))+'|'+p for i,p in enumerate(parts)]
 def test_restart_reconstructs_partial_ciphertext_without_plaintext(self):
  with tempfile.TemporaryDirectory() as d:
   root=pathlib.Path(d);spool=Spool(root/'spool','88'*32);collector=EncryptedFrames(root/'frames',self.key,spool);event={'eventId':'event-fixture','type':'BODY_PART','sample':'PRIVATE'*10000};parts=self.fragments(event)
   for part in parts[:-1]:self.assertTrue(collector.accept(part))
   self.assertEqual(spool.status()['pendingEvents'],0)
   self.assertFalse(any(b'PRIVATE' in p.read_bytes() for p in root.rglob('*') if p.is_file()))
   collector=EncryptedFrames(root/'frames',self.key,spool);self.assertTrue(collector.accept(parts[-1]));seen=[];spool.drain(lambda e:seen.append(e) or True);self.assertEqual(seen,[event])
 def test_safe_gateway_gap_survives_restart(self):
  with tempfile.TemporaryDirectory() as d:
   root=pathlib.Path(d);spool=Spool(root/'spool','88'*32);collector=EncryptedFrames(root/'frames',self.key,spool)
   self.assertFalse(collector.accept('warning PLATFORM_CAPTURE_GAP|event_encoding_failed'))
   collector=EncryptedFrames(root/'frames',self.key,spool);self.assertEqual(collector.status()['gaps'],1)
   self.assertEqual(spool.status()['pendingEvents'],0)
 def test_bad_key_cannot_inject_event(self):
  with tempfile.TemporaryDirectory() as d:
   spool=Spool(pathlib.Path(d)/'spool','88'*32);collector=EncryptedFrames(pathlib.Path(d)/'frames','99'*32,spool)
   for part in self.fragments({'eventId':'event','type':'START'}):self.assertFalse(collector.accept(part))
   self.assertEqual(spool.status()['pendingEvents'],0);self.assertEqual(collector.status()['gaps'],1)
 def test_full_spool_keeps_complete_cipher_for_later_retry(self):
  with tempfile.TemporaryDirectory() as d:
   root=pathlib.Path(d);spool=Spool(root/'spool','88'*32,max_events=1);spool.offer({'eventId':'prior','type':'START'});collector=EncryptedFrames(root/'frames',self.key,spool)
   for part in self.fragments({'eventId':'next','type':'START'}):self.assertFalse(collector.accept(part))
   self.assertEqual(collector.status()['partialFrames'],1);spool.drain(lambda e:True);collector.resume();seen=[];spool.drain(lambda e:seen.append(e) or True);self.assertEqual(seen,[{'eventId':'next','type':'START'}])
 def test_path_and_fragment_budget_are_bounded(self):
  with tempfile.TemporaryDirectory() as d:
   root=pathlib.Path(d);spool=Spool(root/'spool','88'*32);collector=EncryptedFrames(root/'frames',self.key,spool,max_bytes=1)
   self.assertFalse(collector.accept(PREFIX+'../path|0|1|AAAA'));self.assertFalse(collector.accept(self.fragments({'eventId':'event','type':'START'})[0]));self.assertEqual(spool.status()['pendingEvents'],0)
if __name__=='__main__':unittest.main()
