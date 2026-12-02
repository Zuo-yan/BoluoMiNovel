//! Software frame for phone and tablet.
//! Cards are a translucent surface over the OLED canvas. That is the same
//! accent and dark palette as the Kotlin app; it is not a Haze blur.

use boluomi_core::reader::PageTurnStyle;
use boluomi_core::theme::{self, Rgba, ThemeMode};

use crate::font::Typeface;
use crate::model::{Action, Hit, Screen, ViewModel};

#[derive(Clone)]
pub struct Frame {
    pub width: i32,
    pub height: i32,
    pub pixels: Vec<u8>,
    pub hits: Vec<Hit>,
}

pub fn draw(view: &ViewModel, font: &mut Typeface, width: i32, height: i32) -> Frame {
    let palette = theme::palette(if view.dark { ThemeMode::Dark } else { ThemeMode::Light }, view.dark, view.accent);
    let mut pixels = vec![0u8; (width * height * 4) as usize];
    fill(&mut pixels, width, height, 0, 0, width, height, palette.canvas);
    let mut hits = Vec::new();
    let rail = if view.rail { 112 } else { 0 };
    let bottom = if view.rail { 0 } else { 78 };
    let top = 64;
    fill(&mut pixels, width, height, 0, 0, width, top, palette.surface);
    text(font, &mut pixels, width, height, 20 + rail, 42, 22.0, palette.text, &format!("菡萝蜜 · {}", view.title));
    if !view.screen.root() {
        button(font, &mut pixels, width, height, &mut hits, 12, 14, "返回", &palette.accent, Action::Back);
    }
    if view.rail {
        fill(&mut pixels, width, height, 0, top, rail, height - top, palette.surface.mix(palette.canvas, 0.35));
        draw_nav(font, &mut pixels, width, height, &mut hits, view, 8, top + 16, rail - 16, true, &palette);
    } else {
        fill(&mut pixels, width, height, 0, height - bottom, width, bottom, palette.surface);
        draw_nav(font, &mut pixels, width, height, &mut hits, view, 8, height - bottom + 10, width - 16, false, &palette);
    }
    let content_top = top + 12;
    let content_bottom = height - bottom - 8;
    let content_left = rail + 16;
    let content_width = width - content_left - 16;
    if view.screen == Screen::Reader {
        draw_reader(font, &mut pixels, width, height, &mut hits, view, content_left, content_top, content_width, content_bottom - content_top);
    } else {
        let mut y = content_top;
        for line in &view.lines {
            let card_h = 52;
            if y + card_h > content_bottom - 56 {
                break;
            }
            fill(&mut pixels, width, height, content_left, y, content_width, card_h, palette.surface.mix(palette.accent, 0.08));
            let label = match &line.badge {
                Some(badge) => format!("{badge} {}", line.text),
                None => line.text.clone(),
            };
            text(font, &mut pixels, width, height, content_left + 12, y + 34, 18.0, palette.text, &label);
            if let Some(action) = &line.action {
                hits.push(Hit { x: content_left, y, w: content_width, h: card_h, action: action.clone() });
            }
            y += card_h + 8;
        }
        let mut x = content_left;
        let mut by = (content_bottom - 48).max(y);
        for button_item in &view.buttons {
            let width_needed = 28 + button_item.label.chars().count() as i32 * 18;
            if x + width_needed > content_left + content_width {
                x = content_left;
                by += 52;
            }
            if by + 44 > content_bottom {
                break;
            }
            button(font, &mut pixels, width, height, &mut hits, x, by, &button_item.label, &palette.accent, button_item.action.clone());
            x += width_needed + 8;
        }
    }
    text(font, &mut pixels, width, height, content_left, height - bottom - 4, 14.0, palette.secondary, &view.status);
    Frame { width, height, pixels, hits }
}

fn draw_reader(font: &mut Typeface, pixels: &mut [u8], width: i32, height: i32, hits: &mut Vec<Hit>, view: &ViewModel, x: i32, y: i32, w: i32, h: i32) {
    let page_palette = theme::reader_palette(view.dark);
    fill(pixels, width, height, x, y, w, h, page_palette.background);
    let columns = view.reader_pages.len().max(1) as i32;
    let column_w = w / columns;
    for (index, page) in view.reader_pages.iter().enumerate() {
        let left = x + index as i32 * column_w + 12;
        text_block(font, pixels, width, height, left, y + 36, 20.0, page_palette.text, page, column_w - 24, h - 72);
    }
    if view.chrome {
        text(font, pixels, width, height, x + 12, y + 24, 14.0, page_palette.secondary, &format!("{} · {}", turn_name(view.reader_style), view.reader_progress));
    }
    let third = w / 3;
    hits.push(Hit { x, y, w: third, h, action: Action::Turn(false) });
    hits.push(Hit { x: x + third, y, w: third, h, action: Action::ToggleChrome });
    hits.push(Hit { x: x + third * 2, y, w: w - third * 2, h, action: Action::Turn(true) });
}

