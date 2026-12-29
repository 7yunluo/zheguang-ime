// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Desktop speech model catalog, pure-Rust tar.bz2 extraction, resumable multi-mirror
// HTTPS downloader, online ASR presets & probe, microphone enumeration & live level test,
// and custom voice correction rules persistence.

use crate::grammar_model::{available_disk_bytes, format_bytes, DownloadOutcome};
use crate::guess_model::is_valid_onnx_file;
use crate::paths::{read_text_file, write_file_atomically};
use crate::platform::{resolve_sibling_executable, SPEECH_EXE_NAME};
use crate::updater::sha256_file_hex;
use base64::Engine as _;
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::fs::{self, File, OpenOptions};
use std::io::{BufRead, BufReader, Read, Seek, SeekFrom, Write};
use std::path::{Component, Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const CONNECT_TIMEOUT_SECS: u64 = 15;
const READ_TIMEOUT_SECS: u64 = 60;
const PROBE_TIMEOUT_SECS: u64 = 25;
const CHUNK_BYTES: usize = 64 * 1024;
const ARCHIVE_PART_NAME: &str = ".archive.tar.bz2.part";
const EXTRACT_TMP_SUFFIX: &str = ".extracting";

pub const MODEL_XASR_STREAMING: &str = "xasr-streaming-zh-en-punct-int8";
pub const MODEL_QWEN3_ASR: &str = "qwen3-asr-0.6B-int8";
pub const MODEL_XASR: &str = "xasr-zh-en-punct-int8";
pub const MODEL_SENSEVOICE: &str = "sensevoice-multilingual-int8";
pub const MODEL_DPDFNET2: &str = "denoise-dpdfnet2";

pub const COMMON_DIR_NAME: &str = "common";
pub const SILERO_VAD_FILE: &str = "silero_vad.onnx";
pub const GTCRN_SIMPLE_FILE: &str = "gtcrn_simple.onnx";

#[derive(Debug, Clone, Copy)]
pub struct SpeechModelFileSpec {
    pub rel_path: &'static str,
    pub urls: &'static [&'static str],
    pub sha256: &'static str,
    pub expected_bytes: u64,
    pub check_onnx_header: bool,
}

#[derive(Debug, Clone, Copy)]
pub struct SpeechModelSpec {
    pub id: &'static str,
    pub name: &'static str,
    pub badge: &'static str,
    pub description: &'static str,
    pub size_label: &'static str,
    pub is_asr: bool,
    pub archive_urls: &'static [&'static str],
    pub archive_sha256: &'static str,
    pub archive_expected_bytes: u64,
    pub required_free_bytes: u64,
    pub files: &'static [SpeechModelFileSpec],
}

pub const BASE_COMMON_FILES: &[SpeechModelFileSpec] = &[
    SpeechModelFileSpec {
        rel_path: SILERO_VAD_FILE,
        urls: &[
            "https://gh-proxy.com/https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
        ],
        sha256: "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
        expected_bytes: 643_854,
        check_onnx_header: true,
    },
    SpeechModelFileSpec {
        rel_path: GTCRN_SIMPLE_FILE,
        urls: &[
            "https://gh-proxy.com/https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx",
        ],
        sha256: "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534",
        expected_bytes: 0,
        check_onnx_header: true,
    },
];

pub const SPEECH_MODELS: &[SpeechModelSpec] = &[
    SpeechModelSpec {
        id: MODEL_XASR_STREAMING,
        name: "X-ASR 流式",
        badge: "推荐 · 轻量",
        description: "边说边出字，自带中英标点与热词加权，也作为双模型精校前端",
        size_label: "128 MB",
        is_asr: true,
        archive_urls: &[
            "https://gh-proxy.com/https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2",
        ],
        archive_sha256: "fa5f63d618e5a01526e275a358bb7772e403f84808a4769fba52cffd8160bf74",
        archive_expected_bytes: 133_895_136,
        required_free_bytes: 400 * 1024 * 1024,
        files: &[
            SpeechModelFileSpec {
                rel_path: "encoder.int8.onnx",
                urls: &[],
                sha256: "",
                expected_bytes: 155_278_641,
                check_onnx_header: true,
            },
            SpeechModelFileSpec {
                rel_path: "decoder.onnx",
                urls: &[],
                sha256: "",
                expected_bytes: 11_309_084,
                check_onnx_header: true,
            },
            SpeechModelFileSpec {
                rel_path: "joiner.int8.onnx",
                urls: &[],
                sha256: "",
                expected_bytes: 2_581_422,
                check_onnx_header: true,
            },
            SpeechModelFileSpec {
                rel_path: "tokens.txt",
                urls: &[],
                sha256: "",
                expected_bytes: 58_806,
                check_onnx_header: false,
            },
        ],
    },
    SpeechModelSpec {
        id: MODEL_QWEN3_ASR,
        name: "Qwen3-ASR 0.6B INT8",
        badge: "PC 高精度",
        description: "高精度大模型 / 双模型精校后端；建议 ≥ 8 GB 内存，推荐 16 GB+",
        size_label: "838 MB",
        is_asr: true,
        archive_urls: &[
            "https://gh-proxy.com/https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25.tar.bz2",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25.tar.bz2",
        ],
        archive_sha256: "",
        archive_expected_bytes: 878_702_423,
        required_free_bytes: 2_200 * 1024 * 1024,
        files: &[
            SpeechModelFileSpec {
                rel_path: "conv_frontend.onnx",
                urls: &[],
                sha256: "",
                expected_bytes: 0,
                check_onnx_header: true,
            },
            SpeechModelFileSpec {
                rel_path: "encoder.int8.onnx",
                urls: &[],
                sha256: "",
                expected_bytes: 0,
                check_onnx_header: true,
            },
            SpeechModelFileSpec {
                rel_path: "decoder.int8.onnx",
                urls: &[],
                sha256: "",
                expected_bytes: 0,
                check_onnx_header: true,
            },
            SpeechModelFileSpec {
                rel_path: "tokenizer/vocab.json",
                urls: &[],
                sha256: "",
                expected_bytes: 0,
                check_onnx_header: false,
            },
        ],
    },
    SpeechModelSpec {
        id: MODEL_XASR,
        name: "X-ASR 非流式",
        badge: "",
        description: "停顿或松手后整句精校，自带中英标点与热词",
        size_label: "130 MB",
        is_asr: true,
        archive_urls: &[
            "https://www.modelscope.cn/models/Cyletix/cyime-model/resolve/master/sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2",
        ],
        archive_sha256: "5d02c36d7b44e886b7c8f0d8e051f8713acab96c264bb6ef9e718be39a6a2224",
        archive_expected_bytes: 136_396_739,
        required_free_bytes: 400 * 1024 * 1024,
        files: &[
            SpeechModelFileSpec {
                rel_path: "encoder-epoch-99-avg-1.int8.onnx",
                urls: &[],
                sha256: "",
                expected_bytes: 161_015_713,
                check_onnx_header: true,
            },
            SpeechModelFileSpec {
                rel_path: "decoder-epoch-99-avg-1.onnx",
                urls: &[],
                sha256: "",
                expected_bytes: 11_309_084,
                check_onnx_header: true,
            },
            SpeechModelFileSpec {
                rel_path: "joiner-epoch-99-avg-1.int8.onnx",
                urls: &[],
                sha256: "",
                expected_bytes: 2_581_422,
                check_onnx_header: true,
            },
            SpeechModelFileSpec {
                rel_path: "tokens.txt",
                urls: &[],
                sha256: "",
                expected_bytes: 58_806,
                check_onnx_header: false,
            },
        ],
    },
    SpeechModelSpec {
        id: MODEL_SENSEVOICE,
        name: "SenseVoice 多语",
        badge: "",
        description: "中、英、粤、日、韩多语识别，自带标点",
        size_label: "228 MB",
        is_asr: true,
        archive_urls: &[],
        archive_sha256: "",
        archive_expected_bytes: 0,
        required_free_bytes: 320 * 1024 * 1024,
        files: &[
            SpeechModelFileSpec {
                rel_path: "model.int8.onnx",
                urls: &[
                    "https://www.modelscope.cn/models/Cyletix/cyime-model/resolve/master/sensevoice-multilingual-int8-2365baeacb50-model.int8.onnx",
                    "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/model.int8.onnx",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/model.int8.onnx",
                    "https://github.com/Cyletix/CyIME/releases/download/models/sensevoice-multilingual-int8-2365baeacb50-model.int8.onnx",
                ],
                sha256: "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51",
                expected_bytes: 239_233_841,
                check_onnx_header: true,
            },
            SpeechModelFileSpec {
                rel_path: "tokens.txt",
                urls: &[
                    "https://www.modelscope.cn/models/Cyletix/cyime-model/resolve/master/sensevoice-multilingual-int8-2365baeacb50-tokens.txt",
                    "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/tokens.txt",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/tokens.txt",
                    "https://github.com/Cyletix/CyIME/releases/download/models/sensevoice-multilingual-int8-2365baeacb50-tokens.txt",
                ],
                sha256: "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
                expected_bytes: 315_894,
                check_onnx_header: false,
            },
        ],
    },
    SpeechModelSpec {
        id: MODEL_DPDFNET2,
        name: "DPDFNet 2 增强降噪",
        badge: "可选",
        description: "增强降噪模型，装好自动替换默认的 GTCRN",
        size_label: "9.8 MB",
        is_asr: false,
        archive_urls: &[],
        archive_sha256: "",
        archive_expected_bytes: 0,
        required_free_bytes: 40 * 1024 * 1024,
        files: &[SpeechModelFileSpec {
            rel_path: "dpdfnet2.onnx",
            urls: &[
                "https://gh-proxy.com/https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/dpdfnet2.onnx",
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/dpdfnet2.onnx",
            ],
            sha256: "ce35d6025fc71df0ef10d1540e1b7916837bbfe5f6896deb744508d2cad487a9",
            expected_bytes: 10_249_356,
            check_onnx_header: true,
        }],
    },
];

