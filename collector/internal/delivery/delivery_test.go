package delivery

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"reflect"
	"sync/atomic"
	"testing"
	"time"

	"github.com/Cookie-Boy/LANSolver/collector/internal/metrics"
)

func quiet(string, ...any) {}

func snapshot() *metrics.Measurement {
	return &metrics.Measurement{
		ID:  "88e5b7ad-9a9f-45cb-bcda-ef0dd03d784b",
		At:  "2026-12-18T00:00:00.000Z",
		CPU: metrics.CPU{Duration: 5000},
	}
}

func receipt(w http.ResponseWriter, m *metrics.Measurement) {
	json.NewEncoder(w).Encode(map[string]string{"measurementId": m.ID, "receivedAt": "2026-12-18T00:00:00Z"})
}

func TestRetry404AndChangedInfo(t *testing.T) {
	m := snapshot()
	var methods, bodies []string
	posts := 0
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		b, _ := io.ReadAll(r.Body)
		methods = append(methods, r.Method)
		if r.Header.Get("Content-Type") != "application/json" {
			t.Error("content type")
		}
		if r.Method == "PUT" {
			w.Write([]byte(`{}`))
			return
		}
		bodies = append(bodies, string(b))
		posts++
		switch posts {
		case 1:
			w.WriteHeader(503)
		case 2:
			w.WriteHeader(404)
		default:
			receipt(w, m)
		}
	}))
	defer s.Close()
	c := New(s.URL, "node", quiet)
	c.RetryDelay = time.Millisecond
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	info := metrics.Info{Hostname: "first"}
	if e := c.Send(ctx, info, m); e != nil {
		t.Fatal(e)
	}
	if !reflect.DeepEqual(methods, []string{"PUT", "POST", "POST", "PUT", "POST"}) {
		t.Fatal(methods)
	}
	for _, b := range bodies {
		if b != bodies[0] {
			t.Fatal("snapshot changed on retry")
		}
	}
	info.Hostname = "renamed"
	if e := c.Send(ctx, info, m); e != nil {
		t.Fatal(e)
	}
	if methods[len(methods)-2] != "PUT" {
		t.Fatal("info not refreshed")
	}
}

func TestPermanentErrors(t *testing.T) {
	for _, method := range []string{"PUT", "POST"} {
		for _, status := range []int{400, 401, 403, 409, 413, 415, 429, 302} {
			t.Run(method+http.StatusText(status), func(t *testing.T) {
				count := 0
				s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
					count++
					if r.Method == method {
						w.WriteHeader(status)
					}
				}))
				defer s.Close()
				c := New(s.URL, "node", quiet)
				ctx, cancel := context.WithTimeout(context.Background(), time.Second)
				defer cancel()
				if e := c.Send(ctx, metrics.Info{}, snapshot()); e == nil {
					t.Fatal("accepted permanent error")
				}
				want := 1
				if method == "POST" {
					want = 2
				}
				if count != want {
					t.Fatal("retried permanent error", count)
				}
			})
		}
	}
}

func TestCancelInFlight(t *testing.T) {
	started := make(chan struct{})
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		io.Copy(io.Discard, r.Body)
		close(started)
		<-r.Context().Done()
	}))
	defer s.Close()
	c := New(s.URL, "node", quiet)
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- c.Send(ctx, metrics.Info{}, snapshot()) }()
	<-started
	cancel()
	select {
	case e := <-done:
		if e == nil {
			t.Fatal("no cancel error")
		}
	case <-time.After(time.Second):
		t.Fatal("cancellation hung")
	}
}

func TestBoundedOutageAndRecovery(t *testing.T) {
	var fail atomic.Bool
	fail.Store(true)
	var calls atomic.Int32
	m := snapshot()
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		if fail.Load() {
			w.WriteHeader(500)
			return
		}
		if r.Method == "POST" {
			receipt(w, m)
		}
	}))
	defer s.Close()
	c := New(s.URL, "node", quiet)
	c.RetryDelay = 20 * time.Millisecond
	ctx, cancel := context.WithTimeout(context.Background(), 55*time.Millisecond)
	defer cancel()
	if e := c.Send(ctx, metrics.Info{}, m); e != context.DeadlineExceeded {
		t.Fatal(e)
	}
	if calls.Load() > 4 {
		t.Fatal("busy retry", calls.Load())
	}
	fail.Store(false)
	ctx2, cancel2 := context.WithTimeout(context.Background(), time.Second)
	defer cancel2()
	if e := c.Send(ctx2, metrics.Info{}, m); e != nil {
		t.Fatal(e)
	}
}

func TestWrongReceiptIsNotSuccess(t *testing.T) {
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == "POST" {
			w.Write([]byte(`{"measurementId":"wrong","receivedAt":"bad"}`))
		}
	}))
	defer s.Close()
	c := New(s.URL, "node", quiet)
	c.RetryDelay = time.Millisecond
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Millisecond)
	defer cancel()
	if e := c.Send(ctx, metrics.Info{}, snapshot()); e != context.DeadlineExceeded {
		t.Fatal(e)
	}
}
