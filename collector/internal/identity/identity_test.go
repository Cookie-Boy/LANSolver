package identity

import (
	"os"
	"path/filepath"
	"runtime"
	"sync"
	"testing"
)

func TestPersistentConcurrentCreation(t *testing.T) {
	path := filepath.Join(t.TempDir(), "nested", "node-id")
	var wg sync.WaitGroup
	ids := make(chan string, 16)
	for range 16 {
		wg.Go(func() {
			id, e := Load(path)
			if e != nil {
				t.Error(e)
				return
			}
			ids <- id
		})
	}
	wg.Wait()
	close(ids)
	first := ""
	for id := range ids {
		if first == "" {
			first = id
		}
		if id != first || !valid.MatchString(id) {
			t.Fatal(id, first)
		}
	}
	b, e := os.ReadFile(path)
	if e != nil || string(b) != first+"\n" {
		t.Fatal(string(b), e)
	}
	id, e := Load(path)
	if e != nil || id != first {
		t.Fatal(id, e)
	}
	stat, _ := os.Stat(path)
	if runtime.GOOS != "windows" && stat.Mode().Perm()&0022 != 0 {
		t.Fatal("writable by others")
	}
}

func TestNeverReplaceBadFile(t *testing.T) {
	for _, content := range []string{"", "bad\n", "12345678-1234-1234-1234-123456789012\n"} {
		p := filepath.Join(t.TempDir(), "node-id")
		os.WriteFile(p, []byte(content), 0600)
		if _, e := Load(p); e == nil {
			t.Fatal("accepted corrupt UUID")
		}
		b, _ := os.ReadFile(p)
		if string(b) != content {
			t.Fatal("replaced identity")
		}
	}
	p := t.TempDir()
	if _, e := Load(p); e == nil {
		t.Fatal("accepted directory")
	}
	p = filepath.Join(t.TempDir(), "file")
	os.WriteFile(p, []byte("x"), 0600)
	if _, e := Load(filepath.Join(p, "id")); e == nil {
		t.Fatal("accepted invalid parent")
	}
}
