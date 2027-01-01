// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// OS-specific desktop integration (Win32 implementation for Windows + native Linux integration).

use crate::paths::{home_dir, self_exe_dir};
use crate::skin_settings::SystemThemeState;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};

pub const IS_WINDOWS: bool = cfg!(windows);
pub const IS_MACOS: bool = cfg!(target_os = "macos");
pub const IS_LINUX: bool = cfg!(target_os = "linux");
pub const HAS_NATIVE_POPUP_SKIN: bool = IS_WINDOWS || IS_MACOS;
pub const HAS_IN_APP_UPDATER: bool = IS_WINDOWS || IS_LINUX;
pub const USES_FCITX5_SKIN: bool = IS_LINUX;
pub const HAS_FLOATING_STATUS_BAR: bool = IS_WINDOWS || IS_MACOS;

#[cfg(windows)]
pub const CLI_EXE_NAME: &str = "zheguang-cli.exe";
#[cfg(not(windows))]
pub const CLI_EXE_NAME: &str = "zheguang-cli";
#[cfg(windows)]
pub const SYNC_EXE_NAME: &str = "zheguang-sync.exe";
#[cfg(not(windows))]
pub const SYNC_EXE_NAME: &str = "zheguang-sync";
#[cfg(windows)]
pub const SPEECH_EXE_NAME: &str = "zheguang-speech.exe";
#[cfg(not(windows))]
pub const SPEECH_EXE_NAME: &str = "zheguang-speech";

pub fn open_directory_in_file_manager(dir: &Path) {
    let _ = std::fs::create_dir_all(dir);
    #[cfg(windows)]
    {
        let _ = Command::new("explorer.exe").arg(dir).spawn();
    }
    #[cfg(target_os = "macos")]
    {
        let _ = Command::new("open").arg(dir).spawn();
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        let _ = Command::new("xdg-open").arg(dir).spawn();
    }
}

#[derive(Debug, Clone)]
pub struct ProcessResult {
    pub exit_code: i32,
    pub output_utf8: String,
    pub stdout_utf8: String,
    #[allow(dead_code)]
    pub stderr_utf8: String,
}

fn is_cli_exe_name(exe_name: &str) -> bool {
    let base = exe_name.strip_suffix(".exe").unwrap_or(exe_name);
    base.eq_ignore_ascii_case("zheguang-cli")
}

/// Walks up from `start_dir` (e.g. `desktop-settings-rs/target/{debug,release}`) toward the
/// repository root to locate a locally built companion binary before falling back to system
/// installation folders such as `%ProgramFiles%\ZheGuang`.
pub fn resolve_dev_tree_executable(start_dir: &Path, exe_name: &str) -> Option<PathBuf> {
    if start_dir.as_os_str().is_empty() {
        return None;
    }
    #[cfg(not(windows))]
    let base_name = exe_name.strip_suffix(".exe").unwrap_or(exe_name);

    for ancestor in start_dir.ancestors().take(7) {
        #[cfg(windows)]
        {
            for rel in [
                ["windows", "build-x64", "Release"],
                ["windows", "build-x64", "RelWithDebInfo"],
                ["windows", "build-x64", "Debug"],
                ["windows", "build", "Release"],
            ] {
                let candidate = ancestor
                    .join(rel[0])
                    .join(rel[1])
                    .join(rel[2])
                    .join(exe_name);
                if candidate.is_file() {
                    return Some(candidate);
                }
            }
        }
        #[cfg(not(windows))]
        {
            for rel in [
                ["linux", "build"],
                ["build", "Release"],
                ["build", ""],
            ] {
                let mut dir = ancestor.join(rel[0]);
                if !rel[1].is_empty() {
                    dir = dir.join(rel[1]);
                }
                let candidate = dir.join(base_name);
                if candidate.is_file() {
                    return Some(candidate);
                }
            }
        }
    }
    None
}

