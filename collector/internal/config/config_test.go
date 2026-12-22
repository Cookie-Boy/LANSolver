package config

import (
	"testing"
	"time"
)

func TestValidate(t *testing.T) {
	for _, server := range []string{"http://192.168.1.10:8080", "http://localhost:8080/", "http://[::1]:8080"} {
		if err := Validate(server, 10*time.Second); err != nil {
			t.Errorf("%s: %v", server, err)
		}
	}
	for _, server := range []string{
		"", "localhost:8080", "https://localhost", "http://user:pass@localhost",
		"http://localhost/api", "http://localhost?x=1", "http://localhost/#x",
		"http://localhost?", "http://localhost:", "http://localhost:0", "http://localhost:65536",
	} {
		if Validate(server, 10*time.Second) == nil {
			t.Errorf("accepted invalid address %q", server)
		}
	}
	for _, interval := range []time.Duration{0, 4 * time.Second, 301 * time.Second} {
		if Validate("http://localhost", interval) == nil {
			t.Errorf("accepted interval %v", interval)
		}
	}
}
