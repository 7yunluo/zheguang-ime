// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later
//
// 1:1 Rust port of linux/src/core/shortcut.cpp.

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct KeyShortcut {
    pub ctrl: bool,
    pub alt: bool,
    pub shift: bool,
    pub super_key: bool,
    pub key: String,
}

fn normalize_key_token(raw_token: &str) -> Option<String> {
    let token = raw_token.trim();
    if token.is_empty() {
        return None;
    }
    let lower = token.to_ascii_lowercase();
    if lower.len() == 1 {
        let c = lower.as_bytes()[0] as char;
        if c.is_ascii_lowercase() {
            return Some(c.to_ascii_uppercase().to_string());
        }
        if c.is_ascii_digit() {
            return Some(c.to_string());
        }
        return match c {
            '-' => Some("Minus".into()),
            '=' => Some("Equal".into()),
            '[' => Some("BracketLeft".into()),
            ']' => Some("BracketRight".into()),
            ';' => Some("Semicolon".into()),
            '\'' => Some("Apostrophe".into()),
            ',' => Some("Comma".into()),
            '.' => Some("Period".into()),
            '/' => Some("Slash".into()),
            '\\' => Some("Backslash".into()),
            '`' => Some("Grave".into()),
            _ => None,
        };
    }

    if let Some(num_str) = lower.strip_prefix('f') {
        if (1..=2).contains(&num_str.len()) && num_str.bytes().all(|b| b.is_ascii_digit()) {
            if let Ok(num) = num_str.parse::<u8>() {
                if (1..=12).contains(&num) {
                    return Some(format!("F{num}"));
                }
            }
        }
    }

    match lower.as_str() {
        "space" => Some("Space".into()),
        "tab" => Some("Tab".into()),
        "backspace" | "back" => Some("Backspace".into()),
        "delete" | "del" => Some("Delete".into()),
        "pageup" | "page_up" | "pgup" => Some("PageUp".into()),
        "pagedown" | "page_down" | "pgdn" => Some("PageDown".into()),
        "up" | "arrowup" => Some("Up".into()),
        "down" | "arrowdown" => Some("Down".into()),
        "left" | "arrowleft" => Some("Left".into()),
        "right" | "arrowright" => Some("Right".into()),
        "minus" => Some("Minus".into()),
        "equal" | "plus" => Some("Equal".into()),
        "bracketleft" => Some("BracketLeft".into()),
        "bracketright" => Some("BracketRight".into()),
        "semicolon" => Some("Semicolon".into()),
        "apostrophe" | "quote" => Some("Apostrophe".into()),
        "comma" => Some("Comma".into()),
        "period" => Some("Period".into()),
        "slash" => Some("Slash".into()),
        "backslash" => Some("Backslash".into()),
        "grave" => Some("Grave".into()),
        _ => None,
    }
}

fn is_navigation_or_tab_key(key_name: &str) -> bool {
    matches!(
        key_name,
        "Tab" | "PageUp" | "PageDown" | "Up" | "Down" | "Left" | "Right"
    )
}

fn is_allowed_paging_shortcut(sc: &KeyShortcut) -> bool {
    if sc.key.is_empty() {
        return false;
    }
    if sc.ctrl || sc.alt || sc.super_key {
        return true;
    }
    if sc.shift {
        return is_navigation_or_tab_key(&sc.key);
    }
    if sc.key.len() == 1 {
        let b = sc.key.as_bytes()[0];
        if b.is_ascii_uppercase() || b.is_ascii_digit() {
            return false;
        }
    }
    sc.key != "Space" && sc.key != "Backspace" && sc.key != "Delete"
}

fn parse_shortcut_tokens(raw: &str) -> Option<KeyShortcut> {
    let text = raw.trim();
    if text.is_empty() {
        return None;
    }
    let lower_all = text.to_ascii_lowercase();
    if matches!(lower_all.as_str(), "none" | "off" | "disabled") {
        return None;
    }

    let mut out = KeyShortcut::default();
    for part in text.split('+') {
        let token = part.trim();
        if token.is_empty() {
            return None;
        }
        match token.to_ascii_lowercase().as_str() {
            "ctrl" | "control" => out.ctrl = true,
            "alt" | "opt" | "option" => out.alt = true,
            "shift" => out.shift = true,
            "super" | "meta" | "win" | "cmd" | "command" => out.super_key = true,
            _ => {
                if !out.key.is_empty() {
                    return None;
                }
                out.key = normalize_key_token(token)?;
            }
        }
    }
    Some(out)
}

