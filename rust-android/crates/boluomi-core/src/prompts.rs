//! Continuation, resume, companion, and chapter-memory prompts.
//! Requests built here are sent by the caller directly to the configured provider.

use crate::ai::ChatMessage;
use crate::outline::OutlineBeat;
use crate::rag::RetrievedSnippet;

#[derive(Debug, Clone)]
pub struct PromptBook {
    pub title: String,
    pub author: String,
}

#[derive(Debug, Clone)]
pub struct PromptChapter {
    pub id: String,
    pub title: String,
    pub content: String,
}

#[derive(Debug, Clone)]
pub struct OutlineInput {
    pub master: String,
    pub upcoming: String,
    pub use_in_continuation: bool,
}

#[derive(Debug, Clone)]
pub struct ChapterMemory {
    pub content_hash: String,
    pub plot_summary: String,
    pub character_states: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LengthMode { ShortScene, StandardChapter, LongDeep }

impl LengthMode {
    pub fn guidance(self) -> &'static str {
        match self {
            LengthMode::ShortScene => "【篇幅与节奏控制：小节推进（约 1000-1500 字）】聚焦当前单一场景或一次核心对话交锋，切入迅速、细节凝练，不额外铺开支线，在局势或情绪发生转折处利落收束。",
            LengthMode::StandardChapter => "【篇幅与节奏控制：标准单章（约 2000-3000 字）】遵循完整的单章「起承转合」结构，围绕一个核心冲突充分展开场景细节、人物对话博弈与情绪递进，章末留下鲜明悬念钩子。",
            LengthMode::LongDeep => "【篇幅与节奏控制：深度长章（约 3500-5000 字）】大容量沉浸展开：完整呈现「铺垫蓄势 → 冲突升级 → 核心爆发 → 余波钩子」的多层推进，把环境氛围、器物细节与人物心理博弈写深写透，严禁水字数或空洞概括。",
        }
    }

    pub fn min_tokens(self) -> i32 {
        match self {
            LengthMode::ShortScene => 3072,
            LengthMode::StandardChapter => 5120,
            LengthMode::LongDeep => 8192,
        }
    }
}

pub fn continuation_messages(
    book: &PromptBook,
    previous: &[PromptChapter],
    instruction: &str,
    length: LengthMode,
    snippets: &[RetrievedSnippet],
    outline: Option<&OutlineInput>,
    target_title: &str,
    beat: Option<&OutlineBeat>,
) -> Vec<ChatMessage> {
    let samples = previous.iter().rev().take(4).collect::<Vec<_>>().into_iter().rev().map(|chapter| {
        format!("【《{}》{}节选】\n{}", book.title, chapter.title, tail(&chapter.content, 1200))
    }).collect::<Vec<_>>().join("\n\n");
    let mut system = format!("你是资深小说作者，正在为《{}》{}续写下一章正文。\n请严格模仿以下原文片段的行文风格：叙事视角、口吻、用词习惯、句式长短、对话风格与语气词（若原著偏好平实白描，勿强行拔高为繁复文青腔）。\n\n", book.title, author_suffix(&book.author));
    system.push_str(&outline_block(outline));
    system.push_str(&beat_block(target_title, beat));
    system.push_str(&memory_block(snippets));
    system.push_str("=== 原文风格样本（最近章节结尾）===\n");
    system.push_str(if samples.is_empty() { "（无样本，请使用自然流畅、细节扎实的中文小说文风）" } else { samples.as_str() });
    system.push_str("\n=== 样本结束 ===\n\n");
    system.push_str(length.guidance());
    system.push_str("\n\n续写要求：\n1. 直接衔接上文继续写下一章正文，不要复述或改写已有内容；\n2. 输出纯正文，不要任何解释、前言、标题标注或元评论；\n3. 保持人物性格、称谓习惯与既定世界观设定前后一致，严禁吃书；\n");
    if !instruction.trim().is_empty() {
        system.push_str(&format!("4. 作者本章核心剧情指令（最高优先级）：{instruction}\n"));
    } else if beat.is_some() || !target_title.trim().is_empty() {
        system.push_str("4. 请严格紧扣上文「本章指定目标与细纲节拍」展开本章剧情，并在章末留下自然衔接的悬念或转折。\n");
    } else if outline.is_some_and(|item| item.use_in_continuation) {
        system.push_str("4. 请严格围绕上文「长期大纲与剧情规划」推进本章剧情，并在章末留下自然衔接的悬念或转折。\n");
    } else {
        system.push_str("4. 情节自然推进，围绕当前核心矛盾展开并留下恰当的章末悬念或转折。\n");
    }
    system.push_str(WORKSHOP_RULES);
    let mut user = String::new();
    if let Some(last) = previous.last() {
        user.push_str(&format!("以下是当前最后一章《{}》的内容，请从其结尾处自然衔接续写下一章：\n【{}】\n{}", last.title, last.title, excerpt(&last.content)));
    } else {
        user.push_str("请开始创作本书的第一章。");
    }
    vec![ChatMessage { role: "system".into(), content: system }, ChatMessage { role: "user".into(), content: user }]
}

