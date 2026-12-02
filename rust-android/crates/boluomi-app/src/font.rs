//! Glyph rasterizer for the software frame.
//! Chinese comes from Droid Sans Fallback. Latin, digits, and ASCII
//! punctuation come from Roboto, because the fallback face has none of them.
//! Both faces are Apache-2.0.

use std::collections::HashMap;

use ab_glyph::{Font, FontVec, PxScale};

const CJK_BYTES: &[u8] = include_bytes!("../../../assets/fonts/DroidSansFallbackFull.ttf");
const LATIN_BYTES: &[u8] = include_bytes!("../../../assets/fonts/Roboto-Regular.ttf");

pub struct Typeface {
    fonts: Vec<FontVec>,
    cache: HashMap<(char, u16), Stamp>,
}

struct Stamp {
    advance: f32,
    left: i32,
    top: i32,
    width: u32,
    height: u32,
    coverage: Vec<u8>,
}

impl Typeface {
    pub fn bundled() -> Self {
        let cjk = FontVec::try_from_vec(CJK_BYTES.to_vec()).expect("Droid Sans Fallback");
        let latin = FontVec::try_from_vec(LATIN_BYTES.to_vec()).expect("Roboto");
        Self { fonts: vec![cjk, latin], cache: HashMap::new() }
    }

    pub fn covers(&self, ch: char) -> bool {
        self.fonts.iter().any(|font| font.glyph_id(ch).0 != 0)
    }

    fn face_for(&self, ch: char) -> &FontVec {
        self.fonts.iter().find(|font| font.glyph_id(ch).0 != 0).unwrap_or(&self.fonts[0])
    }

    pub fn advance(&mut self, ch: char, size: f32) -> f32 {
        self.stamp(ch, size).advance
    }

    pub fn blit(&mut self, ch: char, size: f32, origin_x: i32, baseline: i32, color: [u8; 4], pixels: &mut [u8], width: i32, height: i32) -> f32 {
        let stamp = self.stamp(ch, size);
        let advance = stamp.advance;
        let left = origin_x + stamp.left;
        let top = baseline + stamp.top;
        for row in 0..stamp.height {
            for col in 0..stamp.width {
                let coverage = stamp.coverage[(row * stamp.width + col) as usize];
                if coverage == 0 {
                    continue;
                }
                let x = left + col as i32;
                let y = top + row as i32;
                if x < 0 || y < 0 || x >= width || y >= height {
                    continue;
                }
                let index = ((y * width + x) * 4) as usize;
                let alpha = coverage as f32 / 255.0;
                for channel in 0..3 {
                    let dst = pixels[index + channel] as f32;
                    pixels[index + channel] = (dst + (color[channel] as f32 - dst) * alpha) as u8;
                }
                pixels[index + 3] = 255;
            }
        }
        advance
    }

    fn stamp(&mut self, ch: char, size: f32) -> &Stamp {
        let key = (ch, size.round() as u16);
        if !self.cache.contains_key(&key) {
            let built = self.raster(ch, size);
            self.cache.insert(key, built);
        }
        self.cache.get(&key).unwrap()
    }

    fn raster(&self, ch: char, size: f32) -> Stamp {
        let scale = PxScale::from(size.max(8.0));
        let font = self.face_for(ch);
        let id = font.glyph_id(ch);
        let units = font.units_per_em().unwrap_or(1000.0);
        let advance = font.h_advance_unscaled(id) * scale.x / units;
        if id.0 == 0 {
            return Stamp { advance: advance.max(size * 0.5), left: 0, top: 0, width: 0, height: 0, coverage: Vec::new() };
        }
        let glyph = id.with_scale(scale);
        let Some(outlined) = font.outline_glyph(glyph) else {
            return Stamp { advance: advance.max(size * 0.5), left: 0, top: 0, width: 0, height: 0, coverage: Vec::new() };
        };
        let bounds = outlined.px_bounds();
        let width = bounds.width().ceil().max(0.0) as u32;
        let height = bounds.height().ceil().max(0.0) as u32;
        let mut coverage = vec![0u8; (width * height) as usize];
        outlined.draw(|x, y, c| {
            if x < width && y < height {
                coverage[(y * width + x) as usize] = (c * 255.0) as u8;
            }
        });
        Stamp {
            advance: advance.max(1.0),
            left: bounds.min.x.floor() as i32,
            top: bounds.min.y.floor() as i32,
            width,
            height,
            coverage,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bundled_faces_cover_cjk_latin_digits_and_punctuation() {
        let face = Typeface::bundled();
        for ch in ['书', '夜', '3', 'A', 'a', '·', ':', '.', '[', ']'] {
            assert!(face.covers(ch), "missing glyph {ch}");
        }
    }
}
