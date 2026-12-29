package biglybt

import (
	"context"
	"time"
)

type Room struct {
	Room         string `json:"room"`
	Available    bool   `json:"available"`
	Nodes        int64  `json:"nodes"`
	Participants int64  `json:"participants"`
	Messages     int64  `json:"messages"`
}

type Message struct {
	Sequence int64  `json:"sequence"`
	ID       string `json:"id"`
	Nick     string `json:"nick"`
	Text     string `json:"text"`
	TimeMS   int64  `json:"timeMs"`
	Mine     bool   `json:"mine"`
}

type History struct {
	Messages []Message `json:"messages"`
	Cursor   int64     `json:"cursor"`
}

// HistoryOptions selects a page of messages. Pass a previous Cursor as After.
// Zero values select the first page of 100 messages without waiting.
type HistoryOptions struct {
	After int64
	Limit int
	Wait  time.Duration
}

func (c *Client) history(ctx context.Context, method string, args params, opt HistoryOptions) (History, error) {
	if opt.After < 0 || opt.Limit < 0 || opt.Limit > 512 || opt.Wait < 0 || opt.Wait > c.timeout || opt.Wait%time.Millisecond != 0 {
		return History{}, invalid("invalid history cursor, page size or wait duration")
	}
	args["after"] = opt.After
	if opt.Limit > 0 {
		args["limit"] = opt.Limit
	}
	args["waitMs"] = opt.Wait.Milliseconds()
	return call[History](ctx, c, method, args)
}

// PeekChat inspects the room without subscribing or announcing a presence.
func (c *Client) PeekChat(ctx context.Context, room string) (Room, error) {
	return call[Room](ctx, c, "chat.peek", params{"room": room})
}
func (c *Client) JoinChat(ctx context.Context, room string) (Room, error) {
	return call[Room](ctx, c, "chat.join", params{"room": room})
}
func (c *Client) ChatInfo(ctx context.Context, room string) (Room, error) {
	return call[Room](ctx, c, "chat.info", params{"room": room})
}
func (c *Client) SendChat(ctx context.Context, room, nick, text string) error {
	return c.change(ctx, "chat.send", params{"room": room, "nick": nick, "text": text})
}
func (c *Client) ChatHistory(ctx context.Context, room string, opt HistoryOptions) (History, error) {
	return c.history(ctx, "chat.history", params{"room": room}, opt)
}
func (c *Client) LeaveChat(ctx context.Context, room string) error {
	return c.change(ctx, "chat.leave", params{"room": room})
}

// Torrent uses the original torrent name to locate its public discussion.
type Torrent struct {
	Hash InfoHash
	Name string
}

func (c *Client) PeekComments(ctx context.Context, t Torrent) (Room, error) {
	return call[Room](ctx, c, "comments.peek", params{"hash": t.Hash, "name": t.Name})
}
func (c *Client) JoinComments(ctx context.Context, t Torrent) (Room, error) {
	return call[Room](ctx, c, "comments.join", params{"hash": t.Hash, "name": t.Name})
}
func (c *Client) SendComment(ctx context.Context, t Torrent, nick, text string) error {
	return c.change(ctx, "comments.send", params{"hash": t.Hash, "name": t.Name, "nick": nick, "text": text})
}
func (c *Client) CommentHistory(ctx context.Context, t Torrent, opt HistoryOptions) (History, error) {
	return c.history(ctx, "comments.history", params{"hash": t.Hash, "name": t.Name}, opt)
}
func (c *Client) LeaveComments(ctx context.Context, t Torrent) error {
	return c.change(ctx, "comments.leave", params{"hash": t.Hash, "name": t.Name})
}