pub fn resume_messages(book: &PromptBook, draft: &str, instruction: &str) -> Vec<ChatMessage> {
    let system = format!(
        "你是资深小说作者，正在为《{}》{}无缝续写当前尚未写完的章节草稿。\n【无缝续接核心规则（铁律）】\n1. 必须从用户给出的「当前已生成草稿末尾」的最后一个字/最后一句话之后直接往下续写；\n2. 绝对禁止重复、复述或改写草稿中已经存在的任何段落或句子；\n3. 绝对禁止从头重写本章，禁止输出章节标题、前言、过渡说明或元评论；\n4. {}\n",
        book.title,
        author_suffix(&book.author),
        if instruction.trim().is_empty() { "顺着当前草稿的场景与冲突自然往下推进。".to_string() } else { format!("作者补充推进要求：{instruction}") }
    );
    let user = format!("【待续写草稿末尾】\n{}", tail(draft, 3500));
    vec![ChatMessage { role: "system".into(), content: system }, ChatMessage { role: "user".into(), content: user }]
}

pub fn revise_messages(book: &PromptBook, draft: &str, direction: &str) -> Vec<ChatMessage> {
    let system = format!("你是《{}》的润色编辑。只输出润色后的完整纯正文，保留情节事实，不新增未授权的结局。", book.title);
    let user = format!("【本次精修指令】{direction}\n\n【待精修草稿全文】\n{draft}");
    vec![ChatMessage { role: "system".into(), content: system }, ChatMessage { role: "user".into(), content: user }]
}

pub fn companion_messages(book: &PromptBook, question: &str, quote: Option<&str>, snippets: &[RetrievedSnippet], spoiler_free: bool) -> Vec<ChatMessage> {
    let mut system = format!("你是《{}》{}的智能伴读助手。\n", book.title, author_suffix(&book.author));
    if !snippets.is_empty() {
        system.push_str("以下是按用户问题精准定位到的相关原文片段（供参考作答）：\n");
        for item in snippets {
            system.push_str(&format!("——《{}》：{}\n", item.chapter_title, item.snippet));
        }
    }
    system.push_str("回答要求：准确、简洁、有依据；引用原文时注明章节名。\n");
    if spoiler_free {
        system.push_str("严格模式：用户尚未阅读之后的内容，禁止提及或暗示任何后续章节的情节发展。\n");
    } else {
        system.push_str("全书回忆模式：允许引用全书内容回答，包括用户尚未读到的部分。\n");
    }
    let user = match quote {
        Some(quote) if !quote.trim().is_empty() => format!("【用户划线选段】\n{quote}\n\n【用户的问题】\n{question}"),
        _ => question.to_string(),
    };
    vec![ChatMessage { role: "system".into(), content: system }, ChatMessage { role: "user".into(), content: user }]
}

