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
    let mut painted = false;
    alog("android loop started");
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
                        let (origin_x, origin_y, _, _) = content_frame(&app);
                        novel.tap(x - origin_x, y - origin_y);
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
        if redraw || !painted {
            let ok = paint(&app, &mut novel);
            if ok && !painted {
                alog(&format!("content frame {:?}", content_frame(&app)));
            }
            painted = ok;
        }
    }
}

fn paint(app: &AndroidApp, novel: &mut NovelApp) -> bool {
    let Some(window) = app.native_window() else { return false };
    let width = window.width().max(1);
    let height = window.height().max(1);
    let _ = window.set_buffers_geometry(width, height, Some(HardwareBufferFormat::R8G8B8A8_UNORM));
    let (origin_x, origin_y, view_w, view_h) = content_frame(app);
    let density = app.config().density().map(|dpi| (dpi as f32 / 160.0).max(1.0)).unwrap_or(2.0);
    novel.resize(view_w, view_h, density);
    let frame = render(novel);
    let Ok(mut buffer) = window.lock(None) else {
        alog("window lock failed");
        return false;
    };
    let format = buffer.format();
    let bpp = format.bytes_per_pixel().unwrap_or(0);
    if !matches!(format, HardwareBufferFormat::R8G8B8A8_UNORM | HardwareBufferFormat::R8G8B8X8_UNORM) || bpp != 4 {
        alog(&format!("window format {format:?} bpp {bpp}"));
        return false;
    }
    let stride = buffer.stride();
    let Some(bytes) = buffer.bytes() else { return false };
    let row_bytes = stride * 4;
    for y in 0..view_h as usize {
        for x in 0..view_w as usize {
            let src = (y * view_w as usize + x) * 4;
            let dst = ((y + origin_y as usize) * row_bytes) + (x + origin_x as usize) * 4;
            if src + 3 >= frame.pixels.len() || dst + 3 >= bytes.len() {
                continue;
            }
            bytes[dst].write(frame.pixels[src]);
            bytes[dst + 1].write(frame.pixels[src + 1]);
            bytes[dst + 2].write(frame.pixels[src + 2]);
            bytes[dst + 3].write(255);
        }
    }
    true
}

fn content_frame(app: &AndroidApp) -> (i32, i32, i32, i32) {
    let window = app.native_window();
    let full_w = window.as_ref().map(|window| window.width().max(1)).unwrap_or(1);
    let full_h = window.as_ref().map(|window| window.height().max(1)).unwrap_or(1);
    let rect = app.content_rect();
    if rect.right > rect.left && rect.bottom > rect.top {
        (rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top)
    } else {
        (0, 0, full_w, full_h)
    }
}

fn alog(message: &str) {
    let Ok(text) = std::ffi::CString::new(message) else { return };
    unsafe {
        __android_log_write(4, b"boluomi\0".as_ptr().cast(), text.as_ptr().cast());
    }
}

extern "C" {
    fn __android_log_write(priority: i32, tag: *const i8, text: *const i8) -> i32;
}

fn motion_up(event: &android_activity::input::InputEvent) -> Option<(i32, i32)> {
    let android_activity::input::InputEvent::MotionEvent(motion) = event else { return None };
    if motion.action() != android_activity::input::MotionAction::Up {
        return None;
    }
    let pointer = motion.pointers().next()?;
    Some((pointer.x() as i32, pointer.y() as i32))
}

fn auth_url(body: &str) -> Option<String> {
    let value: serde_json::Value = serde_json::from_str(body).ok()?;
    let url = value.get("url")?.as_str()?;
    url.starts_with("https://").then(|| url.to_string())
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
                match auth_url(&text) {
                    Some(url) => match platform::open_url(app, &url) {
                        Ok(()) => novel.status = "已打开浏览器。请在页面上完成授权，再回到应用。".into(),
                        Err(error) => novel.status = format!("拿到了授权链接，但浏览器没有打开：{error}"),
                    },
                    None => novel.status = "登录响应里没有 https 授权链接。".into(),
                }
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
