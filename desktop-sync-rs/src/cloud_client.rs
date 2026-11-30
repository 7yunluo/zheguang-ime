// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::sync::{Arc, OnceLock};
use std::time::Duration;

use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use reqwest::{redirect::Policy, Client, Response};
use serde_json::{json, Value};
use tokio::sync::Notify;
use url::Url;

use crate::error::{Result, SyncError};

const USER_AGENT: &str = "ZheGuangSync";
const MAX_BACKUP_BYTES: usize = 64 * 1024 * 1024;

#[derive(Debug, Clone)]
pub enum CloudConditionalDownload {
    NotModified,
    NotFound,
    Hit { bytes: Vec<u8>, sha256: String },
}

#[derive(Debug, Clone)]
#[allow(dead_code)]
pub struct CloudBackup {
    pub id: String,
    pub slot: String,
    pub name: String,
    pub created_at: i64,
    pub updated_at: i64,
    pub size: i64,
    pub sha256: String,
}

fn shared_http_client() -> &'static Client {
    static CLIENT: OnceLock<Client> = OnceLock::new();
    CLIENT.get_or_init(|| {
        Client::builder()
            .connect_timeout(Duration::from_secs(20))
            .redirect(Policy::none())
            .user_agent(USER_AGENT)
            .build()
            .expect("HTTP client init failed")
    })
}

pub fn is_private_host_cloud(host: &str) -> bool {
    let value = host.trim().to_ascii_lowercase();
    if value.is_empty() {
        return false;
    }
    if value == "localhost" || value == "::1" || value == "[::1]" {
        return true;
    }
    let parts: Vec<&str> = value.split('.').collect();
    if parts.len() != 4 {
        return false;
    }
    let mut nums = [0u8; 4];
    for (i, p) in parts.iter().enumerate() {
        let Ok(n) = p.parse::<u8>() else {
            return false;
        };
        nums[i] = n;
    }
    nums[0] == 10
        || (nums[0] == 172 && (16..=31).contains(&nums[1]))
        || (nums[0] == 192 && nums[1] == 168)
        || nums[0] == 127
}

#[derive(Clone)]
pub struct CloudClient {
    base: String,
    timeout: Duration,
    client: Client,
}

impl CloudClient {
    pub fn new(base_url: &str, timeout_seconds: i32) -> Result<Self> {
        let trimmed = base_url.trim().trim_end_matches('/');
        if trimmed.is_empty() {
            return Err(SyncError::msg(
                "未配置云端服务器地址，请先运行 zheguang-sync config cloud_url=<服务器地址>",
            ));
        }
        let parsed = Url::parse(trimmed).map_err(|_| SyncError::msg("云端服务器地址不对"))?;
        let scheme = parsed.scheme();
        let host = parsed.host_str().unwrap_or("");
        if scheme != "https" && !is_private_host_cloud(host) {
            return Err(SyncError::msg("云端同步必须使用 HTTPS"));
        }
        let secs = timeout_seconds.clamp(5, 600) as u64;
        Ok(Self {
            base: trimmed.to_string(),
            timeout: Duration::from_secs(secs),
            client: shared_http_client().clone(),
        })
    }

    fn api(&self, path: &str) -> String {
        format!("{}/api/v1/{}", self.base, path)
    }

