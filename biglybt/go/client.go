// Package biglybt connects to a local BiglyBT bridge. A Client can be shared
// by goroutines. Room membership is shared by all clients of the same bridge.
package biglybt

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"strconv"
	"time"
	"unicode/utf8"
)

// Error carries a protocol error. HTTPStatus is zero for a local validation error.
type Error struct {
	Code       string `json:"code"`
	Message    string `json:"message"`
	HTTPStatus int    `json:"-"`
}

func (e *Error) Error() string {
	return "biglybt: " + e.Code + ": " + e.Message
}

func invalid(message string) error { return &Error{Code: "INVALID_ARGUMENT", Message: message} }

// Client addresses only 127.0.0.1. Keep the token private.
type Client struct {
	endpoint string
	token    string
	timeout  time.Duration
	http     *http.Client
}

// New constructs a client with a per-operation timeout of 1..180000 ms.
// Zero selects the 30s default. The HTTP deadline includes 5s for the response.
func New(port int, token string, timeout time.Duration) (*Client, error) {
	if port < 1 || port > 65535 {
		return nil, invalid("port must be between 1 and 65535")
	}
	if len(token) < 32 {
		return nil, invalid("token must contain at least 32 ASCII characters")
	}
	for _, ch := range token {
		if !(ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' ||
			ch >= '0' && ch <= '9' || ch == '_' || ch == '-') {
			return nil, invalid("invalid token character")
		}
	}
	if timeout == 0 {
		timeout = 30 * time.Second
	}
	if timeout < time.Millisecond || timeout > 180*time.Second || timeout%time.Millisecond != 0 {
		return nil, invalid("timeout must be an integer number of milliseconds in 1..180000")
	}
	return &Client{
		endpoint: "http://127.0.0.1:" + strconv.Itoa(port) + "/v1/",
		token:    token,
		timeout:  timeout,
		http: &http.Client{
			Transport:     &http.Transport{IdleConnTimeout: 30 * time.Second},
			Timeout:       timeout + 5*time.Second,
			CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
		},
	}, nil
}

// FromEnv reads BIGLYBT_PORT and BIGLYBT_TOKEN, using the default timeout.
func FromEnv() (*Client, error) {
	port, err := strconv.ParseUint(os.Getenv("BIGLYBT_PORT"), 10, 16)
	if err != nil {
		return nil, invalid("BIGLYBT_PORT must be a decimal TCP port")
	}
	return New(int(port), os.Getenv("BIGLYBT_TOKEN"), 0)
}

// Close releases idle HTTP connections. It does not leave rooms or stop the bridge.
func (c *Client) Close() { c.http.CloseIdleConnections() }

type params map[string]any

func call[T any](ctx context.Context, c *Client, method string, args params) (T, error) {
	var zero T
	// encoding/json silently replaces invalid UTF-8. In room names and tags that
	// would change the key under which the user publishes.
	for field, value := range args {
		switch v := value.(type) {
		case string:
			if !utf8.ValidString(v) {
				return zero, invalid(field + " is not UTF-8")
			}
		case []string:
			for _, s := range v {
				if !utf8.ValidString(s) {
					return zero, invalid(field + " is not UTF-8")
				}
			}
		}
	}
	args["timeoutMs"] = c.timeout.Milliseconds()
	body, err := json.Marshal(args)
	if err != nil {
		return zero, err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.endpoint+method, bytes.NewReader(body))
	if err != nil {
		return zero, err
	}
	req.Header.Set("Authorization", "Bearer "+c.token)
	req.Header.Set("Content-Type", "application/json")
	res, err := c.http.Do(req)
	if err != nil {
		return zero, err
	}
	defer res.Body.Close()
	const max = 16 << 20
	data, err := io.ReadAll(io.LimitReader(res.Body, max+1))
	if err != nil {
		return zero, err
	}
	if len(data) > max {
		return zero, fmt.Errorf("biglybt: oversized response to %s", method)
	}
	var reply struct {
		Result *T     `json:"result"`
		Error  *Error `json:"error"`
	}
	if err := json.Unmarshal(data, &reply); err != nil {
		return zero, fmt.Errorf("biglybt: %s HTTP %d: %w", method, res.StatusCode, err)
	}
	if reply.Error != nil {
		reply.Error.HTTPStatus = res.StatusCode
		return zero, reply.Error
	}
	if res.StatusCode != http.StatusOK || reply.Result == nil {
		return zero, fmt.Errorf("biglybt: invalid response to %s (HTTP %d)", method, res.StatusCode)
	}
	return *reply.Result, nil
}

func (c *Client) change(ctx context.Context, method string, args params) error {
	result, err := call[struct {
		OK bool `json:"ok"`
	}](ctx, c, method, args)
	if err != nil {
		return err
	}
	if !result.OK {
		return fmt.Errorf("biglybt: missing acknowledgement for %s", method)
	}
	return nil
}

type Status struct {
	Mode     string `json:"mode"`
	Ready    bool   `json:"ready"`
	Writable bool   `json:"writable"`
	Nodes    int64  `json:"nodes"`
	Contacts int64  `json:"contacts"`
	Rooms    int64  `json:"rooms"`
}

func (c *Client) Status(ctx context.Context) (Status, error) {
	return call[Status](ctx, c, "status", params{})
}
