package main

import "testing"

func TestExactFieldUsesOnlyOneTopLevelString(t *testing.T) {
	for _, sample := range []struct {
		body string
		want string
		ok   bool
	}{
		{`{"model":"model-a","messages":[{"model":"model-b"}]}`, "model-a", true},
		{`{"m\u006fdel":"模型A"}`, "模型A", true},
		{`{"model":"model-a","m\u006fdel":"model-b"}`, "", false},
		{`{"nested":{"model":"model-a"}}`, "", false},
		{`{"model":42}`, "", false},
		{`{"model":null}`, "", false},
		{`{"model":"model-a"} {}`, "", false},
	} {
		got, ok := exactField([]byte(sample.body), "model")
		if got.value != sample.want || ok != sample.ok {
			t.Fatalf("exactField(%s) = %q, %t", sample.body, got.value, ok)
		}
	}
}

func TestReplaceOnlyBoundModelToken(t *testing.T) {
	body := []byte(` { "messages":[{"model":"nested"}], "m\u006fdel" : "public\u002dmodel" , "temperature":0.2 } `)
	match, ok := exactField(body, "model")
	if !ok || match.value != "public-model" {
		t.Fatal("expected to match the decoded model value")
	}
	want := ` { "messages":[{"model":"nested"}], "m\u006fdel" : "upstream/model" , "temperature":0.2 } `
	if got := string(replaceField(body, match, "upstream/model")); got != want {
		t.Fatalf("rewrite = %s, want %s", got, want)
	}
}
