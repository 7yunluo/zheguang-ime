// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Desktop NPU / accelerator probe bridge (`zheguang-cli npu-probe --json`),
// user plugin EP directory helper, and compiled NPU cache cleanup.

use crate::model::normalize_accelerator_provider;
use crate::paths::{has_explicit_home, home_dir};
use crate::platform::{
    open_directory_in_file_manager, resolve_sibling_executable, run_hidden_process_capture,
    CLI_EXE_NAME,
};
use serde::Deserialize;
use std::fs;
use std::path::{Path, PathBuf};

const NPU_PROBE_TIMEOUT_MS: u64 = 10_000;
const NPU_CLEAR_TIMEOUT_MS: u64 = 10_000;

#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize)]
#[serde(default)]
pub struct NpuProviderInfo {
    pub id: String,
    pub ep_name: String,
    pub device_type: String,
    pub vendor: String,
    pub source: String,
    pub version: String,
    pub certified: bool,
    pub available: bool,
    pub library_path: String,
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
#[serde(default)]
pub struct NpuModelInfo {
    pub model_name: String,
    pub model_path: String,
    pub format: String,
    pub installed: bool,
    pub npu_compatible: bool,
    pub configured_provider: String,
    pub active_provider: String,
    pub cache_status: String,
    #[serde(alias = "fallback_reason")]
    pub reason: String,
    pub sherpa_plugin_ep_v2: Option<bool>,
    pub cpu_ms: Option<f64>,
    pub npu_ms: Option<f64>,
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
#[serde(default)]
pub struct NpuModelsReport {
    pub reranker: NpuModelInfo,
    pub guess: NpuModelInfo,
    pub speech: NpuModelInfo,
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
#[serde(default)]
pub struct NpuProbeReport {
    pub schema_version: u32,
    pub platform: String,
    pub ort_version: String,
    pub ort_api_version: i32,
    pub npu_detected: bool,
    pub npu_name: String,
    pub driver_version: String,
    pub ep_user_dir: String,
    pub cache_dir: String,
    pub providers: Vec<NpuProviderInfo>,
    pub models: NpuModelsReport,
}

#[derive(Debug, Clone, PartialEq)]
pub struct NpuProbeOutcome {
    pub probe_available: bool,
    pub probe_error: String,
    pub report: NpuProbeReport,
}

impl Default for NpuProbeOutcome {
    fn default() -> Self {
        Self {
            probe_available: false,
            probe_error: String::new(),
            report: default_fallback_report(),
        }
    }
}

fn default_npu_root_dir() -> PathBuf {
    if let Some(npu_root) = std::env::var_os("ZHEGUANG_NPU_ROOT") {
        if !npu_root.is_empty() {
            return PathBuf::from(npu_root);
        }
    }
    if has_explicit_home() {
        return home_dir();
    }
    if let Some(zg_home) = std::env::var_os("ZHEGUANG_HOME") {
        if !zg_home.is_empty() {
            return PathBuf::from(zg_home);
        }
    }
    #[cfg(windows)]
    {
        if let Some(local) = std::env::var_os("LOCALAPPDATA") {
            if !local.is_empty() {
                return PathBuf::from(local).join("ZheGuang");
            }
        }
    }
    home_dir()
}

pub fn default_ep_user_dir() -> PathBuf {
    default_npu_root_dir().join("runtime").join("ep")
}

pub fn default_npu_cache_dir() -> PathBuf {
    default_npu_root_dir().join("cache").join("npu")
}

fn default_fallback_report() -> NpuProbeReport {
    NpuProbeReport {
        schema_version: 1,
        platform: if cfg!(windows) {
            "windows".to_string()
        } else if cfg!(target_os = "macos") {
            "macos".to_string()
        } else {
            "linux".to_string()
        },
        ep_user_dir: default_ep_user_dir().to_string_lossy().into_owned(),
        cache_dir: default_npu_cache_dir().to_string_lossy().into_owned(),
        ..NpuProbeReport::default()
    }
}

fn cli_extra_env() -> Vec<(String, String)> {
    if has_explicit_home() {
        vec![(
            "ZHEGUANG_HOME".to_string(),
            home_dir().to_string_lossy().into_owned(),
        )]
    } else {
        Vec::new()
    }
}

fn report_has_probe_fields(report: &NpuProbeReport) -> bool {
    report.schema_version > 0
        || !report.platform.is_empty()
        || !report.ort_version.is_empty()
        || report.npu_detected
        || !report.providers.is_empty()
        || !report.ep_user_dir.is_empty()
        || !report.cache_dir.is_empty()
        || report.models.guess.installed
        || report.models.speech.installed
        || report.models.reranker.installed
}

/// Extracts and parses the JSON payload produced by `zheguang-cli npu-probe --json`.
/// Tolerates diagnostic lines (including braces/GUIDs) before or after the top-level JSON object.
pub fn parse_npu_probe_json(raw: &str) -> Result<NpuProbeReport, String> {
    let trimmed = raw.trim().trim_start_matches('\u{feff}');
    if trimmed.is_empty() {
        return Err("探测输出为空".to_string());
    }

    let mut saw_brace = false;
    let mut last_err: Option<serde_json::Error> = None;
    let mut fallback_report: Option<NpuProbeReport> = None;

    for (idx, _) in trimmed.match_indices('{') {
        saw_brace = true;
        let mut iter =
            serde_json::Deserializer::from_str(&trimmed[idx..]).into_iter::<NpuProbeReport>();
        match iter.next() {
            Some(Ok(mut report)) => {
                if report_has_probe_fields(&report) {
                    if report.ep_user_dir.trim().is_empty() {
                        report.ep_user_dir = default_ep_user_dir().to_string_lossy().into_owned();
                    }
                    if report.cache_dir.trim().is_empty() {
                        report.cache_dir = default_npu_cache_dir().to_string_lossy().into_owned();
                    }
                    return Ok(report);
                }
                if fallback_report.is_none() {
                    fallback_report = Some(report);
                }
            }
            Some(Err(err)) => {
                last_err = Some(err);
            }
            None => {}
        }
    }

    if let Some(mut report) = fallback_report {
        if report.ep_user_dir.trim().is_empty() {
            report.ep_user_dir = default_ep_user_dir().to_string_lossy().into_owned();
        }
        if report.cache_dir.trim().is_empty() {
            report.cache_dir = default_npu_cache_dir().to_string_lossy().into_owned();
        }
        return Ok(report);
    }

    if !saw_brace {
        Err("探测输出未包含有效 JSON 对象".to_string())
    } else if let Some(err) = last_err {
        Err(format!("解析 NPU 探测 JSON 失败：{err}"))
    } else {
        Err("探测输出未包含有效 JSON 对象".to_string())
    }
}

/// Executes `zheguang-cli npu-probe --json` off the UI thread.
/// Gracefully degrades if `zheguang-cli` is absent or predates `npu-probe`.
pub fn run_npu_probe() -> NpuProbeOutcome {
    let Some(cli_exe) = resolve_sibling_executable(CLI_EXE_NAME) else {
        return NpuProbeOutcome {
            probe_available: false,
            probe_error: format!("未找到 {CLI_EXE_NAME}，使用默认 CPU 模式"),
            report: default_fallback_report(),
        };
    };

    let args = vec!["npu-probe".to_string(), "--json".to_string()];
    let env = cli_extra_env();
    let res = run_hidden_process_capture(&cli_exe, &args, NPU_PROBE_TIMEOUT_MS, &env);
    if res.exit_code != 0 {
        let fallback_msg = if res.exit_code == 124 {
            "硬件探测超时，已回退到 CPU 模式".to_string()
        } else {
            "当前后台工具版本暂不支持 NPU 硬件探测，已回退到 CPU 模式".to_string()
        };
        return NpuProbeOutcome {
            probe_available: false,
            probe_error: fallback_msg,
            report: default_fallback_report(),
        };
    }

    match parse_npu_probe_json(&res.stdout_utf8) {
        Ok(report) => NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report,
        },
        Err(err) => NpuProbeOutcome {
            probe_available: false,
            probe_error: err,
            report: default_fallback_report(),
        },
    }
}

pub fn resolved_ep_user_dir(report: &NpuProbeReport) -> PathBuf {
    let custom = report.ep_user_dir.trim();
    if !custom.is_empty() {
        PathBuf::from(custom)
    } else {
        default_ep_user_dir()
    }
}

pub fn resolved_npu_cache_dir(report: &NpuProbeReport) -> PathBuf {
    let custom = report.cache_dir.trim();
    if !custom.is_empty() {
        PathBuf::from(custom)
    } else {
        default_npu_cache_dir()
    }
}

/// Ensures the user EP plugin directory exists and opens it in the OS file manager.
pub fn open_ep_user_dir(report: &NpuProbeReport) -> PathBuf {
    let dir = resolved_ep_user_dir(report);
    open_directory_in_file_manager(&dir);
    dir
}

/// Removes all files and subdirectories inside `cache_dir` while preserving the directory itself.
pub fn clear_cache_directory_contents(cache_dir: &Path) -> Result<usize, String> {
    if !cache_dir.exists() {
        return Ok(0);
    }
    let entries = fs::read_dir(cache_dir).map_err(|e| format!("读取缓存目录失败：{e}"))?;
    let mut removed = 0usize;
    for entry in entries.flatten() {
        let p = entry.path();
        let res = if p.is_dir() {
            fs::remove_dir_all(&p)
        } else {
            fs::remove_file(&p)
        };
        if let Err(e) = res {
            return Err(format!("清理 {} 失败：{e}", p.display()));
        }
        removed += 1;
    }
    Ok(removed)
}

/// Clears compiled NPU EP context cache via `zheguang-cli npu-clear-cache` with local directory fallback.
pub fn clear_npu_cache(report: &NpuProbeReport) -> Result<String, String> {
    let cache_dir = resolved_npu_cache_dir(report);
    if let Some(cli_exe) = resolve_sibling_executable(CLI_EXE_NAME) {
        let args = vec![
            "npu-clear-cache".to_string(),
            "--cache-dir".to_string(),
            cache_dir.to_string_lossy().into_owned(),
        ];
        let env = cli_extra_env();
        let res = run_hidden_process_capture(&cli_exe, &args, NPU_CLEAR_TIMEOUT_MS, &env);
        if res.exit_code == 0 {
            return Ok("已清理 NPU 缓存".to_string());
        }
    }

    let count = clear_cache_directory_contents(&cache_dir)?;
    if count == 0 {
        Ok("暂无可清理的 NPU 缓存".to_string())
    } else {
        Ok(format!("已清理 {count} 项 NPU 缓存"))
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NpuHardwareBanner {
    pub npu_detected: bool,
    pub npu_ready: bool,
    pub title: String,
}

pub fn is_npu_group_provider(provider_id: &str) -> bool {
    matches!(
        normalize_accelerator_provider(provider_id),
        "auto" | "npu" | "vitisai" | "openvino" | "qnn"
    )
}

#[cfg(test)]
pub fn is_custom_accelerator_provider(provider_id: &str) -> bool {
    matches!(
        normalize_accelerator_provider(provider_id),
        "directml" | "cuda" | "coreml"
    )
}

pub fn provider_display_name(provider_id: &str) -> &'static str {
    match normalize_accelerator_provider(provider_id) {
        "cpu" => "CPU（默认）",
        "auto" | "npu" => "优先 NPU",
        "vitisai" => "AMD NPU（VitisAI）",
        "openvino" => "Intel NPU（OpenVINO）",
        "qnn" => "Qualcomm NPU（QNN）",
        "directml" => "DirectML",
        "cuda" => "CUDA",
        "coreml" => "CoreML",
        _ => "CPU（默认）",
    }
}

fn provider_ep_short_name(provider_id: &str) -> &'static str {
    match normalize_accelerator_provider(provider_id) {
        "vitisai" => "VitisAI",
        "openvino" => "OpenVINO",
        "qnn" => "QNN",
        "directml" => "DirectML",
        "cuda" => "CUDA",
        "coreml" => "CoreML",
        _ => "NPU",
    }
}

fn is_generic_npu_device_name(name: &str) -> bool {
    let lower = name.trim().to_ascii_lowercase();
    lower.is_empty()
        || lower == "npu"
        || lower == "npu compute accelerator device"
        || lower == "compute accelerator device"
        || lower == "neural processing unit"
}

fn primary_available_npu_provider<'a>(
    report: &'a NpuProbeReport,
) -> Option<&'a NpuProviderInfo> {
    for pref in ["vitisai", "openvino", "qnn"] {
        if let Some(p) = report.providers.iter().find(|p| {
            p.available
                && p.device_type.eq_ignore_ascii_case("npu")
                && p.id.eq_ignore_ascii_case(pref)
        }) {
            return Some(p);
        }
    }
    report
        .providers
        .iter()
        .find(|p| p.available && p.device_type.eq_ignore_ascii_case("npu"))
}

