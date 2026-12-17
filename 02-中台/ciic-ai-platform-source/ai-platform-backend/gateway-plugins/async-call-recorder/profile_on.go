//go:build captureprofile

// Diagnostic-only build. Not a gateway release artifact.
package main

import (
	"encoding/json"
	"os"
	"strconv"
	"time"

	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
)

type profileSample struct {
	N, Sum, Max int64
}

type captureProfile struct {
	last, tick, dispatch, receipt time.Time
	samples                       map[string]profileSample
}

type gateProfile struct {
	start, firstDispatch, firstReceipt, lastEnqueue time.Time
	phase                                           string
}
type batchProfile struct {
	dispatch time.Time
	gates    []*captureGate
}
type packetProfile struct{ gate *captureGate }

func profileEnqueue(g *captureGate) packetProfile {
	if g != nil {
		g.profile.lastEnqueue = time.Now()
	}
	return packetProfile{g}
}
func (b *batchProfile) add(p packetProfile) {
	if p.gate != nil {
		b.gates = append(b.gates, p.gate)
	}
}
func (p *plugin) profileOnTick() {
	now := time.Now()
	if !p.profile.tick.IsZero() && len(p.queue)+len(p.control) != 0 {
		p.profileValue("tick.backlogged_gap", now.Sub(p.profile.tick).Microseconds())
	}
	p.profile.tick = now
}

func profileTick(tick uint32) uint32 {
	if n, err := strconv.Atoi(os.Getenv("PLATFORM_PROFILE_TICK_MS")); err == nil && n >= 1 && n <= 20 {
		return uint32(n)
	}
	return tick
}
func profileNow() time.Time { return time.Now() }
func (p *plugin) profileValue(key string, value int64) {
	if value < 0 {
		return
	}
	if p.profile.samples == nil {
		p.profile.samples = make(map[string]profileSample)
	}
	s := p.profile.samples[key]
	s.N++
	s.Sum += value
	s.Max = max(s.Max, value)
	p.profile.samples[key] = s
}
func (p *plugin) profileFlush() {
	now := time.Now()
	if len(p.profile.samples) != 0 && now.Sub(p.profile.last) >= time.Second {
		p.profile.last = now
		raw, err := json.Marshal(p.profile.samples)
		if err == nil {
			proxywasm.LogWarn("PLATFORM_CAPTURE_TIMING|" + string(raw))
		}
	}
}
func (s *stream) profileGate(g *captureGate, request bool, prep time.Time, open bool) {
	phase := "json-response"
	if request {
		phase = "request-header"
		if s.requestSeq != 0 {
			phase = "request-body"
		}
	} else if s.timedResponse {
		phase = "sse-follow"
		if s.responseSeq == 1 {
			phase = "sse-first"
		}
	}
	now := time.Now()
	s.p.profileValue(phase+".work", now.Sub(prep).Microseconds())
	if open {
		g.profile.start, g.profile.phase = now, phase
	}
}
func (s *stream) profileResume(g *captureGate) {
	p := s.p
	if g.profile.start.IsZero() || p.profile.dispatch.IsZero() || p.profile.receipt.IsZero() {
		return
	}
	start, phase := g.profile.start, g.profile.phase
	now := time.Now()
	p.profileValue(phase+".wait", now.Sub(start).Microseconds())
	p.profileValue(phase+".first_queue", g.profile.firstDispatch.Sub(start).Microseconds())
	p.profileValue(phase+".first_receipt", g.profile.firstReceipt.Sub(start).Microseconds())
	p.profileValue(phase+".last_enqueue", max(0, g.profile.lastEnqueue.Sub(start).Microseconds()))
	p.profileValue(phase+".last_enqueue_to_final_dispatch", p.profile.dispatch.Sub(g.profile.lastEnqueue).Microseconds())
	p.profileValue(phase+".queue", p.profile.dispatch.Sub(start).Microseconds())
	p.profileValue(phase+".flight", p.profile.receipt.Sub(p.profile.dispatch).Microseconds())
	p.profileValue(phase+".resume", now.Sub(p.profile.receipt).Microseconds())
}
func (p *plugin) profileDispatch(b *captureBatch, assembly time.Time) {
	b.profile.dispatch = time.Now()
	for _, g := range b.profile.gates {
		if g.profile.firstDispatch.IsZero() {
			g.profile.firstDispatch = b.profile.dispatch
		}
	}
	p.profileValue("batch.assembly", b.profile.dispatch.Sub(assembly).Microseconds())
	p.profileValue("batch.packets", int64(b.packets))
	p.profileValue("batch.bytes", int64(len(b.wire)))
	p.profileValue("batch.inflight", int64(p.flight))
	p.profileValue("batch.queued_packets", int64(len(p.queue)+len(p.control)))
}
func (p *plugin) profileReceipt(b *captureBatch, receipt time.Time) {
	p.profile.dispatch, p.profile.receipt = b.profile.dispatch, receipt
	for _, g := range b.profile.gates {
		if g.profile.firstReceipt.IsZero() {
			g.profile.firstReceipt = receipt
		}
	}
}
