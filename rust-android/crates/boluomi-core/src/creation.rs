//! From-scratch workshop tags and reference budget.
//! Early discussion can be summarized; mounted references stay inside a
//! 12,000-character budget and are ranked by overlap with the current query.

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StoryProposal {
    pub title: String,
    pub pitch: String,
    pub protagonist: String,
    pub plot_arc: String,
    pub opening_hook: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedCreationReply {
    pub display: String,
    pub directions: Vec<String>,
    pub proposals: Vec<StoryProposal>,
    pub title: Option<String>,
    pub master_outline: Option<String>,
    pub upcoming_plan: Option<String>,
}

#[derive(Debug, Clone)]
pub struct ReferenceNote {
    pub name: String,
    pub content: String,
    pub enabled: bool,
}

const BUDGET: usize = 12_000;

pub fn parse_creation_reply(raw: &str) -> ParsedCreationReply {
    let title = block(raw, "BOOK_TITLE");
    let master = block(raw, "MASTER_OUTLINE");
    let plan = block(raw, "UPCOMING_PLAN");
    let directions = block(raw, "DIRECTIONS").map(|text| text.lines().map(str::trim).filter(|line| !line.is_empty()).map(|line| line.trim_start_matches("- ").trim_start_matches(|ch: char| ch.is_ascii_digit() || matches!(ch, '.' | '、' | ')' | '）')).trim().to_string()).filter(|line| !line.is_empty()).collect()).unwrap_or_default();
    let proposals = block(raw, "PROPOSALS").as_deref().map(parse_proposals).unwrap_or_default();
    ParsedCreationReply {
        display: strip_complete_blocks(raw),
        directions,
        proposals,
        title,
        master_outline: master,
        upcoming_plan: plan,
    }
}

pub fn strip_incomplete_tail(raw: &str) -> String {
    if let Some(index) = raw.rfind("[[") {
        let tail = &raw[index..];
        if !tail.contains("]]") {
            return raw[..index].to_string();
        }
    }
    raw.to_string()
}

fn block(raw: &str, name: &str) -> Option<String> {
    let start = format!("[[{name}]]");
    let end = format!("[[/{name}]]");
    let from = raw.find(&start)? + start.len();
    let to = raw[from..].find(&end)? + from;
    Some(raw[from..to].trim().to_string())
}

fn strip_complete_blocks(raw: &str) -> String {
    let mut text = raw.to_string();
    for name in ["BOOK_TITLE", "PROPOSALS", "MASTER_OUTLINE", "UPCOMING_PLAN", "DIRECTIONS"] {
        if let Some(start) = text.find(&format!("[[{name}]]")) {
            if let Some(end_rel) = text[start..].find(&format!("[[/{name}]]")) {
                let end = start + end_rel + format!("[[/{name}]]").len();
                text.replace_range(start..end, "");
            }
        }
    }
    text.trim().to_string()
}

fn parse_proposals(text: &str) -> Vec<StoryProposal> {
    text.split("\n---\n").filter(|part| !part.trim().is_empty()).map(|part| {
        let mut proposal = StoryProposal { title: String::new(), pitch: String::new(), protagonist: String::new(), plot_arc: String::new(), opening_hook: String::new() };
        for line in part.lines() {
            let line = line.trim();
            if let Some(value) = line.strip_prefix("书名：").or_else(|| line.strip_prefix("书名:")) { proposal.title = value.trim().to_string(); }
            else if let Some(value) = line.strip_prefix("卖点：").or_else(|| line.strip_prefix("卖点:")) { proposal.pitch = value.trim().to_string(); }
            else if let Some(value) = line.strip_prefix("主角：").or_else(|| line.strip_prefix("主角:")) { proposal.protagonist = value.trim().to_string(); }
            else if let Some(value) = line.strip_prefix("主线：").or_else(|| line.strip_prefix("主线:")) { proposal.plot_arc = value.trim().to_string(); }
            else if let Some(value) = line.strip_prefix("钩子：").or_else(|| line.strip_prefix("钩子:")) { proposal.opening_hook = value.trim().to_string(); }
        }
        proposal
    }).filter(|proposal| !proposal.title.is_empty() || !proposal.pitch.is_empty()).collect()
}

pub fn select_references(notes: &[ReferenceNote], query: &str) -> String {
    let mut ranked: Vec<_> = notes.iter().filter(|note| note.enabled && !note.content.trim().is_empty()).collect();
    ranked.sort_by_key(|note| std::cmp::Reverse(overlap(&note.content, query) + overlap(&note.name, query)));
    let mut used = 0usize;
    let mut blocks = Vec::new();
    for note in ranked {
        if used >= BUDGET { break; }
        let room = BUDGET - used;
        let content: String = note.content.chars().take(room).collect();
        used += content.chars().count();
        blocks.push(format!("【参考《{}》】\n{content}", note.name));
    }
    blocks.join("\n\n")
}

fn overlap(text: &str, query: &str) -> usize {
    query.chars().filter(|ch| !ch.is_whitespace() && text.contains(*ch)).count()
}

pub fn context_needs_summary(total_messages: usize, window: usize, summary_chars: usize) -> bool {
    total_messages > window && summary_chars == 0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tags_and_reference_budget() {
        let raw = "讨论可见。\n[[BOOK_TITLE]]\n雨夜茶楼\n[[/BOOK_TITLE]]\n[[DIRECTIONS]]\n- 追查玉佩\n- 转入北境\n[[/DIRECTIONS]]\n[[PROPOSALS]]\n书名：甲\n卖点：雨\n主角：林\n主线：逃\n钩子：灯\n---\n书名：乙\n卖点：雪\n[[/PROPOSALS]]";
        let parsed = parse_creation_reply(raw);
        assert_eq!(parsed.title.as_deref(), Some("雨夜茶楼"));
        assert_eq!(parsed.directions, vec!["追查玉佩", "转入北境"]);
        assert_eq!(parsed.proposals.len(), 2);
        assert!(!parsed.display.contains("[[BOOK_TITLE]]"));
        assert_eq!(strip_incomplete_tail("可见[[BOOK_TI"), "可见");
        let notes = [
            ReferenceNote { name: "无关".into(), content: "甲".repeat(100), enabled: true },
            ReferenceNote { name: "茶楼".into(), content: "茶楼玉佩".repeat(100), enabled: true },
            ReferenceNote { name: "关闭".into(), content: "茶楼".into(), enabled: false },
        ];
        let selected = select_references(&notes, "茶楼");
        assert!(selected.starts_with("【参考《茶楼》】"));
        assert!(!selected.contains("关闭"));
        assert!(context_needs_summary(21, 20, 0));
        assert!(!context_needs_summary(21, 20, 10));
    }
}
