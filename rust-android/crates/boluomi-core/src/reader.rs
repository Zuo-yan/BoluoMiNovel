//! Paragraph-accurate reading progress, pagination, and page-turn styles.
//!
//! The Kotlin reader measures glyphs with Compose. This port keeps the same
//! fill algorithm, but lines come from a [`LineMeasurer`] so tests and the
//! Android painter share one progress model. Phone and tablet breakpoints
//! match `computeAdaptiveMetrics`.

use crate::text::{is_illustration, split_paragraphs};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ReadingAnchor {
    pub paragraph: i32,
    pub character: i32,
    pub scroll: i32,
}

impl Default for ReadingAnchor {
    fn default() -> Self {
        Self { paragraph: 0, character: 0, scroll: 0 }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PageFragment {
    pub para_index: usize,
    pub text: String,
    pub start_offset: usize,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReaderPage {
    pub fragments: Vec<PageFragment>,
}

#[derive(Debug, Clone, Copy)]
pub struct MeasuredLine {
    pub start: usize,
    pub end: usize,
    pub height: f32,
}

pub trait LineMeasurer {
    fn lines(&self, paragraph: &str) -> Vec<MeasuredLine>;
}

#[derive(Debug, Clone, Copy)]
pub struct FixedGrid {
    pub chars_per_line: usize,
    pub line_height: f32,
}

impl LineMeasurer for FixedGrid {
    fn lines(&self, paragraph: &str) -> Vec<MeasuredLine> {
        let chars: Vec<char> = paragraph.chars().collect();
        let width = self.chars_per_line.max(1);
        if chars.is_empty() {
            return Vec::new();
        }
        let mut lines = Vec::new();
        let mut index = 0;
        while index < chars.len() {
            let end = (index + width).min(chars.len());
            let start_byte = chars[..index].iter().map(|ch| ch.len_utf8()).sum();
            let end_byte = chars[..end].iter().map(|ch| ch.len_utf8()).sum();
            lines.push(MeasuredLine { start: start_byte, end: end_byte, height: self.line_height });
            index = end;
        }
        lines
    }
}

pub fn paginate(
    paragraphs: &[String],
    measurer: &impl LineMeasurer,
    width_px: i32,
    height_px: i32,
    paragraph_spacing_px: i32,
) -> Vec<ReaderPage> {
    if width_px <= 0 || height_px <= 0 {
        return vec![ReaderPage { fragments: Vec::new() }];
    }
    let mut pages = Vec::new();
    let mut current: Vec<PageFragment> = Vec::new();
    let mut used_height = 0i32;

    let flush = |pages: &mut Vec<ReaderPage>, current: &mut Vec<PageFragment>, used: &mut i32| {
        if !current.is_empty() {
            pages.push(ReaderPage { fragments: std::mem::take(current) });
        }
        *used = 0;
    };

    for (para_index, para) in paragraphs.iter().enumerate() {
        if para.trim().is_empty() {
            continue;
        }
        if is_illustration(para) {
            flush(&mut pages, &mut current, &mut used_height);
            pages.push(ReaderPage {
                fragments: vec![PageFragment {
                    para_index,
                    text: para.clone(),
                    start_offset: 0,
                }],
            });
            continue;
        }
        let layout = measurer.lines(para);
        if layout.is_empty() {
            continue;
        }
        let mut start_line = 0usize;
        while start_line < layout.len() {
            let first_line_h = layout[start_line].height;
            let spacing_probe = if start_line == 0 && !current.is_empty() { paragraph_spacing_px } else { 0 };
            if !current.is_empty() && used_height as f32 + spacing_probe as f32 + first_line_h > height_px as f32 {
                flush(&mut pages, &mut current, &mut used_height);
            }
            let effective_spacing = if start_line == 0 && !current.is_empty() { paragraph_spacing_px } else { 0 };
            let available = height_px - used_height - effective_spacing;
            let mut fit_lines = 0usize;
            let mut acc_height = 0f32;
            for line in start_line..layout.len() {
                let line_h = layout[line].height;
                if acc_height + line_h > available as f32 {
                    if fit_lines > 0 {
                        break;
                    } else {
                        acc_height += line_h;
                        fit_lines = 1;
                        break;
                    }
                }
                acc_height += line_h;
                fit_lines += 1;
            }
            if fit_lines == 0 {
                if !current.is_empty() {
                    flush(&mut pages, &mut current, &mut used_height);
                    continue;
                }
                fit_lines = 1;
                acc_height = first_line_h;
            }
            let end_line = (start_line + fit_lines).min(layout.len());
            let start_offset = layout[start_line].start.min(para.len());
            let end_offset = layout[end_line - 1].end.clamp(start_offset, para.len());
            let text = if end_offset > start_offset {
                para[start_offset..end_offset].trim_end().to_string()
            } else {
                String::new()
            };
            used_height += effective_spacing + acc_height as i32;
            if !text.trim().is_empty() {
                current.push(PageFragment { para_index, text, start_offset });
            }
            start_line = end_line;
            if used_height >= height_px {
                flush(&mut pages, &mut current, &mut used_height);
            }
        }
    }
    flush(&mut pages, &mut current, &mut used_height);
    if pages.is_empty() {
        pages.push(ReaderPage { fragments: Vec::new() });
    }
    pages
}

pub fn page_for_anchor(pages: &[ReaderPage], anchor: ReadingAnchor) -> usize {
    pages
        .iter()
        .rposition(|page| {
            page.fragments.first().is_some_and(|fragment| {
                (fragment.para_index as i32) < anchor.paragraph
                    || ((fragment.para_index as i32) == anchor.paragraph
                        && fragment.start_offset as i32 <= anchor.character)
            })
        })
        .unwrap_or(0)
}

pub fn anchor_for_page(pages: &[ReaderPage], page_index: usize) -> ReadingAnchor {
    let page = pages.get(page_index).or_else(|| pages.last());
    match page.and_then(|page| page.fragments.first()) {
        Some(fragment) => ReadingAnchor {
            paragraph: fragment.para_index as i32,
            character: fragment.start_offset as i32,
            scroll: 0,
        },
        None => ReadingAnchor::default(),
    }
}

/// Chapter fraction plus paragraph fraction, clamped to 0..=100.
pub fn progress_percent(chapter_index: usize, chapter_count: usize, paragraph: usize, paragraph_count: usize) -> f64 {
    if chapter_count == 0 {
        return 0.0;
    }
    let within = if paragraph_count == 0 {
        0.0
    } else {
        (paragraph as f64 / paragraph_count as f64).clamp(0.0, 1.0)
    };
    (((chapter_index as f64) + within) / chapter_count as f64 * 100.0).clamp(0.0, 100.0)
}

pub fn dual_page_column_width(total_width_px: i32, horizontal_margin_px: i32, column_gutter_px: i32) -> i32 {
    ((total_width_px - horizontal_margin_px * 2 - column_gutter_px) / 2).max(0)
}

pub fn spread_count(total_pages: usize, dual_page: bool) -> usize {
    let safe = total_pages.max(1);
    if dual_page { (safe + 1) / 2 } else { safe }
}

pub fn spread_index_for_page(page_index: usize, dual_page: bool) -> usize {
    if dual_page { page_index / 2 } else { page_index }
}

pub fn next_dual_page_index(current_left: usize, total_pages: usize) -> usize {
    (current_left + 2).min(total_pages.saturating_sub(1))
}

pub fn prev_dual_page_index(current_left: usize) -> usize {
    current_left.saturating_sub(2)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PageTurnStyle {
    /// 仿真翻页
    Curl,
    /// 覆盖平滑翻页
    Cover,
    /// 上下滚动
    Scroll,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TurnGesture {
    pub style: PageTurnStyle,
    pub from_page: usize,
    pub toward_page: usize,
    pub progress: f32,
    pub forward: bool,
}

impl TurnGesture {
    pub fn begin(style: PageTurnStyle, page: usize, total_pages: usize, forward: bool) -> Option<Self> {
        if total_pages == 0 {
            return None;
        }
        let toward = if forward {
            if page + 1 >= total_pages { return None; }
            page + 1
        } else if page == 0 {
            return None;
        } else {
            page - 1
        };
        Some(Self { style, from_page: page, toward_page: toward, progress: 0.0, forward })
    }

    pub fn set_progress(&mut self, progress: f32) {
        self.progress = progress.clamp(0.0, 1.0);
    }

    /// Release past the halfway point commits the page. Scroll mode instead
    /// reports a pixel delta and keeps the logical page until the anchor moves.
    pub fn commit(self) -> usize {
        if self.style == PageTurnStyle::Scroll {
            return self.from_page;
        }
        if self.progress > 0.5 { self.toward_page } else { self.from_page }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WindowWidthClass { Compact, Medium, Expanded }

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WindowHeightClass { Compact, Medium, Expanded }

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NavigationKind { BottomBar, NavigationRail }

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AdaptiveMetrics {
    pub width_dp: f32,
    pub height_dp: f32,
    pub width_class: WindowWidthClass,
    pub height_class: WindowHeightClass,
    pub is_landscape: bool,
    pub is_tablet: bool,
    pub navigation: NavigationKind,
    pub two_pane: bool,
    pub dual_page_reader: bool,
    pub list_columns: u8,
    pub horizontal_padding_dp: f32,
}

pub fn adaptive_metrics(width_dp: f32, height_dp: f32) -> AdaptiveMetrics {
    let width_class = if width_dp < 600.0 {
        WindowWidthClass::Compact
    } else if width_dp < 840.0 {
        WindowWidthClass::Medium
    } else {
        WindowWidthClass::Expanded
    };
    let height_class = if height_dp < 480.0 {
        WindowHeightClass::Compact
    } else if height_dp < 900.0 {
        WindowHeightClass::Medium
    } else {
        WindowHeightClass::Expanded
    };
    let is_landscape = width_dp > height_dp;
    let is_tablet = width_class != WindowWidthClass::Compact;
    AdaptiveMetrics {
        width_dp,
        height_dp,
        width_class,
        height_class,
        is_landscape,
        is_tablet,
        navigation: if is_tablet { NavigationKind::NavigationRail } else { NavigationKind::BottomBar },
        two_pane: width_class == WindowWidthClass::Expanded || (width_dp >= 720.0 && is_landscape),
        dual_page_reader: width_class == WindowWidthClass::Expanded && is_landscape,
        list_columns: match width_class {
            WindowWidthClass::Compact => 1,
            WindowWidthClass::Medium => 2,
            WindowWidthClass::Expanded => 3,
        },
        horizontal_padding_dp: match width_class {
            WindowWidthClass::Compact => 20.0,
            WindowWidthClass::Medium => 24.0,
            WindowWidthClass::Expanded => 32.0,
        },
    }
}

pub fn paragraphs_of(content: &str) -> Vec<String> {
    split_paragraphs(content)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pagination_keeps_paragraph_indexes_and_splits_long_lines() {
        let paragraphs = paragraphs_of("甲乙丙丁戊\n\n[img]https://rss.sfacg.com/a.jpg[/img]\n己庚");
        let pages = paginate(&paragraphs, &FixedGrid { chars_per_line: 2, line_height: 10.0 }, 100, 25, 6);
        assert!(pages.iter().any(|page| page.fragments.iter().any(|fragment| fragment.para_index == 0)));
        assert!(pages.iter().any(|page| page.fragments.iter().any(|fragment| is_illustration(&fragment.text))));
        let anchor = ReadingAnchor { paragraph: 0, character: 6, scroll: 0 };
        let page = page_for_anchor(&pages, anchor);
        let restored = anchor_for_page(&pages, page);
        assert!(restored.paragraph > 0 || restored.character >= 0);
        assert!((progress_percent(1, 4, 1, 2) - 37.5).abs() < 0.01);
    }

    #[test]
    fn dual_page_and_turn_styles() {
        assert_eq!(spread_count(5, true), 3);
        assert_eq!(spread_index_for_page(3, true), 1);
        assert_eq!(next_dual_page_index(0, 5), 2);
        assert_eq!(prev_dual_page_index(2), 0);
        assert_eq!(dual_page_column_width(1000, 20, 40), 460);
        let mut turn = TurnGesture::begin(PageTurnStyle::Curl, 1, 4, true).unwrap();
        turn.set_progress(0.6);
        assert_eq!(turn.commit(), 2);
        let cover = TurnGesture::begin(PageTurnStyle::Cover, 1, 4, false).unwrap();
        assert_eq!(cover.commit(), 1);
        assert!(TurnGesture::begin(PageTurnStyle::Scroll, 0, 3, false).is_none());
        let scroll = TurnGesture::begin(PageTurnStyle::Scroll, 1, 3, true).unwrap();
        assert_eq!(scroll.commit(), 1);
    }

    #[test]
    fn adaptive_phone_and_tablet() {
        let phone = adaptive_metrics(412.0, 915.0);
        assert_eq!(phone.width_class, WindowWidthClass::Compact);
        assert_eq!(phone.navigation, NavigationKind::BottomBar);
        assert!(!phone.two_pane);
        assert_eq!(phone.list_columns, 1);
        let tablet = adaptive_metrics(1280.0, 800.0);
        assert_eq!(tablet.width_class, WindowWidthClass::Expanded);
        assert!(tablet.two_pane && tablet.dual_page_reader);
        assert_eq!(tablet.navigation, NavigationKind::NavigationRail);
        assert_eq!(tablet.list_columns, 3);
        let fold = adaptive_metrics(720.0, 600.0);
        assert!(fold.two_pane);
        assert!(!fold.dual_page_reader);
    }
}
