package metrics

import (
	"context"
	"fmt"
	"math"
	"os"
	"runtime"
	"sort"
	"time"

	"github.com/Cookie-Boy/LANSolver/collector/internal/identity"
	"github.com/shirou/gopsutil/v4/cpu"
	"github.com/shirou/gopsutil/v4/disk"
	"github.com/shirou/gopsutil/v4/host"
	"github.com/shirou/gopsutil/v4/mem"
)

const Version = "0.2.0"

type Info struct {
	Hostname         string  `json:"hostname"`
	OS               string  `json:"os"`
	OSVersion        *string `json:"osVersion"`
	Architecture     string  `json:"architecture"`
	LogicalCPUCount  *int    `json:"logicalCpuCount"`
	CollectorVersion string  `json:"collectorVersion"`
}

type CPU struct {
	Usage    *float64 `json:"usagePercent"`
	Duration int64    `json:"sampleDurationMs"`
}

type Memory struct {
	Total     *uint64 `json:"totalBytes"`
	Available *uint64 `json:"availableBytes"`
	Free      *uint64 `json:"freeBytes"`
}

type Filesystem struct {
	Mount     string  `json:"mountPoint"`
	Device    *string `json:"device"`
	Type      *string `json:"fsType"`
	Total     *uint64 `json:"totalBytes"`
	Free      *uint64 `json:"freeBytes"`
	Available *uint64 `json:"availableBytes"`
}

type Measurement struct {
	ID          string       `json:"measurementId"`
	At          string       `json:"measuredAt"`
	CPU         CPU          `json:"cpu"`
	Memory      Memory       `json:"memory"`
	Filesystems []Filesystem `json:"filesystems"`
}

func Timestamp(t time.Time) string { return t.UTC().Format("2006-01-02T15:04:05.000Z") }

func NodeInfo(ctx context.Context) (Info, error) {
	name, err := os.Hostname()
	if err != nil {
		return Info{}, err
	}
	if name == "" || len(name) > 255 {
		return Info{}, fmt.Errorf("недопустимое имя узла")
	}
	i := Info{Hostname: name, OS: runtime.GOOS, Architecture: runtime.GOARCH, CollectorVersion: Version}
	p, _, v, err := host.PlatformInformationWithContext(ctx)
	if err == nil {
		s := p + " " + v
		if len(s) <= 255 {
			i.OSVersion = &s
		}
	}
	n, err := cpu.CountsWithContext(ctx, true)
	if err == nil && n > 0 && n <= 65536 {
		i.LogicalCPUCount = &n
	}
	return i, nil
}

func bytes(v uint64, positive bool) *uint64 {
	if v > 9007199254740991 || (positive && v == 0) {
		return nil
	}
	return &v
}

func memoryValues(total, available, free uint64, windows bool) Memory {
	m := Memory{Total: bytes(total, true), Available: bytes(available, false)}
	if !windows {
		m.Free = bytes(free, false)
	}
	if total == 0 || available > total {
		m.Available = nil
	}
	if free > total {
		m.Free = nil
	}
	return m
}

type Sampler struct {
	previous []cpu.TimesStat
	at       time.Time
}

func NewSampler(ctx context.Context) *Sampler {
	t, err := cpu.TimesWithContext(ctx, false)
	if err != nil {
		t = nil
	}
	return &Sampler{previous: t, at: time.Now()}
}

func usage(a, b []cpu.TimesStat) *float64 {
	if len(a) != 1 || len(b) != 1 {
		return nil
	}
	total := func(t cpu.TimesStat) float64 {
		irq := t.Irq
		if runtime.GOOS == "windows" {
			// В Windows System уже включает IRQ.
			irq = 0
		}
		return t.User + t.System + t.Nice + t.Idle + t.Iowait + irq + t.Softirq + t.Steal
	}
	d := total(b[0]) - total(a[0])
	idle := b[0].Idle + b[0].Iowait - a[0].Idle - a[0].Iowait
	if d <= 0 || idle < 0 || idle > d {
		return nil
	}
	v := 100 * (d - idle) / d
	if math.IsNaN(v) || math.IsInf(v, 0) {
		return nil
	}
	return &v
}

func (s *Sampler) Collect(ctx context.Context) (Measurement, error) {
	t, err := cpu.TimesWithContext(ctx, false)
	now := time.Now()
	duration := now.Sub(s.at).Milliseconds()
	m := Measurement{At: Timestamp(now), CPU: CPU{Duration: duration}}
	if err == nil {
		m.CPU.Usage = usage(s.previous, t)
	}
	if err != nil {
		t = nil
	}
	s.previous = t
	s.at = now
	if duration < 100 || duration > 600000 {
		return m, fmt.Errorf("CPU-интервал вне контракта: %d ms", duration)
	}
	m.ID, err = identity.New()
	if err != nil {
		return m, err
	}
	if v, e := mem.VirtualMemoryWithContext(ctx); e == nil {
		m.Memory = memoryValues(v.Total, v.Available, v.Free, runtime.GOOS == "windows")
	}
	parts, e := disk.PartitionsWithContext(ctx, false)
	if e == nil {
		m.Filesystems = make([]Filesystem, 0)
		seen := map[string]bool{}
		for _, p := range parts {
			if seen[p.Mountpoint] || !local(p) {
				continue
			}
			seen[p.Mountpoint] = true
			f := Filesystem{Mount: p.Mountpoint, Device: &p.Device, Type: &p.Fstype}
			f.Total, f.Free, f.Available = capacity(p.Mountpoint)
			m.Filesystems = append(m.Filesystems, f)
		}
		sort.Slice(m.Filesystems, func(i, j int) bool {
			return m.Filesystems[i].Mount < m.Filesystems[j].Mount
		})
		if len(m.Filesystems) > 128 {
			return m, fmt.Errorf("больше 128 локальных файловых систем")
		}
	}
	return m, nil
}
