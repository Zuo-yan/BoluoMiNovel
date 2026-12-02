//! NativeActivity loop. Pixels come from the shared software frame.
//! HTTPS uses the platform `HttpURLConnection`. The file key that seals API
//! keys is wrapped by Android Keystore. Neither path adds Java source.

use std::time::Duration;

use android_activity::{AndroidApp, InputStatus, MainEvent, PollEvent};
use boluomi_app::{render, NovelApp};
use ndk::hardware_buffer_format::HardwareBufferFormat;

mod platform;

pub fn run(app: AndroidApp) {
    let mut novel = NovelApp::demo(390, 844);
    if let Some(key) = platform::load_or_create_file_key(&app) {
        novel.file_key = key;
    }
    let mut seen_request = 0u64;
    let mut quit = false;
    while !quit {
        let mut redraw = false;
        let mut input = false;
        app.poll_events(Some(Duration::from_millis(16)), |event| match event {
            PollEvent::Main(MainEvent::Destroy) => quit = true,
            PollEvent::Main(MainEvent::InitWindow { .. })
            | PollEvent::Main(MainEvent::WindowResized { .. })
            | PollEvent::Main(MainEvent::RedrawNeeded { .. })
            | PollEvent::Main(MainEvent::ContentRectChanged { .. }) => redraw = true,
            PollEvent::Main(MainEvent::InputAvailable) => input = true,
            _ => {}
        });
        if quit {
            break;
        }
        if input {
            if let Ok(mut iter) = app.input_events_iter() {
                while iter.next(|event| {
                    if let Some((x, y)) = motion_up(event) {
                        novel.tap(x, y);
                        redraw = true;
                    }
                    InputStatus::Handled
                }) {}
            }
        }
        if novel.request_generation != seen_request {
            seen_request = novel.request_generation;
            if let Some(request) = novel.last_request.clone() {
                dispatch(&app, &mut novel, &request);
                redraw = true;
            }
        }
        if redraw {
            paint(&app, &mut novel);
        }
    }
}

fn paint(app: &AndroidApp, novel: &mut NovelApp) {
    let Some(window) = app.native_window() else { return };
    let width = window.width().max(1);
    let height = window.height().max(1);
    let density = app.config().density().map(|dpi| (dpi as f32 / 160.0).max(1.0)).unwrap_or(2.0);
    novel.resize(width, height, density);
    let frame = render(novel);
    let Ok(mut buffer) = window.lock(None) else { return };
    let format = buffer.format();
    if !matches!(format, HardwareBufferFormat::R8G8B8A8_UNORM | HardwareBufferFormat::R8G8B8X8_UNORM) {
        log::warn!("unsupported window format {format:?}");
        return;
    }
    let stride = buffer.stride();
    let Some(bytes) = buffer.bytes() else { return };
    let row_bytes = stride * 4;
    for y in 0..height as usize {
        for x in 0..width as usize {
            let src = (y * width as usize + x) * 4;
            let dst = y * row_bytes + x * 4;
            if src + 3 >= frame.pixels.len() || dst + 3 >= bytes.len() {
                continue;
            }
            bytes[dst].write(frame.pixels[src]);
            bytes[dst + 1].write(frame.pixels[src + 1]);
            bytes[dst + 2].write(frame.pixels[src + 2]);
            bytes[dst + 3].write(255);
        }
    }
}

fn motion_up(event: &android_activity::input::InputEvent) -> Option<(i32, i32)> {
    let android_activity::input::InputEvent::MotionEvent(motion) = event else { return None };
    if motion.action() != android_activity::input::MotionAction::Up {
        return None;
    }
    let pointer = motion.pointers().next()?;
    Some((pointer.x() as i32, pointer.y() as i32))
}

fn dispatch(app: &AndroidApp, novel: &mut NovelApp, request: &boluomi_app::Outbound) {
    let headers = request.headers.clone();
    match platform::http(app, &request.method, &request.url, &headers, &request.body) {
        Ok((status, body)) if (200..300).contains(&status) || status == 204 => {
            let text = String::from_utf8_lossy(&body);
            if request.url.contains("/v1/sync") && request.method == "GET" {
                if let Err(error) = novel.continue_sync(&text) {
                    novel.status = error;
                }
            } else if request.url.contains("/v1/sync") {
                novel.after_sync_push();
            } else if request.url.contains("/v1/auth/start") {
                novel.status = "登录已开始。请在浏览器完成 Google 或 Microsoft 授权，再回到应用。".into();
            } else if request.url.contains("api.sfacg.com") && request.method == "GET" {
                if let Ok(value) = serde_json::from_str(&text) {
                    novel.apply_search(&value);
                }
            } else if novel.pending_model() {
                novel.accept_model_response(&text);
            } else {
                novel.status = format!("请求完成 HTTP {status}");
            }
        }
        Ok((status, body)) => {
            if status == 409 && request.url.contains("/v1/sync") && novel.retry_sync_conflict() {
                return;
            }
            if novel.pending_model() {
                novel.abandon_model();
            }
            let detail = String::from_utf8_lossy(&body);
            novel.status = format!("HTTP {status} {}", detail.chars().take(80).collect::<String>());
        }
        Err(error) => {
            if novel.pending_model() {
                novel.abandon_model();
            }
            novel.status = error;
        }
    }
}
