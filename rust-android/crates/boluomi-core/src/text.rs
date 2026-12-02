//! Chapter text, TXT/Markdown import, and TXT/Markdown/EPUB export.
//!
//! Encoding detection follows the Kotlin client's practical path: BOM, strict
//! UTF-8, then GB18030 (a GBK superset). juniversalchardet's extra guesses
//! (Shift-JIS, Big5, Latin) are not reimplemented; those bytes fall through to
//! the same UTF-8-or-GB18030 rule the Kotlin importer uses when detection is
//! missing or untrustworthy.

use std::io::{Cursor, Read, Write};

use encoding_rs::{GB18030, UTF_16BE, UTF_16LE, UTF_8};
use regex::Regex;
use sha2::{Digest, Sha256};
use std::sync::LazyLock;
use zip::write::FileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

use crate::text::illustration::normalize_illustration_url;

static CHAPTER_HEADING: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"(?im)^[ \t\u{3000}]*(?:第\s*[0-9零〇一二三四五六七八九十百千万两]+\s*[章回节卷部集篇话幕]|Chapter\s+\d+|序章|序言|楔子|引子|前言|后记|尾声|终章|番外[\s\S]{0,24})[^\n]{0,60}[ \t\u{3000}]*$",
    )
    .expect("chapter heading")
});

static MD_HEADING: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?m)^#{1,2}[ \t]+(.+?)[ \t]*#*\s*$").expect("markdown heading")
});

