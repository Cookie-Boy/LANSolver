package runner

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/Cookie-Boy/LANSolver/collector/internal/metrics"
)

type sourceFunc func(context.Context) (metrics.Measurement, error)

func (f sourceFunc) Collect(ctx context.Context) (metrics.Measurement, error) { return f(ctx) }

type senderFunc func(context.Context, metrics.Info, *metrics.Measurement) error

func (f senderFunc) Send(ctx context.Context, i metrics.Info, m *metrics.Measurement) error {
	return f(ctx, i, m)
}

func TestCycleDropsOldSnapshotsAndWaitsFirstInterval(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	start := time.Now()
	count := 0
	sent := 0
	r := Runner{
		Interval: 25 * time.Millisecond,
		Info: func(context.Context) (metrics.Info, error) {
			return metrics.Info{}, nil
		},
		Log: func(string, ...any) {},
	}
	r.NewSource = func(context.Context) Source {
		return sourceFunc(func(context.Context) (metrics.Measurement, error) {
			count++
			return metrics.Measurement{ID: string(rune('a' + count))}, nil
		})
	}
	ids := []string{}
	r.Sender = senderFunc(func(c context.Context, _ metrics.Info, m *metrics.Measurement) error {
		if m == nil {
			return nil
		}
		sent++
		ids = append(ids, m.ID)
		if sent == 1 {
			if time.Since(start) < r.Interval {
				t.Error("sample before full interval")
			}
			<-c.Done()
			return c.Err()
		}
		cancel()
		return nil
	})
	if e := r.Run(ctx); !errors.Is(e, context.Canceled) {
		t.Fatal(e)
	}
	if count != 2 || sent != 2 || ids[0] == ids[1] {
		t.Fatal(count, sent, ids)
	}
}

func TestCollectionErrorsPacedAndCancelable(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Millisecond)
	defer cancel()
	count := 0
	r := Runner{
		Interval: 20 * time.Millisecond,
		Info: func(context.Context) (metrics.Info, error) {
			return metrics.Info{}, nil
		},
		Log: func(string, ...any) {},
		Sender: senderFunc(func(context.Context, metrics.Info, *metrics.Measurement) error {
			return nil
		}),
	}
	r.NewSource = func(context.Context) Source {
		return sourceFunc(func(context.Context) (metrics.Measurement, error) {
			count++
			return metrics.Measurement{}, errors.New("unavailable")
		})
	}
	if e := r.Run(ctx); !errors.Is(e, context.DeadlineExceeded) {
		t.Fatal(e)
	}
	if count < 2 || count > 5 {
		t.Fatal("unpaced collection", count)
	}
}

func TestPermanentErrorStopsCycle(t *testing.T) {
	want := errors.New("HTTP 400")
	r := Runner{
		Interval: time.Second,
		Info: func(context.Context) (metrics.Info, error) {
			return metrics.Info{}, nil
		},
		Sender: senderFunc(func(context.Context, metrics.Info, *metrics.Measurement) error {
			return want
		}),
	}
	if e := r.Run(context.Background()); e != want {
		t.Fatal(e)
	}
}