pub fn resolve_sibling_executable(exe_name: &str) -> Option<PathBuf> {
    if is_cli_exe_name(exe_name) {
        if let Some(custom) = std::env::var_os("ZHEGUANG_CLI_PATH") {
            if !custom.is_empty() {
                let candidate = PathBuf::from(custom);
                if candidate.is_file() {
                    return Some(candidate);
                }
            }
        }
    }

    let exe_dir = self_exe_dir();
    if !exe_dir.as_os_str().is_empty() {
        let local = exe_dir.join(exe_name);
        if local.is_file() {
            return Some(local);
        }
        if let Some(dev_exe) = resolve_dev_tree_executable(&exe_dir, exe_name) {
            return Some(dev_exe);
        }
    }

    #[cfg(windows)]
    {
        let pf = std::env::var_os("ProgramFiles")
            .map(PathBuf::from)
            .unwrap_or_else(|| PathBuf::from(r"C:\Program Files"));
        let installed = pf.join("ZheGuang").join(exe_name);
        if installed.is_file() {
            return Some(installed);
        }
    }

    #[cfg(target_os = "macos")]
    {
        let base_name = exe_name.strip_suffix(".exe").unwrap_or(exe_name);
        if !exe_dir.as_os_str().is_empty() {
            if let Some(bundle_macos) = exe_dir
                .parent()
                .and_then(|p| p.parent())
                .and_then(|p| p.parent())
                .map(|p| p.join("MacOS"))
            {
                let bundled = bundle_macos.join(base_name);
                if bundled.is_file() {
                    return Some(bundled);
                }
            }
        }
        if let Some(home) = std::env::var_os("HOME") {
            let candidate = PathBuf::from(&home)
                .join("Library/Input Methods/ZheGuang.app/Contents/MacOS")
                .join(base_name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
        let sys_candidate =
            Path::new("/Library/Input Methods/ZheGuang.app/Contents/MacOS").join(base_name);
        if sys_candidate.is_file() {
            return Some(sys_candidate);
        }
        let hb_candidate = Path::new("/opt/homebrew/bin").join(base_name);
        if hb_candidate.is_file() {
            return Some(hb_candidate);
        }
    }

    #[cfg(not(windows))]
    {
        let base_name = exe_name.strip_suffix(".exe").unwrap_or(exe_name);
        if !exe_dir.as_os_str().is_empty() {
            let local = exe_dir.join(base_name);
            if local.is_file() {
                return Some(local);
            }
        }
        if let Some(home) = std::env::var_os("HOME") {
            let candidate = PathBuf::from(home).join(".local/bin").join(base_name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
        for dir in ["/usr/local/bin", "/usr/bin"] {
            let candidate = Path::new(dir).join(base_name);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }

    if let Some(path_var) = std::env::var_os("PATH") {
        for dir in std::env::split_paths(&path_var) {
            let candidate = dir.join(exe_name);
            if candidate.is_file() {
                return Some(candidate);
            }
            #[cfg(not(windows))]
            {
                let stripped = exe_name.strip_suffix(".exe").unwrap_or(exe_name);
                let alt = dir.join(stripped);
                if alt.is_file() {
                    return Some(alt);
                }
            }
        }
    }
    None
}

#[cfg(windows)]
mod win_job {
    use std::ffi::c_void;
    use std::mem::size_of;
    use windows_sys::Win32::Foundation::{CloseHandle, HANDLE};

    const JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS: u32 = 9;
    const JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE: u32 = 0x0000_2000;

    #[repr(C)]
    #[derive(Default)]
    struct JobObjectBasicLimitInformation {
        per_process_user_time_limit: i64,
        per_job_user_time_limit: i64,
        limit_flags: u32,
        minimum_working_set_size: usize,
        maximum_working_set_size: usize,
        active_process_limit: u32,
        affinity: usize,
        priority_class: u32,
        scheduling_class: u32,
    }

    #[repr(C)]
    #[derive(Default)]
    struct IoCounters {
        read_operation_count: u64,
        write_operation_count: u64,
        other_operation_count: u64,
        read_transfer_count: u64,
        write_transfer_count: u64,
        other_transfer_count: u64,
    }

    #[repr(C)]
    #[derive(Default)]
    pub struct JobObjectExtendedLimitInformation {
        basic_limit_information: JobObjectBasicLimitInformation,
        io_info: IoCounters,
        process_memory_limit: usize,
        job_memory_limit: usize,
        peak_process_memory_used: usize,
        peak_job_memory_used: usize,
    }

    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn CreateJobObjectW(lp_job_attributes: *const c_void, lp_name: *const u16) -> HANDLE;
        fn SetInformationJobObject(
            h_job: HANDLE,
            job_object_information_class: u32,
            lp_job_object_information: *const c_void,
            cb_job_object_information_length: u32,
        ) -> i32;
        fn AssignProcessToJobObject(h_job: HANDLE, h_process: HANDLE) -> i32;
        fn TerminateJobObject(h_job: HANDLE, u_exit_code: u32) -> i32;
    }

    pub struct WinJobGuard(HANDLE);

    impl WinJobGuard {
        pub fn new_kill_on_close() -> Option<Self> {
            unsafe {
                let job = CreateJobObjectW(std::ptr::null(), std::ptr::null());
                if job.is_null() {
                    return None;
                }
                let mut info = JobObjectExtendedLimitInformation::default();
                info.basic_limit_information.limit_flags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
                let ok = SetInformationJobObject(
                    job,
                    JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS,
                    (&info as *const JobObjectExtendedLimitInformation).cast::<c_void>(),
                    size_of::<JobObjectExtendedLimitInformation>() as u32,
                );
                if ok == 0 {
                    CloseHandle(job);
                    return None;
                }
                Some(Self(job))
            }
        }

        pub fn assign_process(&self, proc_handle: HANDLE) {
            if !self.0.is_null() && !proc_handle.is_null() {
                unsafe {
                    let _ = AssignProcessToJobObject(self.0, proc_handle);
                }
            }
        }

        pub fn terminate(&self, exit_code: u32) {
            if !self.0.is_null() {
                unsafe {
                    let _ = TerminateJobObject(self.0, exit_code);
                }
            }
        }
    }

    impl Drop for WinJobGuard {
        fn drop(&mut self) {
            if !self.0.is_null() {
                unsafe {
                    CloseHandle(self.0);
                }
                self.0 = std::ptr::null_mut();
            }
        }
    }
}

pub fn run_hidden_process_capture(
    exe: &Path,
    args: &[String],
    timeout_ms: u64,
    extra_env: &[(String, String)],
) -> ProcessResult {
    let mut cmd = Command::new(exe);
    cmd.args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    for (k, v) in extra_env {
        if !k.is_empty() {
            cmd.env(k, v);
        }
    }
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let mut child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) => {
            let msg = format!("启动进程失败 ({e})");
            return ProcessResult {
                exit_code: 1,
                output_utf8: msg.clone(),
                stdout_utf8: String::new(),
                stderr_utf8: msg,
            };
        }
    };

    #[cfg(windows)]
    let job_guard = {
        use std::os::windows::io::AsRawHandle;
        let guard = win_job::WinJobGuard::new_kill_on_close();
        if let Some(ref j) = guard {
            j.assign_process(child.as_raw_handle());
        }
        guard
    };

    let stdout = child.stdout.take();
    let stderr = child.stderr.take();
    let (out_tx, out_rx) = std::sync::mpsc::sync_channel::<Vec<u8>>(1);
    let (err_tx, err_rx) = std::sync::mpsc::sync_channel::<Vec<u8>>(1);
    let out_thread = std::thread::spawn(move || {
        use std::io::Read;
        let mut buf = Vec::new();
        if let Some(mut s) = stdout {
            let _ = s.read_to_end(&mut buf);
        }
        let _ = out_tx.send(buf);
    });
    let err_thread = std::thread::spawn(move || {
        use std::io::Read;
        let mut buf = Vec::new();
        if let Some(mut s) = stderr {
            let _ = s.read_to_end(&mut buf);
        }
        let _ = err_tx.send(buf);
    });

    let deadline = Instant::now() + Duration::from_millis(timeout_ms);
    let mut exit_code = 1;
    loop {
        match child.try_wait() {
            Ok(Some(status)) => {
                exit_code = status.code().unwrap_or(1);
                break;
            }
            Ok(None) => {
                if Instant::now() >= deadline {
                    #[cfg(windows)]
                    if let Some(ref j) = job_guard {
                        j.terminate(124);
                    }
                    let _ = child.kill();
                    let _ = child.wait();
                    exit_code = 124;
                    break;
                }
                std::thread::sleep(Duration::from_millis(20));
            }
            Err(_) => break,
        }
    }

    #[cfg(windows)]
    drop(job_guard);

    let (out_bytes, err_bytes) = if exit_code == 124 {
        // Never block indefinitely on `.join()` after timeout if a grandchild kept pipes open.
        let out = out_rx
            .recv_timeout(Duration::from_millis(150))
            .unwrap_or_default();
        let err = err_rx
            .recv_timeout(Duration::from_millis(150))
            .unwrap_or_default();
        drop(out_thread);
        drop(err_thread);
        (out, err)
    } else {
        let _ = out_thread.join();
        let _ = err_thread.join();
        (
            out_rx.try_recv().unwrap_or_default(),
            err_rx.try_recv().unwrap_or_default(),
        )
    };

    let stdout_utf8 = String::from_utf8_lossy(&out_bytes).into_owned();
    let stderr_utf8 = String::from_utf8_lossy(&err_bytes).into_owned();
    let mut combined = out_bytes;
    if !err_bytes.is_empty() {
        if !combined.is_empty() && !combined.ends_with(b"\n") {
            combined.push(b'\n');
        }
        combined.extend_from_slice(&err_bytes);
    }
    ProcessResult {
        exit_code,
        output_utf8: String::from_utf8_lossy(&combined).into_owned(),
        stdout_utf8,
        stderr_utf8,
    }
}

pub fn launch_detached_process(exe: &Path, args: &[String]) -> bool {
    let mut cmd = Command::new(exe);
    cmd.args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const DETACHED_PROCESS: u32 = 0x0000_0008;
        cmd.creation_flags(DETACHED_PROCESS);
    }
    cmd.spawn().is_ok()
}

#[cfg(windows)]
mod imp {
    use super::*;
    use crate::model::build_settings_mutex_name;
    use crate::skin_settings::abgr_to_opaque_argb;
    use raw_window_handle::{HasWindowHandle, RawWindowHandle};
    use windows_sys::core::{GUID, HRESULT};
    use windows_sys::Win32::Foundation::{
        CloseHandle, GetLastError, LocalFree, ERROR_ACCESS_DENIED, ERROR_ALREADY_EXISTS,
        ERROR_FILE_NOT_FOUND, ERROR_SUCCESS, HANDLE, HWND, LPARAM, LRESULT, POINT, RECT, S_FALSE,
        S_OK, WPARAM,
    };
    use windows_sys::Win32::Graphics::Dwm::{DwmGetColorizationColor, DwmSetWindowAttribute};
    use windows_sys::Win32::Graphics::Gdi::{
        CreateRoundRectRgn, DeleteObject, GetMonitorInfoW, InvalidateRect, MonitorFromWindow,
        SetWindowRgn, MONITORINFO, MONITOR_DEFAULTTONEAREST,
    };
    use windows_sys::Win32::Security::Authorization::ConvertSidToStringSidW;
    use windows_sys::Win32::Security::{GetTokenInformation, TokenUser, TOKEN_QUERY, TOKEN_USER};
    use windows_sys::Win32::System::Com::{
        CoCreateInstance, CoInitializeEx, CoUninitialize, CLSCTX_INPROC_SERVER,
        COINIT_APARTMENTTHREADED,
    };
    use windows_sys::Win32::System::Registry::{
        RegCloseKey, RegCreateKeyExW, RegDeleteValueW, RegOpenKeyExW, RegQueryValueExW,
        RegSetValueExW, HKEY, HKEY_CLASSES_ROOT, HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE,
        KEY_QUERY_VALUE, KEY_READ, KEY_SET_VALUE, REG_DWORD, REG_EXPAND_SZ, REG_SZ,
    };
    use windows_sys::Win32::System::RemoteDesktop::ProcessIdToSessionId;
    use windows_sys::Win32::System::Threading::{
        CreateMutexW, GetCurrentProcess, GetCurrentProcessId, GetCurrentThreadId, OpenMutexW,
        OpenProcessToken,
    };
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{
        GetAsyncKeyState, ReleaseCapture, VK_LBUTTON,
    };
    use windows_sys::Win32::UI::Shell::ShellExecuteW;
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        CallNextHookEx, CallWindowProcW, DefWindowProcW, DestroyWindow, DispatchMessageW,
        EnumWindows, FindWindowW, GetWindowLongPtrW, GetWindowRect, GetWindowTextW, IsIconic,
        IsWindow, IsWindowVisible, IsZoomed, PeekMessageW, PostMessageW, SetForegroundWindow,
        SetWindowLongPtrW, SetWindowPos, SetWindowsHookExW, ShowWindow, TranslateMessage,
        UnhookWindowsHookEx, CWPSTRUCT, GWLP_WNDPROC, GWL_STYLE, HHOOK, MINMAXINFO, MSG, PM_REMOVE,
        SC_MAXIMIZE, SC_MINIMIZE, SC_MOVE, SC_RESTORE, SC_SIZE, SIZE_MAXIMIZED, SIZE_MINIMIZED,
        SIZE_RESTORED, STYLESTRUCT, SWP_FRAMECHANGED, SWP_NOACTIVATE, SWP_NOMOVE, SWP_NOSIZE,
        SWP_NOZORDER, SW_RESTORE, SW_SHOWNORMAL, WH_CALLWNDPROC, WMSZ_BOTTOM, WMSZ_BOTTOMLEFT,
        WMSZ_BOTTOMRIGHT, WMSZ_LEFT, WMSZ_RIGHT, WMSZ_TOP, WMSZ_TOPLEFT, WMSZ_TOPRIGHT, WM_CLOSE,
        WM_COMMAND, WM_ERASEBKGND, WM_GETMINMAXINFO, WM_NCACTIVATE, WM_NCDESTROY, WM_NCPAINT,
        WM_SETICON, WM_SETTEXT, WM_SHOWWINDOW, WM_SIZE, WM_STYLECHANGING, WM_SYNCPAINT,
        WM_SYSCOMMAND, WM_WINDOWPOSCHANGING, WNDPROC, WS_CAPTION, WS_VISIBLE,
    };
    const SYNCHRONIZE: u32 = 0x0010_0000;
    const WM_UAH_FIRST: u32 = 0x0090;
    const WM_UAH_LAST: u32 = 0x0095;
    const WM_NCUAHDRAWCAPTION: u32 = 0x00AE;
    const WM_NCUAHDRAWFRAME: u32 = 0x00AF;

    fn to_wide_null(s: &str) -> Vec<u16> {
        s.encode_utf16().chain(std::iter::once(0)).collect()
    }

    pub struct SingleInstanceGuard(HANDLE);

    impl Drop for SingleInstanceGuard {
        fn drop(&mut self) {
            if !self.0.is_null() {
                unsafe {
                    CloseHandle(self.0);
                }
            }
        }
    }

    unsafe extern "system" fn focus_existing_enum(hwnd: HWND, lparam: LPARAM) -> i32 {
        if unsafe { IsWindowVisible(hwnd) } == 0 {
            return 1;
        }
        let mut buf = [0u16; 128];
        let len = unsafe { GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32) };
        if len > 0 {
            let title = String::from_utf16_lossy(&buf[..len as usize]);
            if title.contains("晢珖输入法设置") {
                unsafe {
                    *(lparam as *mut HWND) = hwnd;
                }
                return 0;
            }
        }
        1
    }

    pub fn acquire_single_instance(home: &Path) -> Option<SingleInstanceGuard> {
        let name = to_wide_null(&build_settings_mutex_name(home));
        unsafe {
            let handle = CreateMutexW(std::ptr::null(), 0, name.as_ptr());
            if handle.is_null() {
                return None;
            }
            if GetLastError() == ERROR_ALREADY_EXISTS {
                let mut existing: HWND = std::ptr::null_mut();
                EnumWindows(
                    Some(focus_existing_enum),
                    (&mut existing as *mut HWND) as LPARAM,
                );
                if !existing.is_null() {
                    ShowWindow(existing, SW_RESTORE);
                    SetForegroundWindow(existing);
                }
                CloseHandle(handle);
                return None;
            }
            Some(SingleInstanceGuard(handle))
        }
    }

    fn read_hkcu_dword(subkey: &str, value_name: &str) -> Option<u32> {
        let sk = to_wide_null(subkey);
        let vn = to_wide_null(value_name);
        unsafe {
            let mut key: HKEY = std::ptr::null_mut();
            if RegOpenKeyExW(HKEY_CURRENT_USER, sk.as_ptr(), 0, KEY_QUERY_VALUE, &mut key)
                != ERROR_SUCCESS
            {
                return None;
            }
            let mut ty = 0u32;
            let mut val = 0u32;
            let mut sz = std::mem::size_of::<u32>() as u32;
            let rc = RegQueryValueExW(
                key,
                vn.as_ptr(),
                std::ptr::null_mut(),
                &mut ty,
                (&mut val as *mut u32) as *mut u8,
                &mut sz,
            );
            RegCloseKey(key);
            if rc == ERROR_SUCCESS && ty == REG_DWORD && sz == 4 {
                Some(val)
            } else {
                None
            }
        }
    }

    pub fn query_system_theme_state() -> SystemThemeState {
        let mut state = SystemThemeState::default();
        if let Some(light) = read_hkcu_dword(
            r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
            "AppsUseLightTheme",
        ) {
            state.dark = light == 0;
        }
        if let Some(accent) = read_hkcu_dword(r"Software\Microsoft\Windows\DWM", "AccentColor") {
            state.accent_argb = abgr_to_opaque_argb(accent);
            state.has_accent = true;
            return state;
        }
        if let Some(colorization) =
            read_hkcu_dword(r"Software\Microsoft\Windows\DWM", "ColorizationColor")
        {
            state.accent_argb = (colorization & 0x00FF_FFFF) | 0xFF00_0000;
            state.has_accent = true;
            return state;
        }
        unsafe {
            let mut dwm_col = 0u32;
            let mut opaque = 0i32;
            if DwmGetColorizationColor(&mut dwm_col, &mut opaque) == 0 {
                state.accent_argb = (dwm_col & 0x00FF_FFFF) | 0xFF00_0000;
                state.has_accent = true;
            }
        }
        state
    }

    fn hwnd_from_slint(window: &slint::Window) -> Option<HWND> {
        let win_handle = window.window_handle();
        let handle = win_handle.window_handle().ok()?;
        match handle.as_raw() {
            RawWindowHandle::Win32(win32) => Some(win32.hwnd.get() as HWND),
            _ => None,
        }
    }

    #[derive(Clone, Copy, PartialEq, Eq)]
    struct ChromeCache {
        hwnd: usize,
        dark: bool,
        border_argb: u32,
        maximized: bool,
        dwm_rounded: bool,
        rgn_size: (i32, i32),
        rgn_diam: i32,
    }

    thread_local! {
        static LAST_CHROME: std::cell::Cell<Option<ChromeCache>> = const { std::cell::Cell::new(None) };
        static MAIN_HWND: std::cell::Cell<usize> = const { std::cell::Cell::new(0) };
        static SUBCLASSED_HWND: std::cell::Cell<usize> = const { std::cell::Cell::new(0) };
        static ORIG_WNDPROC: std::cell::Cell<isize> = const { std::cell::Cell::new(0) };
        static PRE_SHOW_HOOK: std::cell::Cell<HHOOK> = const { std::cell::Cell::new(std::ptr::null_mut()) };
        static IN_RGN_SWP: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
        static WAS_MINIMIZED: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
    }

    #[repr(C)]
    #[allow(non_snake_case)]
    struct ITaskbarListVtbl {
        QueryInterface: unsafe extern "system" fn(
            *mut std::ffi::c_void,
            *const GUID,
            *mut *mut std::ffi::c_void,
        ) -> HRESULT,
        AddRef: unsafe extern "system" fn(*mut std::ffi::c_void) -> u32,
        Release: unsafe extern "system" fn(*mut std::ffi::c_void) -> u32,
        HrInit: unsafe extern "system" fn(*mut ITaskbarList) -> HRESULT,
        AddTab: unsafe extern "system" fn(*mut ITaskbarList, HWND) -> HRESULT,
        DeleteTab: unsafe extern "system" fn(*mut ITaskbarList, HWND) -> HRESULT,
        ActivateTab: unsafe extern "system" fn(*mut ITaskbarList, HWND) -> HRESULT,
        SetActiveAlt: unsafe extern "system" fn(*mut ITaskbarList, HWND) -> HRESULT,
    }

    #[repr(C)]
    #[allow(non_snake_case)]
    struct ITaskbarList {
        lpVtbl: *const ITaskbarListVtbl,
    }

    const CLSID_TASKBAR_LIST: GUID = GUID {
        data1: 0x56fd_f344,
        data2: 0xfd6d,
        data3: 0x11d0,
        data4: [0x95, 0x8a, 0x00, 0x60, 0x97, 0xc9, 0xa0, 0x90],
    };

    const IID_ITASKBAR_LIST: GUID = GUID {
        data1: 0x56fd_f342,
        data2: 0xfd6d,
        data3: 0x11d0,
        data4: [0x95, 0x8a, 0x00, 0x60, 0x97, 0xc9, 0xa0, 0x90],
    };

    /// Explicitly removes `hwnd` from Explorer's taskbar and Alt+Tab list via `ITaskbarList::DeleteTab`.
    /// Prevents Windows 11 Explorer from keeping a stale no-thumbnail ghost entry in Alt+Tab when
    /// Slint/winit hides the window and exits the event loop before async `DESTROY_MSG_ID` runs.
    fn delete_taskbar_tab(hwnd: HWND) {
        if hwnd.is_null() {
            return;
        }
        unsafe {
            let init_hr = CoInitializeEx(std::ptr::null(), COINIT_APARTMENTTHREADED as u32);
            let should_uninit = init_hr == S_OK || init_hr == S_FALSE;
            let mut raw: *mut std::ffi::c_void = std::ptr::null_mut();
            let hr = CoCreateInstance(
                &CLSID_TASKBAR_LIST,
                std::ptr::null_mut(),
                CLSCTX_INPROC_SERVER,
                &IID_ITASKBAR_LIST,
                &mut raw,
            );
            if hr >= 0 && !raw.is_null() {
                let tbl = raw as *mut ITaskbarList;
                let vtbl = (*tbl).lpVtbl;
                if !vtbl.is_null() {
                    if ((*vtbl).HrInit)(tbl) >= 0 {
                        let _ = ((*vtbl).DeleteTab)(tbl, hwnd);
                    }
                    ((*vtbl).Release)(raw);
                }
            }
            if should_uninit {
                CoUninitialize();
            }
        }
    }

    unsafe extern "system" fn frameless_wndproc(
        hwnd: HWND,
        msg: u32,
        wparam: WPARAM,
        lparam: LPARAM,
    ) -> LRESULT {
        let orig_raw = ORIG_WNDPROC.with(|c| c.get());
        let orig: WNDPROC = if orig_raw != 0 {
            Some(unsafe {
                std::mem::transmute::<
                    isize,
                    unsafe extern "system" fn(HWND, u32, WPARAM, LPARAM) -> LRESULT,
                >(orig_raw)
            })
        } else {
            None
        };

        match msg {
            WM_NCPAINT
            | WM_NCUAHDRAWCAPTION
            | WM_NCUAHDRAWFRAME
            | WM_UAH_FIRST..=WM_UAH_LAST => {
                // Suppress all GDI/uxtheme non-client frame/caption/menu painting so nothing
                // can bleed into the softbuffer GDI surface behind DWM corners.
                return 0;
            }
            WM_SYNCPAINT => {
                // DefWindowProcW(WM_SYNCPAINT) calls RedrawWindow(..., RDW_FRAME | RDW_ERASE)
                // when system/shell dialogs (such as IFileDialog) overlap or close. Repaint the
                // client area cleanly without triggering non-client frame painting.
                if unsafe { IsIconic(hwnd) == 0 } {
                    unsafe { InvalidateRect(hwnd, std::ptr::null(), 0) };
                }
                return 0;
            }
            WM_ERASEBKGND => {
                // Slint paints the full window surface; skip GDI erase to prevent resize flicker.
                return 1;
            }
            WM_STYLECHANGING => {
                // Ensure WS_CAPTION (WS_BORDER | WS_DLGFRAME) is never re-added by winit or
                // system calls, while keeping WS_THICKFRAME/WS_MAXIMIZEBOX/WS_MINIMIZEBOX for snap.
                if wparam == GWL_STYLE as WPARAM && lparam != 0 {
                    unsafe {
                        let ss = &mut *(lparam as *mut STYLESTRUCT);
                        ss.styleNew &= !WS_CAPTION;
                    }
                }
            }
            WM_GETMINMAXINFO => {
                // Without WS_CAPTION, DefWindowProcW maximizes to the full monitor rather than
                // rcWork (covering the taskbar). Forward to winit first for min/max track sizes,
                // then clamp ptMaxPosition/ptMaxSize to the current monitor's work area.
                let res = if let Some(p) = orig {
                    unsafe { CallWindowProcW(Some(p), hwnd, msg, wparam, lparam) }
                } else {
                    unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) }
                };
                if lparam != 0 {
                    unsafe {
                        let mon = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
                        let mut mi = MONITORINFO {
                            cbSize: std::mem::size_of::<MONITORINFO>() as u32,
                            rcMonitor: RECT { left: 0, top: 0, right: 0, bottom: 0 },
                            rcWork: RECT { left: 0, top: 0, right: 0, bottom: 0 },
                            dwFlags: 0,
                        };
                        if !mon.is_null() && GetMonitorInfoW(mon, &mut mi) != 0 {
                            let mmi = &mut *(lparam as *mut MINMAXINFO);
                            mmi.ptMaxPosition = POINT {
                                x: mi.rcWork.left - mi.rcMonitor.left,
                                y: mi.rcWork.top - mi.rcMonitor.top,
                            };
                            mmi.ptMaxSize = POINT {
                                x: mi.rcWork.right - mi.rcWork.left,
                                y: mi.rcWork.bottom - mi.rcWork.top,
                            };
                        }
                    }
                }
                return res;
            }
            WM_SIZE => {
                // On Win10 (no DWM rounded corners), update/clear SetWindowRgn and flush frame
                // state BEFORE winit/Slint renders the resized frame so maximizing from Aero Snap
                // never clips the newly exposed redirection surface.
                if wparam == SIZE_MINIMIZED as WPARAM {
                    WAS_MINIMIZED.with(|c| c.set(true));
                } else if wparam == SIZE_MAXIMIZED as WPARAM || wparam == SIZE_RESTORED as WPARAM {
                    sync_win10_rgn_before_paint(hwnd, wparam == SIZE_MAXIMIZED as WPARAM);
                    if WAS_MINIMIZED.with(|c| c.replace(false)) {
                        unsafe { InvalidateRect(hwnd, std::ptr::null(), 0) };
                    }
                }
            }
            WM_NCACTIVATE => {
                // Pass lParam = -1 so winit updates activation/focus state while DefWindowProcW
                // skips repainting any non-client area (keep original lParam while iconic).
                let forward_lparam = if unsafe { IsIconic(hwnd) != 0 } {
                    lparam
                } else {
                    -1isize
                };
                if let Some(p) = orig {
                    return unsafe { CallWindowProcW(Some(p), hwnd, msg, wparam, forward_lparam) };
                }
                return 1;
            }
            WM_SETTEXT | WM_SETICON => {
                // DefWindowProcW can paint a classic titlebar on WM_SETTEXT/WM_SETICON when
                // WS_VISIBLE and WS_CAPTION are set. Temporarily clear WS_VISIBLE while forwarding.
                if let Some(p) = orig {
                    let style = unsafe { GetWindowLongPtrW(hwnd, GWL_STYLE) };
                    if (style & WS_VISIBLE as isize) != 0 && (style & WS_CAPTION as isize) != 0 {
                        unsafe {
                            SetWindowLongPtrW(hwnd, GWL_STYLE, style & !(WS_VISIBLE as isize))
                        };
                        let res = unsafe { CallWindowProcW(Some(p), hwnd, msg, wparam, lparam) };
                        unsafe { SetWindowLongPtrW(hwnd, GWL_STYLE, style) };
                        return res;
                    }
                    return unsafe { CallWindowProcW(Some(p), hwnd, msg, wparam, lparam) };
                }
            }
            WM_NCDESTROY => {
                if MAIN_HWND.with(|c| c.get()) == hwnd as usize {
                    MAIN_HWND.with(|c| c.set(0));
                }
                if SUBCLASSED_HWND.with(|c| c.get()) == hwnd as usize {
                    if orig_raw != 0 {
                        unsafe { SetWindowLongPtrW(hwnd, GWLP_WNDPROC, orig_raw) };
                    }
                    SUBCLASSED_HWND.with(|c| c.set(0));
                    ORIG_WNDPROC.with(|c| c.set(0));
                    WAS_MINIMIZED.with(|c| c.set(false));
                }
            }
            _ => {}
        }

        if let Some(p) = orig {
            unsafe { CallWindowProcW(Some(p), hwnd, msg, wparam, lparam) }
        } else {
            unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) }
        }
    }

    fn strip_ws_caption(hwnd: HWND) {
        unsafe {
            let style = GetWindowLongPtrW(hwnd, GWL_STYLE);
            let stripped = style & !(WS_CAPTION as isize);
            if stripped != style {
                SetWindowLongPtrW(hwnd, GWL_STYLE, stripped);
                SetWindowPos(
                    hwnd,
                    std::ptr::null_mut(),
                    0,
                    0,
                    0,
                    0,
                    SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED,
                );
            }
        }
    }

    fn apply_win10_rgn_dims(
        hwnd: HWND,
        maximized: bool,
        w: i32,
        h: i32,
        diam: i32,
        redraw: i32,
    ) -> (i32, i32) {
        unsafe {
            if maximized {
                SetWindowRgn(hwnd, std::ptr::null_mut(), redraw);
                return (0, 0);
            }
            if w < 200 || h < 200 {
                return (0, 0);
            }
            let d = diam.max(16);
            let rgn = CreateRoundRectRgn(0, 0, w + 1, h + 1, d, d);
            if !rgn.is_null() && SetWindowRgn(hwnd, rgn, redraw) == 0 {
                DeleteObject(rgn as *mut _);
            }
            (w, h)
        }
    }

    fn apply_win10_rgn(hwnd: HWND, maximized: bool, diam: i32, redraw: i32) -> (i32, i32) {
        if maximized {
            return apply_win10_rgn_dims(hwnd, true, 0, 0, diam, redraw);
        }
        let mut rc = RECT { left: 0, top: 0, right: 0, bottom: 0 };
        if unsafe { GetWindowRect(hwnd, &mut rc) } == 0 {
            return (0, 0);
        }
        apply_win10_rgn_dims(hwnd, false, rc.right - rc.left, rc.bottom - rc.top, diam, redraw)
    }

    fn sync_win10_rgn_before_paint(hwnd: HWND, maximized: bool) {
        let Some(prev) = LAST_CHROME.with(|c| c.get()) else {
            return;
        };
        if prev.hwnd != hwnd as usize || prev.dwm_rounded || IN_RGN_SWP.with(|c| c.get()) {
            return;
        }
        let diam = if prev.rgn_diam > 0 { prev.rgn_diam } else { 28 };
        let transition = maximized != prev.maximized;
        let redraw = if transition { 1 } else { 0 };
        let rgn_size = apply_win10_rgn(hwnd, maximized, diam, redraw);
        if maximized || rgn_size != (0, 0) {
            LAST_CHROME.with(|c| {
                c.set(Some(ChromeCache {
                    maximized,
                    rgn_size,
                    rgn_diam: if maximized { 0 } else { diam },
                    ..prev
                }));
            });
        }
        if transition && maximized {
            IN_RGN_SWP.with(|c| c.set(true));
            unsafe {
                SetWindowPos(
                    hwnd,
                    std::ptr::null_mut(),
                    0,
                    0,
                    0,
                    0,
                    SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED,
                );
            }
            IN_RGN_SWP.with(|c| c.set(false));
        }
    }

    fn install_frameless_subclass(hwnd: HWND) {
        let hwnd_key = hwnd as usize;
        if hwnd_key == 0 {
            return;
        }
        MAIN_HWND.with(|c| c.set(hwnd_key));
        let hook = PRE_SHOW_HOOK.with(|c| c.replace(std::ptr::null_mut()));
        if !hook.is_null() {
            unsafe { UnhookWindowsHookEx(hook) };
        }
        if SUBCLASSED_HWND.with(|c| c.get()) != hwnd_key {
            unsafe {
                let prev =
                    SetWindowLongPtrW(hwnd, GWLP_WNDPROC, frameless_wndproc as *const () as isize);
                if prev != 0 {
                    ORIG_WNDPROC.with(|c| c.set(prev));
                    SUBCLASSED_HWND.with(|c| c.set(hwnd_key));
                }
            }
        }
        strip_ws_caption(hwnd);
    }

    unsafe extern "system" fn pre_show_cwp_hook(
        code: i32,
        wparam: WPARAM,
        lparam: LPARAM,
    ) -> LRESULT {
        let hook = PRE_SHOW_HOOK.with(|c| c.get());
        if code >= 0 && lparam != 0 && SUBCLASSED_HWND.with(|c| c.get()) == 0 {
            let cwp = unsafe { &*(lparam as *const CWPSTRUCT) };
            if matches!(
                cwp.message,
                WM_SHOWWINDOW | WM_WINDOWPOSCHANGING | WM_NCACTIVATE | WM_NCPAINT
            ) {
                let mut buf = [0u16; 64];
                let len = unsafe { GetWindowTextW(cwp.hwnd, buf.as_mut_ptr(), buf.len() as i32) };
                if len > 0 {
                    let title = String::from_utf16_lossy(&buf[..len as usize]);
                    if title.contains("晢珖输入法设置") {
                        install_frameless_subclass(cwp.hwnd);
                        if !hook.is_null() {
                            unsafe { UnhookWindowsHookEx(hook) };
                            PRE_SHOW_HOOK.with(|c| c.set(std::ptr::null_mut()));
                        }
                    }
                }
            }
        }
        unsafe { CallNextHookEx(hook, code, wparam, lparam) }
    }

    pub fn install_pre_show_frameless_hook() {
        if SUBCLASSED_HWND.with(|c| c.get()) != 0 {
            return;
        }
        if !PRE_SHOW_HOOK.with(|c| c.get()).is_null() {
            return;
        }
        unsafe {
            let hook = SetWindowsHookExW(
                WH_CALLWNDPROC,
                Some(pre_show_cwp_hook),
                std::ptr::null_mut(),
                GetCurrentThreadId(),
            );
            if !hook.is_null() {
                PRE_SHOW_HOOK.with(|c| c.set(hook));
            }
        }
    }

    pub fn is_window_maximized(window: &slint::Window) -> bool {
        if let Some(hwnd) = hwnd_from_slint(window) {
            return unsafe { IsZoomed(hwnd) != 0 };
        }
        window.is_maximized()
    }

    pub fn flush_win10_maximize_frame(window: &slint::Window) {
        let Some(hwnd) = hwnd_from_slint(window) else {
            return;
        };
        unsafe {
            SetWindowPos(
                hwnd,
                std::ptr::null_mut(),
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED,
            );
            InvalidateRect(hwnd, std::ptr::null(), 0);
        }
        window.request_redraw();
    }

    pub fn apply_window_chrome(window: &slint::Window, dark: bool, border_argb: u32) -> bool {
        let Some(hwnd) = hwnd_from_slint(window) else {
            return false;
        };
        install_frameless_subclass(hwnd);
        unsafe {
            if IsIconic(hwnd) != 0 {
                return LAST_CHROME.with(|c| c.get().map(|v| v.dwm_rounded).unwrap_or(false));
            }
            let hwnd_key = hwnd as usize;
            let maximized = IsZoomed(hwnd) != 0;
            let prev = LAST_CHROME.with(|c| c.get());

            // Fast path: on Win11 (dwm_rounded == true), resize without dark/border/maximize change
            // needs zero DWM/GDI calls, avoiding redundant recomposition or flicker during live drag.
            if let Some(p) = prev {
                if p.hwnd == hwnd_key
                    && p.dwm_rounded
                    && p.dark == dark
                    && p.border_argb == border_argb
                    && p.maximized == maximized
                {
                    return true;
                }
            }

            let dark_changed = prev.map_or(true, |p| p.hwnd != hwnd_key || p.dark != dark);
            if dark_changed {
                let dark_val: i32 = if dark { 1 } else { 0 };
                // DWMWA_USE_IMMERSIVE_DARK_MODE = 20
                let _ = DwmSetWindowAttribute(
                    hwnd,
                    20,
                    (&dark_val as *const i32) as *const _,
                    std::mem::size_of::<i32>() as u32,
                );
            }

            // DWMWA_WINDOW_CORNER_PREFERENCE = 33
            // DWMWCP_DONOTROUND = 1 when maximized, DWMWCP_ROUND = 2 when restored (Win11+).
            let corner_pref: u32 = if maximized { 1 } else { 2 };
            let dwm_rounded = DwmSetWindowAttribute(
                hwnd,
                33,
                (&corner_pref as *const u32) as *const _,
                std::mem::size_of::<u32>() as u32,
            ) == 0;
            if dwm_rounded {
                if prev.map_or(true, |p| {
                    p.hwnd != hwnd_key || !p.dwm_rounded || p.border_argb != border_argb
                }) {
                    // DWMWA_BORDER_COLOR = 34 (COLORREF = 0x00BBGGRR)
                    let r = (border_argb >> 16) & 0xFF;
                    let g = (border_argb >> 8) & 0xFF;
                    let b = border_argb & 0xFF;
                    let colorref: u32 = r | (g << 8) | (b << 16);
                    let _ = DwmSetWindowAttribute(
                        hwnd,
                        34,
                        (&colorref as *const u32) as *const _,
                        std::mem::size_of::<u32>() as u32,
                    );
                }
                LAST_CHROME.with(|c| {
                    c.set(Some(ChromeCache {
                        hwnd: hwnd_key,
                        dark,
                        border_argb,
                        maximized,
                        dwm_rounded: true,
                        rgn_size: (0, 0),
                        rgn_diam: 0,
                    }));
                });
                return true;
            }

            // Win10 fallback: SetWindowRgn rounded rect when not maximized or minimized.
            if maximized {
                if prev.map_or(true, |p| {
                    p.hwnd != hwnd_key || !p.maximized || p.rgn_size != (0, 0)
                }) {
                    apply_win10_rgn(hwnd, true, 0, 1);
                }
                LAST_CHROME.with(|c| {
                    c.set(Some(ChromeCache {
                        hwnd: hwnd_key,
                        dark,
                        border_argb,
                        maximized: true,
                        dwm_rounded: false,
                        rgn_size: (0, 0),
                        rgn_diam: 0,
                    }));
                });
            } else {
                let mut rc = RECT { left: 0, top: 0, right: 0, bottom: 0 };
                if GetWindowRect(hwnd, &mut rc) != 0 {
                    let w = rc.right - rc.left;
                    let h = rc.bottom - rc.top;
                    // Guard against transient tiny/zero rects during startup or DPI change:
                    // applying a tiny SetWindowRgn would clip hit-testing and make the window unclickable.
                    if w < 200 || h < 200 {
                        return false;
                    }
                    let scale = window.scale_factor().max(1.0);
                    let diam = (28.0 * scale).round().max(16.0) as i32;
                    let needs_rgn = prev.map_or(true, |p| {
                        p.hwnd != hwnd_key
                            || p.maximized
                            || p.rgn_size != (w, h)
                            || p.rgn_diam != diam
                    });
                    if needs_rgn {
                        let redraw = if prev.map_or(true, |p| p.maximized) { 1 } else { 0 };
                        apply_win10_rgn(hwnd, false, diam, redraw);
                    }
                    LAST_CHROME.with(|c| {
                        c.set(Some(ChromeCache {
                            hwnd: hwnd_key,
                            dark,
                            border_argb,
                            maximized: false,
                            dwm_rounded: false,
                            rgn_size: (w, h),
                            rgn_diam: diam,
                        }));
                    });
                }
            }
            false
        }
    }

    fn reset_slint_pointer_grab(window: &slint::Window) {
        // Dispatch an out-of-bounds PointerReleased + PointerExited so Slint's internal
        // mouse_grabber_stack is guaranteed empty without triggering `clicked` on any widget.
        let offscreen = slint::LogicalPosition::new(-1000.0, -1000.0);
        window.dispatch_event(slint::platform::WindowEvent::PointerReleased {
            position: offscreen,
            button: slint::platform::PointerEventButton::Left,
        });
        window.dispatch_event(slint::platform::WindowEvent::PointerExited);
    }

    fn run_native_syscommand_drag(window: &slint::Window, sys_cmd: u32) {
        // Must be called outside Slint's pointer-event callback (via invoke_from_event_loop).
        // First unwind Slint's TouchArea grabber; Windows' DefWindowProc modal move/size loop
        // consumes WM_LBUTTONUP and would otherwise leave Slint permanently stuck in pressed state.
        // Post WM_SYSCOMMAND (SC_MOVE | 0x0002 or SC_SIZE | WMSZ_*) asynchronously (PostMessageW,
        // NOT SendMessageW) so this user_event returns and releases winit's EventLoopRunner BEFORE
        // DefWindowProc enters its modal resize loop (preserving live relayout during drag) AND
        // without triggering WM_NCLBUTTONDOWN's classic non-client caption bar redraw.
        reset_slint_pointer_grab(window);
        let Some(hwnd) = hwnd_from_slint(window) else {
            return;
        };
        install_frameless_subclass(hwnd);
        unsafe {
            if (GetAsyncKeyState(VK_LBUTTON as i32) as u16 & 0x8000) == 0 {
                return;
            }
            ReleaseCapture();
            PostMessageW(hwnd, WM_SYSCOMMAND, sys_cmd as usize, 0);
        }
    }

    #[cfg(test)]
    pub(super) fn track_main_hwnd_for_test(hwnd: HWND) {
        MAIN_HWND.with(|c| c.set(hwnd as usize));
    }

    pub fn prepare_window_close(window: &slint::Window) {
        if let Some(hwnd) = hwnd_from_slint(window) {
            MAIN_HWND.with(|c| c.set(hwnd as usize));
            delete_taskbar_tab(hwnd);
        }
    }

    /// Synchronously destroys the main Win32 HWND after `ui.run()` returns and before `ExitProcess`.
    /// `winit`'s `Window::drop` only posts an asynchronous `DESTROY_MSG_ID` right before
    /// `event_loop.exit()`, so the HWND normally remains alive until kernel process teardown,
    /// which can leave a stale ghost pill in Windows 11 Alt+Tab.
    pub fn cleanup_window_on_exit() {
        let hook = PRE_SHOW_HOOK.with(|c| c.replace(std::ptr::null_mut()));
        if !hook.is_null() {
            unsafe { UnhookWindowsHookEx(hook) };
        }
        let hwnd_raw = {
            let main = MAIN_HWND.with(|c| c.replace(0));
            if main != 0 {
                main
            } else {
                SUBCLASSED_HWND.with(|c| c.get())
            }
        };
        if hwnd_raw == 0 {
            return;
        }
        let hwnd = hwnd_raw as HWND;
        unsafe {
            if IsWindow(hwnd) != 0 {
                delete_taskbar_tab(hwnd);
                DestroyWindow(hwnd);
                let mut msg: MSG = std::mem::zeroed();
                for _ in 0..32 {
                    if PeekMessageW(&mut msg, std::ptr::null_mut(), 0, 0, PM_REMOVE) == 0 {
                        break;
                    }
                    TranslateMessage(&msg);
                    DispatchMessageW(&msg);
                }
            }
        }
    }

    pub fn minimize_window(window: &slint::Window) {
        reset_slint_pointer_grab(window);
        let Some(hwnd) = hwnd_from_slint(window) else {
            window.set_minimized(true);
            return;
        };
        install_frameless_subclass(hwnd);
        unsafe {
            PostMessageW(hwnd, WM_SYSCOMMAND, SC_MINIMIZE as usize, 0);
        }
    }

    pub fn toggle_window_maximize(window: &slint::Window) {
        reset_slint_pointer_grab(window);
        let Some(hwnd) = hwnd_from_slint(window) else {
            window.set_maximized(!window.is_maximized());
            return;
        };
        install_frameless_subclass(hwnd);
        unsafe {
            let cmd = if IsZoomed(hwnd) != 0 {
                SC_RESTORE
            } else {
                SC_MAXIMIZE
            };
            PostMessageW(hwnd, WM_SYSCOMMAND, cmd as usize, 0);
        }
    }

    pub fn begin_window_drag(window: &slint::Window) {
        // SC_MOVE | 0x0002 (HTCAPTION) enters the native modal move loop (with Aero Snap)
        // without DefWindowProcW repainting a classic titlebar.
        run_native_syscommand_drag(window, SC_MOVE | 0x0002);
    }

    pub fn begin_window_resize(window: &slint::Window, edge: i32) {
        let wmsz = match edge {
            1 => WMSZ_LEFT,
            2 => WMSZ_RIGHT,
            3 => WMSZ_TOP,
            4 => WMSZ_BOTTOM,
            5 => WMSZ_TOPLEFT,
            6 => WMSZ_TOPRIGHT,
            7 => WMSZ_BOTTOMLEFT,
            8 => WMSZ_BOTTOMRIGHT,
            _ => return,
        };
        run_native_syscommand_drag(window, SC_SIZE | wmsz);
    }

    fn current_user_sid_string() -> String {
        unsafe {
            let mut token: HANDLE = std::ptr::null_mut();
            if OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) == 0 {
                return "S-1-5-18".into();
            }
            let mut len = 0u32;
            GetTokenInformation(token, TokenUser, std::ptr::null_mut(), 0, &mut len);
            let mut sid_str = String::new();
            if len > 0 {
                let mut buf = vec![0u8; len as usize];
                if GetTokenInformation(
                    token,
                    TokenUser,
                    buf.as_mut_ptr() as *mut _,
                    len,
                    &mut len,
                ) != 0
                {
                    let user = &*(buf.as_ptr() as *const TOKEN_USER);
                    let mut raw_sid: *mut u16 = std::ptr::null_mut();
                    if ConvertSidToStringSidW(user.User.Sid, &mut raw_sid) != 0
                        && !raw_sid.is_null()
                    {
                        let mut n = 0usize;
                        while *raw_sid.add(n) != 0 {
                            n += 1;
                        }
                        sid_str =
                            String::from_utf16_lossy(std::slice::from_raw_parts(raw_sid, n));
                        LocalFree(raw_sid as *mut _);
                    }
                }
            }
            CloseHandle(token);
            if sid_str.is_empty() {
                "S-1-5-18".into()
            } else {
                sid_str
            }
        }
    }

    pub fn is_server_process_running() -> bool {
        let sid = current_user_sid_string();
        let mut session_id = 0u32;
        unsafe {
            ProcessIdToSessionId(GetCurrentProcessId(), &mut session_id);
            let name = to_wide_null(&format!("Local\\ZheGuangServer_{sid}_{session_id}"));
            let h = OpenMutexW(SYNCHRONIZE, 0, name.as_ptr());
            if !h.is_null() {
                CloseHandle(h);
                return true;
            }
            GetLastError() == ERROR_ACCESS_DENIED
        }
    }

    fn reg_key_exists(root: HKEY, subkey: &str) -> bool {
        let sk = to_wide_null(subkey);
        unsafe {
            let mut key: HKEY = std::ptr::null_mut();
            let rc = RegOpenKeyExW(root, sk.as_ptr(), 0, KEY_READ, &mut key);
            if rc == ERROR_SUCCESS && !key.is_null() {
                RegCloseKey(key);
                true
            } else {
                false
            }
        }
    }

    pub fn is_tsf_tip_registered() -> bool {
        reg_key_exists(
            HKEY_LOCAL_MACHINE,
            r"SOFTWARE\Microsoft\CTF\TIP\{77C8A9E0-5E1B-4D4A-9B01-770000000001}\LanguageProfile\0x00000804\{77C8A9E0-5E1B-4D4A-9B01-770000000002}",
        ) || reg_key_exists(
            HKEY_CLASSES_ROOT,
            r"CLSID\{77C8A9E0-5E1B-4D4A-9B01-770000000001}",
        )
    }

    fn query_run_value(root: HKEY) -> bool {
        let sk = to_wide_null(r"Software\Microsoft\Windows\CurrentVersion\Run");
        let vn = to_wide_null("ZheGuangServer");
        unsafe {
            let mut key: HKEY = std::ptr::null_mut();
            if RegOpenKeyExW(root, sk.as_ptr(), 0, KEY_QUERY_VALUE, &mut key) != ERROR_SUCCESS {
                return false;
            }
            let mut ty = 0u32;
            let mut sz = 0u32;
            let rc = RegQueryValueExW(
                key,
                vn.as_ptr(),
                std::ptr::null_mut(),
                &mut ty,
                std::ptr::null_mut(),
                &mut sz,
            );
            RegCloseKey(key);
            rc == ERROR_SUCCESS && (ty == REG_SZ || ty == REG_EXPAND_SZ) && sz > 2
        }
    }

    pub fn is_hklm_autostart_registered() -> bool {
        query_run_value(HKEY_LOCAL_MACHINE)
    }

    pub fn is_effective_autostart_enabled() -> bool {
        query_run_value(HKEY_CURRENT_USER) || is_hklm_autostart_registered()
    }

    pub fn set_user_autostart_enabled(enabled: bool) -> bool {
        let sk = to_wide_null(r"Software\Microsoft\Windows\CurrentVersion\Run");
        let vn = to_wide_null("ZheGuangServer");
        unsafe {
            if !enabled {
                let mut key: HKEY = std::ptr::null_mut();
                if RegOpenKeyExW(HKEY_CURRENT_USER, sk.as_ptr(), 0, KEY_SET_VALUE, &mut key)
                    != ERROR_SUCCESS
                {
                    return true;
                }
                let rc = RegDeleteValueW(key, vn.as_ptr());
                RegCloseKey(key);
                return rc == ERROR_SUCCESS || rc == ERROR_FILE_NOT_FOUND;
            }
            let Some(server_exe) = resolve_sibling_executable("ZheGuangServer.exe") else {
                return false;
            };
            let cmd = format!("\"{}\"", server_exe.to_string_lossy());
            let cmd_w = to_wide_null(&cmd);
            let mut key: HKEY = std::ptr::null_mut();
            if RegCreateKeyExW(
                HKEY_CURRENT_USER,
                sk.as_ptr(),
                0,
                std::ptr::null_mut(),
                0,
                KEY_SET_VALUE,
                std::ptr::null(),
                &mut key,
                std::ptr::null_mut(),
            ) != ERROR_SUCCESS
            {
                return false;
            }
            let bytes = (cmd_w.len() * std::mem::size_of::<u16>()) as u32;
            let rc = RegSetValueExW(
                key,
                vn.as_ptr(),
                0,
                REG_SZ,
                cmd_w.as_ptr() as *const u8,
                bytes,
            );
            RegCloseKey(key);
            rc == ERROR_SUCCESS
        }
    }

    pub fn signal_running_server_close() {
        let cls = to_wide_null("ZheGuangServerHiddenWindow");
        unsafe {
            let hwnd = FindWindowW(cls.as_ptr(), std::ptr::null());
            if !hwnd.is_null() {
                PostMessageW(hwnd, WM_CLOSE, 0, 0);
                std::thread::sleep(Duration::from_millis(250));
            }
        }
    }

    pub fn signal_running_server_deploy() -> bool {
        let cls = to_wide_null("ZheGuangServerHiddenWindow");
        unsafe {
            let hwnd = FindWindowW(cls.as_ptr(), std::ptr::null());
            if !hwnd.is_null() {
                PostMessageW(hwnd, WM_COMMAND, 1001 /* kCmdDeploy */, 0);
                return true;
            }
        }
        false
    }

    pub fn open_windows_language_settings() {
        let op = to_wide_null("open");
        let target = to_wide_null("ms-settings:regionlanguage");
        unsafe {
            ShellExecuteW(
                std::ptr::null_mut(),
                op.as_ptr(),
                target.as_ptr(),
                std::ptr::null(),
                std::ptr::null(),
                SW_SHOWNORMAL,
            );
        }
    }

    pub fn open_windows_mic_privacy_settings() {
        let op = to_wide_null("open");
        let target = to_wide_null("ms-settings:privacy-microphone");
        unsafe {
            ShellExecuteW(
                std::ptr::null_mut(),
                op.as_ptr(),
                target.as_ptr(),
                std::ptr::null(),
                std::ptr::null(),
                SW_SHOWNORMAL,
            );
        }
    }

    pub fn launch_installer(
        installer_path: &Path,
        install_dir: Option<&Path>,
    ) -> Result<(), String> {
        let op = to_wide_null("open");
        let target = to_wide_null(&installer_path.to_string_lossy());
        let params_str = install_dir
            .filter(|d| d.join("Uninstall.exe").is_file() || d.join("ZheGuangTSF64.dll").is_file())
            .map(|d| format!("/D={}", d.to_string_lossy()));
        let params_wide = params_str.as_deref().map(to_wide_null);
        let work_wide = installer_path
            .parent()
            .map(|p| to_wide_null(&p.to_string_lossy()));
        let ret = unsafe {
            ShellExecuteW(
                std::ptr::null_mut(),
                op.as_ptr(),
                target.as_ptr(),
                params_wide
                    .as_ref()
                    .map(|v| v.as_ptr())
                    .unwrap_or(std::ptr::null()),
                work_wide
                    .as_ref()
                    .map(|v| v.as_ptr())
                    .unwrap_or(std::ptr::null()),
                SW_SHOWNORMAL,
            )
        };
        let code = ret as isize;
        if code > 32 {
            Ok(())
        } else if code == 5 {
            Err("已取消管理员权限授权，未启动安装程序".to_string())
        } else {
            Err(format!("无法启动安装程序（错误码 {code}）"))
        }
    }

    pub fn register_single_instance_raise_handler(_handler: Box<dyn Fn() + Send + Sync>) {}

    pub fn focus_window(_window: &slint::Window) {}

    pub fn is_fcitx5_running() -> bool {
        false
    }

    pub fn is_zheguang_addon_installed() -> bool {
        false
    }

    pub fn restart_fcitx5() -> Result<(), &'static str> {
        Err("仅 Linux 端支持重启 fcitx5")
    }

    pub fn open_fcitx5_configtool() -> Result<(), &'static str> {
        Err("仅 Linux 端支持打开 fcitx5 配置")
    }

    pub fn notify_macos_config_changed() {}

    pub fn notify_macos_skin_changed() {}

    pub fn is_macos_imk_installed() -> bool {
        false
    }

    pub fn is_macos_imk_running() -> bool {
        false
    }

    pub fn restart_macos_imk() -> Result<(), &'static str> {
        Err("仅 macOS 端支持重启输入法进程")
    }

    pub fn open_macos_keyboard_settings() {}
}

