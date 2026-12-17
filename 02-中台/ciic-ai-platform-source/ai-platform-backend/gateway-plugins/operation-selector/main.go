package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"mime/multipart"
	"net/url"
	"strings"

	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm"
	"github.com/higress-group/proxy-wasm-go-sdk/proxywasm/types"
	"github.com/higress-group/wasm-go/pkg/wrapper"
)

const (
	selectorHeader = "x-platform-operation"
	maxBodyBytes   = 16 * 1024 * 1024
)

type selector struct {
	Field  string `json:"field"`
	Source string `json:"source"`
}

func (s *selector) UnmarshalJSON(data []byte) error {
	if len(data) > 0 && data[0] == '"' {
		return json.Unmarshal(data, &s.Field)
	}
	type plain selector
	return json.Unmarshal(data, (*plain)(s))
}

type config struct {
	Dispatch      map[string]map[string]selector `json:"dispatch"`
	Field         string                         `json:"field"`
	Value         string                         `json:"value"`
	Source        string                         `json:"source"`
	UpstreamModel string                         `json:"upstreamModel"`
}

func main() {}

func init() {
	wrapper.SetCtx("platform-operation-selector", wrapper.ParseRawConfig(parse),
		wrapper.ProcessRequestHeaders(requestHeaders), wrapper.ProcessRequestBody(requestBody))
}

func parse(raw []byte, out *config) error {
	var c config
	if err := json.Unmarshal(raw, &c); err != nil {
		return err
	}
	if (len(c.Dispatch) > 0) == (c.Field != "" && c.Value != "") {
		return errors.New("invalid operation selector")
	}
	if c.UpstreamModel != "" && (len(c.Dispatch) != 0 || c.Field != "model" || c.Source != "" || len(c.UpstreamModel) > 128) {
		return errors.New("invalid upstream model mapping")
	}
	if !validSource(c.Source) {
		return errors.New("invalid operation selector source")
	}
	for _, methods := range c.Dispatch {
		for _, sel := range methods {
			if sel.Field == "" || !validSource(sel.Source) {
				return errors.New("invalid operation selector binding")
			}
		}
	}
	*out = c
	return nil
}

func reject() types.Action {
	_ = proxywasm.SendHttpResponseWithDetail(400, "platform.operation.invalid_request",
		[][2]string{{"content-type", "application/json"}, {"cache-control", "no-store"}},
		[]byte(`{"error":{"code":"INVALID_OPERATION_SELECTOR"}}`), -1)
	return types.ActionPause
}

func validSource(source string) bool {
	return source == "" || source == "QUERY" || source == "MULTIPART"
}

func requestHeaders(ctx wrapper.HttpContext, c config) types.Action {
	sel := selector{Field: c.Field, Source: c.Source}
	path, _ := proxywasm.GetHttpRequestHeader(":path")
	route, query, _ := strings.Cut(path, "?")
	if sel.Field == "" {
		method, _ := proxywasm.GetHttpRequestHeader(":method")
		sel = c.Dispatch[route][method]
		if sel.Field == "" {
			ctx.DontReadRequestBody()
			return types.ActionContinue
		}
		if err := proxywasm.RemoveHttpRequestHeader(selectorHeader); err != nil && !errors.Is(err, types.ErrorStatusNotFound) {
			return reject()
		}
	}
	if sel.Source == "QUERY" {
		ctx.DontReadRequestBody()
		value, ok := queryField(query, sel.Field)
		return applySelection(c, value, ok)
	}
	contentType, _ := proxywasm.GetHttpRequestHeader("content-type")
	media, params, _ := mime.ParseMediaType(contentType)
	if !ctx.HasRequestBody() || ctx.IsWebsocket() {
		return reject()
	}
	if sel.Source == "MULTIPART" {
		boundary := params["boundary"]
		if media != "multipart/form-data" || len(boundary) == 0 || len(boundary) > 70 {
			return reject()
		}
		ctx.SetContext("boundary", boundary)
	} else if ctx.IsBinaryRequestBody() ||
		(media != "application/json" && !strings.HasSuffix(media, "+json")) {
		return reject()
	}
	ctx.SetContext("field", sel.Field)
	ctx.SetRequestBodyBufferLimit(maxBodyBytes)
	return types.HeaderStopIteration
}

