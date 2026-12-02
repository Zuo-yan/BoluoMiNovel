use boluomi_app::{render, NovelApp};

pub fn preview() {
    let mut app = NovelApp::demo(390, 844);
    let shelf = render(&mut app);
    write_ppm("boluomi-shelf.ppm", shelf.width, shelf.height, &shelf.pixels);
    app.perform(boluomi_app::Action::OpenBook(0));
    let reader = render(&mut app);
    write_ppm("boluomi-reader.ppm", reader.width, reader.height, &reader.pixels);
    println!("菡萝蜜小说 {}x{} 书架与阅读帧已写出", shelf.width, shelf.height);
}

fn write_ppm(path: &str, width: i32, height: i32, pixels: &[u8]) {
    use std::io::Write;
    let mut file = std::fs::File::create(path).expect("ppm");
    writeln!(file, "P6\n{width} {height}\n255").unwrap();
    for pixel in pixels.chunks(4) {
        file.write_all(&pixel[..3]).unwrap();
    }
}
