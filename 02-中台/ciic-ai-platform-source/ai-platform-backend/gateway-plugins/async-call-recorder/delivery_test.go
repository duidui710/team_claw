package main

import (
	"bytes"
	"testing"
	"time"
)

func TestTransientFailureResendsSameBatchWithinQueueBudget(t *testing.T) {
	p := &plugin{}
	now := time.Now()
	if !p.offer(envelope{Type: "START"}, nil) {
		t.Fatal("start rejected")
	}
	first := p.nextBatch(now)
	wire := append([]byte(nil), first.wire...)
	first.attempts = 1
	p.flight = 1
	p.finishBatch(first, "503", now)
	if p.pending != 1 || p.used != first.cost || p.flight != 0 || p.gaps != 0 {
		t.Fatal("retry did not retain its queue reservation")
	}
	if p.nextBatch(now) != nil {
		t.Fatal("retry ignored backoff")
	}
	second := p.nextBatch(now.Add(100 * time.Millisecond))
	if second == nil || !bytes.Equal(wire, second.wire) {
		t.Fatal("retry changed batch contents")
	}
	second.attempts++
	p.flight = 1
	p.finishBatch(second, "202", now.Add(100*time.Millisecond))
	if p.pending != 0 || p.used != 0 || p.gaps != 0 || len(p.retries) != 0 {
		t.Fatal("acknowledgement did not release the batch")
	}
}

func TestRetryStopsForPermanentFailureOrAtAttemptLimit(t *testing.T) {
	for _, failure := range []struct {
		status   string
		attempts int
	}{{"401", 1}, {"503", maxBatchAttempts}, {"", maxBatchAttempts}} {
		p := &plugin{used: 512, pending: 1, flight: 1}
		p.finishBatch(&captureBatch{packets: 1, cost: 512, attempts: failure.attempts}, failure.status, time.Now())
		if len(p.retries) != 0 || p.pending != 0 || p.used != 0 || p.gaps != 1 {
			t.Fatalf("failed batch retained after %+v", failure)
		}
	}
}

func TestCaptureSurvivesLongerThanOldRetryBudget(t *testing.T) {
	p := &plugin{}
	now := time.Now()
	p.offer(envelope{Type: "FINAL"}, nil)
	batch := p.nextBatch(now)
	batch.firstAttempt = now
	wire := append([]byte(nil), batch.wire...)
	for attempt := 1; attempt <= 8; attempt++ {
		batch.attempts = attempt
		p.flight = 1
		p.finishBatch(batch, "503", now)
		now = now.Add(5 * time.Second)
		batch = p.nextBatch(now)
		if batch == nil || !bytes.Equal(wire, batch.wire) || p.pending != 1 {
			t.Fatal("transient failure lost capture")
		}
	}
	batch.attempts++
	p.flight = 1
	p.finishBatch(batch, "202", now)
	if p.pending != 0 || p.gaps != 0 {
		t.Fatal("durable acknowledgement did not release capture")
	}
}

func TestRetryWindowStopsAnUndeliverableBatch(t *testing.T) {
	now := time.Now()
	p := &plugin{flight: 1, pending: 1, used: 512}
	p.finishBatch(&captureBatch{packets: 1, cost: 512, attempts: 12, firstAttempt: now.Add(-batchRetryWindow)}, "503", now)
	if p.pending != 0 || p.flight != 0 || p.deliveryGaps != 1 {
		t.Fatal("expired retry was retained or not counted")
	}
}

func TestQueueSaturationRetainsPrefixAndTerminal(t *testing.T) {
	p := &plugin{}
	for i := 0; i < maxPackets-controlPackets-1; i++ {
		if !p.offer(envelope{Type: "RAW_PART"}, nil) {
			t.Fatal("unexpected early cap")
		}
	}
	s := &stream{p: p, meta: envelope{Call: "test"}}
	s.body([]byte("kept"), false)
	s.body([]byte("dropped"), false)
	s.body([]byte("must not bridge the gap"), false)
	if s.responseSeq != 1 || s.responseBytes != 4 || !s.failed || !s.responseDropped || p.queueGaps != 1 {
		t.Fatal("manifest lost the genuine contiguous prefix")
	}
	for _, kind := range []string{"FINAL", "UPSTREAM_FINAL"} {
		if !s.send(kind, nil, "", "", 0) {
			t.Fatal("body queue starved terminal")
		}
	}
	if batch := p.nextBatch(time.Now()); batch == nil || batch.packets != 2 || !bytes.Contains(batch.wire, []byte("UPSTREAM_FINAL")) {
		t.Fatal("terminal packets did not get priority")
	}
}

func TestViewSequenceLimitKeepsManifestValid(t *testing.T) {
	p := &plugin{}
	s := &stream{p: p, responseSeq: maxContentChunks - 1}
	s.body([]byte("last"), false)
	s.body([]byte("outside limit"), false)
	if s.responseSeq != maxContentChunks || len(p.queue) != 1 || p.queue[0].meta.Sequence != maxContentChunks-1 || !s.failed {
		t.Fatal("view emitted an invalid sequence")
	}
}

func TestDurableObserverRejectsBodyBeyondArchiveBudget(t *testing.T) {
	p := &plugin{cfg: configuration{DurableAck: true}}
	s := &stream{p: p, requestBytes: durableObserverBodyLimit - 1}
	s.body([]byte("xx"), false)
	if !s.failed || !s.responseDropped || len(p.queue) != 0 || s.responseBytes != 0 {
		t.Fatal("body beyond downstream archive budget entered the queue")
	}
}