#[cfg(not(windows))]
mod imp {
    use super::*;
    use crate::model::build_settings_mutex_name;
    use i_slint_backend_winit::winit::window::{ResizeDirection, Theme as WinitTheme};
    use i_slint_backend_winit::WinitWindowAccessor;
    use slint::platform::{PointerEventButton, WindowEvent};
    use slint::LogicalPosition;
    use std::io::{Read, Write};
    use std::os::unix::net::{UnixListener, UnixStream};
    use std::sync::atomic::{AtomicU8, Ordering};
    use std::sync::{Mutex, OnceLock};

    static RAISE_HANDLER: OnceLock<Mutex<Option<Box<dyn Fn() + Send + Sync>>>> = OnceLock::new();
    /// 0 = unknown, 1 = light, 2 = dark (cached from winit native XDG portal / Wayland / X11 theme).
    static WINIT_THEME_CACHE: AtomicU8 = AtomicU8::new(0);
    static GSETTINGS_DARK_ONCE: OnceLock<Option<bool>> = OnceLock::new();

    pub struct SingleInstanceGuard {
        socket_path: Option<PathBuf>,
    }

    impl Drop for SingleInstanceGuard {
        fn drop(&mut self) {
            if let Some(path) = self.socket_path.take() {
                let _ = std::fs::remove_file(path);
            }
        }
    }

