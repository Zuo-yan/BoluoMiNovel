//! Dual-layer outline beats. The parser accepts the checkbox, numbered,
//! Markdown, and bold multi-chapter forms the Kotlin codec already stores.

use std::collections::BTreeSet;

use regex::Regex;
use std::sync::LazyLock;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OutlineBeat {
    pub index: usize,
    pub display_number: i32,
    pub chapter_title: String,
    pub summary: String,
    pub hook: String,
    pub is_completed: bool,
}

impl OutlineBeat {
    pub fn to_continuation_instruction(&self) -> String {
        let mut lines = Vec::new();
        if !self.chapter_title.trim().is_empty() {
            lines.push(format!("本章目标：《{}》", self.chapter_title.trim()));
        }
        if !self.summary.trim().is_empty() {
            lines.push(format!("剧情推进：{}", self.summary.trim()));
        }
        if !self.hook.trim().is_empty() {
            lines.push(format!("章末钩子：{}", self.hook.trim()));
        }
        lines.join("\n")
    }
}

#[derive(Debug, Clone)]
struct Draft {
    display_number: Option<i32>,
    raw: String,
    is_heading: bool,
    explicit_completed: bool,
    explicit_title: String,
    summary: Vec<String>,
    hook: Vec<String>,
}

pub fn parse_beats(plan: &str, existing_titles: &[&str]) -> Vec<OutlineBeat> {
    if plan.trim().is_empty() {
        return Vec::new();
    }
    let completed: BTreeSet<String> = existing_titles.iter().map(|title| normalize_title_key(title)).filter(|key| !key.is_empty()).collect();
    let lines = expand_lines(plan);
    let mut drafts = Vec::new();
    let mut current: Option<Draft> = None;
    let mut saw_blank = false;
    let flush = |current: &mut Option<Draft>, drafts: &mut Vec<Draft>, saw_blank: &mut bool| {
        if let Some(draft) = current.take() {
            drafts.push(draft);
        }
        *saw_blank = false;
    };
    for raw_line in lines {
        let trimmed = raw_line.trim();
        if trimmed.is_empty() {
            if current.is_some() {
                saw_blank = true;
            }
            continue;
        }
        if let Some(caps) = checkbox().captures(trimmed) {
            flush(&mut current, &mut drafts, &mut saw_blank);
            let marker = caps.get(1).unwrap().as_str().chars().next().unwrap_or(' ');
            current = Some(parse_single(caps.get(2).unwrap().as_str().trim(), matches!(marker, 'x' | 'X' | '✓' | '√' | '✔'), false, None));
            saw_blank = false;
            continue;
        }
        if let Some(caps) = heading().captures(trimmed) {
            let body = caps.get(1).unwrap().as_str().trim();
            flush(&mut current, &mut drafts, &mut saw_blank);
            if is_section_wrapper(body) {
                continue;
            }
            current = Some(parse_single(body, false, true, None));
            saw_blank = false;
            continue;
        }
        if is_section_wrapper(trimmed) {
            flush(&mut current, &mut drafts, &mut saw_blank);
            continue;
        }
        if let Some(caps) = bold_line().captures(trimmed) {
            let bold_head = caps.get(1).unwrap().as_str().trim();
            let bold_rest = caps.get(2).unwrap().as_str().trim();
            let bold_key = strip_quotes(bold_head).trim_end_matches([':', '：']).to_string();
            let is_prop = ["核心剧情", "剧情", "内容", "概要", "简介", "章末钩子", "钩子", "悬念", "伏笔"].contains(&bold_key.as_str());
            let looks_like_chapter = chinese_step().is_match(bold_head) || numbered().is_match(bold_head) || bold_head.starts_with('《') || (!bold_rest.is_empty() && bold_head.chars().count() <= 32);
            if !is_prop && looks_like_chapter {
                flush(&mut current, &mut drafts, &mut saw_blank);
                let preset = chinese_step().captures(bold_head).and_then(|caps| parse_number(caps.get(1).map(|m| m.as_str()).unwrap_or("")))
                    .or_else(|| numbered().captures(bold_head).and_then(|caps| caps.get(1).unwrap().as_str().parse().ok()));
                let mut draft = Draft {
                    display_number: preset,
                    raw: bold_head.to_string(),
                    is_heading: false,
                    explicit_completed: false,
                    explicit_title: clean_title(&strip_prefixes(bold_head)),
                    summary: Vec::new(),
                    hook: Vec::new(),
                };
                push_segments(&mut draft, bold_rest);
                current = Some(draft);
                saw_blank = false;
                continue;
            }
        }
        let bullet = bullet_line().captures(trimmed);
        let candidate = bullet.as_ref().map(|caps| caps.get(1).unwrap().as_str().trim()).unwrap_or(trimmed);
        if let Some(active) = current.as_mut() {
            if let Some(summary) = summary_prop().captures(candidate) {
                active.summary.push(summary.get(1).unwrap().as_str().trim().to_string());
                saw_blank = false;
                continue;
            }
            if let Some(hook) = hook_prop().captures(candidate) {
                active.hook.push(hook.get(1).unwrap().as_str().trim().to_string());
                saw_blank = false;
                continue;
            }
        }
        if let Some(caps) = numbered().captures(trimmed) {
            flush(&mut current, &mut drafts, &mut saw_blank);
            let number = caps.get(1).unwrap().as_str().parse().ok();
            current = Some(parse_single(caps.get(2).unwrap().as_str().trim(), false, false, number));
            saw_blank = false;
            continue;
        }
        if let Some(caps) = chinese_step().captures(trimmed) {
            flush(&mut current, &mut drafts, &mut saw_blank);
            let number = parse_number(caps.get(1).map(|item| item.as_str()).unwrap_or(""));
            current = Some(parse_single(caps.get(3).unwrap().as_str().trim(), false, false, number));
            saw_blank = false;
            continue;
        }
        if let Some(caps) = bullet {
            let body = caps.get(1).unwrap().as_str().trim();
            let needs_body = current.as_ref().is_some_and(|active| {
                (active.is_heading || active.summary.is_empty()) && !body.starts_with('《') && !body.contains('|') && !body.contains('｜')
            });
            if needs_body {
                current.as_mut().unwrap().summary.push(body.to_string());
                saw_blank = false;
            } else {
                flush(&mut current, &mut drafts, &mut saw_blank);
                current = Some(parse_single(body, false, false, None));
                saw_blank = false;
            }
            continue;
        }
        let absorb = current.as_ref().is_some_and(|active| !saw_blank && (active.is_heading || active.summary.is_empty()));
        if absorb {
            current.as_mut().unwrap().summary.push(trimmed.to_string());
        } else {
            flush(&mut current, &mut drafts, &mut saw_blank);
            current = Some(parse_single(trimmed, false, false, None));
            saw_blank = false;
        }
    }
    flush(&mut current, &mut drafts, &mut saw_blank);
    drafts.into_iter().enumerate().filter_map(|(index, draft)| finalize(draft, index, &completed)).enumerate().map(|(index, mut beat)| {
        beat.index = index;
        beat
    }).collect()
}