pub fn find_model_spec(id: &str) -> Option<&'static SpeechModelSpec> {
    SPEECH_MODELS.iter().find(|s| s.id == id)
}

pub fn common_models_dir(root_dir: &Path) -> PathBuf {
    root_dir.join(COMMON_DIR_NAME)
}

pub fn model_dir(root_dir: &Path, model_id: &str) -> PathBuf {
    root_dir.join(model_id)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VoiceModelDiskStatus {
    NotInstalled,
    Partial { bytes: u64 },
    Installed { bytes: u64 },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum VoiceModelUiState {
    Idle,
    Downloading {
        stage: String,
        downloaded: u64,
        total: u64,
        speed_bps: u64,
    },
    Extracting,
    Deleting,
    Failed {
        message: String,
    },
}

#[derive(Debug, Clone)]
pub enum VoiceDownloadProgress {
    Downloading {
        stage: String,
        downloaded: u64,
        total: u64,
        speed_bps: u64,
    },
    Extracting,
}

fn dir_total_bytes(dir: &Path) -> u64 {
    let mut total = 0u64;
    let Ok(entries) = fs::read_dir(dir) else {
        return 0;
    };
    for entry in entries.flatten() {
        let p = entry.path();
        let Ok(meta) = entry.metadata() else {
            continue;
        };
        if meta.is_file() {
            total = total.saturating_add(meta.len());
        } else if meta.is_dir() {
            total = total.saturating_add(dir_total_bytes(&p));
        }
    }
    total
}

fn is_file_spec_present(dir: &Path, spec: &SpeechModelFileSpec) -> bool {
    let p = dir.join(spec.rel_path);
    let Ok(meta) = fs::metadata(&p) else {
        return false;
    };
    if !meta.is_file() || meta.len() == 0 {
        return false;
    }
    if spec.expected_bytes > 0 && meta.len() != spec.expected_bytes {
        return false;
    }
    true
}

pub fn is_base_models_ready(root_dir: &Path) -> bool {
    let dir = common_models_dir(root_dir);
    BASE_COMMON_FILES.iter().all(|f| is_file_spec_present(&dir, f))
}

pub fn base_models_status_text(root_dir: &Path) -> String {
    let dir = common_models_dir(root_dir);
    let vad_ok = is_file_spec_present(&dir, &BASE_COMMON_FILES[0]);
    let gtcrn_ok = is_file_spec_present(&dir, &BASE_COMMON_FILES[1]);
    if vad_ok && gtcrn_ok {
        "基础组件已就绪（Silero VAD + GTCRN 降噪）".to_string()
    } else if vad_ok {
        "待补全：GTCRN 降噪模型（下载任一离线语音模型时自动拉取）".to_string()
    } else if gtcrn_ok {
        "待补全：Silero VAD 语音检测（下载任一离线语音模型时自动拉取）".to_string()
    } else {
        "尚未下载（下载任一离线语音模型时将自动下载 Silero VAD + GTCRN 降噪组件）".to_string()
    }
}

fn npu_qdq_alternates(model_id: &str, rel_path: &str) -> &'static [&'static str] {
    match (model_id, rel_path) {
        (MODEL_XASR_STREAMING, "encoder.int8.onnx") => &["encoder.npu.qdq.onnx"],
        (MODEL_XASR, "encoder-epoch-99-avg-1.int8.onnx") => {
            &["encoder-epoch-99-avg-1.npu.qdq.onnx", "encoder.npu.qdq.onnx"]
        }
        (MODEL_SENSEVOICE, "model.int8.onnx") => &["model.npu.qdq.onnx"],
        (MODEL_QWEN3_ASR, "conv_frontend.onnx") => &["conv_frontend.npu.qdq.onnx"],
        (MODEL_QWEN3_ASR, "encoder.int8.onnx") => &["encoder.npu.qdq.onnx"],
        (MODEL_QWEN3_ASR, "decoder.int8.onnx") => &["decoder.npu.qdq.onnx"],
        _ => &[],
    }
}

fn satisfied_model_file_path(
    dir: &Path,
    model_id: &str,
    spec: &SpeechModelFileSpec,
) -> Option<PathBuf> {
    if is_file_spec_present(dir, spec) {
        return Some(dir.join(spec.rel_path));
    }
    for alt in npu_qdq_alternates(model_id, spec.rel_path) {
        let p = dir.join(alt);
        if is_valid_onnx_file(&p, 1024) {
            return Some(p);
        }
    }
    None
}

pub fn is_model_ready(root_dir: &Path, spec: &SpeechModelSpec) -> bool {
    let dir = model_dir(root_dir, spec.id);
    spec.files
        .iter()
        .all(|f| satisfied_model_file_path(&dir, spec.id, f).is_some())
}

pub fn inspect_model_status(root_dir: &Path, spec: &SpeechModelSpec) -> VoiceModelDiskStatus {
    let dir = model_dir(root_dir, spec.id);
    if is_model_ready(root_dir, spec) {
        let bytes = dir_total_bytes(&dir);
        return VoiceModelDiskStatus::Installed { bytes };
    }
    let mut partial = 0u64;
    if !spec.archive_urls.is_empty() {
        let part = dir.join(ARCHIVE_PART_NAME);
        if let Ok(meta) = fs::metadata(&part) {
            if meta.is_file() {
                partial = partial.saturating_add(meta.len());
            }
        }
    } else {
        for f in spec.files {
            let part_p = dir.join(format!("{}.part", f.rel_path));
            if let Ok(meta) = fs::metadata(&part_p) {
                if meta.is_file() {
                    partial = partial.saturating_add(meta.len());
                }
            }
            if let Some(present_path) = satisfied_model_file_path(&dir, spec.id, f) {
                if let Ok(meta) = fs::metadata(&present_path) {
                    partial = partial.saturating_add(meta.len());
                }
            }
        }
    }
    if partial > 0 {
        VoiceModelDiskStatus::Partial { bytes: partial }
    } else {
        VoiceModelDiskStatus::NotInstalled
    }
}

fn build_http_agent(read_timeout_secs: u64) -> Result<ureq::Agent, String> {
    let builder = ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(CONNECT_TIMEOUT_SECS))
        .timeout_read(Duration::from_secs(read_timeout_secs))
        .redirects(8)
        .user_agent("ZheGuang-IME-Desktop");
    #[cfg(windows)]
    let builder = {
        // Explicit Schannel TlsConnector required for ureq 2.x native-tls on Windows.
        let connector = native_tls::TlsConnector::new()
            .map_err(|e| format!("初始化系统 HTTPS 组件失败：{e}"))?;
        builder.tls_connector(Arc::new(connector))
    };
    Ok(builder.build())
}

fn parse_content_range_total(header: &str) -> Option<u64> {
    let (_, total_part) = header.rsplit_once('/')?;
    let trimmed = total_part.trim();
    if trimmed == "*" {
        return None;
    }
    trimmed.parse::<u64>().ok()
}

