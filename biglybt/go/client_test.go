package biglybt

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestTransport(t *testing.T) {
	token := strings.Repeat("x", 32)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != "POST" || r.Header.Get("Authorization") != "Bearer "+token {
			t.Error("wrong request method or credentials")
		}
		var request struct {
			Key       []byte
			TimeoutMs int
		}
		if err := json.NewDecoder(r.Body).Decode(&request); err != nil || request.TimeoutMs != 2500 {
			t.Error("wrong request or timeout")
		}
		if r.URL.Path == "/v1/ddb.get" && bytes.Equal(request.Key, []byte{0xff, 0}) {
			io.WriteString(w, `{"result":{"values":[{"value":"AP8=","createdMs":5000000000,"version":2}],"timedOut":true,"diversified":false}}`)
			return
		}
		w.WriteHeader(http.StatusForbidden)
		io.WriteString(w, `{"error":{"code":"READ_ONLY","message":"cannot write"}}`)
	}))
	defer server.Close()
	c, err := New(server.Listener.Addr().(*net.TCPAddr).Port, token, 2500*time.Millisecond)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	ctx := context.Background()
	v, err := c.DDBGet(ctx, []byte{0xff, 0}, ReadOptions{})
	if err != nil || !v.TimedOut || len(v.Values) != 1 || v.Values[0].CreatedMS != 5000000000 || !bytes.Equal(v.Values[0].Value, []byte{0, 0xff}) {
		t.Fatalf("expected partial binary result, got %#v, %v", v, err)
	}
	err = c.DDBDelete(ctx, []byte{1})
	var e *Error
	if !errors.As(err, &e) || e.Code != "READ_ONLY" || e.HTTPStatus != 403 {
		t.Fatalf("expected READ_ONLY, got %v", err)
	}
}

func TestValidation(t *testing.T) {
	hash, err := ParseInfoHash(strings.Repeat("Ab", 20))
	if err != nil || hash.String() != strings.Repeat("ab", 20) {
		t.Fatal("infohash round trip failed")
	}
	if _, err := ParseInfoHash("ab"); err == nil {
		t.Fatal("short infohash accepted")
	}
	c, err := New(1, strings.Repeat("a", 32), 0)
	if err != nil {
		t.Fatal(err)
	}
	err = c.DDBPut(context.Background(), []byte{1}, [][]byte{make([]byte, 509), {1}}, false)
	var e *Error
	if !errors.As(err, &e) || e.Code != "INVALID_ARGUMENT" {
		t.Fatalf("expected local validation failure, got %v", err)
	}
}
