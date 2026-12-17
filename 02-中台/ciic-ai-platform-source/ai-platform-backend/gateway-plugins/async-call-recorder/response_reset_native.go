//go:build !wasm

package main

// Native Go tests have no Envoy stream. Live ABI behavior is exercised by the
// separate stock-Higress integration probe, not by the SDK emulator.
func resetHTTPResponse() bool { return false }