fn replace_file_with_retry(src: &Path, dst: &Path) -> Result<(), String> {
    if let Some(parent) = dst.parent() {
        let _ = fs::create_dir_all(parent);
    }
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

fn replace_dir_with_retry(src: &Path, dst: &Path) -> Result<(), String> {
    if let Some(parent) = dst.parent() {
        let _ = fs::create_dir_all(parent);
    }
    if dst.exists() {
        delete_dir_with_retry(dst)?;
    }
    for attempt in 0..15 {
        if fs::rename(src, dst).is_ok() {
            return Ok(());
        }
        if attempt == 14 {
            return Err("安装解压后的模型目录失败，请确认未被后台占用".to_string());
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    Ok(())
}

pub fn delete_dir_with_retry(dir: &Path) -> Result<(), String> {
    if !dir.exists() {
        return Ok(());
    }
    for attempt in 0..15 {
        match fs::remove_dir_all(dir) {
            Ok(()) => return Ok(()),
            Err(e) => {
                if !dir.exists() {
                    return Ok(());
                }
                if attempt == 14 {
                    return Err(format!(
                        "模型已标记停用，但文件仍被后台占用（{e}），请重启后台服务后再试"
                    ));
                }
                std::thread::sleep(Duration::from_millis(200));
            }
        }
    }
    Ok(())
}

fn verify_file_integrity(
    path: &Path,
    expected_bytes: u64,
    expected_sha256: &str,
    check_onnx_header: bool,
) -> Result<(), String> {
    let meta = fs::metadata(path).map_err(|e| format!("读取下载文件失败：{e}"))?;
    if !meta.is_file() || meta.len() == 0 {
        return Err("下载文件为空".to_string());
    }
    if expected_bytes > 0 && meta.len() != expected_bytes {
        return Err(format!(
            "文件大小不匹配（收到 {}，预期 {}）",
            format_bytes(meta.len()),
            format_bytes(expected_bytes)
        ));
    }
    if !expected_sha256.is_empty() {
        let actual = sha256_file_hex(path).map_err(|e| format!("校验 SHA-256 失败：{e}"))?;
        if !actual.eq_ignore_ascii_case(expected_sha256) {
            return Err("文件 SHA-256 校验未通过，已清理损坏缓存".to_string());
        }
    } else if check_onnx_header && !is_valid_onnx_file(path, 1024) {
        return Err("ONNX 模型文件头校验未通过，已清理损坏缓存".to_string());
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn download_file_resumable<F>(
    agent: &ureq::Agent,
    urls: &[&str],
    part_path: &Path,
    approx_bytes: u64,
    expected_bytes: u64,
    expected_sha256: &str,
    check_onnx_header: bool,
    stage: &str,
    progress_base: u64,
    progress_grand_total: u64,
    cancel: &AtomicBool,
    on_progress: &mut F,
) -> Result<Option<u64>, String>
where
    F: FnMut(VoiceDownloadProgress),
{
    if let Some(parent) = part_path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("无法创建下载目录：{e}"))?;
    }
    let mut last_error = String::from("所有镜像源均下载失败");
    let fallback_total = if expected_bytes > 0 {
        expected_bytes
    } else {
        approx_bytes
    };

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
                .unwrap_or(fallback_total);
            (existing, total)
        } else if status == 200 {
            let total = content_len.unwrap_or(fallback_total);
            (0u64, total)
        } else {
            last_error = format!("下载源返回异常状态 HTTP {status}");
            continue;
        };

        let mut file = if start_offset > 0 {
            match OpenOptions::new().write(true).open(part_path) {
                Ok(mut f) => {
                    if let Err(e) = f.seek(SeekFrom::Start(start_offset)) {
                        last_error = format!("定位临时文件失败：{e}");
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
        on_progress(VoiceDownloadProgress::Downloading {
            stage: stage.to_string(),
            downloaded: progress_base.saturating_add(downloaded),
            total: grand_total,
            speed_bps: 0,
        });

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
                        on_progress(VoiceDownloadProgress::Downloading {
                            stage: stage.to_string(),
                            downloaded: progress_base.saturating_add(downloaded),
                            total: grand_total,
                            speed_bps,
                        });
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

        if let Err(msg) = verify_file_integrity(
            part_path,
            expected_bytes,
            expected_sha256,
            check_onnx_header,
        ) {
            let _ = fs::remove_file(part_path);
            last_error = msg;
            continue;
        }

        return Ok(Some(downloaded));
    }

    Err(last_error)
}

fn sanitize_archive_rel_path(path: &Path) -> Option<PathBuf> {
    let mut parts = Vec::new();
    for comp in path.components() {
        match comp {
            Component::Normal(name) => {
                let s = name.to_string_lossy();
                if s.is_empty() || s.contains('\0') {
                    return None;
                }
                parts.push(name.to_os_string());
            }
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => return None,
        }
    }
    if parts.is_empty() {
        return None;
    }
    // Strip leading single top-level directory prefix (e.g. sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25/).
    let rel_parts = if parts.len() > 1 { &parts[1..] } else { &parts[..] };
    if rel_parts.is_empty() {
        return None;
    }
    // Skip test_wavs/ anywhere in the relative path.
    if rel_parts
        .iter()
        .any(|p| p.to_string_lossy().eq_ignore_ascii_case("test_wavs"))
    {
        return None;
    }
    let mut out = PathBuf::new();
    for p in rel_parts {
        out.push(p);
    }
    Some(out)
}

fn extract_tar_reader_safely<R: Read>(
    reader: R,
    dest_dir: &Path,
    cancel: &AtomicBool,
) -> Result<bool, String> {
    fs::create_dir_all(dest_dir).map_err(|e| format!("无法创建解压目录：{e}"))?;
    let mut archive = tar::Archive::new(reader);
    let entries = archive
        .entries()
        .map_err(|e| format!("读取压缩包目录失败：{e}"))?;

    for entry_res in entries {
        if cancel.load(Ordering::Relaxed) {
            return Ok(false);
        }
        let mut entry = entry_res.map_err(|e| format!("读取压缩包条目失败：{e}"))?;
        let entry_type = entry.header().entry_type();
        // Only extract regular files and directories (ignore symlinks/hardlinks/devices).
        if !entry_type.is_file() && !entry_type.is_dir() {
            continue;
        }
        let raw_path = entry
            .path()
            .map_err(|e| format!("解析压缩包路径失败：{e}"))?
            .into_owned();
        let Some(rel_path) = sanitize_archive_rel_path(&raw_path) else {
            continue;
        };
        let target = dest_dir.join(&rel_path);
        if entry_type.is_dir() {
            fs::create_dir_all(&target).map_err(|e| format!("创建子目录失败：{e}"))?;
        } else {
            if let Some(parent) = target.parent() {
                fs::create_dir_all(parent).map_err(|e| format!("创建目标子目录失败：{e}"))?;
            }
            let mut out = File::create(&target).map_err(|e| format!("创建解压文件失败：{e}"))?;
            std::io::copy(&mut entry, &mut out).map_err(|e| format!("解压文件失败：{e}"))?;
            out.flush().map_err(|e| format!("刷新解压文件失败：{e}"))?;
        }
    }
    Ok(true)
}

pub fn extract_tar_bz2_archive(
    archive_path: &Path,
    dest_dir: &Path,
    cancel: &AtomicBool,
) -> Result<bool, String> {
    let file = File::open(archive_path).map_err(|e| format!("打开压缩包失败：{e}"))?;
    let buffered = BufReader::with_capacity(CHUNK_BYTES, file);
    let decoder = bzip2_rs::DecoderReader::new(buffered);
    extract_tar_reader_safely(decoder, dest_dir, cancel)
}

fn ensure_base_models<F>(
    agent: &ureq::Agent,
    root_dir: &Path,
    cancel: &AtomicBool,
    on_progress: &mut F,
) -> Result<bool, String>
where
    F: FnMut(VoiceDownloadProgress),
{
    let dir = common_models_dir(root_dir);
    fs::create_dir_all(&dir).map_err(|e| format!("无法创建基础模型目录：{e}"))?;

    for f in BASE_COMMON_FILES {
        if is_file_spec_present(&dir, f) {
            continue;
        }
        let final_path = dir.join(f.rel_path);
        let part_path = dir.join(format!("{}.part", f.rel_path));
        let label = format!("正在下载基础组件 {}", f.rel_path);
        match download_file_resumable(
            agent,
            f.urls,
            &part_path,
            f.expected_bytes,
            f.expected_bytes,
            f.sha256,
            f.check_onnx_header,
            &label,
            0,
            f.expected_bytes,
            cancel,
            on_progress,
        )? {
            Some(_) => {
                replace_file_with_retry(&part_path, &final_path)?;
            }
            None => return Ok(false),
        }
    }
    Ok(true)
}

/// Downloads and validates a speech model (plus auto-downloading `common/silero_vad.onnx` and
/// `common/gtcrn_simple.onnx` first if missing and `spec.is_asr`).
pub fn download_speech_model<F>(
    root_dir: &Path,
    spec: &SpeechModelSpec,
    cancel: &AtomicBool,
    mut on_progress: F,
) -> Result<DownloadOutcome, String>
where
    F: FnMut(VoiceDownloadProgress),
{
    let dir = model_dir(root_dir, spec.id);
    fs::create_dir_all(&dir).map_err(|e| format!("无法创建模型目录：{e}"))?;

    let existing_partial = match inspect_model_status(root_dir, spec) {
        VoiceModelDiskStatus::Installed { bytes } => {
            return Ok(DownloadOutcome::Completed { bytes });
        }
        VoiceModelDiskStatus::Partial { bytes } => bytes,
        VoiceModelDiskStatus::NotInstalled => 0,
    };

    let needed_free = spec.required_free_bytes.saturating_sub(existing_partial);
    if let Some(avail) = available_disk_bytes(root_dir) {
        if avail < needed_free {
            return Err(format!(
                "磁盘剩余空间不足（当前可用 {}，建议至少保留 {}）",
                format_bytes(avail),
                format_bytes(needed_free)
            ));
        }
    }

    let agent = build_http_agent(READ_TIMEOUT_SECS)?;

    if spec.is_asr && !is_base_models_ready(root_dir) {
        if !ensure_base_models(&agent, root_dir, cancel, &mut on_progress)? {
            let cur = match inspect_model_status(root_dir, spec) {
                VoiceModelDiskStatus::Partial { bytes } => bytes,
                _ => 0,
            };
            return Ok(DownloadOutcome::Paused {
                downloaded: cur,
                total: spec.archive_expected_bytes,
            });
        }
    }

    if !spec.archive_urls.is_empty() {
        let part_path = dir.join(ARCHIVE_PART_NAME);
        let stage = format!("正在下载 {}", spec.name);
        let downloaded = match download_file_resumable(
            &agent,
            spec.archive_urls,
            &part_path,
            spec.archive_expected_bytes,
            spec.archive_expected_bytes,
            spec.archive_sha256,
            false,
            &stage,
            0,
            spec.archive_expected_bytes,
            cancel,
            &mut on_progress,
        )? {
            Some(n) => n,
            None => {
                let cur = fs::metadata(&part_path).map(|m| m.len()).unwrap_or(0);
                return Ok(DownloadOutcome::Paused {
                    downloaded: cur,
                    total: spec.archive_expected_bytes,
                });
            }
        };

        on_progress(VoiceDownloadProgress::Extracting);
        let extract_dir = root_dir.join(format!("{}{}", spec.id, EXTRACT_TMP_SUFFIX));
        if extract_dir.exists() {
            let _ = fs::remove_dir_all(&extract_dir);
        }
        let ok = extract_tar_bz2_archive(&part_path, &extract_dir, cancel)?;
        if !ok {
            let _ = fs::remove_dir_all(&extract_dir);
            return Ok(DownloadOutcome::Paused {
                downloaded,
                total: downloaded.max(spec.archive_expected_bytes),
            });
        }

        // Verify all required files exist in the extracted staging folder.
        for f in spec.files {
            if !is_file_spec_present(&extract_dir, f) {
                let _ = fs::remove_dir_all(&extract_dir);
                let _ = fs::remove_file(&part_path);
                return Err(format!("压缩包解压后缺少必要文件：{}", f.rel_path));
            }
            if f.check_onnx_header && !is_valid_onnx_file(&extract_dir.join(f.rel_path), 1024) {
                let _ = fs::remove_dir_all(&extract_dir);
                let _ = fs::remove_file(&part_path);
                return Err(format!("模型文件校验失败：{}", f.rel_path));
            }
        }

        replace_dir_with_retry(&extract_dir, &dir)?;
        let total_bytes = dir_total_bytes(&dir);
        return Ok(DownloadOutcome::Completed { bytes: total_bytes });
    }

    // Direct multi-file download
    let grand_total: u64 = spec.files.iter().map(|f| f.expected_bytes).sum();
    let mut base = 0u64;
    for f in spec.files {
        let final_path = dir.join(f.rel_path);
        let part_path = dir.join(format!("{}.part", f.rel_path));
        if let Some(existing_path) = satisfied_model_file_path(&dir, spec.id, f) {
            base = base.saturating_add(fs::metadata(&existing_path).map(|m| m.len()).unwrap_or(0));
            continue;
        }
        let stage = format!("正在下载 {}", f.rel_path);
        match download_file_resumable(
            &agent,
            f.urls,
            &part_path,
            f.expected_bytes,
            f.expected_bytes,
            f.sha256,
            f.check_onnx_header,
            &stage,
            base,
            grand_total,
            cancel,
            &mut on_progress,
        )? {
            Some(n) => {
                replace_file_with_retry(&part_path, &final_path)?;
                base = base.saturating_add(n);
            }
            None => {
                let cur = match inspect_model_status(root_dir, spec) {
                    VoiceModelDiskStatus::Partial { bytes } => bytes,
                    _ => base,
                };
                return Ok(DownloadOutcome::Paused {
                    downloaded: cur,
                    total: grand_total,
                });
            }
        }
    }

    let total_bytes = dir_total_bytes(&dir);
    Ok(DownloadOutcome::Completed { bytes: total_bytes })
}

// =========================================================================
// Online ASR Presets, Templates, Signature & Connection Test
// =========================================================================

pub const JSON_BODY_DASHSCOPE_COMPAT_ASR: &str =
    r#"{"model":"{{model}}","messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}}]}]}"#;
pub const JSON_BODY_DASHSCOPE_NATIVE_ASR: &str =
    r#"{"model":"{{model}}","input":{"messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"data:audio/wav;base64,{{audio_base64}}"}}]}]},"parameters":{"format":"wav"}}"#;
pub const JSON_BODY_CUSTOM_DEFAULT: &str =
    r#"{"model":"{{model}}","audio":"{{audio_base64}}","language":"{{language}}"}"#;

#[derive(Debug, Clone, Copy)]
pub struct OnlineAsrPreset {
    pub id: &'static str,
    pub label: &'static str,
    pub default_url: &'static str,
    pub default_model: &'static str,
    pub default_format: &'static str,
    pub default_json_body: &'static str,
    pub default_response_path: &'static str,
    pub requires_api_key: bool,
}

pub const ONLINE_ASR_PRESETS: &[OnlineAsrPreset] = &[
    OnlineAsrPreset {
        id: "openai",
        label: "OpenAI",
        default_url: "https://api.openai.com/v1/audio/transcriptions",
        default_model: "gpt-4o-mini-transcribe",
        default_format: "multipart",
        default_json_body: "",
        default_response_path: "text",
        requires_api_key: true,
    },
    OnlineAsrPreset {
        id: "groq",
        label: "Groq",
        default_url: "https://api.groq.com/openai/v1/audio/transcriptions",
        default_model: "whisper-large-v3-turbo",
        default_format: "multipart",
        default_json_body: "",
        default_response_path: "text",
        requires_api_key: true,
    },
    OnlineAsrPreset {
        id: "siliconflow",
        label: "SiliconFlow",
        default_url: "https://api.siliconflow.cn/v1/audio/transcriptions",
        default_model: "FunAudioLLM/SenseVoiceSmall",
        default_format: "multipart",
        default_json_body: "",
        default_response_path: "text",
        requires_api_key: true,
    },
    OnlineAsrPreset {
        id: "dashscope",
        label: "阿里百炼",
        default_url: "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
        default_model: "qwen3-asr-flash",
        default_format: "json",
        default_json_body: JSON_BODY_DASHSCOPE_COMPAT_ASR,
        default_response_path: "choices[0].message.content",
        requires_api_key: true,
    },
    OnlineAsrPreset {
        id: "qwen_token_plan",
        label: "千问 Token Plan",
        default_url: "https://token-plan.maas.qianwenaiapi.com/api/v1/services/aigc/multimodal-generation/generation",
        default_model: "qwen-audio-3.0-asr-flash",
        default_format: "json",
        default_json_body: JSON_BODY_DASHSCOPE_NATIVE_ASR,
        default_response_path: "text",
        requires_api_key: true,
    },
    OnlineAsrPreset {
        id: "custom",
        label: "自定义",
        default_url: "",
        default_model: "",
        default_format: "multipart",
        default_json_body: JSON_BODY_CUSTOM_DEFAULT,
        default_response_path: "text",
        requires_api_key: false,
    },
];

pub fn find_online_preset(id: &str) -> &'static OnlineAsrPreset {
    let lower = id.trim().to_ascii_lowercase();
    ONLINE_ASR_PRESETS
        .iter()
        .find(|p| p.id == lower)
        .unwrap_or(&ONLINE_ASR_PRESETS[0])
}

#[derive(Debug, Clone)]
pub struct OnlineAsrConfig {
    pub provider: String,
    pub api_key: String,
    pub url: String,
    pub model: String,
    pub format: String,
    pub json_body: String,
    pub response_path: String,
    pub prompt: String,
}

/// First 24 lowercase hex chars of SHA-256 over the online ASR configuration.
pub fn online_config_signature(cfg: &OnlineAsrConfig) -> String {
    let mut hasher = Sha256::new();
    for field in [
        cfg.provider.trim(),
        cfg.api_key.trim(),
        cfg.url.trim(),
        cfg.model.trim(),
        cfg.format.trim(),
        cfg.json_body.trim(),
        cfg.response_path.trim(),
    ] {
        hasher.update(field.as_bytes());
        hasher.update(b"\n");
    }
    let digest = hasher.finalize();
    let mut out = String::with_capacity(24);
    for b in &digest[..12] {
        use std::fmt::Write as _;
        let _ = write!(&mut out, "{b:02x}");
    }
    out
}

fn escape_json_str(value: &str) -> String {
    let mut out = String::with_capacity(value.len() + 8);
    for ch in value.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '"' => out.push_str("\\\""),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '\u{0008}' => out.push_str("\\b"),
            '\u{000C}' => out.push_str("\\f"),
            c if (c as u32) < 0x20 => {
                use std::fmt::Write as _;
                let _ = write!(&mut out, "\\u{:04x}", c as u32);
            }
            c => out.push(c),
        }
    }
    out
}

pub fn render_online_json_body(
    template: &str,
    model: &str,
    audio_base64: &str,
    language: &str,
    prompt: &str,
) -> String {
    template
        .replace("{{model}}", &escape_json_str(model))
        .replace("{{audio_base64}}", &escape_json_str(audio_base64))
        .replace("{{language}}", &escape_json_str(language))
        .replace("{{prompt}}", &escape_json_str(prompt))
}

fn encode_silence_wav(duration_ms: u32, sample_rate: u32) -> Vec<u8> {
    let samples = (sample_rate * duration_ms.max(100)) / 1000;
    let data_len = samples * 2;
    let mut out = Vec::with_capacity(44 + data_len as usize);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&(36u32 + data_len).to_le_bytes());
    out.extend_from_slice(b"WAVE");
    out.extend_from_slice(b"fmt ");
    out.extend_from_slice(&16u32.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&sample_rate.to_le_bytes());
    out.extend_from_slice(&(sample_rate * 2).to_le_bytes());
    out.extend_from_slice(&2u16.to_le_bytes());
    out.extend_from_slice(&16u16.to_le_bytes());
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data_len.to_le_bytes());
    out.resize(44 + data_len as usize, 0);
    out
}

