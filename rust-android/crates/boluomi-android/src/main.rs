fn main() {
    #[cfg(not(target_os = "android"))]
    boluomi_android::preview();
}
