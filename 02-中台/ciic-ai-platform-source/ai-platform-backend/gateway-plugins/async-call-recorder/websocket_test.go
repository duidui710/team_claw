package main

import "testing"

func TestWebSocketCloseAcrossCaptureChunks(t *testing.T) {
	var frames webSocketFrames
	data := []byte{0x82, 0x83, 1, 2, 3, 4, 0x88, 0, 0x88, 0x88, 0x82, 5, 6, 7, 8, 6, 0xee}
	for _, octet := range data[:len(data)-1] {
		frames.observe([]byte{octet}, true)
		if frames.complete() {
			t.Fatal("a split or incomplete frame ended the capture")
		}
	}
	frames.observe(data[len(data)-1:], true)
	if !frames.complete() {
		t.Fatal("complete masked close frame was missed")
	}
}

func TestWebSocketTruncatedOrMalformedCloseStaysIncomplete(t *testing.T) {
	for _, data := range [][]byte{{0x88, 2, 0x03}, {0x08, 0}, {0x88, 1, 0}, {0x88, 0, 0x81, 0}} {
		var frames webSocketFrames
		frames.observe(data, false)
		if frames.complete() {
			t.Fatalf("closed malformed or truncated capture: %x", data)
		}
	}
	var complete webSocketFrames
	complete.observe([]byte{0x88, 2, 0x03, 0xe8}, false)
	if !complete.complete() {
		t.Fatal("complete server close frame was missed")
	}
}
