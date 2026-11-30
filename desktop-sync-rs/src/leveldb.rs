// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

use std::collections::HashSet;

pub struct Item {
    pub key: Vec<u8>,
    pub value: Vec<u8>,
    pub deleted: bool,
}

const FOOTER_SIZE: usize = 48;
const TRAILER_SIZE: usize = 5;
const LOG_BLOCK_SIZE: usize = 32 * 1024;
const LOG_HEADER_SIZE: usize = 7;
const MAX_BLOCK_BYTES: usize = 16 * 1024 * 1024;
const MAX_BLOCK_RATIO: usize = 64;
const MAX_ITEMS: usize = 1 << 20;

pub fn table(bytes: &[u8]) -> Vec<Item> {
    if bytes.len() < FOOTER_SIZE {
        return Vec::new();
    }
    let mut footer = Cursor::new(bytes, bytes.len() - FOOTER_SIZE);
    let _ = footer.varint();
    let _ = footer.varint();
    let index_offset = footer.varint();
    let index_size = footer.varint();
    let Some(index) = block(bytes, index_offset, index_size) else {
        return Vec::new();
    };
    let mut result = Vec::new();
    let mut handles: HashSet<(u64, u64)> = HashSet::new();
    for handle in index {
        let mut cursor = Cursor::new(&handle.value, 0);
        let offset = cursor.varint();
        let size = cursor.varint();
        if !handles.insert((offset, size)) {
            continue;
        }
        if let Some(data) = block(bytes, offset, size) {
            result.extend(data);
            if result.len() > MAX_ITEMS {
                break;
            }
        }
    }
    result
}

pub fn log(bytes: &[u8]) -> Vec<Item> {
    let mut result = Vec::new();
    let mut joined: Option<Vec<u8>> = None;
    let mut position = 0usize;
    while position + LOG_HEADER_SIZE <= bytes.len() {
        let left = LOG_BLOCK_SIZE - (position % LOG_BLOCK_SIZE);
        if left < LOG_HEADER_SIZE {
            position += left;
            continue;
        }
        let length = (bytes[position + 4] as usize) | ((bytes[position + 5] as usize) << 8);
        let rtype = bytes[position + 6];
        if rtype == 0 {
            position += left;
            continue;
        }
        let start = position + LOG_HEADER_SIZE;
        let end = start + length;
        if end > bytes.len() {
            break;
        }
        let payload = &bytes[start..end];
        match rtype {
            1 => batch(payload, &mut result),
            2 => {
                joined = if payload.len() > MAX_BLOCK_BYTES {
                    None
                } else {
                    Some(payload.to_vec())
                };
            }
            3 => {
                joined = append_fragment(joined, payload);
            }
            4 => {
                let chain = append_fragment(joined, payload);
                joined = None;
                if let Some(full) = chain {
                    batch(&full, &mut result);
                }
            }
            _ => {}
        }
        position = end;
    }
    result
}

fn append_fragment(joined: Option<Vec<u8>>, payload: &[u8]) -> Option<Vec<u8>> {
    let mut buf = joined?;
    if buf.len() + payload.len() > MAX_BLOCK_BYTES {
        return None;
    }
    buf.extend_from_slice(payload);
    Some(buf)
}

fn block(bytes: &[u8], offset: u64, size: u64) -> Option<Vec<Item>> {
    if size == 0 || size as usize > MAX_BLOCK_BYTES {
        return None;
    }
    let end = offset.checked_add(size)?.checked_add(TRAILER_SIZE as u64)?;
    if end as usize > bytes.len() {
        return None;
    }
    let start = offset as usize;
    let len = size as usize;
    let raw = &bytes[start..start + len];
    match bytes[start + len] {
        0 => Some(entries(raw)),
        1 => snappy(raw).map(|plain| entries(&plain)),
        _ => None,
    }
}

fn entries(block: &[u8]) -> Vec<Item> {
    if block.len() < 4 {
        return Vec::new();
    }
    let restarts = u32::from_le_bytes(block[block.len() - 4..].try_into().unwrap()) as usize;
    if restarts.saturating_mul(4) > block.len() - 4 {
        return Vec::new();
    }
    let end = block.len() - 4 - restarts * 4;
    let mut result = Vec::new();
    let mut cursor = Cursor::new(block, 0);
    let mut key: Vec<u8> = Vec::new();
    let mut key_bytes = 0usize;

    while cursor.pos < end {
        if result.len() > block.len() / 3 || key_bytes > block.len() * 8 {
            break;
        }
        let from = cursor.pos;
        let shared = cursor.varint() as usize;
        let unshared = cursor.varint() as usize;
        let value_len = cursor.varint() as usize;
        if shared > key.len() || cursor.pos.saturating_add(unshared).saturating_add(value_len) > block.len() {
            break;
        }
        let mut merged = Vec::with_capacity(shared + unshared);
        merged.extend_from_slice(&key[..shared]);
        merged.extend_from_slice(&block[cursor.pos..cursor.pos + unshared]);
        cursor.pos += unshared;
        key_bytes += merged.len();
        key = merged;
        let value = block[cursor.pos..cursor.pos + value_len].to_vec();
        cursor.pos += value_len;
        result.push(Item {
            key: key.clone(),
            value,
            deleted: false,
        });
        if cursor.pos <= from {
            break;
        }
    }
    result
}

