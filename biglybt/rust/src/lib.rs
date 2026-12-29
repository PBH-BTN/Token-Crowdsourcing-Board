//! Typed blocking client for the local BiglyBT bridge.
//!
//! Clones share an HTTP connection pool. Room subscriptions belong to the
//! bridge and are released explicitly with `leave_chat` or `leave_comments`.
mod chat;
mod content;
mod ddb;

pub use chat::*;
pub use content::*;
pub use ddb::*;

use serde::{de::DeserializeOwned, Deserialize, Serialize};
use serde_json::{json, Value as Json};
use std::{env, io::Read, time::Duration};

pub type Result<T> = std::result::Result<T, Error>;

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("invalid argument: {0}")]
    InvalidArgument(&'static str),
    #[error("HTTP {status} {code}: {message}")]
    Bridge {
        status: u16,
        code: String,
        message: String,
    },
    #[error("transport: {0}")]
    Transport(#[from] ureq::Transport),
    #[error("read response: {0}")]
    Io(#[from] std::io::Error),
    #[error("JSON: {0}")]
    Json(#[from] serde_json::Error),
    #[error("protocol: {0}")]
    Protocol(&'static str),
}

#[derive(Debug, Serialize, Deserialize)]
pub struct Status {
    pub mode: String,
    pub ready: bool,
    pub writable: bool,
    pub nodes: i64,
    pub contacts: i64,
    pub rooms: i64,
}

#[derive(Deserialize)]
struct BridgeError {
    code: String,
    message: String,
}

#[derive(Deserialize)]
struct Reply<T> {
    result: Option<T>,
    error: Option<BridgeError>,
}

fn decode<T: DeserializeOwned>(status: u16, body: &[u8]) -> Result<T> {
    let reply: Reply<T> = serde_json::from_slice(body)?;
    if let Some(e) = reply.error {
        return Err(Error::Bridge {
            status,
            code: e.code,
            message: e.message,
        });
    }
    if status != 200 {
        return Err(Error::Protocol("expected HTTP 200"));
    }
    reply.result.ok_or(Error::Protocol("missing result"))
}

#[derive(Clone)]
pub struct Client {
    agent: ureq::Agent,
    endpoint: String,
    authorization: String,
    timeout: Duration,
}

impl Client {
    /// Connect to 127.0.0.1 with the default 30s operation timeout.
    pub fn new(port: u16, token: &str) -> Result<Self> {
        Self::with_timeout(port, token, Duration::from_secs(30))
    }

    /// The operation timeout is 1..180000ms. HTTP gets five more seconds.
    pub fn with_timeout(port: u16, token: &str, timeout: Duration) -> Result<Self> {
        if port == 0 {
            return Err(Error::InvalidArgument("invalid TCP port"));
        }
        if token.len() < 32
            || !token
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
        {
            return Err(Error::InvalidArgument("invalid bridge token"));
        }
        if !(1..=180000).contains(&timeout.as_millis()) || timeout.subsec_nanos() % 1_000_000 != 0 {
            return Err(Error::InvalidArgument(
                "timeout must be an integer number of milliseconds in 1..180000",
            ));
        }
        Ok(Self {
            agent: ureq::AgentBuilder::new()
                .try_proxy_from_env(false)
                .redirects(0)
                .timeout(timeout + Duration::from_secs(5))
                .build(),
            endpoint: format!("http://127.0.0.1:{port}/v1"),
            authorization: format!("Bearer {token}"),
            timeout,
        })
    }

    pub fn from_env() -> Result<Self> {
        let port = env::var("BIGLYBT_PORT")
            .ok()
            .and_then(|v| v.parse().ok())
            .ok_or(Error::InvalidArgument(
                "expected a TCP port in BIGLYBT_PORT",
            ))?;
        let token = env::var("BIGLYBT_TOKEN")
            .map_err(|_| Error::InvalidArgument("missing BIGLYBT_TOKEN"))?;
        Self::new(port, &token)
    }

    fn call<T: DeserializeOwned>(&self, method: &str, mut args: Json) -> Result<T> {
        args["timeoutMs"] = json!(self.timeout.as_millis());
        let request = self
            .agent
            .post(&format!("{}/{method}", self.endpoint))
            .set("Authorization", &self.authorization)
            .set("Content-Type", "application/json");
        let response = match request.send_bytes(&serde_json::to_vec(&args)?) {
            Ok(r) | Err(ureq::Error::Status(_, r)) => r,
            Err(ureq::Error::Transport(e)) => return Err(e.into()),
        };
        let status = response.status();
        const MAX: usize = 16 << 20;
        let mut body = Vec::new();
        response
            .into_reader()
            .take(MAX as u64 + 1)
            .read_to_end(&mut body)?;
        if body.len() > MAX {
            return Err(Error::Protocol("oversized response"));
        }
        decode(status, &body)
    }

    fn change(&self, method: &str, args: Json) -> Result<()> {
        #[derive(Deserialize)]
        struct Ack {
            ok: bool,
        }
        if !self.call::<Ack>(method, args)?.ok {
            return Err(Error::Protocol("missing acknowledgement"));
        }
        Ok(())
    }

    pub fn status(&self) -> Result<Status> {
        self.call("status", json!({}))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn partial_results_and_bridge_errors() {
        let reply: Values = decode(200,br#"{"result":{"values":[{"value":"AP8=","createdMs":5000000000,"version":2}],"timedOut":true,"diversified":false}}"#).unwrap();
        assert!(reply.timed_out);
        assert_eq!(reply.values[0].created_ms, 5_000_000_000);
        assert_eq!(reply.values[0].value, [0, 255]);
        let err = decode::<Status>(
            403,
            br#"{"error":{"code":"READ_ONLY","message":"cannot write"}}"#,
        )
        .unwrap_err();
        assert!(matches!(err,Error::Bridge{status:403,code,..} if code=="READ_ONLY"));
    }

    #[test]
    fn typed_hash_and_validation() {
        let hash: InfoHash = "Ab".repeat(20).parse().unwrap();
        assert_eq!(json!(hash), "ab".repeat(20));
        assert!("ab".parse::<InfoHash>().is_err());
        let client = Client::new(1, &"x".repeat(32)).unwrap();
        assert!(matches!(
            client.ddb_put(b"k", &[&[0; 509], b"v"], false),
            Err(Error::InvalidArgument(_))
        ));
    }
}
