package main

import (
	"encoding/binary"
	"errors"
	"strconv"

	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/tidwall/gjson"
)

// Experimental: native Envoy's request-local FilterState carries the earlier
// observer's bytes to the one filter that is allowed to stop iteration. This
// never places observation state in HTTP headers or worker-wide shared data.
// A large body can stream through, but a transform that buffers more than this
// much before invoking the gate is intentionally not supported by this proof.
const peerStageLimit = 256 * 1024
const peerMetaLimit = 4096

func peerPath(request bool) []string {
	if request {
		return []string{"platform_capture_pair_request_v1"}
	}
	return []string{"platform_capture_pair_response_v1"}
}

// The empty valid stage is 1, not an absent property (missing observer) or 0
// (observation failed). Host SetProperty rejects a zero-length value.
const peerOK = byte(1)
const peerFailed = byte(0)

type peerStage struct {
	wire []byte
}

func (p *peerStage) add(m envelope, data []byte) bool {
	m.Size = len(data)
	meta, err := appendPacketMetadata(nil, m)
	if err != nil || len(meta) > peerMetaLimit || len(data) > 65536 || len(p.wire)+4+len(meta)+len(data) > peerStageLimit {
		return false
	}
	p.wire = binary.BigEndian.AppendUint32(p.wire, uint32(len(meta)))
	p.wire = append(p.wire, meta...)
	p.wire = append(p.wire, data...)
	return true
}

// Only validate the fields used by the gate here. The receiver still validates
// the complete original metadata before issuing a receipt. Avoid unmarshalling
// a full envelope and re-encoding it on every streamed fragment.
func inspectPeer(meta []byte) (envelope, bool) {
	var m envelope
	if !gjson.ValidBytes(meta) {
		return m, false
	}
	obj := gjson.ParseBytes(meta)
	if !obj.IsObject() {
		return m, false
	}
	const (
		packetType = 1 << iota
		callID
		durable
		size
		location
	)
	seen := 0
	valid := true
	obj.ForEach(func(key, value gjson.Result) bool {
		var bit int
		switch key.Str {
		case "type":
			bit, m.Type, valid = packetType, value.Str, value.Type == gjson.String
		case "callId":
			bit, m.Call, valid = callID, value.Str, value.Type == gjson.String
		case "durableCapture":
			bit, m.DurableCapture = durable, value.Type == gjson.True
		case "size":
			bit = size
			n, err := strconv.Atoi(value.Raw)
			m.Size, valid = n, value.Type == gjson.Number && err == nil
		case "location":
			bit, m.Location, valid = location, value.Str, value.Type == gjson.String
		default:
			return true
		}
		valid = valid && seen&bit == 0
		seen |= bit
		return valid
	})
	const mandatory = packetType | callID | durable | size
	return m, valid && seen&mandatory == mandatory
}

func walkPeer(raw []byte, call string, request bool, offer func(envelope, []byte, []byte) bool) bool {
	if len(raw) == 0 || len(raw) > peerStageLimit || raw[0] != peerOK {
		return false
	}
	for raw = raw[1:]; len(raw) > 0; {
		if len(raw) < 4 {
			return false
		}
		n := int(binary.BigEndian.Uint32(raw[:4]))
		raw = raw[4:]
		if n <= 0 || n > peerMetaLimit || n > len(raw) {
			return false
		}
		meta := raw[:n]
		m, ok := inspectPeer(meta)
		if !ok || m.Call != call || !m.DurableCapture || m.Size < 0 || m.Size > 65536 || m.Size > len(raw)-n {
			return false
		}
		if !pairedPacket(m, request) || !offer(m, raw[n:n+m.Size], meta) {
			return false
		}
		raw = raw[n+m.Size:]
	}
	return true
}

func pairedPacket(m envelope, request bool) bool {
	switch m.Type {
	case "RAW_PART":
		return m.Size > 0 && (request && m.Location == "REQUEST_CLIENT" || !request && m.Location == "RESPONSE_UPSTREAM")
	case "START":
		return request && m.Size == 0
	case "IDENTITY":
		return m.Size == 0
	case "UPSTREAM_FINAL":
		return !request && m.Size == 0
	case "REQUEST_CONTEXT":
		return request && m.Location == "REQUEST_CLIENT" && m.Size > 0
	}
	return false
}

func (s *stream) observePeer(request bool, run func()) types.Action {
	path := peerPath(request)
	raw, err := proxywasm.GetProperty(path)
	if errors.Is(err, types.ErrorStatusNotFound) {
		raw = []byte{peerOK}
	}
	if len(raw) == 0 || len(raw) > peerStageLimit || raw[0] != peerOK {
		s.failed = true
	} else if !s.failed {
		s.peer = &peerStage{wire: raw}
		run()
		raw = s.peer.wire
		s.peer = nil
	}
	if s.failed {
		raw = []byte{peerFailed}
	}
	if proxywasm.SetProperty(path, raw) != nil {
		s.failed = true
		// If the handoff could not be updated, it must not remain valid.
		if proxywasm.SetProperty(path, []byte{peerFailed}) != nil {
			s.captureAbort()
			return types.ActionPause
		}
	}
	return types.ActionContinue
}

func (s *stream) receivePeer(request bool) bool {
	path := peerPath(request)
	raw, err := proxywasm.GetProperty(path)
	offer := s.queuePacket
	if !request && s.sending != nil && s.sending.prefix {
		offer = func(meta envelope, data, encoded []byte) bool {
			if meta.Type == "UPSTREAM_FINAL" {
				s.prefix.peerFinal = true
			}
			return s.queuePacket(meta, data, encoded)
		}
	}
	if err != nil || !walkPeer(raw, s.meta.Call, request, offer) {
		return false
	}
	return len(raw) == 1 || proxywasm.SetProperty(path, []byte{peerOK}) == nil
}