pub fn format_beats(beats: &[OutlineBeat]) -> String {
    beats.iter().enumerate().map(|(index, beat)| {
        let check = if beat.is_completed { "✓" } else { " " };
        let title = {
            let clean = clean_title(&beat.chapter_title);
            if clean.is_empty() { format!("第{}章", index + 1) } else { clean }
        };
        let summary = if beat.summary.trim().is_empty() { title.clone() } else { beat.summary.trim().to_string() };
        let hook = if beat.hook.trim().is_empty() { String::new() } else { format!(" | 章末钩子：{}", beat.hook.trim()) };
        format!("- [{check}] {}. 《{title}》 | 核心剧情：{summary}{hook}", index + 1)
    }).collect::<Vec<_>>().join("\n")
}

pub fn mark_beat_completed(plan: &str, beat_index: usize, completed: bool) -> String {
    let mut beats = parse_beats(plan, &[]);
    if beats.is_empty() || beat_index >= beats.len() {
        return plan.to_string();
    }
    beats[beat_index].is_completed = completed;
    format_beats(&beats)
}

pub fn append_beats(existing: &str, additional: &str) -> String {
    let existing_beats = parse_beats(existing, &[]);
    let incoming = parse_beats(additional, &[]);
    if existing_beats.is_empty() { return format_beats(&incoming); }
    if incoming.is_empty() { return format_beats(&existing_beats); }
    let mut merged = Vec::new();
    let mut keys = std::collections::HashMap::<String, usize>::new();
    for beat in existing_beats {
        let key = normalize_title_key(&beat.chapter_title);
        if !key.is_empty() && keys.contains_key(&key) { continue; }
        if !key.is_empty() { keys.insert(key, merged.len()); }
        merged.push(beat);
    }
    for beat in incoming {
        let key = normalize_title_key(&beat.chapter_title);
        if let Some(index) = (!key.is_empty()).then(|| keys.get(&key).copied()).flatten() {
            if merged[index].summary.is_empty() { merged[index].summary = beat.summary; }
            if merged[index].hook.is_empty() { merged[index].hook = beat.hook; }
        } else {
            if !key.is_empty() { keys.insert(key, merged.len()); }
            merged.push(beat);
        }
    }
    for (index, beat) in merged.iter_mut().enumerate() {
        beat.index = index;
        beat.display_number = (index + 1) as i32;
    }
    format_beats(&merged)
}