    fn single_instance_socket_path(home: &Path) -> PathBuf {
        let base = std::env::var_os("XDG_RUNTIME_DIR")
            .filter(|v| !v.is_empty())
            .map(PathBuf::from)
            .unwrap_or_else(std::env::temp_dir);
        let raw = build_settings_mutex_name(home);
        let safe: String = raw
            .chars()
            .map(|c| if c.is_ascii_alphanumeric() || c == '_' || c == '-' { c } else { '_' })
            .collect();
        base.join(format!("zheguang-settings-{safe}.sock"))
    }

    pub fn register_single_instance_raise_handler(handler: Box<dyn Fn() + Send + Sync>) {
        let cell = RAISE_HANDLER.get_or_init(|| Mutex::new(None));
        if let Ok(mut guard) = cell.lock() {
            *guard = Some(handler);
        }
    }

    pub fn acquire_single_instance(home: &Path) -> Option<SingleInstanceGuard> {
        let sock_path = single_instance_socket_path(home);
        if let Ok(mut stream) = UnixStream::connect(&sock_path) {
            let _ = stream.set_write_timeout(Some(Duration::from_millis(300)));
            let _ = stream.write_all(b"raise\n");
            return None;
        }
        let _ = std::fs::remove_file(&sock_path);
        match UnixListener::bind(&sock_path) {
            Ok(listener) => {
                use std::os::unix::fs::PermissionsExt;
                let _ = std::fs::set_permissions(
                    &sock_path,
                    std::fs::Permissions::from_mode(0o600),
                );
                std::thread::spawn(move || {
                    for conn in listener.incoming().flatten() {
                        let mut s = conn;
                        let _ = s.set_read_timeout(Some(Duration::from_millis(200)));
                        let mut buf = [0u8; 32];
                        let _ = s.read(&mut buf);
                        if let Some(cell) = RAISE_HANDLER.get() {
                            if let Ok(guard) = cell.lock() {
                                if let Some(cb) = guard.as_ref() {
                                    cb();
                                }
                            }
                        }
                    }
                });
                Some(SingleInstanceGuard {
                    socket_path: Some(sock_path),
                })
            }
            Err(_) => Some(SingleInstanceGuard { socket_path: None }),
        }
    }

