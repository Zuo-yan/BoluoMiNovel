//! Client side of the existing Go sync service.
//!
//! The server in `cloud/` is unchanged. This module speaks its JSON: bearer
//! sessions, `X-Boluomi-Account-Scope: 1`, cursor pages, optimistic batches,
//! draft conflicts, and the version 1 / version 2 vault envelopes. The
//! in-memory store mirrors `writeBatch` so protocol tests do not need SQLite.

use std::collections::BTreeMap;

use aes_gcm::aead::{Aead, Payload};
use aes_gcm::{Aes256Gcm, KeyInit, Nonce};
use argon2::{Algorithm, Argon2, Params, Version};
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};

pub const CLOUD_ORIGIN: &str = "https://novel-sync.zuoyan.shop";
pub const ACCOUNT_SCOPE_HEADER: &str = "X-Boluomi-Account-Scope";
pub const EXPECTED_ACCOUNT_HEADER: &str = "X-Boluomi-Expected-Account";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CloudRecord {
    pub key: String,
    pub revision: i64,
    pub stamp: i64,
    pub value: Option<Vec<u8>>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CloudChange {
    pub op: String,
    pub key: String,
    pub base: i64,
    pub stamp: i64,
    pub value: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CloudPage {
    pub next: i64,
    pub head: i64,
    pub changes: Vec<CloudRecord>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct CloudRequest {
    pub method: &'static str,
    pub path: String,
    pub headers: Vec<(String, String)>,
    pub body: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CloudError {
    Status(u16),
    Invalid(String),
}

impl CloudError {
    pub fn message(&self) -> String {
        match self {
            CloudError::Status(401) => "登录凭证已过期，请重新使用 Google 或 Microsoft 登录".into(),
            CloudError::Status(403) => "授权未完成，或所选身份已属于其他云账号".into(),
            CloudError::Status(409) => "云端数据已更新，正在自动重试".into(),
            CloudError::Status(426) => "请更新菠萝蜜小说后再使用此云账号".into(),
            CloudError::Status(428) => "这个登录方式尚未绑定，请先登录现有云账号".into(),
            CloudError::Status(507) => "云端存储空间已满".into(),
            CloudError::Status(status) => format!("云服务暂时无法完成请求（HTTP {status}）"),
            CloudError::Invalid(message) => message.clone(),
        }
    }
}

fn scope_headers(token: Option<&str>, expected_account: Option<&str>) -> Vec<(String, String)> {
    let mut headers = vec![(ACCOUNT_SCOPE_HEADER.into(), "1".into())];
    if let Some(account) = expected_account {
        headers.push((EXPECTED_ACCOUNT_HEADER.into(), account.into()));
    }
    if let Some(token) = token {
        headers.push(("Authorization".into(), format!("Bearer {token}")));
    }
    headers
}

pub fn auth_start_request(provider: &str, challenge: &str, link_token: Option<&str>, expected_account: Option<&str>) -> CloudRequest {
    CloudRequest {
        method: "POST",
        path: "/v1/auth/start".into(),
        headers: {
            let mut headers = scope_headers(link_token, expected_account);
            headers.push(("Content-Type".into(), "application/json".into()));
            headers
        },
        body: Some(json!({"provider": provider, "challenge": challenge, "link": link_token.is_some()}).to_string()),
    }
}

pub fn sync_pull_request(token: &str, after: i64) -> CloudRequest {
    CloudRequest {
        method: "GET",
        path: format!("/v1/sync?after={after}"),
        headers: scope_headers(Some(token), None),
        body: None,
    }
}

pub fn sync_push_request(token: &str, changes: &[CloudChange], preview: Option<i64>) -> CloudRequest {
    let payload = json!({
        "changes": changes.iter().map(|change| json!({
            "op": change.op,
            "key": change.key,
            "base": change.base,
            "stamp": change.stamp,
            "value": serde_json::from_slice::<Value>(&change.value).unwrap_or(Value::Null),
        })).collect::<Vec<_>>(),
        "preview": preview,
    });
    let mut headers = scope_headers(Some(token), None);
    headers.push(("Content-Type".into(), "application/json".into()));
    CloudRequest { method: "POST", path: "/v1/sync".into(), headers, body: Some(payload.to_string()) }
}

pub fn vault_key_request(token: &str) -> CloudRequest {
    CloudRequest { method: "GET", path: "/v1/vault/key".into(), headers: scope_headers(Some(token), None), body: None }
}

pub fn me_request(token: &str) -> CloudRequest {
    CloudRequest { method: "GET", path: "/v1/me".into(), headers: scope_headers(Some(token), None), body: None }
}

pub fn validate_change(change: &CloudChange) -> bool {
    if change.op.len() != 36 || change.key.len() > 240 || change.stamp < 0 || change.base < 0 || change.value.len() > (1 << 20) {
        return false;
    }
    if change.key.chars().any(|ch| ch == '\u{0}' || ch == '\r' || ch == '\n') {
        return false;
    }
    if serde_json::from_slice::<Value>(&change.value).is_err() {
        return false;
    }
    let Some((kind, id)) = change.key.split_once('/') else { return false };
    if id.is_empty() {
        return false;
    }
    let text = String::from_utf8_lossy(&change.value);
    match kind {
        "book" | "progress" | "category" | "bookmark" | "chat" | "outline" | "discussion" | "chapter" | "project" | "message" | "note" | "prefs" => {
            text.starts_with('{') || text == "null"
        }
        "vault" => id == "root" && valid_vault_value(&text),
        "conflict" => text == "null",
        _ => false,
    }
}

fn valid_vault_value(text: &str) -> bool {
    if text == "null" {
        return true;
    }
    let Ok(envelope) = serde_json::from_str::<VaultCheck>(text) else { return false };
    if envelope.generation.len() != 36 {
        return false;
    }
    let encrypted_ok = b64_len(&envelope.encrypted.nonce) == Some(12) && b64_len(&envelope.encrypted.ciphertext).unwrap_or(0) >= 16;
    match envelope.version {
        1 => envelope.wrapped_key.as_ref().is_some_and(|part| {
            b64_len(&envelope.salt) == Some(16) && b64_len(&part.nonce) == Some(12) && b64_len(&part.ciphertext) == Some(48) && encrypted_ok
        }),
        2 => envelope.salt.is_empty() && envelope.wrapped_key.is_none() && encrypted_ok,
        _ => false,
    }
}

fn b64_len(value: &str) -> Option<usize> {
    URL_SAFE_NO_PAD.decode(value).ok().map(|bytes| bytes.len())
}

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct VaultCheck {
    version: i32,
    generation: String,
    #[serde(default)]
    salt: String,
    #[serde(default)]
    wrapped_key: Option<VaultPart>,
    encrypted: VaultPart,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct VaultPart {
    pub nonce: String,
    pub ciphertext: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct VaultEnvelope {
    pub version: i32,
    pub generation: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub salt: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wrapped_key: Option<VaultPart>,
    pub encrypted: VaultPart,
}

#[derive(Debug)]
pub enum SyncFailure { Changed, Quota, Invalid }

#[derive(Debug, Default)]
pub struct MemorySync {
    pub head: i64,
    records: BTreeMap<String, CloudRecord>,
    operations: BTreeMap<String, i64>,
    now_ms: i64,
}

impl MemorySync {
    pub fn new(now_ms: i64) -> Self {
        Self { now_ms, ..Self::default() }
    }

    pub fn read_page(&self, after: i64) -> Result<CloudPage, SyncFailure> {
        if after > self.head {
            return Err(SyncFailure::Changed);
        }
        let mut changes = Vec::new();
        let mut bytes = 0usize;
        let mut next = after;
        let mut rows: Vec<_> = self.records.values().filter(|record| record.revision > after).collect();
        rows.sort_by_key(|record| record.revision);
        for record in rows {
            let len = record.value.as_ref().map(|value| value.len()).unwrap_or(0);
            if bytes + len > (2 << 20) && !changes.is_empty() {
                break;
            }
            bytes += len;
            next = record.revision;
            changes.push(record.clone());
            if changes.len() == 64 {
                break;
            }
        }
        if changes.is_empty() {
            next = self.head;
        }
        Ok(CloudPage { next, head: self.head, changes })
    }

    pub fn write_batch(&mut self, changes: &[CloudChange], preview: Option<i64>) -> Result<(), SyncFailure> {
        if preview.is_some_and(|preview| preview != self.head) {
            return Err(SyncFailure::Changed);
        }
        let snapshot = self.clone_state();
        let mut size: i64 = self.records.values().map(|record| record.value.as_ref().map(|value| value.len()).unwrap_or(0) as i64).sum();
        for change in changes {
            if !validate_change(change) {
                *self = snapshot;
                return Err(SyncFailure::Invalid);
            }
            if self.operations.contains_key(&change.op) {
                continue;
            }
            let mut change = change.clone();
            let current = self.records.get(&change.key).cloned();
            let current_revision = current.as_ref().map(|record| record.revision).unwrap_or(0);
            if change.base > self.head {
                *self = snapshot;
                return Err(SyncFailure::Changed);
            }
            if change.stamp > self.now_ms + 5 * 60 * 1000 {
                change.stamp = self.now_ms;
            }
            let current_value = current.as_ref().and_then(|record| record.value.clone());
            let current_stamp = current.as_ref().map(|record| record.stamp).unwrap_or(0);
            let conflict = current_revision != change.base && current_revision != 0;
            let deleted = change.value.is_empty() || change.value == b"null";
            if deleted {
                change.value.clear();
            }
            if conflict && change.key.starts_with("vault/") {
                *self = snapshot;
                return Err(SyncFailure::Changed);
            } else if conflict && current_value.is_none() {
            } else if conflict && !deleted && is_draft(&change.key) && current_value.as_deref() != Some(change.value.as_slice()) {
                self.head += 1;
                size += change.value.len() as i64;
                let key = format!("conflict/{}/{}", change.op, change.key);
                self.records.insert(key.clone(), CloudRecord {
                    key,
                    revision: self.head,
                    stamp: change.stamp,
                    value: Some(change.value.clone()),
                });
            } else if (!conflict || deleted || change.stamp > current_stamp)
                && (current_value.as_deref() != Some(change.value.as_slice()) || change.stamp != current_stamp)
            {
                self.head += 1;
                size += change.value.len() as i64 - current_value.as_ref().map(|value| value.len()).unwrap_or(0) as i64;
                let stored = if change.value.is_empty() { None } else { Some(change.value.clone()) };
                self.records.insert(change.key.clone(), CloudRecord {
                    key: change.key.clone(),
                    revision: self.head,
                    stamp: change.stamp,
                    value: stored,
                });
            }
            if size > (512 << 20) {
                *self = snapshot;
                return Err(SyncFailure::Quota);
            }
            let revision = self.records.get(&change.key).map(|record| record.revision).unwrap_or(current_revision);
            self.operations.insert(change.op, revision);
        }
        Ok(())
    }

    fn clone_state(&self) -> Self {
        Self {
            head: self.head,
            records: self.records.clone(),
            operations: self.operations.clone(),
            now_ms: self.now_ms,
        }
    }
}

fn is_draft(key: &str) -> bool {
    key.starts_with("project/") || key.starts_with("outline/") || key.starts_with("chapter/")
}

pub fn cloud_file_id(chapters: &[String]) -> Option<String> {
    if chapters.is_empty() {
        return None;
    }
    let mut hasher = Sha256::new();
    for chapter in chapters {
        let normalized = chapter.replace("\r\n", "\n").replace('\r', "\n");
        let bytes = normalized.as_bytes();
        hasher.update((bytes.len() as u32).to_be_bytes());
        hasher.update(bytes);
    }
    Some(format!("file:{}", crate::text::hex_prefix(&hasher.finalize(), 64)))
}

pub fn cloud_original_chapter_id(book_id: &str, index: usize) -> String {
    format!("{book_id}:original:{index}")
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ProgressValue {
    pub chapter: String,
    pub index: i64,
    pub percent: f64,
    #[serde(rename = "readAt")]
    pub read_at: i64,
    pub paragraph: i64,
    pub character: i64,
}

pub fn progress_value(chapter: &str, index: i64, percent: f64, read_at: i64, paragraph: i64, character: i64) -> Vec<u8> {
    serde_json::to_vec(&ProgressValue {
        chapter: chapter.into(),
        index,
        percent,
        read_at,
        paragraph: paragraph.max(0),
        character: character.max(0),
    }).unwrap_or_default()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultContents {
    pub providers: Vec<Value>,
    pub routes: BTreeMap<String, ModelRouteValue>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ModelRouteValue {
    #[serde(default, rename = "providerId")]
    pub provider_id: Option<String>,
    #[serde(default)]
    pub model: String,
}

pub fn merge_vault_contents(local: &VaultContents, remote: &VaultContents) -> VaultContents {
    let mut providers: BTreeMap<String, Value> = BTreeMap::new();
    for provider in remote.providers.iter().chain(local.providers.iter()) {
        if let Some(id) = provider.get("id").and_then(Value::as_str) {
            providers.insert(id.to_string(), provider.clone());
        }
    }
    let mut routes = BTreeMap::new();
    let mut keys: Vec<_> = remote.routes.keys().chain(local.routes.keys()).cloned().collect();
    keys.sort();
    keys.dedup();
    for scene in keys {
        let local_route = local.routes.get(&scene);
        let remote_route = remote.routes.get(&scene);
        let chosen = match (local_route, remote_route) {
            (Some(local_route), _) if local_route.provider_id.as_ref().is_some_and(|id| !id.is_empty()) => local_route.clone(),
            (_, Some(remote_route)) if remote_route.provider_id.as_ref().is_some_and(|id| !id.is_empty()) => remote_route.clone(),
            (Some(local_route), _) => local_route.clone(),
            (_, Some(remote_route)) => remote_route.clone(),
            _ => ModelRouteValue { provider_id: None, model: String::new() },
        };
        routes.insert(scene, chosen);
    }
    let mut provider_list: Vec<_> = providers.into_values().collect();
    provider_list.sort_by(|left, right| {
        left.get("id").and_then(Value::as_str).unwrap_or("").cmp(right.get("id").and_then(Value::as_str).unwrap_or(""))
    });
    VaultContents { providers: provider_list, routes }
}

pub fn b64_encode(bytes: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(bytes)
}

pub fn b64_decode(value: &str) -> Result<Vec<u8>, ()> {
    URL_SAFE_NO_PAD.decode(value).map_err(|_| ())
}

fn seal(key: &[u8], value: &[u8], aad: &str) -> Result<VaultPart, ()> {
    if key.len() != 32 {
        return Err(());
    }
    let nonce_bytes = random_bytes(12);
    let cipher = Aes256Gcm::new_from_slice(key).map_err(|_| ())?;
    let ciphertext = cipher.encrypt(Nonce::from_slice(&nonce_bytes), Payload { msg: value, aad: aad.as_bytes() }).map_err(|_| ())?;
    Ok(VaultPart { nonce: b64_encode(&nonce_bytes), ciphertext: b64_encode(&ciphertext) })
}

fn open(key: &[u8], part: &VaultPart, aad: &str) -> Result<Vec<u8>, ()> {
    let cipher = Aes256Gcm::new_from_slice(key).map_err(|_| ())?;
    let nonce = b64_decode(&part.nonce)?;
    let ciphertext = b64_decode(&part.ciphertext)?;
    cipher.decrypt(Nonce::from_slice(&nonce), Payload { msg: &ciphertext, aad: aad.as_bytes() }).map_err(|_| ())
}

fn derive_key(passphrase: &str, salt: &[u8]) -> Result<Vec<u8>, ()> {
    let passphrase = passphrase.trim();
    if salt.len() != 16 || !(20..=512).contains(&passphrase.len()) {
        return Err(());
    }
    let params = Params::new(64 * 1024, 3, 1, Some(32)).map_err(|_| ())?;
    let argon = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    let mut key = vec![0u8; 32];
    argon.hash_password_into(passphrase.as_bytes(), salt, &mut key).map_err(|_| ())?;
    Ok(key)
}

/// 32 raw bytes, base64url without padding. `/v1/auth/start` rejects anything else as `provider_unavailable`.
pub fn login_challenge() -> String {
    URL_SAFE_NO_PAD.encode(random_bytes(32))
}

pub fn random_bytes(size: usize) -> Vec<u8> {
    let mut bytes = vec![0u8; size];
    getrandom::getrandom(&mut bytes).expect("system entropy");
    bytes
}

pub fn create_vault_v1(passphrase: &str, payload: &[u8]) -> Result<(VaultEnvelope, Vec<u8>), ()> {
    let salt = random_bytes(16);
    let key = random_bytes(32);
    let generation = uuid::Uuid::new_v4().to_string();
    let derived = derive_key(passphrase, &salt)?;
    let wrapped = seal(&derived, &key, &format!("boluomi-vault/1/key/{generation}"))?;
    let encrypted = seal(&key, payload, &format!("boluomi-vault/1/document/{generation}"))?;
    Ok((VaultEnvelope { version: 1, generation, salt: Some(b64_encode(&salt)), wrapped_key: Some(wrapped), encrypted }, key))
}

pub fn unwrap_vault_v1(envelope: &VaultEnvelope, passphrase: &str) -> Result<Vec<u8>, ()> {
    if envelope.version != 1 {
        return Err(());
    }
    let salt = b64_decode(envelope.salt.as_deref().ok_or(())?)?;
    let wrapped = envelope.wrapped_key.as_ref().ok_or(())?;
    let derived = derive_key(passphrase, &salt)?;
    let key = open(&derived, wrapped, &format!("boluomi-vault/1/key/{}", envelope.generation))?;
    if key.len() != 32 { return Err(()); }
    Ok(key)
}

pub fn decrypt_vault_v1(envelope: &VaultEnvelope, key: &[u8]) -> Result<Vec<u8>, ()> {
    if envelope.version != 1 { return Err(()); }
    open(key, &envelope.encrypted, &format!("boluomi-vault/1/document/{}", envelope.generation))
}

pub fn create_vault_v2(key: &[u8], payload: &[u8]) -> Result<VaultEnvelope, ()> {
    if key.len() != 32 { return Err(()); }
    let generation = uuid::Uuid::new_v4().to_string();
    let encrypted = seal(key, payload, &format!("boluomi-vault/2/document/{generation}"))?;
    Ok(VaultEnvelope { version: 2, generation, salt: None, wrapped_key: None, encrypted })
}

pub fn decrypt_vault_v2(envelope: &VaultEnvelope, key: &[u8]) -> Result<Vec<u8>, ()> {
    if envelope.version != 2 { return Err(()); }
    open(key, &envelope.encrypted, &format!("boluomi-vault/2/document/{}", envelope.generation))
}

pub fn device_seal(file_key: &[u8], plaintext: &[u8]) -> Result<VaultPart, ()> {
    seal(file_key, plaintext, "boluomi-device/api-keys")
}

pub fn device_open(file_key: &[u8], part: &VaultPart) -> Result<Vec<u8>, ()> {
    open(file_key, part, "boluomi-device/api-keys")
}

pub fn digest_hex(bytes: &[u8]) -> String {
    crate::text::hex_prefix(&Sha256::digest(bytes), 64)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn change(key: &str, base: i64, stamp: i64, value: &str) -> CloudChange {
        CloudChange { op: "12345678-1234-1234-1234-1234567890ab".into(), key: key.into(), base, stamp, value: value.as_bytes().to_vec() }
    }

    #[test]
    fn validation_matches_go_allowlist() {
        assert!(validate_change(&change("book/sf:1", 0, 1, r#"{"title":"甲"}"#)));
        assert!(validate_change(&change("chapter/local", 0, 1, "null")));
        assert!(!validate_change(&change("secret/root", 0, 1, "null")));
        assert!(!validate_change(&change("book/x", 0, 1, "[]")));
        assert!(!validate_change(&CloudChange { op: "short".into(), ..change("book/x", 0, 1, "null") }));
        let bad = CloudChange { key: "book/has\nline".into(), ..change("book/x", 0, 1, "null") };
        assert!(!validate_change(&bad));
    }

    #[test]
    fn batch_conflict_draft_and_cursor() {
        let mut store = MemorySync::new(1_700_000_000_000);
        let first = change("chapter/a", 0, 10, r#"{"title":"甲"}"#);
        store.write_batch(&[first], Some(0)).unwrap();
        assert_eq!(store.head, 1);
        let stale = CloudChange { op: "22345678-1234-1234-1234-1234567890ab".into(), ..change("chapter/a", 0, 11, r#"{"title":"乙"}"#) };
        store.write_batch(&[stale], None).unwrap();
        assert!(store.records.keys().any(|key| key.starts_with("conflict/")));
        assert_eq!(store.records.get("chapter/a").unwrap().value.as_deref(), Some(r#"{"title":"甲"}"#.as_bytes()));
        assert!(store.write_batch(&[], Some(0)).is_err());
        let page = store.read_page(0).unwrap();
        assert!(page.next <= store.head);
        assert!(store.read_page(store.head + 1).is_err());
        let mut vault = change("vault/root", 0, 12, "null");
        vault.op = "32345678-1234-1234-1234-1234567890ab".into();
        store.write_batch(&[vault.clone()], None).unwrap();
        let conflict = CloudChange { op: "42345678-1234-1234-1234-1234567890ab".into(), base: 0, ..vault };
        assert!(matches!(store.write_batch(&[conflict], None), Err(SyncFailure::Changed)));
    }

    #[test]
    fn file_identity_and_progress_json() {
        assert_eq!(cloud_file_id(&["one\r\ntwo".into(), "three".into()]), cloud_file_id(&["one\ntwo".into(), "three".into()]));
        assert_ne!(cloud_file_id(&["ab".into(), "c".into()]), cloud_file_id(&["a".into(), "bc".into()]));
        assert_eq!(cloud_original_chapter_id("file:abc", 2), "file:abc:original:2");
        let bytes = progress_value("file:abc:original:2", 2, 37.5, 10, 4, 8);
        let value: ProgressValue = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(value.paragraph, 4);
        assert_eq!(value.read_at, 10);
    }

    #[test]
    fn requests_use_scope_header_and_bearer() {
        let pull = sync_pull_request("token-1", 4);
        assert_eq!(pull.path, "/v1/sync?after=4");
        assert!(pull.headers.iter().any(|(key, value)| key == ACCOUNT_SCOPE_HEADER && value == "1"));
        assert!(pull.headers.iter().any(|(key, value)| key == "Authorization" && value == "Bearer token-1"));
        assert!(!pull.path.contains("token-1"));
        let start = auth_start_request("google", "challenge", None, Some("account-a"));
        assert!(start.body.unwrap().contains("\"link\":false"));
        assert!(start.headers.iter().any(|(key, _)| key == EXPECTED_ACCOUNT_HEADER));
    }

    #[test]
    fn vault_v2_roundtrip_omits_null_salt_and_rejects_tamper() {
        let key = random_bytes(32);
        let payload = br#"{"providers":[{"id":"p1","apiKey":"secret-auto-key"}]}"#;
        let envelope = create_vault_v2(&key, payload).unwrap();
        let serialized = serde_json::to_string(&envelope).unwrap();
        assert!(!serialized.contains("secret-auto-key"));
        assert!(!serialized.contains("\"salt\""));
        assert!(validate_change(&CloudChange {
            op: "52345678-1234-1234-1234-1234567890ab".into(),
            key: "vault/root".into(),
            base: 0,
            stamp: 1,
            value: serialized.as_bytes().to_vec(),
        }));
        let decoded: VaultEnvelope = serde_json::from_str(&serialized).unwrap();
        assert_eq!(decrypt_vault_v2(&decoded, &key).unwrap(), payload);
        let mut tampered = decoded.clone();
        tampered.generation = "tampered-generation-value-1234567890".into();
        assert!(decrypt_vault_v2(&tampered, &key).is_err());
        let phrase = "correct horse battery staple extra";
        let (v1, key) = create_vault_v1(phrase, b"fixture-sensitive-key").unwrap();
        let encoded = serde_json::to_string(&v1).unwrap();
        assert!(!encoded.contains("fixture-sensitive-key"));
        assert!(!encoded.contains(phrase));
        let decoded: VaultEnvelope = serde_json::from_str(&encoded).unwrap();
        let recovered = unwrap_vault_v1(&decoded, phrase).unwrap();
        assert_eq!(recovered, key);
        assert_eq!(decrypt_vault_v1(&decoded, &recovered).unwrap(), b"fixture-sensitive-key");
        assert!(unwrap_vault_v1(&decoded, "a different high-entropy fixture phrase").is_err());
    }

    #[test]
    fn merge_keeps_local_keys_and_fills_routes() {
        let local = VaultContents {
            providers: vec![json!({"id":"a","apiKey":"kA2"}), json!({"id":"b","apiKey":"kB"})],
            routes: BTreeMap::from([
                ("CONTINUATION".into(), ModelRouteValue { provider_id: Some("a".into()), model: "mA".into() }),
                ("COMPANION".into(), ModelRouteValue { provider_id: None, model: String::new() }),
            ]),
        };
        let remote = VaultContents {
            providers: vec![json!({"id":"a","apiKey":"kA1"}), json!({"id":"c","apiKey":"kC"})],
            routes: BTreeMap::from([
                ("CONTINUATION".into(), ModelRouteValue { provider_id: Some("c".into()), model: "mC".into() }),
                ("COMPANION".into(), ModelRouteValue { provider_id: Some("c".into()), model: "mC".into() }),
            ]),
        };
        let merged = merge_vault_contents(&local, &remote);
        let ids: Vec<_> = merged.providers.iter().map(|item| item["id"].as_str().unwrap()).collect();
        assert_eq!(ids, vec!["a", "b", "c"]);
        assert_eq!(merged.providers[0]["apiKey"], "kA2");
        assert_eq!(merged.routes["CONTINUATION"].provider_id.as_deref(), Some("a"));
        assert_eq!(merged.routes["COMPANION"].provider_id.as_deref(), Some("c"));
    }

    #[test]
    fn device_store_encrypts_api_keys() {
        let key = random_bytes(32);
        let sealed = device_seal(&key, b"sk-test").unwrap();
        assert!(!sealed.ciphertext.contains("sk-test"));
        assert_eq!(device_open(&key, &sealed).unwrap(), b"sk-test");
    }
}
