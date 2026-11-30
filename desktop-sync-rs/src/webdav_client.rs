// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::sync::OnceLock;
use std::time::Duration;

use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use chrono::DateTime;
use quick_xml::events::Event;
use quick_xml::Reader;
use reqwest::{redirect::Policy, Client, Method, Response};
use url::Url;

use crate::error::{Result, SyncError};

const USER_AGENT: &str = "ZheGuangSync";
const MAX_FILE_BYTES: usize = 64 * 1024 * 1024;
const PROPFIND_BODY: &str = "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:getlastmodified/><d:getcontentlength/><d:resourcetype/></d:prop></d:propfind>";

#[derive(Debug, Clone)]
#[allow(dead_code)]
pub struct DavEntry {
    pub name: String,
    pub directory: bool,
    pub last_modified: i64,
    pub bytes: i64,
}

#[derive(Debug, Clone)]
pub enum DavConditionalGet {
    NotModified,
    NotFound,
    Hit { bytes: Vec<u8>, etag: String },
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

pub fn is_local_address(base_url: &str) -> bool {
    let trimmed = base_url.trim().trim_end_matches('/');
    let Ok(parsed) = Url::parse(trimmed) else {
        return false;
    };
    is_private_host_dav(parsed.host_str().unwrap_or(""))
}

pub fn is_private_host_dav(host: &str) -> bool {
    let value = host.trim().to_ascii_lowercase();
    if value.is_empty() {
        return false;
    }
    if value == "localhost"
        || value == "::1"
        || value == "[::1]"
        || value.ends_with(".local")
        || value.ends_with(".home.arpa")
    {
        return true;
    }
    if value.contains(':') {
        let stripped = value.trim_start_matches('[');
        return stripped.starts_with("fc")
            || stripped.starts_with("fd")
            || stripped.starts_with("fe80");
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
pub struct WebDavClient {
    base: String,
    root: String,
    authorization: String,
    timeout: Duration,
    client: Client,
}

impl WebDavClient {
    pub fn new(
        base_url: &str,
        username: &str,
        password: &str,
        root_path: &str,
        timeout_seconds: i32,
    ) -> Result<Self> {
        let trimmed = base_url.trim().trim_end_matches('/');
        let parsed = Url::parse(trimmed).map_err(|_| SyncError::msg("WebDAV 服务器地址不对"))?;
        if parsed.scheme() == "http" && !is_private_host_dav(parsed.host_str().unwrap_or("")) {
            return Err(SyncError::msg(
                "公网 WebDAV 请使用 HTTPS；局域网地址才允许 HTTP",
            ));
        }
        let creds = format!("{}:{}", username, password);
        let authorization = format!("Basic {}", STANDARD.encode(creds.as_bytes()));
        let secs = timeout_seconds.clamp(5, 600) as u64;
        Ok(Self {
            base: trimmed.to_string(),
            root: root_path.trim().trim_matches('/').to_string(),
            authorization,
            timeout: Duration::from_secs(secs),
            client: shared_http_client().clone(),
        })
    }

    pub async fn ensure_root(&self) -> Result<()> {
        self.ensure_directory("").await
    }

    pub async fn ensure_directory(&self, relative: &str) -> Result<()> {
        let mut segments: Vec<&str> = Vec::new();
        if !self.root.is_empty() {
            segments.extend(self.root.split('/').filter(|s| !s.trim().is_empty()));
        }
        segments.extend(
            relative
                .trim_matches('/')
                .split('/')
                .filter(|s| !s.trim().is_empty()),
        );
        let mut prefix: Vec<&str> = Vec::with_capacity(segments.len());
        for seg in segments {
            prefix.push(seg);
            self.mkcol(&self.build_raw(&prefix)).await?;
        }
        Ok(())
    }

    pub async fn list(&self, relative: &str) -> Result<Vec<DavEntry>> {
        let method = Method::from_bytes(b"PROPFIND").expect("PROPFIND valid");
        let url = self.directory_url(relative);
        let resp = self
            .client
            .request(method, &url)
            .timeout(self.timeout)
            .header("Authorization", &self.authorization)
            .header("Depth", "1")
            .header("Content-Type", "application/xml; charset=utf-8")
            .body(PROPFIND_BODY)
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("WebDAV 请求失败：{}", e)))?;
        if !resp.status().is_success() {
            return Err(parse_dav_error(resp).await);
        }
        let body = resp
            .bytes()
            .await
            .map_err(|e| SyncError::msg(format!("WebDAV 请求失败：{}", e)))?;
        parse_propfind_xml(&body)
    }

    pub async fn get(&self, relative: &str) -> Result<Option<Vec<u8>>> {
        match self.get_if_changed(relative, None).await? {
            DavConditionalGet::NotFound | DavConditionalGet::NotModified => Ok(None),
            DavConditionalGet::Hit { bytes, .. } => Ok(Some(bytes)),
        }
    }

    pub async fn get_if_changed(
        &self,
        relative: &str,
        known_tag: Option<&str>,
    ) -> Result<DavConditionalGet> {
        let mut req = self
            .client
            .get(self.url_for(relative))
            .timeout(self.timeout)
            .header("Authorization", &self.authorization);
        if let Some(tag) = known_tag.filter(|s| !s.trim().is_empty() && !s.starts_with("sha256:")) {
            req = req.header("If-None-Match", tag);
        }
        let resp = req
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("WebDAV 请求失败：{}", e)))?;
        let code = resp.status().as_u16();
        if code == 304 {
            return Ok(DavConditionalGet::NotModified);
        }
        if code == 404 {
            return Ok(DavConditionalGet::NotFound);
        }
        if !resp.status().is_success() {
            return Err(parse_dav_error(resp).await);
        }
        let etag = resp
            .headers()
            .get("ETag")
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_string();
        let bytes = resp
            .bytes()
            .await
            .map_err(|e| SyncError::msg(format!("WebDAV 请求失败：{}", e)))?
            .to_vec();
        Ok(DavConditionalGet::Hit { bytes, etag })
    }

    pub async fn put(&self, relative: &str, bytes: &[u8]) -> Result<String> {
        if bytes.len() > MAX_FILE_BYTES {
            return Err(SyncError::msg("同步包超过 64 MB"));
        }
        let resp = self
            .client
            .put(self.url_for(relative))
            .timeout(self.timeout)
            .header("Authorization", &self.authorization)
            .header("Content-Type", "application/octet-stream")
            .body(bytes.to_vec())
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("WebDAV 请求失败：{}", e)))?;
        if !resp.status().is_success() {
            return Err(parse_dav_error(resp).await);
        }
        Ok(resp
            .headers()
            .get("ETag")
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_string())
    }

    pub async fn delete(&self, relative: &str) -> Result<()> {
        let resp = self
            .client
            .delete(self.url_for(relative))
            .timeout(self.timeout)
            .header("Authorization", &self.authorization)
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("WebDAV 请求失败：{}", e)))?;
        let code = resp.status().as_u16();
        if !resp.status().is_success() && code != 404 {
            return Err(parse_dav_error(resp).await);
        }
        Ok(())
    }

    async fn mkcol(&self, target: &str) -> Result<()> {
        let method = Method::from_bytes(b"MKCOL").expect("MKCOL valid");
        let resp = self
            .client
            .request(method, target)
            .timeout(self.timeout)
            .header("Authorization", &self.authorization)
            .send()
            .await
            .map_err(|e| SyncError::msg(format!("WebDAV 请求失败：{}", e)))?;
        let code = resp.status().as_u16();
        if !resp.status().is_success() && code != 301 && code != 405 {
            return Err(parse_dav_error(resp).await);
        }
        Ok(())
    }

    fn url_for(&self, relative: &str) -> String {
        let mut all: Vec<&str> = Vec::new();
        if !self.root.is_empty() {
            all.extend(self.root.split('/').filter(|s| !s.trim().is_empty()));
        }
        if !relative.trim().is_empty() {
            all.extend(
                relative
                    .trim_matches('/')
                    .split('/')
                    .filter(|s| !s.trim().is_empty()),
            );
        }
        self.build_raw(&all)
    }

    fn directory_url(&self, relative: &str) -> String {
        let target = self.url_for(relative);
        if target.ends_with('/') {
            target
        } else {
            format!("{}/", target)
        }
    }

    fn build_raw(&self, segments: &[&str]) -> String {
        let mut out = self.base.clone();
        for &seg in segments {
            if seg.trim().is_empty() {
                continue;
            }
            if !out.ends_with('/') {
                out.push('/');
            }
            out.push_str(&percent_encode_segment(seg));
        }
        out
    }
}