pub fn parse_title_suggestions(raw: &str) -> Vec<String> {
    if raw.trim().is_empty() { return Vec::new(); }
    let from_block = extract_titles_block(raw).is_some();
    let block = extract_titles_block(raw).unwrap_or_else(|| raw.to_string());
    let mut titles = Vec::new();
    for line in block.lines() {
        let line = line.trim();
        if line.is_empty() || line.starts_with("[[") || line.starts_with("```") { continue; }
        let cleaned = clean_title(&regex::Regex::new(r"^\d+\s*[.、)）]\s*").unwrap().replace(line.trim_start_matches("- ").trim_start_matches("* ").trim_start_matches("• "), "").to_string());
        if cleaned.is_empty() { continue; }
        if !from_block && !(2..=28).contains(&cleaned.chars().count()) { continue; }
        if !from_block && (cleaned.ends_with('：') || cleaned.ends_with(':')) { continue; }
        if !titles.contains(&cleaned) { titles.push(cleaned); }
        if titles.len() == 6 { break; }
    }
    titles
}

pub fn derive_fallback_titles(draft: &str, beat: Option<&OutlineBeat>, parent: Option<&str>) -> Vec<String> {
    let mut candidates = Vec::new();
    let mut seen = BTreeSet::new();
    let add = |raw: &str, candidates: &mut Vec<String>, seen: &mut BTreeSet<String>| {
        let cleaned = clean_title(raw);
        if !(2..=20).contains(&cleaned.chars().count()) { return; }
        let key = normalize_title_key(&cleaned);
        if key.is_empty() || !seen.insert(key) { return; }
        candidates.push(cleaned);
    };
    if let Some(beat) = beat {
        if !beat.chapter_title.is_empty() { add(&beat.chapter_title, &mut candidates, &mut seen); }
    }
    let clauses: Vec<String> = regex::Regex::new(r"[。！？!?；;\n]+").unwrap().split(draft).map(|item| item.trim().to_string()).filter(|item| item.chars().count() >= 4).collect();
    let narrative: Vec<_> = clauses.iter().filter(|item| !item.starts_with('“') && !item.starts_with('"') && !item.starts_with('「')).collect();
    let source: Vec<&String> = if narrative.is_empty() { clauses.iter().collect() } else { narrative };
    let mut sampled = Vec::new();
    if let Some(first) = source.first() { sampled.push((*first).clone()); }
    if source.len() >= 3 { sampled.push(source[source.len() / 2].clone()); }
    if source.len() >= 2 { sampled.push(source[source.len() - 1].clone()); }
    for sentence in sampled {
        if let Some(title) = short_title(&sentence) { add(&title, &mut candidates, &mut seen); }
    }
    if let Some(beat) = beat {
        if let Some(title) = short_title(&beat.hook) { add(&title, &mut candidates, &mut seen); }
        if let Some(title) = short_title(&beat.summary) { add(&title, &mut candidates, &mut seen); }
    }
    let parent = clean_title(&strip_prefixes(parent.unwrap_or("")));
    if !parent.is_empty() && candidates.len() < 4 {
        let base: String = parent.chars().take(8).collect();
        add(&format!("{base}·余波"), &mut candidates, &mut seen);
        if candidates.len() < 4 { add(&format!("{base}之后"), &mut candidates, &mut seen); }
    }
    candidates.truncate(6);
    candidates
}

fn expand_lines(plan: &str) -> Vec<String> {
    let split = insert_bold_breaks(plan);
    let split = insert_plain_breaks(&split);
    let kept: Vec<String> = split.lines().filter(|line| {
        let clean = line.trim().trim_end_matches([':', '：', '|', '｜', '-', '—', ' ']);
        !is_section_wrapper(clean) && !wrapper_line().is_match(clean)
    }).map(|line| line.to_string()).collect();
    let text = kept.join("\n");
    let nonempty = text.lines().filter(|line| !line.trim().is_empty()).count();
    if nonempty != 1 {
        return text.lines().map(|line| line.to_string()).collect();
    }
    let single = text.lines().find(|line| !line.trim().is_empty()).unwrap_or("").trim();
    let parts = split_legacy(single);
    if parts.len() > 1 { parts } else { text.lines().map(|line| line.to_string()).collect() }
}

