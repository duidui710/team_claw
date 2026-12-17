package main

import (
	"bytes"
	"time"

	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
)

// This buffer holds only not-yet-emitted client bytes. It is independent of
// the receiver delivery queue and must be bounded even when no ACK arrives.
const (
	prefixStreamBytes = 512 * 1024
	prefixStreamParts = 256
	prefixWorkerBytes = 4 * 1024 * 1024
	prefixWorkerParts = 1024
)

type responsePiece struct {
	gate captureGate
	body []byte
	end  bool
}

type responsePrefix struct {
	pending   []*responsePiece
	bytes     int
	enabled   bool
	eos       bool
	peerFinal bool
}

func (p *responsePrefix) ready() bool {
	return len(p.pending) > 0 && p.pending[0].gate.pending == 0
}

func (p *responsePrefix) expired(now time.Time) bool {
	return len(p.pending) > 0 && !now.Before(p.pending[0].gate.until)
}

func (s *stream) reserveResponsePiece(size int, end bool, now time.Time) *responsePiece {
	q, p := &s.prefix, s.p
	if size < 0 || size > prefixStreamBytes-q.bytes || size > prefixWorkerBytes-p.prefixBytes ||
		len(q.pending) >= prefixStreamParts || p.prefixParts >= prefixWorkerParts {
		return nil
	}
	part := &responsePiece{gate: captureGate{prefix: true, until: now.Add(p.captureWait())}, end: end}
	q.pending = append(q.pending, part)
	// Account for bytes even if the following host read fails.
	q.bytes += size
	p.prefixBytes += size
	p.prefixParts++
	return part
}

func (s *stream) discardResponsePrefix() {
	if n := len(s.prefix.pending); n != 0 {
		s.p.prefixParts -= n
		s.p.prefixBytes -= s.prefix.bytes
		for _, part := range s.prefix.pending {
			part.body = nil // ACK closures can outlive the business stream.
		}
		s.prefix.pending, s.prefix.bytes = nil, 0
	}
}

func (s *stream) captureResponsePrefix(size int, end bool) types.Action {
	const stop = types.DataStopIterationNoBuffer
	now := time.Now()
	part := s.reserveResponsePiece(size, end, now)
	if part == nil || s.prefix.expired(now) {
		s.captureAbort()
		return stop
	}
	if size != 0 {
		body, err := proxywasm.GetHttpResponseBody(0, size)
		if err != nil || len(body) != size {
			s.captureAbort()
			return stop
		}
		part.body = bytes.Clone(body)
		if s.responseBodyStart.IsZero() {
			s.responseBodyStart = now
		}
		if !s.requestStart.IsZero() {
			ms := now.Sub(s.requestStart).Milliseconds()
			s.meta.ResponseChunkMs = &ms
		}
	}

	// The fence covers the original bytes handed off by the earlier observer
	// and the transformed bytes from this specific callback, not later pieces.
	s.sending = &part.gate
	if !s.receivePeer(false) {
		s.failed = true
	} else if size != 0 {
		s.body(part.body, false)
	}
	s.sending = nil
	s.meta.ResponseChunkMs = nil
	if s.failed || end && (!s.prefix.peerFinal || part.gate.pending == 0) {
		// The last observed callback must include a peer terminal receipt.
		s.captureAbort()
		return stop
	}
	if size == 0 && !end && part.gate.pending == 0 {
		// Nothing to intercept here, and no ACK callback would drain this entry.
		n := len(s.prefix.pending) - 1
		s.prefix.pending[n] = nil
		s.prefix.pending = s.prefix.pending[:n]
		s.p.prefixParts--
		if n == 0 {
			return types.ActionContinue
		}
		return stop
	}
	if s.p.blocked == nil {
		s.p.blocked = make(map[*stream]struct{})
	}
	s.p.blocked[s] = struct{}{}
	return stop
}

func (s *stream) commitResponsePrefix(g *captureGate, ok bool) {
	g.pending--
	now := time.Now()
	ok = ok && now.Before(g.until) && !s.prefix.expired(now)
	if ok && !s.prefix.ready() {
		return
	}
	if proxywasm.SetEffectiveContext(s.contextID) != nil {
		// Abort timer owns still-live streams; a dead stream cannot be released.
		return
	}
	defer proxywasm.SetEffectiveContext(s.p.rootID)
	if !ok {
		s.captureAbort()
		return
	}
	for s.prefix.ready() && !s.done && !s.aborted {
		q := &s.prefix
		part := q.pending[0]
		q.pending[0] = nil
		q.pending = q.pending[1:]
		n := len(part.body)
		q.bytes -= n
		s.p.prefixBytes -= n
		s.p.prefixParts--
		if len(q.pending) == 0 && s.requestGate.until.IsZero() {
			delete(s.p.blocked, s)
		}
		if part.end {
			q.eos, s.responseComplete = true, true
		}
		// There is no ResumeHttpResponse here. Only this exact, acknowledged
		// byte slice is handed back to the stock filter chain.
		if n != 0 || part.end {
			if proxywasm.InjectEncodedDataToFilterChain(part.body, part.end) != nil {
				q.eos, s.responseComplete = false, false
				s.captureAbort()
			}
		}
		part.body = nil
	}
}
