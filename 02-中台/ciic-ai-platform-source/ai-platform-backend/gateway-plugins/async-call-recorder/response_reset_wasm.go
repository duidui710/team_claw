//go:build wasm

package main

// proxy_close_stream is the Proxy-Wasm ABI's stream reset. The Go SDK
// exposes only its two TCP variants as public helpers.
//
//go:wasmimport env proxy_close_stream
func proxyCloseHTTPStream(streamType uint32) uint32

func resetHTTPResponse() bool {
	const httpResponseStream = 1
	return proxyCloseHTTPStream(httpResponseStream) == 0
}
