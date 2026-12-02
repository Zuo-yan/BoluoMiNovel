//! Paragraph BM25 plus optional vector rerank.
//!
//! Tokenization matches the Kotlin index: CJK runs become character bigrams
//! and unigrams; Latin and digit runs stay whole words. Vectors are big-endian
//! f32 so a cache written by either client can be read by the other.

use std::collections::HashMap;

use crate::text::{chapter_content_hash, snippet_hash};

const BM25_K: f64 = 1.4;
const BM25_B: f64 = 0.72;
const MAX_DOC_CHARS: usize = 40_000;
pub const CHUNK_TARGET_CHARS: usize = 480;
pub const CHUNK_MAX_CHARS: usize = 650;
pub const CHUNK_OVERLAP_CHARS: usize = 100;

#[derive(Debug, Clone, PartialEq)]
pub struct IndexedChapter {
    pub id: String,
    pub index: usize,
    pub title: String,
    pub content: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct RetrievedSnippet {
    pub chapter_id: String,
    pub chapter_index: usize,
    pub chapter_title: String,
    pub snippet: String,
    pub score: f64,
    pub used_embedding: bool,
}

#[derive(Debug, Clone)]
struct IndexedChunk {
    chapter_id: String,
    chapter_index: usize,
    chapter_title: String,
    snippet: String,
}

pub struct ChapterSearchIndex {
    chunks: Vec<IndexedChunk>,
    postings: HashMap<String, HashMap<usize, i32>>,
    doc_lengths: Vec<i32>,
    avg_doc_length: f64,
}

pub fn tokenize_for_index(text: &str) -> Vec<String> {
    let mut terms = Vec::new();
    let mut buf = String::new();
    let mut buf_has_cjk = false;
    let flush = |buf: &mut String, buf_has_cjk: &mut bool, terms: &mut Vec<String>| {
        let token = std::mem::take(buf);
        let cjk = *buf_has_cjk;
        *buf_has_cjk = false;
        if token.is_empty() {
            return;
        }
        if !cjk {
            terms.push(token);
            return;
        }
        let chars: Vec<char> = token.chars().collect();
        if chars.len() == 1 {
            terms.push(token);
            return;
        }
        for index in 0..chars.len() - 1 {
            terms.push(chars[index..=index + 1].iter().collect());
        }
        for ch in chars {
            terms.push(ch.to_string());
        }
    };
    for ch in text.chars() {
        if is_cjk(ch) {
            if !buf.is_empty() && !buf_has_cjk {
                flush(&mut buf, &mut buf_has_cjk, &mut terms);
            }
            buf.push(ch);
            buf_has_cjk = true;
        } else if ch.is_alphanumeric() {
            if buf_has_cjk {
                flush(&mut buf, &mut buf_has_cjk, &mut terms);
            }
            for lower in ch.to_lowercase() {
                buf.push(lower);
            }
            buf_has_cjk = false;
        } else {
            flush(&mut buf, &mut buf_has_cjk, &mut terms);
        }
    }
    flush(&mut buf, &mut buf_has_cjk, &mut terms);
    terms
}

fn is_cjk(ch: char) -> bool {
    matches!(ch as u32,
        0x3400..=0x4DBF | 0x4E00..=0x9FFF | 0xF900..=0xFAFF | 0x20000..=0x2A6DF
    )
}

impl ChapterSearchIndex {
    pub fn build(chapters: &[IndexedChapter]) -> Self {
        let mut chunks = Vec::new();
        for chapter in chapters {
            for snippet in split_chapter_snippets(&chapter.content, &chapter.title) {
                chunks.push(IndexedChunk {
                    chapter_id: chapter.id.clone(),
                    chapter_index: chapter.index,
                    chapter_title: chapter.title.clone(),
                    snippet,
                });
            }
        }
        let mut postings: HashMap<String, HashMap<usize, i32>> = HashMap::new();
        let mut doc_lengths = vec![0i32; chunks.len()];
        let mut total = 0i64;
        for (chunk_index, chunk) in chunks.iter().enumerate() {
            let text = format!("{}\n{}", chunk.chapter_title, chunk.snippet);
            let terms = tokenize_for_index(&text);
            doc_lengths[chunk_index] = terms.len() as i32;
            total += terms.len() as i64;
            for term in terms {
                *postings.entry(term).or_default().entry(chunk_index).or_insert(0) += 1;
            }
        }
        let avg = if chunks.is_empty() { 1.0 } else { total as f64 / chunks.len() as f64 };
        Self { chunks, postings, doc_lengths, avg_doc_length: avg.max(1.0) }
    }