async fn parse_dav_error(resp: Response) -> SyncError {
    let code = resp.status().as_u16();
    let text = resp.text().await.unwrap_or_default();
    let snippet: String = text
        .chars()
        .take(300)
        .map(|c| if c == '\n' { ' ' } else { c })
        .collect();
    let snippet = snippet.trim();
    if snippet.is_empty() {
        SyncError::msg(format!("WebDAV HTTP {}", code))
    } else {
        SyncError::msg(format!("WebDAV HTTP {}：{}", code, snippet))
    }
}

fn percent_encode_segment(seg: &str) -> String {
    let mut out = String::with_capacity(seg.len());
    for &b in seg.as_bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'*') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{:02X}", b));
        }
    }
    out
}

fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(hex_str) = std::str::from_utf8(&bytes[i + 1..i + 3]) {
                if let Ok(val) = u8::from_str_radix(hex_str, 16) {
                    out.push(val);
                    i += 3;
                    continue;
                }
            }
        } else if bytes[i] == b'+' {
            out.push(b' ');
            i += 1;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn local_name(name: &[u8]) -> &[u8] {
    match name.iter().rposition(|&b| b == b':') {
        Some(pos) => &name[pos + 1..],
        None => name,
    }
}

pub fn parse_propfind_xml(xml: &[u8]) -> Result<Vec<DavEntry>> {
    let mut reader = Reader::from_reader(xml);
    reader.config_mut().trim_text(true);
    let mut buf = Vec::new();
    let mut entries = Vec::new();

    let mut in_response = false;
    let mut cur_href = String::new();
    let mut cur_dir = false;
    let mut cur_mod = 0i64;
    let mut cur_bytes = 0i64;
    let mut cur_field: Option<&'static str> = None;

    loop {
        match reader.read_event_into(&mut buf) {
            Ok(Event::Start(e)) => {
                let qn = e.name();
                let loc = local_name(qn.as_ref());
                if loc.eq_ignore_ascii_case(b"response") {
                    in_response = true;
                    cur_href.clear();
                    cur_dir = false;
                    cur_mod = 0;
                    cur_bytes = 0;
                    cur_field = None;
                } else if in_response {
                    if loc.eq_ignore_ascii_case(b"href") {
                        cur_field = Some("href");
                    } else if loc.eq_ignore_ascii_case(b"collection") {
                        cur_dir = true;
                    } else if loc.eq_ignore_ascii_case(b"getlastmodified") {
                        cur_field = Some("modified");
                    } else if loc.eq_ignore_ascii_case(b"getcontentlength") {
                        cur_field = Some("length");
                    }
                }
            }
            Ok(Event::Empty(e)) => {
                let qn = e.name();
                if in_response && local_name(qn.as_ref()).eq_ignore_ascii_case(b"collection")
                {
                    cur_dir = true;
                }
            }
            Ok(Event::Text(e)) => {
                if let Some(field) = cur_field {
                    if let Ok(text) = e.unescape() {
                        let t = text.trim();
                        match field {
                            "href" => cur_href.push_str(t),
                            "modified" => {
                                if let Ok(dt) = DateTime::parse_from_rfc2822(t) {
                                    cur_mod = dt.timestamp_millis();
                                }
                            }
                            "length" => {
                                if let Ok(v) = t.parse::<i64>() {
                                    cur_bytes = v;
                                }
                            }
                            _ => {}
                        }
                    }
                }
            }
            Ok(Event::End(e)) => {
                let qn = e.name();
                let loc = local_name(qn.as_ref());
                if loc.eq_ignore_ascii_case(b"response") && in_response {
                    in_response = false;
                    let trimmed = cur_href.trim().trim_end_matches('/');
                    let last_seg = trimmed.rsplit('/').next().unwrap_or("");
                    let name = percent_decode(last_seg);
                    if !name.is_empty() && name != "." {
                        entries.push(DavEntry {
                            name,
                            directory: cur_dir,
                            last_modified: cur_mod,
                            bytes: cur_bytes,
                        });
                    }
                }
                cur_field = None;
            }
            Ok(Event::Eof) => break,
            Err(e) => return Err(SyncError::msg(format!("WebDAV 响应 XML 解析失败：{}", e))),
            _ => {}
        }
        buf.clear();
    }
    Ok(entries)
}