fn parse_single(raw: &str, completed: bool, heading: bool, preset: Option<i32>) -> Draft {
    let mut working = raw.trim().to_string();
    let mut number = preset;
    if let Some(caps) = inline_number().captures(&working) {
        if number.is_none() { number = caps.get(1).unwrap().as_str().parse().ok(); }
        working = caps.get(2).unwrap().as_str().trim().to_string();
    } else if let Some(caps) = inline_chinese().captures(&working) {
        if number.is_none() { number = parse_number(caps.get(1).map(|item| item.as_str()).unwrap_or("")); }
        working = caps.get(2).unwrap().as_str().trim().to_string();
    }
    let mut draft = Draft { display_number: number, raw: working.clone(), is_heading: heading, explicit_completed: completed, explicit_title: String::new(), summary: Vec::new(), hook: Vec::new() };
    let segments: Vec<String> = regex::Regex::new(r"\s*[|｜]\s*").unwrap().split(&working).map(str::trim).filter(|part| !part.is_empty()).map(ToOwned::to_owned).collect();
    if segments.is_empty() { return draft; }
    parse_head(&segments[0], heading, &mut draft);
    for segment in segments.iter().skip(1) {
        if let Some(caps) = summary_prop().captures(segment) {
            draft.summary.push(caps.get(1).unwrap().as_str().trim().to_string());
        } else if let Some(caps) = hook_prop().captures(segment) {
            draft.hook.push(caps.get(1).unwrap().as_str().trim().to_string());
        } else if draft.summary.is_empty() {
            draft.summary.push(segment.clone());
        } else {
            draft.hook.push(segment.clone());
        }
    }
    draft
}

fn parse_head(head: &str, is_heading: bool, draft: &mut Draft) {
    if let Some(caps) = quoted().captures(head) {
        draft.explicit_title = caps.get(1).unwrap().as_str().trim().to_string();
        let tail = caps.get(2).unwrap().as_str().trim().trim_start_matches([':', '：', '-', '—', ' ', '　']).trim();
        if !tail.is_empty() {
            let summary = summary_prop().captures(tail).map(|caps| caps.get(1).unwrap().as_str().to_string()).unwrap_or_else(|| tail.to_string());
            draft.summary.push(summary.trim().to_string());
        }
        return;
    }
    if let Some(caps) = inner_quoted().captures(head) {
        draft.explicit_title = caps.get(2).unwrap().as_str().trim().to_string();
        let tail = caps.get(3).unwrap().as_str().trim().trim_start_matches([':', '：', '-', '—', ' ', '　']).trim();
        if !tail.is_empty() {
            let summary = summary_prop().captures(tail).map(|caps| caps.get(1).unwrap().as_str().to_string()).unwrap_or_else(|| tail.to_string());
            draft.summary.push(summary.trim().to_string());
        }
        return;
    }
    if let Some(caps) = sep().captures(head) {
        let left = caps.get(1).unwrap().as_str().trim();
        let right = caps.get(2).unwrap().as_str().trim();
        if ["核心剧情", "剧情", "内容", "概要", "简介"].contains(&left) {
            draft.summary.push(right.to_string());
            return;
        }
        let cleaned = clean_title(left);
        if (1..=20).contains(&cleaned.chars().count()) {
            draft.explicit_title = cleaned;
            let summary = summary_prop().captures(right).map(|caps| caps.get(1).unwrap().as_str().to_string()).unwrap_or_else(|| right.to_string());
            draft.summary.push(summary.trim().to_string());
            return;
        }
    }
    if is_heading {
        draft.explicit_title = clean_title(head);
    } else {
        let cleaned = clean_title(head);
        if cleaned.chars().count() <= 16 && !cleaned.contains('，') && !cleaned.contains('。') && !cleaned.contains(',') {
            draft.explicit_title = cleaned;
        } else {
            draft.summary.push(head.to_string());
        }
    }
}

fn push_segments(draft: &mut Draft, rest: &str) {
    if rest.is_empty() { return; }
    for segment in regex::Regex::new(r"\s*[|｜]\s*").unwrap().split(rest).map(str::trim).filter(|part| !part.is_empty()) {
        if let Some(caps) = summary_prop().captures(segment) {
            draft.summary.push(caps.get(1).unwrap().as_str().trim().to_string());
        } else if let Some(caps) = hook_prop().captures(segment) {
            draft.hook.push(caps.get(1).unwrap().as_str().trim().to_string());
        } else if draft.summary.is_empty() {
            draft.summary.push(segment.to_string());
        } else {
            draft.hook.push(segment.to_string());
        }
    }
}

fn finalize(draft: Draft, index: usize, completed: &BTreeSet<String>) -> Option<OutlineBeat> {
    let mut summary = draft.summary.into_iter().map(|part| part.trim().to_string()).filter(|part| !part.is_empty()).collect::<Vec<_>>().join(" ");
    let mut hook = draft.hook.into_iter().map(|part| part.trim().to_string()).filter(|part| !part.is_empty()).collect::<Vec<_>>().join(" ");
    if hook.is_empty() && !summary.is_empty() {
        if let Some(found) = inline_hook().find(&summary) {
            let before = summary[..found.start()].trim().to_string();
            let after = summary[found.end()..].trim().to_string();
            if !after.is_empty() {
                summary = before;
                hook = after;
            }
        }
    }
    let title = {
        let explicit = clean_title(&draft.explicit_title);
        if !explicit.is_empty() { explicit }
        else { short_title(&summary).unwrap_or_else(|| clean_title(&draft.raw).chars().take(14).collect()) }
    };
    let title = if title.is_empty() { format!("第{}章", index + 1) } else { title };
    let key = normalize_title_key(&title);
    Some(OutlineBeat {
        index,
        display_number: draft.display_number.filter(|value| *value > 0).unwrap_or((index + 1) as i32),
        summary: if summary.is_empty() { title.clone() } else { summary },
        chapter_title: title,
        hook,
        is_completed: draft.explicit_completed || (!key.is_empty() && completed.contains(&key)),
    })
}