fn join_formatted_shortcut(shortcut: &KeyShortcut) -> String {
    let mut parts = Vec::new();
    if shortcut.ctrl {
        parts.push("Ctrl");
    }
    if shortcut.alt {
        parts.push("Alt");
    }
    if shortcut.shift {
        parts.push("Shift");
    }
    if shortcut.super_key {
        parts.push("Super");
    }
    parts.push(&shortcut.key);
    parts.join("+")
}

pub fn parse_shortcut(raw: &str) -> Option<KeyShortcut> {
    let out = parse_shortcut_tokens(raw)?;
    if out.key.is_empty()
        || (!out.ctrl && !out.alt && !out.super_key && !(out.shift && out.key == "Space"))
    {
        return None;
    }
    Some(out)
}

pub fn format_shortcut(shortcut: &KeyShortcut) -> String {
    if shortcut.key.is_empty()
        || (!shortcut.ctrl
            && !shortcut.alt
            && !shortcut.super_key
            && !(shortcut.shift && shortcut.key == "Space"))
    {
        return "none".to_string();
    }
    join_formatted_shortcut(shortcut)
}

pub fn parse_paging_shortcut(raw: &str) -> Option<KeyShortcut> {
    let out = parse_shortcut_tokens(raw)?;
    if !is_allowed_paging_shortcut(&out) {
        return None;
    }
    Some(out)
}

pub fn format_paging_shortcut(shortcut: &KeyShortcut) -> String {
    if !is_allowed_paging_shortcut(shortcut) {
        return "none".to_string();
    }
    join_formatted_shortcut(shortcut)
}

pub fn parse_paging_shortcut_list(raw: &str) -> Vec<String> {
    let text = raw.trim();
    if text.is_empty() {
        return Vec::new();
    }
    let lower_all = text.to_ascii_lowercase();
    if matches!(lower_all.as_str(), "none" | "off" | "disabled") {
        return Vec::new();
    }
    let mut out = Vec::new();
    for part in text.split(',') {
        let Some(parsed) = parse_paging_shortcut(part) else {
            continue;
        };
        let formatted = format_paging_shortcut(&parsed);
        if formatted != "none" && !out.iter().any(|existing| existing == &formatted) {
            out.push(formatted);
        }
    }
    out
}

pub fn normalize_paging_shortcut_list(raw: &str) -> String {
    let list = parse_paging_shortcut_list(raw);
    if list.is_empty() {
        "none".to_string()
    } else {
        list.join(",")
    }
}

pub fn normalize_shortcut(raw: &str) -> String {
    match parse_shortcut(raw) {
        Some(sc) => format_shortcut(&sc),
        None => "none".to_string(),
    }
}

pub fn normalize_delete_candidate_shortcut(raw: &str) -> String {
    let text = raw.trim();
    if text.is_empty() {
        return "none".to_string();
    }
    match text.to_ascii_lowercase().as_str() {
        "none" | "off" | "disabled" => "none".to_string(),
        "ctrl_delete" => "Ctrl+Delete".to_string(),
        "ctrl_digits" => "ctrl_digits".to_string(),
        "both" => "both".to_string(),
        _ => normalize_shortcut(text),
    }
}

pub fn solo_modifier_from_slint_text(text: &str) -> Option<&'static str> {
    match text {
        "\u{0010}" => Some("Shift_L"),
        "\u{0015}" => Some("Shift_R"),
        "\u{0011}" => Some("Ctrl_L"),
        "\u{0016}" => Some("Ctrl_R"),
        _ => None,
    }
}

