// This isolated host-call probe is not a recorder and must never be deployed.
package main

import (
	"bytes"

	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
)

type vm struct{ types.DefaultVMContext }
type plugin struct{ types.DefaultPluginContext }
type part struct {
	data     []byte
	end, ack bool
}
type stream struct {
	types.DefaultHttpContext
	pending []*part
	failed  bool
}

func main()                                             {}
func init()                                             { proxywasm.SetVMContext(&vm{}) }
func (*vm) NewPluginContext(uint32) types.PluginContext { return &plugin{} }
func (*plugin) NewHttpContext(uint32) types.HttpContext { return &stream{} }

func (s *stream) abort() {
	if !s.failed {
		s.failed = true
		_ = proxywasm.SendHttpResponse(503, nil, nil, -1)
	}
}

func (s *stream) OnHttpResponseBody(size int, end bool) types.Action {
	if s.failed {
		return types.DataStopIterationNoBuffer
	}
	var body []byte
	if size != 0 {
		var err error
		body, err = proxywasm.GetHttpResponseBody(0, size)
		if err != nil {
			s.abort()
			return types.DataStopIterationNoBuffer
		}
	}
	p := &part{data: bytes.Clone(body), end: end}
	s.pending = append(s.pending, p)
	_, err := proxywasm.DispatchHttpCall("probe-ack", [][2]string{{":method", "POST"}, {":path", "/ack"}, {":authority", "fixture"}}, p.data, nil, 3000, func(_, _, _ int) {
		headers, err := proxywasm.GetHttpCallResponseHeaders()
		if err != nil || !acked(headers) {
			s.abort()
			return
		}
		p.ack = true
		for !s.failed && len(s.pending) != 0 && s.pending[0].ack {
			head := s.pending[0]
			s.pending[0] = nil
			s.pending = s.pending[1:]
			if err := proxywasm.InjectEncodedDataToFilterChain(head.data, head.end); err != nil {
				proxywasm.LogError("fixture_inject_failed")
				s.abort()
			}
		}
	})
	if err != nil {
		s.abort()
	}
	return types.DataStopIterationNoBuffer
}

func acked(headers [][2]string) bool {
	for _, pair := range headers {
		if pair[0] == ":status" && pair[1] == "202" {
			return true
		}
	}
	return false
}