pub fn normalize_title_key(raw: &str) -> String {
    let working = strip_quotes(&strip_prefixes(raw));
    working.split_whitespace().collect::<String>().to_lowercase()
}

fn strip_prefixes(raw: &str) -> String {
    let mut working = raw.trim().to_string();
    for _ in 0..4 {
        let prev = working.clone();
        let after_ai = ai_prefix().replace(&working, "").trim().to_string();
        if !after_ai.is_empty() && !strip_quotes(&after_ai).is_empty() { working = after_ai; }
        let after_chapter = chapter_prefix().replace(&working, "").trim().to_string();
        if !after_chapter.is_empty() && !strip_quotes(&after_chapter).is_empty() { working = after_chapter; }
        if working == prev { break; }
    }
    working
}

fn clean_title(raw: &str) -> String {
    collapse_ws(&strip_quotes(raw))
}

fn strip_quotes(raw: &str) -> String {
    raw.trim().replace("**", "").replace("__", "").replace(['《', '》', '「', '」', '『', '』', '"', '“', '”', '\'', '‘', '’'], "")
}

fn collapse_ws(raw: &str) -> String {
    raw.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn short_title(raw: &str) -> Option<String> {
    let clean = clean_title(raw);
    if clean.is_empty() { return None; }
    let first = regex::Regex::new(r"[，,。！？!?；;：:\n]+").unwrap().split(&clean).map(str::trim).find(|part| part.chars().count() >= 2).unwrap_or(clean.as_str());
    let trimmed = regex::Regex::new(r"^(?:随后|接着|此时|然而|但是|不过|就在这时|只见|主角|众人)").unwrap().replace(first, "").trim().to_string();
    let trimmed = if trimmed.is_empty() { first.to_string() } else { trimmed };
    let result: String = if trimmed.chars().count() <= 14 { trimmed } else { trimmed.chars().take(12).collect() };
    let result = result.trim_end_matches(['的', '了', '着', '与', '和']).to_string();
    if result.chars().count() >= 2 { Some(result) } else { None }
}

fn parse_number(token: &str) -> Option<i32> {
    if token.is_empty() { return None; }
    if let Ok(value) = token.parse() { return Some(value); }
    let digits = |ch| match ch { '零' => Some(0), '一' => Some(1), '二' | '两' => Some(2), '三' => Some(3), '四' => Some(4), '五' => Some(5), '六' => Some(6), '七' => Some(7), '八' => Some(8), '九' => Some(9), _ => None };
    let chars: Vec<char> = token.chars().collect();
    if token == "十" { return Some(10); }
    if chars.len() == 2 && chars[0] == '十' { return Some(10 + digits(chars[1])?); }
    if chars.len() == 2 && chars[1] == '十' { return Some(digits(chars[0])? * 10); }
    if chars.len() == 3 && chars[1] == '十' { return Some(digits(chars[0])? * 10 + digits(chars[2])?); }
    digits(*chars.first()?)
}

fn is_section_wrapper(raw: &str) -> bool {
    let clean = strip_quotes(raw).replace("**", "").trim().trim_end_matches([':', '：', '|', '｜', ' ']).to_string();
    if clean.is_empty() { return false; }
    const NAMES: &[&str] = &["后续分章规划", "近期章节细纲", "分章细纲", "分章规划", "剧情规划", "近期规划", "章节规划", "大纲", "细纲"];
    if NAMES.contains(&clean.as_str()) { return true; }
    if section_heading().is_match(&clean) { return true; }
    let has_plan = clean.contains("推进细纲") || clean.contains("分章细纲") || clean.contains("分章规划") || clean.contains("后续细纲");
    let has_range = clean.contains('~') || clean.contains('～') || clean.contains('至') || regex::Regex::new(r"^\d+\s*章.*").unwrap().is_match(&clean);
    has_plan && (has_range || clean.chars().count() <= 36)
}

fn extract_titles_block(raw: &str) -> Option<String> {
    let start = raw.find("[[TITLES]]")?;
    let content = start + "[[TITLES]]".len();
    let end = raw[content..].find("[[/TITLES]]").map(|index| content + index).unwrap_or(raw.len());
    Some(raw[content..end].trim().to_string())
}

fn checkbox() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\s*(?:[-*•]\s*)?\[([ xX✓√✔])\]\s*(.+)$").unwrap()); &RE }
fn heading() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\s*#{1,6}\s+(.+)$").unwrap()); &RE }
fn numbered() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\s*(?:[-*•]\s*)?(\d+)\s*[.、)）]\s*(.+)$").unwrap()); &RE }
fn chinese_step() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^\s*(?:[-*•]\s*)?(?:第\s*([0-9零一二两三四五六七八九十百千万]+)\s*[章节回步幕卷节]\s*(?:[.\-—：:]\s*)?|((?:下[一二两三四五六七八九十\d]*章|随后几章|接下来|Chapter\s*\d+))\s*[\-—：:]?\s*)(.+)$").unwrap()); &RE }
fn bold_line() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\s*(?:[-*•]\s*)?\*\*([^*]+)\*\*\s*(.*)$").unwrap()); &RE }
fn bullet_line() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\s*[-*•]\s+(.+)$").unwrap()); &RE }
fn summary_prop() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(?:核心剧情|剧情|内容|概要|简介)\s*[：:]\s*(.+)$").unwrap()); &RE }
fn hook_prop() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(?:章末钩子|钩子|悬念|伏笔)\s*[：:]\s*(.+)$").unwrap()); &RE }
fn quoted() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^《([^》]+)》(.*)$").unwrap()); &RE }
fn inner_quoted() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^([^《]{0,12})《([^》]+)》(.*)$").unwrap()); &RE }
fn inline_number() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(\d+)\s*[.、)）]\s*(.+)$").unwrap()); &RE }
fn inline_chinese() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^(?:第\s*([0-9零一二两三四五六七八九十百千万]+)\s*[章节回步幕卷节]\s*(?:[.\-—：:]\s*)?|(?:下[一二两三四五六七八九十\d]*章|随后几章|接下来|Chapter\s*\d+)\s*[\-—：:]?\s*)(.+)$").unwrap()); &RE }
fn sep() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(.{1,24}?)\s*(?:[：:]|[-—]{1,2})\s*(.+)$").unwrap()); &RE }
fn inline_hook() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?:[|｜；;]|^)\s*(?:章末钩子|钩子)\s*[：:]\s*").unwrap()); &RE }
fn insert_bold_breaks(text: &str) -> String {
    let marker = bold_marker();
    let mut out = String::new();
    let mut last = 0usize;
    for found in marker.find_iter(text) {
        if found.start() < last {
            continue;
        }
        let prefix = &text[last..found.start()];
        if let Some(keep) = bold_separator_keep(prefix) {
            out.push_str(&prefix[..keep]);
            out.push('\n');
            last = found.start();
        }
    }
    out.push_str(&text[last..]);
    out
}

