// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use crate::error::{Result, SyncError};

#[cfg(windows)]
pub fn read_system_clipboard() -> Option<String> {
    use std::thread;
    use std::time::Duration;
    use windows_sys::Win32::Foundation::HANDLE;
    use windows_sys::Win32::System::DataExchange::{
        CloseClipboard, GetClipboardData, IsClipboardFormatAvailable, OpenClipboard,
    };
    use windows_sys::Win32::System::Memory::{GlobalLock, GlobalUnlock};

    const CF_UNICODETEXT: u32 = 13;

    for attempt in 0..4 {
        unsafe {
            if OpenClipboard(std::ptr::null_mut()) != 0 {
                let mut result = None;
                if IsClipboardFormatAvailable(CF_UNICODETEXT) != 0 {
                    let handle: HANDLE = GetClipboardData(CF_UNICODETEXT);
                    if !handle.is_null() {
                        let ptr = GlobalLock(handle) as *const u16;
                        if !ptr.is_null() {
                            let mut len = 0usize;
                            while *ptr.add(len) != 0 {
                                len += 1;
                            }
                            let slice = std::slice::from_raw_parts(ptr, len);
                            result = Some(String::from_utf16_lossy(slice));
                            GlobalUnlock(handle);
                        }
                    }
                }
                CloseClipboard();
                return result;
            }
        }
        if attempt < 3 {
            thread::sleep(Duration::from_millis(15));
        }
    }
    None
}

#[cfg(windows)]
pub fn write_system_clipboard(text: &str) -> Result<()> {
    use std::thread;
    use std::time::Duration;
    use windows_sys::Win32::Foundation::GlobalFree;
    use windows_sys::Win32::System::DataExchange::{
        CloseClipboard, EmptyClipboard, OpenClipboard, SetClipboardData,
    };
    use windows_sys::Win32::System::Memory::{
        GlobalAlloc, GlobalLock, GlobalUnlock, GMEM_MOVEABLE,
    };

    const CF_UNICODETEXT: u32 = 13;

    let wide: Vec<u16> = text.encode_utf16().chain(std::iter::once(0u16)).collect();
    let byte_len = wide.len() * std::mem::size_of::<u16>();

    for attempt in 0..5 {
        unsafe {
            if OpenClipboard(std::ptr::null_mut()) != 0 {
                if EmptyClipboard() == 0 {
                    CloseClipboard();
                    return Err(SyncError::msg("写入系统剪贴板失败：EmptyClipboard 失败"));
                }
                let hmem = GlobalAlloc(GMEM_MOVEABLE, byte_len);
                if hmem.is_null() {
                    CloseClipboard();
                    return Err(SyncError::msg("写入系统剪贴板失败：内存分配失败"));
                }
                let dst = GlobalLock(hmem) as *mut u16;
                if dst.is_null() {
                    GlobalFree(hmem);
                    CloseClipboard();
                    return Err(SyncError::msg("写入系统剪贴板失败：GlobalLock 失败"));
                }
                std::ptr::copy_nonoverlapping(wide.as_ptr(), dst, wide.len());
                GlobalUnlock(hmem);
                let set = SetClipboardData(CF_UNICODETEXT, hmem);
                if set.is_null() {
                    GlobalFree(hmem);
                    CloseClipboard();
                    return Err(SyncError::msg("写入系统剪贴板失败：SetClipboardData 失败"));
                }
                CloseClipboard();
                return Ok(());
            }
        }
        if attempt < 4 {
            thread::sleep(Duration::from_millis(20));
        }
    }
    Err(SyncError::msg("写入系统剪贴板失败：剪贴板被占用"))
}

#[cfg(target_os = "macos")]
pub fn read_system_clipboard() -> Option<String> {
    use std::io::Read;
    use std::path::Path;
    use std::process::{Command, Stdio};
    use std::time::{Duration, Instant};

    let pbpaste = if Path::new("/usr/bin/pbpaste").exists() {
        "/usr/bin/pbpaste"
    } else {
        "pbpaste"
    };
    let mut child = Command::new(pbpaste)
        .env("LC_ALL", "en_US.UTF-8")
        .env("LANG", "en_US.UTF-8")
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .ok()?;
    let mut stdout = child.stdout.take();
    let deadline = Instant::now() + Duration::from_secs(2);
    let reader_handle = std::thread::spawn(move || {
        let mut buf = Vec::new();
        if let Some(mut s) = stdout.take() {
            let _ = s.read_to_end(&mut buf);
        }
        buf
    });
    loop {
        match child.try_wait() {
            Ok(Some(status)) => {
                let bytes = reader_handle.join().unwrap_or_default();
                if status.success() {
                    return String::from_utf8(bytes).ok();
                }
                return None;
            }
            Ok(None) => {
                if Instant::now() >= deadline {
                    let _ = child.kill();
                    let _ = child.wait();
                    return None;
                }
                std::thread::sleep(Duration::from_millis(10));
            }
            Err(_) => return None,
        }
    }
}

