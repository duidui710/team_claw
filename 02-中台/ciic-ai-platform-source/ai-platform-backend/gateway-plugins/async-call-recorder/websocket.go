package main

import "encoding/binary"

// Track framing without decoding or copying application messages. Only a fully
// observed RFC 6455 Close frame counts as the end of an upgraded direction.
type webSocketFrames struct {
	header       [14]byte
	headerBytes  int
	payloadBytes uint64
	closing      bool
	closed       bool
	invalid      bool
}

func (f *webSocketFrames) observe(data []byte, masked bool) {
	for len(data) > 0 && !f.invalid {
		if f.closed {
			f.invalid = true
			return
		}
		if f.payloadBytes > 0 {
			consumed := min(f.payloadBytes, uint64(len(data)))
			f.payloadBytes -= consumed
			data = data[consumed:]
			if f.payloadBytes == 0 && f.closing {
				f.closed = true
			}
			continue
		}
		if f.headerBytes < 2 {
			copied := copy(f.header[f.headerBytes:2], data)
			f.headerBytes += copied
			data = data[copied:]
			if f.headerBytes < 2 {
				return
			}
		}
		width := 2
		lengthCode := f.header[1] & 0x7f
		if lengthCode == 126 {
			width += 2
		} else if lengthCode == 127 {
			width += 8
		}
		if (f.header[1]&0x80 != 0) != masked {
			f.invalid = true
			return
		}
		if masked {
			width += 4
		}
		copied := copy(f.header[f.headerBytes:width], data)
		f.headerBytes += copied
		data = data[copied:]
		if f.headerBytes != width {
			return
		}

		length := uint64(lengthCode)
		switch lengthCode {
		case 126:
			length = uint64(binary.BigEndian.Uint16(f.header[2:4]))
			f.invalid = length < 126
		case 127:
			length = binary.BigEndian.Uint64(f.header[2:10])
			f.invalid = length <= 65535 || length>>63 != 0
		}
		f.closing = f.header[0]&0xf == 8
		if f.closing && (f.header[0] != 0x88 || length > 125 || length == 1) {
			f.invalid = true
			return
		}
		f.payloadBytes = length
		f.headerBytes = 0
		f.closed = f.closing && length == 0
	}
}

func (f webSocketFrames) complete() bool { return f.closed && !f.invalid }
