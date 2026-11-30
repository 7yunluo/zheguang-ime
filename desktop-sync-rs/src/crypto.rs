// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use base64::engine::general_purpose::STANDARD_NO_PAD;
use base64::Engine;
use hmac::{Hmac, Mac};
use pbkdf2::pbkdf2_hmac;
use sha2::{Digest, Sha256};

use crate::error::{Result, SyncError};

type HmacSha256 = Hmac<Sha256>;

pub const MAGIC: &[u8; 4] = b"ZGE1";
pub const SALT_BYTES: usize = 16;
pub const IV_BYTES: usize = 12;
pub const KEY_BYTES: usize = 32;
pub const TAG_BYTES: usize = 16;
pub const PBKDF2_ITERATIONS: u32 = 310_000;

const AUTH_INFO: &[u8] = b"zheguang-sync-auth-v1";
const ENC_INFO: &[u8] = b"zheguang-sync-enc-v1";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncKeys {
    pub auth_key: [u8; KEY_BYTES],
    pub encryption_key: [u8; KEY_BYTES],
}

pub fn new_salt() -> [u8; SALT_BYTES] {
    let mut salt = [0u8; SALT_BYTES];
    getrandom::getrandom(&mut salt).expect("OS CSPRNG unavailable");
    salt
}

pub fn random_uuid_prefix8() -> String {
    let mut bytes = [0u8; 4];
    getrandom::getrandom(&mut bytes).expect("OS CSPRNG unavailable");
    hex_lower(&bytes)
}

pub fn derive_keys(password: &str, salt: &[u8]) -> Result<SyncKeys> {
    if password.is_empty() {
        return Err(SyncError::msg("同步密码不能为空"));
    }
    if salt.len() < 8 {
        return Err(SyncError::msg("派生盐长度不对"));
    }
    let mut master = [0u8; KEY_BYTES];
    pbkdf2_hmac::<Sha256>(password.as_bytes(), salt, PBKDF2_ITERATIONS, &mut master);
    let auth_key = hkdf_expand_only(&master, AUTH_INFO);
    let encryption_key = hkdf_expand_only(&master, ENC_INFO);
    Ok(SyncKeys {
        auth_key,
        encryption_key,
    })
}

/// Exact match with Kotlin `SyncCrypto.hkdf`: HKDF-Expand using `ikm` directly as HMAC-SHA256 key
/// (no HKDF-Extract step).
fn hkdf_expand_only(ikm: &[u8; KEY_BYTES], info: &[u8]) -> [u8; KEY_BYTES] {
    let mut mac = <HmacSha256 as Mac>::new_from_slice(ikm).expect("HMAC key length valid");
    mac.update(info);
    mac.update(&[1u8]);
    let block = mac.finalize().into_bytes();
    let mut out = [0u8; KEY_BYTES];
    out.copy_from_slice(&block[..KEY_BYTES]);
    out
}

pub fn encrypt_data(key: &[u8; KEY_BYTES], plain: &[u8], aad: &[u8]) -> Result<Vec<u8>> {
    let mut iv = [0u8; IV_BYTES];
    getrandom::getrandom(&mut iv).expect("OS CSPRNG unavailable");
    encrypt_data_with_iv(key, plain, aad, &iv)
}

pub fn encrypt_data_with_iv(
    key: &[u8; KEY_BYTES],
    plain: &[u8],
    aad: &[u8],
    iv: &[u8; IV_BYTES],
) -> Result<Vec<u8>> {
    let cipher = Aes256Gcm::new_from_slice(key)
        .map_err(|_| SyncError::msg("加密钥匙长度不对"))?;
    let nonce = Nonce::from_slice(iv);
    let ciphertext = cipher
        .encrypt(nonce, Payload { msg: plain, aad })
        .map_err(|_| SyncError::msg("加密失败"))?;
    let mut out = Vec::with_capacity(MAGIC.len() + IV_BYTES + ciphertext.len());
    out.extend_from_slice(MAGIC);
    out.extend_from_slice(iv);
    out.extend_from_slice(&ciphertext);
    Ok(out)
}

pub fn decrypt_data(key: &[u8; KEY_BYTES], payload: &[u8], aad: &[u8]) -> Result<Vec<u8>> {
    if payload.len() < MAGIC.len() + IV_BYTES + TAG_BYTES {
        return Err(SyncError::msg("密文损坏"));
    }
    if &payload[..4] != MAGIC {
        return Err(SyncError::msg("密文格式不对"));
    }
    let iv = &payload[4..4 + IV_BYTES];
    let body = &payload[4 + IV_BYTES..];
    let cipher = Aes256Gcm::new_from_slice(key)
        .map_err(|_| SyncError::msg("加密钥匙长度不对"))?;
    let nonce = Nonce::from_slice(iv);
    cipher
        .decrypt(nonce, Payload { msg: body, aad })
        .map_err(|_| SyncError::msg("密文损坏或密码不对"))
}

pub fn encrypt_text(key: &[u8; KEY_BYTES], text: &str) -> Result<String> {
    let bytes = encrypt_data(key, text.as_bytes(), &[])?;
    Ok(STANDARD_NO_PAD.encode(bytes))
}

#[allow(dead_code)]
pub fn decrypt_text(key: &[u8; KEY_BYTES], encoded: &str) -> Result<String> {
    let bytes = STANDARD_NO_PAD
        .decode(encoded.as_bytes())
        .or_else(|_| base64::engine::general_purpose::STANDARD.decode(encoded.as_bytes()))
        .map_err(|_| SyncError::msg("密文格式不对"))?;
    let plain = decrypt_data(key, &bytes, &[])?;
    String::from_utf8(plain).map_err(|_| SyncError::msg("密文内容不是 UTF-8"))
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    hex_lower(&digest)
}

pub fn hex_lower(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}
