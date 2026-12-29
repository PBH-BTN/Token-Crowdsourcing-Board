use crate::{Client, Error, Result};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde::{Deserialize, Deserializer};
use serde_json::json;

fn binary<'de, D: Deserializer<'de>>(d: D) -> std::result::Result<Vec<u8>, D::Error> {
    STANDARD
        .decode(String::deserialize(d)?)
        .map_err(serde::de::Error::custom)
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Value {
    #[serde(deserialize_with = "binary")]
    pub value: Vec<u8>,
    pub created_ms: i64,
    pub version: i64,
}

/// A timeout can still return partial results.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Values {
    pub values: Vec<Value>,
    pub timed_out: bool,
    pub diversified: bool,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Stat {
    pub entries: i64,
    pub size: i64,
    pub reads_per_minute: i64,
    pub diversification: i64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Stats {
    pub stats: Vec<Stat>,
    pub timed_out: bool,
    pub diversified: bool,
}

#[derive(Clone, Copy, Debug, Default)]
pub struct ReadOptions {
    pub exhaustive: bool,
    pub high_priority: bool,
}

fn encode_key(key: &[u8]) -> Result<String> {
    if !(1..=4096).contains(&key.len()) {
        return Err(Error::InvalidArgument("key must be 1..4096 bytes"));
    }
    Ok(STANDARD.encode(key))
}

impl Client {
    /// Accepts raw byte slices. Anonymous publication supports one value.
    pub fn ddb_put(&self, key: &[u8], values: &[&[u8]], anonymous: bool) -> Result<()> {
        if !(1..=64).contains(&values.len()) || (anonymous && values.len() != 1) {
            return Err(Error::InvalidArgument(
                "expected 1..64 values, exactly one for anonymous publishing",
            ));
        }
        let max = if values.len() == 1 { 509 } else { 508 };
        if values.iter().any(|v| v.is_empty() || v.len() > max) {
            return Err(Error::InvalidArgument("invalid DDB value length"));
        }
        let values: Vec<_> = values.iter().map(|v| STANDARD.encode(v)).collect();
        self.change(
            "ddb.put",
            json!({"key":encode_key(key)?,"values":values,"anonymous":anonymous}),
        )
    }
    pub fn ddb_get(&self, key: &[u8], opt: ReadOptions) -> Result<Values> {
        self.call("ddb.get",json!({"key":encode_key(key)?,"exhaustive":opt.exhaustive,"highPriority":opt.high_priority}))
    }
    pub fn ddb_local(&self, key: &[u8]) -> Result<Values> {
        self.call("ddb.local", json!({"key":encode_key(key)?}))
    }
    pub fn ddb_stats(&self, key: &[u8]) -> Result<Stats> {
        self.call("ddb.stats", json!({"key":encode_key(key)?}))
    }
    /// Withdraw values from this publisher.
    pub fn ddb_delete(&self, key: &[u8]) -> Result<()> {
        self.change("ddb.delete", json!({"key":encode_key(key)?}))
    }
}
