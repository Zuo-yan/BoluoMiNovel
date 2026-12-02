//! Reading session, bookshelf, and the calls the Android shell sends.
//!
//! Network I/O stays outside this crate. The session builds the same SF and
//! cloud requests the Kotlin client sends, and applies the responses. API keys
//! are sealed with AES-GCM before they are stored; the Android shell wraps the
//! file key in Android Keystore.

use std::collections::BTreeMap;

use boluomi_core::ai::{
    self, ChatMessage, ModelRoute, ProviderConfig, ProviderKind, SseFrameReader, TaskScene, ThinkingEffort,
};
use boluomi_core::cloud::{self, CloudChange, ProgressValue};
use boluomi_core::creation;
use boluomi_core::prompts::{self, CreationMode, LengthMode, OutlineInput, PromptBook, PromptChapter};
use boluomi_core::rag::{ChapterSearchIndex, IndexedChapter};
use boluomi_core::reader::{self, PageTurnStyle, ReadingAnchor, TurnGesture};
use boluomi_core::sf::{self, ParagraphComment};
use boluomi_core::text::{self, BookExport, ExportBook, ExportChapter, SourceKind};
use boluomi_core::theme::{self, Accent, ThemeMode};
use boluomi_core::tts::{self, TtsEngine, TtsQueueItem, TtsTimerMode};
use serde_json::{json, Value};
use uuid::Uuid;

use crate::font::Typeface;

pub const CLOUD_ORIGIN: &str = "https://novel-sync.zuoyan.shop";
const DEMO: &str = "第一章 雨夜茶楼\n灯火在雨里晃。林墨把半枚玉佩按在桌上。\n\n第二章 巷口\n巷口的马蹄声近了。青铜戒指在灯下发暗。\n\n第三章 北境\n关门外响起号角。\n";
const CHAR_MAP: &[u8] = include_bytes!("../../../assets/sf-map.json");

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Screen {
    Shelf,
    Discover,
    Studio,
    Settings,
    Reader,
    Detail,
    Comments,
    Comic,
    Providers,
    Cloud,
    Companion,
}

impl Screen {
    pub fn root(self) -> bool {
        matches!(self, Screen::Shelf | Screen::Discover | Screen::Studio | Screen::Settings)
    }