    pub fn search_snippets(
        &self,
        query: &str,
        top_k: usize,
        max_chapter_index: Option<usize>,
        exclude: &[String],
        distinct_chapters: bool,
    ) -> Vec<RetrievedSnippet> {
        if top_k == 0 || self.chunks.is_empty() {
            return Vec::new();
        }
        let mut query_terms = tokenize_for_index(query);
        query_terms.sort();
        query_terms.dedup();
        if query_terms.is_empty() {
            return Vec::new();
        }
        let total_docs = self.chunks.len() as f64;
        let mut scores: HashMap<usize, f64> = HashMap::new();
        for term in &query_terms {
            let Some(doc_map) = self.postings.get(term) else { continue };
            let df = doc_map.len() as f64;
            let idf = ((total_docs - df + 0.5) / (df + 0.5) + 1.0).ln();
            for (chunk_index, tf) in doc_map {
                let chunk = &self.chunks[*chunk_index];
                if exclude.iter().any(|id| id == &chunk.chapter_id) {
                    continue;
                }
                if max_chapter_index.is_some_and(|limit| chunk.chapter_index > limit) {
                    continue;
                }
                let tf = *tf as f64;
                let length = self.doc_lengths[*chunk_index] as f64;
                let tf_norm = (tf * (BM25_K + 1.0))
                    / (tf + BM25_K * (1.0 - BM25_B + BM25_B * length / self.avg_doc_length));
                *scores.entry(*chunk_index).or_insert(0.0) += idf * tf_norm;
            }
        }
        let mut ranked: Vec<_> = scores.into_iter().collect();
        ranked.sort_by(|left, right| right.1.partial_cmp(&left.1).unwrap_or(std::cmp::Ordering::Equal));
        let ranked: Vec<RetrievedSnippet> = ranked.into_iter().map(|(index, score)| {
            let chunk = &self.chunks[index];
            RetrievedSnippet {
                chapter_id: chunk.chapter_id.clone(),
                chapter_index: chunk.chapter_index,
                chapter_title: chunk.chapter_title.clone(),
                snippet: chunk.snippet.clone(),
                score,
                used_embedding: false,
            }
        }).collect();
        if !distinct_chapters {
            return ranked.into_iter().take(top_k).collect();
        }
        let mut seen = Vec::new();
        let mut result = Vec::new();
        for item in ranked {
            if seen.iter().any(|id: &String| id == &item.chapter_id) {
                continue;
            }
            seen.push(item.chapter_id.clone());
            result.push(item);
            if result.len() >= top_k {
                break;
            }
        }
        result
    }

