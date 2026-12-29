use crate::{Client, Error, InfoHash, Result};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value as Json};
use std::time::Duration;

#[derive(Debug, Serialize, Deserialize)]
pub struct Room {
    pub room: String,
    pub available: bool,
    pub nodes: i64,
    pub participants: i64,
    pub messages: i64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Message {
    pub sequence: i64,
    pub id: String,
    pub nick: String,
    pub text: String,
    pub time_ms: i64,
    pub mine: bool,
}

#[derive(Debug, Deserialize)]
pub struct History {
    pub messages: Vec<Message>,
    pub cursor: i64,
}

/// Pass a previous History.cursor as 'after'. Reset it after rejoining.
#[derive(Clone, Copy, Debug)]
pub struct HistoryOptions {
    pub after: i64,
    pub limit: u16,
    pub wait: Duration,
}
impl Default for HistoryOptions {
    fn default() -> Self {
        Self {
            after: 0,
            limit: 100,
            wait: Duration::ZERO,
        }
    }
}

/// 'name' is the original torrent name used in its discussion key.
#[derive(Clone, Debug)]
pub struct Torrent {
    pub hash: InfoHash,
    pub name: String,
}

impl Client {
    fn history(&self, method: &str, mut args: Json, opt: HistoryOptions) -> Result<History> {
        if opt.after < 0
            || !(1..=512).contains(&opt.limit)
            || opt.wait > self.timeout
            || opt.wait.subsec_nanos() % 1_000_000 != 0
        {
            return Err(Error::InvalidArgument(
                "invalid history cursor, page size or wait duration",
            ));
        }
        args["after"] = json!(opt.after);
        args["limit"] = json!(opt.limit);
        args["waitMs"] = json!(opt.wait.as_millis());
        self.call(method, args)
    }
    /// Inspect without subscribing or announcing presence.
    pub fn peek_chat(&self, room: &str) -> Result<Room> {
        self.call("chat.peek", json!({"room":room}))
    }
    pub fn join_chat(&self, room: &str) -> Result<Room> {
        self.call("chat.join", json!({"room":room}))
    }
    pub fn chat_info(&self, room: &str) -> Result<Room> {
        self.call("chat.info", json!({"room":room}))
    }
    pub fn send_chat(&self, room: &str, nick: &str, text: &str) -> Result<()> {
        self.change("chat.send", json!({"room":room,"nick":nick,"text":text}))
    }
    pub fn chat_history(&self, room: &str, opt: HistoryOptions) -> Result<History> {
        self.history("chat.history", json!({"room":room}), opt)
    }
    pub fn leave_chat(&self, room: &str) -> Result<()> {
        self.change("chat.leave", json!({"room":room}))
    }
    pub fn peek_comments(&self, t: &Torrent) -> Result<Room> {
        self.call("comments.peek", json!({"hash":t.hash,"name":t.name}))
    }
    pub fn join_comments(&self, t: &Torrent) -> Result<Room> {
        self.call("comments.join", json!({"hash":t.hash,"name":t.name}))
    }
    pub fn send_comment(&self, t: &Torrent, nick: &str, text: &str) -> Result<()> {
        self.change(
            "comments.send",
            json!({"hash":t.hash,"name":t.name,"nick":nick,"text":text}),
        )
    }
    pub fn comment_history(&self, t: &Torrent, opt: HistoryOptions) -> Result<History> {
        self.history(
            "comments.history",
            json!({"hash":t.hash,"name":t.name}),
            opt,
        )
    }
    pub fn leave_comments(&self, t: &Torrent) -> Result<()> {
        self.change("comments.leave", json!({"hash":t.hash,"name":t.name}))
    }
}
