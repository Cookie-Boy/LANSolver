package runner

import (
	"context"
	"errors"
	"time"

	"github.com/Cookie-Boy/LANSolver/collector/internal/metrics"
)

type Source interface {
	Collect(context.Context) (metrics.Measurement, error)
}

type Sender interface {
	Send(context.Context, metrics.Info, *metrics.Measurement) error
}

type Runner struct {
	Interval  time.Duration
	Info      func(context.Context) (metrics.Info, error)
	NewSource func(context.Context) Source
	Sender    Sender
	Log       func(string, ...any)
}

func wait(ctx context.Context, until time.Time) error {
	timer := time.NewTimer(time.Until(until))
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}

func (r Runner) send(ctx context.Context, until time.Time, info metrics.Info, m *metrics.Measurement) error {
	child, cancel := context.WithDeadline(ctx, until)
	defer cancel()
	err := r.Sender.Send(child, info, m)
	if ctx.Err() != nil {
		return ctx.Err()
	}
	if errors.Is(err, context.DeadlineExceeded) {
		r.Log("окно отправки истекло; снимок отброшен, очереди нет")
		return nil
	}
	return err
}

func (r Runner) Run(ctx context.Context) error {
	info, err := r.Info(ctx)
	if err != nil {
		return err
	}
	if err = r.send(ctx, time.Now().Add(r.Interval), info, nil); err != nil {
		return err
	}
	source := r.NewSource(ctx)
	next := time.Now().Add(r.Interval)
	for {
		if err = wait(ctx, next); err != nil {
			return err
		}
		m, e := source.Collect(ctx)
		next = time.Now().Add(r.Interval)
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if e != nil {
			r.Log("снимок пропущен: %v", e)
			continue
		}
		info, err = r.Info(ctx)
		if err != nil {
			return err
		}
		if err = r.send(ctx, next, info, &m); err != nil {
			return err
		}
	}
}
