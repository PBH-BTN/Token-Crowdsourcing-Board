//! Test driver shared with the other three SDKs. See ../../interop.
use biglybt_sdk::{Client, HistoryOptions, InfoHash, Rating, ReadOptions, Related, Torrent};
use std::{env, time::Duration};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<_> = env::args().skip(1).collect();
    let client = Client::from_env()?;
    let status = client.status()?;
    if args == ["status"] {
        println!("{}", serde_json::to_string(&status)?);
        return Ok(());
    }
    let [action, lang] = args.as_slice() else {
        return Err("expected status, peek <room>, or <action> <writer>".into());
    };
    if action == "peek" {
        println!("{}", serde_json::to_string(&client.peek_chat(lang)?)?);
        return Ok(());
    }
    if !status.ready || !status.writable || !matches!(status.mode.as_str(), "memory" | "loopback") {
        return Err("isolated bridge required".into());
    }
    let i = match lang.as_str() {
        "java" => 1,
        "go" => 2,
        "rust" => 3,
        "cpp" => 4,
        _ => return Err("unknown writer".into()),
    };
    let key = [0xff, 0, i];
    let binary = [0, i, 0xff];
    let source = InfoHash([i; 20]);
    let torrent = Torrent {
        hash: source,
        name: format!("Torrent {lang}"),
    };
    let nick = format!("sdk-{lang}");
    let room = format!("SDK 测试 {lang}");
    let chat_text = format!("你好 {lang}");
    let comment = format!("评论 {lang}");
    let rating = Rating {
        score: i + 1,
        nick: nick.clone(),
        comment: format!("评分 {lang}"),
    };
    let tags = vec!["sdk".to_owned(), lang.to_owned(), "公开".to_owned()];
    let rel = Related {
        hash: InfoHash([i + 16; 20]),
        title: format!("Related {lang}"),
        tags: vec!["demo".to_owned()],
    };
    let data_only = action.ends_with("-data");
    let action = action.strip_suffix("-data").unwrap_or(action);
    if !data_only && matches!(action, "join" | "write" | "read") {
        client.join_chat(&room)?;
        client.join_comments(&torrent)?;
    }
    match action {
        "join" => {}
        "write" => {
            client.ddb_put(&key, &[&binary, lang.as_bytes()], false)?;
            client.put_rating(source, &rating)?;
            client.put_tags(source, &tags, &rel)?;
            if !data_only {
                client.send_chat(&room, &nick, &chat_text)?;
                client.send_comment(&torrent, &nick, &comment)?;
            }
            if status.mode == "memory" {
                assert_eq!(client.ddb_local(&key)?.values.len(), 2, "local DDB");
                assert!(!client.ddb_stats(&key)?.stats.is_empty(), "DDB stats");
            }
        }
        "read" => {
            let values = client.ddb_get(
                &key,
                ReadOptions {
                    exhaustive: true,
                    ..Default::default()
                },
            )?;
            assert!(!values.timed_out, "DDB lookup timeout");
            for expected in [binary.as_slice(), lang.as_bytes()] {
                assert!(
                    values.values.iter().any(|v| v.value == expected),
                    "DDB binary value"
                );
            }
            let ratings = client.get_ratings(source)?;
            assert!(
                !ratings.timed_out && ratings.ratings.contains(&rating),
                "score and review"
            );
            let got = client.get_tags(source)?;
            assert!(!got.timed_out, "tags lookup timeout");
            assert!(tags.iter().all(|tag| got.tags.contains(tag)), "source tags");
            assert!(got.related.contains(&rel), "related torrent");
            if !data_only {
                assert_eq!(client.chat_info(&room)?.room, room);
                let options = HistoryOptions {
                    wait: Duration::from_secs(15),
                    ..Default::default()
                };
                let chat = client.chat_history(&room, options)?;
                let comments = client.comment_history(&torrent, options)?;
                let mine = status.mode == "memory";
                assert!(
                    chat.messages
                        .iter()
                        .any(|m| m.mine == mine && m.nick == nick && m.text == chat_text),
                    "chat"
                );
                assert!(
                    comments
                        .messages
                        .iter()
                        .any(|m| m.mine == mine && m.nick == nick && m.text == comment),
                    "comments"
                );
                let next = client.chat_history(
                    &room,
                    HistoryOptions {
                        after: chat.cursor,
                        limit: 1,
                        ..Default::default()
                    },
                )?;
                assert!(
                    next.messages.is_empty() && next.cursor == chat.cursor,
                    "history cursor"
                );
                if !mine {
                    client.leave_chat(&room)?;
                    client.leave_comments(&torrent)?;
                }
            }
        }
        "cleanup" => {
            client.ddb_delete(&key)?;
            client.delete_rating(source)?;
            client.delete_tags(source)?;
            if !data_only {
                client.leave_chat(&room)?;
                client.leave_comments(&torrent)?;
            }
        }
        _ => return Err("unknown action".into()),
    }
    Ok(())
}
