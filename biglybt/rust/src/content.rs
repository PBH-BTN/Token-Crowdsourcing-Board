use crate::{Client, Error, Result};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::{fmt, str::FromStr};

/// Twenty raw infohash bytes. Parses and formats as a 40-digit hex string.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(transparent)]
pub struct InfoHash(#[serde(with = "hex")] pub [u8; 20]);

impl FromStr for InfoHash {
    type Err = Error;
    fn from_str(s: &str) -> Result<Self> {
        let mut hash = [0; 20];
        hex::decode_to_slice(s, &mut hash)
            .map_err(|_| Error::InvalidArgument("expected 40 hex characters"))?;
        Ok(Self(hash))
    }
}
impl fmt::Display for InfoHash {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&hex::encode(self.0))
    }
}

/// A rating review is separate from a torrent discussion.
#[derive(Clone, Debug, PartialEq, Eq, Deserialize)]
pub struct Rating {
    pub score: u8,
    pub nick: String,
    pub comment: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Ratings {
    pub ratings: Vec<Rating>,
    pub average: f64,
    pub timed_out: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize)]
pub struct Related {
    pub hash: InfoHash,
    pub title: String,
    pub tags: Vec<String>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Tags {
    pub tags: Vec<String>,
    pub related: Vec<Related>,
    pub timed_out: bool,
}

impl Client {
    pub fn put_rating(&self, h: InfoHash, r: &Rating) -> Result<()> {
        if !(1..=5).contains(&r.score) {
            return Err(Error::InvalidArgument("score must be 1..5"));
        }
        self.change(
            "rating.put",
            json!({"hash":h,"score":r.score,"nick":r.nick,"comment":r.comment}),
        )
    }
    pub fn get_ratings(&self, h: InfoHash) -> Result<Ratings> {
        self.call("rating.get", json!({"hash":h}))
    }
    pub fn delete_rating(&self, h: InfoHash) -> Result<()> {
        self.change("rating.delete", json!({"hash":h}))
    }
    /// Publish an RCM association from h to another torrent.
    pub fn put_tags(&self, h: InfoHash, tags: &[String], related: &Related) -> Result<()> {
        if h == related.hash {
            return Err(Error::InvalidArgument("related hash must differ"));
        }
        self.change("tags.put",json!({"hash":h,"tags":tags,"relatedHash":related.hash,"relatedTitle":related.title,"relatedTags":related.tags}))
    }
    pub fn get_tags(&self, h: InfoHash) -> Result<Tags> {
        self.call("tags.get", json!({"hash":h}))
    }
    pub fn delete_tags(&self, h: InfoHash) -> Result<()> {
        self.change("tags.delete", json!({"hash":h}))
    }
}
