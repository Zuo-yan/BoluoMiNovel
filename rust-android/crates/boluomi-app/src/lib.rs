//! BoluoMiNovel session and software UI.
//!
//! The Android binary paints this frame into a native window. Host tests and
//! the desktop preview use the same pixels.

mod font;
mod model;
mod paint;

pub use font::Typeface;
pub use model::{Action, NovelApp, Outbound, Screen, ViewModel, CLOUD_ORIGIN};
pub use paint::{draw, Frame};

pub fn render(app: &mut NovelApp) -> Frame {
    let view = app.view();
    let frame = paint::draw(&view, &mut app.font, app.width, app.height);
    app.hits = frame.hits.clone();
    frame
}