fn batch(bytes: &[u8], out: &mut Vec<Item>) {
    if bytes.len() < 12 {
        return;
    }
    let mut cursor = Cursor::new(bytes, 12);
    while cursor.pos < bytes.len() {
        let tag = bytes[cursor.pos];
        cursor.pos += 1;
        let key_len = cursor.varint() as usize;
        if cursor.pos.saturating_add(key_len) > bytes.len() {
            return;
        }
        let key = bytes[cursor.pos..cursor.pos + key_len].to_vec();
        cursor.pos += key_len;
        if tag != 1 {
            out.push(Item {
                key,
                value: Vec::new(),
                deleted: true,
            });
            continue;
        }
        if cursor.pos >= bytes.len() {
            return;
        }
        let value_len = cursor.varint() as usize;
        if cursor.pos.saturating_add(value_len) > bytes.len() {
            return;
        }
        let value = bytes[cursor.pos..cursor.pos + value_len].to_vec();
        cursor.pos += value_len;
        out.push(Item {
            key,
            value,
            deleted: false,
        });
    }
}

pub fn snappy(source: &[u8]) -> Option<Vec<u8>> {
    let mut header = Cursor::new(source, 0);
    let length = header.varint() as usize;
    if length > MAX_BLOCK_BYTES {
        return None;
    }
    if length > source.len().saturating_mul(MAX_BLOCK_RATIO).saturating_add(1024) {
        return None;
    }
    let mut out = vec![0u8; length];
    let mut written = 0usize;
    let mut pos = header.pos;

    while pos < source.len() && written < out.len() {
        let tag = source[pos] as usize;
        pos += 1;
        match tag & 3 {
            0 => {
                let mut run = tag >> 2;
                if run >= 60 {
                    let extra = run - 59;
                    let mut val = 0usize;
                    for i in 0..extra {
                        if pos >= source.len() {
                            return None;
                        }
                        val |= (source[pos] as usize) << (8 * i);
                        pos += 1;
                    }
                    run = val;
                }
                run += 1;
                if pos + run > source.len() || written + run > out.len() {
                    return None;
                }
                out[written..written + run].copy_from_slice(&source[pos..pos + run]);
                pos += run;
                written += run;
            }
            kind => {
                let (copied, offset) = match kind {
                    1 => {
                        if pos >= source.len() {
                            return None;
                        }
                        let run = ((tag >> 2) & 0x7) + 4;
                        let dist = ((tag >> 5) << 8) | (source[pos] as usize);
                        pos += 1;
                        (run, dist)
                    }
                    2 => {
                        if pos + 2 > source.len() {
                            return None;
                        }
                        let run = (tag >> 2) + 1;
                        let dist = (source[pos] as usize) | ((source[pos + 1] as usize) << 8);
                        pos += 2;
                        (run, dist)
                    }
                    _ => {
                        if pos + 4 > source.len() {
                            return None;
                        }
                        let run = (tag >> 2) + 1;
                        let dist = (source[pos] as usize)
                            | ((source[pos + 1] as usize) << 8)
                            | ((source[pos + 2] as usize) << 16)
                            | ((source[pos + 3] as usize) << 24);
                        pos += 4;
                        (run, dist)
                    }
                };
                if offset == 0 || offset > written || written + copied > out.len() {
                    return None;
                }
                for i in 0..copied {
                    out[written + i] = out[written - offset + i];
                }
                written += copied;
            }
        }
    }
    if written == out.len() {
        Some(out)
    } else {
        None
    }
}

struct Cursor<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> Cursor<'a> {
    fn new(data: &'a [u8], pos: usize) -> Self {
        Self { data, pos }
    }

    fn varint(&mut self) -> u64 {
        let mut result = 0u64;
        let mut shift = 0u32;
        while self.pos < self.data.len() && shift < 64 {
            let b = self.data[self.pos];
            self.pos += 1;
            result |= ((b & 0x7f) as u64) << shift;
            if b < 0x80 {
                return result;
            }
            shift += 7;
        }
        result
    }
}
