package main

import (
	"fmt"
	"strings"
	"testing"
	"time"
)

func TestCaptureGapMixedBatchOnlyReportsTerminalFailures(t *testing.T) {
	for _, tc := range []struct{ terminal, want string }{
		{"202", ""}, {"503", "retry_exhausted"}, {"400", "intake_rejected"},
	} {
		t.Run(tc.terminal, func(t *testing.T) {
			p := &plugin{}
			a, b := "call_"+strings.Repeat("1", 32), "call-"+strings.Repeat("2", 32)
			for _, m := range []envelope{
				{Call: a, Type: "RAW_PART", Location: "RESPONSE_CLIENT", Sequence: 4, User: "must-not-log-user"},
				{Call: b, Type: "RAW_PART", Location: "REQUEST_UPSTREAM", Sequence: 1},
				{Call: a, Type: "RAW_PART", Location: "RESPONSE_CLIENT", Sequence: 7},
			} {
				if !p.offer(m, []byte("must-not-log-body")) {
					t.Fatal("enqueue failed")
				}
			}
			now := time.Now()
			batch := p.nextBatch(now)
			batch.attempts, batch.firstAttempt, p.flight = 1, now, 1
			p.finishBatch(batch, "503", now)
			if p.gaps != 0 || len(p.gapDetails.entries) != 0 || p.nextBatch(now.Add(time.Second)) != batch {
				t.Fatal("transient attempts must not report a gap")
			}
			batch.attempts, p.flight = 2, 1
			p.finishBatch(batch, tc.terminal, now.Add(batchRetryWindow))
			if tc.want == "" {
				if p.gaps != 0 || len(p.gapDetails.entries) != 0 {
					t.Fatal("successful retry reported a gap")
				}
				return
			}
			var lines []string
			p.flushCaptureGapLogs(func(s string) { lines = append(lines, s) })
			all := strings.Join(lines, "\n")
			if len(lines) != 3 || !strings.Contains(all, "async_dropped_packets=3") || strings.Contains(all, "must-not-log") ||
				!strings.Contains(all, "call_id="+a+"|reason="+tc.want+"|view=RESPONSE_CLIENT|kind=RAW_PART|intake_status="+tc.terminal+"|packets=2|min_sequence=4|max_sequence=7") ||
				!strings.Contains(all, "call_id="+b+"|reason="+tc.want+"|view=REQUEST_UPSTREAM|kind=RAW_PART") || p.gaps != 0 || p.gapDetails.entries != nil {
				t.Fatal(all)
			}
		})
	}
}

func TestCaptureGapQueueDetailsBoundedAndSanitized(t *testing.T) {
	p := &plugin{pending: maxPackets}
	for i := range maxGapDetails + 1 {
		if p.offer(envelope{Call: fmt.Sprintf("call_%032x", i), Type: "UPSTREAM_FINAL"}, nil) {
			t.Fatal("queue accepted overflow")
		}
	}
	p.offer(envelope{Call: "call_" + strings.Repeat("a", 30) + "|\n", Type: "RAW_PART"}, nil)
	p.offer(envelope{Call: fmt.Sprintf("call_%032x", 0), Type: "UPSTREAM_FINAL"}, nil)
	if len(p.gapDetails.entries) != maxGapDetails || p.gapDetails.omitted != 2 || p.queueGaps != maxGapDetails+3 ||
		p.gapDetails.entries[gapKey{fmt.Sprintf("call_%032x", 0), "queue_full", "UPSTREAM", "UPSTREAM_FINAL", 0}].packets != 2 {
		t.Fatal("bounded breakdown lost counts")
	}
}

func TestCaptureGapLocalMetadataRejection(t *testing.T) {
	p := &plugin{}
	m := envelope{Call: "call_" + strings.Repeat("a", 32), Type: "RAW_PART", Location: "REQUEST_CLIENT", Session: strings.Repeat("x", 16*1024)}
	if !p.offer(m, nil) || p.nextBatch(time.Now()) != nil || p.pending != 0 || p.gaps != 1 || p.rejectedGaps != 1 ||
		p.gapDetails.entries[gapKey{m.Call, "local_metadata_rejected", "REQUEST_CLIENT", "RAW_PART", 0}].packets != 1 {
		t.Fatal("oversize metadata was not attributed and released")
	}
}
