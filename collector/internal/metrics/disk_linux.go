package metrics

import (
	"os"
	"path/filepath"
	"strings"

	"github.com/shirou/gopsutil/v4/disk"
	"golang.org/x/sys/unix"
)

func local(p disk.PartitionStat) bool {
	if !strings.HasPrefix(p.Device, "/dev/") && p.Fstype != "zfs" {
		return false
	}
	switch p.Fstype {
	case "ext2", "ext3", "ext4", "xfs", "btrfs", "zfs", "f2fs", "ntfs", "ntfs3", "vfat", "exfat", "fuseblk",
		"bcachefs", "jfs", "reiserfs", "reiser4", "nilfs2", "hfs", "hfsplus", "ufs", "ocfs2", "gfs2":
	default:
		return false
	}
	dev, e := filepath.EvalSymlinks(p.Device)
	if e == nil {
		path, e := filepath.EvalSymlinks("/sys/class/block/" + filepath.Base(dev))
		if e == nil {
			if strings.Contains(path, "/usb") {
				return false
			}
			for strings.HasPrefix(path, "/sys/") {
				if b, e := os.ReadFile(filepath.Join(path, "removable")); e == nil && strings.TrimSpace(string(b)) == "1" {
					return false
				}
				path = filepath.Dir(path)
			}
		}
	}
	return true
}

func capacity(path string) (*uint64, *uint64, *uint64) {
	var s unix.Statfs_t
	if unix.Statfs(path, &s) != nil || s.Bsize <= 0 {
		return nil, nil, nil
	}
	block := uint64(s.Bsize)
	if s.Blocks > 9007199254740991/block {
		return nil, nil, nil
	}
	total, free, available := s.Blocks*block, s.Bfree*block, s.Bavail*block
	if total == 0 || free > total || available > free {
		return bytes(total, true), nil, nil
	}
	return bytes(total, true), bytes(free, false), bytes(available, false)
}