pub fn summary_messages(book: &PromptBook, chapter: &PromptChapter) -> Vec<ChatMessage> {
    let system = format!("你是小说剧情归档助手。请将《{}》的一章正文提炼为精简的长期记忆卡。\n严格按以下两行格式输出：\n【剧情摘要】：<80~140字>\n【人物与伏笔状态】：<40~90字>", book.title);
    let user = format!("章节标题：《{}》\n正文：\n{}", chapter.title, excerpt(&chapter.content));
    vec![ChatMessage { role: "system".into(), content: system }, ChatMessage { role: "user".into(), content: user }]
}

fn author_suffix(author: &str) -> String {
    if author.trim().is_empty() { String::new() } else { format!("（作者：{}）", author.trim()) }
}

fn outline_block(outline: Option<&OutlineInput>) -> String {
    let Some(outline) = outline else { return String::new() };
    if !outline.use_in_continuation || (outline.master.trim().is_empty() && outline.upcoming.trim().is_empty()) {
        return String::new();
    }
    let mut block = "=== 作者长期大纲与剧情规划（最高方向指引） ===\n".to_string();
    if !outline.master.trim().is_empty() {
        block.push_str("【全书主线总纲 / 核心设定】\n");
        block.push_str(outline.master.trim());
        block.push('\n');
    }
    if !outline.upcoming.trim().is_empty() {
        block.push_str("【后续分卷 / 近期章节细纲】\n");
        block.push_str(outline.upcoming.trim());
        block.push('\n');
    }
    block.push_str("=== 长期大纲结束 ===\n\n");
    block
}

fn beat_block(title: &str, beat: Option<&OutlineBeat>) -> String {
    let resolved = if title.trim().is_empty() { beat.map(|item| item.chapter_title.trim()).unwrap_or("") } else { title.trim() };
    if resolved.is_empty() && beat.is_none() { return String::new(); }
    let mut block = "=== 【本章指定目标与细纲节拍】 ===\n".to_string();
    if !resolved.is_empty() { block.push_str(&format!("目标章节名：《{resolved}》\n")); }
    if let Some(beat) = beat {
        if !beat.summary.trim().is_empty() { block.push_str(&format!("本章核心剧情节拍：{}\n", beat.summary.trim())); }
        if !beat.hook.trim().is_empty() { block.push_str(&format!("预期章末钩子：{}\n", beat.hook.trim())); }
    }
    block.push_str("执行要求：请让本章正文紧扣上述目标章节名与细纲节拍推进；严禁在正文开头重复输出章节标题。\n=== 本章目标结束 ===\n\n");
    block
}

fn memory_block(snippets: &[RetrievedSnippet]) -> String {
    if snippets.is_empty() { return String::new(); }
    let mut block = "=== 关联前文记忆召回（防吃书参考）===\n".to_string();
    for item in snippets {
        block.push_str(&format!("——《{}》：{}\n", item.chapter_title, item.snippet));
    }
    block.push_str("=== 召回结束 ===\n\n");
    block
}

fn tail(text: &str, chars: usize) -> String {
    let all: Vec<char> = text.chars().collect();
    if all.len() <= chars { text.to_string() } else { all[all.len() - chars..].iter().collect() }
}

fn excerpt(content: &str) -> String {
    if content.chars().count() > 3200 {
        format!("{}\n……（中略）……\n{}", head(content, 600), tail(content, 2500))
    } else {
        tail(content, 2500)
    }
}

fn head(text: &str, chars: usize) -> String {
    text.chars().take(chars).collect()
}

const WORKSHOP_RULES: &str = "
【文风模式：原著高仿】严格复刻原著人称、段长、标点与角色声纹。用动作和器物推进情绪，不要空泛升华。
【去 AI 味】禁止「在这个充满挑战的时代」「命运的齿轮」「瞳孔微缩」「嘴角勾起一抹弧度」这类套话。章末停在具体动作或刚揭晓的信息上。
";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CreationMode { Discuss, Propose, Direct }

