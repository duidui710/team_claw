package main

import (
	"encoding/binary"
	"strconv"
	"strings"

	"github.com/tidwall/gjson"
)

// Per observer/worker/flush window. The legacy aggregate remains authoritative
// even when the detail limit is reached. Never enqueue diagnostics as capture.
const maxGapDetails = 32

type gapKey struct {
	call, reason, view, kind string
	status                   int
}

type gapCount struct{ packets, minSeq, maxSeq int }

type captureGapDetails struct {
	entries map[gapKey]gapCount
	omitted int
}

func (p *plugin) recordGap(m envelope, reason string, code int) {
	if !safeGapCall(m.Call) {
		p.gapDetails.omitted++
		return
	}
	kind := "OTHER"
	switch m.Type {
	case "RAW_PART", "START", "FINAL", "UPSTREAM_FINAL", "IDENTITY", "REQUEST_CONTEXT":
		kind = m.Type
	}
	view := "CLIENT"
	switch m.Location {
	case "REQUEST_CLIENT", "RESPONSE_CLIENT", "REQUEST_UPSTREAM", "RESPONSE_UPSTREAM":
		view = m.Location
	default:
		if kind == "UPSTREAM_FINAL" || p.cfg.CaptureRole == "upstream" {
			view = "UPSTREAM"
		}
	}
	if code < 100 || code > 599 {
		code = 0
	}
	key := gapKey{m.Call, reason, view, kind, code}
	d := &p.gapDetails
	c, exists := d.entries[key]
	if !exists {
		if len(d.entries) >= maxGapDetails {
			d.omitted++
			return
		}
		if d.entries == nil {
			d.entries = make(map[gapKey]gapCount)
		}
		c.minSeq, c.maxSeq = m.Sequence, m.Sequence
	}
	c.packets++
	c.minSeq = min(c.minSeq, m.Sequence)
	c.maxSeq = max(c.maxSeq, m.Sequence)
	d.entries[key] = c
}

func safeGapCall(id string) bool {
	if len(id) != 37 || !(strings.HasPrefix(id, "call_") || strings.HasPrefix(id, "call-")) {
		return false
	}
	for i := 5; i < len(id); i++ {
		c := id[i]
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F') {
			return false
		}
	}
	return true
}

func (p *plugin) recordBatchGap(batch *captureBatch, reason string, status int) {
	// Decode ONLY the bounded metadata on terminal delivery failure. Successful
	// batches and retries do not allocate or carry extra per-packet state.
	seen := 0
	if len(batch.wire) >= 4 {
		size := int(binary.BigEndian.Uint32(batch.wire[:4]))
		if size > 0 && size <= 16*1024 && size <= len(batch.wire)-4 {
			gjson.ParseBytes(batch.wire[4 : 4+size]).ForEach(func(_, packet gjson.Result) bool {
				if seen == batch.packets {
					return false
				}
				seen++
				p.recordGap(envelope{Call: strings.Clone(packet.Get("callId").String()), Type: packet.Get("type").String(),
					Location: packet.Get("location").String(), Sequence: int(packet.Get("sequence").Int())}, reason, status)
				return true
			})
		}
	}
	p.gapDetails.omitted += batch.packets - seen
}

func (p *plugin) flushCaptureGapLogs(warn func(string)) {
	warn("PLATFORM_CAPTURE_GAP|async_dropped_packets=" + strconv.Itoa(p.gaps) + "|queue=" + strconv.Itoa(p.queueGaps) +
		"|delivery=" + strconv.Itoa(p.deliveryGaps) + "|rejected=" + strconv.Itoa(p.rejectedGaps) +
		"|unattributed_packets=" + strconv.Itoa(p.gapDetails.omitted))
	for key, c := range p.gapDetails.entries {
		warn("PLATFORM_CAPTURE_CALL_GAP|call_id=" + key.call + "|reason=" + key.reason + "|view=" + key.view +
			"|kind=" + key.kind + "|intake_status=" + strconv.Itoa(key.status) + "|packets=" + strconv.Itoa(c.packets) +
			"|min_sequence=" + strconv.Itoa(c.minSeq) + "|max_sequence=" + strconv.Itoa(c.maxSeq))
	}
	p.gaps, p.queueGaps, p.deliveryGaps, p.rejectedGaps = 0, 0, 0, 0
	p.gapDetails = captureGapDetails{}
}
