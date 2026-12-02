//! Visual tokens carried over from the Kotlin Material 3 theme.
//! Liquid-glass blur is approximated by the painter; these colors are the
//! same product palette, not a new brand.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Rgba(pub u8, pub u8, pub u8, pub u8);

impl Rgba {
    pub const fn rgb(hex: u32) -> Self {
        Self(((hex >> 16) & 0xff) as u8, ((hex >> 8) & 0xff) as u8, (hex & 0xff) as u8, 0xff)
    }

    pub fn mix(self, other: Self, other_alpha: f32) -> Self {
        let keep = 1.0 - other_alpha;
        let mix = |a: u8, b: u8| (a as f32 * keep + b as f32 * other_alpha).round() as u8;
        Self(mix(self.0, other.0), mix(self.1, other.1), mix(self.2, other.2), 0xff)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Accent {
    Indigo,
    Ocean,
    Emerald,
    Teal,
    Amber,
    Rose,
    Crimson,
    Slate,
}

impl Accent {
    pub const ALL: [Accent; 8] = [
        Accent::Indigo, Accent::Ocean, Accent::Emerald, Accent::Teal,
        Accent::Amber, Accent::Rose, Accent::Crimson, Accent::Slate,
    ];

    pub fn label(self) -> &'static str {
        match self {
            Accent::Indigo => "极光靛蓝",
            Accent::Ocean => "晴空海蓝",
            Accent::Emerald => "松柏青翠",
            Accent::Teal => "青瓷湖蓝",
            Accent::Amber => "暖阳琥珀",
            Accent::Rose => "樱落绯红",
            Accent::Crimson => "朱砂丹红",
            Accent::Slate => "石墨极简",
        }
    }

    pub fn swatch(self) -> Rgba {
        Rgba::rgb(match self {
            Accent::Indigo => 0x5E5CE6,
            Accent::Ocean => 0x0A84FF,
            Accent::Emerald => 0x1F9D6E,
            Accent::Teal => 0x0E969C,
            Accent::Amber => 0xD97706,
            Accent::Rose => 0xE14B75,
            Accent::Crimson => 0xD04545,
            Accent::Slate => 0x475569,
        })
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ThemeMode { FollowSystem, Light, Dark }

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Palette {
    pub canvas: Rgba,
    pub surface: Rgba,
    pub text: Rgba,
    pub secondary: Rgba,
    pub accent: Rgba,
    pub oled: bool,
}

pub fn palette(mode: ThemeMode, system_dark: bool, accent: Accent) -> Palette {
    let dark = match mode {
        ThemeMode::Dark => true,
        ThemeMode::Light => false,
        ThemeMode::FollowSystem => system_dark,
    };
    if dark {
        Palette {
            canvas: Rgba::rgb(0x000000),
            surface: Rgba::rgb(0x121215),
            text: Rgba::rgb(0xF2F2F7),
            secondary: Rgba::rgb(0x8E8E93),
            accent: accent.swatch(),
            oled: true,
        }
    } else {
        Palette {
            canvas: Rgba::rgb(0xF2F3F7),
            surface: Rgba::rgb(0xFFFFFF),
            text: Rgba::rgb(0x1C1C22),
            secondary: Rgba::rgb(0x8A8A94),
            accent: accent.swatch(),
            oled: false,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ReaderPalette {
    pub background: Rgba,
    pub text: Rgba,
    pub secondary: Rgba,
    pub chrome: Rgba,
}

pub fn reader_palette(dark: bool) -> ReaderPalette {
    if dark {
        ReaderPalette {
            background: Rgba::rgb(0x000000),
            text: Rgba::rgb(0xDCDCE6),
            secondary: Rgba::rgb(0x858594),
            chrome: Rgba::rgb(0x0A0A0C),
        }
    } else {
        ReaderPalette {
            background: Rgba::rgb(0xF7F7FA),
            text: Rgba::rgb(0x1C1C22),
            secondary: Rgba::rgb(0x8A8A94),
            chrome: Rgba::rgb(0xFFFFFF),
        }
    }
}

pub fn origin_badge(origin: &str) -> (&'static str, Rgba) {
    match origin {
        "AI_CONTINUATION" | "AI_BRANCH" => ("[AI]", Rgba::rgb(0x5E5CE6)),
        "BRANCH" => ("[分]", Rgba::rgb(0xFF6482)),
        _ => ("[原]", Rgba::rgb(0x8E8E93)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn eight_accents_and_oled_dark() {
        assert_eq!(Accent::ALL.len(), 8);
        let dark = palette(ThemeMode::Dark, false, Accent::Indigo);
        assert_eq!(dark.canvas, Rgba::rgb(0x000000));
        assert!(dark.oled);
        assert_eq!(origin_badge("ORIGINAL").0, "[原]");
        assert_eq!(origin_badge("AI_CONTINUATION").0, "[AI]");
        assert_eq!(reader_palette(true).background, Rgba::rgb(0x000000));
    }
}
