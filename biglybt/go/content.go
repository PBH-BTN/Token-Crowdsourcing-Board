package biglybt

import (
	"context"
	"encoding/hex"
)

// InfoHash is the raw v1 torrent hash. JSON uses its 40-character hex form.
type InfoHash [20]byte

func ParseInfoHash(s string) (InfoHash, error) {
	var h InfoHash
	if len(s) != hex.EncodedLen(len(h)) {
		return h, invalid("expected a 40-character infohash")
	}
	if _, err := hex.Decode(h[:], []byte(s)); err != nil {
		return InfoHash{}, invalid("expected a hexadecimal infohash")
	}
	return h, nil
}
func (h InfoHash) String() string               { return hex.EncodeToString(h[:]) }
func (h InfoHash) MarshalText() ([]byte, error) { return []byte(h.String()), nil }
func (h *InfoHash) UnmarshalText(b []byte) error {
	hash, err := ParseInfoHash(string(b))
	if err == nil {
		*h = hash
	}
	return err
}

// Rating.Comment is attached to a score, distinct from the torrent discussion.
type Rating struct {
	Score   int    `json:"score"`
	Nick    string `json:"nick"`
	Comment string `json:"comment"`
}
type Ratings struct {
	Ratings  []Rating `json:"ratings"`
	Average  float64  `json:"average"`
	TimedOut bool     `json:"timedOut"`
}

func (c *Client) PutRating(ctx context.Context, h InfoHash, r Rating) error {
	if r.Score < 1 || r.Score > 5 {
		return invalid("score must be in 1..5")
	}
	return c.change(ctx, "rating.put", params{"hash": h, "score": r.Score, "nick": r.Nick, "comment": r.Comment})
}
func (c *Client) GetRatings(ctx context.Context, h InfoHash) (Ratings, error) {
	return call[Ratings](ctx, c, "rating.get", params{"hash": h})
}
func (c *Client) DeleteRating(ctx context.Context, h InfoHash) error {
	return c.change(ctx, "rating.delete", params{"hash": h})
}

type Related struct {
	Hash  InfoHash `json:"hash"`
	Title string   `json:"title"`
	Tags  []string `json:"tags"`
}
type Tags struct {
	Tags     []string  `json:"tags"`
	Related  []Related `json:"related"`
	TimedOut bool      `json:"timedOut"`
}

// PutTags publishes an RCM association from h to another torrent.
func (c *Client) PutTags(ctx context.Context, h InfoHash, tags []string, related Related) error {
	if h == related.Hash {
		return invalid("related hash must differ")
	}
	if tags == nil {
		tags = []string{}
	}
	args := params{"hash": h, "tags": tags, "relatedHash": related.Hash, "relatedTitle": related.Title}
	if related.Tags != nil {
		args["relatedTags"] = related.Tags
	}
	return c.change(ctx, "tags.put", args)
}
func (c *Client) GetTags(ctx context.Context, h InfoHash) (Tags, error) {
	return call[Tags](ctx, c, "tags.get", params{"hash": h})
}
func (c *Client) DeleteTags(ctx context.Context, h InfoHash) error {
	return c.change(ctx, "tags.delete", params{"hash": h})
}