fn extract_json_path<'a>(root: &'a Value, path: &str) -> Option<&'a Value> {
    let trimmed = path.trim();
    if trimmed.is_empty() {
        return Some(root);
    }
    let mut cur = root;
    let bytes = trimmed.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() {
        while i < bytes.len() && bytes[i] == b'.' {
            i += 1;
        }
        if i >= bytes.len() {
            break;
        }
        if bytes[i] == b'[' {
            let start = i + 1;
            let end = trimmed[start..].find(']')? + start;
            let idx_str = trimmed[start..end].trim();
            if let Ok(idx) = idx_str.parse::<usize>() {
                cur = cur.get(idx)?;
            } else {
                let k = idx_str.trim_matches(|c| c == '"' || c == '\'');
                cur = cur.get(k)?;
            }
            i = end + 1;
        } else {
            let start = i;
            while i < bytes.len() && bytes[i] != b'.' && bytes[i] != b'[' {
                i += 1;
            }
            let key = &trimmed[start..i];
            cur = cur.get(key)?;
        }
    }
    Some(cur)
}

fn is_empty_speech_http_400(body: &str) -> bool {
    let Ok(Value::Object(map)) = serde_json::from_str::<Value>(body.trim()) else {
        return false;
    };
    if map.is_empty() {
        return false;
    }
    for k in [
        "error",
        "err",
        "errcode",
        "err_code",
        "error_code",
        "code",
        "message",
        "msg",
        "detail",
        "errors",
    ] {
        if let Some(v) = map.get(k) {
            let non_empty = match v {
                Value::Null => false,
                Value::Bool(b) => *b,
                Value::Number(n) => n.as_f64().unwrap_or(0.0) != 0.0,
                Value::String(s) => !s.trim().is_empty(),
                Value::Array(a) => !a.is_empty(),
                Value::Object(o) => !o.is_empty(),
            };
            if non_empty {
                return false;
            }
        }
    }
    map.get("text").and_then(|v| v.as_str()) == Some("")
}