type jsonField struct {
	value      string
	start, end int
}

func exactField(body []byte, field string) (jsonField, bool) {
	if len(body) > maxBodyBytes || !json.Valid(body) {
		return jsonField{}, false
	}
	decoder := json.NewDecoder(bytes.NewReader(body))
	token, err := decoder.Token()
	if err != nil || token != json.Delim('{') {
		return jsonField{}, false
	}
	var match jsonField
	found := false
	for decoder.More() {
		key, err := decoder.Token()
		if err != nil {
			return jsonField{}, false
		}
		var item json.RawMessage
		if decoder.Decode(&item) != nil {
			return jsonField{}, false
		}
		if key != field {
			continue
		}
		if found || json.Unmarshal(item, &match.value) != nil || match.value == "" {
			return jsonField{}, false
		}
		match.end = int(decoder.InputOffset())
		match.start = match.end - len(item)
		found = true
	}
	return match, found
}

func queryField(query, field string) (string, bool) {
	values, err := url.ParseQuery(query)
	if err != nil || len(values[field]) != 1 || values[field][0] == "" {
		return "", false
	}
	return values[field][0], true
}

func multipartField(body []byte, boundary, field string) (string, bool) {
	if len(body) > maxBodyBytes {
		return "", false
	}
	reader := multipart.NewReader(bytes.NewReader(body), boundary)
	var value string
	found := false
	for {
		part, err := reader.NextRawPart()
		if err == io.EOF {
			return value, found
		}
		if err != nil {
			return "", false
		}
		if part.FormName() != field {
			continue
		}
		if found || part.FileName() != "" || len(part.Header.Values("Content-Disposition")) != 1 {
			return "", false
		}
		raw, err := io.ReadAll(io.LimitReader(part, 129))
		if err != nil || len(raw) == 0 || len(raw) > 128 {
			return "", false
		}
		found, value = true, string(raw)
	}
}

func requestBody(ctx wrapper.HttpContext, c config, body []byte) types.Action {
	field, ok := ctx.GetContext("field").(string)
	if !ok {
		return reject()
	}
	if boundary, multipart := ctx.GetContext("boundary").(string); multipart {
		value, ok := multipartField(body, boundary, field)
		return applySelection(c, value, ok)
	}
	match, ok := exactField(body, field)
	if c.UpstreamModel == "" {
		return applySelection(c, match.value, ok)
	}
	if !ok || match.value != c.Value {
		return reject()
	}
	if proxywasm.ReplaceHttpRequestBody(replaceField(body, match, c.UpstreamModel)) != nil {
		return rejectMapping()
	}
	if err := proxywasm.RemoveHttpRequestHeader("content-length"); err != nil && !errors.Is(err, types.ErrorStatusNotFound) {
		return rejectMapping()
	}
	return types.ActionContinue
}

func replaceField(body []byte, match jsonField, replacement string) []byte {
	encoded, _ := json.Marshal(replacement)
	output := make([]byte, 0, len(body)+len(encoded)-(match.end-match.start))
	output = append(output, body[:match.start]...)
	output = append(output, encoded...)
	return append(output, body[match.end:]...)
}

func rejectMapping() types.Action {
	_ = proxywasm.SendHttpResponseWithDetail(503, "platform.operation.model_mapping_failed",
		[][2]string{{"content-type", "application/json"}, {"cache-control", "no-store"}},
		[]byte(`{"error":{"code":"UPSTREAM_MODEL_MAPPING_FAILED"}}`), -1)
	return types.ActionPause
}

func applySelection(c config, value string, ok bool) types.Action {
	if !ok {
		return reject()
	}
	if c.Field != "" {
		if value != c.Value {
			return reject()
		}
		return types.ActionContinue
	}
	digest := sha256.Sum256([]byte(value))
	if proxywasm.ReplaceHttpRequestHeader(selectorHeader, hex.EncodeToString(digest[:])) != nil {
		return reject()
	}
	return types.ActionContinue
}