    pub fn sample_candidate_snippets(
        &self,
        limit: usize,
        max_chapter_index: Option<usize>,
        exclude: &[String],
    ) -> Vec<RetrievedSnippet> {
        if limit == 0 {
            return Vec::new();
        }
        let eligible: Vec<_> = self.chunks.iter().filter(|chunk| {
            !exclude.iter().any(|id| id == &chunk.chapter_id)
                && max_chapter_index.map(|limit| chunk.chapter_index <= limit).unwrap_or(true)
        }).collect();
        if eligible.is_empty() {
            return Vec::new();
        }
        let picked: Vec<&IndexedChunk> = if eligible.len() <= limit {
            eligible
        } else {
            let step = eligible.len() as f64 / limit as f64;
            (0..limit).map(|index| eligible[((index as f64) * step) as usize]).collect()
        };
        picked.into_iter().map(|chunk| RetrievedSnippet {
            chapter_id: chunk.chapter_id.clone(),
            chapter_index: chunk.chapter_index,
            chapter_title: chunk.chapter_title.clone(),
            snippet: chunk.snippet.clone(),
            score: 0.0,
            used_embedding: false,
        }).collect()
    }
}

pub fn split_chapter_into_snippets(content: &str) -> Vec<String> {
    let chars: Vec<char> = content.chars().take(MAX_DOC_CHARS).collect();
    let bounded: String = chars.into_iter().collect::<String>().trim().to_string();
    if bounded.is_empty() {
        return Vec::new();
    }
    if bounded.chars().count() <= CHUNK_MAX_CHARS {
        return vec![bounded];
    }
    // Kotlin splits on `\n+`, which collapses blank lines.
    let paragraphs = collapse_newline_paragraphs(&bounded);
    let mut raw_pieces = Vec::new();
    for para in paragraphs {
        if para.chars().count() <= CHUNK_MAX_CHARS {
            raw_pieces.push(para);
        } else {
            let chars: Vec<char> = para.chars().collect();
            let mut start = 0usize;
            while start < chars.len() {
                let end = (start + CHUNK_TARGET_CHARS).min(chars.len());
                raw_pieces.push(chars[start..end].iter().collect());
                if end >= chars.len() {
                    break;
                }
                start = (end - CHUNK_OVERLAP_CHARS).max(start + 1);
            }
        }
    }
    let mut chunks = Vec::new();
    let mut buf = String::new();
    let mut last_tail = String::new();
    for piece in raw_pieces {
        if buf.is_empty() {
            if !last_tail.is_empty()
                && piece.chars().count() + last_tail.chars().count() + 1 <= CHUNK_MAX_CHARS
            {
                buf.push_str(&last_tail);
                buf.push('\n');
            }
            buf.push_str(&piece);
        } else if buf.chars().count() + 1 + piece.chars().count() <= CHUNK_TARGET_CHARS {
            buf.push('\n');
            buf.push_str(&piece);
        } else {
            let finished = buf.trim().to_string();
            if !finished.is_empty() {
                chunks.push(finished.clone());
            }
            last_tail = tail_chars(&finished, CHUNK_OVERLAP_CHARS);
            buf.clear();
            if !last_tail.is_empty()
                && piece.chars().count() + last_tail.chars().count() + 1 <= CHUNK_MAX_CHARS
            {
                buf.push_str(&last_tail);
                buf.push('\n');
            }
            buf.push_str(&piece);
        }
    }
    if !buf.is_empty() {
        let tail = buf.trim().to_string();
        if !tail.is_empty() {
            chunks.push(tail);
        }
    }
    chunks
}

fn collapse_newline_paragraphs(text: &str) -> Vec<String> {
    text.split(|ch| ch == '\n')
        .map(str::trim)
        .filter(|part| !part.is_empty())
        .map(ToOwned::to_owned)
        .collect()
}

fn split_chapter_snippets(content: &str, title: &str) -> Vec<String> {
    let snippets = split_chapter_into_snippets(content);
    if !snippets.is_empty() {
        snippets
    } else if !title.trim().is_empty() {
        vec![title.to_string()]
    } else {
        Vec::new()
    }
}

fn tail_chars(text: &str, count: usize) -> String {
    let chars: Vec<char> = text.chars().collect();
    if chars.len() <= count {
        text.to_string()
    } else {
        chars[chars.len() - count..].iter().collect()
    }
}

pub fn cosine_similarity(left: &[f32], right: &[f32]) -> f64 {
    if left.is_empty() || left.len() != right.len() {
        return 0.0;
    }
    let mut dot = 0.0;
    let mut norm_a = 0.0;
    let mut norm_b = 0.0;
    for (x, y) in left.iter().zip(right) {
        let x = *x as f64;
        let y = *y as f64;
        dot += x * y;
        norm_a += x * x;
        norm_b += y * y;
    }
    let denom = norm_a.sqrt() * norm_b.sqrt();
    if denom <= 1e-12 { 0.0 } else { (dot / denom).clamp(-1.0, 1.0) }
}

pub fn encode_vector(vector: &[f32]) -> Vec<u8> {
    let mut bytes = Vec::with_capacity(vector.len() * 4);
    for value in vector {
        bytes.extend_from_slice(&value.to_be_bytes());
    }
    bytes
}

pub fn decode_vector(bytes: &[u8]) -> Option<Vec<f32>> {
    if bytes.is_empty() || bytes.len() % 4 != 0 {
        return None;
    }
    Some(bytes.chunks_exact(4).map(|chunk| f32::from_be_bytes(chunk.try_into().unwrap())).collect())
}

pub fn rerank_snippets(candidates: &[RetrievedSnippet], query: &[f32], vectors: &[Vec<f32>], top_k: usize) -> Vec<RetrievedSnippet> {
    if candidates.is_empty() || candidates.len() != vectors.len() {
        return Vec::new();
    }
    let max_bm25 = candidates.iter().map(|item| item.score).fold(1e-9, f64::max).max(1e-9);
    let cos_scores: Vec<f64> = vectors.iter().map(|vector| cosine_similarity(query, vector).clamp(-1.0, 1.0)).collect();
    let min_cos = cos_scores.iter().copied().fold(f64::INFINITY, f64::min);
    let max_cos = cos_scores.iter().copied().fold(f64::NEG_INFINITY, f64::max);
    let mut ranked: Vec<RetrievedSnippet> = candidates.iter().enumerate().map(|(index, item)| {
        let bm25_norm = (item.score / max_bm25).clamp(0.0, 1.0);
        let cos_norm = if max_cos > min_cos + 1e-9 {
            ((cos_scores[index] - min_cos) / (max_cos - min_cos)).clamp(0.0, 1.0)
        } else {
            ((cos_scores[index] + 1.0) / 2.0).clamp(0.0, 1.0)
        };
        RetrievedSnippet { score: 0.45 * bm25_norm + 0.55 * cos_norm, used_embedding: true, ..item.clone() }
    }).collect();
    ranked.sort_by(|left, right| right.score.partial_cmp(&left.score).unwrap_or(std::cmp::Ordering::Equal));
    let mut seen = Vec::new();
    ranked.retain(|item| {
        if seen.iter().any(|id: &String| id == &item.chapter_id) {
            return false;
        }
        seen.push(item.chapter_id.clone());
        true
    });
    ranked.truncate(top_k);
    ranked
}

pub fn vector_cache_key(provider_id: &str, model: &str, book_id: &str, chapter_id: &str, snippet: &str) -> String {
    format!("{provider_id}|{model}|{book_id}|{chapter_id}|{}", snippet_hash(snippet))
}

pub fn parse_summary_reply(raw_text: &str) -> Option<(String, String)> {
    let cleaned = raw_text.trim();
    if cleaned.is_empty() {
        return None;
    }
    let summary_match = capture_labeled(cleaned, "剧情摘要");
    let state_match = capture_labeled(cleaned, "人物与伏笔状态");
    let summary_source = summary_match.unwrap_or_else(|| cleaned.lines().next().unwrap_or("").to_string());
    let summary = collapse_ws(&summary_source);
    let summary: String = summary.chars().take(260).collect();
    if summary.is_empty() {
        return None;
    }
    let states: String = collapse_ws(&state_match.unwrap_or_default()).chars().take(180).collect();
    Some((summary, states))
}

fn capture_labeled(text: &str, label: &str) -> Option<String> {
    let marker = format!("【{label}】");
    let start = text.find(&marker)?;
    let rest = &text[start + marker.len()..];
    let rest = rest.trim_start_matches(['：', ':', ' ', '\t']);
    let end = rest.find("\n【").unwrap_or(rest.len());
    Some(rest[..end].trim().to_string())
}

fn collapse_ws(text: &str) -> String {
    text.split_whitespace().collect::<Vec<_>>().join(" ")
}

pub fn content_hash_for_chapter(chapter: &IndexedChapter) -> String {
    chapter_content_hash(&chapter.title, &chapter.content)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn late_paragraph_clue_is_the_hit() {
        let filler1 = "开篇描写清晨薄雾笼罩着石桥与古镇街道，茶铺掌柜正在擦拭柜台，行人稀少，风声轻微拂过瓦片。".repeat(12);
        let filler2 = "午后集市逐渐喧闹起来，商贩叫卖声此起彼伏，主角站在街角观察往来马车与巡逻守卫。".repeat(12);
        let clue = "直到夜深人静时，林昼点亮油灯仔细端详那枚旧物，终于看清青铜戒指内侧刻着一行小字：星陨历七年赠予陆沉。";
        let content = format!("{filler1}\n\n{filler2}\n\n{clue}");
        assert!(content.chars().count() > 900);
        let index = ChapterSearchIndex::build(&[IndexedChapter {
            id: "ch-12".into(),
            index: 11,
            title: "第十二章 旧物微光".into(),
            content,
        }]);
        let hits = index.search_snippets("青铜戒指内侧刻着什么小字", 2, None, &[], true);
        assert!(!hits.is_empty());
        assert_eq!(hits[0].chapter_id, "ch-12");
        assert!(hits[0].snippet.contains("青铜戒指内侧刻着一行小字"));
        assert!(!hits[0].snippet.starts_with("开篇描写清晨薄雾"));
        assert!(!hits[0].used_embedding);
    }

    #[test]
    fn vectors_roundtrip_and_rerank() {
        let vector = [0.125f32, -0.875, 0.0, 1.5, -3.25];
        let decoded = decode_vector(&encode_vector(&vector)).unwrap();
        assert_eq!(decoded, vector);
        assert!(decode_vector(&[]).is_none());
        assert!(decode_vector(&[1, 2, 3]).is_none());
        assert!((cosine_similarity(&[1.0, 0.0], &[3.0, 0.0]) - 1.0).abs() < 1e-6);
        assert!(cosine_similarity(&[1.0, 0.0], &[0.0, 1.0]).abs() < 1e-6);
        assert_eq!(cosine_similarity(&[1.0], &[1.0, 2.0]), 0.0);
        let candidates = vec![
            RetrievedSnippet { chapter_id: "a".into(), chapter_index: 0, chapter_title: "甲".into(), snippet: "甲".into(), score: 1.0, used_embedding: false },
            RetrievedSnippet { chapter_id: "b".into(), chapter_index: 1, chapter_title: "乙".into(), snippet: "乙".into(), score: 0.2, used_embedding: false },
        ];
        let ranked = rerank_snippets(&candidates, &[1.0, 0.0], &[vec![0.0, 1.0], vec![1.0, 0.0]], 2);
        assert_eq!(ranked[0].chapter_id, "b");
        assert!(ranked[0].used_embedding);
    }

    #[test]
    fn summary_parser_and_spoiler_cutoff() {
        let formatted = "【剧情摘要】：主角在黑市拍卖会拍下残破罗盘，意外触发追杀。\n【人物与伏笔状态】：主角暗伤未愈；神秘买家身份待揭晓。";
        let parsed = parse_summary_reply(formatted).unwrap();
        assert_eq!(parsed.0, "主角在黑市拍卖会拍下残破罗盘，意外触发追杀。");
        assert_eq!(parsed.1, "主角暗伤未愈；神秘买家身份待揭晓。");
        let fallback = parse_summary_reply("仅输出一段纯文本摘要。").unwrap();
        assert_eq!(fallback.0, "仅输出一段纯文本摘要。");
        assert_eq!(fallback.1, "");
        let index = ChapterSearchIndex::build(&[
            IndexedChapter { id: "early".into(), index: 0, title: "序".into(), content: "青铜戒指出现在序章。".into() },
            IndexedChapter { id: "later".into(), index: 3, title: "后".into(), content: "青铜戒指再次出现。".into() },
        ]);
        let safe = index.search_snippets("青铜戒指", 5, Some(0), &[], true);
        assert!(safe.iter().all(|hit| hit.chapter_index <= 0));
    }
}