fn bold_marker() -> &'static Regex {
    static RE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)(?:\*{1,2}|_{1,2})\s*(?:第\s*[0-9零一二两三四五六七八九十百千万]+\s*[章节回步幕卷节]|Chapter\s*\d+)").unwrap()
    });
    &RE
}

fn bold_separator_keep(prefix: &str) -> Option<usize> {
    let chars: Vec<(usize, char)> = prefix.char_indices().collect();
    if chars.is_empty() {
        return None;
    }
    let mut index = chars.len();
    let mut saw_space = false;
    while index > 0 && chars[index - 1].1.is_whitespace() {
        saw_space = true;
        index -= 1;
    }
    if index == 0 {
        return None;
    }
    if matches!(chars[index - 1].1, '：' | ':' | '|' | '｜') {
        index -= 1;
        while index > 0 && chars[index - 1].1.is_whitespace() {
            index -= 1;
        }
        if index == 0 || chars[index - 1].1 == '\n' {
            return None;
        }
        let (pos, ch) = chars[index - 1];
        return Some(pos + ch.len_utf8());
    }
    if saw_space && chars[index - 1].1 != '\n' {
        let (pos, ch) = chars[index - 1];
        return Some(pos + ch.len_utf8());
    }
    None
}

fn insert_plain_breaks(text: &str) -> String {
    static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"第\s*\d{1,5}\s*章\s*[：:《]").unwrap());
    let mut out = String::new();
    let mut last = 0usize;
    for found in RE.find_iter(text) {
        if found.start() < last {
            continue;
        }
        let prefix = &text[last..found.start()];
        if let Some(keep) = plain_separator_keep(prefix) {
            out.push_str(&prefix[..keep]);
            out.push('\n');
            last = found.start();
        }
    }
    out.push_str(&text[last..]);
    out
}

