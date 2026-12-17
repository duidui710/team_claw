import concurrent.futures, pathlib, tempfile, unittest
from unittest.mock import patch
from .spool import Spool
class SpoolTest(unittest.TestCase):
    def setUp(self):self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.spool=Spool(self.tmp.name,'11'*32)
    def event(self,n='one'):return {'eventId':n,'body':{'Authorization':'Bearer private-fixture','text':'fixture-body'}}
    def test_restart_encryption_retry_and_ack(self):
        self.assertTrue(self.spool.offer(self.event()))
        raw=next(pathlib.Path(self.tmp.name).glob('*.event')).read_bytes()
        self.assertNotIn(b'private-fixture',raw);self.assertNotIn(b'fixture-body',raw)
        resumed=Spool(self.tmp.name,'11'*32);resumed.drain(lambda event:False)
        self.assertEqual(1,resumed.status()['pendingEvents'])
        seen=[];resumed.drain(lambda e:seen.append(e) or True)
        self.assertEqual('[REDACTED]',seen[0]['body']['Authorization']);self.assertEqual(0,resumed.status()['pendingEvents'])
    def test_full_buffer_continues_and_counts_gap(self):
        spool=Spool(self.tmp.name,'11'*32,max_events=1)
        self.assertTrue(spool.offer(self.event('first')));self.assertFalse(spool.offer(self.event('second')))
        self.assertEqual(1,spool.status()['dropped']);self.assertEqual('CONTINUE',spool.status()['forwardingPolicy'])
    def test_batch_capacity_rejects_before_storing_any_packet(self):
        spool=Spool(self.tmp.name,'11'*32,max_events=2)
        first,second,third=(self.event(name) for name in ('first','second','third'))
        self.assertTrue(spool.offer(first))
        self.assertFalse(spool.offer_many([first,second,third]))
        self.assertEqual(spool.status()['pendingEvents'],1)
        self.assertTrue(spool.offer_many([first,second]))
        self.assertTrue(spool.offer_many([first,second]))
        self.assertEqual(spool.status()['pendingEvents'],2)
    def test_parallel_duplicates_and_conflict(self):
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:self.assertTrue(all(pool.map(lambda _:self.spool.offer(self.event()),range(6))))
        self.assertEqual(1,self.spool.status()['pendingEvents'])
        altered=self.event();altered['body']['text']='different';self.assertFalse(self.spool.offer(altered))
    def test_corruption_never_acknowledged(self):
        self.spool.offer(self.event());path=next(pathlib.Path(self.tmp.name).glob('*.event'));path.write_bytes(b'broken')
        self.spool.drain(lambda e:True);self.assertEqual(1,self.spool.status()['pendingEvents']);self.assertEqual(1,self.spool.status()['corrupt'])
    def test_storage_failure_returns_without_request_failure(self):
        with patch.object(self.spool,'seal',side_effect=OSError('disk error')):
            self.assertFalse(self.spool.offer(self.event()))
        self.assertEqual(1,self.spool.counters['storage_errors'])
if __name__=='__main__':unittest.main()