fn draw_nav(font: &mut Typeface, pixels: &mut [u8], width: i32, height: i32, hits: &mut Vec<Hit>, view: &ViewModel, x: i32, y: i32, w: i32, vertical: bool, palette: &theme::Palette) {
    let items = [
        ("书架", Screen::Shelf),
        ("发现", Screen::Discover),
        ("工坊", Screen::Studio),
        ("设置", Screen::Settings),
    ];
    for (index, (label, screen)) in items.iter().enumerate() {
        let (bx, by, bw, bh) = if vertical {
            (x, y + index as i32 * 64, w, 52)
        } else {
            let bw = w / 4;
            (x + index as i32 * bw, y, bw - 8, 52)
        };
        let color = if view.screen == *screen || view.screen.screen_group() == *screen { palette.accent } else { palette.surface };
        fill(pixels, width, height, bx, by, bw, bh, color);
        text(font, pixels, width, height, bx + 16, by + 34, 16.0, if view.screen == *screen { Rgba::rgb(0xFFFFFF) } else { palette.text }, label);
        hits.push(Hit { x: bx, y: by, w: bw, h: bh, action: Action::Nav(*screen) });
    }
}

fn button(font: &mut Typeface, pixels: &mut [u8], width: i32, height: i32, hits: &mut Vec<Hit>, x: i32, y: i32, label: &str, accent: &Rgba, action: Action) {
    let w = 24 + label.chars().count() as i32 * 18;
    fill(pixels, width, height, x, y, w, 40, *accent);
    text(font, pixels, width, height, x + 12, y + 28, 16.0, Rgba::rgb(0xFFFFFF), label);
    hits.push(Hit { x, y, w, h: 40, action });
}

fn text_block(font: &mut Typeface, pixels: &mut [u8], width: i32, height: i32, x: i32, y: i32, size: f32, color: Rgba, text_value: &str, max_width: i32, max_height: i32) {
    let mut cursor_x = x;
    let mut baseline = y;
    for ch in text_value.chars() {
        if ch == '\n' || cursor_x > x + max_width - size as i32 {
            cursor_x = x;
            baseline += (size + 8.0) as i32;
            if ch == '\n' {
                continue;
            }
        }
        if baseline > y + max_height {
            break;
        }
        let advance = font.blit(ch, size, cursor_x, baseline, [color.0, color.1, color.2, color.3], pixels, width, height);
        cursor_x += advance.ceil() as i32;
    }
}

fn text(font: &mut Typeface, pixels: &mut [u8], width: i32, height: i32, x: i32, baseline: i32, size: f32, color: Rgba, value: &str) {
    let mut cursor = x;
    for ch in value.chars() {
        if cursor > width - 8 {
            break;
        }
        let advance = font.blit(ch, size, cursor, baseline, [color.0, color.1, color.2, color.3], pixels, width, height);
        cursor += advance.ceil() as i32;
    }
}

fn fill(pixels: &mut [u8], width: i32, height: i32, x: i32, y: i32, w: i32, h: i32, color: Rgba) {
    for row in y.max(0)..(y + h).min(height) {
        for col in x.max(0)..(x + w).min(width) {
            let index = ((row * width + col) * 4) as usize;
            pixels[index] = color.0;
            pixels[index + 1] = color.1;
            pixels[index + 2] = color.2;
            pixels[index + 3] = color.3;
        }
    }
}

fn turn_name(style: PageTurnStyle) -> &'static str {
    match style {
        PageTurnStyle::Curl => "仿真翻页",
        PageTurnStyle::Cover => "覆盖平滑",
        PageTurnStyle::Scroll => "上下滚动",
    }
}

trait ScreenGroup {
    fn screen_group(self) -> Screen;
}

impl ScreenGroup for Screen {
    fn screen_group(self) -> Screen {
        match self {
            Screen::Detail | Screen::Reader | Screen::Comments | Screen::Comic => Screen::Shelf,
            Screen::Providers | Screen::Cloud | Screen::Companion => Screen::Settings,
            other => other,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{Action, NovelApp};

    #[test]
    fn phone_frame_draws_chinese_and_tablet_uses_a_rail() {
        let mut phone = NovelApp::demo(390, 844);
        assert!(phone.font.covers('书'));
        let frame = crate::render(&mut phone);
        let ink = frame.pixels.chunks(4).filter(|pixel| pixel[0] > 10 || pixel[1] > 10 || pixel[2] > 10).count();
        assert!(ink > 500, "frame should draw the shelf, ink={ink}");
        phone.tap(40, 800);
        assert_eq!(phone.screen, Screen::Shelf);
        phone.perform(Action::OpenBook(0));
        let reader = crate::render(&mut phone);
        assert!(reader.hits.iter().any(|hit| matches!(hit.action, Action::Turn(true))));
        let before = phone.page;
        phone.tap(360, 400);
        assert!(phone.page != before || phone.book().unwrap().chapter_index > 0);

        let mut tablet = NovelApp::demo(1280, 800);
        let view = tablet.view();
        assert!(view.tablet && view.rail);
        let frame = crate::render(&mut tablet);
        assert!(frame.hits.iter().any(|hit| matches!(hit.action, Action::Nav(Screen::Settings))));
    }
}
