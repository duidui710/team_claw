package main

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"testing"
	"time"
)

func TestPeerStageBoundedOrderedAndCallScoped(t *testing.T) {
	p := peerStage{wire: []byte{peerOK}}
	for i := 0; i < 2; i++ {
		if !p.add(envelope{Call: "call-a", Type: "RAW_PART", Location: "RESPONSE_UPSTREAM", Sequence: i, DurableCapture: true}, []byte{byte(i), 0, 255}) {
			t.Fatal("could not stage an observation")
		}
	}
	count := 0
	if !walkPeer(p.wire, "call-a", false, func(m envelope, payload, metadata []byte) bool {
		var original envelope
		good := json.Unmarshal(metadata, &original) == nil && original.Sequence == count && bytes.Equal(payload, []byte{byte(count), 0, 255})
		count++
		return good
	}) || count != 2 {
		t.Fatal("observations lost, reordered or changed")
	}
	for _, c := range []struct {
		call    string
		wire    []byte
		request bool
	}{
		{"call-b", p.wire, false}, {"call-a", p.wire, true},
		{"call-a", []byte{peerFailed}, false}, {"call-a", nil, false},
		{"call-a", p.wire[:len(p.wire)-1], false},
	} {
		if walkPeer(c.wire, c.call, c.request, func(envelope, []byte, []byte) bool { return true }) {
			t.Fatal("invalid observation was accepted")
		}
	}
	for i := 0; i < 10; i++ {
		before := len(p.wire)
		if !p.add(envelope{}, make([]byte, 65536)) {
			if len(p.wire) != before {
				t.Fatal("failed append partially mutated the stage")
			}
			return
		}
	}
	t.Fatal("stage was not bounded")
}

func TestPeerPackedMetadataRejectsAmbiguousGateFields(t *testing.T) {
	for _, field := range []string{`"callId":"call-a"`, `"size":3`, `"durableCapture":true`, `"type":"RAW_PART"`, `"location":"RESPONSE_UPSTREAM"`} {
		metadata := []byte(`{"type":"RAW_PART","callId":"call-a","size":3,"durableCapture":true,"location":"RESPONSE_UPSTREAM",` + field + `}`)
		wire := binary.BigEndian.AppendUint32([]byte{peerOK}, uint32(len(metadata)))
		wire = append(append(wire, metadata...), []byte("abc")...)
		if walkPeer(wire, "call-a", false, func(envelope, []byte, []byte) bool { t.Fatal("invalid packet offered"); return true }) {
			t.Fatal("accepted duplicate field", field)
		}
	}
}

func TestPeerPackedMetadataAndPayloadRemainExactThroughRetry(t *testing.T) {
	stage := peerStage{wire: []byte{peerOK}}
	body := []byte{0, 'x', 255}
	meta := envelope{Call: "call-a", Type: "RAW_PART", Location: "RESPONSE_UPSTREAM", Sequence: 23, DurableCapture: true}
	if !stage.add(meta, body) {
		t.Fatal("could not stage")
	}
	p := &plugin{}
	s := &stream{p: p}
	if !walkPeer(stage.wire, "call-a", false, s.queuePacket) {
		t.Fatal("could not enqueue staged packet")
	}
	clear(stage.wire) // Host memory need not remain valid after we queue it.
	now := time.Now()
	batch := p.nextBatch(now)
	if batch == nil || len(batch.wire) < 4 || batch.cost != p.used {
		t.Fatal("batch lost or queue undercounted")
	}
	n := int(binary.BigEndian.Uint32(batch.wire[:4]))
	meta.Size = len(body)
	expected, err := appendPacketMetadata([]byte{'['}, meta)
	if err != nil || !bytes.Equal(batch.wire[4:4+n], append(expected, ']')) || !bytes.Equal(batch.wire[4+n:], body) {
		t.Fatal("batch changed the original metadata or payload")
	}
	batch.attempts = 1
	p.flight = 1
	p.finishBatch(batch, "503", now)
	if retry := p.nextBatch(now.Add(time.Second)); retry != batch {
		t.Fatal("retry lost original batch")
	}
	p.flight = 1
	p.finishBatch(batch, "202", now.Add(time.Second))
	if p.used != 0 || p.pending != 0 {
		t.Fatal("byte budget not released")
	}
}
