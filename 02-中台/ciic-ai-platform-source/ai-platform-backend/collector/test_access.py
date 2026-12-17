import unittest
from .higress_access import fixture_events
class TerminalStatusTest(unittest.TestCase):
    def test_http_200_disconnected_stream_is_not_success(self):
        # Regression from the actual native cancelled-SSE sample (200 + DC).
        row={'route_name':'platform-availability-review','request_id':'cancel-fixture',
             'start_time':'2026-10-08T13:00:00.000Z','protocol':'HTTP/1.1',
             'duration':'250','response_code':'200','response_flags':'DC'}
        events=fixture_events(row,'verified-pod-uid','fixture-app')
        self.assertEqual(events[-1]['status'],'CANCELLED')
        self.assertEqual(events[-1]['captureState'],'MISSING')
if __name__=='__main__':unittest.main()
