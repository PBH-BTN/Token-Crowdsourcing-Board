package biglybt

import "context"

type Value struct {
	Value     []byte `json:"value"`
	CreatedMS int64  `json:"createdMs"`
	Version   int64  `json:"version"`
}

// Values can contain partial results when TimedOut is true.
type Values struct {
	Values      []Value `json:"values"`
	TimedOut    bool    `json:"timedOut"`
	Diversified bool    `json:"diversified"`
}

type Stat struct {
	Entries         int64 `json:"entries"`
	Size            int64 `json:"size"`
	ReadsPerMinute  int64 `json:"readsPerMinute"`
	Diversification int64 `json:"diversification"`
}

type Stats struct {
	Stats       []Stat `json:"stats"`
	TimedOut    bool   `json:"timedOut"`
	Diversified bool   `json:"diversified"`
}

type ReadOptions struct {
	Exhaustive   bool
	HighPriority bool
}

func checkKey(key []byte) error {
	if len(key) == 0 || len(key) > 4096 {
		return invalid("key must be 1..4096 bytes")
	}
	return nil
}

// DDBPut publishes a single byte string or a multivalue record.
func (c *Client) DDBPut(ctx context.Context, key []byte, values [][]byte, anonymous bool) error {
	if err := checkKey(key); err != nil {
		return err
	}
	if len(values) < 1 || len(values) > 64 || (anonymous && len(values) != 1) {
		return invalid("expected 1..64 values, exactly one for anonymous publishing")
	}
	max := 509
	if len(values) > 1 {
		max = 508
	}
	for _, value := range values {
		if len(value) == 0 || len(value) > max {
			return invalid("invalid DDB value length")
		}
	}
	return c.change(ctx, "ddb.put", params{"key": key, "values": values, "anonymous": anonymous})
}

func (c *Client) DDBGet(ctx context.Context, key []byte, opt ReadOptions) (Values, error) {
	if err := checkKey(key); err != nil {
		return Values{}, err
	}
	return call[Values](ctx, c, "ddb.get", params{"key": key, "exhaustive": opt.Exhaustive, "highPriority": opt.HighPriority})
}

func (c *Client) DDBLocal(ctx context.Context, key []byte) (Values, error) {
	if err := checkKey(key); err != nil {
		return Values{}, err
	}
	return call[Values](ctx, c, "ddb.local", params{"key": key})
}

func (c *Client) DDBStats(ctx context.Context, key []byte) (Stats, error) {
	if err := checkKey(key); err != nil {
		return Stats{}, err
	}
	return call[Stats](ctx, c, "ddb.stats", params{"key": key})
}

// DDBDelete withdraws the local publisher's values.
func (c *Client) DDBDelete(ctx context.Context, key []byte) error {
	if err := checkKey(key); err != nil {
		return err
	}
	return c.change(ctx, "ddb.delete", params{"key": key})
}