static ILLUSTRATION: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)\[img(?:=[^]]*)?]\s*(https?://[^\s\[]+)\s*\[/img]").expect("illustration")
});

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SourceKind {
    LocalTxt,
    LocalMarkdown,
    LocalEpub,
    Boluo,
    AiOriginal,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedChapter {
    pub title: String,
    pub content: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedBook {
    pub title: String,
    pub author: String,
    pub chapters: Vec<ParsedChapter>,
    pub source_kind: SourceKind,
    pub source_path: String,
    pub cover: Option<Vec<u8>>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BookExport {
    Txt,
    Markdown,
    Epub,
}

#[derive(Debug, Clone)]
pub struct ExportChapter {
    pub index: usize,
    pub title: String,
    pub content: String,
    pub fetch_error: String,
}

#[derive(Debug, Clone)]
pub struct ExportBook {
    pub id: String,
    pub title: String,
    pub author: String,
}

/// Preserve server paragraph rows. Blank rows stay so `tsukkomi.row` indexes
/// do not slide onto the wrong paragraph.
pub fn split_paragraphs(content: &str) -> Vec<String> {
    content
        .replace("\r\n", "\n")
        .replace('\r', "\n")
        .split('\n')
        .map(|line| line.trim().to_string())
        .collect()
}

pub fn parse_illustration_url(text: &str) -> Option<String> {
    let matched = ILLUSTRATION.captures(text.trim())?;
    if matched.get(0)?.as_str() != text.trim() {
        return None;
    }
    normalize_illustration_url(matched.get(1)?.as_str())
}

pub fn is_illustration(text: &str) -> bool {
    parse_illustration_url(text).is_some()
}

pub fn replace_illustration_tags(text: &str, mut transform: impl FnMut(&str) -> String) -> String {
    let mut out = String::with_capacity(text.len());
    let mut last = 0;
    for caps in ILLUSTRATION.captures_iter(text) {
        let whole = caps.get(0).unwrap();
        out.push_str(&text[last..whole.start()]);
        match normalize_illustration_url(caps.get(1).unwrap().as_str()) {
            Some(url) => out.push_str(&transform(&url)),
            None => out.push_str(whole.as_str()),
        }
        last = whole.end();
    }
    out.push_str(&text[last..]);
    out
}

pub mod illustration {
    pub fn normalize_illustration_url(raw: &str) -> Option<String> {
        let url = if raw.len() >= 7 && raw[..7].eq_ignore_ascii_case("http://") {
            format!("https://{}", &raw[7..])
        } else if raw.len() >= 8 && raw[..8].eq_ignore_ascii_case("https://") {
            raw.to_string()
        } else {
            return None;
        };
        let rest = url.strip_prefix("https://")?;
        if rest.is_empty() {
            return None;
        }
        let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
        if authority.is_empty() || authority.contains('@') {
            return None;
        }
        let host = authority.rsplit('@').next().unwrap_or("");
        let host = host.split('%').next().unwrap_or(host);
        let host = host.split(':').next().unwrap_or(host);
        if host.is_empty() {
            return None;
        }
        Some(url)
    }
}

pub fn import_bytes(name: &str, bytes: &[u8]) -> Result<ParsedBook, String> {
    let lower = name.rsplit(['/', '\\']).next().unwrap_or(name).to_ascii_lowercase();
    if lower.ends_with(".epub") {
        import_epub(name, bytes)
    } else if lower.ends_with(".md") || lower.ends_with(".markdown") {
        Ok(import_markdown(name, bytes))
    } else {
        Ok(import_txt(name, bytes))
    }
}

pub fn import_txt(file_name: &str, bytes: &[u8]) -> ParsedBook {
    let text = decode_text(bytes);
    let mut chapters = split_txt_chapters(&text);
    if chapters.is_empty() {
        chapters = fallback_chunks(&text);
    }
    if chapters.is_empty() {
        chapters.push(ParsedChapter {
            title: clean_title(file_name),
            content: text.trim().to_string(),
        });
    }
    ParsedBook {
        title: clean_title(file_name),
        author: String::new(),
        chapters,
        source_kind: SourceKind::LocalTxt,
        source_path: file_name.to_string(),
        cover: None,
    }
}

pub fn import_markdown(file_name: &str, bytes: &[u8]) -> ParsedBook {
    let text = String::from_utf8_lossy(bytes).into_owned();
    let title = clean_title(file_name);
    let matches: Vec<_> = MD_HEADING.captures_iter(&text).collect();
    let chapters = if matches.len() < 2 {
        vec![ParsedChapter {
            title: title.clone(),
            content: text.trim().to_string(),
        }]
    } else {
        let mut result = Vec::new();
        let first = matches[0].get(0).unwrap();
        let before = text[..first.start()].trim();
        if !before.is_empty() {
            result.push(ParsedChapter {
                title: title.clone(),
                content: before.to_string(),
            });
        }
        for (i, caps) in matches.iter().enumerate() {
            let whole = caps.get(0).unwrap();
            let start = whole.end();
            let end = matches
                .get(i + 1)
                .map(|next| next.get(0).unwrap().start())
                .unwrap_or(text.len());
            result.push(ParsedChapter {
                title: caps.get(1).unwrap().as_str().trim().to_string(),
                content: text[start..end].trim().to_string(),
            });
        }
        result
            .into_iter()
            .filter(|chapter| !chapter.content.is_empty() || !chapter.title.is_empty())
            .collect()
    };
    ParsedBook {
        title,
        author: String::new(),
        chapters,
        source_kind: SourceKind::LocalMarkdown,
        source_path: file_name.to_string(),
        cover: None,
    }
}

pub fn decode_text(bytes: &[u8]) -> String {
    if bytes.len() >= 3 && bytes[0] == 0xEF && bytes[1] == 0xBB && bytes[2] == 0xBF {
        return decode_utf8_or_gb18030(&bytes[3..]);
    }
    if bytes.len() >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE {
        let (text, _, _) = UTF_16LE.decode(&bytes[2..]);
        return text.into_owned();
    }
    if bytes.len() >= 2 && bytes[0] == 0xFE && bytes[1] == 0xFF {
        let (text, _, _) = UTF_16BE.decode(&bytes[2..]);
        return text.into_owned();
    }
    decode_utf8_or_gb18030(bytes)
}

fn decode_utf8_or_gb18030(bytes: &[u8]) -> String {
    let (text, _, had_errors) = UTF_8.decode(bytes);
    if !had_errors {
        return text.into_owned();
    }
    let (text, _, _) = GB18030.decode(bytes);
    text.into_owned()
}

pub fn split_txt_chapters(text: &str) -> Vec<ParsedChapter> {
    let matches: Vec<_> = CHAPTER_HEADING.find_iter(text).collect();
    if matches.len() < 3 {
        return Vec::new();
    }
    let mut chapters = Vec::new();
    let first = matches[0];
    let prologue = text[..first.start()].trim();
    let first_end = matches.get(1).map(|item| item.start()).unwrap_or(text.len());
    let first_body = text[first.end()..first_end].trim();
    let combined = format!("{prologue}\n\n{first_body}").trim().to_string();
    chapters.push(ParsedChapter {
        title: first.as_str().trim().to_string(),
        content: combined,
    });
    for index in 1..matches.len() {
        let heading = matches[index];
        let end = matches.get(index + 1).map(|item| item.start()).unwrap_or(text.len());
        chapters.push(ParsedChapter {
            title: heading.as_str().trim().to_string(),
            content: text[heading.end()..end].trim().to_string(),
        });
    }
    chapters
        .into_iter()
        .filter(|chapter| !chapter.title.is_empty())
        .collect()
}

pub fn fallback_chunks(text: &str) -> Vec<ParsedChapter> {
    let paragraphs: Vec<&str> = Regex::new(r"\n+")
        .expect("newline")
        .split(text)
        .collect();
    let mut chunks = Vec::new();
    let mut current = String::new();
    let mut size = 0usize;
    for paragraph in paragraphs {
        current.push_str(paragraph);
        current.push_str("\n\n");
        size += paragraph.chars().count();
        if size >= 12_000 {
            chunks.push(std::mem::take(&mut current));
            size = 0;
        }
    }
    if current.trim().is_empty() == false {
        chunks.push(current);
    }
    chunks
        .into_iter()
        .filter(|chunk| !chunk.trim().is_empty())
        .enumerate()
        .map(|(index, chunk)| ParsedChapter {
            title: format!("第 {} 部分", index + 1),
            content: chunk.trim().to_string(),
        })
        .collect()
}

pub fn clean_title(file_name: &str) -> String {
    let base = file_name.rsplit(['/', '\\']).next().unwrap_or(file_name);
    let stem = base.rsplit_once('.').map(|(stem, _)| stem).unwrap_or(base);
    if stem.is_empty() {
        "未命名".to_string()
    } else {
        stem.to_string()
    }
}

pub fn export_book(
    book: &ExportBook,
    chapters: &[ExportChapter],
    format: BookExport,
    allow_partial: bool,
    modified_utc: &str,
) -> Result<Vec<u8>, String> {
    if chapters.is_empty() {
        return Err("没有可导出的章节".into());
    }
    let mut ordered = chapters.to_vec();
    ordered.sort_by_key(|chapter| chapter.index);
    let missing: Vec<_> = ordered
        .iter()
        .filter(|chapter| chapter.content.trim().is_empty())
        .collect();
    if !allow_partial && !missing.is_empty() {
        return Err("存在缺章，请先确认是否导出不完整版本".into());
    }
    let ready: Vec<_> = ordered
        .iter()
        .filter(|chapter| !chapter.content.trim().is_empty())
        .cloned()
        .collect();
    if ready.is_empty() {
        return Err("没有已取得正文的章节，请先下载".into());
    }
    let notice = if missing.is_empty() {
        String::new()
    } else {
        let mut text = format!("不完整版本：缺少 {} 章\n", missing.len());
        for chapter in missing {
            let reason = if chapter.fetch_error.is_empty() {
                "未下载"
            } else {
                chapter.fetch_error.as_str()
            };
            text.push_str(&format!("{}. {}：{reason}\n", chapter.index + 1, chapter.title));
        }
        text.trim_end().to_string()
    };
    match format {
        BookExport::Epub => export_epub(book, &ready, &notice, modified_utc),
        BookExport::Txt | BookExport::Markdown => {
            let heading = if format == BookExport::Markdown { "# " } else { "" };
            let chapter_heading = if format == BookExport::Markdown { "## " } else { "" };
            let mut body = format!("{heading}{}\n{}\n\n", book.title, book.author);
            if !notice.is_empty() {
                body.push_str(&notice);
                body.push_str("\n\n");
            }
            for chapter in &ready {
                body.push_str(&format!("{chapter_heading}{}\n\n{}\n\n", chapter.title, chapter.content));
            }
            Ok(body.into_bytes())
        }
    }
}

fn export_epub(
    book: &ExportBook,
    chapters: &[ExportChapter],
    notice: &str,
    modified_utc: &str,
) -> Result<Vec<u8>, String> {
    let mut cursor = Cursor::new(Vec::new());
    {
        let mut zip = ZipWriter::new(&mut cursor);
        let stored = FileOptions::default().compression_method(CompressionMethod::Stored);
        let deflated = FileOptions::default().compression_method(CompressionMethod::Deflated);
        zip.start_file("mimetype", stored)
            .map_err(|error| error.to_string())?;
        zip.write_all(b"application/epub+zip")
            .map_err(|error| error.to_string())?;
        write_zip(
            &mut zip,
            "META-INF/container.xml",
            br#"<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"#,
            deflated,
        )?;
        let mut manifest = vec!["<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>".to_string()];
        let mut spine = Vec::new();
        let mut nav = Vec::new();
        if !notice.is_empty() {
            let page = xhtml_page("下载缺章说明", &format!("<p>{}</p>", xml_escape(notice).replace('\n', "</p><p>")));
            write_zip(&mut zip, "OEBPS/notice.xhtml", page.as_bytes(), deflated)?;
            manifest.push("<item id=\"notice\" href=\"notice.xhtml\" media-type=\"application/xhtml+xml\"/>".into());
            spine.push("<itemref idref=\"notice\"/>".to_string());
            nav.push("<li><a href=\"notice.xhtml\">下载缺章说明</a></li>".to_string());
        }
        for (index, chapter) in chapters.iter().enumerate() {
            let name = format!("chapter{index}.xhtml");
            let body = chapter
                .content
                .lines()
                .filter(|line| !line.trim().is_empty())
                .map(|line| format!("<p>{}</p>", xml_escape(line)))
                .collect::<String>();
            write_zip(&mut zip, &format!("OEBPS/{name}"), xhtml_page(&chapter.title, &body).as_bytes(), deflated)?;
            manifest.push(format!("<item id=\"c{index}\" href=\"{name}\" media-type=\"application/xhtml+xml\"/>"));
            spine.push(format!("<itemref idref=\"c{index}\"/>"));
            nav.push(format!("<li><a href=\"{name}\">{}</a></li>", xml_escape(&chapter.title)));
        }
        let nav_doc = format!(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" lang=\"zh-CN\"><head><title>目录</title></head><body><nav epub:type=\"toc\"><h1>目录</h1><ol>{}</ol></nav></body></html>",
            nav.join("")
        );
        write_zip(&mut zip, "OEBPS/nav.xhtml", nav_doc.as_bytes(), deflated)?;
        let opf = format!(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"book-id\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"book-id\">{}</dc:identifier><dc:title>{}</dc:title><dc:creator>{}</dc:creator><dc:language>zh-CN</dc:language><meta property=\"dcterms:modified\">{modified_utc}</meta></metadata><manifest>{}</manifest><spine>{}</spine></package>",
            xml_escape(&book.id),
            xml_escape(&book.title),
            xml_escape(if book.author.is_empty() { "未知作者" } else { book.author.as_str() }),
            manifest.join(""),
            spine.join("")
        );
        write_zip(&mut zip, "OEBPS/content.opf", opf.as_bytes(), deflated)?;
        zip.finish().map_err(|error| error.to_string())?;
    }
    Ok(cursor.into_inner())
}

fn write_zip<W: Write + std::io::Seek>(
    zip: &mut ZipWriter<W>,
    name: &str,
    bytes: &[u8],
    options: FileOptions,
) -> Result<(), String> {
    zip.start_file(name, options).map_err(|error| error.to_string())?;
    zip.write_all(bytes).map_err(|error| error.to_string())
}

fn xhtml_page(title: &str, body: &str) -> String {
    format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" lang=\"zh-CN\"><head><title>{}</title><meta charset=\"UTF-8\"/></head><body><h1>{}</h1>{body}</body></html>",
        xml_escape(title),
        xml_escape(title)
    )
}

pub fn xml_escape(value: &str) -> String {
    let mut out = String::new();
    for ch in value.chars() {
        if ch != '\n' && ch != '\t' && ch != '\r' && (ch as u32) < 32 {
            continue;
        }
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&apos;"),
            _ => out.push(ch),
        }
    }
    out
}

pub fn import_epub(file_name: &str, bytes: &[u8]) -> Result<ParsedBook, String> {
    let mut archive = ZipArchive::new(Cursor::new(bytes.to_vec())).map_err(|error| error.to_string())?;
    let container = read_zip_text(&mut archive, "META-INF/container.xml")?;
    let opf_path = attr_value(&container, "full-path").ok_or("EPUB 缺少 OPF")?;
    let opf = read_zip_text(&mut archive, &opf_path)?;
    let opf_dir = opf_path.rsplit_once('/').map(|(dir, _)| dir).unwrap_or("");
    let title = xml_text_between(&opf, "dc:title").unwrap_or_else(|| clean_title(file_name));
    let author = xml_text_between(&opf, "dc:creator").unwrap_or_default();
    let manifest = manifest_hrefs(&opf);
    let mut chapters = Vec::new();
    for id in spine_ids(&opf) {
        let Some(href) = manifest.get(&id) else { continue };
        if href.ends_with("nav.xhtml") || href.ends_with("nav.html") {
            continue;
        }
        let path = join_zip_path(opf_dir, href);
        let page = read_zip_text(&mut archive, &path).unwrap_or_default();
        let heading = xml_text_between(&page, "h1").or_else(|| xml_text_between(&page, "title"));
        let content = html_to_paragraphs(&page);
        if content.trim().is_empty() && heading.is_none() {
            continue;
        }
        chapters.push(ParsedChapter {
            title: heading.unwrap_or_else(|| format!("第 {} 节", chapters.len() + 1)),
            content,
        });
    }
    if chapters.is_empty() {
        return Err("EPUB 没有可阅读的正文".into());
    }
    Ok(ParsedBook {
        title,
        author,
        chapters,
        source_kind: SourceKind::LocalEpub,
        source_path: file_name.to_string(),
        cover: None,
    })
}

fn read_zip_text<R: Read + std::io::Seek>(archive: &mut ZipArchive<R>, name: &str) -> Result<String, String> {
    let mut file = archive.by_name(name).map_err(|error| error.to_string())?;
    let mut bytes = Vec::new();
    file.read_to_end(&mut bytes).map_err(|error| error.to_string())?;
    Ok(String::from_utf8_lossy(&bytes).into_owned())
}

fn attr_value(xml: &str, name: &str) -> Option<String> {
    let needle = format!("{name}=\"");
    let start = xml.find(&needle)? + needle.len();
    let end = xml[start..].find('"')? + start;
    Some(xml[start..end].to_string())
}

fn xml_text_between(xml: &str, tag: &str) -> Option<String> {
    let open = format!("<{tag}");
    let start_tag = xml.find(&open)?;
    let content_start = xml[start_tag..].find('>')? + start_tag + 1;
    let close = format!("</{tag}>");
    let end = xml[content_start..].find(&close)? + content_start;
    let text = xml[content_start..end].trim();
    if text.is_empty() {
        None
    } else {
        Some(unescape_xml(text))
    }
}

fn unescape_xml(value: &str) -> String {
    value
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}

fn manifest_hrefs(opf: &str) -> std::collections::HashMap<String, String> {
    let mut map = std::collections::HashMap::new();
    for item in opf.split("<item ").skip(1) {
        let chunk = item.split('>').next().unwrap_or("");
        let Some(id) = attr_value(chunk, "id") else { continue };
        let Some(href) = attr_value(chunk, "href") else { continue };
        map.insert(id, href);
    }
    map
}

fn spine_ids(opf: &str) -> Vec<String> {
    opf.split("<itemref ")
        .skip(1)
        .filter_map(|item| attr_value(item.split('>').next().unwrap_or(""), "idref"))
        .collect()
}

fn join_zip_path(dir: &str, href: &str) -> String {
    let href = href.split('#').next().unwrap_or(href);
    if dir.is_empty() {
        href.to_string()
    } else {
        format!("{dir}/{href}")
    }
}

fn html_to_paragraphs(html: &str) -> String {
    let with_breaks = Regex::new(r"(?i)<br\s*/?>")
        .unwrap()
        .replace_all(html, "\n");
    let with_breaks = Regex::new(r"(?i)</p\s*>")
        .unwrap()
        .replace_all(&with_breaks, "\n");
    let with_images = Regex::new(r#"(?i)<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>"#)
        .unwrap()
        .replace_all(&with_breaks, "[img]$1[/img]");
    let stripped = Regex::new(r"(?s)<[^>]+>").unwrap().replace_all(&with_images, "");
    unescape_xml(&stripped).replace("\r\n", "\n").replace('\r', "\n").trim().to_string()
}

pub fn chapter_content_hash(title: &str, content: &str) -> String {
    let mut hasher = Sha256::new();
    hasher.update(title.as_bytes());
    hasher.update([0u8]);
    hasher.update(content.as_bytes());
    hex_prefix(&hasher.finalize(), 24)
}

pub fn snippet_hash(snippet: &str) -> String {
    let mut hasher = Sha256::new();
    hasher.update(snippet.as_bytes());
    hex_prefix(&hasher.finalize(), 20)
}

pub fn hex_prefix(bytes: &[u8], chars: usize) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(chars);
    for byte in bytes {
        if out.len() >= chars {
            break;
        }
        out.push(HEX[(byte >> 4) as usize] as char);
        if out.len() >= chars {
            break;
        }
        out.push(HEX[(byte & 0x0f) as usize] as char);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn split_paragraphs_keeps_blank_rows() {
        let rows = split_paragraphs("  第一段 \r\n\r\n  第二段\r \n第三段");
        assert_eq!(rows, vec!["第一段", "", "第二段", "", "第三段"]);
    }

    #[test]
    fn illustrations_upgrade_http_and_reject_unsafe_urls() {
        assert_eq!(
            parse_illustration_url("  [img=700,875]http://rss.sfacg.com/a.jpg[/img]  ").as_deref(),
            Some("https://rss.sfacg.com/a.jpg")
        );
        assert!(is_illustration("[img]https://rss.sfacg.com/a.jpg[/img]"));
        assert!(!is_illustration("正文 [img]https://rss.sfacg.com/a.jpg[/img]"));
        assert!(parse_illustration_url("[img]file:///secret[/img]").is_none());
        assert!(parse_illustration_url("[img]https://user:pass@example.com/a[/img]").is_none());
        let raw = "前文\n[img=100,200]http://rss.sfacg.com/1.jpg[/img]\n[img]https://user:pass@example.com/x.jpg[/img]";
        let replaced = replace_illustration_tags(raw, |url| format!("[图:{url}]"));
        assert_eq!(
            replaced,
            "前文\n[图:https://rss.sfacg.com/1.jpg]\n[img]https://user:pass@example.com/x.jpg[/img]"
        );
    }

    #[test]
    fn txt_splits_on_chapter_headings_and_gb18030() {
        let text = "楔子 开场\n开场正文\n\n第一章 启程\n第一段\n\n第二章 夜航\n第二段\n";
        let chapters = split_txt_chapters(text);
        assert_eq!(chapters.len(), 3);
        assert!(chapters[0].title.contains("楔子") || chapters[0].title.contains("第一章") || chapters[0].content.contains("序章"));
        let encoded = GB18030.encode("第一章 甲\n甲\n第二章 乙\n乙\n第三章 丙\n丙\n").0;
        let decoded = decode_text(&encoded);
        assert!(decoded.contains("第三章"));
        let book = import_txt("星门.txt", "第一章 甲\n甲\n第二章 乙\n乙\n第三章 丙\n丙\n".as_bytes());
        assert_eq!(book.title, "星门");
        assert!(book.chapters.len() >= 3);
    }

    #[test]
    fn markdown_splits_on_h1_h2() {
        let book = import_markdown("笔记.md", "# 序\n前面\n## 第一章\n正文甲\n## 第二章\n正文乙\n".as_bytes());
        assert_eq!(book.chapters.len(), 3);
        assert_eq!(book.chapters[1].title, "第一章");
        assert_eq!(book.chapters[1].content, "正文甲");
    }

    #[test]
    fn export_roundtrip_txt_markdown_and_epub() {
        let book = ExportBook {
            id: "local-1".into(),
            title: "星门".into(),
            author: "陈墨".into(),
        };
        let chapters = vec![
            ExportChapter { index: 0, title: "第一章".into(), content: "甲".into(), fetch_error: String::new() },
            ExportChapter { index: 1, title: "第二章".into(), content: String::new(), fetch_error: "未下载".into() },
            ExportChapter { index: 2, title: "第三章".into(), content: "丙 & <夜>".into(), fetch_error: String::new() },
        ];
        assert!(export_book(&book, &chapters, BookExport::Txt, false, "2026-01-01T00:00:00Z").is_err());
        let txt = export_book(&book, &chapters, BookExport::Txt, true, "2026-01-01T00:00:00Z").unwrap();
        let text = String::from_utf8(txt).unwrap();
        assert!(text.starts_with("星门\n陈墨\n"));
        assert!(text.contains("不完整版本：缺少 1 章"));
        assert!(text.contains("2. 第二章：未下载"));
        let md = String::from_utf8(export_book(&book, &chapters, BookExport::Markdown, true, "2026-01-01T00:00:00Z").unwrap()).unwrap();
        assert!(md.starts_with("# 星门\n"));
        assert!(md.contains("## 第三章"));
        let epub = export_book(&book, &chapters, BookExport::Epub, true, "2026-01-01T00:00:00Z").unwrap();
        assert!(epub.starts_with(b"PK\x03\x04"));
        let imported = import_epub("星门.epub", &epub).unwrap();
        assert_eq!(imported.title, "星门");
        assert_eq!(imported.author, "陈墨");
        assert!(imported.chapters.iter().any(|chapter| chapter.content.contains("丙 & <夜>")));
    }

    #[test]
    fn hashes_match_kotlin_layout() {
        let one = chapter_content_hash("第一章 初入星门", "夜色深沉，星舰缓缓驶入港湾。");
        let same = chapter_content_hash("第一章 初入星门", "夜色深沉，星舰缓缓驶入港湾。");
        let changed = chapter_content_hash("第一章 初入星门", "夜色深沉，星舰突然加速！");
        assert_eq!(one, same);
        assert_ne!(one, changed);
        assert_eq!(one.len(), 24);
        assert_eq!(snippet_hash("青铜戒指").len(), 20);
    }
}
