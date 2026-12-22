package metrics

import (
	"context"
	"testing"
	"time"

	"github.com/shirou/gopsutil/v4/disk"
)

func TestUnavailableOSCounters(t *testing.T) {
	t.Setenv("HOST_PROC", t.TempDir())
	s := NewSampler(context.Background())
	time.Sleep(110 * time.Millisecond)
	m, err := s.Collect(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if m.CPU.Usage != nil || m.Memory.Total != nil || m.Memory.Available != nil ||
		m.Memory.Free != nil || m.Filesystems != nil {
		t.Fatalf("unavailable counters replaced: %+v", m)
	}
	total, free, available := capacity("/no-such-lanmeter-mount/never")
	if total != nil || free != nil || available != nil {
		t.Fatal("unreadable mount is not null")
	}
}

func TestLocalFilesystemFilter(t *testing.T) {
	for _, p := range []disk.PartitionStat{
		{Device: "tmpfs", Fstype: "tmpfs"},
		{Device: "server:/share", Fstype: "nfs4"},
		{Device: "/dev/loop0", Fstype: "squashfs"},
	} {
		if local(p) {
			t.Fatal("nonpersistent/local filesystem accepted", p)
		}
	}
	if !local(disk.PartitionStat{Device: "/dev/nonexistent-test-device", Fstype: "ext4"}) {
		t.Fatal("ext4 rejected")
	}
}

func TestLocalZFS(t *testing.T) {
	if !local(disk.PartitionStat{Device: "pool/data", Fstype: "zfs"}) {
		t.Fatal("local ZFS dataset rejected")
	}
}