fn mask_secret(text: &str, secret: &str) -> String {
    let s = secret.trim();
    if s.len() < 6 {
        return text.to_string();
    }
    text.replace(s, "***")
}

fn extract_error_snippet(body: &str, secret: &str) -> String {
    let trimmed = body.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let raw = if let Ok(v) = serde_json::from_str::<Value>(trimmed) {
        v.pointer("/error/message")
            .or_else(|| v.pointer("/error/code"))
            .or_else(|| v.get("error"))
            .or_else(|| v.get("message"))
            .or_else(|| v.get("msg"))
            .or_else(|| v.get("detail"))
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .to_string()
    } else if trimmed.starts_with('<') {
        String::new()
    } else {
        trimmed.lines().next().unwrap_or("").to_string()
    };
    mask_secret(raw.trim(), secret)
        .chars()
        .take(120)
        .collect::<String>()
}

fn test_online_via_ureq(cfg: &OnlineAsrConfig) -> Result<String, String> {
    let url = cfg.url.trim();
    if url.is_empty() {
        return Err("请先填写接口 URL".to_string());
    }
    let preset = find_online_preset(&cfg.provider);
    if preset.requires_api_key && cfg.api_key.trim().is_empty() {
        return Err("请先填写 API Key".to_string());
    }

    let agent = build_http_agent(PROBE_TIMEOUT_SECS)?;
    let wav = encode_silence_wav(500, 16_000);
    let mut req = agent.post(url);
    if !cfg.api_key.trim().is_empty() {
        req = req.set("Authorization", &format!("Bearer {}", cfg.api_key.trim()));
    }

    let call_res = if cfg.format.eq_ignore_ascii_case("json") {
        let tmpl = if cfg.json_body.trim().is_empty() {
            JSON_BODY_CUSTOM_DEFAULT
        } else {
            cfg.json_body.trim()
        };
        let b64 = base64::engine::general_purpose::STANDARD.encode(&wav);
        let body = render_online_json_body(tmpl, cfg.model.trim(), &b64, "zh", cfg.prompt.trim());
        req.set("Content-Type", "application/json")
            .send_string(&body)
    } else {
        let boundary = "----ZheGuangSpeechProbeBoundary7MA4YWxkTrZu0gW";
        let mut body = Vec::with_capacity(wav.len() + 512);
        let push_field = |buf: &mut Vec<u8>, name: &str, val: &str| {
            buf.extend_from_slice(format!("--{boundary}\r\n").as_bytes());
            buf.extend_from_slice(
                format!("Content-Disposition: form-data; name=\"{name}\"\r\n\r\n{val}\r\n")
                    .as_bytes(),
            );
        };
        if !cfg.model.trim().is_empty() {
            push_field(&mut body, "model", cfg.model.trim());
        }
        push_field(&mut body, "language", "zh");
        if !cfg.prompt.trim().is_empty() {
            push_field(&mut body, "prompt", cfg.prompt.trim());
        }
        body.extend_from_slice(format!("--{boundary}\r\n").as_bytes());
        body.extend_from_slice(
            b"Content-Disposition: form-data; name=\"file\"; filename=\"probe.wav\"\r\n\
              Content-Type: audio/wav\r\n\r\n",
        );
        body.extend_from_slice(&wav);
        body.extend_from_slice(format!("\r\n--{boundary}--\r\n").as_bytes());
        req.set(
            "Content-Type",
            &format!("multipart/form-data; boundary={boundary}"),
        )
        .send_bytes(&body)
    };

    let (status, resp_body) = match call_res {
        Ok(resp) => {
            let st = resp.status();
            let text = resp.into_string().unwrap_or_default();
            (st, text)
        }
        Err(ureq::Error::Status(code, resp)) => {
            let text = resp.into_string().unwrap_or_default();
            (code, text)
        }
        Err(e) => {
            return Err(format!(
                "连接失败：{}",
                mask_secret(&e.to_string(), &cfg.api_key)
            ));
        }
    };

    if status == 400 && is_empty_speech_http_400(&resp_body) {
        return Ok("连接测试成功（接口接受静音探针）".to_string());
    }
    if !(200..300).contains(&status) {
        let snippet = extract_error_snippet(&resp_body, &cfg.api_key);
        return Err(match status {
            401 | 403 => {
                if snippet.is_empty() {
                    format!("认证失败（HTTP {status}），请检查 API Key")
                } else {
                    format!("认证失败（HTTP {status}）：{snippet}")
                }
            }
            404 => {
                if snippet.is_empty() {
                    "接口地址或模型不存在（HTTP 404）".to_string()
                } else {
                    format!("接口地址或模型不存在（HTTP 404）：{snippet}")
                }
            }
            429 => format!("请求过于频繁或额度不足（HTTP 429）"),
            _ => {
                if snippet.is_empty() {
                    format!("请求失败（HTTP {status}）")
                } else {
                    format!("请求失败（HTTP {status}）：{snippet}")
                }
            }
        });
    }

    let path = cfg.response_path.trim();
    if !path.is_empty() && !resp_body.trim().is_empty() {
        let root: Value =
            serde_json::from_str(resp_body.trim()).map_err(|_| "响应不是有效的 JSON 格式")?;
        if extract_json_path(&root, path).is_none() {
            return Err(format!("连接成功但未在响应中找到路径：{path}"));
        }
    }
    Ok("连接测试成功".to_string())
}