pub fn creation_messages(mode: CreationMode, theme: &str, note: &str) -> Vec<ChatMessage> {
    let system = match mode {
        CreationMode::Discuss => "你是资深网文与轻小说策划主编，正在帮助作者从零讨论世界观、人物与走向。需要方向时用 [[DIRECTIONS]] 列出可多选的选项。",
        CreationMode::Propose => "请一次性给出 3 套差异鲜明的原创方案，放在 [[PROPOSALS]] 中，每套含书名、卖点、主角、主线和开篇钩子。",
        CreationMode::Direct => "请根据主题直接构思书名、主线总纲和分章细纲，分别放入 [[BOOK_TITLE]]、[[MASTER_OUTLINE]]、[[UPCOMING_PLAN]]。",
    };
    let user = if note.trim().is_empty() { theme.to_string() } else { format!("{theme}\n\n{note}") };
    vec![ChatMessage { role: "system".into(), content: system.into() }, ChatMessage { role: "user".into(), content: user }]
}

pub fn compose_direction_reply(options: &[String], note: &str) -> String {
    let mut chosen = Vec::new();
    for item in options {
        let item = item.trim();
        if item.is_empty() || chosen.iter().any(|existing| existing == item) {
            continue;
        }
        chosen.push(item.to_string());
    }
    let note = note.trim();
    match (chosen.len(), note.is_empty()) {
        (0, _) => note.to_string(),
        (1, true) => format!("我倾向这个方向：{}", chosen[0]),
        (1, false) => format!("我倾向这个方向：{}\n补充说明：{note}", chosen[0]),
        (_, true) => {
            let mut body = "我综合选择以下方向/回答：\n".to_string();
            for (index, option) in chosen.iter().enumerate() {
                body.push_str(&format!("{}. {option}", index + 1));
                if index + 1 != chosen.len() { body.push('\n'); }
            }
            body
        }
        (_, false) => {
            let mut body = "我综合选择以下方向/回答：\n".to_string();
            for (index, option) in chosen.iter().enumerate() {
                body.push_str(&format!("{}. {option}\n", index + 1));
            }
            body.push_str(&format!("补充说明：{note}"));
            body
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::outline::OutlineBeat;

    #[test]
    fn continuation_injects_outline_and_companion_can_hide_spoilers() {
        let book = PromptBook { title: "星门".into(), author: "陈墨".into() };
        let chapter = PromptChapter { id: "1".into(), title: "第一章".into(), content: "夜色深沉。".into() };
        let beat = OutlineBeat { index: 0, display_number: 1, chapter_title: "雨夜".into(), summary: "茶楼".into(), hook: "玉佩".into(), is_completed: false };
        let messages = continuation_messages(&book, &[chapter], "", LengthMode::StandardChapter, &[], Some(&OutlineInput { master: "主线".into(), upcoming: "细纲".into(), use_in_continuation: true }), "雨夜", Some(&beat));
        assert_eq!(messages[0].role, "system");
        assert!(messages[0].content.contains("长期大纲"));
        assert!(messages[0].content.contains("本章指定目标"));
        assert!(messages[0].content.contains("标准单章"));
        let companion = companion_messages(&book, "他是谁", Some("夜色深沉"), &[], true);
        assert!(companion[0].content.contains("禁止提及或暗示"));
        assert!(companion[1].content.contains("划线选段"));
        let recall = companion_messages(&book, "全书呢", None, &[], false);
        assert!(recall[0].content.contains("全书回忆模式"));
        assert!(resume_messages(&book, "草稿末尾", "").iter().any(|message| message.content.contains("禁止重复")));
        assert_eq!(compose_direction_reply(&["甲".into(), "甲".into(), "乙".into()], ""), "我综合选择以下方向/回答：\n1. 甲\n2. 乙");
        assert!(creation_messages(CreationMode::Direct, "雨夜茶楼", "").iter().any(|message| message.content.contains("[[BOOK_TITLE]]")));
    }
}
