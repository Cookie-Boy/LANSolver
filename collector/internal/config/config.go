package config

import (
	"fmt"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// Validate проверяет параметры запуска сборщика.
func Validate(server string, interval time.Duration) error {
	u, err := url.Parse(server)
	if err != nil || u.Scheme != "http" || u.Hostname() == "" || u.User != nil ||
		(u.Path != "" && u.Path != "/") || u.RawQuery != "" || u.ForceQuery || u.Fragment != "" || u.Opaque != "" {
		return fmt.Errorf("--server должен быть HTTP-адресом сервера без пути, учётных данных, query и fragment")
	}
	if strings.HasSuffix(u.Host, ":") {
		return fmt.Errorf("--server содержит пустой порт")
	}
	if port := u.Port(); port != "" {
		number, err := strconv.Atoi(port)
		if err != nil || number < 1 || number > 65535 {
			return fmt.Errorf("порт --server должен быть от 1 до 65535")
		}
	}
	if interval < 5*time.Second || interval > 5*time.Minute {
		return fmt.Errorf("--interval должен быть от 5s до 5m")
	}
	return nil
}