pub fn normalize_voice_hold_key(raw: &str) -> String {
    let text = raw.trim();
    if text.is_empty() {
        return "none".to_string();
    }
    let lower = text.to_ascii_lowercase();
    match lower.as_str() {
        "none" | "off" | "disabled" => return "none".to_string(),
        "alt_r" | "ralt" | "right_alt" | "rmenu" | "alt" | "altgr" => return "Alt_R".to_string(),
        "alt_l" | "lalt" | "left_alt" | "lmenu" => return "Alt_L".to_string(),
        "ctrl_r" | "rctrl" | "control_r" | "right_ctrl" | "ctrl" | "control" => {
            return "Ctrl_R".to_string()
        }
        "ctrl_l" | "lctrl" | "control_l" | "left_ctrl" => return "Ctrl_L".to_string(),
        "shift_r" | "rshift" | "right_shift" | "shift" => return "Shift_R".to_string(),
        "shift_l" | "lshift" | "left_shift" => return "Shift_L".to_string(),
        "capslock" | "caps_lock" | "caps" => return "CapsLock".to_string(),
        "insert" | "ins" => return "Insert".to_string(),
        "pause" | "break" => return "Pause".to_string(),
        _ => {}
    }
    let Some(norm) = normalize_key_token(text) else {
        return "none".to_string();
    };
    if norm.len() == 1 || norm == "Backspace" || norm == "Delete" {
        return "none".to_string();
    }
    norm
}

pub fn format_voice_hold_key_display(raw: &str) -> String {
    let norm = normalize_voice_hold_key(raw);
    match norm.as_str() {
        "none" => "未启用".to_string(),
        "Alt_R" => "右 Alt".to_string(),
        "Alt_L" => "左 Alt".to_string(),
        "Ctrl_R" => "右 Ctrl".to_string(),
        "Ctrl_L" => "左 Ctrl".to_string(),
        "Shift_R" => "右 Shift".to_string(),
        "Shift_L" => "左 Shift".to_string(),
        "Space" => "空格".to_string(),
        "CapsLock" => "CapsLock".to_string(),
        "Insert" => "Insert".to_string(),
        "Pause" => "Pause".to_string(),
        other => display_key_token(other).to_string(),
    }
}

/// Maps a Slint `KeyEvent.text` to a normalized voice hold-to-talk key name.
/// Handles solo modifiers (`Alt_L`/`Alt_R`/`Ctrl_L`/`Ctrl_R`/`Shift_L`/`Shift_R`),
/// `CapsLock`, `Insert`, `Pause`, `F1`..`F12`, `Space`, `Grave`, `Tab`, navigation, and punctuation keys.
pub fn voice_hold_key_from_slint_text(text: &str) -> Option<String> {
    match text {
        "\u{0010}" => return Some("Shift_L".to_string()),
        "\u{0015}" => return Some("Shift_R".to_string()),
        "\u{0011}" => return Some("Ctrl_L".to_string()),
        "\u{0016}" => return Some("Ctrl_R".to_string()),
        "\u{0012}" => return Some("Alt_L".to_string()),
        "\u{0013}" => return Some("Alt_R".to_string()),
        "\u{0014}" => return Some("CapsLock".to_string()),
        "\u{F727}" | "\u{F746}" => return Some("Insert".to_string()),
        "\u{F730}" => return Some("Pause".to_string()),
        _ => {}
    }
    let key = key_name_from_slint_text(text)?;
    let norm = normalize_voice_hold_key(&key);
    if norm == "none" {
        None
    } else {
        Some(norm)
    }
}

fn display_key_token(key: &str) -> &str {
    match key {
        "Minus" => "-",
        "Equal" => "=",
        "Comma" => ",",
        "Period" => ".",
        "BracketLeft" => "[",
        "BracketRight" => "]",
        "Semicolon" => ";",
        "Apostrophe" => "'",
        "Slash" => "/",
        "Backslash" => "\\",
        "Grave" => "`",
        "PageUp" => "PgUp",
        "PageDown" => "PgDn",
        "Up" => "↑",
        "Down" => "↓",
        "Left" => "←",
        "Right" => "→",
        _ => key,
    }
}