#[cfg(target_os = "macos")]
pub fn write_system_clipboard(text: &str) -> Result<()> {
    use std::io::Write;
    use std::path::Path;
    use std::process::{Command, Stdio};
    use std::time::{Duration, Instant};

    let pbcopy = if Path::new("/usr/bin/pbcopy").exists() {
        "/usr/bin/pbcopy"
    } else {
        "pbcopy"
    };
    let mut child = Command::new(pbcopy)
        .env("LC_ALL", "en_US.UTF-8")
        .env("LANG", "en_US.UTF-8")
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| SyncError::msg(format!("无法启动 pbcopy：{e}")))?;
    if let Some(mut stdin) = child.stdin.take() {
        let _ = stdin.write_all(text.as_bytes());
    }
    let deadline = Instant::now() + Duration::from_secs(2);
    loop {
        match child.try_wait() {
            Ok(Some(status)) => {
                if status.success() {
                    return Ok(());
                }
                return Err(SyncError::msg("写入系统剪贴板失败：pbcopy 返回非零状态"));
            }
            Ok(None) => {
                if Instant::now() >= deadline {
                    let _ = child.kill();
                    let _ = child.wait();
                    return Err(SyncError::msg("写入系统剪贴板超时"));
                }
                std::thread::sleep(Duration::from_millis(10));
            }
            Err(e) => {
                return Err(SyncError::msg(format!("等待 pbcopy 失败：{e}")));
            }
        }
    }
}

#[cfg(all(unix, not(target_os = "macos")))]
pub fn read_system_clipboard() -> Option<String> {
    use std::env;
    use std::io::Read;
    use std::process::{Command, Stdio};
    use std::time::{Duration, Instant};

    let mut candidates: Vec<(&str, Vec<&str>)> = Vec::new();
    if env::var("WAYLAND_DISPLAY")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .is_some()
    {
        candidates.push(("wl-paste", vec!["-n"]));
    }
    if env::var("DISPLAY")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .is_some()
    {
        candidates.push(("xclip", vec!["-o", "-selection", "clipboard"]));
        candidates.push(("xsel", vec!["--clipboard", "--output"]));
    }

    for (prog, args) in candidates {
        let Ok(mut child) = Command::new(prog)
            .args(&args)
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
        else {
            continue;
        };
        let mut stdout = child.stdout.take();
        let deadline = Instant::now() + Duration::from_secs(2);
        let mut bytes = Vec::new();
        let reader_handle = std::thread::spawn(move || {
            let mut buf = Vec::new();
            if let Some(mut s) = stdout.take() {
                let _ = s.read_to_end(&mut buf);
            }
            buf
        });
        loop {
            match child.try_wait() {
                Ok(Some(status)) => {
                    if let Ok(b) = reader_handle.join() {
                        bytes = b;
                    }
                    if status.success() {
                        return String::from_utf8(bytes).ok();
                    }
                    break;
                }
                Ok(None) => {
                    if Instant::now() >= deadline {
                        let _ = child.kill();
                        let _ = child.wait();
                        break;
                    }
                    std::thread::sleep(Duration::from_millis(10));
                }
                Err(_) => break,
            }
        }
    }
    None
}

#[cfg(all(unix, not(target_os = "macos")))]
pub fn write_system_clipboard(text: &str) -> Result<()> {
    use std::env;
    use std::io::Write;
    use std::process::{Command, Stdio};
    use std::time::{Duration, Instant};

    let mut candidates: Vec<(&str, Vec<&str>)> = Vec::new();
    if env::var("WAYLAND_DISPLAY")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .is_some()
    {
        candidates.push(("wl-copy", vec![]));
    }
    if env::var("DISPLAY")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .is_some()
    {
        candidates.push(("xclip", vec!["-selection", "clipboard"]));
        candidates.push(("xsel", vec!["--clipboard", "--input"]));
    }
    if candidates.is_empty() {
        return Err(SyncError::msg(
            "找不到 wl-copy / xclip / xsel，无法写入系统剪贴板",
        ));
    }

    for (prog, args) in candidates {
        let Ok(mut child) = Command::new(prog)
            .args(&args)
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
        else {
            continue;
        };
        if let Some(mut stdin) = child.stdin.take() {
            let _ = stdin.write_all(text.as_bytes());
        }
        let deadline = Instant::now() + Duration::from_secs(2);
        loop {
            match child.try_wait() {
                Ok(Some(status)) => {
                    if status.success() {
                        return Ok(());
                    }
                    break;
                }
                Ok(None) => {
                    if Instant::now() >= deadline {
                        let _ = child.kill();
                        let _ = child.wait();
                        break;
                    }
                    std::thread::sleep(Duration::from_millis(10));
                }
                Err(_) => break,
            }
        }
    }
    Err(SyncError::msg("写入系统剪贴板失败"))
}
