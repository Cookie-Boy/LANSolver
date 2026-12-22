// Пакет delivery отправляет неизменный снимок с ограниченным временем повторов.
package delivery

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"regexp"
	"strings"
	"time"

	"github.com/Cookie-Boy/LANSolver/collector/internal/metrics"
)

type Client struct {
	Base, NodeID string
	HTTP         *http.Client
	Log          func(string, ...any)
	registered   []byte
	RetryDelay   time.Duration
}

func New(base, id string, log func(string, ...any)) *Client {
	return &Client{
		Base:   strings.TrimRight(base, "/"),
		NodeID: id,
		HTTP: &http.Client{
			Timeout: 5 * time.Second,
			CheckRedirect: func(*http.Request, []*http.Request) error {
				return http.ErrUseLastResponse
			},
		},
		Log:        log,
		RetryDelay: time.Second,
	}
}

type permanent struct{ error }

func (c *Client) request(ctx context.Context, method, path string, body []byte, id string) (int, error) {
	req, e := http.NewRequestWithContext(ctx, method, c.Base+"/api/v1/nodes/"+c.NodeID+path, bytes.NewReader(body))
	if e != nil {
		return 0, permanent{e}
	}
	req.Header.Set("Content-Type", "application/json")
	res, e := c.HTTP.Do(req)
	if e != nil {
		return 0, e
	}
	defer res.Body.Close()
	b, e := io.ReadAll(io.LimitReader(res.Body, 262145))
	if e != nil {
		return res.StatusCode, e
	}
	status := res.StatusCode
	if (method == "PUT" && status == 200) || (method == "POST" && (status == 200 || status == 201)) {
		if method == "POST" {
			var receipt struct {
				ID string `json:"measurementId"`
				At string `json:"receivedAt"`
			}
			if e = json.Unmarshal(b, &receipt); e != nil {
				return status, fmt.Errorf("некорректное подтверждение: %w", e)
			}
			_, e := time.Parse(time.RFC3339Nano, receipt.At)
			if receipt.ID != id || e != nil ||
				!regexp.MustCompile(`^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,3})?Z$`).MatchString(receipt.At) {
				return status, fmt.Errorf("подтверждение не соответствует снимку/времени")
			}
		}
		return status, nil
	}
	e = fmt.Errorf("%s: HTTP %d: %.512s", method, status, b)
	if status >= 500 && status <= 599 {
		return status, e
	}
	if method == "POST" && status == 404 {
		return status, e
	}
	return status, permanent{e}
}

// Send повторяет до истечения ctx: тайм-аут отбрасывает снимок, постоянная HTTP-ошибка останавливает сборщик.
// nil measurement означает только регистрацию; 404 сбрасывает её перед отложенным повтором.
func (c *Client) Send(ctx context.Context, info metrics.Info, m *metrics.Measurement) error {
	data, e := json.Marshal(info)
	if e != nil {
		return permanent{e}
	}
	var payload []byte
	id := ""
	if m != nil {
		payload, e = json.Marshal(m)
		id = m.ID
		if e != nil {
			return permanent{e}
		}
		if len(payload) > 262144 {
			return permanent{fmt.Errorf("снимок больше 256 KiB")}
		}
	}
	for {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if !bytes.Equal(data, c.registered) {
			_, e = c.request(ctx, "PUT", "", data, "")
			if e == nil {
				c.registered = append([]byte(nil), data...)
				c.Log("узел зарегистрирован: %s", c.NodeID)
			}
		} else {
			e = nil
		}
		if e == nil && m != nil {
			var status int
			status, e = c.request(ctx, "POST", "/measurements", payload, id)
			if status == 404 {
				c.registered = nil
			}
			if e == nil {
				c.Log("снимок принят: measurementId=%s measuredAt=%s", id, m.At)
			}
		}
		if e == nil {
			return nil
		}
		if _, ok := e.(permanent); ok {
			return e
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		c.Log("временная ошибка отправки: %v", e)
		timer := time.NewTimer(c.RetryDelay)
		select {
		case <-ctx.Done():
			timer.Stop()
			return ctx.Err()
		case <-timer.C:
		}
	}
}
