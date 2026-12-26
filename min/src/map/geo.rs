//! Map arithmetic: places on the globe to points on the screen and back.

use std::f64::consts::PI;

/// What part of the map is shown.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct MapView {
    pub lat: f64,
    pub lon: f64,
    /// 2 to 18.
    pub zoom: f64,
}

/// Size of a tile on screen at a whole zoom, in logical pixels.
pub const TILE: f64 = 200.0;
/// Where the map can be cut off at the top and bottom.
const MAX_LAT: f64 = 85.051_128_78;
const MIN_ZOOM: f64 = 2.0;
const MAX_ZOOM: f64 = 18.0;

// The whole world is 256 by 256 "world pixels" (Web Mercator).
fn world_x(lon: f64) -> f64 {
    (lon + 180.0) / 360.0 * 256.0
}
fn world_y(lat: f64) -> f64 {
    let r = lat.clamp(-MAX_LAT, MAX_LAT).to_radians();
    (1.0 - (r.tan() + 1.0 / r.cos()).ln() / PI) / 2.0 * 256.0
}
fn lon_of(x: f64) -> f64 {
    x.rem_euclid(256.0) / 256.0 * 360.0 - 180.0
}
fn lat_of(y: f64) -> f64 {
    (PI * (1.0 - 2.0 * y.clamp(0.0, 256.0) / 256.0)).sinh().atan().to_degrees()
}

impl MapView {
    pub fn new(lat: f64, lon: f64, zoom: f64) -> Self {
        MapView { lat: lat.clamp(-MAX_LAT, MAX_LAT), lon, zoom: zoom.clamp(MIN_ZOOM, MAX_ZOOM) }
    }
    /// Screen pixels per world pixel.
    fn scale(&self) -> f64 {
        self.zoom.exp2() * TILE / 256.0
    }
    /// So many metres here, in screen pixels.
    pub fn metres(&self, m: f32) -> f32 {
        const ROUND: f64 = 40_075_016.7;
        (m as f64 * 256.0 / (ROUND * self.lat.to_radians().cos().max(0.01)) * self.scale()) as f32
    }
    /// The point of a place in a view of this size. Of the copies of the world, the nearest one.
    pub fn to_screen(&self, lat: f64, lon: f64, size: (f32, f32)) -> (f32, f32) {
        let mut dx = (world_x(lon) - world_x(self.lon)).rem_euclid(256.0);
        if dx > 128.0 {
            dx -= 256.0;
        }
        let s = self.scale();
        ((size.0 as f64 / 2.0 + dx * s) as f32, (size.1 as f64 / 2.0 + (world_y(lat) - world_y(self.lat)) * s) as f32)
    }
    pub fn to_place(&self, x: f32, y: f32, size: (f32, f32)) -> (f64, f64) {
        let s = self.scale();
        let wx = world_x(self.lon) + (x - size.0 / 2.0) as f64 / s;
        let wy = world_y(self.lat) + (y - size.1 / 2.0) as f64 / s;
        (lat_of(wy), lon_of(wx))
    }
    /// Moved by a finger.
    pub fn dragged(&self, dx: f32, dy: f32) -> Self {
        let s = self.scale();
        let x = world_x(self.lon) - dx as f64 / s;
        let y = world_y(self.lat) - dy as f64 / s;
        MapView { lat: lat_of(y), lon: lon_of(x), ..*self }
    }
    /// Zoomed so that the place under (x, y) stays there.
    pub fn zoomed(&self, by: f64, x: f32, y: f32, size: (f32, f32)) -> Self {
        let zoom = (self.zoom + by).clamp(MIN_ZOOM, MAX_ZOOM);
        let under = self.to_place(x, y, size);
        let next = MapView { zoom, ..*self };
        let (nx, ny) = next.to_screen(under.0, under.1, size);
        next.dragged(x - nx, y - ny)
    }
    /// Shows both places within 60% of the width and 40% of the height, zoom at most 17.
    /// Places either side of the date line are framed the short way round.
    pub fn fit(a: (f64, f64), b: (f64, f64), size: (f32, f32)) -> Self {
        let mut dx = (world_x(b.1) - world_x(a.1)).rem_euclid(256.0);
        if dx > 128.0 {
            dx -= 256.0;
        }
        let dy = world_y(b.0) - world_y(a.0);
        let scale = (size.0 as f64 * 0.6 / dx.abs().max(1e-9)).min(size.1 as f64 * 0.4 / dy.abs().max(1e-9));
        let zoom = (scale * 256.0 / TILE).log2().clamp(MIN_ZOOM, 17.0);
        MapView { lat: lat_of(world_y(a.0) + dy / 2.0), lon: lon_of(world_x(a.1) + dx / 2.0), zoom }
    }
    /// Tiles in view as (z, x, y, left, top, side), without gaps.
    pub fn tiles(&self, size: (f32, f32)) -> Vec<(u8, u32, u32, f32, f32, f32)> {
        if size.0 <= 0.0 || size.1 <= 0.0 {
            return Vec::new();
        }
        let z = self.zoom.floor().clamp(0.0, MAX_ZOOM) as u8;
        let n = 1i64 << z;
        let side = 256.0 / n as f64;
        let s = self.scale();
        let (cx, cy) = (world_x(self.lon), world_y(self.lat));
        let (left, top) = (cx - size.0 as f64 / 2.0 / s, cy - size.1 as f64 / 2.0 / s);
        let (x0, x1) = ((left / side).floor() as i64, ((left + size.0 as f64 / s) / side).floor() as i64);
        let (y0, y1) = ((top / side).floor().max(0.0) as i64, (((top + size.1 as f64 / s) / side).floor() as i64).min(n - 1));
        // Each edge is rounded, not the size, so neighbours touch.
        let px = |world: f64, c: f64, len: f32| (len as f64 / 2.0 + (world - c) * s).round() as f32;
        let mut out = Vec::new();
        for ty in y0..=y1 {
            for tx in x0..=x1 {
                let l = px(tx as f64 * side, cx, size.0);
                let t = px(ty as f64 * side, cy, size.1);
                out.push((z, tx.rem_euclid(n) as u32, ty as u32, l, t, px((tx + 1) as f64 * side, cx, size.0) - l));
            }
        }
        out
    }
}