fn format_key_shortcut_display(sc: &KeyShortcut) -> String {
    let mut out = String::new();
    #[cfg(target_os = "macos")]
    {
        if sc.ctrl {
            out.push('⌃');
        }
        if sc.alt {
            out.push('⌥');
        }
        if sc.shift {
            out.push('⇧');
        }
        if sc.super_key {
            out.push('⌘');
        }
    }
    #[cfg(not(target_os = "macos"))]
    {
        if sc.ctrl {
            out.push_str("Ctrl+");
        }
        if sc.alt {
            out.push_str("Alt+");
        }
        if sc.shift {
            out.push_str("Shift+");
        }
        if sc.super_key {
            out.push_str("Super+");
        }
    }
    out.push_str(display_key_token(&sc.key));
    out
}

pub fn format_shortcut_display(raw: &str) -> String {
    let text = raw.trim();
    if text.is_empty() || text.eq_ignore_ascii_case("none") {
        return "无".to_string();
    }
    match text {
        "Shift" => "Shift".to_string(),
        "Shift_L" => "左 Shift".to_string(),
        "Shift_R" => "右 Shift".to_string(),
        "Ctrl" => "Ctrl".to_string(),
        "Ctrl_L" => "左 Ctrl".to_string(),
        "Ctrl_R" => "右 Ctrl".to_string(),
        "ctrl_delete" => "Ctrl+Delete".to_string(),
        "ctrl_digits" => "Ctrl+1~9".to_string(),
        "both" => "Ctrl+Delete / Ctrl+1~9".to_string(),
        _ => {
            if let Some(sc) = parse_shortcut(text) {
                return format_key_shortcut_display(&sc);
            }
            text.to_string()
        }
    }
}

pub fn format_paging_shortcut_display(raw: &str) -> String {
    let text = raw.trim();
    if text.is_empty() || text.eq_ignore_ascii_case("none") {
        return "无".to_string();
    }
    if let Some(sc) = parse_paging_shortcut(text) {
        return format_key_shortcut_display(&sc);
    }
    text.to_string()
}

pub fn normalize_ascii_mode_shortcut(raw: &str) -> String {
    let text = raw.trim();
    if text.is_empty() {
        return "none".to_string();
    }
    match text.to_ascii_lowercase().as_str() {
        "none" | "off" | "disabled" => "none".to_string(),
        "shift" => "Shift".to_string(),
        "shift_l" | "lshift" | "left_shift" => "Shift_L".to_string(),
        "shift_r" | "rshift" | "right_shift" => "Shift_R".to_string(),
        "ctrl" | "control" => "Ctrl".to_string(),
        "ctrl_l" | "lctrl" | "control_l" | "left_ctrl" => "Ctrl_L".to_string(),
        "ctrl_r" | "rctrl" | "control_r" | "right_ctrl" => "Ctrl_R".to_string(),
        _ => normalize_shortcut(text),
    }
}

#[cfg(test)]
pub fn is_solo_modifier_shortcut(spec: &str) -> bool {
    matches!(
        normalize_ascii_mode_shortcut(spec).as_str(),
        "Shift" | "Shift_L" | "Shift_R" | "Ctrl" | "Ctrl_L" | "Ctrl_R"
    )
}

#[cfg(test)]
pub fn is_custom_ascii_shortcut(spec: &str) -> bool {
    let norm = normalize_ascii_mode_shortcut(spec);
    norm != "none" && !is_solo_modifier_shortcut(&norm)
}

/// Returns true when a Slint `KeyEvent.text` represents only a modifier key press
/// (empty text or Slint's modifier key codes U+0010..=U+0018: Shift/Control/Alt/AltGr/CapsLock/ShiftR/ControlR/Meta/MetaR).
pub fn is_modifier_only_slint_text(text: &str) -> bool {
    if text.is_empty() {
        return true;
    }
    let mut chars = text.chars();
    let Some(ch) = chars.next() else {
        return true;
    };
    if chars.next().is_some() {
        return false;
    }
    matches!(ch, '\u{0010}'..='\u{0018}')
}

