//! Public 菡萝包 / 菠萝包 read paths used by the existing client.
//!
//! Login uses the account's own credentials. Chapter text is refused when the
//! payload says the chapter is unpurchased or preview-only. The signature and
//! compatibility headers are the same ones the Kotlin client already sends;
//! this module does not add a purchase bypass or a new credential.

use std::collections::BTreeMap;

use md5::Digest;
use serde_json::{json, Value};

/// Compatibility device token already shipped by the Kotlin client.
pub const COMPATIBLE_DEVICE: &str = "910D166A-736E-3231-8B21-8D12DFD75F16";
/// Compatibility basic header already shipped by the Kotlin client.
pub const COMPAT_AUTHORIZATION: &str = "Basic YW5kcm9pZHVzZXI6MWEjJDUxLXl0Njk7KkFjdkBxeHE=";
pub const API_ORIGIN: &str = "https://api.sfacg.com/";

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SfFailure {
    Auth,
    Invalid,
    Unpurchased,
    Signature,
    Network,
    Risk,
    RateLimit,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SfAccount {
    pub id: String,
    pub name: String,
    pub vip: i32,
    pub avatar: Option<String>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct SfSearchHit {
    pub id: String,
    pub title: String,
    pub author: String,
    pub cover: Option<String>,
    pub intro: String,
    pub tags: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParagraphCommentSummary {
    pub row: i32,
    pub count: i32,
}

pub fn signature(nonce: &str, timestamp: i64, device: &str) -> Result<String, SfFailure> {
    let repeat = nonce.repeat(4);
    let chars: Vec<char> = repeat.chars().collect();
    let lengths = [13usize, 16, 36, 36];
    let mut mix = String::new();
    for (index, length) in lengths.into_iter().enumerate() {
        let start = chars.get(index + 1).copied().unwrap_or('\0') as usize % 36;
        if start >= chars.len() {
            return Err(SfFailure::Signature);
        }
        mix.extend(chars.iter().skip(start).take(length));
    }
    let auth = format!("{timestamp}lPQDb9AKO7$LjkPG{device}{nonce}");
    if mix.chars().count() != 101 || auth.chars().count() < 101 {
        return Err(SfFailure::Signature);
    }
    let auth_chars: Vec<char> = auth.chars().collect();
    let value: String = mix.chars().enumerate().map(|(index, ch)| {
        char::from_u32(((ch as u32) + (auth_chars[index] as u32)) >> 1).unwrap_or('0')
    }).collect();
    let value_chars: Vec<char> = value.chars().collect();
    if value_chars.len() < 101 {
        return Err(SfFailure::Signature);
    }
    let mut reordered = String::new();
    reordered.extend(value_chars[65..].iter());
    reordered.extend(value_chars[..13].iter());
    reordered.extend(value_chars[29..65].iter());
    reordered.extend(value_chars[13..29].iter());
    let normalized: String = reordered.chars().map(|ch| {
        let code = ch as u32;
        if code < 48 {
            let next = code + 19;
            if (58..=64).contains(&next) { '9' } else { char::from_u32(next).unwrap_or('0') }
        } else if (58..=64).contains(&code) || (91..=96).contains(&code) {
            char::from_u32(code + 19).unwrap_or(ch)
        } else {
            ch
        }
    }).collect();
    let digest = md5::Md5::digest(normalized.as_bytes());
    Ok(digest.iter().map(|byte| format!("{byte:02X}")).collect())
}

pub fn signed_headers(nonce: &str, timestamp: i64, device: &str, cookie: &str) -> Result<BTreeMap<String, String>, SfFailure> {
    let sign = signature(nonce, timestamp, device)?;
    let mut headers = BTreeMap::new();
    headers.insert("Accept".into(), "application/vnd.sfacg.api+json;version=1".into());
    headers.insert("Authorization".into(), COMPAT_AUTHORIZATION.into());
    headers.insert("User-Agent".into(), format!("boluobao/5.2.16(android;35)/OPPO/{}/OPPO", device.to_lowercase()));
    headers.insert("sfsecurity".into(), format!("nonce={nonce}&timestamp={timestamp}&devicetoken={device}&sign={sign}"));
    if !cookie.is_empty() {
        headers.insert("Cookie".into(), cookie.into());
    }
    Ok(headers)
}

pub fn login_body(username: &str, password: &str) -> Result<Value, SfFailure> {
    if username.trim().is_empty() || password.is_empty() {
        return Err(SfFailure::Invalid);
    }
    Ok(json!({"username": username.trim(), "password": password, "shuMeiId": ""}))
}

pub fn login_cookie(headers: &str) -> Result<String, SfFailure> {
    let mut parts = Vec::new();
    for name in [".SFCommunity", "session_APP"] {
        let value = cookie_value(headers, name).ok_or(SfFailure::Invalid)?;
        parts.push(format!("{name}={value}"));
    }
    Ok(parts.join("; "))
}

fn cookie_value(headers: &str, name: &str) -> Option<String> {
    for piece in headers.split([',', ';']) {
        let piece = piece.trim();
        let Some((key, value)) = piece.split_once('=') else { continue };
        if key.trim() == name && !value.trim().is_empty() {
            return Some(value.trim().to_string());
        }
    }
    None
}

pub fn account_from_json(data: &Value) -> Result<SfAccount, SfFailure> {
    let id = text(data, "accountId").or_else(|| text(data, "userId")).or_else(|| text(data, "id")).unwrap_or_default();
    if id.is_empty() {
        return Err(SfFailure::Invalid);
    }
    let vip = text(data, "vipLevel").or_else(|| text(&obj(data, "expand"), "vipLevel")).and_then(|value| value.parse().ok()).unwrap_or(0);
    let avatar = text(data, "avatar").or_else(|| text(&obj(data, "expand"), "avatar")).filter(|value| !value.is_empty());
    let name = text(data, "nickName").or_else(|| text(data, "nickname")).or_else(|| text(data, "userName")).filter(|value| !value.is_empty()).unwrap_or_else(|| "菠萝包读者".into());
    Ok(SfAccount { id, name, vip, avatar })
}

pub fn chapter_text(data: &Value, paid: bool, decode: impl Fn(&str) -> String) -> Result<(String, Vec<ParagraphCommentSummary>), SfFailure> {
    let expand = obj(data, "expand");
    let blocked = ["isPurchased", "isBuy"].iter().any(|key| text(data, key).as_deref() == Some("false") || text(&expand, key).as_deref() == Some("false"));
    if (paid && blocked) || flag(data, "isPreview") || flag(&expand, "isPreview") {
        return Err(SfFailure::Unpurchased);
    }
    let raw = format!("{}{}", text(data, "content").unwrap_or_default(), text(&expand, "content").unwrap_or_default());
    if raw.trim().is_empty() {
        return Err(SfFailure::Unpurchased);
    }
    let text_body = normalize_sf_paragraph_rows(&decode(&raw));
    if text_body.trim().is_empty() || regex::Regex::new(r"^(请先登录|登录后阅读|购买本章|订阅本章)").unwrap().is_match(text_body.trim()) {
        return Err(SfFailure::Unpurchased);
    }
    Ok((text_body, paragraph_comment_summaries(data)))
}

pub fn normalize_sf_paragraph_rows(html: &str) -> String {
    let broken = regex::Regex::new(r"(?i)<br\s*/?>").unwrap().replace_all(html, "\n");
    let broken = regex::Regex::new(r"(?i)</p\s*>").unwrap().replace_all(&broken, "\n");
    let with_images = regex::Regex::new(r#"(?i)<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>"#).unwrap().replace_all(&broken, "[img]$1[/img]");
    let stripped = regex::Regex::new(r"(?s)<script\b[^>]*>.*?</script>|<style\b[^>]*>.*?</style>|<[^>]+>").unwrap().replace_all(&with_images, "");
    stripped.replace("&nbsp;", " ").replace("\r\n", "\n").replace('\r', "\n").trim().to_string()
}

pub fn paragraph_comment_summaries(data: &Value) -> Vec<ParagraphCommentSummary> {
    let expand = obj(data, "expand");
    let items = match expand.get("tsukkomi") {
        Some(Value::Array(items)) => items.clone(),
        Some(Value::Object(_)) => expand["tsukkomi"].get("items").and_then(Value::as_array).cloned().unwrap_or_default(),
        _ => Vec::new(),
    };
    let mut grouped: BTreeMap<i32, i32> = BTreeMap::new();
    for item in items {
        let row = text(&item, "row").or_else(|| text(&item, "paraIndex")).and_then(|value| value.parse().ok());
        let count = text(&item, "count").or_else(|| text(&item, "tsukkomiCount")).and_then(|value| value.parse().ok());
        if let (Some(row), Some(count)) = (row, count) {
            if row >= 0 && count > 0 {
                grouped.entry(row).and_modify(|old| *old = (*old).max(count)).or_insert(count);
            }
        }
    }
    grouped.into_iter().map(|(row, count)| ParagraphCommentSummary { row, count }).collect()
}

pub fn apply_char_map(raw: &str, map: &BTreeMap<String, String>) -> String {
    raw.chars().map(|ch| map.get(&ch.to_string()).cloned().unwrap_or_else(|| ch.to_string())).collect()
}

pub fn search_hit(obj_value: &Value) -> Option<SfSearchHit> {
    let id = text(obj_value, "novelId").or_else(|| text(obj_value, "id"))?;
    if !id.chars().all(|ch| ch.is_ascii_digit()) {
        return None;
    }
    let expand = obj(obj_value, "expand");
    Some(SfSearchHit {
        id,
        title: text(obj_value, "novelName").or_else(|| text(obj_value, "name")).filter(|value| !value.is_empty()).unwrap_or_else(|| "未命名作品".into()),
        author: text(obj_value, "authorName").or_else(|| text(obj_value, "author")).unwrap_or_default(),
        cover: text(&expand, "bigNovelCover").or_else(|| text(obj_value, "novelCover")).filter(|value| !value.is_empty()),
        intro: text(&expand, "intro").or_else(|| text(obj_value, "intro")).unwrap_or_default(),
        tags: tags_of(obj_value),
    })
}

fn tags_of(value: &Value) -> Vec<String> {
    let expand = obj(value, "expand");
    for candidate in [value.get("sysTags"), expand.get("sysTags"), value.get("tags"), expand.get("tags")] {
        if let Some(items) = candidate.and_then(Value::as_array) {
            return items.iter().filter_map(|item| text(item, "tagName").or_else(|| item.as_str().map(str::to_string))).filter(|tag| !tag.is_empty()).collect();
        }
    }
    Vec::new()
}

pub fn paths() -> &'static [&'static str] {
    &[
        "noveltypes",
        "comictypes",
        "novels/{id}?expand=bigNovelCover,tags,sysTags,intro",
        "novels/{id}/dirs",
        "Chaps/{id}?expand=content,expand.content",
        "chaps/0/{chapterId}/tsukkomis",
        "tsukkomis/{commentId}/replys?expand=avatar,roleName",
        "search/novels/result",
        "user/Pockets?expand=novels",
        "comics",
        "comics/{id}/chaps",
        "search/comics/result",
    ]
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ComicCard {
    pub id: String,
    pub title: String,
    pub author: String,
    pub cover: Option<String>,
    pub category: String,
    pub status: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ComicChapter {
    pub id: String,
    pub title: String,
    pub vip: bool,
}

const COMIC_HOSTS: &[&str] = &[
    "manhua.sfacg.com", "mm.sfacg.com", "s.sfacg.com",
    "coldpic.sfacg.com", "pic.sfacg.com", "rs.sfacg.com", "rss.sfacg.com",
];
const IMAGE_HOSTS: &[&str] = &["coldpic.sfacg.com", "pic.sfacg.com", "rs.sfacg.com", "rss.sfacg.com"];

pub fn comic_url_allowed(value: &str) -> bool {
    let Some(rest) = value.strip_prefix("https://") else { return false };
    if rest.contains('@') { return false }
    let host = rest.split(['/', '?', ':']).next().unwrap_or("");
    COMIC_HOSTS.contains(&host)
}

pub fn parse_pic_response(body: &str) -> Result<Vec<String>, SfFailure> {
    let root: Value = serde_json::from_str(body.trim()).map_err(|_| SfFailure::Invalid)?;
    if root.get("status").and_then(Value::as_str).unwrap_or("200") != "200" {
        return Err(SfFailure::Unpurchased);
    }
    let urls = root.get("data").and_then(Value::as_array).cloned().unwrap_or_default();
    Ok(urls.into_iter().filter_map(|item| item.as_str().map(str::to_string)).filter(|url| {
        comic_url_allowed(url) && url.strip_prefix("https://").and_then(|rest| rest.split('/').next()).is_some_and(|host| IMAGE_HOSTS.contains(&host))
    }).collect())
}

pub fn parse_api_comic(value: &Value) -> Option<ComicCard> {
    let id = text(value, "comicId")?;
    if !id.chars().all(|ch| ch.is_ascii_digit()) { return None; }
    let title = text(value, "comicName").filter(|title| !title.is_empty())?;
    let expand = obj(value, "expand");
    let cover = text(value, "comicCover").filter(|url| url.starts_with("http")).map(|url| url.replacen("http://", "https://", 1));
    Some(ComicCard {
        id,
        title,
        author: text(&expand, "authorName").or_else(|| text(value, "authorName")).unwrap_or_default(),
        cover,
        category: text(&expand, "typeName").unwrap_or_default(),
        status: if flag(value, "isFinished") { "已完结".into() } else { "连载中".into() },
    })
}

pub fn parse_comic_chapters(data: &Value) -> Vec<ComicChapter> {
    let mut chapters: Vec<_> = data.as_array().cloned().unwrap_or_default().into_iter().filter_map(|item| {
        let id = text(&item, "chapterId")?;
        if !id.chars().all(|ch| ch.is_ascii_digit()) { return None; }
        let title = text(&item, "chapterTitle").filter(|title| !title.is_empty()).unwrap_or_else(|| format!("第 {id} 话"));
        let expand = obj(&item, "expand");
        let vip = flag(&item, "isVip")
            || text(&expand, "needFireMoney").and_then(|value| value.parse::<f64>().ok()).unwrap_or(0.0) > 0.0
            || text(&expand, "originNeedFireMoney").and_then(|value| value.parse::<f64>().ok()).unwrap_or(0.0) > 0.0;
        Some(ComicChapter { id, title, vip })
    }).collect();
    chapters.reverse();
    chapters
}

pub fn author_page(book_id: &str) -> String {
    format!("https://m.sfacg.com/b/{book_id}/")
}

pub fn book_page(book_id: &str) -> String {
    format!("https://book.sfacg.com/Novel/{book_id}/")
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParagraphReply {
    pub id: String,
    pub display_name: String,
    pub content: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParagraphComment {
    pub id: String,
    pub row: i32,
    pub display_name: String,
    pub content: String,
    pub fav_count: i32,
    pub reply_num: i32,
    pub replies: Vec<ParagraphReply>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NovelComment {
    pub id: String,
    pub display_name: String,
    pub content: String,
    pub fav_count: i32,
    pub reply_num: i32,
    pub stick: bool,
}

pub fn parse_paragraph_comments(data: &Value) -> Result<Vec<ParagraphComment>, SfFailure> {
    let list = match data {
        Value::Array(items) => items.clone(),
        Value::Object(_) => data.get("tsukkomis").and_then(Value::as_array).cloned().or_else(|| data.get("items").and_then(Value::as_array).cloned()).unwrap_or_default(),
        _ => return Err(SfFailure::Invalid),
    };
    let mut comments = Vec::new();
    for item in list {
        let Some(obj) = item.as_object() else { return Err(SfFailure::Invalid) };
        let id = text(&item, "tsukkomiId").filter(|value| !value.is_empty()).or_else(|| text(&item, "id")).unwrap_or_default();
        let content = plain_comment(&text(&item, "content").filter(|value| !value.is_empty()).or_else(|| text(&item, "text")).unwrap_or_default());
        if !id.chars().all(|ch| ch.is_ascii_digit()) || content.is_empty() {
            return Err(SfFailure::Invalid);
        }
        let row = ["row", "paraIndex", "paragraphIndex", "chapParaIndex"].iter().find_map(|key| text(&item, key)?.parse().ok()).unwrap_or(0);
        comments.push(ParagraphComment {
            id,
            row,
            display_name: comment_author(&item, false),
            content,
            fav_count: ["favNum", "favCount", "likeCount"].iter().find_map(|key| text(&item, key)?.parse().ok()).unwrap_or(0),
            reply_num: text(&item, "replyNum").and_then(|value| value.parse().ok()).unwrap_or(0),
            replies: parse_replies(obj),
        });
    }
    Ok(comments)
}

pub fn parse_novel_comments(data: &Value) -> Vec<NovelComment> {
    let list = match data {
        Value::Array(items) => items.clone(),
        Value::Object(_) => ["cmts", "comments", "items"].iter().find_map(|key| data.get(*key).and_then(Value::as_array).cloned()).unwrap_or_default(),
        _ => Vec::new(),
    };
    list.iter().filter_map(|item| {
        let content = plain_comment(&text(item, "content")?);
        if content.is_empty() { return None; }
        let id = text(item, "commentId").filter(|value| !value.is_empty()).unwrap_or_else(|| format!("{}:{}", text(item, "accountId").unwrap_or_default(), text(item, "createTime").unwrap_or_default()));
        Some(NovelComment {
            id,
            display_name: text(item, "displayName").filter(|value| !value.is_empty()).unwrap_or_else(|| "菠萝包读者".into()),
            content,
            fav_count: text(item, "favCount").and_then(|value| value.parse().ok()).unwrap_or(0),
            reply_num: text(item, "replyNum").and_then(|value| value.parse().ok()).unwrap_or(0),
            stick: flag(item, "isStick"),
        })
    }).collect()
}

fn parse_replies(comment: &serde_json::Map<String, Value>) -> Vec<ParagraphReply> {
    let value = Value::Object(comment.clone());
    let expand = obj(&value, "expand");
    let arrays = [
        expand.get("replys").cloned(),
        value.get("replys").cloned(),
        value.get("replies").cloned(),
        value.get("replyInfos").cloned(),
        value.get("replyInfo").cloned(),
    ];
    let Some(items) = arrays.into_iter().flatten().find(|item| item.is_array()) else { return Vec::new() };
    let mut replies = Vec::new();
    let mut seen = BTreeMap::<String, ()>::new();
    for element in items.as_array().cloned().unwrap_or_default() {
        let id = text(&element, "replyId").filter(|value| !value.is_empty()).or_else(|| text(&element, "tsukkomiReplyId")).or_else(|| text(&element, "id")).unwrap_or_default();
        let content = plain_comment(&text(&element, "content").filter(|value| !value.is_empty()).or_else(|| text(&element, "replyContent")).unwrap_or_default());
        if id.is_empty() || content.is_empty() || seen.insert(id.clone(), ()).is_some() {
            continue;
        }
        replies.push(ParagraphReply { id, display_name: comment_author(&element, true), content });
    }
    replies
}

fn comment_author(value: &Value, include_reply_user: bool) -> String {
    let user = obj(value, "user");
    let reply_user = if include_reply_user { obj(value, "replyUser") } else { json!({}) };
    let name = text(&user, "nickName")
        .or_else(|| text(&user, "userName"))
        .or_else(|| text(&reply_user, "nickName"))
        .or_else(|| text(value, "displayName"))
        .filter(|value| !value.is_empty());
    name.unwrap_or_else(|| "菠萝包读者".into())
}

fn plain_comment(raw: &str) -> String {
    let with_breaks = replace_emotes(raw);
    let mut out = String::new();
    let mut chars = with_breaks.chars().peekable();
    let mut in_tag = false;
    while let Some(ch) = chars.next() {
        if ch == '<' {
            let rest: String = chars.clone().collect::<String>().to_ascii_lowercase();
            if rest.starts_with("br") || rest.starts_with("/p") {
                out.push('\n');
            }
            in_tag = true;
            continue;
        }
        if ch == '>' && in_tag {
            in_tag = false;
            continue;
        }
        if !in_tag {
            out.push(ch);
        }
    }
    out.trim().to_string()
}

fn replace_emotes(raw: &str) -> String {
    let lower = raw.to_ascii_lowercase();
    let mut out = String::new();
    let mut index = 0usize;
    while index < raw.len() {
        if lower[index..].starts_with("[em:sfgirl:") {
            if let Some(end) = raw[index..].find(']') {
                out.push_str("[表情]");
                index += end + 1;
                continue;
            }
        }
        let ch = raw[index..].chars().next().unwrap();
        out.push(ch);
        index += ch.len_utf8();
    }
    out
}

fn text(value: &Value, key: &str) -> Option<String> {
    value.get(key).and_then(|item| item.as_str().map(str::to_string).or_else(|| item.as_i64().map(|number| number.to_string())).or_else(|| item.as_f64().map(|number| number.to_string())).or_else(|| item.as_bool().map(|flag| flag.to_string())))
}

fn obj<'a>(value: &'a Value, key: &str) -> Value {
    value.get(key).cloned().filter(|item| item.is_object()).unwrap_or_else(|| json!({}))
}

fn flag(value: &Value, key: &str) -> bool {
    matches!(text(value, key).as_deref(), Some("true") | Some("1"))
}

pub const REQUEST_GAP_MS: u64 = 300;
pub const CHAPTER_GAP_MS: u64 = 600;
pub const RISK_COOLING_MS: u64 = 15 * 60 * 1000;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn signature_matches_the_kotlin_mix() {
        let sign = signature("AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE", 1_700_000_000_000, COMPATIBLE_DEVICE).unwrap();
        assert_eq!(sign, "8A922E8CC5E460DF1683E968E14A9C97");
        let headers = signed_headers("AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE", 1_700_000_000_000, COMPATIBLE_DEVICE, "").unwrap();
        assert!(headers["sfsecurity"].contains(&sign));
        assert!(!headers["sfsecurity"].contains("password"));
        assert_eq!(headers["Authorization"], COMPAT_AUTHORIZATION);
    }

    #[test]
    fn unpurchased_chapters_are_refused_and_rows_stay_aligned() {
        let blocked = json!({"isPurchased": "false", "content": "全文"});
        assert!(matches!(chapter_text(&blocked, true, |raw| raw.to_string()), Err(SfFailure::Unpurchased)));
        let html = json!({"content": "<p>第一段</p><p></p><img src=\"https://rss.sfacg.com/a.jpg\"/><br>第三段", "expand": {"tsukkomi": [{"row": "2", "count": "3"}, {"row": "2", "count": "1"}]}});
        let (text, comments) = chapter_text(&html, true, |raw| raw.to_string()).unwrap();
        assert!(text.contains("[img]https://rss.sfacg.com/a.jpg[/img]"));
        assert_eq!(comments, vec![ParagraphCommentSummary { row: 2, count: 3 }]);
        let mut map = BTreeMap::new();
        map.insert("甲".into(), "乙".into());
        assert_eq!(apply_char_map("甲丙", &map), "乙丙");
    }

    #[test]
    fn comic_images_stay_on_public_cdn_hosts() {
        let body = r#"{"status":"200","data":["https://coldpic.sfacg.com/a.jpg","https://evil.example/a.jpg","http://coldpic.sfacg.com/b.jpg"]}"#;
        assert_eq!(parse_pic_response(body).unwrap(), vec!["https://coldpic.sfacg.com/a.jpg".to_string()]);
        let card = parse_api_comic(&json!({"comicId":"12","comicName":"示例","isFinished":"true","expand":{"authorName":"作者"}})).unwrap();
        assert_eq!(card.status, "已完结");
        let chapters = parse_comic_chapters(&json!([{"chapterId":"2","chapterTitle":"下"},{"chapterId":"1","chapterTitle":"上","isVip":"true"}]));
        assert_eq!(chapters[0].id, "1");
        assert!(chapters[0].vip);
        assert_eq!(login_cookie(".SFCommunity=abc, session_APP=def").unwrap(), ".SFCommunity=abc; session_APP=def");
    }

    #[test]
    fn nested_paragraph_comments_keep_replies() {
        let raw = json!({"tsukkomis": [{
            "tsukkomiId": "19",
            "row": "2",
            "content": "茶楼这句<br>有意思 [em:sfgirl:1]",
            "favNum": "4",
            "replyNum": "1",
            "user": {"nickName": "读者甲"},
            "expand": {"replys": [{"replyId": "7", "content": "我也这么觉得", "replyUser": {"nickName": "读者乙"}}]}
        }]});
        let comments = parse_paragraph_comments(&raw).unwrap();
        assert_eq!(comments[0].row, 2);
        assert!(comments[0].content.contains("茶楼这句\n有意思"));
        assert_eq!(comments[0].replies[0].display_name, "读者乙");
        let novel = parse_novel_comments(&json!({"cmts": [{"commentId": "3", "displayName": "甲", "content": "好看", "isStick": "true", "replyNum": "2"}]}));
        assert!(novel[0].stick && novel[0].reply_num == 2);
    }
}
