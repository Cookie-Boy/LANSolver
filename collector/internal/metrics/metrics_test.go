package metrics

import (
	"context"
	"encoding/json"
	"os"
	"testing"
	"time"

	"github.com/shirou/gopsutil/v4/cpu"
)

func TestUnavailableJSON(t *testing.T) {
	b, e := json.Marshal(Measurement{CPU: CPU{Duration: 5000}})
	if e != nil {
		t.Fatal(e)
	}
	var value map[string]any
	json.Unmarshal(b, &value)
	if value["filesystems"] != nil || value["cpu"].(map[string]any)["usagePercent"] != nil {
		t.Fatal(string(b))
	}
	for _, v := range value["memory"].(map[string]any) {
		if v != nil {
			t.Fatal(string(b))
		}
	}
	m := memoryValues(100, 50, 50, true)
	if m.Free != nil || *m.Available != 50 {
		t.Fatal(m)
	}
	m = memoryValues(100, 101, 200, false)
	if m.Available != nil || m.Free != nil {
		t.Fatal(m)
	}
	m = memoryValues(100, 0, 20, false)
	if m.Available == nil || *m.Available != 0 {
		t.Fatal(m)
	}
}

func TestCPUInterval(t *testing.T) {
	a := []cpu.TimesStat{{User: 10, Idle: 10}}
	b := []cpu.TimesStat{{User: 20, Idle: 40}}
	if v := usage(a, b); v == nil || *v != 25 {
		t.Fatal(v)
	}
	if usage(b, a) != nil || usage(nil, b) != nil || usage(a, a) != nil {
		t.Fatal("invalid counters accepted")
	}
}

func TestActualSnapshot(t *testing.T) {
	ctx := context.Background()
	i, e := NodeInfo(ctx)
	if e != nil {
		t.Fatal(e)
	}
	s := NewSampler(ctx)
	time.Sleep(120 * time.Millisecond)
	m, e := s.Collect(ctx)
	if e != nil {
		t.Fatal(e)
	}
	if m.CPU.Duration < 100 || m.ID == "" {
		t.Fatal(m)
	}
	// Проверяем по OpenAPI реально сформированные данные.
	if dir := os.Getenv("LANSOLVER_CONTRACT_OUTPUT"); dir != "" {
		for name, value := range map[string]any{"node-info.json": i, "measurement.json": m} {
			b, e := json.MarshalIndent(value, "", "  ")
			if e != nil {
				t.Fatal(e)
			}
			if e = os.WriteFile(dir+"/"+name, b, 0600); e != nil {
				t.Fatal(e)
			}
		}
	}
}