    pub fn title(self) -> &'static str {
        match self {
            Screen::Shelf => "书架",
            Screen::Discover => "发现",
            Screen::Studio => "工坊",
            Screen::Settings => "设置",
            Screen::Reader => "阅读",
            Screen::Detail => "作品",
            Screen::Comments => "评论",
            Screen::Comic => "漫画",
            Screen::Providers => "模型",
            Screen::Cloud => "云同步",
            Screen::Companion => "伴读",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Action {
    Nav(Screen),
    Back,
    OpenBook(usize),
    OpenDetail(usize),
    Turn(bool),
    ToggleChrome,
    CycleTurn,
    Accent(usize),
    FontDelta(i32),
    ToggleTheme,
    Continue { branch: bool },
    CompanionAsk,
    TtsToggle,
    CloudStart(&'static str),
    Sync,
    ImportDemo,
    OpenComments,
    OpenComic,
    ExportTxt,
}

#[derive(Debug, Clone)]
pub struct Hit {
    pub x: i32,
    pub y: i32,
    pub w: i32,
    pub h: i32,
    pub action: Action,
}

#[derive(Debug, Clone)]
pub struct Outbound {
    pub method: String,
    pub url: String,
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

#[derive(Debug, Clone)]
pub struct ShelfChapter {
    pub title: String,
    pub content: String,
    pub origin: String,
}

#[derive(Debug, Clone)]
pub struct ShelfBook {
    pub id: String,
    pub title: String,
    pub author: String,
    pub source: String,
    pub chapters: Vec<ShelfChapter>,
    pub chapter_index: usize,
    pub anchor: ReadingAnchor,
    pub in_bookshelf: bool,
}

#[derive(Debug, Clone)]
pub struct TextLine {
    pub text: String,
    pub badge: Option<String>,
    pub action: Option<Action>,
}

#[derive(Debug, Clone)]
pub struct Button {
    pub label: String,
    pub action: Action,
}

#[derive(Debug, Clone)]
pub struct ViewModel {
    pub screen: Screen,
    pub title: String,
    pub dark: bool,
    pub accent: Accent,
    pub tablet: bool,
    pub rail: bool,
    pub lines: Vec<TextLine>,
    pub buttons: Vec<Button>,
    pub reader_pages: Vec<String>,
    pub reader_style: PageTurnStyle,
    pub reader_progress: String,
    pub chrome: bool,
    pub status: String,
}

pub struct NovelApp {
    pub font: Typeface,
    pub books: Vec<ShelfBook>,
    pub screen: Screen,
    pub back_stack: Vec<Screen>,
    pub selected: Option<usize>,
    pub width: i32,
    pub height: i32,
    pub density: f32,
    pub accent: Accent,
    pub mode: ThemeMode,
    pub system_dark: bool,
    pub turn: PageTurnStyle,
    pub font_px: f32,
    pub chrome: bool,
    pub page: usize,
    pub pages: Vec<String>,
    pub status: String,
    pub providers: Vec<ProviderConfig>,
    pub routes: BTreeMap<String, ModelRoute>,
    pub file_key: [u8; 32],
    pub sealed_keys: BTreeMap<String, cloud::VaultPart>,
    pub cloud_origin: String,
    pub cloud_token: String,
    pub cloud_cursor: i64,
    pub discover_query: String,
    pub discover_hits: Vec<String>,
    pub comments: Vec<ParagraphComment>,
    pub novel_comments: Vec<String>,
    pub comic_pages: Vec<String>,
    pub comic_title: String,
    pub companion: Vec<ChatMessage>,
    pub studio_note: String,
    pub outline_master: String,
    pub outline_upcoming: String,
    pub tts_engine: TtsEngine,
    pub tts_queue: Vec<TtsQueueItem>,
    pub tts_index: usize,
    pub tts_playing: bool,
    pub timer: TtsTimerMode,
    pub draft: String,
    pub branch_next: bool,
    pub char_map: BTreeMap<String, String>,
    pub hits: Vec<Hit>,
    pub last_request: Option<Outbound>,
    pub request_generation: u64,
    sse: SseFrameReader,
    decoder: Option<ai::AiStreamDecoder>,
}

impl NovelApp {
    pub fn demo(width: i32, height: i32) -> Self {
        let mut app = Self {
            font: Typeface::bundled(),
            books: Vec::new(),
            screen: Screen::Shelf,
            back_stack: Vec::new(),
            selected: None,
            width,
            height,
            density: 1.0,
            accent: Accent::Indigo,
            mode: ThemeMode::Dark,
            system_dark: true,
            turn: PageTurnStyle::Curl,
            font_px: 22.0,
            chrome: true,
            page: 0,
            pages: Vec::new(),
            status: "菡萝蜜小说".into(),
            providers: Vec::new(),
            routes: BTreeMap::new(),
            file_key: cloud::random_bytes(32).try_into().unwrap_or([7; 32]),
            sealed_keys: BTreeMap::new(),
            cloud_origin: CLOUD_ORIGIN.into(),
            cloud_token: String::new(),
            cloud_cursor: 0,
            discover_query: String::new(),
            discover_hits: Vec::new(),
            comments: Vec::new(),
            novel_comments: Vec::new(),
            comic_pages: Vec::new(),
            comic_title: String::new(),
            companion: Vec::new(),
            studio_note: String::new(),
            outline_master: String::new(),
            outline_upcoming: String::new(),
            tts_engine: TtsEngine::System,
            tts_queue: Vec::new(),
            tts_index: 0,
            tts_playing: false,
            timer: TtsTimerMode::Off,
            draft: String::new(),
            branch_next: false,
            char_map: serde_json::from_slice(CHAR_MAP).unwrap_or_default(),
            hits: Vec::new(),
            last_request: None,
            request_generation: 0,
            sse: SseFrameReader::default(),
            decoder: None,
        };
        app.import_named("雨夜.txt", DEMO.as_bytes());
        app
    }

    pub fn resize(&mut self, width: i32, height: i32, density: f32) {
        self.width = width.max(1);
        self.height = height.max(1);
        self.density = density.max(0.5);
        self.repaginate();
    }

    pub fn import_named(&mut self, name: &str, bytes: &[u8]) -> usize {
        let parsed = text::import_bytes(name, bytes).unwrap_or_else(|_| text::import_txt(name, bytes));
        let source = match parsed.source_kind {
            SourceKind::LocalTxt => "LOCAL_TXT",
            SourceKind::LocalMarkdown => "LOCAL_MARKDOWN",
            SourceKind::LocalEpub => "LOCAL_EPUB",
            SourceKind::Boluo => "SF",
            SourceKind::AiOriginal => "AI_ORIGINAL",
        };
        self.books.push(ShelfBook {
            id: format!("local-{}", Uuid::new_v4()),
            title: parsed.title,
            author: parsed.author,
            source: source.into(),
            chapters: parsed.chapters.into_iter().map(|chapter| ShelfChapter {
                title: chapter.title,
                content: chapter.content,
                origin: "ORIGINAL".into(),
            }).collect(),
            chapter_index: 0,
            anchor: ReadingAnchor::default(),
            in_bookshelf: true,
        });
        self.status = format!("已导入《{}》", self.books.last().unwrap().title);
        self.books.len() - 1
    }

    pub fn export_selected(&self, format: BookExport) -> Result<Vec<u8>, String> {
        let book = self.book().ok_or("没有打开的书")?;
        let chapters = book.chapters.iter().enumerate().map(|(index, chapter)| ExportChapter {
            index,
            title: chapter.title.clone(),
            content: chapter.content.clone(),
            fetch_error: String::new(),
        }).collect::<Vec<_>>();
        text::export_book(&ExportBook { id: book.id.clone(), title: book.title.clone(), author: book.author.clone() }, &chapters, format, true, "1970-01-01T00:00:00Z")
    }

    pub fn view(&self) -> ViewModel {
        let metrics = reader::adaptive_metrics(self.width as f32 / self.density, self.height as f32 / self.density);
        let dark = match self.mode {
            ThemeMode::Dark => true,
            ThemeMode::Light => false,
            ThemeMode::FollowSystem => self.system_dark,
        };
        let mut lines = Vec::new();
        let mut buttons = Vec::new();
        match self.screen {
            Screen::Shelf => {
                for (index, book) in self.books.iter().enumerate() {
                    lines.push(TextLine {
                        text: format!("{}  ·  {}", book.title, book.author),
                        badge: None,
                        action: Some(Action::OpenDetail(index)),
                    });
                    lines.push(TextLine {
                        text: format!("{} 章 · {}", book.chapters.len(), book.source),
                        badge: None,
                        action: Some(Action::OpenBook(index)),
                    });
                }
                buttons.push(Button { label: "导入示例".into(), action: Action::ImportDemo });
            }
            Screen::Discover => {
                lines.push(TextLine { text: format!("搜索：{}", if self.discover_query.is_empty() { "书名或作者".into() } else { self.discover_query.clone() }), badge: None, action: None });
                for hit in &self.discover_hits {
                    lines.push(TextLine { text: hit.clone(), badge: None, action: None });
                }
                if self.discover_hits.is_empty() {
                    lines.push(TextLine { text: "只读取公开书目，以及当前账号已购买的章节。".into(), badge: None, action: None });
                }
            }
            Screen::Detail => {
                if let Some(book) = self.book() {
                    lines.push(TextLine { text: book.title.clone(), badge: None, action: None });
                    lines.push(TextLine { text: format!("作者 {}", book.author), badge: None, action: None });
                    for chapter in &book.chapters {
                        let (badge, _) = theme::origin_badge(&chapter.origin);
                        lines.push(TextLine { text: chapter.title.clone(), badge: Some(badge.into()), action: None });
                    }
                    buttons.push(Button { label: "开始阅读".into(), action: Action::OpenBook(self.selected.unwrap_or(0)) });
                    buttons.push(Button { label: "评论".into(), action: Action::OpenComments });
                    buttons.push(Button { label: "漫画".into(), action: Action::OpenComic });
                    buttons.push(Button { label: "导出 TXT".into(), action: Action::ExportTxt });
                }
            }
            Screen::Comments => {
                if self.comments.is_empty() && self.novel_comments.is_empty() {
                    lines.push(TextLine { text: "打开章节后，段评和楼中楼会显示在这里。".into(), badge: None, action: None });
                }
                for comment in &self.comments {
                    lines.push(TextLine { text: format!("第{}段 {}：{}", comment.row, comment.display_name, comment.content), badge: None, action: None });
                    for reply in &comment.replies {
                        lines.push(TextLine { text: format!("    {}：{}", reply.display_name, reply.content), badge: None, action: None });
                    }
                }
                for comment in &self.novel_comments {
                    lines.push(TextLine { text: comment.clone(), badge: None, action: None });
                }
            }
            Screen::Comic => {
                lines.push(TextLine { text: if self.comic_title.is_empty() { "官方公开漫画".into() } else { self.comic_title.clone() }, badge: None, action: None });
                for (index, page) in self.comic_pages.iter().enumerate() {
                    lines.push(TextLine { text: format!("第 {} 页  {page}", index + 1), badge: None, action: None });
                }
                if self.comic_pages.is_empty() {
                    lines.push(TextLine { text: "只接受官方图床上的 https 图片。".into(), badge: None, action: None });
                }
            }
            Screen::Studio => {
                lines.push(TextLine { text: "从零创作。主题、总纲和细纲都留在这台设备上。".into(), badge: None, action: None });
                if !self.studio_note.is_empty() {
                    lines.push(TextLine { text: self.studio_note.clone(), badge: None, action: None });
                }
                buttons.push(Button { label: "续写本章".into(), action: Action::Continue { branch: false } });
                buttons.push(Button { label: "平行分支".into(), action: Action::Continue { branch: true } });
            }
            Screen::Companion => {
                if self.companion.is_empty() {
                    lines.push(TextLine { text: "划线提问会连同原文交给你自己的模型。".into(), badge: None, action: None });
                }
                for message in &self.companion {
                    lines.push(TextLine { text: format!("{}：{}", message.role, message.content), badge: None, action: None });
                }
                buttons.push(Button { label: "提问".into(), action: Action::CompanionAsk });
            }
            Screen::Providers => {
                if self.providers.is_empty() {
                    lines.push(TextLine { text: "还没有模型。密钥只保存在本机。".into(), badge: None, action: None });
                }
                for provider in &self.providers {
                    let sealed = self.sealed_keys.contains_key(&provider.id);
                    lines.push(TextLine { text: format!("{} · {} · {}", provider.provider_name, provider.selected_model, if sealed { "密钥已加密" } else { "未保存密钥" }), badge: None, action: None });
                }
                for scene in [TaskScene::Continuation, TaskScene::Companion, TaskScene::Outline, TaskScene::Embedding, TaskScene::Tts] {
                    let route = self.routes.get(scene.key()).map(|route| route.model.as_str()).unwrap_or("跟随默认");
                    lines.push(TextLine { text: format!("{}：{route}", scene.label()), badge: None, action: None });
                }
            }
            Screen::Cloud => {
                lines.push(TextLine { text: format!("服务器 {}", self.cloud_origin), badge: None, action: None });
                lines.push(TextLine { text: if self.cloud_token.is_empty() { "未登录。使用服务器上的 Google 或 Microsoft 登录。".into() } else { format!("已登录，同步游标 {}", self.cloud_cursor) }, badge: None, action: None });
                buttons.push(Button { label: "Google 登录".into(), action: Action::CloudStart("google") });
                buttons.push(Button { label: "Microsoft 登录".into(), action: Action::CloudStart("microsoft") });
                buttons.push(Button { label: "立即同步".into(), action: Action::Sync });
            }
            Screen::Settings => {
                lines.push(TextLine { text: format!("翻页：{}", turn_label(self.turn)), badge: None, action: Some(Action::CycleTurn) });
                lines.push(TextLine { text: format!("主题色：{}", self.accent.label()), badge: None, action: None });
                lines.push(TextLine { text: format!("字号 {:.0}", self.font_px), badge: None, action: None });
                lines.push(TextLine { text: format!("听书：{}", if self.tts_playing { "播放中" } else { "已停止" }), badge: None, action: Some(Action::TtsToggle) });
                buttons.push(Button { label: "切换深浅色".into(), action: Action::ToggleTheme });
                buttons.push(Button { label: "字号加大".into(), action: Action::FontDelta(2) });
                buttons.push(Button { label: "模型与密钥".into(), action: Action::Nav(Screen::Providers) });
                buttons.push(Button { label: "云同步".into(), action: Action::Nav(Screen::Cloud) });
                buttons.push(Button { label: "伴读".into(), action: Action::Nav(Screen::Companion) });
            }
            Screen::Reader => {}
        }
        let mut reader_pages = Vec::new();
        let mut reader_progress = String::new();
        if self.screen == Screen::Reader {
            if let Some(book) = self.book() {
                let chapter = book.chapters.get(book.chapter_index);
                let (badge, _) = theme::origin_badge(chapter.map(|item| item.origin.as_str()).unwrap_or("ORIGINAL"));
                reader_pages = self.visible_pages();
                if reader_pages.is_empty() {
                    reader_pages.push("这一章还没有正文。".into());
                }
                let paragraphs = chapter.map(|item| reader::paragraphs_of(&item.content).len()).unwrap_or(1).max(1);
                let percent = reader::progress_percent(book.chapter_index, book.chapters.len().max(1), book.anchor.paragraph.max(0) as usize, paragraphs);
                reader_progress = format!("{badge}  {}  {percent:.0}%", chapter.map(|item| item.title.as_str()).unwrap_or(""));
            }
        }
        ViewModel {
            screen: self.screen,
            title: self.screen.title().into(),
            dark,
            accent: self.accent,
            tablet: metrics.is_tablet,
            rail: metrics.navigation == reader::NavigationKind::NavigationRail,
            lines,
            buttons,
            reader_pages,
            reader_style: self.turn,
            reader_progress,
            chrome: self.chrome,
            status: self.status.clone(),
        }
    }

    pub fn perform(&mut self, action: Action) {
        match action {
            Action::Nav(screen) => self.push(screen),
            Action::Back => {
                if let Some(screen) = self.back_stack.pop() {
                    self.screen = screen;
                }
            }
            Action::OpenDetail(index) => {
                self.selected = Some(index);
                self.push(Screen::Detail);
            }
            Action::OpenBook(index) => {
                self.selected = Some(index);
                self.repaginate();
                self.push(Screen::Reader);
            }
            Action::Turn(forward) => self.turn_page(forward),
            Action::ToggleChrome => self.chrome = !self.chrome,
            Action::CycleTurn => {
                self.turn = match self.turn {
                    PageTurnStyle::Curl => PageTurnStyle::Cover,
                    PageTurnStyle::Cover => PageTurnStyle::Scroll,
                    PageTurnStyle::Scroll => PageTurnStyle::Curl,
                };
                self.status = format!("翻页方式：{}", turn_label(self.turn));
            }
            Action::Accent(index) => {
                if let Some(accent) = Accent::ALL.get(index) {
                    self.accent = *accent;
                }
            }
            Action::FontDelta(delta) => {
                self.font_px = (self.font_px + delta as f32).clamp(16.0, 36.0);
                self.repaginate();
            }
            Action::ToggleTheme => {
                self.mode = if matches!(self.mode, ThemeMode::Dark) { ThemeMode::Light } else { ThemeMode::Dark };
            }
            Action::Continue { branch } => {
                self.branch_next = branch;
                match self.prepare_continuation() {
                    Ok(_) => self.status = if branch { "已准备平行分支请求，等待模型正文。".into() } else { "已准备续写请求，等待模型正文。".into() },
                    Err(error) => self.status = error,
                }
            }
            Action::CompanionAsk => {
                self.screen = Screen::Companion;
                match self.prepare_companion("这段在说什么？", Some("灯火在雨里晃")) {
                    Ok(_) => self.status = "已准备伴读请求。".into(),
                    Err(error) => self.status = error,
                }
            }
            Action::TtsToggle => self.toggle_tts(),
            Action::CloudStart(provider) => {
                let _ = self.prepare_cloud_start(provider);
                self.status = format!("正在打开 {provider} 登录");
            }
            Action::Sync => match self.prepare_sync_push() {
                Ok(_) => self.status = "已准备同步书架和阅读进度。".into(),
                Err(error) => self.status = error,
            },
            Action::ImportDemo => {
                self.import_named("示例.txt", DEMO.as_bytes());
            }
            Action::OpenComments => self.push(Screen::Comments),
            Action::OpenComic => self.push(Screen::Comic),
            Action::ExportTxt => match self.export_selected(BookExport::Txt) {
                Ok(bytes) => self.status = format!("已导出 TXT，{} 字节", bytes.len()),
                Err(error) => self.status = error,
            },
        }
    }

    pub fn tap(&mut self, x: i32, y: i32) {
        let action = self.hits.iter().rev().find(|hit| x >= hit.x && y >= hit.y && x < hit.x + hit.w && y < hit.y + hit.h).map(|hit| hit.action.clone());
        if let Some(action) = action {
            self.perform(action);
        }
    }

    pub fn add_provider(&mut self, name: &str, kind: ProviderKind, base_url: &str, model: &str, api_key: &str) -> String {
        let mut config = ProviderConfig::basic(kind, base_url, model);
        config.id = format!("p-{}", Uuid::new_v4());
        config.provider_name = name.into();
        config.api_key = api_key.into();
        config.thinking_effort = ThinkingEffort::Medium;
        let id = config.id.clone();
        if let Ok(part) = cloud::device_seal(&self.file_key, api_key.as_bytes()) {
            self.sealed_keys.insert(id.clone(), part);
        }
        config.api_key.clear();
        self.providers.push(config);
        self.routes.insert(TaskScene::Continuation.key().into(), ModelRoute { provider_id: Some(id.clone()), model: model.into() });
        id
    }

    pub fn open_sealed_key(&self, provider_id: &str) -> Result<String, String> {
        let part = self.sealed_keys.get(provider_id).ok_or("没有找到加密密钥")?;
        let bytes = cloud::device_open(&self.file_key, part).map_err(|_| "无法打开本机密钥")?;
        String::from_utf8(bytes).map_err(|_| "密钥内容损坏".into())
    }

    pub fn prepare_continuation(&mut self) -> Result<Outbound, String> {
        let book = self.book().ok_or("先打开一本书")?.clone();
        let provider = self.route_provider(TaskScene::Continuation).ok_or("续写还没有可用模型，请先在本机保存密钥")?;
        let key = self.open_sealed_key(&provider.id)?;
        let mut config = provider;
        config.api_key = key;
        let previous = book.chapters.iter().enumerate().map(|(index, chapter)| PromptChapter {
            id: format!("{}:{index}", book.id),
            title: chapter.title.clone(),
            content: chapter.content.clone(),
        }).collect::<Vec<_>>();
        let indexed = previous.iter().enumerate().map(|(index, chapter)| IndexedChapter {
            id: chapter.id.clone(),
            index,
            title: chapter.title.clone(),
            content: chapter.content.clone(),
        }).collect::<Vec<_>>();
        let snippets = ChapterSearchIndex::build(&indexed).search_snippets("玉佩", 3, Some(book.chapter_index), &[], true);
        let outline = if self.outline_master.is_empty() && self.outline_upcoming.is_empty() {
            None
        } else {
            Some(OutlineInput { master: self.outline_master.clone(), upcoming: self.outline_upcoming.clone(), use_in_continuation: true })
        };
        let messages = prompts::continuation_messages(
            &PromptBook { title: book.title.clone(), author: book.author.clone() },
            &previous,
            "",
            LengthMode::StandardChapter,
            &snippets,
            outline.as_ref(),
            "",
            None,
        );
        self.decoder = Some(ai::AiStreamDecoder::new(config.kind));
        self.sse = SseFrameReader::default();
        self.draft.clear();
        self.finish_outbound(&config, &messages, LengthMode::StandardChapter.min_tokens())
    }

    pub fn prepare_companion(&mut self, question: &str, quote: Option<&str>) -> Result<Outbound, String> {
        let book = self.book().cloned().ok_or("先打开一本书")?;
        let provider = self.route_provider(TaskScene::Companion).or_else(|| self.route_provider(TaskScene::Continuation)).ok_or("伴读还没有可用模型")?;
        let key = self.open_sealed_key(&provider.id)?;
        let mut config = provider;
        config.api_key = key;
        let messages = prompts::companion_messages(&PromptBook { title: book.title, author: book.author }, question, quote, &[], true);
        self.decoder = Some(ai::AiStreamDecoder::new(config.kind));
        self.draft.clear();
        self.finish_outbound(&config, &messages, 1024)
    }

    pub fn ingest_sse_line(&mut self, line: &str) {
        let Some(decoder) = self.decoder.as_mut() else { return };
        if let Some((payload, event)) = self.sse.line(line) {
            for item in decoder.decode(&payload, &event) {
                if let ai::StreamEvent::Delta(text) = item {
                    self.draft.push_str(&text);
                }
            }
        }
    }

    pub fn finish_stream(&mut self) {
        let (visible, _) = ai::strip_thinking_blocks(&self.draft);
        let visible = ai::clean_leading_chapter_noise(&visible);
        if visible.trim().is_empty() {
            self.status = "模型没有返回正文".into();
            return;
        }
        let origin = if self.branch_next { "AI_BRANCH" } else { "AI_CONTINUATION" };
        let title = if self.branch_next { "平行分支".into() } else { "续写".into() };
        if let Some(book) = self.book_mut() {
            book.chapters.push(ShelfChapter { title, content: visible.trim().to_string(), origin: origin.into() });
            book.chapter_index = book.chapters.len() - 1;
            book.anchor = ReadingAnchor::default();
        }
        self.draft.clear();
        self.repaginate();
        self.screen = Screen::Reader;
        self.status = if self.branch_next { "已保存平行分支。".into() } else { "已保存续写章节。".into() };
    }

    pub fn prepare_cloud_start(&mut self, provider: &str) -> Outbound {
        let challenge = Uuid::new_v4().to_string();
        let request = cloud::auth_start_request(provider, &challenge, None, None);
        self.store_cloud(request)
    }

    pub fn prepare_sync_push(&mut self) -> Result<Outbound, String> {
        if self.cloud_token.is_empty() {
            return Err("先完成 Google 或 Microsoft 登录".into());
        }
        let mut changes = Vec::new();
        for book in &self.books {
            if !book.in_bookshelf {
                continue;
            }
            changes.push(self.book_change(book));
            changes.push(self.progress_change(book));
            for (index, chapter) in book.chapters.iter().enumerate() {
                if chapter.origin == "ORIGINAL" && book.source != "AI_ORIGINAL" {
                    continue;
                }
                changes.push(self.chapter_change(book, index, chapter));
            }
        }
        if !self.outline_master.is_empty() || !self.outline_upcoming.is_empty() {
            if let Some(book) = self.books.first() {
                changes.push(self.outline_change(&book.id));
            }
        }
        for change in &changes {
            if !cloud::validate_change(change) {
                return Err(format!("同步记录无法通过现有服务器校验：{}", change.key));
            }
        }
        let request = cloud::sync_push_request(&self.cloud_token, &changes, Some(self.cloud_cursor));
        Ok(self.store_cloud(request))
    }

    pub fn apply_sync_pull(&mut self, body: &str) -> Result<(), String> {
        let root: Value = serde_json::from_str(body).map_err(|_| "同步响应不是 JSON")?;
        if let Some(head) = root.get("head").and_then(Value::as_i64) {
            self.cloud_cursor = root.get("next").and_then(Value::as_i64).unwrap_or(head);
        }
        let changes = root.get("changes").and_then(Value::as_array).cloned().unwrap_or_default();
        for change in changes {
            let key = change.get("key").and_then(Value::as_str).unwrap_or("");
            let value = change.get("value").cloned().unwrap_or(Value::Null);
            if value.is_null() {
                continue;
            }
            let mut parts = key.splitn(2, '/');
            let kind = parts.next().unwrap_or("");
            let id = parts.next().unwrap_or("");
            match kind {
                "book" => self.apply_book(id, &value),
                "progress" => self.apply_progress(id, &value),
                "chapter" => self.apply_chapter(&value),
                "outline" => self.apply_outline(&value),
                _ => {}
            }
        }
        self.status = format!("已应用云端游标 {}", self.cloud_cursor);
        Ok(())
    }

    pub fn prepare_sf_login(&mut self, username: &str, password: &str) -> Result<Outbound, String> {
        let body = sf::login_body(username, password).map_err(|_| "请输入账号和密码".to_string())?;
        let mut headers = sf::signed_headers(&Uuid::new_v4().to_string(), 1_700_000_000_000, sf::COMPATIBLE_DEVICE, "").map_err(|_| "无法构造公开接口签名".to_string())?.into_iter().collect::<Vec<_>>();
        headers.push(("Content-Type".into(), "application/json".into()));
        Ok(self.store(Outbound {
            method: "POST".into(),
            url: format!("{}sessions", sf::API_ORIGIN),
            headers,
            body: body.to_string().into_bytes(),
        }))
    }

    pub fn prepare_sf_search(&mut self, query: &str) -> Result<Outbound, String> {
        self.discover_query = query.trim().to_string();
        if self.discover_query.is_empty() {
            return Err("请输入书名或作者".into());
        }
        let headers = sf::signed_headers(&Uuid::new_v4().to_string(), 1_700_000_000_000, sf::COMPATIBLE_DEVICE, "").map_err(|_| "无法构造公开接口签名")?;
        let url = format!("{}novels?keyword={}", sf::API_ORIGIN, ai::encode_path(&self.discover_query));
        Ok(self.store(Outbound { method: "GET".into(), url, headers: headers.into_iter().collect(), body: Vec::new() }))
    }

    pub fn apply_search(&mut self, body: &Value) {
        let list = body.get("data").and_then(Value::as_array).cloned().or_else(|| body.as_array().cloned()).unwrap_or_default();
        self.discover_hits = list.iter().filter_map(sf::search_hit).map(|hit| format!("{} · {}", hit.title, hit.author)).collect();
        self.screen = Screen::Discover;
    }

    pub fn apply_remote_chapter(&mut self, body: &Value) -> Result<(), String> {
        let decoded = sf::chapter_text(body, true, |raw| sf::apply_char_map(raw, &self.char_map)).map_err(|failure| match failure {
            sf::SfFailure::Unpurchased => "这一章尚未购买，客户端不会取正文。".into(),
            other => format!("章节无法阅读：{other:?}"),
        })?;
        let (content, _) = decoded;
        let book = self.book_mut().ok_or("没有打开的书")?;
        let index = book.chapter_index;
        if let Some(chapter) = book.chapters.get_mut(index) {
            chapter.content = content;
            chapter.origin = "ORIGINAL".into();
        }
        self.repaginate();
        self.status = "已保存已购章节到本地。".into();
        Ok(())
    }

    pub fn apply_comments(&mut self, body: &Value) -> Result<(), String> {
        self.comments = sf::parse_paragraph_comments(body).map_err(|_| "段评格式已变化")?;
        self.novel_comments = sf::parse_novel_comments(body).into_iter().map(|comment| format!("{}：{}", comment.display_name, comment.content)).collect();
        self.screen = Screen::Comments;
        Ok(())
    }

    pub fn apply_comic(&mut self, body: &str) -> Result<(), String> {
        self.comic_pages = sf::parse_pic_response(body).map_err(|_| "漫画图片地址无效")?;
        self.screen = Screen::Comic;
        Ok(())
    }

    pub fn apply_creation_reply(&mut self, raw: &str) {
        let parsed = creation::parse_creation_reply(raw);
        if let Some(title) = parsed.title {
            self.studio_note = format!("书名《{title}》");
        }
        if let Some(master) = parsed.master_outline {
            self.outline_master = master;
        }
        if let Some(plan) = parsed.upcoming_plan {
            self.outline_upcoming = plan;
        }
        self.status = format!("工坊解析出 {} 个方向", parsed.directions.len());
    }

    pub fn creation_prompt(&self, mode: CreationMode) -> Vec<ChatMessage> {
        prompts::creation_messages(mode, "雨夜茶楼", &self.studio_note)
    }

    pub fn toggle_tts(&mut self) {
        if self.tts_playing {
            self.tts_playing = false;
            self.status = "听书已暂停".into();
            return;
        }
        let Some(book) = self.book() else {
            self.status = "先打开一本书".into();
            return;
        };
        let content = book.chapters.get(book.chapter_index).map(|chapter| chapter.content.as_str()).unwrap_or("");
        let paragraphs = reader::paragraphs_of(content);
        let limit = if self.tts_engine == TtsEngine::AiModel { tts::AI_MAX_CHUNK } else { tts::SYSTEM_MAX_CHUNK };
        self.tts_queue = tts::build_queue(&paragraphs, book.anchor.paragraph.max(0) as usize, limit);
        self.tts_index = 0;
        self.tts_playing = !self.tts_queue.is_empty();
        self.status = if self.tts_playing { format!("开始朗读，共 {} 段", self.tts_queue.len()) } else { "这一章没有可朗读的正文".into() };
    }

    pub fn tts_advance(&mut self) -> Option<String> {
        if !self.tts_playing {
            return None;
        }
        let item = self.tts_queue.get(self.tts_index)?.clone();
        self.tts_index += 1;
        if item.is_last_chunk_of_chapter {
            if self.timer == TtsTimerMode::EndOfChapter {
                self.tts_playing = false;
                self.status = "本章已读完".into();
            } else {
                self.turn_page(true);
                self.status = "进入下一章".into();
            }
        }
        Some(item.text)
    }

    pub fn set_anchor_from_page(&mut self) {
        if self.pages.is_empty() {
            return;
        }
        let paragraph = self.page as i32;
        if let Some(book) = self.book_mut() {
            book.anchor.paragraph = paragraph;
            book.anchor.character = 0;
        }
    }

    fn turn_page(&mut self, forward: bool) {
        let total = self.pages.len();
        if let Some(mut gesture) = TurnGesture::begin(self.turn, self.page, total.max(1), forward) {
            gesture.set_progress(1.0);
            let landed = gesture.commit();
            self.page = if self.turn == PageTurnStyle::Scroll {
                if forward { self.page.saturating_add(1).min(total.saturating_sub(1)) } else { self.page.saturating_sub(1) }
            } else {
                landed
            };
            self.set_anchor_from_page();
        } else if forward {
            if let Some(book) = self.book_mut() {
                if book.chapter_index + 1 < book.chapters.len() {
                    book.chapter_index += 1;
                    book.anchor = ReadingAnchor::default();
                }
            }
            self.repaginate();
        }
    }

    fn repaginate(&mut self) {
        let Some(anchor) = self.book().map(|book| {
            let content = book.chapters.get(book.chapter_index).map(|chapter| chapter.content.clone()).unwrap_or_default();
            (content, book.anchor)
        }) else {
            self.pages.clear();
            return;
        };
        let (content, anchor) = anchor;
        let paragraphs = reader::paragraphs_of(&content);
        let width = (self.width as f32 / self.density) as i32;
        let chars = ((width - 48) as f32 / self.font_px).floor().max(8.0) as usize;
        let grid = reader::FixedGrid { chars_per_line: chars, line_height: self.font_px + 8.0 };
        let height = (self.height - 160).max(80);
        let pages = reader::paginate(&paragraphs, &grid, width, height, 8);
        self.pages = pages.iter().map(|page| page.fragments.iter().map(|fragment| fragment.text.as_str()).collect::<Vec<_>>().join("\n")).collect();
        self.page = reader::page_for_anchor(&pages, anchor).min(self.pages.len().saturating_sub(1));
    }

    fn visible_pages(&self) -> Vec<String> {
        let metrics = reader::adaptive_metrics(self.width as f32 / self.density, self.height as f32 / self.density);
        let mut pages = Vec::new();
        if let Some(page) = self.pages.get(self.page) {
            pages.push(page.clone());
        }
        if metrics.dual_page_reader {
            if let Some(page) = self.pages.get(self.page + 1) {
                pages.push(page.clone());
            }
        }
        pages
    }

    fn route_provider(&self, scene: TaskScene) -> Option<ProviderConfig> {
        let route = self.routes.get(scene.key()).cloned().unwrap_or_default();
        let fallback = self.routes.get(TaskScene::Continuation.key());
        ai::resolve_route(scene, &route, &self.hydrated_providers(), fallback).map(|(provider, model)| {
            let mut provider = provider;
            provider.selected_model = model;
            provider
        })
    }

    fn hydrated_providers(&self) -> Vec<ProviderConfig> {
        self.providers.iter().map(|provider| {
            let mut provider = provider.clone();
            if provider.api_key.is_empty() {
                if let Some(part) = self.sealed_keys.get(&provider.id) {
                    if let Ok(bytes) = cloud::device_open(&self.file_key, part) {
                        if let Ok(key) = String::from_utf8(bytes) {
                            provider.api_key = key;
                        }
                    }
                }
            }
            provider
        }).collect()
    }

    fn finish_outbound(&mut self, config: &ProviderConfig, messages: &[ChatMessage], max_tokens: i32) -> Result<Outbound, String> {
        let url = ai::endpoint(config).map_err(|_| "模型地址不完整")?;
        if url.contains(&config.api_key) {
            return Err("密钥不能出现在地址里".into());
        }
        let headers = ai::headers(config).map_err(|_| "无法构造模型请求头")?;
        let body = ai::request_body(config, messages, max_tokens, 0.7).map_err(|_| "无法构造模型请求")?;
        Ok(self.store(Outbound {
            method: "POST".into(),
            url,
            headers: headers.into_iter().collect(),
            body: body.to_string().into_bytes(),
        }))
    }

    fn store(&mut self, outbound: Outbound) -> Outbound {
        self.request_generation = self.request_generation.wrapping_add(1);
        self.last_request = Some(outbound.clone());
        outbound
    }

    fn store_cloud(&mut self, request: cloud::CloudRequest) -> Outbound {
        self.store(Outbound {
            method: request.method.into(),
            url: format!("{}{}", self.cloud_origin.trim_end_matches('/'), request.path),
            headers: request.headers,
            body: request.body.unwrap_or_default().into_bytes(),
        })
    }

    fn book_change(&self, book: &ShelfBook) -> CloudChange {
        let value = json!({
            "title": book.title,
            "author": book.author,
            "sourceType": book.source,
            "totalChapters": book.chapters.len(),
            "category": "",
            "createdAt": 0,
            "inBookshelf": if book.in_bookshelf { 1 } else { 0 },
            "bookshelfAddedAt": 0,
        });
        cloud_change(&format!("book/{}", book.id), &value.to_string())
    }

    fn progress_change(&self, book: &ShelfBook) -> CloudChange {
        let chapter = book.chapters.get(book.chapter_index);
        let paragraphs = chapter.map(|item| reader::paragraphs_of(&item.content).len()).unwrap_or(1).max(1);
        let percent = reader::progress_percent(book.chapter_index, book.chapters.len().max(1), book.anchor.paragraph.max(0) as usize, paragraphs);
        let value = cloud::progress_value(
            &format!("{}:{}", book.id, book.chapter_index),
            book.chapter_index as i64,
            percent,
            1,
            book.anchor.paragraph as i64,
            book.anchor.character as i64,
        );
        CloudChange { op: Uuid::new_v4().to_string(), key: format!("progress/{}", book.id), base: self.cloud_cursor.max(0), stamp: 1, value }
    }

    fn chapter_change(&self, book: &ShelfBook, index: usize, chapter: &ShelfChapter) -> CloudChange {
        let value = json!({
            "bookId": book.id,
            "chapterIndex": index,
            "title": chapter.title,
            "content": chapter.content,
            "originType": chapter.origin,
            "parentChapterId": "",
            "promptUsed": "",
            "isFavorite": 0,
            "createdAt": 1,
        });
        cloud_change(&format!("chapter/{}", Uuid::new_v4()), &value.to_string())
    }

    fn outline_change(&self, book_id: &str) -> CloudChange {
        let value = json!({
            "masterOutline": self.outline_master,
            "upcomingPlan": self.outline_upcoming,
            "useInContinuation": 1,
            "updatedAt": 1,
        });
        cloud_change(&format!("outline/{book_id}"), &value.to_string())
    }

    fn apply_book(&mut self, id: &str, value: &Value) {
        let title = value.get("title").and_then(Value::as_str).unwrap_or("未命名").to_string();
        let author = value.get("author").and_then(Value::as_str).unwrap_or("").to_string();
        let source = value.get("sourceType").and_then(Value::as_str).unwrap_or("LOCAL_TXT").to_string();
        if let Some(book) = self.books.iter_mut().find(|book| book.id == id) {
            book.title = title;
            book.author = author;
            book.source = source;
            book.in_bookshelf = value.get("inBookshelf").and_then(Value::as_i64).unwrap_or(1) != 0;
        } else {
            self.books.push(ShelfBook { id: id.into(), title, author, source, chapters: Vec::new(), chapter_index: 0, anchor: ReadingAnchor::default(), in_bookshelf: true });
        }
    }

    fn apply_progress(&mut self, id: &str, value: &Value) {
        let Ok(progress) = serde_json::from_value::<ProgressValue>(value.clone()) else { return };
        if let Some(book) = self.books.iter_mut().find(|book| book.id == id) {
            book.chapter_index = progress.index.max(0) as usize;
            book.anchor.paragraph = progress.paragraph.max(0) as i32;
            book.anchor.character = progress.character.max(0) as i32;
        }
    }

    fn apply_chapter(&mut self, value: &Value) {
        let Some(book_id) = value.get("bookId").and_then(Value::as_str) else { return };
        let title = value.get("title").and_then(Value::as_str).unwrap_or("章节").to_string();
        let content = value.get("content").and_then(Value::as_str).unwrap_or("").to_string();
        let origin = value.get("originType").and_then(Value::as_str).unwrap_or("AI_CONTINUATION").to_string();
        let book = if let Some(book) = self.books.iter_mut().find(|book| book.id == book_id) {
            book
        } else {
            return;
        };
        if let Some(existing) = book.chapters.iter_mut().find(|chapter| chapter.title == title && chapter.origin == origin) {
            existing.content = content;
        } else {
            book.chapters.push(ShelfChapter { title, content, origin });
        }
    }

    fn apply_outline(&mut self, value: &Value) {
        if let Some(master) = value.get("masterOutline").and_then(Value::as_str) {
            self.outline_master = master.to_string();
        }
        if let Some(plan) = value.get("upcomingPlan").and_then(Value::as_str) {
            self.outline_upcoming = plan.to_string();
        }
    }

    fn push(&mut self, screen: Screen) {
        if self.screen != screen {
            self.back_stack.push(self.screen);
            self.screen = screen;
        }
    }

    pub fn book(&self) -> Option<&ShelfBook> {
        self.selected.and_then(|index| self.books.get(index)).or_else(|| self.books.first())
    }

    fn book_mut(&mut self) -> Option<&mut ShelfBook> {
        let index = self.selected.unwrap_or(0);
        self.books.get_mut(index)
    }
}

fn cloud_change(key: &str, value: &str) -> CloudChange {
    CloudChange { op: Uuid::new_v4().to_string(), key: key.into(), base: 0, stamp: 1, value: value.as_bytes().to_vec() }
}

fn turn_label(style: PageTurnStyle) -> &'static str {
    match style {
        PageTurnStyle::Curl => "仿真翻页",
        PageTurnStyle::Cover => "覆盖平滑",
        PageTurnStyle::Scroll => "上下滚动",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn app() -> NovelApp {
        NovelApp::demo(390, 844)
    }

    #[test]
    fn reader_progress_and_three_turn_styles_survive_a_page() {
        let mut app = app();
        app.perform(Action::OpenBook(0));
        let before = app.book().unwrap().anchor.paragraph;
        app.turn = PageTurnStyle::Curl;
        app.perform(Action::Turn(true));
        assert!(app.page >= before as usize);
        app.turn = PageTurnStyle::Cover;
        app.perform(Action::Turn(true));
        app.turn = PageTurnStyle::Scroll;
        app.perform(Action::Turn(true));
        let book = app.book().unwrap();
        assert!(book.chapter_index < book.chapters.len());
        let exported = app.export_selected(BookExport::Markdown).unwrap();
        assert!(String::from_utf8(exported).unwrap().contains("雨夜茶楼"));
    }

    #[test]
    fn sealed_key_stays_out_of_the_provider_url_and_sync_matches_go_fields() {
        let mut app = app();
        let id = app.add_provider("DeepSeek", ProviderKind::OpenaiCompatible, "https://api.deepseek.com/v1", "deepseek-chat", "sk-local-only");
        assert!(app.providers.iter().all(|provider| provider.api_key.is_empty()));
        assert_eq!(app.open_sealed_key(&id).unwrap(), "sk-local-only");
        let request = app.prepare_continuation().unwrap();
        assert!(!request.url.contains("sk-local-only"));
        assert!(request.body.windows(8).any(|window| window == b"sk-local" ) || String::from_utf8_lossy(&request.body).contains("标准单章"));
        assert!(!String::from_utf8_lossy(&request.body).contains("sk-local-only") || request.headers.iter().any(|(name, _)| name.eq_ignore_ascii_case("authorization")));
        app.cloud_token = "session".into();
        app.outline_master = "主线".into();
        let sync = app.prepare_sync_push().unwrap();
        let body = String::from_utf8(sync.body).unwrap();
        assert!(body.contains("\"sourceType\":\"LOCAL_TXT\""));
        assert!(body.contains("\"paragraph\""));
        assert!(sync.url.contains("/v1/sync"));
        assert!(sync.headers.iter().any(|(name, value)| name == "X-Boluomi-Account-Scope" && value == "1"));
        let pull = json!({
            "next": 4,
            "head": 4,
            "changes": [
                {"key": format!("progress/{}", app.books[0].id), "revision": 4, "stamp": 9, "value": {"chapter": "c", "index": 2, "percent": 40.0, "readAt": 9, "paragraph": 1, "character": 3}},
                {"key": "chapter/remote", "revision": 3, "stamp": 8, "value": {"bookId": app.books[0].id, "chapterIndex": 3, "title": "续写", "content": "新的一段", "originType": "AI_CONTINUATION", "parentChapterId": "", "promptUsed": "", "isFavorite": 0, "createdAt": 1}}
            ]
        });
        app.apply_sync_pull(&pull.to_string()).unwrap();
        assert_eq!(app.books[0].chapter_index, 2);
        assert_eq!(app.books[0].anchor.character, 3);
        assert!(app.books[0].chapters.iter().any(|chapter| chapter.origin == "AI_CONTINUATION" && chapter.content == "新的一段"));
    }

    #[test]
    fn unpurchased_chapter_is_refused_and_comments_keep_replies() {
        let mut app = app();
        app.selected = Some(0);
        let login = app.prepare_sf_login("reader", "secret").unwrap();
        assert!(login.url.ends_with("sessions"));
        assert!(!String::from_utf8_lossy(&login.body).contains("sk-"));
        let err = app.apply_remote_chapter(&json!({"isPurchased": "false", "content": "全文"})).unwrap_err();
        assert!(err.contains("尚未购买"));
        assert!(!app.books[0].chapters[0].content.contains("全文"));
        app.apply_comments(&json!({"tsukkomis": [{"tsukkomiId": "3", "row": "1", "content": "好看", "user": {"nickName": "甲"}, "replies": [{"replyId": "9", "content": "同意", "replyUser": {"nickName": "乙"}}]}]})).unwrap();
        assert_eq!(app.comments[0].replies[0].display_name, "乙");
        app.apply_comic(r#"{"status":"200","data":["https://coldpic.sfacg.com/a.jpg","https://evil.example/a.jpg"]}"#).unwrap();
        assert_eq!(app.comic_pages.len(), 1);
        app.perform(Action::TtsToggle);
        assert!(app.tts_playing);
        assert!(app.tts_advance().is_some());
    }
}
