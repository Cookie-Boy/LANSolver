package metrics

import (
	"github.com/shirou/gopsutil/v4/disk"
	"golang.org/x/sys/windows"
)

func local(p disk.PartitionStat) bool {
	path, e := windows.UTF16PtrFromString(p.Mountpoint)
	return e == nil && windows.GetDriveType(path) == windows.DRIVE_FIXED
}

func capacity(path string) (*uint64, *uint64, *uint64) {
	p, e := windows.UTF16PtrFromString(path)
	if e != nil {
		return nil, nil, nil
	}
	var available, total, free uint64
	if windows.GetDiskFreeSpaceEx(p, &available, &total, &free) != nil {
		return nil, nil, nil
	}
	// total ограничен квотой и не отражает надёжно ёмкость всего тома.
	if available > free {
		return nil, nil, nil
	}
	return nil, bytes(free, false), bytes(available, false)
}
