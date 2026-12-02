//! Dual-engine listening queue. System TTS and BYOK audio are both driven by
//! the same paragraph queue, sleep timer, and chapter-advance policy. The
//! Android process owns the actual TextToSpeech / notification binding.

use crate::text::{is_illustration, split_paragraphs};

pub const AI_MAX_CHUNK: usize = 260;
pub const SYSTEM_MAX_CHUNK: usize = 3500;
pub const CHAPTER_SWITCH_BACKOFF_MS: [u64; 3] = [800, 2_000, 4_000];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TtsEngine { System, AiModel }

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TtsTimerMode {
    Off,
    EndOfChapter,
    Minutes(u32),
}

impl TtsTimerMode {
    pub fn minutes(self) -> i32 {
        match self {
            TtsTimerMode::Off => 0,
            TtsTimerMode::EndOfChapter => -1,
            TtsTimerMode::Minutes(value) => value as i32,
        }
    }

    pub fn label(self) -> String {
        match self {
            TtsTimerMode::Off => "不设置（听到全书完）".into(),
            TtsTimerMode::EndOfChapter => "听完本章停止".into(),
            TtsTimerMode::Minutes(15) => "15 分钟".into(),
            TtsTimerMode::Minutes(20) => "20 分钟".into(),
            TtsTimerMode::Minutes(30) => "30 分钟".into(),
            TtsTimerMode::Minutes(45) => "45 分钟".into(),
            TtsTimerMode::Minutes(60) => "60 分钟".into(),
            TtsTimerMode::Minutes(90) => "90 分钟".into(),
            TtsTimerMode::Minutes(other) => format!("{other} 分钟"),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TtsQueueItem {
    pub para_index: usize,
    pub chunk_index: usize,
    pub text: String,
    pub is_last_chunk_of_chapter: bool,
    pub utterance_id: String,
}

pub fn build_queue(paragraphs: &[String], start_index: usize, max_chunk: usize) -> Vec<TtsQueueItem> {
    let mut items = Vec::new();
    let start = start_index;
    for (para_index, paragraph) in paragraphs.iter().enumerate().skip(start) {
        if paragraph.trim().is_empty() {
            continue;
        }
        let text = if is_illustration(paragraph) { "插图".to_string() } else { paragraph.clone() };
        for (chunk_index, chunk) in split_long_paragraph(&text, max_chunk).into_iter().enumerate() {
            if chunk.trim().is_empty() {
                continue;
            }
            items.push(TtsQueueItem {
                para_index,
                chunk_index,
                text: chunk,
                is_last_chunk_of_chapter: false,
                utterance_id: format!("utt-{para_index}-{chunk_index}"),
            });
        }
    }
    if let Some(last) = items.last_mut() {
        last.is_last_chunk_of_chapter = true;
    }
    items
}

pub fn split_long_paragraph(text: &str, max_chunk: usize) -> Vec<String> {
    let limit = max_chunk.max(50);
    if text.chars().count() <= limit {
        return vec![text.to_string()];
    }
    let mut chunks = Vec::new();
    let sentences = split_sentences(text);
    let mut buf = String::new();
    for sentence in sentences {
        if sentence.chars().count() > limit {
            if !buf.is_empty() {
                chunks.push(std::mem::take(&mut buf));
            }
            let chars: Vec<char> = sentence.chars().collect();
            let mut offset = 0;
            while offset < chars.len() {
                let end = (offset + limit).min(chars.len());
                chunks.push(chars[offset..end].iter().collect());
                offset = end;
            }
            continue;
        }
        if buf.chars().count() + sentence.chars().count() > limit && !buf.is_empty() {
            chunks.push(std::mem::take(&mut buf));
        }
        buf.push_str(&sentence);
    }
    if !buf.is_empty() {
        chunks.push(buf);
    }
    if chunks.is_empty() { vec![text.to_string()] } else { chunks }
}

fn split_sentences(text: &str) -> Vec<String> {
    let mut sentences = Vec::new();
    let mut buf = String::new();
    for ch in text.chars() {
        buf.push(ch);
        if matches!(ch, '。' | '！' | '？' | '!' | '?' | '；' | ';' | '\n') {
            sentences.push(std::mem::take(&mut buf));
        }
    }
    if !buf.is_empty() {
        sentences.push(buf);
    }
    sentences
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SleepTimer {
    pub mode: TtsTimerMode,
    pub remaining_seconds: Option<i32>,
    pub expired: bool,
}

impl Default for SleepTimer {
    fn default() -> Self {
        Self { mode: TtsTimerMode::Off, remaining_seconds: None, expired: false }
    }
}

impl SleepTimer {
    pub fn set_mode(&mut self, mode: TtsTimerMode) {
        self.expired = false;
        self.mode = mode;
        self.remaining_seconds = match mode {
            TtsTimerMode::Minutes(minutes) if minutes > 0 => Some((minutes as i32) * 60),
            _ => None,
        };
    }

    pub fn tick_second(&mut self) -> bool {
        if let Some(left) = self.remaining_seconds.as_mut() {
            *left -= 1;
            if *left <= 0 {
                self.remaining_seconds = None;
                self.mode = TtsTimerMode::Off;
                self.expired = true;
                return true;
            }
        }
        false
    }

    pub fn reset(&mut self) {
        *self = Self::default();
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChapterAdvance {
    StopEndOfChapter,
    Next { backoff_ms: u64, attempt: u8 },
    Stay,
}

pub fn on_chapter_finished(timer: TtsTimerMode, attempt: u8) -> ChapterAdvance {
    if timer == TtsTimerMode::EndOfChapter {
        return ChapterAdvance::StopEndOfChapter;
    }
    let index = (attempt as usize).min(CHAPTER_SWITCH_BACKOFF_MS.len() - 1);
    ChapterAdvance::Next { backoff_ms: CHAPTER_SWITCH_BACKOFF_MS[index], attempt }
}

pub fn queue_from_chapter(content: &str, start_paragraph: usize, engine: TtsEngine) -> Vec<TtsQueueItem> {
    let paragraphs = split_paragraphs(content);
    let limit = if engine == TtsEngine::AiModel { AI_MAX_CHUNK } else { SYSTEM_MAX_CHUNK };
    build_queue(&paragraphs, start_paragraph, limit)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn queue_skips_blanks_and_speaks_illustrations() {
        let paragraphs = split_paragraphs("第一段\r\n\r\n第二段\n \n");
        let queue = build_queue(&paragraphs, 0, AI_MAX_CHUNK);
        assert_eq!(queue.iter().map(|item| item.para_index).collect::<Vec<_>>(), vec![0, 2]);
        assert_eq!(queue.iter().map(|item| item.text.as_str()).collect::<Vec<_>>(), vec!["第一段", "第二段"]);
        assert_eq!(queue.iter().map(|item| item.is_last_chunk_of_chapter).collect::<Vec<_>>(), vec![false, true]);
        let from_middle = build_queue(&["第一段".into(), "".into(), "第二段".into(), " ".into()], 1, AI_MAX_CHUNK);
        assert_eq!(from_middle.len(), 1);
        assert!(from_middle[0].is_last_chunk_of_chapter);
        assert!(build_queue(&["第一段".into(), "".into(), "第二段".into(), " ".into()], 3, AI_MAX_CHUNK).is_empty());
        let spoken = build_queue(&split_paragraphs("前文\n[img=100,200]http://rss.sfacg.com/a.jpg[/img]\n后文"), 0, AI_MAX_CHUNK);
        assert_eq!(spoken.iter().map(|item| item.text.as_str()).collect::<Vec<_>>(), vec!["前文", "插图", "后文"]);
    }

    #[test]
    fn long_paragraph_respects_ai_chunk_and_timer_advances() {
        let long_text = "风".repeat(AI_MAX_CHUNK * 2 + 17);
        let chunks = split_long_paragraph(&long_text, AI_MAX_CHUNK);
        assert_eq!(chunks.len(), 3);
        assert!(chunks.iter().all(|chunk| chunk.chars().count() <= AI_MAX_CHUNK));
        assert_eq!(chunks.concat(), long_text);
        let mut timer = SleepTimer::default();
        timer.set_mode(TtsTimerMode::EndOfChapter);
        assert!(timer.remaining_seconds.is_none());
        timer.set_mode(TtsTimerMode::Minutes(15));
        assert_eq!(timer.remaining_seconds, Some(15 * 60));
        timer.reset();
        assert!(!timer.expired);
        timer.set_mode(TtsTimerMode::Minutes(1));
        timer.remaining_seconds = Some(1);
        assert!(timer.tick_second());
        assert!(matches!(on_chapter_finished(TtsTimerMode::EndOfChapter, 0), ChapterAdvance::StopEndOfChapter));
        assert!(matches!(on_chapter_finished(TtsTimerMode::Off, 1), ChapterAdvance::Next { backoff_ms: 2000, .. }));
    }
}