    pub async fn prelogin(&self, username: &str) -> Result<Option<String>> {
        let mut url = Url::parse(&self.api("salt"))
            .map_err(|_| SyncError::msg("云端服务器地址不对"))?;
        url.query_pairs_mut().append_pair("username", username);
        let resp = self
            .client
            .get(url)
            .timeout(self.timeout)
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("云端请求失败：{}", e)))?;
        if resp.status().as_u16() == 404 {
            return Ok(None);
        }
        if !resp.status().is_success() {
            return Err(parse_http_error(resp).await);
        }
        let val = read_json(resp).await;
        Ok(val
            .get("kdf_salt")
            .and_then(|v| v.as_str())
            .filter(|s| !s.is_empty())
            .map(|s| s.to_string()))
    }

    pub async fn register(
        &self,
        username: &str,
        kdf_salt: &str,
        auth_key: &[u8],
    ) -> Result<String> {
        let payload = json!({
            "username": username,
            "kdf_salt": kdf_salt,
            "auth_key": STANDARD.encode(auth_key),
        });
        let body = self.post_json(&self.api("register"), &payload).await?;
        token_of(&body)
    }

    pub async fn login(&self, username: &str, auth_key: &[u8]) -> Result<String> {
        let payload = json!({
            "username": username,
            "auth_key": STANDARD.encode(auth_key),
        });
        let body = self.post_json(&self.api("login"), &payload).await?;
        token_of(&body)
    }

    pub async fn list(&self, token: &str) -> Result<Vec<CloudBackup>> {
        let resp = self
            .client
            .get(self.api("backups"))
            .timeout(self.timeout)
            .header("Authorization", format!("Bearer {}", token))
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("云端请求失败：{}", e)))?;
        if !resp.status().is_success() {
            return Err(parse_http_error(resp).await);
        }
        let body = read_json(resp).await;
        let items = body
            .get("backups")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let mut out = Vec::with_capacity(items.len());
        for item in items {
            let Some(obj) = item.as_object() else {
                continue;
            };
            out.push(CloudBackup {
                id: obj
                    .get("id")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string(),
                slot: obj
                    .get("slot")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string(),
                name: obj
                    .get("name")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string(),
                created_at: to_millis(obj.get("created_at").and_then(|v| v.as_i64()).unwrap_or(0)),
                updated_at: to_millis(obj.get("updated_at").and_then(|v| v.as_i64()).unwrap_or(0)),
                size: obj.get("size").and_then(|v| v.as_i64()).unwrap_or(0),
                sha256: obj
                    .get("sha256")
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string(),
            });
        }
        Ok(out)
    }

    pub async fn upload(
        &self,
        token: &str,
        id: &str,
        slot: &str,
        encrypted_name: &str,
        bytes: &[u8],
    ) -> Result<()> {
        let resp = self
            .put_once(token, id, slot, encrypted_name, bytes)
            .await?;
        if resp.status().as_u16() == 400 && slot == "auto" && id.starts_with("auto-") {
            let retry = self
                .put_once(token, id, "manual", encrypted_name, bytes)
                .await?;
            if !retry.status().is_success() {
                return Err(parse_http_error(retry).await);
            }
            return Ok(());
        }
        if !resp.status().is_success() {
            return Err(parse_http_error(resp).await);
        }
        Ok(())
    }

    async fn put_once(
        &self,
        token: &str,
        id: &str,
        slot: &str,
        encrypted_name: &str,
        bytes: &[u8],
    ) -> Result<Response> {
        self.client
            .put(self.api(&format!("backups/{}", id)))
            .timeout(self.timeout)
            .header("Authorization", format!("Bearer {}", token))
            .header("X-ZG-Slot", slot)
            .header("X-ZG-Name", encrypted_name)
            .header("Content-Type", "application/octet-stream")
            .body(bytes.to_vec())
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("云端请求失败：{}", e)))
    }

    pub async fn download_or_null(&self, token: &str, id: &str) -> Result<Option<Vec<u8>>> {
        match self.download_if_changed(token, id, None).await? {
            CloudConditionalDownload::NotFound | CloudConditionalDownload::NotModified => Ok(None),
            CloudConditionalDownload::Hit { bytes, .. } => Ok(Some(bytes)),
        }
    }

    pub async fn download(&self, token: &str, id: &str) -> Result<Vec<u8>> {
        self.download_or_null(token, id)
            .await?
            .ok_or_else(|| SyncError::msg(format!("云端备份不存在：{}", id)))
    }

    pub async fn download_if_changed(
        &self,
        token: &str,
        id: &str,
        known_sha256: Option<&str>,
    ) -> Result<CloudConditionalDownload> {
        let mut req = self
            .client
            .get(self.api(&format!("backups/{}", id)))
            .timeout(self.timeout)
            .header("Authorization", format!("Bearer {}", token));
        if let Some(sha) = known_sha256.filter(|s| !s.trim().is_empty()) {
            req = req.header("If-None-Match", format!("\"{}\"", sha));
        }
        let resp = req
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("云端请求失败：{}", e)))?;
        parse_download_response(resp).await
    }

    pub async fn wait_clipboard(
        &self,
        token: &str,
        since_sha256: Option<&str>,
        timeout_seconds: i32,
        cancel: Arc<Notify>,
    ) -> Result<CloudConditionalDownload> {
        let clamped = timeout_seconds.clamp(1, 55);
        let mut url = Url::parse(&self.api("clipboard/wait"))
            .map_err(|_| SyncError::msg("云端服务器地址不对"))?;
        url.query_pairs_mut()
            .append_pair("since", since_sha256.unwrap_or(""))
            .append_pair("timeout", &clamped.to_string());
        let fut = self
            .client
            .get(url)
            .timeout(Duration::from_secs((clamped + 15) as u64))
            .header("Authorization", format!("Bearer {}", token))
            .send();

        let resp = tokio::select! {
            biased;
            _ = cancel.notified() => return Err(SyncError::Cancelled),
            res = fut => res.map_err(|e| SyncError::msg(format!("云端请求失败：{}", e)))?,
        };
        parse_download_response(resp).await
    }

    pub async fn delete(&self, token: &str, id: &str) -> Result<()> {
        let resp = self
            .client
            .delete(self.api(&format!("backups/{}", id)))
            .timeout(self.timeout)
            .header("Authorization", format!("Bearer {}", token))
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("云端请求失败：{}", e)))?;
        let code = resp.status().as_u16();
        if !resp.status().is_success() && code != 404 {
            return Err(parse_http_error(resp).await);
        }
        Ok(())
    }

    async fn post_json(&self, url: &str, payload: &Value) -> Result<Value> {
        let resp = self
            .client
            .post(url)
            .timeout(self.timeout)
            .header("Content-Type", "application/json; charset=utf-8")
            .body(payload.to_string())
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("云端请求失败：{}", e)))?;
        if !resp.status().is_success() {
            return Err(parse_http_error(resp).await);
        }
        Ok(read_json(resp).await)
    }
}

