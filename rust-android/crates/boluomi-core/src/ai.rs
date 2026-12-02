//! BYOK protocol adapters. Requests go to the user-configured provider.
//! Nothing in this module adds an author-operated relay.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ProviderKind {
    OpenaiCompatible,
    OpenaiResponses,
    Anthropic,
    GoogleGemini,
}

impl ProviderKind {
    pub fn as_kotlin(self) -> &'static str {
        match self {
            ProviderKind::OpenaiCompatible => "OPENAI_COMPATIBLE",
            ProviderKind::OpenaiResponses => "OPENAI_RESPONSES",
            ProviderKind::Anthropic => "ANTHROPIC",
            ProviderKind::GoogleGemini => "GOOGLE_GEMINI",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            ProviderKind::OpenaiCompatible => "OpenAI Chat Completions",
            ProviderKind::OpenaiResponses => "OpenAI Responses",
            ProviderKind::Anthropic => "Anthropic Messages",
            ProviderKind::GoogleGemini => "Google Gemini",
        }
    }

    pub fn parse(value: &str) -> Option<Self> {
        Some(match value {
            "OPENAI_COMPATIBLE" => Self::OpenaiCompatible,
            "OPENAI_RESPONSES" => Self::OpenaiResponses,
            "ANTHROPIC" => Self::Anthropic,
            "GOOGLE_GEMINI" => Self::GoogleGemini,
            _ => return None,
        })
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ThinkingEffort {
    Default,
    Off,
    Low,
    Medium,
    High,
}

impl ThinkingEffort {
    pub fn as_kotlin(self) -> &'static str {
        match self {
            ThinkingEffort::Default => "DEFAULT",
            ThinkingEffort::Off => "OFF",
            ThinkingEffort::Low => "LOW",
            ThinkingEffort::Medium => "MEDIUM",
            ThinkingEffort::High => "HIGH",
        }
    }

    pub fn parse(value: &str) -> Self {
        match value {
            "OFF" => Self::Off,
            "LOW" => Self::Low,
            "MEDIUM" => Self::Medium,
            "HIGH" => Self::High,
            _ => Self::Default,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TaskScene {
    Outline,
    Continuation,
    Companion,
    Embedding,
    Tts,
}

impl TaskScene {
    pub fn key(self) -> &'static str {
        match self {
            TaskScene::Outline => "OUTLINE",
            TaskScene::Continuation => "CONTINUATION",
            TaskScene::Companion => "COMPANION",
            TaskScene::Embedding => "EMBEDDING",
            TaskScene::Tts => "TTS",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            TaskScene::Outline => "大纲与剧情规划",
            TaskScene::Continuation => "续写场景",
            TaskScene::Companion => "伴读场景",
            TaskScene::Embedding => "向量重排（可选）",
            TaskScene::Tts => "AI 语音合成（可选）",
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct ChatMessage {
    pub role: String,
    pub content: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct ProviderConfig {
    pub id: String,
    pub provider_name: String,
    pub base_url: String,
    pub api_key: String,
    pub selected_model: String,
    pub kind: ProviderKind,
    pub custom_headers: BTreeMap<String, String>,
    pub max_tokens: i32,
    pub temperature: f32,
    pub enabled: bool,
    pub config_version: i32,
    pub auto_max_tokens: bool,
    pub temperature_enabled: bool,
    pub chat_token_field: String,
    pub preset_id: String,
    pub platform_id: String,
    pub thinking_effort: ThinkingEffort,
    pub thinking_budget_tokens: Option<i32>,
}

impl ProviderConfig {
    pub fn basic(kind: ProviderKind, base_url: &str, model: &str) -> Self {
        Self {
            id: "provider".into(),
            provider_name: "Test".into(),
            base_url: base_url.into(),
            api_key: "test-key".into(),
            selected_model: model.into(),
            kind,
            custom_headers: BTreeMap::new(),
            max_tokens: 4096,
            temperature: 0.7,
            enabled: true,
            config_version: 2,
            auto_max_tokens: false,
            temperature_enabled: false,
            chat_token_field: "auto".into(),
            preset_id: String::new(),
            platform_id: String::new(),
            thinking_effort: ThinkingEffort::Default,
            thinking_budget_tokens: None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ModelRoute {
    pub provider_id: Option<String>,
    pub model: String,
}

impl Default for ModelRoute {
    fn default() -> Self {
        Self { provider_id: None, model: String::new() }
    }
}

#[derive(Debug, Clone)]
pub struct Endpoint {
    pub url: String,
    pub headers: BTreeMap<String, String>,
}

#[derive(Debug)]
pub enum ProtocolError {
    Message(String),
}

impl std::fmt::Display for ProtocolError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ProtocolError::Message(message) => f.write_str(message),
        }
    }
}

pub fn normalize_base(config: &ProviderConfig) -> Result<String, ProtocolError> {
    let mut value = config.base_url.trim().trim_end_matches('/').to_string();
    let parts = split_http_url(&value)?;
    for suffix in ["/chat/completions", "/responses", "/messages"] {
        if value.ends_with(suffix) {
            value.truncate(value.len() - suffix.len());
        }
    }
    if config.kind == ProviderKind::Anthropic && !value.ends_with("/v1") {
        value.push_str("/v1");
    }
    if parts.host == "api.openai.com" && (parts.path.is_empty() || parts.path == "/") {
        value.push_str("/v1");
    }
    if parts.host == "generativelanguage.googleapis.com" && (parts.path.is_empty() || parts.path == "/") {
        value.push_str("/v1beta");
    }
    Ok(value)
}

struct UrlParts {
    host: String,
    path: String,
}

fn split_http_url(value: &str) -> Result<UrlParts, ProtocolError> {
    let Some(scheme_end) = value.find("://") else {
        return Err(ProtocolError::Message("请填写有效的 API 基础地址，不包含密钥、查询参数或完整生成路径".into()));
    };
    let scheme = &value[..scheme_end];
    if scheme != "http" && scheme != "https" {
        return Err(ProtocolError::Message("请填写有效的 API 基础地址，不包含密钥、查询参数或完整生成路径".into()));
    }
    let rest = &value[scheme_end + 3..];
    if rest.contains('@') || rest.contains('?') || rest.contains('#') {
        return Err(ProtocolError::Message("请填写有效的 API 基础地址，不包含密钥、查询参数或完整生成路径".into()));
    }
    let (authority, path) = rest.split_once('/').map(|(host, path)| (host, format!("/{path}"))).unwrap_or((rest, String::new()));
    if authority.is_empty() {
        return Err(ProtocolError::Message("请填写有效的 API 基础地址，不包含密钥、查询参数或完整生成路径".into()));
    }
    let host = authority.split(':').next().unwrap_or("").to_string();
    if host.is_empty() {
        return Err(ProtocolError::Message("请填写有效的 API 基础地址，不包含密钥、查询参数或完整生成路径".into()));
    }
    Ok(UrlParts { host, path })
}

pub fn endpoint(config: &ProviderConfig) -> Result<String, ProtocolError> {
    let base = normalize_base(config)?;
    Ok(match config.kind {
        ProviderKind::OpenaiCompatible => format!("{base}/chat/completions"),
        ProviderKind::OpenaiResponses => format!("{base}/responses"),
        ProviderKind::Anthropic => format!("{base}/messages"),
        ProviderKind::GoogleGemini => {
            let model = encode_path(config.selected_model.trim_start_matches("models/"));
            format!("{base}/models/{model}:streamGenerateContent?alt=sse")
        }
    })
}

pub fn headers(config: &ProviderConfig) -> Result<BTreeMap<String, String>, ProtocolError> {
    let mut map = BTreeMap::new();
    map.insert("Content-Type".into(), "application/json".into());
    match config.kind {
        ProviderKind::Anthropic => {
            map.insert("x-api-key".into(), config.api_key.clone());
            map.insert("anthropic-version".into(), "2023-06-01".into());
        }
        ProviderKind::GoogleGemini => {
            map.insert("x-goog-api-key".into(), config.api_key.clone());
        }
        _ => {
            if !config.api_key.trim().is_empty() {
                map.insert("Authorization".into(), format!("Bearer {}", config.api_key));
            }
        }
    }
    for (key, value) in &config.custom_headers {
        if key.contains('\n') || key.contains('\r') || value.contains('\n') || value.contains('\r') {
            return Err(ProtocolError::Message("请求头格式无效".into()));
        }
        map.insert(key.clone(), value.clone());
    }
    Ok(map)
}

pub fn resolve_thinking_budget(effort: ThinkingEffort, custom_budget: Option<i32>, kind: ProviderKind) -> Option<i32> {
    match effort {
        ThinkingEffort::Default => None,
        ThinkingEffort::Off => Some(0),
        ThinkingEffort::Low => Some(custom_budget.filter(|value| *value > 0).unwrap_or(2048)),
        ThinkingEffort::Medium => Some(custom_budget.filter(|value| *value > 0).unwrap_or(if kind == ProviderKind::Anthropic { 6144 } else { 8192 })),
        ThinkingEffort::High => Some(custom_budget.filter(|value| *value > 0).unwrap_or(if kind == ProviderKind::Anthropic { 12288 } else { 16384 })),
    }
}

fn reasoning_effort(effort: ThinkingEffort) -> Option<&'static str> {
    match effort {
        ThinkingEffort::Default => None,
        ThinkingEffort::Off => Some("none"),
        ThinkingEffort::Low => Some("low"),
        ThinkingEffort::Medium => Some("medium"),
        ThinkingEffort::High => Some("high"),
    }
}

pub fn sanitize_anthropic_turns(turns: &[ChatMessage]) -> Vec<ChatMessage> {
    let non_blank: Vec<_> = turns.iter().filter(|turn| !turn.content.trim().is_empty()).cloned().collect();
    if non_blank.is_empty() {
        return vec![ChatMessage { role: "user".into(), content: "请继续创作正文。".into() }];
    }
    let mut merged = Vec::new();
    for turn in non_blank {
        let role = if turn.role == "assistant" { "assistant" } else { "user" };
        if merged.last().is_some_and(|prev: &ChatMessage| prev.role == role) {
            let prev = merged.pop().unwrap();
            merged.push(ChatMessage { role: role.into(), content: format!("{}\n\n{}", prev.content, turn.content) });
        } else {
            merged.push(ChatMessage { role: role.into(), content: turn.content });
        }
    }
    if merged.first().is_some_and(|turn| turn.role != "user") {
        merged.insert(0, ChatMessage { role: "user".into(), content: "请根据上下文继续。".into() });
    }
    merged
}

pub fn request_body(config: &ProviderConfig, messages: &[ChatMessage], max_tokens: i32, temperature: f32) -> Result<Value, ProtocolError> {
    if max_tokens <= 0 || config.selected_model.trim().is_empty() {
        return Err(ProtocolError::Message("请先选择模型并设置有效的输出 Token".into()));
    }
    let system = messages.iter().filter(|message| message.role == "system" || message.role == "developer").map(|message| message.content.as_str()).collect::<Vec<_>>().join("\n\n");
    let turns: Vec<_> = messages.iter().filter(|message| message.role == "user" || message.role == "assistant").cloned().collect();
    let effort = config.thinking_effort;
    let host = split_http_url(config.base_url.trim()).ok().map(|parts| parts.host).unwrap_or_default();
    let mut body = Map::new();
    match config.kind {
        ProviderKind::OpenaiCompatible => {
            body.insert("model".into(), json!(config.selected_model));
            body.insert("stream".into(), json!(true));
            body.insert("messages".into(), json!(messages.iter().map(|message| json!({"role": message.role, "content": message.content})).collect::<Vec<_>>()));
            let modern = config.chat_token_field == "max_completion_tokens" || (config.chat_token_field == "auto" && host == "api.openai.com");
            body.insert(if modern { "max_completion_tokens" } else { "max_tokens" }.into(), json!(max_tokens));
            if host == "api.openai.com" {
                body.insert("stream_options".into(), json!({"include_usage": true}));
            }
            if config.temperature_enabled {
                body.insert("temperature".into(), json!(temperature));
            }
            if let Some(effort) = reasoning_effort(effort) {
                body.insert("reasoning_effort".into(), json!(effort));
            }
        }
        ProviderKind::OpenaiResponses => {
            body.insert("model".into(), json!(config.selected_model));
            body.insert("stream".into(), json!(true));
            body.insert("store".into(), json!(false));
            body.insert("max_output_tokens".into(), json!(max_tokens));
            body.insert("input".into(), json!(messages.iter().map(|message| json!({"role": message.role, "content": message.content})).collect::<Vec<_>>()));
            if config.temperature_enabled {
                body.insert("temperature".into(), json!(temperature));
            }
            if let Some(effort) = reasoning_effort(effort) {
                body.insert("reasoning".into(), json!({"effort": effort}));
            }
        }
        ProviderKind::Anthropic => {
            body.insert("model".into(), json!(config.selected_model));
            body.insert("stream".into(), json!(true));
            let thinking = matches!(effort, ThinkingEffort::Low | ThinkingEffort::Medium | ThinkingEffort::High);
            let budget = if thinking {
                resolve_thinking_budget(effort, config.thinking_budget_tokens, ProviderKind::Anthropic).unwrap_or(6144).max(1024)
            } else {
                0
            };
            let effective = if thinking { max_tokens.max(budget + 1024) } else { max_tokens };
            body.insert("max_tokens".into(), json!(effective));
            if !system.trim().is_empty() {
                body.insert("system".into(), json!(system));
            }
            let sanitized = sanitize_anthropic_turns(&turns);
            body.insert("messages".into(), json!(sanitized.iter().map(|message| json!({"role": message.role, "content": message.content})).collect::<Vec<_>>()));
            match effort {
                ThinkingEffort::Off => {
                    body.insert("thinking".into(), json!({"type": "disabled"}));
                    if config.temperature_enabled {
                        body.insert("temperature".into(), json!(temperature));
                    }
                }
                ThinkingEffort::Low | ThinkingEffort::Medium | ThinkingEffort::High => {
                    body.insert("thinking".into(), json!({"type": "enabled", "budget_tokens": budget}));
                }
                ThinkingEffort::Default => {
                    if config.temperature_enabled {
                        body.insert("temperature".into(), json!(temperature));
                    }
                }
            }
        }
        ProviderKind::GoogleGemini => {
            if !system.trim().is_empty() {
                body.insert("systemInstruction".into(), json!({"parts": [{"text": system}]}));
            }
            body.insert("contents".into(), json!(turns.iter().map(|turn| json!({
                "role": if turn.role == "assistant" { "model" } else { "user" },
                "parts": [{"text": turn.content}]
            })).collect::<Vec<_>>()));
            let mut generation = Map::new();
            generation.insert("maxOutputTokens".into(), json!(max_tokens));
            if config.temperature_enabled {
                generation.insert("temperature".into(), json!(temperature));
            }
            if effort != ThinkingEffort::Default {
                let mut thinking = Map::new();
                match effort {
                    ThinkingEffort::Off => { thinking.insert("thinkingBudget".into(), json!(0)); }
                    ThinkingEffort::Low | ThinkingEffort::Medium | ThinkingEffort::High => {
                        if let Some(custom) = config.thinking_budget_tokens.filter(|value| *value > 0) {
                            thinking.insert("thinkingBudget".into(), json!(custom));
                        } else if config.selected_model.to_lowercase().contains("gemini-3") {
                            thinking.insert("thinkingLevel".into(), json!(effort.as_kotlin()));
                        } else {
                            thinking.insert("thinkingBudget".into(), json!(resolve_thinking_budget(effort, None, ProviderKind::GoogleGemini).unwrap_or(8192)));
                        }
                    }
                    ThinkingEffort::Default => {}
                }
                generation.insert("thinkingConfig".into(), Value::Object(thinking));
            }
            body.insert("generationConfig".into(), Value::Object(generation));
        }
    }
    Ok(Value::Object(body))
}

#[derive(Debug, Clone, PartialEq)]
pub enum StreamEvent {
    Delta(String),
    Usage { prompt_tokens: i64, completion_tokens: i64 },
    Done { finish_reason: Option<String> },
    Error(String),
}

#[derive(Debug, Default)]
pub struct AiStreamDecoder {
    pub kind: Option<ProviderKind>,
    pub finished: bool,
    pub has_text: bool,
    finish_reason: Option<String>,
    input: i64,
    output: i64,
}

impl AiStreamDecoder {
    pub fn new(kind: ProviderKind) -> Self {
        Self { kind: Some(kind), ..Self::default() }
    }

    pub fn decode(&mut self, payload: &str, event: &str) -> Vec<StreamEvent> {
        if self.finished {
            return Vec::new();
        }
        if payload == "[DONE]" {
            self.finished = true;
            return vec![StreamEvent::Done { finish_reason: self.finish_reason.clone() }];
        }
        let Ok(value) = serde_json::from_str::<Value>(payload) else {
            return Vec::new();
        };
        let Some(obj) = value.as_object() else { return Vec::new() };
        let mut events = Vec::new();
        if obj.get("error").and_then(Value::as_object).is_some() || str_field(obj, "type") == "error" {
            let err = obj.get("error").and_then(Value::as_object);
            let message = err.and_then(|item| non_empty(str_field(item, "message")))
                .or_else(|| non_empty(str_field(obj, "message")))
                .or_else(|| err.and_then(|item| non_empty(str_field(item, "type"))))
                .unwrap_or_else(|| "服务返回错误，请检查模型、密钥权限或请求参数".into());
            self.finished = true;
            return vec![StreamEvent::Error(message)];
        }
        let kind = self.kind.unwrap_or(ProviderKind::OpenaiCompatible);
        match kind {
            ProviderKind::OpenaiCompatible => {
                self.note_usage(obj.get("usage"), "prompt_tokens", "completion_tokens", &mut events);
                if let Some(choice) = obj.get("choices").and_then(Value::as_array).and_then(|items| items.first()).and_then(Value::as_object) {
                    self.delta(str_field(choice.get("delta").and_then(Value::as_object).unwrap_or(obj), "content"), &mut events);
                    let reason = str_field(choice, "finish_reason");
                    if !reason.is_empty() {
                        self.finish_reason = Some(reason);
                    }
                }
            }
            ProviderKind::OpenaiResponses => {
                let typed = str_field(obj, "type");
                let kind = if typed.is_empty() { event } else { typed.as_str() };
                match kind {
                    "response.output_text.delta" => self.delta(str_field(obj, "delta"), &mut events),
                    "response.completed" | "response.incomplete" => {
                        let response = obj.get("response").and_then(Value::as_object);
                        self.note_usage(response.and_then(|item| item.get("usage")), "input_tokens", "output_tokens", &mut events);
                        let reason = response.and_then(|item| item.get("incomplete_details")).and_then(Value::as_object).map(|item| str_field(item, "reason")).unwrap_or_default();
                        self.done(if reason.is_empty() { "stop".into() } else { reason }, &mut events);
                    }
                    "response.failed" | "error" => {
                        self.finished = true;
                        events.push(StreamEvent::Error("生成失败，请检查模型或稍后重试".into()));
                    }
                    _ => {}
                }
            }
            ProviderKind::Anthropic => {
                let typed = str_field(obj, "type");
                let kind = if typed.is_empty() { event } else { typed.as_str() };
                match kind {
                    "message_start" => {
                        let usage = obj.get("message").and_then(Value::as_object).and_then(|item| item.get("usage")).and_then(Value::as_object);
                        if let Some(usage) = usage {
                            let input = count(usage, "input_tokens") + count(usage, "cache_creation_input_tokens") + count(usage, "cache_read_input_tokens");
                            self.usage(input, count(usage, "output_tokens"), &mut events);
                        }
                    }
                    "content_block_delta" => {
                        if let Some(delta) = obj.get("delta").and_then(Value::as_object) {
                            if str_field(delta, "type") == "text_delta" {
                                self.delta(str_field(delta, "text"), &mut events);
                            }
                        }
                    }
                    "content_block_start" => {
                        if let Some(block) = obj.get("content_block").and_then(Value::as_object) {
                            if str_field(block, "type") == "text" {
                                self.delta(str_field(block, "text"), &mut events);
                            }
                        }
                    }
                    "message_delta" => {
                        if let Some(usage) = obj.get("usage").and_then(Value::as_object) {
                            self.usage(count(usage, "input_tokens"), count(usage, "output_tokens"), &mut events);
                        }
                        if let Some(delta) = obj.get("delta").and_then(Value::as_object) {
                            let reason = str_field(delta, "stop_reason");
                            if !reason.is_empty() {
                                self.finish_reason = Some(reason);
                            }
                        }
                    }
                    "message_stop" => self.done(self.finish_reason.clone().unwrap_or_default(), &mut events),
                    _ => {}
                }
            }
            ProviderKind::GoogleGemini => {
                if let Some(candidate) = obj.get("candidates").and_then(Value::as_array).and_then(|items| items.first()).and_then(Value::as_object) {
                    if let Some(parts) = candidate.get("content").and_then(Value::as_object).and_then(|item| item.get("parts")).and_then(Value::as_array) {
                        for part in parts {
                            let Some(part) = part.as_object() else { continue };
                            if str_field(part, "thought") != "true" {
                                self.delta(str_field(part, "text"), &mut events);
                            }
                        }
                    }
                    let reason = str_field(candidate, "finishReason");
                    if !reason.is_empty() {
                        self.finish_reason = Some(reason);
                    }
                }
                self.note_usage_gemini(obj.get("usageMetadata"), &mut events);
                let blocked = obj.get("promptFeedback").and_then(Value::as_object).map(|item| str_field(item, "blockReason")).unwrap_or_default();
                if !blocked.is_empty() {
                    self.finished = true;
                    events.push(StreamEvent::Error(format!("请求被模型拒绝：{blocked}")));
                } else if self.finish_reason.is_some() {
                    self.done(self.finish_reason.clone().unwrap_or_default(), &mut events);
                }
            }
        }
        events
    }

    fn delta(&mut self, text: String, events: &mut Vec<StreamEvent>) {
        if !text.is_empty() {
            self.has_text = true;
            events.push(StreamEvent::Delta(text));
        }
    }

    fn usage(&mut self, input: i64, output: i64, events: &mut Vec<StreamEvent>) {
        self.input = self.input.max(input);
        self.output = self.output.max(output);
        if self.input > 0 || self.output > 0 {
            events.push(StreamEvent::Usage { prompt_tokens: self.input, completion_tokens: self.output });
        }
    }

    fn note_usage(&mut self, usage: Option<&Value>, input_key: &str, output_key: &str, events: &mut Vec<StreamEvent>) {
        if let Some(usage) = usage.and_then(Value::as_object) {
            self.usage(count(usage, input_key), count(usage, output_key), events);
        }
    }

    fn note_usage_gemini(&mut self, usage: Option<&Value>, events: &mut Vec<StreamEvent>) {
        if let Some(usage) = usage.and_then(Value::as_object) {
            self.usage(count(usage, "promptTokenCount"), count(usage, "candidatesTokenCount") + count(usage, "thoughtsTokenCount"), events);
        }
    }

    fn done(&mut self, reason: String, events: &mut Vec<StreamEvent>) {
        self.finished = true;
        let reason = if reason.is_empty() { None } else { Some(reason) };
        events.push(StreamEvent::Done { finish_reason: reason });
    }
}

fn str_field(obj: &Map<String, Value>, key: &str) -> String {
    obj.get(key).and_then(Value::as_str).map(ToOwned::to_owned).or_else(|| obj.get(key).and_then(Value::as_i64).map(|value| value.to_string())).or_else(|| obj.get(key).and_then(Value::as_f64).map(|value| {
        if value.fract() == 0.0 { format!("{}", value as i64) } else { value.to_string() }
    })).or_else(|| obj.get(key).and_then(Value::as_bool).map(|value| value.to_string())).unwrap_or_default()
}

fn count(obj: &Map<String, Value>, key: &str) -> i64 {
    str_field(obj, key).parse().unwrap_or(0)
}

fn non_empty(value: String) -> Option<String> {
    if value.is_empty() { None } else { Some(value) }
}

#[derive(Debug, Default)]
pub struct SseFrameReader {
    data: Vec<String>,
    event: String,
}

impl SseFrameReader {
    pub fn line(&mut self, line: &str) -> Option<(String, String)> {
        let clean = line.trim_end_matches('\r');
        if clean.is_empty() {
            return self.flush();
        }
        if let Some(rest) = clean.strip_prefix("data:") {
            self.data.push(rest.strip_prefix(' ').unwrap_or(rest).to_string());
        }
        if let Some(rest) = clean.strip_prefix("event:") {
            self.event = rest.trim().to_string();
        }
        None
    }

    pub fn flush(&mut self) -> Option<(String, String)> {
        let result = if self.data.is_empty() { None } else { Some((self.data.join("\n"), self.event.clone())) };
        self.data.clear();
        self.event.clear();
        result
    }
}

pub fn migrate_provider(mut config: ProviderConfig) -> ProviderConfig {
    if config.config_version < 2 {
        if config.kind == ProviderKind::Anthropic {
            config.kind = ProviderKind::OpenaiCompatible;
        }
        config.config_version = 2;
        config.chat_token_field = "max_tokens".into();
    }
    config
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ModelCapability {
    pub base_url: String,
    pub model: String,
    pub protocol: ProviderKind,
    pub output: Option<i32>,
    pub context: Option<i32>,
    pub source: String,
}

impl ModelCapability {
    pub fn matches(&self, config: &ProviderConfig) -> bool {
        self.base_url == config.base_url.trim().trim_end_matches('/')
            && self.model == config.selected_model
            && self.protocol == config.kind
    }
}

pub fn parse_model_metadata(config: &ProviderConfig, obj: &Value) -> ModelCapability {
    let map = obj.as_object();
    ModelCapability {
        base_url: config.base_url.trim().trim_end_matches('/').to_string(),
        model: config.selected_model.clone(),
        protocol: config.kind,
        output: map.and_then(|obj| positive(obj, &["outputTokenLimit", "max_tokens", "max_output_tokens", "max_output_token_limit"])),
        context: map.and_then(|obj| positive(obj, &["inputTokenLimit", "max_input_tokens", "context_window", "context_length"])),
        source: "接口返回".into(),
    }
}

fn positive(obj: &Map<String, Value>, keys: &[&str]) -> Option<i32> {
    keys.iter().find_map(|key| {
        let raw = str_field(obj, key);
        if raw.is_empty() || raw == "null" { return None; }
        raw.parse::<i32>().ok().filter(|value| *value > 0)
    })
}

pub fn builtin_capability(config: &ProviderConfig) -> Option<ModelCapability> {
    let host = split_http_url(config.base_url.trim()).ok()?.host;
    let pair = if host == "api.openai.com" && matches!(config.kind, ProviderKind::OpenaiCompatible | ProviderKind::OpenaiResponses) {
        match config.selected_model.as_str() {
            "gpt-4o-mini" | "gpt-4o-mini-2024-07-18" => Some((Some(128_000), Some(16_384))),
            "gpt-4.1" | "gpt-4.1-2025-04-14" => Some((Some(1_047_576), Some(32_768))),
            "gpt-6-sol" | "gpt-6.1-sol" => Some((Some(1_050_000), Some(128_000))),
            _ => None,
        }
    } else if host == "api.deepseek.com" && config.kind != ProviderKind::GoogleGemini && matches!(config.selected_model.as_str(), "deepseek-flash" | "deepseek-v4-pro") {
        Some((None, Some(393_216)))
    } else if host == "api.anthropic.com" && config.kind == ProviderKind::Anthropic {
        let output = if config.selected_model.starts_with("claude-3-7-sonnet")
            || config.selected_model.starts_with("claude-3-5-sonnet")
            || config.selected_model.starts_with("claude-3-5-haiku")
        {
            8192
        } else {
            4096
        };
        Some((Some(200_000), Some(output)))
    } else {
        None
    }?;
    Some(ModelCapability {
        base_url: config.base_url.trim().trim_end_matches('/').to_string(),
        model: config.selected_model.clone(),
        protocol: config.kind,
        output: pair.1,
        context: pair.0,
        source: "内置官方资料 · 2026-10-16".into(),
    })
}

pub fn resolve_route(scene: TaskScene, route: &ModelRoute, providers: &[ProviderConfig], fallback: Option<&ModelRoute>) -> Option<(ProviderConfig, String)> {
    let enabled: Vec<_> = providers.iter().filter(|provider| provider.enabled).cloned().collect();
    if matches!(scene, TaskScene::Embedding | TaskScene::Tts) {
        let provider = enabled.into_iter().find(|provider| Some(provider.id.as_str()) == route.provider_id.as_deref())?;
        let model = route.model.trim();
        if model.is_empty() { return None; }
        return Some((provider, model.to_string()));
    }
    if let Some(provider) = enabled.iter().find(|provider| Some(provider.id.as_str()) == route.provider_id.as_deref()) {
        let model = if route.model.is_empty() { provider.selected_model.clone() } else { route.model.clone() };
        return Some((provider.clone(), model));
    }
    if scene == TaskScene::Outline {
        if let Some(fallback) = fallback {
            if let Some(provider) = enabled.iter().find(|provider| Some(provider.id.as_str()) == fallback.provider_id.as_deref()) {
                let model = if fallback.model.is_empty() { provider.selected_model.clone() } else { fallback.model.clone() };
                return Some((provider.clone(), model));
            }
        }
    }
    let provider = enabled.into_iter().next()?;
    let model = if route.model.is_empty() { provider.selected_model.clone() } else { route.model.clone() };
    Some((provider, model))
}

pub fn embedding_endpoint(config: &ProviderConfig, model: &str) -> Result<String, ProtocolError> {
    let base = normalize_base(config)?;
    match config.kind {
        ProviderKind::GoogleGemini => Ok(format!("{base}/models/{}:batchEmbedContents", encode_path(model.trim_start_matches("models/")))),
        ProviderKind::OpenaiCompatible | ProviderKind::OpenaiResponses => Ok(format!("{base}/embeddings")),
        ProviderKind::Anthropic => Err(ProtocolError::Message("Anthropic Messages 协议不支持向量接口，请选择 OpenAI 兼容或 Gemini 服务商".into())),
    }
}

pub fn embedding_body(config: &ProviderConfig, model: &str, texts: &[String]) -> Value {
    match config.kind {
        ProviderKind::GoogleGemini => {
            let clean = format!("models/{}", model.trim_start_matches("models/"));
            json!({
                "requests": texts.iter().map(|text| json!({
                    "model": clean,
                    "content": {"parts": [{"text": text}]}
                })).collect::<Vec<_>>()
            })
        }
        ProviderKind::OpenaiCompatible | ProviderKind::OpenaiResponses => json!({
            "model": model,
            "input": texts,
        }),
        ProviderKind::Anthropic => json!({}),
    }
}

pub fn parse_embedding_response(kind: ProviderKind, root: &Value, expected: usize) -> Vec<Vec<f32>> {
    match kind {
        ProviderKind::GoogleGemini => root.get("embeddings").and_then(Value::as_array).map(|items| {
            items.iter().map(|item| numbers(item.get("values"))).collect()
        }).unwrap_or_default(),
        ProviderKind::OpenaiCompatible | ProviderKind::OpenaiResponses => {
            let mut pairs = Vec::new();
            if let Some(data) = root.get("data").and_then(Value::as_array) {
                for (fallback, item) in data.iter().enumerate() {
                    let index = item.get("index").and_then(Value::as_i64).unwrap_or(fallback as i64) as usize;
                    pairs.push((index, numbers(item.get("embedding"))));
                }
            }
            pairs.sort_by_key(|(index, _)| *index);
            pairs.into_iter().take(expected).map(|(_, vector)| vector).collect()
        }
        ProviderKind::Anthropic => Vec::new(),
    }
}

fn numbers(value: Option<&Value>) -> Vec<f32> {
    value.and_then(Value::as_array).map(|items| items.iter().map(|item| item.as_f64().unwrap_or(0.0) as f32).collect()).unwrap_or_default()
}

pub fn encode_path(value: &str) -> String {
    let mut out = String::new();
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b'~') {
            out.push(byte as char);
        } else {
            out.push_str(&format!("%{byte:02X}"));
        }
    }
    out
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Sanitized { Visible, Thinking }

pub fn strip_thinking_blocks(raw: &str) -> (String, bool) {
    if raw.is_empty() {
        return (String::new(), false);
    }
    // The `regex` crate has no backreferences, so closed `<think>` / `<thought>`
    // pairs are scanned directly. Behavior matches ContinuationTextSanitizer.
    let cleaned = strip_closed_think(raw);
    let (cleaned, has_unclosed) = strip_unclosed_think(&cleaned);
    let trimmed = if raw.len() != cleaned.len() {
        cleaned.trim_start_matches(['\r', '\n']).to_string()
    } else {
        cleaned
    };
    (trimmed, has_unclosed)
}

fn strip_closed_think(raw: &str) -> String {
    let mut out = String::new();
    let mut cursor = 0usize;
    while let Some((start, end)) = next_closed_think(raw, cursor) {
        out.push_str(&raw[cursor..start]);
        cursor = end;
    }
    out.push_str(&raw[cursor..]);
    out
}

fn next_closed_think(text: &str, from: usize) -> Option<(usize, usize)> {
    let bytes = text.as_bytes();
    let mut index = from;
    while index < bytes.len() {
        if bytes[index] == b'<' {
            if let Some((tag, content_at)) = read_think_open(text, index) {
                if let Some(close_end) = find_think_close(text, content_at, tag) {
                    let mut start = index;
                    while start > from && matches!(bytes[start - 1], b' ' | b'\t') {
                        start -= 1;
                    }
                    return Some((start, skip_think_tail(text, close_end)));
                }
            }
        }
        index += 1;
    }
    None
}

fn strip_unclosed_think(text: &str) -> (String, bool) {
    let bytes = text.as_bytes();
    let mut index = 0usize;
    while index < bytes.len() {
        if bytes[index] == b'<' {
            if read_think_open(text, index).is_some() {
                let mut start = index;
                while start > 0 && matches!(bytes[start - 1], b' ' | b'\t') {
                    start -= 1;
                }
                return (text[..start].to_string(), true);
            }
        }
        index += 1;
    }
    (text.to_string(), false)
}

fn read_think_open(text: &str, lt: usize) -> Option<(&'static str, usize)> {
    let rest = text.get(lt + 1..)?;
    let tag = if rest.len() >= 5 && rest.as_bytes()[..5].eq_ignore_ascii_case(b"think") {
        "think"
    } else if rest.len() >= 7 && rest.as_bytes()[..7].eq_ignore_ascii_case(b"thought") {
        "thought"
    } else {
        return None;
    };
    let after = tag.len();
    if rest.as_bytes().get(after).is_some_and(|byte| byte.is_ascii_alphanumeric() || *byte == b'_') {
        return None;
    }
    let mut end = after;
    let bytes = rest.as_bytes();
    while end < bytes.len() && bytes[end] != b'>' {
        end += 1;
    }
    if end >= bytes.len() {
        return None;
    }
    Some((tag, lt + 1 + end + 1))
}

fn find_think_close(text: &str, from: usize, tag: &str) -> Option<usize> {
    let needle = format!("</{tag}>");
    let haystack = text.get(from..)?.to_ascii_lowercase();
    haystack.find(&needle).map(|pos| from + pos + needle.len())
}

fn skip_think_tail(text: &str, mut index: usize) -> usize {
    let bytes = text.as_bytes();
    while index < bytes.len() && matches!(bytes[index], b' ' | b'\t') {
        index += 1;
    }
    loop {
        if index < bytes.len() && bytes[index] == b'\n' {
            index += 1;
            continue;
        }
        if index + 1 < bytes.len() && bytes[index] == b'\r' && bytes[index + 1] == b'\n' {
            index += 2;
            continue;
        }
        break;
    }
    index
}

pub fn clean_leading_chapter_noise(text: &str) -> String {
    if text.trim().is_empty() {
        return text.to_string();
    }
    let trimmed = text.trim_start_matches(['\r', '\n', ' ', '\t']);
    let (first, rest) = match trimmed.split_once('\n') {
        Some((first, rest)) => (first.trim().trim_end_matches('\r'), Some(rest)),
        None => (trimmed.trim().trim_end_matches('\r'), None),
    };
    if !is_chapter_header_noise(first) {
        return text.to_string();
    }
    let Some(rest) = rest else { return String::new() };
    let mut rest = rest.trim_start_matches(['\r', '\n']);
    let second = rest.split_once('\n').map(|(line, _)| line).unwrap_or(rest).trim().trim_end_matches('\r');
    if regex::Regex::new(r"^[-*=]{3,}$").unwrap().is_match(second) {
        rest = rest.split_once('\n').map(|(_, after)| after.trim_start_matches(['\r', '\n'])).unwrap_or("");
    }
    rest.to_string()
}

fn is_chapter_header_noise(line: &str) -> bool {
    if line.trim().is_empty() || line.chars().count() > 60 {
        return false;
    }
    if let Some(body) = regex::Regex::new(r"^#{1,6}\s+").unwrap().find(line).map(|matched| line[matched.end()..].trim()) {
        return !body.is_empty() && !body.contains('。');
    }
    let unwrapped = unwrap_decorations(line);
    let was_wrapped = unwrapped != line;
    if unwrapped.chars().count() > 42 || unwrapped.contains('。') {
        return false;
    }
    let chapter = regex::Regex::new(r"^(?:第\s*[零一二三四五六七八九十百千万两〇0-9]+\s*[章节回卷话幕集](?:$|\s.*|[:：·\-—|].*)|(?i)chapter\s*\d+(?:$|\s.*|[:：.\-—|].*)|(?:章节)?标题\s*[:：].*)$").unwrap();
    if chapter.is_match(&unwrapped) {
        return true;
    }
    was_wrapped && line.starts_with('【') && line.ends_with('】') && unwrapped.chars().count() <= 24
}

fn unwrap_decorations(line: &str) -> String {
    let mut current = line.trim().to_string();
    for _ in 0..3 {
        let chars: Vec<char> = current.chars().collect();
        let next = if current.starts_with("**") && current.ends_with("**") && chars.len() > 4 {
            current[2..current.len() - 2].trim().to_string()
        } else if current.starts_with("__") && current.ends_with("__") && chars.len() > 4 {
            current[2..current.len() - 2].trim().to_string()
        } else if current.starts_with('【') && current.ends_with('】') && chars.len() > 2 {
            current.chars().skip(1).take(chars.len() - 2).collect::<String>().trim().to_string()
        } else if current.starts_with('[') && current.ends_with(']') && chars.len() > 2 {
            current[1..current.len() - 1].trim().to_string()
        } else if current.starts_with('《') && current.ends_with('》') && chars.len() > 2 {
            current.chars().skip(1).take(chars.len() - 2).collect::<String>().trim().to_string()
        } else {
            current.clone()
        };
        if next == current {
            break;
        }
        current = next;
    }
    current
}

pub fn default_tts_voice(config: &ProviderConfig) -> &'static str {
    if config.kind == ProviderKind::GoogleGemini {
        "Kore"
    } else if is_deepseek(config) {
        "stella"
    } else {
        "alloy"
    }
}

pub fn is_deepseek(config: &ProviderConfig) -> bool {
    config.preset_id.eq_ignore_ascii_case("deepseek")
        || split_http_url(config.base_url.trim()).ok().is_some_and(|parts| parts.host.to_lowercase().contains("deepseek"))
}

pub fn openai_speech_body(model: &str, text: &str, voice: &str) -> Value {
    json!({"model": model, "input": text, "voice": voice, "response_format": "mp3", "speed": 1.0})
}

pub fn openai_speech_endpoint(config: &ProviderConfig) -> Result<String, ProtocolError> {
    Ok(format!("{}/audio/speech", normalize_base(config)?))
}

pub fn deepseek_tts_endpoint(config: &ProviderConfig) -> Result<String, ProtocolError> {
    let mut base = normalize_base(config)?;
    if !base.ends_with("/v1") {
        base.push_str("/v1");
    }
    Ok(format!("{base}/tools/tts"))
}

pub fn deepseek_tts_body(text: &str, voice_id: &str) -> Value {
    json!({"text": text, "voice_id": voice_id, "format": "pcm", "filter_markdown": true})
}

pub fn gemini_tts_body(text: &str, voice: &str) -> Value {
    json!({
        "contents": [{"role": "user", "parts": [{"text": text}]}],
        "generationConfig": {
            "responseModalities": ["AUDIO"],
            "speechConfig": {"voiceConfig": {"prebuiltVoiceConfig": {"voiceName": voice}}}
        }
    })
}

pub const DEEPSEEK_TTS_VIRTUAL_MODEL: &str = "deepseek-tts";

#[derive(Debug, Clone)]
pub struct ProviderPreset {
    pub id: &'static str,
    pub name: &'static str,
    pub base_url: &'static str,
    pub kind: ProviderKind,
}

pub fn provider_presets() -> &'static [ProviderPreset] {
    &[
        ProviderPreset { id: "deepseek", name: "DeepSeek", base_url: "https://api.deepseek.com/v1", kind: ProviderKind::OpenaiCompatible },
        ProviderPreset { id: "anthropic", name: "Anthropic", base_url: "https://api.anthropic.com/v1", kind: ProviderKind::Anthropic },
        ProviderPreset { id: "openai", name: "OpenAI", base_url: "https://api.openai.com/v1", kind: ProviderKind::OpenaiResponses },
        ProviderPreset { id: "google", name: "Google", base_url: "https://generativelanguage.googleapis.com/v1beta", kind: ProviderKind::GoogleGemini },
        ProviderPreset { id: "moonshot", name: "月之暗面（Moonshot）", base_url: "https://api.moonshot.cn/v1", kind: ProviderKind::OpenaiCompatible },
        ProviderPreset { id: "xai", name: "xAI", base_url: "https://api.x.ai/v1", kind: ProviderKind::OpenaiResponses },
        ProviderPreset { id: "custom", name: "自定义 / 本地服务", base_url: "", kind: ProviderKind::OpenaiCompatible },
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    fn messages() -> Vec<ChatMessage> {
        vec![
            ChatMessage { role: "system".into(), content: "系统指令".into() },
            ChatMessage { role: "user".into(), content: "问题".into() },
            ChatMessage { role: "assistant".into(), content: "前文".into() },
            ChatMessage { role: "user".into(), content: "续写".into() },
        ]
    }

    #[test]
    fn four_protocols_keep_native_shapes_and_hide_keys() {
        let chat = request_body(&ProviderConfig::basic(ProviderKind::OpenaiCompatible, "https://example.test/v1", "test-model"), &messages(), 1234, 0.7).unwrap();
        assert_eq!(chat["max_tokens"], 1234);
        assert!(chat.get("temperature").is_none());
        assert_eq!(chat["messages"].as_array().unwrap().len(), 4);
        let official = request_body(&ProviderConfig::basic(ProviderKind::OpenaiCompatible, "https://api.openai.com/v1", "test-model"), &messages(), 1234, 0.7).unwrap();
        assert!(official.get("max_completion_tokens").is_some());
        assert!(official.get("max_tokens").is_none());
        let responses = request_body(&ProviderConfig::basic(ProviderKind::OpenaiResponses, "https://example.test/v1", "test-model"), &messages(), 2000, 0.7).unwrap();
        assert_eq!(responses["max_output_tokens"], 2000);
        assert_eq!(responses["store"], false);
        assert!(responses.get("messages").is_none());
        let anthropic = request_body(&ProviderConfig::basic(ProviderKind::Anthropic, "https://example.test/v1", "test-model"), &messages(), 3000, 0.7).unwrap();
        assert_eq!(anthropic["system"], "系统指令");
        assert_eq!(anthropic["messages"].as_array().unwrap().len(), 3);
        let google = request_body(&ProviderConfig::basic(ProviderKind::GoogleGemini, "https://example.test/v1beta", "test-model"), &messages(), 4000, 0.7).unwrap();
        assert_eq!(google["contents"][1]["role"], "model");
        assert_eq!(google["generationConfig"]["maxOutputTokens"], 4000);
        assert!(google.get("systemInstruction").is_some());
        assert!(google.get("stream").is_none());

        let anthropic_cfg = ProviderConfig::basic(ProviderKind::Anthropic, "https://api.anthropic.com", "claude");
        assert_eq!(endpoint(&anthropic_cfg).unwrap(), "https://api.anthropic.com/v1/messages");
        assert_eq!(headers(&anthropic_cfg).unwrap().get("x-api-key").map(String::as_str), Some("test-key"));
        assert!(headers(&anthropic_cfg).unwrap().get("Authorization").is_none());
        let mut google_cfg = ProviderConfig::basic(ProviderKind::GoogleGemini, "https://generativelanguage.googleapis.com/v1beta", "models/gemini-test");
        google_cfg.api_key = "test-key".into();
        let url = endpoint(&google_cfg).unwrap();
        assert!(url.ends_with("/models/gemini-test:streamGenerateContent?alt=sse"));
        assert!(!url.contains("test-key"));
        assert_eq!(headers(&google_cfg).unwrap().get("x-goog-api-key").map(String::as_str), Some("test-key"));
        let relay = ProviderConfig::basic(ProviderKind::Anthropic, "https://relay.test/anthropic", "claude");
        assert_eq!(endpoint(&relay).unwrap(), "https://relay.test/anthropic/v1/messages");
    }

    #[test]
    fn legacy_anthropic_config_stays_on_chat_completions() {
        let mut old = ProviderConfig::basic(ProviderKind::Anthropic, "https://relay.test/v1", "claude-test");
        old.config_version = 1;
        old.max_tokens = 6000;
        let migrated = migrate_provider(old);
        assert_eq!(migrated.kind, ProviderKind::OpenaiCompatible);
        assert_eq!(migrated.chat_token_field, "max_tokens");
        let current = migrate_provider(ProviderConfig::basic(ProviderKind::Anthropic, "https://example.test/v1", "claude"));
        assert_eq!(current.kind, ProviderKind::Anthropic);
    }

    #[test]
    fn metadata_and_builtin_limits() {
        let config = ProviderConfig::basic(ProviderKind::Anthropic, "https://example.test/v1", "test-model");
        let invalid = parse_model_metadata(&config, &json!({"max_tokens": 0, "max_input_tokens": null}));
        assert!(invalid.output.is_none() && invalid.context.is_none());
        let valid = parse_model_metadata(&config, &json!({"max_tokens": 64000, "max_input_tokens": 200000}));
        assert_eq!(valid.output, Some(64000));
        assert!(valid.matches(&config));
        let mut other = config.clone();
        other.selected_model = "other".into();
        assert!(!valid.matches(&other));
        let google = parse_model_metadata(&ProviderConfig::basic(ProviderKind::GoogleGemini, "https://example.test/v1beta", "gemini"), &json!({"inputTokenLimit": 1000000, "outputTokenLimit": 8192}));
        assert_eq!(google.output, Some(8192));
        let official = ProviderConfig::basic(ProviderKind::OpenaiResponses, "https://api.openai.com/v1", "gpt-4.1");
        assert_eq!(builtin_capability(&official).unwrap().output, Some(32768));
        let relay = ProviderConfig::basic(ProviderKind::OpenaiResponses, "https://relay.test/v1", "gpt-4.1");
        assert!(builtin_capability(&relay).is_none());
    }

    #[test]
    fn sse_decoder_and_thinking_strip() {
        let mut decoder = AiStreamDecoder::new(ProviderKind::OpenaiCompatible);
        let mut reader = SseFrameReader::default();
        assert!(reader.line("event: message").is_none());
        assert!(reader.line("data: {\"choices\":[{\"delta\":{\"content\":\"你\"}}]}").is_none());
        let (payload, _) = reader.line("").unwrap();
        let events = decoder.decode(&payload, "");
        assert!(matches!(&events[0], StreamEvent::Delta(text) if text == "你"));
        let (visible, thinking) = strip_thinking_blocks("<think>秘密</think>\n正文");
        assert_eq!(visible, "正文");
        assert!(!thinking);
        let (hidden, thinking) = strip_thinking_blocks("正文<think>还在想");
        assert_eq!(hidden, "正文");
        assert!(thinking);
        assert_eq!(clean_leading_chapter_noise("# 第三章 夜航\n正文"), "正文");
    }

    #[test]
    fn embedding_orders_openai_and_rejects_anthropic() {
        let parsed = parse_embedding_response(ProviderKind::OpenaiCompatible, &json!({"data": [{"index": 1, "embedding": [0.1, 0.9]}, {"index": 0, "embedding": [0.8, 0.2]}]}), 2);
        assert!((parsed[0][0] - 0.8).abs() < 0.0001);
        assert!((parsed[1][1] - 0.9).abs() < 0.0001);
        let gemini = parse_embedding_response(ProviderKind::GoogleGemini, &json!({"embeddings": [{"values": [0.5, 0.6, 0.7]}]}), 1);
        assert_eq!(gemini[0].len(), 3);
        let config = ProviderConfig::basic(ProviderKind::Anthropic, "https://api.anthropic.com/v1", "claude");
        assert!(embedding_endpoint(&config, "any").is_err());
        let openai = ProviderConfig::basic(ProviderKind::OpenaiCompatible, "https://example.test/v1", "embed");
        assert_eq!(embedding_endpoint(&openai, "text-embedding-3-small").unwrap(), "https://example.test/v1/embeddings");
        let chat = ProviderConfig::basic(ProviderKind::OpenaiCompatible, "https://api.openai.com/v1", "gpt-4o");
        assert!(resolve_route(TaskScene::Tts, &ModelRoute::default(), &[chat.clone()], None).is_none());
        let routed = resolve_route(TaskScene::Tts, &ModelRoute { provider_id: Some(chat.id.clone()), model: "tts-1".into() }, &[chat.clone()], None).unwrap();
        assert_eq!(routed.1, "tts-1");
        assert_eq!(openai_speech_body("tts-1", "你好", "alloy")["response_format"], "mp3");
    }

    #[test]
    fn keys_never_appear_in_urls() {
        let mut config = ProviderConfig::basic(ProviderKind::OpenaiCompatible, "https://api.openai.com/v1", "gpt-4.1");
        config.api_key = "sk-live-should-stay-header".into();
        let url = endpoint(&config).unwrap();
        assert!(!url.contains("sk-live"));
        assert!(headers(&config).unwrap()["Authorization"].contains("sk-live-should-stay-header"));
        assert!(normalize_base(&ProviderConfig::basic(ProviderKind::OpenaiCompatible, "https://user:pass@example.com/v1", "m")).is_err());
    }
}
