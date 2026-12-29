// Command interop exercises the typed SDK. Only status and peek can target
// a live bridge. See ../../../interop for the cross-language test sequence.
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"log"
	"os"
	"slices"
	"strings"
	"time"

	bt "github.com/PBH-BTN/Token-Crowdsourcing-Board/biglybt/go"
)

func check(err error) {
	if err != nil {
		log.Fatal(err)
	}
}
func must[T any](value T, err error) T {
	check(err)
	return value
}
func require(ok bool, what string) {
	if !ok {
		log.Fatal("failed check: " + what)
	}
}

func main() {
	ctx := context.Background()
	c := must(bt.FromEnv())
	defer c.Close()
	status := must(c.Status(ctx))
	if len(os.Args) == 2 && os.Args[1] == "status" {
		check(json.NewEncoder(os.Stdout).Encode(status))
		return
	}
	require(len(os.Args) == 3, "expected status, peek <room>, or <action> <writer>")
	action, lang := os.Args[1], os.Args[2]
	if action == "peek" {
		check(json.NewEncoder(os.Stdout).Encode(must(c.PeekChat(ctx, lang))))
		return
	}
	require(status.Ready && status.Writable && (status.Mode == "memory" || status.Mode == "loopback"), "isolated bridge required")
	i := slices.Index([]string{"java", "go", "rust", "cpp"}, lang) + 1
	require(i > 0, "unknown writer")
	var source, target bt.InfoHash
	for j := range source {
		source[j] = byte(i)
		target[j] = byte(16 + i)
	}
	key := []byte{0xff, 0, byte(i)}
	binary := []byte{0, byte(i), 0xff}
	nick, room := "sdk-"+lang, "SDK 测试 "+lang
	torrent := bt.Torrent{Hash: source, Name: "Torrent " + lang}
	rating := bt.Rating{Score: i + 1, Nick: nick, Comment: "评分 " + lang}
	tags := []string{"sdk", lang, "公开"}
	rel := bt.Related{Hash: target, Title: "Related " + lang, Tags: []string{"demo"}}
	dataOnly := strings.HasSuffix(action, "-data")
	action = strings.TrimSuffix(action, "-data")
	require(slices.Contains([]string{"join", "write", "read", "cleanup"}, action), "unknown action")
	if !dataOnly && action != "cleanup" {
		must(c.JoinChat(ctx, room))
		must(c.JoinComments(ctx, torrent))
	}
	switch action {
	case "write":
		check(c.DDBPut(ctx, key, [][]byte{binary, []byte(lang)}, false))
		check(c.PutRating(ctx, source, rating))
		check(c.PutTags(ctx, source, tags, rel))
		if !dataOnly {
			check(c.SendChat(ctx, room, nick, "你好 "+lang))
			check(c.SendComment(ctx, torrent, nick, "评论 "+lang))
		}
		if status.Mode == "memory" {
			require(len(must(c.DDBLocal(ctx, key)).Values) == 2, "local DDB")
			require(len(must(c.DDBStats(ctx, key)).Stats) > 0, "DDB stats")
		}
	case "read":
		values := must(c.DDBGet(ctx, key, bt.ReadOptions{Exhaustive: true}))
		require(!values.TimedOut, "DDB lookup timeout")
		for _, want := range [][]byte{binary, []byte(lang)} {
			require(slices.ContainsFunc(values.Values, func(v bt.Value) bool { return bytes.Equal(v.Value, want) }), "DDB binary value")
		}
		ratings := must(c.GetRatings(ctx, source))
		require(!ratings.TimedOut && slices.Contains(ratings.Ratings, rating), "score and review")
		got := must(c.GetTags(ctx, source))
		require(!got.TimedOut, "tags lookup timeout")
		for _, tag := range tags {
			require(slices.Contains(got.Tags, tag), "tag "+tag)
		}
		require(slices.ContainsFunc(got.Related, func(r bt.Related) bool {
			return r.Hash == target && r.Title == rel.Title && slices.Contains(r.Tags, "demo")
		}), "related torrent")
		if !dataOnly {
			require(must(c.ChatInfo(ctx, room)).Room == room, "room name")
			options := bt.HistoryOptions{Wait: 15 * time.Second}
			chat := must(c.ChatHistory(ctx, room, options))
			comments := must(c.CommentHistory(ctx, torrent, options))
			mine := status.Mode == "memory"
			require(slices.ContainsFunc(chat.Messages, func(m bt.Message) bool {
				return m.Mine == mine && m.Nick == nick && m.Text == "你好 "+lang
			}), "chat")
			require(slices.ContainsFunc(comments.Messages, func(m bt.Message) bool {
				return m.Mine == mine && m.Nick == nick && m.Text == "评论 "+lang
			}), "comments")
			next := must(c.ChatHistory(ctx, room, bt.HistoryOptions{After: chat.Cursor, Limit: 1}))
			require(len(next.Messages) == 0 && next.Cursor == chat.Cursor, "history cursor")
			if !mine {
				check(c.LeaveChat(ctx, room))
				check(c.LeaveComments(ctx, torrent))
			}
		}
	case "cleanup":
		check(c.DDBDelete(ctx, key))
		check(c.DeleteRating(ctx, source))
		check(c.DeleteTags(ctx, source))
		if !dataOnly {
			check(c.LeaveChat(ctx, room))
			check(c.LeaveComments(ctx, torrent))
		}
	}
}