/// Maps Slint KeyEvent text to a normalized shortcut key name.
pub fn key_name_from_slint_text(text: &str) -> Option<String> {
    if text.is_empty() {
        return None;
    }
    let mut chars = text.chars();
    let ch = chars.next()?;
    if chars.next().is_some() {
        return normalize_key_token(text);
    }
    match ch {
        'a'..='z' => Some(ch.to_ascii_uppercase().to_string()),
        'A'..='Z' | '0'..='9' => Some(ch.to_string()),
        ')' => Some("0".into()),
        '!' => Some("1".into()),
        '@' => Some("2".into()),
        '#' => Some("3".into()),
        '$' => Some("4".into()),
        '%' => Some("5".into()),
        '^' => Some("6".into()),
        '&' => Some("7".into()),
        '*' => Some("8".into()),
        '(' => Some("9".into()),
        ' ' => Some("Space".into()),
        '\t' | '\u{0019}' => Some("Tab".into()),
        '\u{0008}' => Some("Backspace".into()),
        '\u{007f}' => Some("Delete".into()),
        '\u{F700}' => Some("Up".into()),
        '\u{F701}' => Some("Down".into()),
        '\u{F702}' => Some("Left".into()),
        '\u{F703}' => Some("Right".into()),
        '\u{F72C}' => Some("PageUp".into()),
        '\u{F72D}' => Some("PageDown".into()),
        '-' | '_' => Some("Minus".into()),
        '=' | '+' => Some("Equal".into()),
        '[' | '{' => Some("BracketLeft".into()),
        ']' | '}' => Some("BracketRight".into()),
        ';' | ':' => Some("Semicolon".into()),
        '\'' | '"' => Some("Apostrophe".into()),
        ',' | '<' => Some("Comma".into()),
        '.' | '>' => Some("Period".into()),
        '/' | '?' => Some("Slash".into()),
        '\\' | '|' => Some("Backslash".into()),
        '`' | '~' => Some("Grave".into()),
        // Slint Private Use Area function keys F1..F12 (U+F704..=U+F70F)
        '\u{F704}'..='\u{F70F}' => Some(format!("F{}", (ch as u32) - 0xF704 + 1)),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_shortcuts() {
        assert_eq!(normalize_shortcut("ctrl+alt+t"), "Ctrl+Alt+T");
        assert_eq!(normalize_shortcut("Shift+Ctrl+f"), "Ctrl+Shift+F");
        assert_eq!(normalize_shortcut("shift+space"), "Shift+Space");
        assert_eq!(normalize_shortcut("shift+a"), "none");
        assert_eq!(normalize_shortcut("none"), "none");
        assert_eq!(normalize_shortcut("win+f12"), "Super+F12");

        assert_eq!(normalize_delete_candidate_shortcut("ctrl_delete"), "Ctrl+Delete");
        assert_eq!(normalize_delete_candidate_shortcut("ctrl_digits"), "ctrl_digits");
        assert_eq!(normalize_delete_candidate_shortcut("both"), "both");
        assert_eq!(normalize_delete_candidate_shortcut("ctrl+alt+d"), "Ctrl+Alt+D");
        assert_eq!(normalize_delete_candidate_shortcut("off"), "none");

        assert_eq!(solo_modifier_from_slint_text("\u{0010}"), Some("Shift_L"));
        assert_eq!(solo_modifier_from_slint_text("\u{0015}"), Some("Shift_R"));
        assert_eq!(solo_modifier_from_slint_text("\u{0011}"), Some("Ctrl_L"));
        assert_eq!(solo_modifier_from_slint_text("\u{0016}"), Some("Ctrl_R"));
        assert_eq!(solo_modifier_from_slint_text("\u{0012}"), None);

        assert_eq!(format_shortcut_display("none"), "无");
        assert_eq!(format_shortcut_display("Shift_L"), "左 Shift");
        #[cfg(target_os = "macos")]
        {
            assert_eq!(format_shortcut_display("Ctrl+Delete"), "⌃Delete");
            assert_eq!(format_shortcut_display("Shift+Space"), "⇧Space");
        }
        #[cfg(not(target_os = "macos"))]
        {
            assert_eq!(format_shortcut_display("Ctrl+Delete"), "Ctrl+Delete");
            assert_eq!(format_shortcut_display("Shift+Space"), "Shift+Space");
        }
    }

    #[test]
    fn recognizes_modifier_only_slint_keys() {
        assert!(is_modifier_only_slint_text(""));
        assert!(is_modifier_only_slint_text("\u{0010}")); // Shift
        assert!(is_modifier_only_slint_text("\u{0011}")); // Control
        assert!(is_modifier_only_slint_text("\u{0012}")); // Alt
        assert!(is_modifier_only_slint_text("\u{0017}")); // Meta
        assert!(!is_modifier_only_slint_text("f"));
        assert!(!is_modifier_only_slint_text("\u{001b}")); // Escape
        assert!(!is_modifier_only_slint_text("\u{0008}")); // Backspace
    }

    #[test]
    fn normalizes_ascii_mode_shortcuts() {
        assert_eq!(normalize_ascii_mode_shortcut("shift"), "Shift");
        assert_eq!(normalize_ascii_mode_shortcut("lshift"), "Shift_L");
        assert_eq!(normalize_ascii_mode_shortcut("Shift_R"), "Shift_R");
        assert_eq!(normalize_ascii_mode_shortcut("control"), "Ctrl");
        assert_eq!(normalize_ascii_mode_shortcut("left_ctrl"), "Ctrl_L");
        assert_eq!(normalize_ascii_mode_shortcut("rctrl"), "Ctrl_R");
        assert_eq!(normalize_ascii_mode_shortcut("ctrl+space"), "Ctrl+Space");
        assert_eq!(normalize_ascii_mode_shortcut("shift+a"), "none");
        assert_eq!(normalize_ascii_mode_shortcut("off"), "none");
        assert_eq!(normalize_ascii_mode_shortcut(""), "none");

        assert!(is_solo_modifier_shortcut("Shift"));
        assert!(is_solo_modifier_shortcut("Ctrl_R"));
        assert!(!is_solo_modifier_shortcut("Ctrl+Space"));
        assert!(!is_solo_modifier_shortcut("none"));

        assert!(is_custom_ascii_shortcut("Ctrl+Space"));
        assert!(!is_custom_ascii_shortcut("Shift"));
        assert!(!is_custom_ascii_shortcut("none"));
    }

    #[test]
    fn paging_and_punct_shortcuts() {
        assert_eq!(normalize_shortcut("ctrl+."), "Ctrl+Period");
        #[cfg(target_os = "macos")]
        assert_eq!(format_shortcut_display("Ctrl+Period"), "⌃.");
        #[cfg(not(target_os = "macos"))]
        assert_eq!(format_shortcut_display("Ctrl+Period"), "Ctrl+.");

        assert!(parse_paging_shortcut("Minus").is_some());
        assert!(parse_paging_shortcut("Equal").is_some());
        assert!(parse_paging_shortcut("Comma").is_some());
        assert!(parse_paging_shortcut("Period").is_some());
        assert!(parse_paging_shortcut("PageUp").is_some());
        assert!(parse_paging_shortcut("Shift+Tab").is_some());
        assert!(parse_paging_shortcut("Ctrl+N").is_some());
        assert!(parse_paging_shortcut("a").is_none());
        assert!(parse_paging_shortcut("Shift+a").is_none());
        assert!(parse_paging_shortcut("Space").is_none());
        assert!(parse_paging_shortcut("Backspace").is_none());

        assert_eq!(
            normalize_paging_shortcut_list("minus, pgup, Minus, comma, bogus"),
            "Minus,PageUp,Comma"
        );
        assert_eq!(
            parse_paging_shortcut_list("Equal,PageDown"),
            vec!["Equal".to_string(), "PageDown".to_string()]
        );
        assert_eq!(normalize_paging_shortcut_list("none"), "none");
        assert_eq!(normalize_paging_shortcut_list(""), "none");

        assert_eq!(format_paging_shortcut_display("Minus"), "-");
        assert_eq!(format_paging_shortcut_display("Equal"), "=");
        assert_eq!(format_paging_shortcut_display("PageUp"), "PgUp");
        assert_eq!(format_paging_shortcut_display("PageDown"), "PgDn");
        assert_eq!(format_paging_shortcut_display("Up"), "↑");
        #[cfg(target_os = "macos")]
        assert_eq!(format_paging_shortcut_display("Shift+Tab"), "⇧Tab");
        #[cfg(not(target_os = "macos"))]
        assert_eq!(format_paging_shortcut_display("Shift+Tab"), "Shift+Tab");

        assert_eq!(key_name_from_slint_text("\u{0019}"), Some("Tab".into()));
        assert_eq!(key_name_from_slint_text("\u{F700}"), Some("Up".into()));
        assert_eq!(key_name_from_slint_text("\u{F701}"), Some("Down".into()));
        assert_eq!(key_name_from_slint_text("\u{F72C}"), Some("PageUp".into()));
        assert_eq!(key_name_from_slint_text("\u{F72D}"), Some("PageDown".into()));
    }

    #[test]
    fn voice_hold_key_normalization_display_and_capture() {
        assert_eq!(normalize_voice_hold_key("Alt_R"), "Alt_R");
        assert_eq!(normalize_voice_hold_key("rmenu"), "Alt_R");
        assert_eq!(normalize_voice_hold_key("alt"), "Alt_R");
        assert_eq!(normalize_voice_hold_key("lalt"), "Alt_L");
        assert_eq!(normalize_voice_hold_key("rctrl"), "Ctrl_R");
        assert_eq!(normalize_voice_hold_key("ctrl_l"), "Ctrl_L");
        assert_eq!(normalize_voice_hold_key("shift_r"), "Shift_R");
        assert_eq!(normalize_voice_hold_key("left_shift"), "Shift_L");
        assert_eq!(normalize_voice_hold_key("caps"), "CapsLock");
        assert_eq!(normalize_voice_hold_key("ins"), "Insert");
        assert_eq!(normalize_voice_hold_key("break"), "Pause");
        assert_eq!(normalize_voice_hold_key("f4"), "F4");
        assert_eq!(normalize_voice_hold_key("space"), "Space");
        assert_eq!(normalize_voice_hold_key("`"), "Grave");
        assert_eq!(normalize_voice_hold_key("pgup"), "PageUp");
        assert_eq!(normalize_voice_hold_key("a"), "none");
        assert_eq!(normalize_voice_hold_key("5"), "none");
        assert_eq!(normalize_voice_hold_key("Backspace"), "none");
        assert_eq!(normalize_voice_hold_key("Delete"), "none");
        assert_eq!(normalize_voice_hold_key("off"), "none");
        assert_eq!(normalize_voice_hold_key(""), "none");

        assert_eq!(format_voice_hold_key_display("none"), "未启用");
        assert_eq!(format_voice_hold_key_display("Alt_R"), "右 Alt");
        assert_eq!(format_voice_hold_key_display("Alt_L"), "左 Alt");
        assert_eq!(format_voice_hold_key_display("Ctrl_R"), "右 Ctrl");
        assert_eq!(format_voice_hold_key_display("Ctrl_L"), "左 Ctrl");
        assert_eq!(format_voice_hold_key_display("Shift_R"), "右 Shift");
        assert_eq!(format_voice_hold_key_display("Shift_L"), "左 Shift");
        assert_eq!(format_voice_hold_key_display("Space"), "空格");
        assert_eq!(format_voice_hold_key_display("CapsLock"), "CapsLock");
        assert_eq!(format_voice_hold_key_display("F4"), "F4");

        assert_eq!(voice_hold_key_from_slint_text("\u{0012}"), Some("Alt_L".into()));
        assert_eq!(voice_hold_key_from_slint_text("\u{0013}"), Some("Alt_R".into()));
        assert_eq!(voice_hold_key_from_slint_text("\u{0016}"), Some("Ctrl_R".into()));
        assert_eq!(voice_hold_key_from_slint_text("\u{0014}"), Some("CapsLock".into()));
        assert_eq!(voice_hold_key_from_slint_text("\u{F707}"), Some("F4".into()));
        assert_eq!(voice_hold_key_from_slint_text(" "), Some("Space".into()));
        assert_eq!(voice_hold_key_from_slint_text("`"), Some("Grave".into()));
        assert_eq!(voice_hold_key_from_slint_text("a"), None);
    }
}
