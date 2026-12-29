// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Optional sentence correction model download and validation.
// resumable multi-mirror HTTPS downloader, and Windows-safe deletion helper.

use crate::grammar_model::{available_disk_bytes, format_bytes, DownloadOutcome};
use std::fs::{self, File, OpenOptions};
use std::io::{BufRead, BufReader, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

pub const GUESS_MODEL_FILE_NAME: &str = "macbert4csc-int8.onnx";
pub const GUESS_NPU_MODEL_FILE_NAME: &str = "macbert4csc-npu-qdq.onnx";
pub const GUESS_MODEL_PART_FILE_NAME: &str = "macbert4csc-int8.onnx.part";
pub const GUESS_NPU_MODEL_PART_FILE_NAME: &str = "macbert4csc-npu-qdq.onnx.part";
pub const GUESS_VOCAB_FILE_NAME: &str = "vocab.txt";
pub const GUESS_VOCAB_PART_FILE_NAME: &str = "vocab.txt.part";

pub const GUESS_QIDEBERTA_MODEL_FILE_NAME: &str = "qideberta-csc-int8.onnx";
pub const GUESS_QIDEBERTA_NPU_MODEL_FILE_NAME: &str = "qideberta-csc-npu-qdq.onnx";
pub const GUESS_QIDEBERTA_NPU_MODEL_PART_FILE_NAME: &str = "qideberta-csc-npu-qdq.onnx.part";
pub const GUESS_QIDEBERTA_VOCAB_FILE_NAME: &str = "qideberta-vocab.txt";

pub const GUESS_RERANKER_MODEL_FILE_NAME: &str = "lm_step.ort";
pub const GUESS_RERANKER_MODEL_PART_FILE_NAME: &str = "lm_step.ort.part";
pub const GUESS_RERANKER_VOCAB_FILE_NAME: &str = "rerank-vocab.json";
pub const GUESS_RERANKER_VOCAB_PART_FILE_NAME: &str = "rerank-vocab.json.part";
pub const GUESS_RERANKER_CONFIG_FILE_NAME: &str = "rerank-model.json";
pub const GUESS_RERANKER_CONFIG_PART_FILE_NAME: &str = "rerank-model.json.part";

pub const ONNX_HEADER_BYTES: usize = 512;
pub const GUESS_MODEL_MIN_VALID_BYTES: u64 = 20 * 1024 * 1024;
pub const GUESS_MODEL_APPROX_BYTES: u64 = 103_079_215;
pub const GUESS_VOCAB_MIN_VALID_BYTES: u64 = 10 * 1024;
#[allow(dead_code)]
pub const GUESS_VOCAB_APPROX_BYTES: u64 = 112_640;
pub const GUESS_VOCAB_MIN_TOKENS: usize = 10_000;

pub const GUESS_TOTAL_APPROX_BYTES: u64 = GUESS_MODEL_APPROX_BYTES + GUESS_VOCAB_APPROX_BYTES;
pub const GUESS_REQUIRED_FREE_BYTES: u64 = 150 * 1024 * 1024;

const CONNECT_TIMEOUT_SECS: u64 = 15;
const READ_TIMEOUT_SECS: u64 = 60;
const CHUNK_BYTES: usize = 64 * 1024;

pub const MIRROR_HF_MODEL: &str =
    "https://hf-mirror.com/Xenova/macbert4csc-base-chinese/resolve/main/onnx/model_quantized.onnx";
pub const ORIGIN_HF_MODEL: &str =
    "https://huggingface.co/Xenova/macbert4csc-base-chinese/resolve/main/onnx/model_quantized.onnx";

pub const MIRROR_HF_VOCAB: &str =
    "https://hf-mirror.com/Xenova/macbert4csc-base-chinese/resolve/main/vocab.txt";
pub const ORIGIN_HF_VOCAB: &str =
    "https://huggingface.co/Xenova/macbert4csc-base-chinese/resolve/main/vocab.txt";

pub fn model_mirror_urls() -> [&'static str; 2] {
    [MIRROR_HF_MODEL, ORIGIN_HF_MODEL]
}

pub fn vocab_mirror_urls() -> [&'static str; 2] {
    [MIRROR_HF_VOCAB, ORIGIN_HF_VOCAB]
}

pub fn guess_model_file_path(models_dir: &Path) -> PathBuf {
    models_dir.join(GUESS_MODEL_FILE_NAME)
}

pub fn guess_model_part_path(models_dir: &Path) -> PathBuf {
    models_dir.join(GUESS_MODEL_PART_FILE_NAME)
}

pub fn guess_vocab_file_path(models_dir: &Path) -> PathBuf {
    models_dir.join(GUESS_VOCAB_FILE_NAME)
}

pub fn guess_vocab_part_path(models_dir: &Path) -> PathBuf {
    models_dir.join(GUESS_VOCAB_PART_FILE_NAME)
}

pub fn guess_reranker_model_path(models_dir: &Path) -> PathBuf {
    models_dir.join(GUESS_RERANKER_MODEL_FILE_NAME)
}

pub fn guess_reranker_model_part_path(models_dir: &Path) -> PathBuf {
    models_dir.join(GUESS_RERANKER_MODEL_PART_FILE_NAME)
}

pub fn guess_reranker_vocab_path(models_dir: &Path) -> PathBuf {
    models_dir.join(GUESS_RERANKER_VOCAB_FILE_NAME)
}

pub fn guess_reranker_vocab_part_path(models_dir: &Path) -> PathBuf {
    models_dir.join(GUESS_RERANKER_VOCAB_PART_FILE_NAME)
}

pub fn guess_reranker_config_path(models_dir: &Path) -> PathBuf {
    models_dir.join(GUESS_RERANKER_CONFIG_FILE_NAME)
}

pub fn guess_reranker_config_part_path(models_dir: &Path) -> PathBuf {
    models_dir.join(GUESS_RERANKER_CONFIG_PART_FILE_NAME)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GuessDiskStatus {
    NotInstalled,
    Partial { bytes: u64 },
    Installed { bytes: u64 },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum GuessUiState {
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

fn read_varint(buf: &[u8], offset: &mut usize) -> Option<u64> {
    let mut result: u64 = 0;
    let mut shift: u32 = 0;
    let mut idx = *offset;
    while idx < buf.len() && shift < 64 {
        let b = buf[idx];
        idx += 1;
        result |= ((b & 0x7F) as u64) << shift;
        if (b & 0x80) == 0 {
            *offset = idx;
            return Some(result);
        }
        shift += 7;
    }
    None
}

/// Validates an ONNX `ModelProto` binary prefix to reject HTML/JSON error pages and truncated blobs.
/// Byte-identical to Android `OnnxHeaderValidator` and C++ `zg::isValidOnnxHeader`.
pub fn is_valid_onnx_header(header: &[u8], file_size: u64, min_bytes: u64) -> bool {
    if header.len() < 16 || file_size < min_bytes {
        return false;
    }
    if matches!(
        header[0],
        b'<' | b'{' | b'[' | b' ' | b'\n' | b'\r' | b'\t'
    ) {
        return false;
    }
    let mut offset: usize = 0;
    let mut valid_fields: u32 = 0;
    let mut saw_ir_version = false;
    while offset < header.len() && valid_fields < 16 {
        let Some(tag) = read_varint(header, &mut offset) else {
            break;
        };
        if tag == 0 {
            return false;
        }
        let field_number = tag >> 3;
        let wire_type = (tag & 0x07) as u32;
        if !(1..=32).contains(&field_number) {
            return false;
        }
        match wire_type {
            0 => {
                let Some(value) = read_varint(header, &mut offset) else {
                    break;
                };
                if field_number == 1 {
                    if !(1..=100).contains(&value) {
                        return false;
                    }
                    saw_ir_version = true;
                }
                valid_fields += 1;
            }
            1 => {
                if offset + 8 > header.len() {
                    break;
                }
                offset += 8;
                valid_fields += 1;
            }
            2 => {
                let Some(length) = read_varint(header, &mut offset) else {
                    break;
                };
                if length > file_size {
                    return false;
                }
                valid_fields += 1;
                if length > (header.len() - offset) as u64 {
                    break;
                }
                offset += length as usize;
            }
            5 => {
                if offset + 4 > header.len() {
                    break;
                }
                offset += 4;
                valid_fields += 1;
            }
            _ => return false,
        }
    }
    saw_ir_version || valid_fields >= 2
}

pub fn is_valid_onnx_file(path: &Path, min_bytes: u64) -> bool {
    let Ok(meta) = fs::metadata(path) else {
        return false;
    };
    if !meta.is_file() {
        return false;
    }
    let size = meta.len();
    if size < min_bytes || size < 16 {
        return false;
    }
    let Ok(mut file) = File::open(path) else {
        return false;
    };
    let want = (ONNX_HEADER_BYTES as u64).min(size) as usize;
    let mut header = vec![0u8; want];
    if file.read_exact(&mut header).is_err() {
        return false;
    }
    is_valid_onnx_header(&header, size, min_bytes)
}

pub fn is_valid_vocab_file(path: &Path) -> bool {
    let Ok(meta) = fs::metadata(path) else {
        return false;
    };
    if !meta.is_file() || meta.len() < GUESS_VOCAB_MIN_VALID_BYTES {
        return false;
    }
    let Ok(file) = File::open(path) else {
        return false;
    };
    let mut reader = BufReader::new(file);
    let mut line_buf = Vec::new();
    let mut count: usize = 0;
    let mut has_bert_unk = false;
    let mut has_bert_cls = false;
    let mut has_bert_sep = false;
    let mut has_sp_unk = false;
    let mut has_sp_bos = false;
    let mut has_sp_eos = false;

    loop {
        line_buf.clear();
        match reader.read_until(b'\n', &mut line_buf) {
            Ok(0) => break,
            Ok(_) => {
                if count < 256 {
                    let text = String::from_utf8_lossy(&line_buf);
                    match text.trim() {
                        "[UNK]" => has_bert_unk = true,
                        "[CLS]" => has_bert_cls = true,
                        "[SEP]" => has_bert_sep = true,
                        "<unk>" => has_sp_unk = true,
                        "<s>" => has_sp_bos = true,
                        "</s>" => has_sp_eos = true,
                        _ => {}
                    }
                }
                count += 1;
            }
            Err(_) => return false,
        }
    }
    count >= GUESS_VOCAB_MIN_TOKENS
        && ((has_bert_unk && has_bert_cls && has_bert_sep)
            || (has_sp_unk && has_sp_bos && has_sp_eos))
}

fn active_csc_installed_bytes(models_dir: &Path) -> Option<u64> {
    // Match `linux/src/core/guess_model.cpp::resolveActiveGuessCscPaths` so standalone
    // NPU static QDQ installs keep 「启用智能预测」 enabled in Settings.
    let candidates = [
        (
            GUESS_QIDEBERTA_NPU_MODEL_FILE_NAME,
            GUESS_QIDEBERTA_VOCAB_FILE_NAME,
        ),
        (
            GUESS_QIDEBERTA_MODEL_FILE_NAME,
            GUESS_QIDEBERTA_VOCAB_FILE_NAME,
        ),
        (GUESS_NPU_MODEL_FILE_NAME, GUESS_VOCAB_FILE_NAME),
        (GUESS_MODEL_FILE_NAME, GUESS_VOCAB_FILE_NAME),
    ];
    for (model_name, vocab_name) in candidates {
        let model_path = models_dir.join(model_name);
        let vocab_path = models_dir.join(vocab_name);
        if is_valid_onnx_file(&model_path, GUESS_MODEL_MIN_VALID_BYTES)
            && is_valid_vocab_file(&vocab_path)
        {
            let m = fs::metadata(&model_path).map(|x| x.len()).unwrap_or(0);
            let v = fs::metadata(&vocab_path).map(|x| x.len()).unwrap_or(0);
            return Some(m.saturating_add(v));
        }
    }
    None
}

pub fn inspect_guess_status(models_dir: &Path) -> GuessDiskStatus {
    if let Some(csc_bytes) = active_csc_installed_bytes(models_dir) {
        return GuessDiskStatus::Installed { bytes: csc_bytes };
    }
    let mut partial = 0u64;
    for part_name in [
        GUESS_MODEL_PART_FILE_NAME,
        GUESS_NPU_MODEL_PART_FILE_NAME,
        GUESS_QIDEBERTA_NPU_MODEL_PART_FILE_NAME,
    ] {
        let part_path = models_dir.join(part_name);
        if let Ok(meta) = fs::metadata(&part_path) {
            if meta.is_file() {
                partial = partial.saturating_add(meta.len());
            }
        }
    }
    for model_name in [
        GUESS_MODEL_FILE_NAME,
        GUESS_NPU_MODEL_FILE_NAME,
        GUESS_QIDEBERTA_MODEL_FILE_NAME,
        GUESS_QIDEBERTA_NPU_MODEL_FILE_NAME,
    ] {
        let model_path = models_dir.join(model_name);
        if is_valid_onnx_file(&model_path, GUESS_MODEL_MIN_VALID_BYTES) {
            if let Ok(meta) = fs::metadata(&model_path) {
                partial = partial.saturating_add(meta.len());
            }
        }
    }
    if partial > 0 {
        return GuessDiskStatus::Partial { bytes: partial };
    }
    GuessDiskStatus::NotInstalled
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

fn download_small_file<V>(
    agent: &ureq::Agent,
    urls: &[&str],
    part_path: &Path,
    final_path: &Path,
    label: &str,
    cancel: &AtomicBool,
    validator: V,
) -> Result<bool, String>
where
    V: Fn(&Path) -> bool,
{
    if validator(final_path) {
        return Ok(true);
    }
    let mut last_error = format!("{label}下载失败");

    for url in urls {
        if cancel.load(Ordering::Relaxed) {
            return Ok(false);
        }
        let resp = match agent.get(url).call() {
            Ok(r) => r,
            Err(ureq::Error::Status(code, _)) => {
                last_error = format!("{label}下载源返回 HTTP {code}");
                continue;
            }
            Err(e) => {
                last_error = format!("下载{label}连接失败：{e}");
                continue;
            }
        };
        if resp.status() != 200 {
            last_error = format!("{label}下载源返回异常状态 HTTP {}", resp.status());
            continue;
        }
        let mut file = match OpenOptions::new()
            .create(true)
            .write(true)
            .truncate(true)
            .open(part_path)
        {
            Ok(f) => f,
            Err(e) => {
                last_error = format!("创建{label}临时文件失败：{e}");
                continue;
            }
        };
        let mut reader = resp.into_reader();
        let mut buf = vec![0u8; 16 * 1024];
        let mut io_failed = false;
        loop {
            if cancel.load(Ordering::Relaxed) {
                drop(file);
                let _ = fs::remove_file(part_path);
                return Ok(false);
            }
            match reader.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    if let Err(e) = file.write_all(&buf[..n]) {
                        last_error = format!("写入{label}失败：{e}");
                        io_failed = true;
                        break;
                    }
                }
                Err(e) => {
                    last_error = format!("读取{label}中断：{e}");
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
        if !validator(part_path) {
            let _ = fs::remove_file(part_path);
            last_error = format!("{label}校验未通过，已清理损坏缓存");
            continue;
        }
        replace_file_with_retry(part_path, final_path)?;
        return Ok(true);
    }

    Err(last_error)
}

#[allow(clippy::too_many_arguments)]
fn download_resumable_binary<V, F>(
    agent: &ureq::Agent,
    urls: &[&str],
    part_path: &Path,
    final_path: &Path,
    approx_bytes: u64,
    progress_base: u64,
    progress_grand_total: u64,
    cancel: &AtomicBool,
    validator: V,
    on_progress: &mut F,
) -> Result<Option<u64>, String>
where
    V: Fn(&Path) -> bool,
    F: FnMut(u64, u64, u64),
{
    if validator(final_path) {
        let len = fs::metadata(final_path).map(|m| m.len()).unwrap_or(0);
        return Ok(Some(len));
    }
    let mut last_error = String::from("所有镜像源均下载失败");
    for url in urls {
        if cancel.load(Ordering::Relaxed) {
            return Ok(None);
        }

        let mut existing = fs::metadata(part_path)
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
                let _ = fs::remove_file(part_path);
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
                .unwrap_or(approx_bytes);
            (existing, total)
        } else if status == 200 {
            let total = content_len.unwrap_or(approx_bytes);
            (0u64, total)
        } else {
            last_error = format!("下载源返回异常状态 HTTP {status}");
            continue;
        };

        let mut file = if start_offset > 0 {
            match OpenOptions::new().write(true).open(part_path) {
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
                .open(part_path)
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

        let grand_total = progress_grand_total.max(progress_base.saturating_add(expected_total));
        on_progress(progress_base.saturating_add(downloaded), grand_total, 0);

        let mut io_failed = false;
        loop {
            if cancel.load(Ordering::Relaxed) {
                let _ = file.flush();
                return Ok(None);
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
                        on_progress(
                            progress_base.saturating_add(downloaded),
                            grand_total,
                            speed_bps,
                        );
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

        if !validator(part_path) {
            let _ = fs::remove_file(part_path);
            last_error = "模型文件校验未通过，已清理损坏缓存".to_string();
            continue;
        }

        replace_file_with_retry(part_path, final_path)?;
        return Ok(Some(downloaded));
    }

    Err(last_error)
}

/// Download the optional correction model. Candidate ranking ships with the app.
pub fn download_guess_model<F>(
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

    let csc_ready = active_csc_installed_bytes(models_dir).is_some();

    let model_part = guess_model_part_path(models_dir);
    let model_final = guess_model_file_path(models_dir);
    let vocab_part = guess_vocab_part_path(models_dir);
    let vocab_final = guess_vocab_file_path(models_dir);

    let initial_part = fs::metadata(&model_part).map(|m| m.len()).unwrap_or(0);
    let needed_total = GUESS_TOTAL_APPROX_BYTES;
    let needed_free = GUESS_REQUIRED_FREE_BYTES.saturating_sub(initial_part);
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

    if !csc_ready {
        if !download_small_file(
            &agent,
            &vocab_mirror_urls(),
            &vocab_part,
            &vocab_final,
            "词表文件",
            cancel,
            is_valid_vocab_file,
        )? {
            let cur = fs::metadata(&model_part).map(|m| m.len()).unwrap_or(0);
            return Ok(DownloadOutcome::Paused {
                downloaded: cur,
                total: needed_total,
            });
        }
        match download_resumable_binary(
            &agent,
            &model_mirror_urls(),
            &model_part,
            &model_final,
            GUESS_MODEL_APPROX_BYTES,
            0,
            needed_total,
            cancel,
            |p| is_valid_onnx_file(p, GUESS_MODEL_MIN_VALID_BYTES),
            &mut on_progress,
        )? {
            Some(_) => {}
            None => {
                let cur = fs::metadata(&model_part).map(|m| m.len()).unwrap_or(0);
                return Ok(DownloadOutcome::Paused {
                    downloaded: cur,
                    total: needed_total,
                });
            }
        }
    }

    let final_bytes = match inspect_guess_status(models_dir) {
        GuessDiskStatus::Installed { bytes, .. } => bytes,
        _ => needed_total,
    };
    on_progress(final_bytes, final_bytes, 0);
    Ok(DownloadOutcome::Completed { bytes: final_bytes })
}

fn remove_file_with_retry(path: &Path) -> Result<(), String> {
    if !path.exists() {
        return Ok(());
    }
    for attempt in 0..15 {
        match fs::remove_file(path) {
            Ok(()) => return Ok(()),
            Err(e) => {
                if !path.exists() {
                    return Ok(());
                }
                if attempt == 14 {
                    return Err(format!(
                        "智能预测已停用，但文件仍被后台占用（{e}），请稍后重试"
                    ));
                }
                std::thread::sleep(Duration::from_millis(200));
            }
        }
    }
    Ok(())
}

/// Deletes all CSC & reranker model files (including static NPU QDQ variants) and `.part` caches.
/// Retries briefly so Windows `ZheGuangServer.exe` can release its ONNX Runtime sessions first.
pub fn delete_guess_files_with_retry(models_dir: &Path) -> Result<(), String> {
    for part in [
        guess_model_part_path(models_dir),
        models_dir.join(GUESS_NPU_MODEL_PART_FILE_NAME),
        models_dir.join(GUESS_QIDEBERTA_NPU_MODEL_PART_FILE_NAME),
        guess_vocab_part_path(models_dir),
        guess_reranker_model_part_path(models_dir),
        guess_reranker_vocab_part_path(models_dir),
        guess_reranker_config_part_path(models_dir),
    ] {
        if part.exists() {
            let _ = fs::remove_file(&part);
        }
    }
    remove_file_with_retry(&guess_model_file_path(models_dir))?;
    remove_file_with_retry(&models_dir.join(GUESS_NPU_MODEL_FILE_NAME))?;
    remove_file_with_retry(&guess_vocab_file_path(models_dir))?;
    remove_file_with_retry(&models_dir.join(GUESS_QIDEBERTA_MODEL_FILE_NAME))?;
    remove_file_with_retry(&models_dir.join(GUESS_QIDEBERTA_NPU_MODEL_FILE_NAME))?;
    remove_file_with_retry(&models_dir.join(GUESS_QIDEBERTA_VOCAB_FILE_NAME))?;
    remove_file_with_retry(&guess_reranker_model_path(models_dir))?;
    remove_file_with_retry(&guess_reranker_vocab_path(models_dir))?;
    remove_file_with_retry(&guess_reranker_config_path(models_dir))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_valid_onnx_prefix() -> Vec<u8> {
        let mut buf = Vec::new();
        buf.extend_from_slice(&[0x08, 0x08]);
        buf.extend_from_slice(&[0x12, 0x07]);
        buf.extend_from_slice(b"pytorch");
        buf.extend_from_slice(&[0x1A, 0x03]);
        buf.extend_from_slice(b"2.2");
        buf.extend_from_slice(&[0x22, 0x02, b'v', b'1']);
        buf
    }

    #[test]
    fn onnx_header_validation_matches_android_and_cpp() {
        let hdr = make_valid_onnx_prefix();
        assert!(hdr.len() >= 16);
        assert!(is_valid_onnx_header(
            &hdr,
            GUESS_MODEL_MIN_VALID_BYTES,
            GUESS_MODEL_MIN_VALID_BYTES
        ));
        assert!(!is_valid_onnx_header(
            &hdr,
            GUESS_MODEL_MIN_VALID_BYTES - 1,
            GUESS_MODEL_MIN_VALID_BYTES
        ));
        assert!(!is_valid_onnx_header(
            b"<!DOCTYPE html><html><body>502</body></html>",
            GUESS_MODEL_MIN_VALID_BYTES,
            GUESS_MODEL_MIN_VALID_BYTES
        ));
        assert!(!is_valid_onnx_header(
            b"{\"error\":\"not found\",\"code\":404}",
            GUESS_MODEL_MIN_VALID_BYTES,
            GUESS_MODEL_MIN_VALID_BYTES
        ));
        let mut bad_ir = hdr.clone();
        bad_ir[1] = 120;
        assert!(!is_valid_onnx_header(
            &bad_ir,
            GUESS_MODEL_MIN_VALID_BYTES,
            GUESS_MODEL_MIN_VALID_BYTES
        ));
        let mut bad_wire = vec![0x0B; 24];
        bad_wire[0] = 0x0B;
        assert!(!is_valid_onnx_header(
            &bad_wire,
            GUESS_MODEL_MIN_VALID_BYTES,
            GUESS_MODEL_MIN_VALID_BYTES
        ));
    }

    #[test]
    fn vocab_file_validation_checks_bert_and_sentencepiece_tokens() {
        let tmp = std::env::temp_dir().join(format!(
            "zg_guess_vocab_test_{}",
            std::process::id()
        ));
        let _ = fs::create_dir_all(&tmp);
        let good = tmp.join("vocab_good.txt");
        let mut content = String::from("[PAD]\n[UNK]\n[CLS]\n[SEP]\n[MASK]\n");
        for i in 5..GUESS_VOCAB_MIN_TOKENS {
            content.push_str(&format!("tok_{i}\n"));
        }
        fs::write(&good, &content).unwrap();
        assert!(is_valid_vocab_file(&good));

        // QiDeBERTa SentencePiece vocab format
        let sp = tmp.join("vocab_sp.txt");
        let mut sp_content = String::from("<unk>\n<s>\n</s>\n<pad>\n<mask>\n");
        for i in 5..GUESS_VOCAB_MIN_TOKENS {
            sp_content.push_str(&format!("tok_{i}\n"));
        }
        fs::write(&sp, &sp_content).unwrap();
        assert!(is_valid_vocab_file(&sp));

        let missing_sep = tmp.join("vocab_no_sep.txt");
        fs::write(&missing_sep, content.replace("[SEP]", "[OTHER]")).unwrap();
        assert!(!is_valid_vocab_file(&missing_sep));

        let too_small = tmp.join("vocab_small.txt");
        fs::write(&too_small, "[PAD]\n[UNK]\n[CLS]\n[SEP]\n").unwrap();
        assert!(!is_valid_vocab_file(&too_small));

        let _ = fs::remove_dir_all(&tmp);
    }

    #[test]
    fn mirror_order_and_content_range_parsing() {
        assert_eq!(model_mirror_urls()[0], MIRROR_HF_MODEL);
        assert_eq!(vocab_mirror_urls()[0], MIRROR_HF_VOCAB);
        assert_eq!(
            parse_content_range_total("bytes 0-99/103079215"),
            Some(103_079_215)
        );
        assert_eq!(parse_content_range_total("bytes 0-99/*"), None);
    }

    #[test]
    fn standalone_npu_qdq_models_are_detected_and_deleted() {
        let tmp = std::env::temp_dir().join(format!(
            "zg_guess_npu_qdq_test_{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&tmp);
        fs::create_dir_all(&tmp).unwrap();

        let write_fake_onnx = |path: &Path| {
            let mut f = File::create(path).unwrap();
            let mut hdr = make_valid_onnx_prefix();
            // Append field 7 (graph, wire_type=2, tag=0x3A) with payload spanning past 512-byte header.
            hdr.extend_from_slice(&[0x3A, 0x80, 0x08]);
            f.write_all(&hdr).unwrap();
            f.set_len(GUESS_MODEL_MIN_VALID_BYTES).unwrap();
        };
        let write_bert_vocab = |path: &Path| {
            let mut content = String::from("[PAD]\n[UNK]\n[CLS]\n[SEP]\n[MASK]\n");
            for i in 5..GUESS_VOCAB_MIN_TOKENS {
                content.push_str(&format!("tok_{i}\n"));
            }
            fs::write(path, content).unwrap();
        };
        let write_sp_vocab = |path: &Path| {
            let mut content = String::from("<unk>\n<s>\n</s>\n<pad>\n<mask>\n");
            for i in 5..GUESS_VOCAB_MIN_TOKENS {
                content.push_str(&format!("tok_{i}\n"));
            }
            fs::write(path, content).unwrap();
        };

        // 1. Standalone macbert4csc-npu-qdq.onnx + vocab.txt
        let mac_npu = tmp.join(GUESS_NPU_MODEL_FILE_NAME);
        let mac_vocab = tmp.join(GUESS_VOCAB_FILE_NAME);
        write_fake_onnx(&mac_npu);
        assert!(matches!(
            inspect_guess_status(&tmp),
            GuessDiskStatus::Partial { .. }
        ));
        write_bert_vocab(&mac_vocab);
        assert!(matches!(
            inspect_guess_status(&tmp),
            GuessDiskStatus::Installed { bytes } if bytes > GUESS_MODEL_MIN_VALID_BYTES
        ));

        // Deletion must also remove macbert4csc-npu-qdq.onnx
        delete_guess_files_with_retry(&tmp).unwrap();
        assert!(!mac_npu.exists());
        assert!(!mac_vocab.exists());
        assert_eq!(inspect_guess_status(&tmp), GuessDiskStatus::NotInstalled);

        // 2. Standalone qideberta-csc-npu-qdq.onnx + qideberta-vocab.txt
        let qi_npu = tmp.join(GUESS_QIDEBERTA_NPU_MODEL_FILE_NAME);
        let qi_vocab = tmp.join(GUESS_QIDEBERTA_VOCAB_FILE_NAME);
        write_fake_onnx(&qi_npu);
        write_sp_vocab(&qi_vocab);
        assert!(matches!(
            inspect_guess_status(&tmp),
            GuessDiskStatus::Installed { bytes } if bytes > GUESS_MODEL_MIN_VALID_BYTES
        ));

        delete_guess_files_with_retry(&tmp).unwrap();
        assert!(!qi_npu.exists());
        assert!(!qi_vocab.exists());
        assert_eq!(inspect_guess_status(&tmp), GuessDiskStatus::NotInstalled);

        // 3. Invalid HTML payload masquerading as macbert4csc-npu-qdq.onnx is rejected
        {
            let mut f = File::create(&mac_npu).unwrap();
            f.write_all(b"<html>502 Bad Gateway</html>").unwrap();
            f.set_len(GUESS_MODEL_MIN_VALID_BYTES).unwrap();
        }
        write_bert_vocab(&mac_vocab);
        assert_eq!(inspect_guess_status(&tmp), GuessDiskStatus::NotInstalled);

        let _ = fs::remove_dir_all(&tmp);
    }

    #[test]
    fn build_download_agent_succeeds() {
        let agent = build_download_agent();
        assert!(agent.is_ok(), "download agent should configure TLS cleanly");
    }
}
