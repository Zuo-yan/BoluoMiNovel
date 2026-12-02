//! Portable BoluoMiNovel domain logic.
//!
//! This crate is the application core of the Rust Android client. It does not
//! link Android, Compose, or the Go server. The Go service in `cloud/` stays
//! the source of truth for the sync wire format implemented in [`cloud`].

pub mod ai;
pub mod cloud;
pub mod creation;
pub mod outline;
pub mod prompts;
pub mod rag;
pub mod reader;
pub mod sf;
pub mod text;
pub mod theme;
pub mod tts;

pub use text::{import_bytes, BookExport, ParsedBook, ParsedChapter, SourceKind};