    fn parse_kde_rgb(raw: &str) -> Option<(u8, u8, u8)> {
        let mut parts = raw.split(',').map(|s| s.trim().parse::<u8>().ok());
        let r = parts.next()??;
        let g = parts.next()??;
        let b = parts.next()??;
        Some((r, g, b))
    }

    fn read_kde_theme_hints() -> (Option<bool>, u32) {
        let home = match std::env::var_os("HOME") {
            Some(h) if !h.is_empty() => PathBuf::from(h),
            _ => return (None, 0),
        };
        let path = home.join(".config/kdeglobals");
        let Ok(content) = std::fs::read_to_string(&path) else {
            return (None, 0);
        };
        let mut section = String::new();
        let mut dark: Option<bool> = None;
        let mut accent: u32 = 0;
        for line in content.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() || trimmed.starts_with('#') || trimmed.starts_with(';') {
                continue;
            }
            if trimmed.starts_with('[') && trimmed.ends_with(']') {
                section = trimmed[1..trimmed.len() - 1].to_string();
                continue;
            }
            let Some((k, v)) = trimmed.split_once('=') else {
                continue;
            };
            let k = k.trim();
            let v = v.trim();
            if section == "General" && k == "AccentColor" {
                if let Some((r, g, b)) = parse_kde_rgb(v) {
                    accent = 0xFF00_0000 | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32);
                }
            } else if section == "Colors:Window" && k == "BackgroundNormal" {
                if let Some((r, g, b)) = parse_kde_rgb(v) {
                    let luma = (r as u32 * 299 + g as u32 * 587 + b as u32 * 114) / 1000;
                    dark = Some(luma < 128);
                }
            } else if section == "General" && k == "ColorScheme" && dark.is_none() {
                let lower = v.to_ascii_lowercase();
                if lower.contains("dark") || lower.contains("night") || lower.contains("noir") {
                    dark = Some(true);
                } else if lower.contains("light") || lower.contains("classic") {
                    dark = Some(false);
                }
            }
        }
        (dark, accent)
    }

    fn read_gtk_dark_hint() -> Option<bool> {
        if let Ok(theme) = std::env::var("GTK_THEME") {
            let lower = theme.to_ascii_lowercase();
            if lower.contains(":dark") || lower.ends_with("-dark") || lower.contains("dark") {
                return Some(true);
            }
        }
        let home = std::env::var_os("HOME").filter(|v| !v.is_empty())?;
        let base = PathBuf::from(home).join(".config");
        for rel in ["gtk-4.0/settings.ini", "gtk-3.0/settings.ini"] {
            if let Ok(content) = std::fs::read_to_string(base.join(rel)) {
                for line in content.lines() {
                    let trimmed = line.trim();
                    if let Some((k, v)) = trimmed.split_once('=') {
                        let k = k.trim();
                        let v = v.trim().to_ascii_lowercase();
                        if k == "gtk-application-prefer-dark-theme" {
                            if matches!(v.as_str(), "1" | "true" | "yes") {
                                return Some(true);
                            }
                            if matches!(v.as_str(), "0" | "false" | "no") {
                                return Some(false);
                            }
                        } else if k == "gtk-theme-name" && v.contains("dark") {
                            return Some(true);
                        }
                    }
                }
            }
        }
        None
    }

    fn probe_gsettings_dark_once() -> Option<bool> {
        *GSETTINGS_DARK_ONCE.get_or_init(|| {
            let out = Command::new("gsettings")
                .args(["get", "org.gnome.desktop.interface", "color-scheme"])
                .stdin(Stdio::null())
                .stdout(Stdio::piped())
                .stderr(Stdio::null())
                .output()
                .ok()?;
            if !out.status.success() {
                return None;
            }
            let text = String::from_utf8_lossy(&out.stdout).to_ascii_lowercase();
            if text.contains("prefer-dark") {
                Some(true)
            } else if text.contains("prefer-light") || text.contains("default") {
                Some(false)
            } else {
                None
            }
        })
    }

    pub fn query_system_theme_state() -> SystemThemeState {
        #[cfg(target_os = "macos")]
        {
            return mac::query_macos_theme_state();
        }
        #[cfg(not(target_os = "macos"))]
        {
            let (kde_dark, kde_accent) = read_kde_theme_hints();
            let winit_dark = match WINIT_THEME_CACHE.load(Ordering::Relaxed) {
                1 => Some(false),
                2 => Some(true),
                _ => None,
            };
            let dark = winit_dark
                .or(kde_dark)
                .or_else(read_gtk_dark_hint)
                .or_else(probe_gsettings_dark_once)
                .unwrap_or(false);
            SystemThemeState {
                dark,
                has_accent: kde_accent != 0,
                accent_argb: kde_accent,
            }
        }
    }

    pub fn apply_window_chrome(window: &slint::Window, dark: bool, _border_argb: u32) -> bool {
        let _ = window.with_winit_window(|winit_win| {
            if cfg!(target_os = "macos") {
                winit_win.set_theme(Some(if dark {
                    WinitTheme::Dark
                } else {
                    WinitTheme::Light
                }));
            }
            if let Some(theme) = winit_win.theme() {
                WINIT_THEME_CACHE.store(
                    match theme {
                        WinitTheme::Dark => 2,
                        WinitTheme::Light => 1,
                    },
                    Ordering::Relaxed,
                );
            }
        });
        cfg!(target_os = "macos")
    }

    fn reset_slint_pointer_grabber(window: &slint::Window) {
        let offscreen = LogicalPosition::new(-1000.0, -1000.0);
        window.dispatch_event(WindowEvent::PointerReleased {
            position: offscreen,
            button: PointerEventButton::Left,
        });
        window.dispatch_event(WindowEvent::PointerExited);
    }

    pub fn begin_window_drag(window: &slint::Window) {
        reset_slint_pointer_grabber(window);
        let _ = window.with_winit_window(|winit_win| {
            let _ = winit_win.drag_window();
        });
        reset_slint_pointer_grabber(window);
    }

    pub fn begin_window_resize(window: &slint::Window, edge: i32) {
        let dir = match edge {
            1 => ResizeDirection::West,
            2 => ResizeDirection::East,
            3 => ResizeDirection::North,
            4 => ResizeDirection::South,
            5 => ResizeDirection::NorthWest,
            6 => ResizeDirection::NorthEast,
            7 => ResizeDirection::SouthWest,
            8 => ResizeDirection::SouthEast,
            _ => return,
        };
        reset_slint_pointer_grabber(window);
        let _ = window.with_winit_window(|winit_win| {
            let _ = winit_win.drag_resize_window(dir);
        });
        reset_slint_pointer_grabber(window);
    }

    pub fn is_window_maximized(window: &slint::Window) -> bool {
        window.is_maximized()
    }

    pub fn flush_win10_maximize_frame(_window: &slint::Window) {}

    pub fn minimize_window(window: &slint::Window) {
        window.set_minimized(true);
    }

    pub fn toggle_window_maximize(window: &slint::Window) {
        window.set_maximized(!window.is_maximized());
    }

    pub fn focus_window(window: &slint::Window) {
        window.set_minimized(false);
        let _ = window.show();
        let _ = window.with_winit_window(|winit_win| {
            winit_win.focus_window();
        });
    }

    pub fn install_pre_show_frameless_hook() {}

    pub fn prepare_window_close(_window: &slint::Window) {}

    pub fn cleanup_window_on_exit() {}

    pub fn is_server_process_running() -> bool {
        #[cfg(target_os = "macos")]
        {
            return is_macos_imk_running();
        }
        #[cfg(not(target_os = "macos"))]
        {
            // Windows-only ZheGuangServer.exe concept; keep false on Linux so fuzzy patch/deploy runs via zheguang-cli.
            false
        }
    }

    pub fn is_tsf_tip_registered() -> bool {
        false
    }

    pub fn is_hklm_autostart_registered() -> bool {
        false
    }

    pub fn is_effective_autostart_enabled() -> bool {
        false
    }

    pub fn set_user_autostart_enabled(_enabled: bool) -> bool {
        false
    }

    pub fn signal_running_server_close() {}

    pub fn signal_running_server_deploy() -> bool {
        #[cfg(target_os = "macos")]
        {
            if is_macos_imk_running() {
                mac::post_distributed_notification("dev.yunluo.zheguang.deploy");
                return true;
            }
        }
        false
    }

    pub fn open_windows_language_settings() {}

    pub fn open_windows_mic_privacy_settings() {}

    pub fn launch_installer(
        installer_path: &Path,
        _install_dir: Option<&Path>,
    ) -> Result<(), String> {
        #[cfg(target_os = "macos")]
        {
            return match Command::new("open").arg(installer_path).spawn() {
                Ok(_) => Ok(()),
                Err(e) => Err(format!("无法打开安装包：{e}")),
            };
        }
        #[cfg(not(target_os = "macos"))]
        {
            let file_name = installer_path
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or("")
                .to_ascii_lowercase();
            let has_pkexec = resolve_sibling_executable("pkexec").is_some();
            let has_pacman = resolve_sibling_executable("pacman").is_some();
            if file_name.ends_with(".pkg.tar.zst") && has_pkexec && has_pacman {
                let script = concat!(
                    r#"pkexec pacman -U --noconfirm "$1" && "#,
                    r#"(if command -v fcitx5-remote >/dev/null 2>&1 && fcitx5-remote --check >/dev/null 2>&1; then fcitx5 -r -d >/dev/null 2>&1 || true; fi; "#,
                    r#"if command -v notify-send >/dev/null 2>&1; then notify-send "晢珖输入法" "更新安装完成，fcitx5 已重新加载" >/dev/null 2>&1 || true; fi)"#,
                );
                let ok = Command::new("sh")
                    .arg("-c")
                    .arg(script)
                    .arg("_")
                    .arg(installer_path)
                    .stdin(Stdio::null())
                    .stdout(Stdio::null())
                    .stderr(Stdio::null())
                    .spawn()
                    .is_ok();
                if ok {
                    return Ok(());
                }
                return Err("无法启动 pkexec pacman 安装更新包".to_string());
            }
            if let Some(parent) = installer_path.parent() {
                if resolve_sibling_executable("xdg-open").is_some() {
                    let _ = Command::new("xdg-open")
                        .arg(parent)
                        .stdin(Stdio::null())
                        .stdout(Stdio::null())
                        .stderr(Stdio::null())
                        .spawn();
                    return Ok(());
                }
            }
            Err("已下载更新包，请使用 pacman -U 手动安装".to_string())
        }
    }

    #[cfg(target_os = "macos")]
    mod mac {
        use super::*;
        use std::ffi::{c_char, c_void, CString};

        type CFNotificationCenterRef = *const c_void;
        type CFStringRef = *const c_void;
        type CFDictionaryRef = *const c_void;
        const K_CF_STRING_ENCODING_UTF8: u32 = 0x0800_0100;

        #[link(name = "CoreFoundation", kind = "framework")]
        unsafe extern "C" {
            fn CFNotificationCenterGetDistributedCenter() -> CFNotificationCenterRef;
            fn CFStringCreateWithCString(
                alloc: *const c_void,
                c_str: *const c_char,
                encoding: u32,
            ) -> CFStringRef;
            fn CFNotificationCenterPostNotification(
                center: CFNotificationCenterRef,
                name: CFStringRef,
                object: *const c_void,
                user_info: CFDictionaryRef,
                deliver_immediately: u8,
            );
            fn CFRelease(cf: *const c_void);
        }

        pub fn post_distributed_notification(name: &str) {
            let Ok(c_name) = CString::new(name) else {
                return;
            };
            unsafe {
                let center = CFNotificationCenterGetDistributedCenter();
                if center.is_null() {
                    return;
                }
                let cf_name = CFStringCreateWithCString(
                    std::ptr::null(),
                    c_name.as_ptr(),
                    K_CF_STRING_ENCODING_UTF8,
                );
                if !cf_name.is_null() {
                    CFNotificationCenterPostNotification(
                        center,
                        cf_name,
                        std::ptr::null(),
                        std::ptr::null(),
                        1,
                    );
                    CFRelease(cf_name);
                }
            }
        }

        pub fn query_macos_theme_state() -> SystemThemeState {
            let winit_dark = match WINIT_THEME_CACHE.load(Ordering::Relaxed) {
                1 => Some(false),
                2 => Some(true),
                _ => None,
            };
            let dark = winit_dark.unwrap_or_else(|| {
                Command::new("defaults")
                    .args(["read", "-g", "AppleInterfaceStyle"])
                    .stdin(Stdio::null())
                    .stdout(Stdio::piped())
                    .stderr(Stdio::null())
                    .output()
                    .ok()
                    .filter(|o| o.status.success())
                    .map(|o| {
                        String::from_utf8_lossy(&o.stdout)
                            .trim()
                            .eq_ignore_ascii_case("Dark")
                    })
                    .unwrap_or(false)
            });
            let accent_argb = Command::new("defaults")
                .args(["read", "-g", "AppleAccentColor"])
                .stdin(Stdio::null())
                .stdout(Stdio::piped())
                .stderr(Stdio::null())
                .output()
                .ok()
                .filter(|o| o.status.success())
                .and_then(|o| String::from_utf8_lossy(&o.stdout).trim().parse::<i32>().ok())
                .map(|code| match code {
                    -1 => 0xFF8E_8E93, // Graphite
                    0 => 0xFFFF_3B30,  // Red
                    1 => 0xFFFF_9500,  // Orange
                    2 => 0xFFFF_CC00,  // Yellow
                    3 => 0xFF28_CD41,  // Green
                    4 => 0xFF00_7AFF,  // Blue
                    5 => 0xFFAF_52DE,  // Purple
                    6 => 0xFFFF_2D55,  // Pink
                    _ => 0,
                })
                .unwrap_or(0);
            SystemThemeState {
                dark,
                has_accent: accent_argb != 0,
                accent_argb,
            }
        }
    }

    pub fn notify_macos_config_changed() {
        #[cfg(target_os = "macos")]
        mac::post_distributed_notification("dev.yunluo.zheguang.reloadConfig");
    }

    pub fn notify_macos_skin_changed() {
        #[cfg(target_os = "macos")]
        mac::post_distributed_notification("dev.yunluo.zheguang.reloadSkin");
    }

    pub fn is_macos_imk_installed() -> bool {
        #[cfg(target_os = "macos")]
        {
            if let Some(home) = std::env::var_os("HOME").filter(|v| !v.is_empty()) {
                if PathBuf::from(home)
                    .join("Library/Input Methods/ZheGuang.app")
                    .is_dir()
                {
                    return true;
                }
            }
            return Path::new("/Library/Input Methods/ZheGuang.app").is_dir();
        }
        #[cfg(not(target_os = "macos"))]
        false
    }

    pub fn is_macos_imk_running() -> bool {
        #[cfg(target_os = "macos")]
        {
            return Command::new("pgrep")
                .args(["-x", "ZheGuang"])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status()
                .map(|s| s.success())
                .unwrap_or(false);
        }
        #[cfg(not(target_os = "macos"))]
        false
    }

    pub fn restart_macos_imk() -> Result<(), &'static str> {
        #[cfg(target_os = "macos")]
        {
            let _ = Command::new("killall")
                .arg("ZheGuang")
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status();
            std::thread::sleep(Duration::from_millis(200));
            return Ok(());
        }
        #[cfg(not(target_os = "macos"))]
        Err("仅 macOS 端支持重启输入法进程")
    }

    pub fn open_macos_keyboard_settings() {
        #[cfg(target_os = "macos")]
        {
            let _ = Command::new("open")
                .arg("x-apple.systempreferences:com.apple.Keyboard-Settings.extension")
                .spawn();
        }
    }

    #[cfg(target_os = "macos")]
    pub fn is_fcitx5_running() -> bool {
        false
    }

    #[cfg(target_os = "macos")]
    pub fn is_zheguang_addon_installed() -> bool {
        false
    }

    #[cfg(target_os = "macos")]
    pub fn restart_fcitx5() -> Result<(), &'static str> {
        Err("仅 Linux 端支持重启 fcitx5")
    }

    #[cfg(target_os = "macos")]
    pub fn open_fcitx5_configtool() -> Result<(), &'static str> {
        Err("仅 Linux 端支持打开 fcitx5 配置")
    }

    #[cfg(all(unix, not(target_os = "macos")))]
    pub fn is_fcitx5_running() -> bool {
        let Ok(entries) = std::fs::read_dir("/proc") else {
            return false;
        };
        for entry in entries.flatten() {
            let name = entry.file_name();
            let s = name.to_string_lossy();
            if !s.bytes().all(|b| b.is_ascii_digit()) {
                continue;
            }
            if let Ok(comm) = std::fs::read_to_string(entry.path().join("comm")) {
                if comm.trim() == "fcitx5" {
                    return true;
                }
            }
        }
        false
    }

    #[cfg(all(unix, not(target_os = "macos")))]
    pub fn is_zheguang_addon_installed() -> bool {
        let mut dirs: Vec<PathBuf> = vec![
            PathBuf::from("/usr/lib/fcitx5"),
            PathBuf::from("/usr/lib64/fcitx5"),
            PathBuf::from("/usr/local/lib/fcitx5"),
            PathBuf::from("/usr/lib/x86_64-linux-gnu/fcitx5"),
            PathBuf::from("/usr/lib/aarch64-linux-gnu/fcitx5"),
        ];
        if let Some(home) = std::env::var_os("HOME").filter(|v| !v.is_empty()) {
            dirs.push(PathBuf::from(home).join(".local/lib/fcitx5"));
        }
        if let Some(extra) = std::env::var_os("FCITX_ADDON_DIRS") {
            dirs.extend(std::env::split_paths(&extra));
        }
        dirs.into_iter().any(|d| d.join("libzheguang.so").is_file())
    }

    #[cfg(all(unix, not(target_os = "macos")))]
    pub fn restart_fcitx5() -> Result<(), &'static str> {
        let Some(fcitx5) = resolve_sibling_executable("fcitx5") else {
            return Err("找不到 fcitx5 可执行文件");
        };
        if launch_detached_process(&fcitx5, &["-r".into(), "-d".into()]) {
            std::thread::sleep(Duration::from_millis(250));
            Ok(())
        } else {
            Err("重启 fcitx5 失败")
        }
    }

    #[cfg(all(unix, not(target_os = "macos")))]
    pub fn open_fcitx5_configtool() -> Result<(), &'static str> {
        if let Some(exe) = resolve_sibling_executable("fcitx5-configtool") {
            if launch_detached_process(&exe, &[]) {
                return Ok(());
            }
        }
        for kcm in ["kcmshell6", "kcmshell5"] {
            if let Some(exe) = resolve_sibling_executable(kcm) {
                if launch_detached_process(&exe, &["kcm_fcitx5".into()]) {
                    return Ok(());
                }
            }
        }
        Err("找不到 fcitx5-configtool（或 KDE kcm_fcitx5）")
    }
}

