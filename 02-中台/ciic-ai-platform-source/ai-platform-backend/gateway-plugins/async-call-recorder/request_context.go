package main

import (
	"encoding/json"
	"strings"
	"unicode/utf8"
)

type originalRequest struct {
	Version   int    `json:"version"`
	Method    string `json:"method"`
	Scheme    string `json:"scheme"`
	Authority string `json:"authority"`
	Target    string `json:"target"`
	URL       string `json:"url"`
}

func requestContext(method, scheme, authority, target string) ([]byte, bool) {
	if method != "GET" || (scheme != "http" && scheme != "https") || len(authority) == 0 || len(authority) > 512 || len(target) > 32768 || !strings.HasPrefix(target, "/") || strings.ContainsAny(authority+target, "\r\n\x00") || !utf8.ValidString(authority+target) {
		return nil, false
	}
	raw, err := json.Marshal(originalRequest{1, method, scheme, authority, target, scheme + "://" + authority + target})
	return raw, err == nil && len(raw) <= 65536
}