/// Metres between two places.
pub fn distance(a: (f64, f64), b: (f64, f64)) -> f64 {
    let (la, lb) = (a.0.to_radians(), b.0.to_radians());
    let h = ((lb - la) / 2.0).sin().powi(2) + la.cos() * lb.cos() * ((b.1 - a.1).to_radians() / 2.0).sin().powi(2);
    2.0 * 6_371_000.0 * h.sqrt().min(1.0).asin()
}

/// "350 m apart", "12.4 km apart".
pub fn distance_text(metres: f64) -> String {
    let m = metres.max(0.0).round();
    if m < 1000.0 {
        format!("{m} m apart")
    } else {
        format!("{:.1} km apart", m / 1000.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const SIZE: (f32, f32) = (360.0, 640.0);

    #[test]
    fn a_place_goes_to_the_screen_and_back() {
        let v = MapView::new(20.59, 78.96, 11.3);
        assert_eq!(v.to_screen(v.lat, v.lon, SIZE), (180.0, 320.0));
        let (x, y) = v.to_screen(20.6, 79.0, SIZE);
        let (lat, lon) = v.to_place(x, y, SIZE);
        assert!((lat - 20.6).abs() < 1e-4 && (lon - 79.0).abs() < 1e-4, "{lat} {lon}");
        // North is up and east is right.
        assert!(x > 180.0 && y < 320.0);
    }

    #[test]
    fn zoom_and_latitude_have_limits() {
        let v = MapView::new(89.0, 0.0, 40.0);
        assert_eq!((v.lat, v.zoom), (MAX_LAT, 18.0));
        assert_eq!(v.zoomed(-99.0, 0.0, 0.0, SIZE).zoom, 2.0);
        assert!(MapView::new(80.0, 0.0, 3.0).dragged(0.0, 1e6).lat <= MAX_LAT + 1e-9);
    }

    #[test]
    fn a_drag_moves_the_map_with_the_finger() {
        let v = MapView::new(10.0, 10.0, 5.0);
        let moved = v.dragged(30.0, -20.0);
        let (x, y) = moved.to_screen(10.0, 10.0, SIZE);
        assert!((x - 210.0).abs() < 0.01 && (y - 300.0).abs() < 0.01, "{x} {y}");
    }

    #[test]
    fn zooming_keeps_the_place_under_the_finger() {
        let v = MapView::new(50.0, 8.0, 6.0);
        let under = v.to_place(40.0, 500.0, SIZE);
        let (x, y) = v.zoomed(2.0, 40.0, 500.0, SIZE).to_screen(under.0, under.1, SIZE);
        assert!((x - 40.0).abs() < 0.5 && (y - 500.0).abs() < 0.5, "{x} {y}");
    }

    #[test]
    fn both_places_fit_near_far_and_over_the_date_line() {
        for (a, b) in [((52.52, 13.40), (52.53, 13.41)), ((52.52, 13.40), (-33.86, 151.2)), ((0.0, 179.0), (1.0, -179.0))] {
            let v = MapView::fit(a, b, SIZE);
            for p in [a, b] {
                let (x, y) = v.to_screen(p.0, p.1, SIZE);
                if v.zoom > 2.0 {
                    assert!((x - 180.0).abs() <= 108.5 && (y - 320.0).abs() <= 128.5, "{p:?} {x} {y} {v:?}");
                }
            }
        }
        // Over the date line the short way: close in, centred on the line.
        let v = MapView::fit((0.0, 179.0), (0.0, -179.0), SIZE);
        assert!(v.zoom > 5.0 && v.lon.abs() > 179.9, "{v:?}");
        assert_eq!(MapView::fit((1.0, 1.0), (1.0, 1.0), SIZE).zoom, 17.0);
    }

    #[test]
    fn tiles_cover_the_view_without_gaps_and_wrap() {
        let v = MapView::new(0.0, 179.9, 4.5);
        let tiles = v.tiles(SIZE);
        assert!(tiles.iter().all(|t| t.0 == 4 && t.1 < 16 && t.2 < 16));
        assert!(tiles.iter().any(|t| t.1 == 15) && tiles.iter().any(|t| t.1 == 0));
        let first_row: Vec<_> = tiles.iter().filter(|t| t.3 + t.5 > 0.0 && t.4 == tiles[0].4).collect();
        assert!(first_row.windows(2).all(|w| w[0].3 + w[0].5 == w[1].3));
        assert!(first_row[0].3 <= 0.0 && first_row.last().unwrap().3 + first_row.last().unwrap().5 >= 360.0);
        assert!(v.tiles((0.0, 0.0)).is_empty());
    }

    #[test]
    fn metres_on_the_screen_agree_with_the_distance() {
        let v = MapView::new(52.52, 13.405, 16.0);
        let (x, _) = v.to_screen(52.52, 13.407, SIZE);
        let d = distance((52.52, 13.405), (52.52, 13.407)) as f32;
        assert!((v.metres(d) - (x - 180.0)).abs() < 1.5, "{} {}", v.metres(d), x - 180.0);
    }

    #[test]
    fn distances_read_well() {
        let d = distance((52.52, 13.405), (48.8566, 2.3522));
        assert!((d - 878_000.0).abs() < 3_000.0, "{d}");
        assert_eq!(distance((1.0, 1.0), (1.0, 1.0)), 0.0);
        assert_eq!(distance_text(999.4), "999 m apart");
        assert_eq!(distance_text(999.6), "1.0 km apart");
        assert_eq!(distance_text(12_449.0), "12.4 km apart");
    }
}