pub use imp::*;

pub fn restart_server_process() -> Result<(), &'static str> {
    let Some(exe) = resolve_sibling_executable("ZheGuangServer.exe") else {
        return Err("找不到 ZheGuangServer.exe");
    };
    signal_running_server_close();
    let mut args = Vec::new();
    if crate::paths::has_explicit_home() {
        args.push("--home".to_string());
        args.push(home_dir().to_string_lossy().into_owned());
    }
    if launch_detached_process(&exe, &args) {
        std::thread::sleep(Duration::from_millis(200));
        Ok(())
    } else {
        Err("启动后台服务失败")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolve_dev_tree_finds_windows_or_unix_cli_from_target_dir() {
        let root = std::env::temp_dir().join(format!("zg_dev_tree_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let start_dir = root.join("desktop-settings-rs").join("target").join("release");
        std::fs::create_dir_all(&start_dir).unwrap();

        #[cfg(windows)]
        let cli_path = root
            .join("windows")
            .join("build-x64")
            .join("Release")
            .join(CLI_EXE_NAME);
        #[cfg(not(windows))]
        let cli_path = root.join("linux").join("build").join(CLI_EXE_NAME);

        std::fs::create_dir_all(cli_path.parent().unwrap()).unwrap();
        std::fs::write(&cli_path, b"stub").unwrap();

        let found = resolve_dev_tree_executable(&start_dir, CLI_EXE_NAME);
        assert_eq!(found, Some(cli_path));
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn capture_separates_stdout_and_stderr_and_returns_promptly_on_timeout() {
        #[cfg(windows)]
        {
            assert_eq!(
                std::mem::size_of::<win_job::JobObjectExtendedLimitInformation>(),
                if std::mem::size_of::<usize>() == 8 { 144 } else { 112 }
            );
            let res = run_hidden_process_capture(
                Path::new("cmd.exe"),
                &[
                    "/C".to_string(),
                    "echo stdout_payload_ok& echo warn {f01a9d53-3ff6-48d2-9f97-c8a7004be10c} 1>&2"
                        .to_string(),
                ],
                5_000,
                &[],
            );
            assert_eq!(res.exit_code, 0);
            assert!(res.stdout_utf8.contains("stdout_payload_ok"));
            assert!(!res.stdout_utf8.contains("f01a9d53"));
            assert!(res.stderr_utf8.contains("f01a9d53"));
            assert!(res.output_utf8.contains("stdout_payload_ok"));
            assert!(res.output_utf8.contains("f01a9d53"));

            let t0 = Instant::now();
            let timeout_res = run_hidden_process_capture(
                Path::new("cmd.exe"),
                &[
                    "/C".to_string(),
                    "ping -n 10 127.0.0.1 >nul".to_string(),
                ],
                250,
                &[],
            );
            assert_eq!(timeout_res.exit_code, 124);
            assert!(
                t0.elapsed() < Duration::from_secs(3),
                "timeout should return promptly even with child processes"
            );
        }
        #[cfg(not(windows))]
        {
            let res = run_hidden_process_capture(
                Path::new("/bin/sh"),
                &[
                    "-c".to_string(),
                    "printf '{\"ok\":true}\\n'; printf 'warn {guid}\\n' >&2".to_string(),
                ],
                5_000,
                &[],
            );
            assert_eq!(res.exit_code, 0);
            assert!(res.stdout_utf8.contains("{\"ok\":true}"));
            assert!(!res.stdout_utf8.contains("{guid}"));
            assert!(res.stderr_utf8.contains("{guid}"));

            let t0 = Instant::now();
            let timeout_res = run_hidden_process_capture(
                Path::new("/bin/sh"),
                &["-c".to_string(), "(sleep 10) & sleep 10".to_string()],
                250,
                &[],
            );
            assert_eq!(timeout_res.exit_code, 124);
            assert!(t0.elapsed() < Duration::from_secs(3));
        }
    }

    #[test]
    fn cleanup_window_on_exit_destroys_tracked_hwnd_and_is_idempotent() {
        // Safe when no window is tracked.
        cleanup_window_on_exit();

        #[cfg(windows)]
        {
            use windows_sys::Win32::UI::WindowsAndMessaging::{
                CreateWindowExW, IsWindow, WS_EX_TOOLWINDOW, WS_POPUP,
            };
            let cls: Vec<u16> = "STATIC\0".encode_utf16().collect();
            let title: Vec<u16> = "\0".encode_utf16().collect();
            let hwnd = unsafe {
                CreateWindowExW(
                    WS_EX_TOOLWINDOW,
                    cls.as_ptr(),
                    title.as_ptr(),
                    WS_POPUP,
                    0,
                    0,
                    0,
                    0,
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                    std::ptr::null(),
                )
            };
            assert!(!hwnd.is_null());
            assert_ne!(unsafe { IsWindow(hwnd) }, 0);

            imp::track_main_hwnd_for_test(hwnd);
            cleanup_window_on_exit();
            assert_eq!(unsafe { IsWindow(hwnd) }, 0);

            // Second call after destruction must be a safe no-op.
            cleanup_window_on_exit();
        }
    }
}
