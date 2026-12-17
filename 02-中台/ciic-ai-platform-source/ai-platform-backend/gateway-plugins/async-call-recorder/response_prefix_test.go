package main

import (
	"testing"
	"time"
)

func TestResponsePrefixOnlyHeadCanRelease(t *testing.T) {
	p := &plugin{cfg: configuration{ProcessAck: true}}
	s := &stream{p: p}
	now := time.Now()
	a := s.reserveResponsePiece(5, false, now)
	b := s.reserveResponsePiece(7, true, now.Add(time.Millisecond))
	a.gate.pending, b.gate.pending = 2, 0
	if s.prefix.ready() || s.prefix.expired(now) {
		t.Fatal("later receipt must not make a later piece visible")
	}
	a.gate.pending--
	if s.prefix.ready() {
		t.Fatal("piece requires both observations to be acknowledged")
	}
	a.gate.pending--
	if !s.prefix.ready() || !s.prefix.expired(a.gate.until) {
		t.Fatal("head should be eligible until its own deadline")
	}
	s.discardResponsePrefix()
	if s.prefix.ready() || s.prefix.expired(now) || p.prefixBytes != 0 || p.prefixParts != 0 {
		t.Fatal("discard did not release window accounting")
	}
}

func TestResponsePrefixBoundsIncludeZeroLengthPieces(t *testing.T) {
	p := &plugin{}
	s := &stream{p: p}
	now := time.Now()
	if s.reserveResponsePiece(prefixStreamBytes+1, false, now) != nil || s.reserveResponsePiece(-1, false, now) != nil {
		t.Fatal("invalid piece size accepted")
	}
	if s.reserveResponsePiece(prefixStreamBytes, false, now) == nil || s.reserveResponsePiece(1, false, now) != nil {
		t.Fatal("stream byte limit not enforced")
	}
	for i := 1; i < prefixStreamParts; i++ {
		if s.reserveResponsePiece(0, false, now) == nil {
			t.Fatal("valid zero length piece rejected")
		}
	}
	if s.reserveResponsePiece(0, true, now) != nil {
		t.Fatal("zero length pieces bypassed part limit")
	}
	p.prefixBytes, p.prefixParts = prefixWorkerBytes, prefixWorkerParts
	other := &stream{p: p}
	if other.reserveResponsePiece(0, true, now) != nil {
		t.Fatal("worker cap not shared")
	}
}