fn plain_separator_keep(prefix: &str) -> Option<usize> {
    let chars: Vec<(usize, char)> = prefix.char_indices().collect();
    let mut index = chars.len();
    let mut saw_space = false;
    while index > 0 && chars[index - 1].1.is_whitespace() {
        saw_space = true;
        index -= 1;
    }
    if !saw_space || index == 0 {
        return None;
    }
    if matches!(chars[index - 1].1, '。' | '！' | '？' | '!' | '?' | '；' | ';') {
        let (pos, ch) = chars[index - 1];
        return Some(pos + ch.len_utf8());
    }
    None
}
fn section_heading() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(?:\d+\s*章\s*)?(?:后续|近期|后续分章|推进|分章)?(?:推进细纲|分章细纲|分章规划|后续细纲|章节细纲|剧情规划)(?:[（(][^）)]*[）)])?$").unwrap()); &RE }
fn wrapper_line() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^(?:-\s*\[[ xX✓√✔]\]\s*)?(?:\d+\s*[.、)）]\s*)?《?[^》\n]{0,36}(?:推进细纲|分章细纲|分章规划|后续细纲)[^》\n]*》?(?:\s*[|｜]\s*(?:核心剧情|剧情))?$").unwrap()); &RE }
fn split_legacy(single: &str) -> Vec<String> {
    static RE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"第\s*[0-9零一二两三四五六七八九十百千万]+\s*[章节回步幕卷节]|下[一二两三四五六七八九十\d]*章|随后几章").unwrap()
    });
    let mut parts = Vec::new();
    let mut start = 0usize;
    for found in RE.find_iter(single) {
        if found.start() < start {
            continue;
        }
        let prefix = &single[start..found.start()];
        if let Some(cut) = legacy_semicolon(prefix) {
            parts.push(single[start..start + cut].to_string());
            start = found.start();
        }
    }
    parts.push(single[start..].to_string());
    parts
}