pub fn test_online_asr_connection(home: &Path, cfg: &OnlineAsrConfig) -> Result<String, String> {
    if let Some(speech_exe) = resolve_sibling_executable(SPEECH_EXE_NAME) {
        let mut cmd = Command::new(speech_exe);
        cmd.arg("--test-online")
            .arg("--home")
            .arg(home)
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            const CREATE_NO_WINDOW: u32 = 0x0800_0000;
            cmd.creation_flags(CREATE_NO_WINDOW);
        }
        if let Ok(output) = cmd.output() {
            let stdout = String::from_utf8_lossy(&output.stdout).trim().to_string();
            let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
            if output.status.success() {
                if let Ok(v) = serde_json::from_str::<Value>(&stdout) {
                    if let Some(msg) = v.get("message").and_then(|x| x.as_str()) {
                        return Ok(msg.to_string());
                    }
                    if v.get("ok").and_then(|x| x.as_bool()) == Some(false) {
                        let err = v
                            .get("error")
                            .and_then(|x| x.as_str())
                            .unwrap_or("连接测试失败");
                        return Err(mask_secret(err, &cfg.api_key));
                    }
                }
                return Ok(if stdout.is_empty() {
                    "连接测试成功".to_string()
                } else {
                    stdout
                });
            } else {
                let raw_err = if !stderr.is_empty() { stderr } else { stdout };
                if let Ok(v) = serde_json::from_str::<Value>(&raw_err) {
                    if let Some(err) = v.get("error").and_then(|x| x.as_str()) {
                        return Err(mask_secret(err, &cfg.api_key));
                    }
                }
                return Err(mask_secret(
                    if raw_err.is_empty() {
                        "连接测试失败"
                    } else {
                        &raw_err
                    },
                    &cfg.api_key,
                ));
            }
        }
    }
    test_online_via_ureq(cfg)
}

// =========================================================================
// Microphone Enumeration & Live Mic Test
// =========================================================================

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MicDeviceEntry {
    pub label: String,
    pub value: String,
    pub is_default: bool,
}

pub fn list_mic_devices() -> (Vec<MicDeviceEntry>, Option<String>) {
    let mut out = vec![MicDeviceEntry {
        label: "跟随系统默认".to_string(),
        value: String::new(),
        is_default: true,
    }];

    let Some(speech_exe) = resolve_sibling_executable(SPEECH_EXE_NAME) else {
        return (
            out,
            Some("未检测到 zheguang-speech 组件，当前仅可使用系统默认配置".to_string()),
        );
    };

    let mut cmd = Command::new(speech_exe);
    cmd.arg("--list-devices")
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let output = match cmd.output() {
        Ok(o) => o,
        Err(e) => return (out, Some(format!("枚举麦克风失败：{e}"))),
    };
    if !output.status.success() {
        return (out, Some("枚举麦克风失败，请检查音频权限".to_string()));
    }
    let text = String::from_utf8_lossy(&output.stdout);
    let Ok(root) = serde_json::from_str::<Value>(text.trim()) else {
        return (out, Some("解析麦克风列表失败".to_string()));
    };
    if let Some(arr) = root.get("devices").and_then(|v| v.as_array()) {
        for item in arr {
            let Some(name) = item.get("name").and_then(|v| v.as_str()) else {
                continue;
            };
            let trimmed = name.trim();
            if trimmed.is_empty() {
                continue;
            }
            let is_default = item
                .get("is_default")
                .and_then(|v| v.as_bool())
                .unwrap_or(false);
            let label = if is_default {
                format!("{trimmed}（默认）")
            } else {
                trimmed.to_string()
            };
            out.push(MicDeviceEntry {
                label,
                value: trimmed.to_string(),
                is_default,
            });
        }
    }
    (out, None)
}

#[derive(Clone, Default)]
pub struct MicTestHandle {
    child: Arc<Mutex<Option<Child>>>,
    stop_flag: Arc<AtomicBool>,
}

impl MicTestHandle {
    pub fn is_running(&self) -> bool {
        self.child
            .lock()
            .ok()
            .and_then(|g| g.as_ref().map(|_| true))
            .unwrap_or(false)
    }

    pub fn stop(&self) {
        self.stop_flag.store(true, Ordering::Relaxed);
        if let Ok(mut guard) = self.child.lock() {
            if let Some(mut child) = guard.take() {
                let _ = child.kill();
                let _ = child.wait();
            }
        }
    }

    pub fn start<FLevel, FDone>(
        &self,
        device: &str,
        duration_ms: u32,
        mut on_level: FLevel,
        on_done: FDone,
    ) -> Result<(), String>
    where
        FLevel: FnMut(f32) + Send + 'static,
        FDone: FnOnce(Option<String>) + Send + 'static,
    {
        self.stop();
        let Some(speech_exe) = resolve_sibling_executable(SPEECH_EXE_NAME) else {
            return Err("未检测到 zheguang-speech 组件，无法启动麦克风测试".to_string());
        };

        self.stop_flag.store(false, Ordering::Relaxed);
        let mut cmd = Command::new(speech_exe);
        cmd.arg("--mic-test");
        if !device.trim().is_empty() {
            cmd.arg("--device").arg(device.trim());
        }
        cmd.arg("--duration-ms")
            .arg(duration_ms.to_string())
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null());
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            const CREATE_NO_WINDOW: u32 = 0x0800_0000;
            cmd.creation_flags(CREATE_NO_WINDOW);
        }

        let mut child = cmd
            .spawn()
            .map_err(|e| format!("启动麦克风测试失败：{e}"))?;
        let stdout = child.stdout.take();
        if let Ok(mut guard) = self.child.lock() {
            *guard = Some(child);
        }

        let child_arc = Arc::clone(&self.child);
        let stop_arc = Arc::clone(&self.stop_flag);
        std::thread::spawn(move || {
            let mut err_msg: Option<String> = None;
            if let Some(pipe) = stdout {
                let reader = BufReader::new(pipe);
                for line_res in reader.lines() {
                    if stop_arc.load(Ordering::Relaxed) {
                        break;
                    }
                    let Ok(line) = line_res else {
                        break;
                    };
                    let trimmed = line.trim();
                    if trimmed.is_empty() {
                        continue;
                    }
                    if let Ok(v) = serde_json::from_str::<Value>(trimmed) {
                        match v.get("event").and_then(|x| x.as_str()) {
                            Some("amplitude") => {
                                if let Some(rms) = v.get("rms").and_then(|x| x.as_f64()) {
                                    on_level((rms as f32).clamp(0.0, 1.0));
                                }
                            }
                            Some("error") => {
                                err_msg = v
                                    .get("message")
                                    .and_then(|x| x.as_str())
                                    .map(|s| s.to_string());
                            }
                            _ => {}
                        }
                    }
                }
            }
            if let Ok(mut guard) = child_arc.lock() {
                if let Some(mut c) = guard.take() {
                    let _ = c.wait();
                }
            }
            on_done(err_msg);
        });
        Ok(())
    }
}

