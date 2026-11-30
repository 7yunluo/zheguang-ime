// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::fmt;
use std::io;

#[derive(Debug)]
pub enum SyncError {
    Io(io::Error),
    CloudHttp { code: u16, message: String },
    Bundle(String),
    Message(String),
    Cancelled,
}

impl SyncError {
    pub fn msg(s: impl Into<String>) -> Self {
        SyncError::Message(s.into())
    }

    pub fn bundle(s: impl Into<String>) -> Self {
        SyncError::Bundle(s.into())
    }

    pub fn cloud_http(code: u16, message: impl Into<String>) -> Self {
        SyncError::CloudHttp {
            code,
            message: message.into(),
        }
    }

    pub fn http_code(&self) -> Option<u16> {
        match self {
            SyncError::CloudHttp { code, .. } => Some(*code),
            _ => None,
        }
    }
}

impl fmt::Display for SyncError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            SyncError::Io(e) => write!(f, "{}", e),
            SyncError::CloudHttp { message, .. } => write!(f, "{}", message),
            SyncError::Bundle(m) => write!(f, "{}", m),
            SyncError::Message(m) => write!(f, "{}", m),
            SyncError::Cancelled => write!(f, "剪贴板长轮询已取消"),
        }
    }
}

impl std::error::Error for SyncError {}

impl From<io::Error> for SyncError {
    fn from(e: io::Error) -> Self {
        SyncError::Io(e)
    }
}

pub type Result<T> = std::result::Result<T, SyncError>;