fn friendly_npu_provider_label(p: &NpuProviderInfo, raw_hw_name: &str) -> String {
    let id = p.id.trim().to_ascii_lowercase();
    let vendor = p.vendor.trim().to_ascii_lowercase();
    if id == "vitisai" || vendor.contains("amd") {
        return "AMD NPU（VitisAI）".to_string();
    }
    if id == "openvino" || vendor.contains("intel") {
        return "Intel NPU（OpenVINO）".to_string();
    }
    if id == "qnn" || vendor.contains("qualcomm") {
        return "Qualcomm NPU（QNN）".to_string();
    }

    let ep = if !p.id.trim().is_empty() {
        p.id.trim()
    } else if !p.ep_name.trim().is_empty() {
        p.ep_name.trim()
    } else {
        "NPU"
    };
    if !p.vendor.trim().is_empty() {
        format!("{} NPU（{ep}）", p.vendor.trim())
    } else if !is_generic_npu_device_name(raw_hw_name) {
        format!("{}（{ep}）", raw_hw_name.trim())
    } else {
        format!("NPU（{ep}）")
    }
}

fn friendly_npu_hardware_label(report: &NpuProbeReport) -> String {
    let name_lower = report.npu_name.trim().to_ascii_lowercase();
    let npu_provider = report
        .providers
        .iter()
        .find(|p| p.device_type.eq_ignore_ascii_case("npu"));
    let prov_id = npu_provider
        .map(|p| p.id.trim().to_ascii_lowercase())
        .unwrap_or_default();
    let prov_vendor = npu_provider
        .map(|p| p.vendor.trim().to_ascii_lowercase())
        .unwrap_or_default();

    if name_lower.contains("amd")
        || name_lower.contains("ryzen")
        || name_lower.contains("xdna")
        || prov_id == "vitisai"
        || prov_vendor.contains("amd")
    {
        return "AMD NPU".to_string();
    }
    if name_lower.contains("intel")
        || name_lower.contains("ai boost")
        || prov_id == "openvino"
        || prov_vendor.contains("intel")
    {
        return "Intel NPU".to_string();
    }
    if name_lower.contains("qualcomm")
        || name_lower.contains("snapdragon")
        || name_lower.contains("hexagon")
        || prov_id == "qnn"
        || prov_vendor.contains("qualcomm")
    {
        return "Qualcomm NPU".to_string();
    }
    if !is_generic_npu_device_name(&report.npu_name) {
        return report.npu_name.trim().to_string();
    }
    "NPU 硬件".to_string()
}

