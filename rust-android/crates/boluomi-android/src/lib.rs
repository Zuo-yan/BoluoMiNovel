//! Android entry for the Rust client.
//!
//! The host build previews a frame. The Android build is a `cdylib` whose
//! `android_main` is started by `NativeActivity`, so the application code does
//! not include a Kotlin or Java source file.

#[cfg(not(target_os = "android"))]
mod host;

#[cfg(target_os = "android")]
mod android;

#[cfg(not(target_os = "android"))]
pub use host::preview;

#[cfg(target_os = "android")]
#[no_mangle]
fn android_main(app: android_activity::AndroidApp) {
    android::run(app);
}
