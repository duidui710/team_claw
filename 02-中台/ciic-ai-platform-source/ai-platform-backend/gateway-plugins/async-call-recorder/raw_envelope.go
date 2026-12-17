package main

import (
	"encoding/json"
	"strconv"
	"unicode/utf8"
)

// appendPacketMetadata keeps the existing JSON header and binary payload wire
// format. Raw body packets use the fixed schema here instead of walking a
// reflected envelope on the Envoy worker. Control packets retain the generic
// encoder: their optional facts are infrequent and may evolve independently.
func appendPacketMetadata(dst []byte, m envelope) ([]byte, error) {
	if m.Type != "RAW_PART" || m.LocalReplyNoUpstream || m.McpResponseSession != "" || m.UpstreamCluster != "" ||
		m.ResponseCodeDetails != "" || m.UpstreamAttempts != nil || m.DurationMs != nil || m.FirstBodyMs != nil ||
		m.Status != "" || m.ResponseCacheStatus != "" {
		v, err := json.Marshal(m)
		return append(dst, v...), err
	}
	dst = append(dst, '{')
	dst = packetString(dst, `"type":`, m.Type)
	dst = packetString(dst, `,"callId":`, m.Call)
	dst = packetString(dst, `,"interfaceId":`, m.Interface)
	dst = packetString(dst, `,"startedAt":`, m.Started)
	dst = packetOptional(dst, `,"captureViews":`, m.CaptureViews)
	dst = packetOptional(dst, `,"source":`, m.Source)
	dst = packetOptional(dst, `,"userId":`, m.User)
	dst = packetOptional(dst, `,"applicationId":`, m.App)
	dst = packetOptional(dst, `,"capabilityId":`, m.Capability)
	dst = packetOptional(dst, `,"revisionId":`, m.Revision)
	dst = packetOptional(dst, `,"routeRevisionId":`, m.RouteRevision)
	dst = packetOptional(dst, `,"sessionId":`, m.Session)
	dst = packetOptional(dst, `,"location":`, m.Location)
	dst = packetOptional(dst, `,"mediaType":`, m.Media)
	dst = packetInt(dst, `,"size":`, m.Size)
	dst = packetInt(dst, `,"sequence":`, m.Sequence)
	dst = packetInt(dst, `,"requestChunks":`, m.RequestChunks)
	dst = packetInt(dst, `,"responseChunks":`, m.ResponseChunks)
	dst = packetInt(dst, `,"requestBytes":`, m.RequestBytes)
	dst = packetInt(dst, `,"responseBytes":`, m.ResponseBytes)
	if m.CaptureViews != "" {
		dst = packetInt(dst, `,"requestUpstreamChunks":`, m.RequestUpstreamChunks)
		dst = packetInt(dst, `,"responseUpstreamChunks":`, m.ResponseUpstreamChunks)
		dst = packetInt(dst, `,"requestUpstreamBytes":`, m.RequestUpstreamBytes)
		dst = packetInt(dst, `,"responseUpstreamBytes":`, m.ResponseUpstreamBytes)
	}
	dst = strconv.AppendBool(append(dst, `,"gap":`...), m.Gap)
	if m.HTTP != 0 {
		dst = packetInt(dst, `,"httpStatus":`, m.HTTP)
	}
	if m.ResponseChunkMs != nil {
		dst = strconv.AppendInt(append(dst, `,"responseChunkMs":`...), *m.ResponseChunkMs, 10)
	}
	if m.DurableCapture {
		dst = append(dst, `,"durableCapture":true`...)
	}
	if m.UpstreamCaptureExpected {
		dst = append(dst, `,"upstreamCaptureExpected":true`...)
	}
	if m.RequestContextExpected {
		dst = append(dst, `,"requestContextExpected":true`...)
	}
	return append(dst, '}'), nil
}

func packetString(dst []byte, key, value string) []byte {
	dst = append(dst, key...)
	// IDs and most media types are safe ASCII. Keep encoding/json as the
	// authority for any escaping, including invalid UTF-8 replacement.
	for i := 0; i < len(value); i++ {
		if ch := value[i]; ch < 0x20 || ch >= utf8.RuneSelf || ch == '"' || ch == '\\' || ch == '<' || ch == '>' || ch == '&' {
			raw, _ := json.Marshal(value)
			return append(dst, raw...)
		}
	}
	dst = append(dst, '"')
	dst = append(dst, value...)
	return append(dst, '"')
}

func packetOptional(dst []byte, key, value string) []byte {
	if value != "" {
		return packetString(dst, key, value)
	}
	return dst
}

func packetInt(dst []byte, key string, value int) []byte {
	return strconv.AppendInt(append(dst, key...), int64(value), 10)
}