/// Formats hardware detection headline and state flags for the 2-line NPU status card.
pub fn format_hardware_banner(outcome: &NpuProbeOutcome, probing: bool) -> NpuHardwareBanner {
    if probing {
        return NpuHardwareBanner {
            npu_detected: false,
            npu_ready: false,
            title: "正在检测本机 NPU…".to_string(),
        };
    }
    if !outcome.probe_available {
        return NpuHardwareBanner {
            npu_detected: false,
            npu_ready: false,
            title: "未检测到可用 NPU".to_string(),
        };
    }

    let r = &outcome.report;
    if let Some(primary) = primary_available_npu_provider(r) {
        return NpuHardwareBanner {
            npu_detected: true,
            npu_ready: true,
            title: format!("已检测到 {}", friendly_npu_provider_label(primary, &r.npu_name)),
        };
    }

    if r.npu_detected {
        return NpuHardwareBanner {
            npu_detected: true,
            npu_ready: false,
            title: format!("已检测到 {}", friendly_npu_hardware_label(r)),
        };
    }

    NpuHardwareBanner {
        npu_detected: false,
        npu_ready: false,
        title: "未检测到可用 NPU".to_string(),
    }
}

fn select_ep_for_provider<'a>(
    report: &'a NpuProbeReport,
    provider: &str,
) -> Option<&'a NpuProviderInfo> {
    let req = normalize_accelerator_provider(provider);
    match req {
        "auto" | "npu" => primary_available_npu_provider(report),
        "vitisai" | "openvino" | "qnn" | "directml" | "cuda" | "coreml" => report
            .providers
            .iter()
            .find(|p| p.available && p.id.eq_ignore_ascii_case(req)),
        _ => None,
    }
}

#[cfg(test)]
fn provider_ep_available_for(report: &NpuProbeReport, provider: &str) -> bool {
    select_ep_for_provider(report, provider).is_some()
}

