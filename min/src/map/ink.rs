//! Repaints map tiles in the colours of the look. Water, parks and main roads are told apart by
//! their colour in the source tiles; all the greys go through one ramp by brightness.

use crate::api::Frame;
use crate::theme::Palette;
use min_ui::Color;

/// The land colour, drawn where no tile is yet.
pub fn land(p: &Palette) -> Color {
    p.base.lerp(p.accent, 0.08).lerp(p.text, 0.1)
}

/// Brightness (0 to 1) of a pixel to the colour it gets. A 256-step table through the stops.
fn ramp(stops: &[(f32, Color)]) -> Vec<Color> {
    (0..256)
        .map(|i| {
            let t = i as f32 / 255.0;
            let hi = stops.iter().position(|s| s.0 >= t).unwrap_or(stops.len() - 1).max(1);
            let ((t0, a), (t1, b)) = (stops[hi - 1], stops[hi]);
            a.lerp(b, if t1 > t0 { ((t - t0) / (t1 - t0)).clamp(0.0, 1.0) } else { 0.0 })
        })
        .collect()
}

/// Water, parks, main roads and the rest keep their meaning; alpha stays.
pub fn repaint(tile: &mut Frame, p: &Palette) {
    let land = land(p);
    let ink = |k: f32| land.lerp(p.text, k);
    // Labels read on the land, road edges stand a little off it, buildings step back towards the page.
    let grey = ramp(&[
        (0.0, ink(0.92)),
        (0.35, ink(0.8)),
        (0.55, ink(0.45)),
        (0.73, ink(0.24)),
        (0.79, land.lerp(p.base, 0.35)),
        (0.86, land.lerp(p.base, 0.35)),
        (0.9, land),
        (0.955, land),
        (1.0, ink(0.12)),
    ]);
    let (sea, green) = if p.dark { (Color::hex(0x2A7F8E), Color::hex(0x4F8A6E)) } else { (Color::hex(0x6FC3D4), Color::hex(0x8CCB93)) };
    let sea = land.lerp(sea, 0.8);
    let green = land.lerp(green, 0.8);
    let water = ramp(&[(0.0, ink(0.75).lerp(sea, 0.2)), (0.5, ink(0.75).lerp(sea, 0.2)), (0.72, sea), (1.0, sea.lerp(land, 0.15))]);
    let park = ramp(&[(0.0, ink(0.8)), (0.5, green.lerp(p.text, 0.3)), (0.75, green), (1.0, green.lerp(land, 0.15))]);
    let road = ink(0.28).lerp(p.accent, 0.3);
    for px in tile.rgba.chunks_exact_mut(4) {
        let (r, g, b) = (px[0] as i32, px[1] as i32, px[2] as i32);
        let light = ((r * 77 + g * 150 + b * 29) >> 8) as usize;
        let c = if b > r + 18 && b >= g - 12 {
            water[light]
        } else if g > r + 12 && g > b + 4 {
            park[light]
        } else if r > b + 40 && (r + g) / 2 > 170 {
            road
        } else {
            grey[light]
        };
        px[..3].copy_from_slice(&[c.r, c.g, c.b]);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::theme::{palette, Look, Mode, STYLES};

    fn paint(rgb: u32, alpha: u8, p: &Palette) -> (Color, u8) {
        let mut f = Frame { width: 1, height: 1, rgba: vec![(rgb >> 16) as u8, (rgb >> 8) as u8, rgb as u8, alpha] };
        repaint(&mut f, p);
        (Color::rgb(f.rgba[0], f.rgba[1], f.rgba[2]), f.rgba[3])
    }

    fn looks() -> impl Iterator<Item = Palette> {
        STYLES.iter().flat_map(|s| [Mode::Light, Mode::Dark].map(|mode| palette(Look { style: s.0, mode, accent: 0 })))
    }

    const LAND: u32 = 0xF2EFE9;

    fn off_land(rgb: u32, p: &Palette) -> f32 {
        Color::contrast_ratio(paint(rgb, 255, p).0, land(p))
    }

    #[test]
    fn open_land_becomes_the_land_colour() {
        for p in looks() {
            assert!(off_land(LAND, &p) < 1.05, "{p:?}");
        }
    }

    #[test]
    fn streets_and_their_edges_stand_off_the_land() {
        for p in looks() {
            let (road, edge) = (off_land(0xFFFFFF, &p), off_land(0xBBBBBB, &p));
            assert!(road > 1.08, "{road}");
            assert!(edge > road, "{edge} {road}");
        }
    }

    #[test]
    fn labels_read_on_the_map() {
        for p in looks() {
            assert!(off_land(0x222222, &p) > 3.5, "{}", off_land(0x222222, &p));
        }
    }

    #[test]
    fn water_is_blue_green_and_parks_are_green() {
        for p in looks() {
            let water = paint(0xAAD3DF, 255, &p).0;
            assert!(water.g as i32 > water.r as i32 + 15 && water.b as i32 > water.r as i32 + 15, "{water:?} {p:?}");
            let park = paint(0xC8FACC, 255, &p).0;
            assert!(park.g > park.r && park.g > park.b, "{park:?} {p:?}");
        }
    }

    #[test]
    fn main_roads_stand_out_of_the_land() {
        for p in looks() {
            for road in [0xFCD6A4, 0xF7FABF, 0xF9B29C, 0xE892A2] {
                assert!(off_land(road, &p) > 1.2, "{road:x} {}", off_land(road, &p));
            }
        }
    }

    #[test]
    fn see_through_pixels_stay_see_through() {
        let p = palette(Look::default());
        assert_eq!(paint(LAND, 0, &p).1, 0);
        assert_eq!(paint(LAND, 128, &p).1, 128);
    }
}
