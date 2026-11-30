// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Optional Wanxiang LTS large grammar model catalog, binary header verification,
// resumable multi-mirror HTTPS downloader, and Windows-safe deletion helper.

use std::fs::{self, File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

pub const GRAMMAR_ID_BUILTIN: &str = "builtin";
pub const GRAMMAR_ID_WANXIANG: &str = "wanxiang_lts";

pub const WANXIANG_FILE_NAME: &str = "wanxiang-lts-zh-hans.gram";
pub const WANXIANG_PART_FILE_NAME: &str = "wanxiang-lts-zh-hans.gram.part";

pub const GRAMMAR_HEADER_BYTES: usize = 44;
pub const WANXIANG_MIN_VALID_BYTES: u64 = 50 * 1024 * 1024;
pub const WANXIANG_APPROX_BYTES: u64 = 390_786_092;
pub const WANXIANG_REQUIRED_FREE_BYTES: u64 = 450 * 1024 * 1024;

const FORMAT_PREFIX: &[u8] = b"Rime::Grammar/";
const CONNECT_TIMEOUT_SECS: u64 = 15;
const READ_TIMEOUT_SECS: u64 = 60;
const CHUNK_BYTES: usize = 64 * 1024;

pub const MIRROR_CNB: &str =
    "https://cnb.cool/amzxyz/rime-wanxiang/-/releases/download/model/wanxiang-lts-zh-hans.gram";
pub const MIRROR_GH_PROXY: &str =
    "https://gh-proxy.com/https://github.com/amzxyz/rime-wanxiang-data/releases/download/LTS/wanxiang-lts-zh-hans.gram";
pub const MIRROR_GITHUB: &str =
    "https://github.com/amzxyz/rime-wanxiang-data/releases/download/LTS/wanxiang-lts-zh-hans.gram";

pub fn mirror_urls(resuming: bool) -> [&'static str; 3] {
    if resuming {
        // cnb.cool ignores HTTP Range headers and restarts from byte 0; prefer Range-capable mirrors when resuming.
        [MIRROR_GH_PROXY, MIRROR_GITHUB, MIRROR_CNB]
    } else {
        [MIRROR_CNB, MIRROR_GH_PROXY, MIRROR_GITHUB]
    }
}

pub fn wanxiang_file_path(models_dir: &Path) -> PathBuf {
    models_dir.join(WANXIANG_FILE_NAME)
}

pub fn wanxiang_part_path(models_dir: &Path) -> PathBuf {
    models_dir.join(WANXIANG_PART_FILE_NAME)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WanxiangDiskStatus {
    NotInstalled,
    Partial { bytes: u64 },
    Installed { bytes: u64 },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum GrammarUiState {
    Idle,
    Downloading {
        downloaded: u64,
        total: u64,
        speed_bps: u64,
    },
    Deleting,
    Failed {
        message: String,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DownloadOutcome {
    Completed { bytes: u64 },
    Paused { downloaded: u64, total: u64 },
}

/// Validates the 44-byte librime-octagram `.gram` MappedFile header & Darts double_array bounds.
/// Byte-identical to Android `GrammarHeader.kt` and C++ `linux/src/core/grammar_model.cpp`.
pub fn is_valid_grammar_header(header: &[u8], file_size: u64) -> bool {
    if header.len() < GRAMMAR_HEADER_BYTES || file_size < GRAMMAR_HEADER_BYTES as u64 {
        return false;
    }
    let nul = header[..32].iter().position(|&b| b == 0).unwrap_or(32);
    if nul < FORMAT_PREFIX.len() || &header[..FORMAT_PREFIX.len()] != FORMAT_PREFIX {
        return false;
    }
    let array_size = u32::from_le_bytes([header[36], header[37], header[38], header[39]]) as u64;
    if array_size == 0 {
        return false;
    }
    let array_offset = i32::from_le_bytes([header[40], header[41], header[42], header[43]]) as i64;
    let array_start_signed = 40i64 + array_offset;
    if array_start_signed < GRAMMAR_HEADER_BYTES as i64 || (array_start_signed as u64) >= file_size {
        return false;
    }
    let array_start = array_start_signed as u64;
    let Some(array_bytes) = array_size.checked_mul(4) else {
        return false;
    };
    array_bytes > 0 && array_bytes <= file_size - array_start
}

pub fn is_valid_grammar_file(path: &Path, min_bytes: u64) -> bool {
    let Ok(meta) = fs::metadata(path) else {
        return false;
    };
    if !meta.is_file() {
        return false;
    }
    let size = meta.len();
    if size < min_bytes || size < GRAMMAR_HEADER_BYTES as u64 {
        return false;
    }
    let Ok(mut file) = File::open(path) else {
        return false;
    };
    let mut header = [0u8; GRAMMAR_HEADER_BYTES];
    if file.read_exact(&mut header).is_err() {
        return false;
    }
    is_valid_grammar_header(&header, size)
}

pub fn inspect_wanxiang_status(models_dir: &Path) -> WanxiangDiskStatus {
    let final_path = wanxiang_file_path(models_dir);
    if is_valid_grammar_file(&final_path, WANXIANG_MIN_VALID_BYTES) {
        if let Ok(meta) = fs::metadata(&final_path) {
            return WanxiangDiskStatus::Installed { bytes: meta.len() };
        }
    }
    let part_path = wanxiang_part_path(models_dir);
    if let Ok(meta) = fs::metadata(&part_path) {
        if meta.is_file() && meta.len() > 0 {
            return WanxiangDiskStatus::Partial { bytes: meta.len() };
        }
    }
    WanxiangDiskStatus::NotInstalled
}

pub fn format_bytes(bytes: u64) -> String {
    const KB: f64 = 1024.0;
    const MB: f64 = 1024.0 * 1024.0;
    const GB: f64 = 1024.0 * 1024.0 * 1024.0;
    let b = bytes as f64;
    if b >= GB {
        format!("{:.2} GB", b / GB)
    } else if b >= MB {
        format!("{:.1} MB", b / MB)
    } else if b >= KB {
        format!("{:.0} KB", b / KB)
    } else {
        format!("{bytes} B")
    }
}

pub fn format_speed(bps: u64) -> String {
    if bps == 0 {
        return String::new();
    }
    format!("{}/s", format_bytes(bps))
}

#[cfg(windows)]
pub fn available_disk_bytes(dir: &Path) -> Option<u64> {
    use windows_sys::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;
    let mut probe = dir.to_path_buf();
    while !probe.exists() {
        let Some(parent) = probe.parent() else {
            break;
        };
        probe = parent.to_path_buf();
    }
    let wide: Vec<u16> = probe
        .as_os_str()
        .to_string_lossy()
        .encode_utf16()
        .chain(std::iter::once(0))
        .collect();
    let mut free_avail: u64 = 0;
    let mut total: u64 = 0;
    let mut total_free: u64 = 0;
    let ok = unsafe {
        GetDiskFreeSpaceExW(
            wide.as_ptr(),
            &mut free_avail,
            &mut total,
            &mut total_free,
        )
    };
    if ok != 0 {
        Some(free_avail)
    } else {
        None
    }
}

#[cfg(not(windows))]
pub fn available_disk_bytes(dir: &Path) -> Option<u64> {
    use std::process::{Command, Stdio};
    let mut probe = dir.to_path_buf();
    while !probe.exists() {
        let Some(parent) = probe.parent() else {
            break;
        };
        probe = parent.to_path_buf();
    }
    let out = Command::new("df")
        .arg("-k")
        .arg("-P")
        .arg(&probe)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .output()
        .ok()?;
    if !out.status.success() {
        return None;
    }
    let stdout = String::from_utf8_lossy(&out.stdout);
    let data_line = stdout.lines().nth(1)?;
    let cols: Vec<&str> = data_line.split_whitespace().collect();
    if cols.len() < 4 {
        return None;
    }
    let avail_kb: u64 = cols[3].parse().ok()?;
    avail_kb.checked_mul(1024)
}

fn parse_content_range_total(header: &str) -> Option<u64> {
    let (_, total_part) = header.rsplit_once('/')?;
    let trimmed = total_part.trim();
    if trimmed == "*" {
        return None;
    }
    trimmed.parse::<u64>().ok()
}

fn build_download_agent() -> Result<ureq::Agent, String> {
    let builder = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(CONNECT_TIMEOUT_SECS))
        .timeout_read(Duration::from_secs(READ_TIMEOUT_SECS))
        .redirects(8)
        .user_agent("ZheGuang-IME-Desktop");
    #[cfg(windows)]
    let builder = {
        // ureq 2.x 启用 native-tls 特性时不会自动挂载连接器，必须显式传入 Schannel TlsConnector
        let connector = native_tls::TlsConnector::new()
            .map_err(|e| format!("初始化系统 HTTPS 组件失败：{e}"))?;
        builder.tls_connector(std::sync::Arc::new(connector))
    };
    Ok(builder.build())
}

fn replace_file_with_retry(src: &Path, dst: &Path) -> Result<(), String> {
    if fs::rename(src, dst).is_ok() {
        return Ok(());
    }
    // Windows does not overwrite an existing destination via fs::rename; remove first (with unlock retry).
    for attempt in 0..10 {
        if dst.exists() {
            let _ = fs::remove_file(dst);
        }
        if fs::rename(src, dst).is_ok() {
            return Ok(());
        }
        if attempt < 9 {
            std::thread::sleep(Duration::from_millis(150));
        }
    }
    Err("保存模型文件失败，请确认目标文件未被占用".to_string())
}

/// Streams `wanxiang-lts-zh-hans.gram` into `models_dir` with mirror failover, HTTP Range resume,
/// pause/cancel support, and 44-byte binary header verification.
pub fn download_wanxiang_model<F>(
    models_dir: &Path,
    cancel: &AtomicBool,
    mut on_progress: F,
) -> Result<DownloadOutcome, String>
where
    F: FnMut(u64, u64, u64),
{
    if let Err(e) = fs::create_dir_all(models_dir) {
        return Err(format!("无法创建模型目录：{e}"));
    }

    let part_path = wanxiang_part_path(models_dir);
    let final_path = wanxiang_file_path(models_dir);

    let initial_part = fs::metadata(&part_path)
        .ok()
        .filter(|m| m.is_file())
        .map(|m| m.len())
        .unwrap_or(0);

    let needed_free = WANXIANG_REQUIRED_FREE_BYTES.saturating_sub(initial_part);
    if let Some(avail) = available_disk_bytes(models_dir) {
        if avail < needed_free {
            return Err(format!(
                "磁盘剩余空间不足（当前可用 {}，至少需要 {}）",
                format_bytes(avail),
                format_bytes(needed_free)
            ));
        }
    }

    let agent = build_download_agent()?;
    let urls = mirror_urls(initial_part > 0);
    let mut last_error = String::from("所有镜像源均下载失败");

    for url in urls {
        if cancel.load(Ordering::Relaxed) {
            let cur = fs::metadata(&part_path).map(|m| m.len()).unwrap_or(0);
            return Ok(DownloadOutcome::Paused {
                downloaded: cur,
                total: WANXIANG_APPROX_BYTES,
            });
        }

        let mut existing = fs::metadata(&part_path)
            .ok()
            .filter(|m| m.is_file())
            .map(|m| m.len())
            .unwrap_or(0);

        let mut req = agent.get(url);
        if existing > 0 {
            req = req.set("Range", &format!("bytes={existing}-"));
        }

        let resp = match req.call() {
            Ok(r) => r,
            Err(ureq::Error::Status(416, _)) => {
                // Local partial file exceeds or mismatches server length: reset and retry this mirror once.
                let _ = fs::remove_file(&part_path);
                existing = 0;
                match agent.get(url).call() {
                    Ok(r) => r,
                    Err(e) => {
                        last_error = format!("网络错误：{e}");
                        continue;
                    }
                }
            }
            Err(ureq::Error::Status(code, _)) => {
                last_error = format!("下载源返回 HTTP {code}");
                continue;
            }
            Err(e) => {
                last_error = format!("网络连接失败：{e}");
                continue;
            }
        };

        let status = resp.status();
        let content_len = resp
            .header("Content-Length")
            .and_then(|s| s.trim().parse::<u64>().ok());

        let (start_offset, expected_total) = if status == 206 && existing > 0 {
            let total = resp
                .header("Content-Range")
                .and_then(parse_content_range_total)
                .or_else(|| content_len.map(|cl| existing.saturating_add(cl)))
                .unwrap_or(WANXIANG_APPROX_BYTES);
            (existing, total)
        } else if status == 200 {
            let total = content_len.unwrap_or(WANXIANG_APPROX_BYTES);
            (0u64, total)
        } else {
            last_error = format!("下载源返回异常状态 HTTP {status}");
            continue;
        };

        let mut file = if start_offset > 0 {
            match OpenOptions::new().write(true).open(&part_path) {
                Ok(mut f) => {
                    if let Err(e) = f.seek(SeekFrom::Start(start_offset)) {
                        last_error = format!("写入临时文件失败：{e}");
                        continue;
                    }
                    f
                }
                Err(e) => {
                    last_error = format!("打开临时文件失败：{e}");
                    continue;
                }
            }
        } else {
            match OpenOptions::new()
                .create(true)
                .write(true)
                .truncate(true)
                .open(&part_path)
            {
                Ok(f) => f,
                Err(e) => {
                    last_error = format!("创建临时文件失败：{e}");
                    continue;
                }
            }
        };

        let mut downloaded = start_offset;
        let mut reader = resp.into_reader();
        let mut buf = vec![0u8; CHUNK_BYTES];
        let mut last_emit = Instant::now();
        let mut speed_anchor_time = Instant::now();
        let mut speed_anchor_bytes = downloaded;
        let mut speed_bps: u64 = 0;

        on_progress(downloaded, expected_total, 0);

        let mut io_failed = false;
        loop {
            if cancel.load(Ordering::Relaxed) {
                let _ = file.flush();
                return Ok(DownloadOutcome::Paused {
                    downloaded,
                    total: expected_total,
                });
            }
            match reader.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    if let Err(e) = file.write_all(&buf[..n]) {
                        last_error = format!("写入磁盘失败：{e}");
                        io_failed = true;
                        break;
                    }
                    downloaded += n as u64;
                    let now = Instant::now();
                    let speed_elapsed = now.duration_since(speed_anchor_time);
                    if speed_elapsed >= Duration::from_millis(400) {
                        let delta = downloaded.saturating_sub(speed_anchor_bytes);
                        speed_bps =
                            ((delta as f64) / speed_elapsed.as_secs_f64().max(0.05)) as u64;
                        speed_anchor_time = now;
                        speed_anchor_bytes = downloaded;
                    }
                    if now.duration_since(last_emit) >= Duration::from_millis(120) {
                        last_emit = now;
                        on_progress(downloaded, expected_total, speed_bps);
                    }
                }
                Err(e) => {
                    last_error = format!("读取网络流中断：{e}");
                    io_failed = true;
                    break;
                }
            }
        }

        let _ = file.flush();
        drop(file);

        if io_failed {
            continue;
        }

        if let Some(cl) = content_len {
            let expected_end = start_offset.saturating_add(cl);
            if downloaded != expected_end {
                last_error = format!(
                    "下载长度不完整（收到 {}，预期 {}）",
                    format_bytes(downloaded),
                    format_bytes(expected_end)
                );
                continue;
            }
        }

        if !is_valid_grammar_file(&part_path, WANXIANG_MIN_VALID_BYTES) {
            let _ = fs::remove_file(&part_path);
            last_error = "模型文件校验未通过，已清理损坏缓存".to_string();
            continue;
        }

        replace_file_with_retry(&part_path, &final_path)?;
        on_progress(downloaded, downloaded, 0);
        return Ok(DownloadOutcome::Completed { bytes: downloaded });
    }

    Err(last_error)
}

/// Deletes `wanxiang-lts-zh-hans.gram` and any `.part` cache.
/// Retries briefly so Windows `ZheGuangServer.exe` can finish `rime.finalize()` and release
/// the memory-mapped file handle without hitting ERROR_SHARING_VIOLATION (32).
pub fn delete_wanxiang_files_with_retry(models_dir: &Path) -> Result<(), String> {
    let part_path = wanxiang_part_path(models_dir);
    if part_path.exists() {
        let _ = fs::remove_file(&part_path);
    }
    let final_path = wanxiang_file_path(models_dir);
    if !final_path.exists() {
        return Ok(());
    }
    for attempt in 0..15 {
        match fs::remove_file(&final_path) {
            Ok(()) => return Ok(()),
            Err(e) => {
                if !final_path.exists() {
                    return Ok(());
                }
                if attempt == 14 {
                    return Err(format!(
                        "模型已停用，但文件仍被后台占用（{e}），请重启后台服务后再删除"
                    ));
                }
                std::thread::sleep(Duration::from_millis(200));
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_valid_header(array_size: u32, array_offset: i32) -> [u8; GRAMMAR_HEADER_BYTES] {
        let mut hdr = [0u8; GRAMMAR_HEADER_BYTES];
        let fmt = b"Rime::Grammar/1.0";
        hdr[..fmt.len()].copy_from_slice(fmt);
        hdr[32..36].copy_from_slice(&0x1234_5678u32.to_le_bytes());
        hdr[36..40].copy_from_slice(&array_size.to_le_bytes());
        hdr[40..44].copy_from_slice(&array_offset.to_le_bytes());
        hdr
    }

    #[test]
    fn grammar_header_validation_matches_android_and_cpp() {
        let hdr = make_valid_header(16, 4); // start = 44, bytes = 64 -> total >= 108
        assert!(is_valid_grammar_header(&hdr, 108));
        assert!(!is_valid_grammar_header(&hdr, 107));

        let mut bad = hdr;
        bad[0] = b'X';
        assert!(!is_valid_grammar_header(&bad, 256));

        let zero = make_valid_header(0, 4);
        assert!(!is_valid_grammar_header(&zero, 256));

        let bad_off = make_valid_header(16, 0); // start = 40 < 44
        assert!(!is_valid_grammar_header(&bad_off, 256));
    }

    #[test]
    fn mirror_order_prefers_range_capable_on_resume() {
        let fresh = mirror_urls(false);
        assert_eq!(fresh[0], MIRROR_CNB);
        let resume = mirror_urls(true);
        assert_eq!(resume[0], MIRROR_GH_PROXY);
        assert_eq!(resume[2], MIRROR_CNB);
    }

    #[test]
    fn content_range_total_parses_valid_and_wildcard() {
        assert_eq!(
            parse_content_range_total("bytes 100-199/390786092"),
            Some(390_786_092)
        );
        assert_eq!(parse_content_range_total("bytes 100-199/*"), None);
    }

    #[test]
    fn builtin_repo_moqi_gram_passes_header_validation() {
        let repo_gram = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("../engine-rime/src/main/assets/rime/zh-moqi.gram");
        if repo_gram.is_file() {
            assert!(is_valid_grammar_file(&repo_gram, 1024 * 1024));
        }
    }

    #[test]
    fn format_bytes_human_readable() {
        assert_eq!(format_bytes(390_786_092), "372.7 MB");
        assert_eq!(format_bytes(7 * 1024 * 1024), "7.0 MB");
    }

    #[test]
    fn build_download_agent_succeeds() {
        let agent = build_download_agent();
        assert!(agent.is_ok(), "download agent should configure TLS cleanly");
    }
}