fn model_cache_matches_target_ep(
    report: &NpuProbeReport,
    info: &NpuModelInfo,
    target_ep: &NpuProviderInfo,
    reason: &str,
) -> bool {
    let probed_cfg = info.configured_provider.trim();
    if !probed_cfg.is_empty() {
        let norm_cfg = normalize_accelerator_provider(probed_cfg);
        let probed_ep = select_ep_for_provider(report, if norm_cfg == "cpu" { "auto" } else { norm_cfg });
        return probed_ep.is_some_and(|p| p.id.eq_ignore_ascii_case(&target_ep.id));
    }

    let active = info.active_provider.trim();
    if !active.is_empty() && !active.eq_ignore_ascii_case("cpu") {
        return active.eq_ignore_ascii_case(&target_ep.id);
    }

    if matches!(
        reason,
        "ep_not_installed" | "ep_not_found" | "npu_not_detected"
    ) {
        return false;
    }

    let avail_count = report.providers.iter().filter(|p| p.available).count();
    let auto_ep_matches = select_ep_for_provider(report, "auto")
        .is_some_and(|p| p.id.eq_ignore_ascii_case(&target_ep.id));
    avail_count <= 1 || (reason == "configured_cpu" && auto_ep_matches)
}

fn format_model_compat_status(
    outcome: &NpuProbeOutcome,
    info: &NpuModelInfo,
    configured_provider: &str,
    model_label: &str,
    missing_model_label: &str,
) -> String {
    let provider = normalize_accelerator_provider(configured_provider);
    if provider == "cpu" {
        return "当前使用 CPU 推理".to_string();
    }

    if !outcome.probe_available {
        if outcome.probe_error.contains("超时") {
            return "硬件检测超时，自动使用 CPU 运行".to_string();
        }
        return "暂无法检测 NPU，自动使用 CPU 运行".to_string();
    }

    let fmt = info.format.trim().to_ascii_lowercase();
    let reason = info.reason.trim().to_ascii_lowercase();
    let cache = info.cache_status.trim().to_ascii_lowercase();

    // Check live EP availability BEFORE probe-time stale reasons so toggling providers updates immediately.
    let Some(target_ep) = select_ep_for_provider(&outcome.report, provider) else {
        let has_any_npu = primary_available_npu_provider(&outcome.report).is_some();
        if !outcome.report.npu_detected && is_npu_group_provider(provider) {
            return "当前自动使用 CPU 运行".to_string();
        }
        if outcome.report.npu_detected && !has_any_npu && is_npu_group_provider(provider) {
            return "缺少 NPU 加速插件，自动使用 CPU 运行".to_string();
        }
        return format!(
            "未找到 {} 加速插件，自动使用 CPU 运行",
            provider_ep_short_name(provider)
        );
    };

    let ep_is_npu = target_ep.device_type.eq_ignore_ascii_case("npu");
    let accel_name = if ep_is_npu {
        "NPU"
    } else {
        provider_ep_short_name(provider)
    };

    if !info.installed || fmt == "missing" {
        return format!("尚未下载{missing_model_label}");
    }

    if fmt == "dynamic_int8"
        || fmt == "dynamicint8"
        || reason.contains("dynamic_int8")
        || reason == "dynamic_shapes"
    {
        return if ep_is_npu {
            "当前已安装模型暂不支持 NPU，自动使用 CPU 运行".to_string()
        } else {
            format!("当前已安装模型暂不支持 {accel_name}，自动使用 CPU 运行")
        };
    }

    if fmt == "ort_cpu_fused" || fmt == "ortcpufused" {
        return "当前模型固定使用 CPU 运行".to_string();
    }

    if reason == "dynamic_frames_unsupported_on_npu"
        && !matches!(provider, "cuda" | "coreml")
    {
        return "当前离线语音模型暂不支持 NPU，自动使用 CPU 运行".to_string();
    }

    if (info.sherpa_plugin_ep_v2 == Some(false)
        || matches!(
            reason.as_str(),
            "sherpa_no_plugin_ep" | "qnn_native_unavailable"
        ))
        && !matches!(provider, "cuda" | "coreml")
    {
        return "当前语音引擎暂不支持 NPU 加速，自动使用 CPU 运行".to_string();
    }

    if info.npu_compatible
        || fmt == "static_qdq"
        || fmt == "staticqdq"
        || fmt == "ep_context"
        || fmt == "precompiled_context"
        || fmt == "float"
    {
        let cache_matches = model_cache_matches_target_ep(&outcome.report, info, target_ep, &reason);
        let effective_cache = if cache_matches { cache.as_str() } else { "" };
        return match effective_cache {
            "ready" => match info.npu_ms {
                Some(n) if n > 0.0 => {
                    format!("当前{model_label}已启用 {accel_name} 加速（约 {n:.1} ms）")
                }
                _ => format!("当前{model_label}已启用 {accel_name} 加速"),
            },
            "compiling" => format!("正在后台准备 {accel_name} 加速，期间自动使用 CPU 运行"),
            "slower_than_cpu" => "实测 CPU 更快，已自动使用 CPU 运行".to_string(),
            "failed" => {
                format!("{accel_name} 加速初始化失败，自动使用 CPU 运行（可点击「清理缓存」重试）")
            }
            _ => format!("当前{model_label}支持 {accel_name}，首次使用时自动启用"),
        };
    }

    if ep_is_npu {
        "当前已安装模型暂不支持 NPU，自动使用 CPU 运行".to_string()
    } else {
        format!("当前已安装模型暂不支持 {accel_name}，自动使用 CPU 运行")
    }
}

#[cfg(test)]
pub fn format_voice_compat_note(
    outcome: &NpuProbeOutcome,
    configured_provider: &str,
    probing: bool,
) -> String {
    if probing {
        return "正在检查语音模型状态…".to_string();
    }
    format_model_compat_status(
        outcome,
        &outcome.report.models.speech,
        configured_provider,
        "语音识别",
        "语音模型",
    )
}

