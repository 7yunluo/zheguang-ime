// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::fs::{File, OpenOptions};
use std::thread;
use std::time::{Duration, Instant};

use crate::paths;

pub struct SyncLock {
    _file: File,
}

impl SyncLock {
    pub fn acquire(lock_name: &str) -> Option<Self> {
        let dir = paths::sync_dir();
        paths::ensure_dir(&dir).ok()?;
        let path = dir.join(lock_name);
        let file = OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .open(path)
            .ok()?;
        match file.try_lock() {
            Ok(()) => Some(SyncLock { _file: file }),
            Err(_) => None,
        }
    }

    pub fn acquire_blocking(lock_name: &str, timeout_ms: u64) -> Option<Self> {
        let deadline = Instant::now() + Duration::from_millis(timeout_ms);
        loop {
            if let Some(lock) = Self::acquire(lock_name) {
                return Some(lock);
            }
            if Instant::now() >= deadline {
                return None;
            }
            thread::sleep(Duration::from_millis(30));
        }
    }
}