async fn parse_download_response(resp: Response) -> Result<CloudConditionalDownload> {
    let code = resp.status().as_u16();
    if code == 304 || code == 204 {
        return Ok(CloudConditionalDownload::NotModified);
    }
    if code == 404 {
        return Ok(CloudConditionalDownload::NotFound);
    }
    if !resp.status().is_success() {
        return Err(parse_http_error(resp).await);
    }
    let sha_header = resp
        .headers()
        .get("X-ZG-Sha256")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.to_string())
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| {
            resp.headers()
                .get("ETag")
                .and_then(|v| v.to_str().ok())
                .unwrap_or("")
                .trim()
                .trim_matches('"')
                .to_string()
        });
    let bytes = resp
        .bytes()
        .await
        .map_err(|e| SyncError::msg(format!("云端请求失败：{}", e)))?
        .to_vec();
    if bytes.len() > MAX_BACKUP_BYTES {
        return Err(SyncError::msg("云端备份太大"));
    }
    Ok(CloudConditionalDownload::Hit {
        bytes,
        sha256: sha_header,
    })
}

async fn read_json(resp: Response) -> Value {
    match resp.text().await {
        Ok(text) => serde_json::from_str(&text).unwrap_or(Value::Null),
        Err(_) => Value::Null,
    }
}

async fn parse_http_error(resp: Response) -> SyncError {
    let code = resp.status().as_u16();
    let body = read_json(resp).await;
    let message = body
        .get("error")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim();
    if message.is_empty() {
        SyncError::cloud_http(code, format!("同步服务器 HTTP {}", code))
    } else {
        SyncError::cloud_http(code, message.to_string())
    }
}

fn token_of(body: &Value) -> Result<String> {
    body.get("token")
        .and_then(|v| v.as_str())
        .filter(|s| !s.is_empty())
        .map(|s| s.to_string())
        .ok_or_else(|| SyncError::msg("服务器没有返回登录凭证"))
}

fn to_millis(value: i64) -> i64 {
    if (1..=9_999_999_999).contains(&value) {
        value * 1000
    } else {
        value
    }
}