fn legacy_semicolon(prefix: &str) -> Option<usize> {
    let chars: Vec<(usize, char)> = prefix.char_indices().collect();
    let mut index = chars.len();
    while index > 0 && chars[index - 1].1.is_whitespace() {
        index -= 1;
    }
    if index == 0 {
        return None;
    }
    if matches!(chars[index - 1].1, '；' | ';') {
        return Some(chars[index - 1].0);
    }
    None
}
fn ai_prefix() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^(?:AI\s*续写\s*[·\-—|/：:]*\s*)").unwrap()); &RE }
fn chapter_prefix() -> &'static Regex { static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^(?:第\s*[0-9零一二两三四五六七八九十百千万]+\s*[章节回步幕卷节]\s*[、.\-—：:]?\s*|Chapter\s*\d+\s*[.\-—：:]?\s*|\d+\s*[.、)）\-—：:]\s*)").unwrap()); &RE }

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn checkbox_markdown_and_bold_chapters() {
        let plan = "- [ ] 1. 《雨夜截杀》 | 核心剧情：茶楼识破假使臣，借暴雨脱身 | 章末钩子：巷口遗落半枚青铜玉佩\n- [✓] 2. 《旧约余烬》 | 核心剧情：沿密道追踪刺客至废弃染坊 | 章末钩子：二楼突然亮起灯火\n- [x] 3. 《钟楼密信》 | 核心剧情：从师兄旧物中翻出二十年前名册\n* [√] 4. 《北境风雪》｜剧情：连夜出关前往北境大营｜钩子：关门外响起号角";
        let beats = parse_beats(plan, &[]);
        assert_eq!(beats.len(), 4);
        assert_eq!(beats[0].chapter_title, "雨夜截杀");
        assert_eq!(beats[0].hook, "巷口遗落半枚青铜玉佩");
        assert!(!beats[0].is_completed);
        assert!(beats[1].is_completed && beats[2].hook.is_empty());
        assert_eq!(beats[3].chapter_title, "北境风雪");
        assert_eq!(beats[3].summary, "连夜出关前往北境大营");

        let mixed = "## 近期章节细纲\n1. 《初探染坊》：在染坊暗格找到旧令旗，却惊动巡夜暗哨。\n• 第3章《月下追逃》 - 沿屋檐甩开追兵，与女主在钟楼汇合\n\n### 第4节：《残卷密码》\n主角对照半枚玉佩破译残卷上的地名。\n- 钩子：地名指向的竟是皇城禁地。\n\n### 第5步 夜闯禁库\n- 剧情：借祭典混乱潜入禁库外围。\n- 章末钩子：石门后传出熟悉的声音。";
        let mixed_beats = parse_beats(mixed, &[]);
        assert_eq!(mixed_beats.len(), 4);
        assert_eq!(mixed_beats[0].chapter_title, "初探染坊");
        assert_eq!(mixed_beats[1].display_number, 3);
        assert_eq!(mixed_beats[2].hook, "地名指向的竟是皇城禁地。");
        assert_eq!(mixed_beats[3].chapter_title, "夜闯禁库");

        let legacy = parse_beats("下一章：拍卖会现场暗流涌动，主角借势反向试探大长老；下两章：密道交锋留下反派线索。", &["AI 续写 · 第15章 拍卖会现场暗流涌动"]);
        assert_eq!(legacy.len(), 2);
        assert!(legacy[0].is_completed && !legacy[1].is_completed);
        assert!(legacy[1].summary.contains("密道交锋留下反派线索"));
        let matched = parse_beats("- [ ] 1. 《雨夜截杀》 | 核心剧情：茶楼遇伏 | 章末钩子：半枚玉佩", &["AI 续写 · 第12章 《 雨夜 截杀 》"]);
        assert!(matched[0].is_completed);
    }

    #[test]
    fn format_mark_append_and_titles() {
        let beat = OutlineBeat { index: 0, display_number: 1, chapter_title: "雨夜截杀".into(), summary: "主角在茶楼识破假使臣并借暴雨脱身".into(), hook: "巷口出现半枚玉佩".into(), is_completed: false };
        assert!(beat.to_continuation_instruction().contains("本章目标：《雨夜截杀》"));
        let formatted = format_beats(&[beat]);
        assert_eq!(formatted, "- [ ] 1. 《雨夜截杀》 | 核心剧情：主角在茶楼识破假使臣并借暴雨脱身 | 章末钩子：巷口出现半枚玉佩");
        let marked = mark_beat_completed(&formatted, 0, true);
        assert!(marked.starts_with("- [✓] 1. 《雨夜截杀》"));
        let appended = append_beats(&marked, "- [ ] 1. 《雨夜截杀》 | 核心剧情：重复节拍不应覆盖完成态\n- [ ] 2. 《旧约余烬》 | 核心剧情：潜入废弃染坊查探徽记 | 章末钩子：二楼亮起灯火");
        let parsed = parse_beats(&appended, &[]);
        assert_eq!(parsed.len(), 2);
        assert!(parsed[0].is_completed);
        assert_eq!(parsed[1].display_number, 2);
        assert!(!parsed[1].is_completed);
        let titles = parse_title_suggestions("以下是为您拟定的 4 个章节标题：\n[[TITLES]]\n- 《雨夜茶楼》\n1. 假使臣的破绽\n2、“半枚玉佩”\n3）暴雨脱身\n[[/TITLES]]");
        assert_eq!(titles, vec!["雨夜茶楼", "假使臣的破绽", "半枚玉佩", "暴雨脱身"]);
        let fallback = derive_fallback_titles("茶楼二层檐水连成珠帘，林墨指尖敲了敲桌角。对面的使臣笑意未减，袖口却滑出一截淬蓝短刃。", Some(&OutlineBeat { index: 0, display_number: 1, chapter_title: "雨夜试探".into(), summary: "茶楼识破伪装".into(), hook: "门外马蹄声起".into(), is_completed: false }), Some("AI 续写 · 第10章 长街夜雨"));
        assert_eq!(fallback[0], "雨夜试探");
        assert!(fallback.len() >= 2);
    }

    #[test]
    fn bold_multi_chapter_plan_splits() {
        let plan = "### 6 章推进细纲（第198章 ~ 第203章）\n**第198章：医嘱与女仆赌约的清算** 承接第197章客厅喝茶。温妮莎用圣光替艾茜菲丝顺气，定下明日请客诺言。 **第199章：好兄弟今天怎么香喷喷的？** 温妮莎一身便装赴约牌佬社，淡香让弗迪大脑宕机。\n**第200章：全校公敌！这碗软饭凭什么他吃？！** 温妮莎豪气包下高档餐厅请客护短。\n**第201章：女仆勇者的破防时刻** 艾茜菲丝愿赌服输换上女仆装。";
        let beats = parse_beats(plan, &[]);
        assert_eq!(beats.len(), 4);
        assert_eq!(beats[0].chapter_title, "医嘱与女仆赌约的清算");
        assert_eq!(beats[0].display_number, 198);
        assert!(beats[0].summary.contains("承接第197章客厅喝茶"));
        assert_eq!(beats[1].display_number, 199);
        assert_eq!(beats[3].chapter_title, "女仆勇者的破防时刻");
        let wrapped = "- [ ] 1. 《6 章推进细纲（第198章 ~ 第203章）》 | 核心剧情：**第198章：医嘱与女仆赌约的清算** 承接第197章客厅喝茶。 **第199章：好兄弟今天怎么香喷喷的？** 便装赴约牌佬社。";
        let unwrapped = parse_beats(wrapped, &[]);
        assert_eq!(unwrapped.len(), 2);
        assert_eq!(unwrapped[0].display_number, 198);
        assert_eq!(unwrapped[1].chapter_title, "好兄弟今天怎么香喷喷的？");
    }
}