pub fn load_voice_correction_rules(path: &Path) -> String {
    read_text_file(path)
}

pub fn save_voice_correction_rules(path: &Path, content: &str) -> bool {
    let normalized = content.replace("\r\n", "\n");
    write_file_atomically(path, &normalized)
}

// =========================================================================
// AI Voice Polishing Presets & Connection Probe
// =========================================================================

pub fn default_voice_polish_provider_id() -> &'static str {
    "openai"
}

#[derive(Debug, Clone, Copy)]
pub struct VoicePolishProviderPreset {
    pub id: &'static str,
    pub label: &'static str,
    pub default_url: &'static str,
    pub default_model: &'static str,
}

pub fn find_voice_polish_provider(id: &str) -> VoicePolishProviderPreset {
    match id.trim().to_ascii_lowercase().as_str() {
        "deepseek" => VoicePolishProviderPreset {
            id: "deepseek",
            label: "DeepSeek",
            default_url: "https://api.deepseek.com/v1",
            default_model: "deepseek-chat",
        },
        "siliconflow" => VoicePolishProviderPreset {
            id: "siliconflow",
            label: "硅基流动 SiliconFlow",
            default_url: "https://api.siliconflow.cn/v1",
            default_model: "Qwen/Qwen2.5-7B-Instruct",
        },
        "dashscope" => VoicePolishProviderPreset {
            id: "dashscope",
            label: "阿里百炼 DashScope",
            default_url: "https://dashscope.aliyuncs.com/compatible-mode/v1",
            default_model: "qwen-flash",
        },
        "custom" => VoicePolishProviderPreset {
            id: "custom",
            label: "自定义 OpenAI 兼容接口",
            default_url: "https://api.openai.com/v1",
            default_model: "gpt-4o-mini",
        },
        _ => VoicePolishProviderPreset {
            id: "openai",
            label: "OpenAI",
            default_url: "https://api.openai.com/v1",
            default_model: "gpt-4o-mini",
        },
    }
}

#[derive(Debug, Clone, Default)]
pub struct VoicePolishConfig {
    pub provider: String,
    pub api_key: String,
    pub url: String,
    pub model: String,
    pub preset: String,
    pub custom_prompt: String,
}