pub fn format_guess_compat_note(
    outcome: &NpuProbeOutcome,
    configured_provider: &str,
    probing: bool,
) -> String {
    if probing {
        return "正在检查模型加速状态…".to_string();
    }
    let guess_note = format_model_compat_status(
        outcome,
        &outcome.report.models.guess,
        configured_provider,
        "整句猜想",
        "整句猜想模型",
    );
    format!("{guess_note}；候选重排固定 CPU 运行")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn assert_no_dev_jargon(text: &str) {
        for forbidden in [
            "DynamicQuantizeLinear",
            "*-npu-qdq.onnx",
            "*.npu.qdq.onnx",
            "NPU Compute Accelerator Device",
            "lm_step.ort",
            "Plugin EP v2",
            "static_qdq",
        ] {
            assert!(
                !text.contains(forbidden),
                "UI text leaked developer jargon `{forbidden}`: {text}"
            );
        }
    }

    #[test]
    fn maps_raw_windows_device_strings_to_clean_vendor_labels() {
        let cases = [
            (
                "vitisai",
                "VitisAIExecutionProvider",
                "AMD",
                "NPU Compute Accelerator Device",
                "已检测到 AMD NPU（VitisAI）",
            ),
            (
                "openvino",
                "OpenVINOExecutionProvider",
                "Intel",
                "NPU Compute Accelerator Device",
                "已检测到 Intel NPU（OpenVINO）",
            ),
            (
                "qnn",
                "QNNExecutionProvider",
                "Qualcomm",
                "NPU Compute Accelerator Device",
                "已检测到 Qualcomm NPU（QNN）",
            ),
        ];

        for (id, ep_name, vendor, raw_name, expected_title) in cases {
            let outcome = NpuProbeOutcome {
                probe_available: true,
                probe_error: String::new(),
                report: NpuProbeReport {
                    schema_version: 1,
                    platform: "windows".to_string(),
                    npu_detected: true,
                    npu_name: raw_name.to_string(),
                    providers: vec![NpuProviderInfo {
                        id: id.to_string(),
                        ep_name: ep_name.to_string(),
                        device_type: "npu".to_string(),
                        vendor: vendor.to_string(),
                        available: true,
                        ..NpuProviderInfo::default()
                    }],
                    ..NpuProbeReport::default()
                },
            };
            let banner = format_hardware_banner(&outcome, false);
            assert!(banner.npu_detected);
            assert!(banner.npu_ready);
            assert_eq!(banner.title, expected_title);
            assert_no_dev_jargon(&banner.title);
        }
    }

    #[test]
    fn provider_grouping_treats_vendor_npu_backends_as_prefer_npu() {
        for p in ["auto", "npu", "vitisai", "openvino", "qnn"] {
            assert!(is_npu_group_provider(p), "{p} should map to 优先 NPU");
            assert!(!is_custom_accelerator_provider(p));
        }
        for p in ["directml", "cuda", "coreml"] {
            assert!(!is_npu_group_provider(p));
            assert!(
                is_custom_accelerator_provider(p),
                "{p} should be recognized as custom backend"
            );
        }
        assert!(!is_npu_group_provider("cpu"));
        assert!(!is_custom_accelerator_provider("cpu"));
        assert_eq!(provider_display_name("cpu"), "CPU（默认）");
        assert_eq!(provider_display_name("auto"), "优先 NPU");
    }

    #[test]
    fn parses_amd_vitisai_detected_with_dynamic_int8_and_cached_guess() {
        let json = r#"{
            "schema_version": 1,
            "platform": "windows",
            "ort_version": "1.28.2",
            "ort_api_version": 28,
            "npu_detected": true,
            "npu_name": "NPU Compute Accelerator Device",
            "driver_version": "32.0.20102.4480",
            "ep_user_dir": "C:\\Users\\demo\\AppData\\Local\\ZheGuang\\runtime\\ep",
            "cache_dir": "C:\\Users\\demo\\AppData\\Local\\ZheGuang\\cache\\npu",
            "providers": [
                {
                    "id": "vitisai",
                    "ep_name": "VitisAIExecutionProvider",
                    "device_type": "npu",
                    "vendor": "AMD",
                    "source": "appx_workload",
                    "version": "2.1000.81.0",
                    "certified": true,
                    "available": true,
                    "library_path": "C:\\Users\\demo\\AppData\\Local\\ZheGuang\\runtime\\ep_links\\vitisai\\onnxruntime_vitisai_ep.dll"
                }
            ],
            "models": {
                "reranker": {
                    "model_name": "lm_step.ort",
                    "model_path": "C:\\Program Files\\ZheGuang\\shared\\rerank\\lm_step.ort",
                    "installed": true,
                    "format": "ort_cpu_fused",
                    "npu_compatible": false,
                    "active_provider": "cpu",
                    "cache_status": "not_applicable",
                    "reason": "ort_cpu_fused_pinned_cpu"
                },
                "guess": {
                    "model_name": "macbert4csc-npu-qdq.onnx",
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": true,
                    "configured_provider": "auto",
                    "active_provider": "vitisai",
                    "cache_status": "ready",
                    "reason": "npu_ready",
                    "cpu_ms": 328.8,
                    "npu_ms": 12.632
                },
                "speech": {
                    "model_name": "encoder.int8.onnx",
                    "installed": true,
                    "format": "dynamic_int8",
                    "npu_compatible": false,
                    "active_provider": "cpu",
                    "cache_status": "not_applicable",
                    "reason": "model_dynamic_int8"
                }
            }
        }"#;

        let report = parse_npu_probe_json(json).expect("valid AMD VitisAI JSON");
        assert_eq!(report.schema_version, 1);
        assert!(report.npu_detected);
        assert_eq!(report.providers.len(), 1);
        assert_eq!(report.providers[0].version, "2.1000.81.0");
        assert!(report.providers[0].certified);

        let outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report,
        };
        let banner = format_hardware_banner(&outcome, false);
        assert!(banner.npu_detected);
        assert!(banner.npu_ready);
        assert_eq!(banner.title, "已检测到 AMD NPU（VitisAI）");
        assert_no_dev_jargon(&banner.title);

        let voice_note = format_voice_compat_note(&outcome, "auto", false);
        assert_eq!(voice_note, "当前已安装模型暂不支持 NPU，自动使用 CPU 运行");
        assert_no_dev_jargon(&voice_note);

        let voice_cpu = format_voice_compat_note(&outcome, "cpu", false);
        assert_eq!(voice_cpu, "当前使用 CPU 推理");

        let guess_note = format_guess_compat_note(&outcome, "auto", false);
        assert_eq!(
            guess_note,
            "当前整句猜想已启用 NPU 加速（约 12.6 ms）；候选重排固定 CPU 运行"
        );
        assert!(!guess_note.contains('\n'));
        assert_no_dev_jargon(&guess_note);

        let guess_cpu = format_guess_compat_note(&outcome, "cpu", false);
        assert_eq!(guess_cpu, "当前使用 CPU 推理；候选重排固定 CPU 运行");
    }

    #[test]
    fn parses_cpu_only_machine_cleanly() {
        let json = r#"{
            "schema_version": 1,
            "platform": "windows",
            "ort_version": "1.28.2",
            "ort_api_version": 28,
            "npu_detected": false,
            "npu_name": "",
            "driver_version": "",
            "providers": [],
            "models": {}
        }"#;

        let report = parse_npu_probe_json(json).expect("valid CPU-only JSON");
        assert!(!report.npu_detected);
        assert!(report.providers.is_empty());
        assert!(!report.ep_user_dir.is_empty());
        assert!(!report.cache_dir.is_empty());

        let outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report,
        };
        let banner = format_hardware_banner(&outcome, false);
        assert!(!banner.npu_detected);
        assert!(!banner.npu_ready);
        assert_eq!(banner.title, "未检测到可用 NPU");

        let voice_auto = format_voice_compat_note(&outcome, "auto", false);
        assert_eq!(voice_auto, "当前自动使用 CPU 运行");
    }

    #[test]
    fn parses_static_qdq_npu_ready_with_latency_and_leading_noise() {
        let raw = "INFO: probing execution providers...\n{\"schema_version\":1,\"npu_detected\":true,\"npu_name\":\"Intel AI Boost\",\"providers\":[{\"id\":\"openvino\",\"ep_name\":\"OpenVINOExecutionProvider\",\"device_type\":\"npu\",\"vendor\":\"Intel\",\"available\":true}],\"models\":{\"guess\":{\"installed\":true,\"format\":\"static_qdq\",\"npu_compatible\":true,\"active_provider\":\"openvino\",\"cache_status\":\"ready\",\"cpu_ms\":31.9,\"npu_ms\":4.2}}}\n";
        let report = parse_npu_probe_json(raw).expect("tolerant JSON parse");
        assert!(report.npu_detected);
        assert!(report.models.guess.npu_compatible);
        assert_eq!(report.models.guess.cache_status, "ready");

        let outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report,
        };
        let banner = format_hardware_banner(&outcome, false);
        assert_eq!(banner.title, "已检测到 Intel NPU（OpenVINO）");
        let note = format_guess_compat_note(&outcome, "npu", false);
        assert_eq!(
            note,
            "当前整句猜想已启用 NPU 加速（约 4.2 ms）；候选重排固定 CPU 运行"
        );
        assert_no_dev_jargon(&note);
    }

    #[test]
    fn static_qdq_reports_cpu_fallback_when_npu_or_ep_missing() {
        // 1. CPU-only machine with static QDQ model installed (reason = npu_not_detected).
        let cpu_only_json = r#"{
            "schema_version": 1,
            "platform": "windows",
            "ort_version": "1.28.2",
            "ort_api_version": 28,
            "npu_detected": false,
            "npu_name": "",
            "providers": [],
            "models": {
                "guess": {
                    "model_name": "macbert4csc-npu-qdq.onnx",
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": true,
                    "active_provider": "cpu",
                    "cache_status": "missing",
                    "reason": "npu_not_detected"
                }
            }
        }"#;
        let cpu_outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report: parse_npu_probe_json(cpu_only_json).expect("valid cpu-only static_qdq JSON"),
        };
        let cpu_banner = format_hardware_banner(&cpu_outcome, false);
        assert!(!cpu_banner.npu_detected);
        assert!(!cpu_banner.npu_ready);
        let guess_auto = format_guess_compat_note(&cpu_outcome, "auto", false);
        assert!(guess_auto.contains("自动使用 CPU 运行"));
        assert!(guess_auto.contains("候选重排固定 CPU 运行"));
        assert!(!guess_auto.contains("首次使用时自动启用"));

        let guess_npu = format_guess_compat_note(&cpu_outcome, "npu", false);
        assert!(guess_npu.contains("自动使用 CPU 运行"));

        // 2. NPU detected, but EP plugin missing (npu_detected && !npu_ready -> show plugin dir button).
        let no_ep_json = r#"{
            "schema_version": 1,
            "platform": "windows",
            "ort_version": "1.28.2",
            "ort_api_version": 28,
            "npu_detected": true,
            "npu_name": "AMD Ryzen AI XDNA 2 NPU",
            "providers": [],
            "models": {
                "guess": {
                    "model_name": "macbert4csc-npu-qdq.onnx",
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": true,
                    "active_provider": "cpu",
                    "cache_status": "missing",
                    "reason": "ep_not_installed"
                },
                "speech": {
                    "model_name": "encoder.npu.qdq.onnx",
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": true,
                    "active_provider": "cpu",
                    "cache_status": "missing",
                    "reason": "ep_not_found"
                }
            }
        }"#;
        let no_ep_outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report: parse_npu_probe_json(no_ep_json).expect("valid missing-EP JSON"),
        };
        let no_ep_banner = format_hardware_banner(&no_ep_outcome, false);
        assert!(no_ep_banner.npu_detected);
        assert!(!no_ep_banner.npu_ready);
        assert_eq!(no_ep_banner.title, "已检测到 AMD NPU");

        let guess_missing_ep = format_guess_compat_note(&no_ep_outcome, "auto", false);
        assert!(guess_missing_ep.contains("缺少 NPU 加速插件"));
        assert!(guess_missing_ep.contains("自动使用 CPU 运行"));
        assert!(!guess_missing_ep.contains("首次使用时自动启用"));

        let voice_missing_ep = format_voice_compat_note(&no_ep_outcome, "vitisai", false);
        assert_eq!(voice_missing_ep, "缺少 NPU 加速插件，自动使用 CPU 运行");

        // 3. Mismatched manual vendor EP in settings.conf (only vitisai available, user wrote openvino).
        let vitisai_only_json = r#"{
            "schema_version": 1,
            "npu_detected": true,
            "npu_name": "AMD Ryzen AI XDNA 2 NPU",
            "providers": [
                {
                    "id": "vitisai",
                    "ep_name": "VitisAIExecutionProvider",
                    "device_type": "npu",
                    "vendor": "AMD",
                    "available": true
                }
            ],
            "models": {
                "speech": {
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": true,
                    "active_provider": "cpu",
                    "cache_status": "missing",
                    "reason": "configured_cpu"
                }
            }
        }"#;
        let vitisai_outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report: parse_npu_probe_json(vitisai_only_json).expect("valid vitisai-only JSON"),
        };
        let voice_mismatch = format_voice_compat_note(&vitisai_outcome, "openvino", false);
        assert_eq!(voice_mismatch, "未找到 OpenVINO 加速插件，自动使用 CPU 运行");
        let voice_match = format_voice_compat_note(&vitisai_outcome, "vitisai", false);
        assert_eq!(voice_match, "当前语音识别支持 NPU，首次使用时自动启用");
        assert_no_dev_jargon(&voice_match);
    }

    #[test]
    fn parses_json_ignoring_guids_and_trailing_braces() {
        let raw = concat!(
            "[WARN] probing ComputeAccelerator {f01a9d53-3ff6-48d2-9f97-c8a7004be10c}\n",
            "[INFO] {\"noise\": 123}\n",
            "{\"schema_version\":1,\"platform\":\"windows\",\"npu_detected\":true,",
            "\"npu_name\":\"AMD Ryzen AI XDNA 2 NPU\",",
            "\"providers\":[{\"id\":\"vitisai\",\"ep_name\":\"VitisAIExecutionProvider\",",
            "\"device_type\":\"npu\",\"vendor\":\"AMD\",\"available\":true}]}\n",
            "[WARN] WinML cleanup GUID {deadbeef-0000-0000-0000-000000000001}\n"
        );
        let report = parse_npu_probe_json(raw).expect("should parse JSON despite braces/GUIDs");
        assert_eq!(report.schema_version, 1);
        assert!(report.npu_detected);
        assert_eq!(report.npu_name, "AMD Ryzen AI XDNA 2 NPU");
        assert_eq!(report.providers.len(), 1);
        assert_eq!(report.providers[0].id, "vitisai");
    }

    #[test]
    fn provider_switch_overrides_stale_reason_and_isolates_cache_status() {
        // 1. AMD XDNA 2 host: probed while `voice_provider=openvino` (stale `ep_not_installed`).
        let stale_reason_json = r#"{
            "schema_version": 1,
            "platform": "windows",
            "npu_detected": true,
            "npu_name": "AMD Ryzen AI XDNA 2 NPU",
            "providers": [
                {
                    "id": "vitisai",
                    "ep_name": "VitisAIExecutionProvider",
                    "device_type": "npu",
                    "vendor": "AMD",
                    "available": true
                }
            ],
            "models": {
                "speech": {
                    "model_name": "encoder.npu.qdq.onnx",
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": true,
                    "configured_provider": "openvino",
                    "active_provider": "cpu",
                    "cache_status": "missing",
                    "reason": "ep_not_installed"
                }
            }
        }"#;
        let stale_outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report: parse_npu_probe_json(stale_reason_json).unwrap(),
        };
        // Switching to VitisAI or Auto/NPU must NOT display stale ep_not_installed!
        for prov in ["vitisai", "auto", "npu"] {
            let note = format_voice_compat_note(&stale_outcome, prov, false);
            assert_eq!(
                note,
                "当前语音识别支持 NPU，首次使用时自动启用",
                "provider={prov} got unexpected note: {note}"
            );
            assert_no_dev_jargon(&note);
        }
        // Selecting openvino still reports missing OpenVINO plugin.
        let openvino_note = format_voice_compat_note(&stale_outcome, "openvino", false);
        assert_eq!(openvino_note, "未找到 OpenVINO 加速插件，自动使用 CPU 运行");

        // 2. Dual-EP host (vitisai + directml): probed under vitisai with ready cache & latency.
        // Switching to directml must NOT reuse vitisai's cache_status="ready" or latency.
        let dual_ep_json = r#"{
            "schema_version": 1,
            "platform": "windows",
            "npu_detected": true,
            "npu_name": "AMD Ryzen AI XDNA 2 NPU",
            "providers": [
                {
                    "id": "vitisai",
                    "ep_name": "VitisAIExecutionProvider",
                    "device_type": "npu",
                    "vendor": "AMD",
                    "available": true
                },
                {
                    "id": "directml",
                    "ep_name": "DmlExecutionProvider",
                    "device_type": "gpu",
                    "vendor": "Microsoft",
                    "available": true
                }
            ],
            "models": {
                "speech": {
                    "model_name": "encoder.npu.qdq.onnx",
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": true,
                    "configured_provider": "vitisai",
                    "active_provider": "vitisai",
                    "cache_status": "ready",
                    "reason": "npu_ready",
                    "cpu_ms": 28.0,
                    "npu_ms": 5.1
                },
                "guess": {
                    "model_name": "macbert4csc-npu-qdq.onnx",
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": true,
                    "configured_provider": "directml",
                    "active_provider": "cpu",
                    "cache_status": "failed",
                    "reason": "compile_failed"
                }
            }
        }"#;
        let dual_outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report: parse_npu_probe_json(dual_ep_json).unwrap(),
        };
        let vitisai_speech = format_voice_compat_note(&dual_outcome, "vitisai", false);
        assert_eq!(vitisai_speech, "当前语音识别已启用 NPU 加速（约 5.1 ms）");

        let auto_speech = format_voice_compat_note(&dual_outcome, "auto", false);
        assert_eq!(auto_speech, "当前语音识别已启用 NPU 加速（约 5.1 ms）");

        let dml_speech = format_voice_compat_note(&dual_outcome, "directml", false);
        assert_eq!(dml_speech, "当前语音识别支持 DirectML，首次使用时自动启用");
        assert!(!dml_speech.contains("5.1 ms"));

        // Guess probed under directml (failed) -> switching to npu (vitisai) must NOT reuse failed!
        let dml_guess = format_guess_compat_note(&dual_outcome, "directml", false);
        assert!(dml_guess.contains("初始化失败"));
        let npu_guess = format_guess_compat_note(&dual_outcome, "npu", false);
        assert!(!npu_guess.contains("初始化失败"));
        assert!(npu_guess.contains("当前整句猜想支持 NPU，首次使用时自动启用"));
    }

    #[test]
    fn auto_and_npu_ignore_gpu_only_ep_and_cuda_coreml_require_provider() {
        let gpu_only_json = r#"{
            "schema_version": 1,
            "platform": "windows",
            "npu_detected": false,
            "npu_name": "",
            "providers": [
                {
                    "id": "directml",
                    "ep_name": "DmlExecutionProvider",
                    "device_type": "gpu",
                    "vendor": "Microsoft",
                    "available": true
                }
            ],
            "models": {
                "guess": {
                    "model_name": "macbert4csc-npu-qdq.onnx",
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": true,
                    "active_provider": "cpu",
                    "cache_status": "missing",
                    "reason": "npu_not_detected"
                }
            }
        }"#;
        let report = parse_npu_probe_json(gpu_only_json).unwrap();
        assert!(!provider_ep_available_for(&report, "auto"));
        assert!(!provider_ep_available_for(&report, "npu"));
        assert!(provider_ep_available_for(&report, "directml"));
        assert!(!provider_ep_available_for(&report, "cuda"));
        assert!(!provider_ep_available_for(&report, "coreml"));
        assert!(!provider_ep_available_for(&report, "cpu"));

        let outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report,
        };
        let auto_note = format_guess_compat_note(&outcome, "auto", false);
        assert_eq!(auto_note, "当前自动使用 CPU 运行；候选重排固定 CPU 运行");

        let cuda_note = format_guess_compat_note(&outcome, "cuda", false);
        assert!(cuda_note.contains("未找到 CUDA 加速插件"));

        let coreml_note = format_guess_compat_note(&outcome, "coreml", false);
        assert!(coreml_note.contains("未找到 CoreML 加速插件"));
    }

    #[test]
    fn offline_dynamic_frames_and_missing_sherpa_plugin_ep_v2_report_cpu_fallback() {
        let offline_json = r#"{
            "schema_version": 1,
            "platform": "windows",
            "npu_detected": true,
            "npu_name": "AMD Ryzen AI XDNA 2 NPU",
            "providers": [
                {
                    "id": "vitisai",
                    "ep_name": "VitisAIExecutionProvider",
                    "device_type": "npu",
                    "vendor": "AMD",
                    "available": true
                }
            ],
            "models": {
                "speech": {
                    "model_name": "model.npu.qdq.onnx",
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": false,
                    "configured_provider": "vitisai",
                    "active_provider": "cpu",
                    "cache_status": "not_applicable",
                    "reason": "dynamic_frames_unsupported_on_npu",
                    "sherpa_plugin_ep_v2": true
                }
            }
        }"#;
        let outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report: parse_npu_probe_json(offline_json).unwrap(),
        };
        assert_eq!(outcome.report.models.speech.sherpa_plugin_ep_v2, Some(true));
        let note = format_voice_compat_note(&outcome, "vitisai", false);
        assert_eq!(note, "当前离线语音模型暂不支持 NPU，自动使用 CPU 运行");
        assert_no_dev_jargon(&note);

        let no_v2_json = r#"{
            "schema_version": 1,
            "platform": "windows",
            "npu_detected": true,
            "providers": [
                {
                    "id": "vitisai",
                    "ep_name": "VitisAIExecutionProvider",
                    "device_type": "npu",
                    "vendor": "AMD",
                    "available": true
                }
            ],
            "models": {
                "speech": {
                    "model_name": "encoder.npu.qdq.onnx",
                    "installed": true,
                    "format": "static_qdq",
                    "npu_compatible": true,
                    "configured_provider": "vitisai",
                    "active_provider": "cpu",
                    "cache_status": "missing",
                    "reason": "sherpa_no_plugin_ep",
                    "sherpa_plugin_ep_v2": false
                }
            }
        }"#;
        let no_v2_outcome = NpuProbeOutcome {
            probe_available: true,
            probe_error: String::new(),
            report: parse_npu_probe_json(no_v2_json).unwrap(),
        };
        let no_v2_note = format_voice_compat_note(&no_v2_outcome, "auto", false);
        assert_eq!(no_v2_note, "当前语音引擎暂不支持 NPU 加速，自动使用 CPU 运行");
        assert_no_dev_jargon(&no_v2_note);
    }

    #[test]
    fn rejects_malformed_or_empty_json_gracefully() {
        assert!(parse_npu_probe_json("").is_err());
        assert!(parse_npu_probe_json("not json at all").is_err());
        assert!(parse_npu_probe_json("{\"schema_version\": ").is_err());
    }

    #[test]
    fn clear_cache_directory_contents_removes_files_and_subdirs() {
        let dir = std::env::temp_dir().join(format!(
            "zg_npu_cache_test_{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(dir.join("sub")).unwrap();
        fs::write(dir.join("a.ctx.onnx"), b"stub").unwrap();
        fs::write(dir.join("sub").join("b.json"), b"{}").unwrap();

        let removed = clear_cache_directory_contents(&dir).unwrap();
        assert_eq!(removed, 2);
        assert!(dir.is_dir());
        assert_eq!(fs::read_dir(&dir).unwrap().count(), 0);
        let _ = fs::remove_dir_all(&dir);
    }
}