pub fn test_voice_polish_connection(
    home: &Path,
    cfg: &VoicePolishConfig,
) -> Result<String, String> {
    let Some(speech_exe) = resolve_sibling_executable(SPEECH_EXE_NAME) else {
        return Err("未检测到 zheguang-speech 组件，无法测试 AI 润色连接".to_string());
    };

    let payload = serde_json::json!({
        "enabled": true,
        "provider": cfg.provider,
        "api_key": cfg.api_key,
        "url": cfg.url,
        "model": cfg.model,
        "preset": cfg.preset,
        "custom_prompt": cfg.custom_prompt,
    });
    let payload_bytes = serde_json::to_vec(&payload).unwrap_or_default();

    let mut cmd = Command::new(speech_exe);
    cmd.arg("--test-polish")
        .arg("--home")
        .arg(home)
        .arg("--config-stdin")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let mut child = cmd
        .spawn()
        .map_err(|e| format!("启动语音润色测试失败：{e}"))?;
    if let Some(mut stdin) = child.stdin.take() {
        let _ = stdin.write_all(&payload_bytes);
    }
    let output = child
        .wait_with_output()
        .map_err(|e| format!("等待润色测试结果失败：{e}"))?;

    let stdout = String::from_utf8_lossy(&output.stdout).trim().to_string();
    let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
    if let Ok(v) = serde_json::from_str::<Value>(&stdout) {
        let ok = v.get("ok").and_then(|x| x.as_bool()).unwrap_or(false);
        let msg = v
            .get("message")
            .and_then(|x| x.as_str())
            .or_else(|| v.get("error").and_then(|x| x.as_str()))
            .unwrap_or("");
        if ok {
            return Ok(if msg.is_empty() {
                "润色连接测试成功".to_string()
            } else {
                msg.to_string()
            });
        } else {
            return Err(mask_secret(
                if msg.is_empty() {
                    "润色连接测试失败"
                } else {
                    msg
                },
                &cfg.api_key,
            ));
        }
    }
    if output.status.success() {
        Ok(if stdout.is_empty() {
            "润色连接测试成功".to_string()
        } else {
            stdout
        })
    } else {
        let raw_err = if !stderr.is_empty() { stderr } else { stdout };
        Err(mask_secret(
            if raw_err.is_empty() {
                "润色连接测试失败"
            } else {
                &raw_err
            },
            &cfg.api_key,
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(tag: &str) -> Self {
            let dir = std::env::temp_dir().join(format!(
                "zg_voice_model_{tag}_{}",
                std::process::id()
            ));
            let _ = fs::remove_dir_all(&dir);
            fs::create_dir_all(&dir).unwrap();
            Self(dir)
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn catalog_contains_all_five_models_and_base_components() {
        assert_eq!(BASE_COMMON_FILES.len(), 2);
        assert_eq!(BASE_COMMON_FILES[0].rel_path, "silero_vad.onnx");
        assert_eq!(BASE_COMMON_FILES[0].expected_bytes, 643_854);
        assert_eq!(
            BASE_COMMON_FILES[0].sha256,
            "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"
        );
        assert_eq!(BASE_COMMON_FILES[1].rel_path, "gtcrn_simple.onnx");
        assert_eq!(
            BASE_COMMON_FILES[1].sha256,
            "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534"
        );

        assert_eq!(SPEECH_MODELS.len(), 5);
        for id in [
            MODEL_XASR_STREAMING,
            MODEL_QWEN3_ASR,
            MODEL_XASR,
            MODEL_SENSEVOICE,
            MODEL_DPDFNET2,
        ] {
            assert!(find_model_spec(id).is_some(), "missing model {id}");
        }
        assert!(find_model_spec("dolphin-small-ctc-multi-lang-int8").is_none());
        assert!(find_model_spec("punct-ct-transformer-zh-en-int8").is_none());

        let qwen = find_model_spec(MODEL_QWEN3_ASR).unwrap();
        assert_eq!(qwen.archive_expected_bytes, 878_702_423);
        assert!(qwen.files.iter().any(|f| f.rel_path == "tokenizer/vocab.json"));
    }

    #[test]
    fn qwen_readiness_checks_required_files_and_tokenizer() {
        let tmp = TempDir::new("qwen_ready");
        let qwen = find_model_spec(MODEL_QWEN3_ASR).unwrap();
        assert!(!is_model_ready(&tmp.0, qwen));

        let d = model_dir(&tmp.0, MODEL_QWEN3_ASR);
        fs::create_dir_all(d.join("tokenizer")).unwrap();
        fs::write(d.join("conv_frontend.onnx"), b"abc").unwrap();
        fs::write(d.join("encoder.int8.onnx"), b"abc").unwrap();
        fs::write(d.join("decoder.int8.onnx"), b"abc").unwrap();
        assert!(!is_model_ready(&tmp.0, qwen));

        fs::write(d.join("tokenizer").join("vocab.json"), b"{}").unwrap();
        assert!(is_model_ready(&tmp.0, qwen));
    }

    #[test]
    fn npu_qdq_variants_satisfy_speech_model_readiness_with_valid_onnx_headers() {
        let write_valid_onnx = |path: &Path| {
            let mut f = File::create(path).unwrap();
            let mut hdr = Vec::new();
            hdr.extend_from_slice(&[0x08, 0x08]);
            hdr.extend_from_slice(&[0x12, 0x07]);
            hdr.extend_from_slice(b"pytorch");
            hdr.extend_from_slice(&[0x1A, 0x03]);
            hdr.extend_from_slice(b"2.2");
            hdr.extend_from_slice(&[0x22, 0x02, b'v', b'1']);
            // Field 7 (graph, wire_type=2, tag=0x3A) spanning past the 512-byte header window.
            hdr.extend_from_slice(&[0x3A, 0x80, 0x08]);
            f.write_all(&hdr).unwrap();
            f.set_len(2048).unwrap();
        };
        let write_sized = |path: &Path, len: u64| {
            let f = File::create(path).unwrap();
            f.set_len(len).unwrap();
        };

        // 1. xasr-streaming with standalone encoder.npu.qdq.onnx
        let tmp = TempDir::new("npu_qdq_speech");
        let xs = find_model_spec(MODEL_XASR_STREAMING).unwrap();
        let d_xs = model_dir(&tmp.0, MODEL_XASR_STREAMING);
        fs::create_dir_all(&d_xs).unwrap();
        write_sized(&d_xs.join("decoder.onnx"), 11_309_084);
        write_sized(&d_xs.join("joiner.int8.onnx"), 2_581_422);
        write_sized(&d_xs.join("tokens.txt"), 58_806);
        assert!(!is_model_ready(&tmp.0, xs));
        // Invalid HTML header masquerading as encoder.npu.qdq.onnx must be rejected.
        {
            let mut f = File::create(d_xs.join("encoder.npu.qdq.onnx")).unwrap();
            f.write_all(b"<html>bad</html>").unwrap();
            f.set_len(2048).unwrap();
        }
        assert!(!is_model_ready(&tmp.0, xs));
        write_valid_onnx(&d_xs.join("encoder.npu.qdq.onnx"));
        assert!(is_model_ready(&tmp.0, xs));
        assert!(matches!(
            inspect_model_status(&tmp.0, xs),
            VoiceModelDiskStatus::Installed { .. }
        ));

        // 2. xasr offline with encoder-epoch-99-avg-1.npu.qdq.onnx and fallback encoder.npu.qdq.onnx
        let xa = find_model_spec(MODEL_XASR).unwrap();
        let d_xa = model_dir(&tmp.0, MODEL_XASR);
        fs::create_dir_all(&d_xa).unwrap();
        write_sized(&d_xa.join("decoder-epoch-99-avg-1.onnx"), 11_309_084);
        write_sized(&d_xa.join("joiner-epoch-99-avg-1.int8.onnx"), 2_581_422);
        write_sized(&d_xa.join("tokens.txt"), 58_806);
        assert!(!is_model_ready(&tmp.0, xa));
        write_valid_onnx(&d_xa.join("encoder-epoch-99-avg-1.npu.qdq.onnx"));
        assert!(is_model_ready(&tmp.0, xa));
        fs::remove_file(d_xa.join("encoder-epoch-99-avg-1.npu.qdq.onnx")).unwrap();
        assert!(!is_model_ready(&tmp.0, xa));
        write_valid_onnx(&d_xa.join("encoder.npu.qdq.onnx"));
        assert!(is_model_ready(&tmp.0, xa));

        // 3. sensevoice with model.npu.qdq.onnx
        let sv = find_model_spec(MODEL_SENSEVOICE).unwrap();
        let d_sv = model_dir(&tmp.0, MODEL_SENSEVOICE);
        fs::create_dir_all(&d_sv).unwrap();
        write_sized(&d_sv.join("tokens.txt"), 315_894);
        assert!(!is_model_ready(&tmp.0, sv));
        write_valid_onnx(&d_sv.join("model.npu.qdq.onnx"));
        assert!(is_model_ready(&tmp.0, sv));
        assert!(matches!(
            inspect_model_status(&tmp.0, sv),
            VoiceModelDiskStatus::Installed { .. }
        ));

        // 4. qwen3-asr with conv_frontend.npu.qdq.onnx + encoder.npu.qdq.onnx + decoder.npu.qdq.onnx
        let qw = find_model_spec(MODEL_QWEN3_ASR).unwrap();
        let d_qw = model_dir(&tmp.0, MODEL_QWEN3_ASR);
        fs::create_dir_all(d_qw.join("tokenizer")).unwrap();
        fs::write(d_qw.join("tokenizer").join("vocab.json"), b"{}").unwrap();
        write_valid_onnx(&d_qw.join("conv_frontend.npu.qdq.onnx"));
        write_valid_onnx(&d_qw.join("encoder.npu.qdq.onnx"));
        assert!(!is_model_ready(&tmp.0, qw));
        write_valid_onnx(&d_qw.join("decoder.npu.qdq.onnx"));
        assert!(is_model_ready(&tmp.0, qw));
    }

    #[test]
    fn tar_extraction_strips_top_dir_skips_test_wavs_and_blocks_traversal() {
        let mut tar_bytes = Vec::new();
        {
            let mut builder = tar::Builder::new(&mut tar_bytes);
            let add_file = |b: &mut tar::Builder<&mut Vec<u8>>, name: &str, data: &[u8]| {
                let mut hdr = tar::Header::new_gnu();
                hdr.set_size(data.len() as u64);
                hdr.set_mode(0o644);
                hdr.set_cksum();
                b.append_data(&mut hdr, name, data).unwrap();
            };
            add_file(
                &mut builder,
                "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25/conv_frontend.onnx",
                b"conv",
            );
            add_file(
                &mut builder,
                "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25/tokenizer/vocab.json",
                b"{}",
            );
            add_file(
                &mut builder,
                "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25/test_wavs/0.wav",
                b"RIFF",
            );
            builder.finish().unwrap();
        }

        let tmp = TempDir::new("tar_strip");
        let cancel = AtomicBool::new(false);
        let ok = extract_tar_reader_safely(&tar_bytes[..], &tmp.0, &cancel).unwrap();
        assert!(ok);
        assert_eq!(fs::read(tmp.0.join("conv_frontend.onnx")).unwrap(), b"conv");
        assert_eq!(
            fs::read(tmp.0.join("tokenizer").join("vocab.json")).unwrap(),
            b"{}"
        );
        assert!(!tmp.0.join("test_wavs").exists());

        assert!(sanitize_archive_rel_path(Path::new("../escape.onnx")).is_none());
        assert!(sanitize_archive_rel_path(Path::new("top/../escape.onnx")).is_none());
        assert!(sanitize_archive_rel_path(Path::new("/abs/file.onnx")).is_none());
        assert!(sanitize_archive_rel_path(Path::new("top/test_wavs/sample.wav")).is_none());
        assert_eq!(
            sanitize_archive_rel_path(Path::new("top/tokenizer/vocab.json")),
            Some(PathBuf::from("tokenizer").join("vocab.json"))
        );
    }

    #[test]
    fn online_presets_signature_template_and_json_path() {
        assert_eq!(ONLINE_ASR_PRESETS.len(), 6);
        assert_eq!(find_online_preset("dashscope").default_format, "json");
        assert_eq!(
            find_online_preset("qwen_token_plan").default_model,
            "qwen-audio-3.0-asr-flash"
        );
        let cfg = OnlineAsrConfig {
            provider: "openai".into(),
            api_key: "sk-123456".into(),
            url: "https://api.openai.com/v1/audio/transcriptions".into(),
            model: "gpt-4o-mini-transcribe".into(),
            format: "multipart".into(),
            json_body: String::new(),
            response_path: "text".into(),
            prompt: String::new(),
        };
        let sig = online_config_signature(&cfg);
        assert_eq!(sig.len(), 24);
        assert_eq!(sig, online_config_signature(&cfg));

        let rendered = render_online_json_body(
            JSON_BODY_CUSTOM_DEFAULT,
            "qwen\"test",
            "AAAA",
            "zh",
            "",
        );
        let val: Value = serde_json::from_str(&rendered).unwrap();
        assert_eq!(val["model"], "qwen\"test");
        assert_eq!(val["audio"], "AAAA");

        let resp: Value =
            serde_json::from_str(r#"{"choices":[{"message":{"content":"你好"}}]}"#).unwrap();
        assert_eq!(
            extract_json_path(&resp, "choices[0].message.content").and_then(|v| v.as_str()),
            Some("你好")
        );
        assert!(is_empty_speech_http_400(r#"{"text":"","request_id":"req-1"}"#));
        assert!(!is_empty_speech_http_400(
            r#"{"error":{"message":"bad request"},"text":""}"#
        ));
    }

    #[test]
    fn http_agent_builds_cleanly() {
        assert!(build_http_agent(PROBE_TIMEOUT_SECS).is_ok());
    }
}
