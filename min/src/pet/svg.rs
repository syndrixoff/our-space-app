//! Reads the pet's pictures: named groups of paths, ellipses and circles with colours and gradients.

use std::collections::BTreeMap;
use std::fmt::Write;

use min_ui::Color;

use crate::pet::Point;

#[derive(Debug, Clone, PartialEq)]
pub enum Paint {
    Solid(Color),
    /// From, to (in the shape's own box, 0 to 1), and stops by place.
    Linear((f32, f32), (f32, f32), Vec<(f32, Color)>),
    /// Centre, radius, and stops.
    Radial((f32, f32), f32, Vec<(f32, Color)>),
}

#[derive(Debug, Clone, PartialEq)]
pub struct Shape {
    /// SVG path data; ellipses and circles are turned into paths.
    pub path: String,
    pub fill: Option<Paint>,
    /// Colour and width.
    pub stroke: Option<(Paint, f32)>,
    pub alpha: f32,
    /// Degrees around a point.
    pub turn: Option<(f32, f32, f32)>,
}

/// One step of a path, in absolute coordinates.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Seg {
    Move(Point),
    Line(Point),
    Quad(Point, Point),
    Cubic(Point, Point, Point),
    Close,
}

/// Reads path data with M, L, H, V, C, Q and Z, absolute or relative. It stops at what it does not know.
pub fn segments(d: &str) -> Vec<Seg> {
    let mut out = vec![];
    let (mut at, mut start) = ((0.0, 0.0), (0.0, 0.0));
    let mut chars = d.chars().peekable();
    let mut command = ' ';
    loop {
        while chars.next_if(|c| c.is_whitespace() || *c == ',').is_some() {}
        let Some(&next) = chars.peek() else { break };
        if next.is_ascii_alphabetic() {
            command = next;
            chars.next();
            if matches!(command, 'z' | 'Z') {
                out.push(Seg::Close);
                at = start;
                continue;
            }
        }
        let mut number = || {
            while chars.next_if(|c| c.is_whitespace() || *c == ',').is_some() {}
            let mut s = String::new();
            s.extend(chars.next_if(|c| *c == '-' || *c == '+'));
            while let Some(c) = chars.next_if(|c| c.is_ascii_digit() || *c == '.' && !s.contains('.')) {
                s.push(c);
            }
            s.parse::<f32>().ok()
        };
        let base = if command.is_ascii_lowercase() { at } else { (0.0, 0.0) };
        let seg = (|| {
            let mut point = || Some((base.0 + number()?, base.1 + number()?));
            Some(match command.to_ascii_uppercase() {
                'M' => Seg::Move(point()?),
                'L' => Seg::Line(point()?),
                'H' => Seg::Line((base.0 + number()?, at.1)),
                'V' => Seg::Line((at.0, base.1 + number()?)),
                'Q' => Seg::Quad(point()?, point()?),
                'C' => Seg::Cubic(point()?, point()?, point()?),
                _ => return None,
            })
        })();
        let Some(seg) = seg else { break };
        match seg {
            Seg::Move(p) => {
                (at, start) = (p, p);
                // Pairs after the first one of a move are lines.
                command = if command == 'm' { 'l' } else { 'L' };
            }
            Seg::Line(p) | Seg::Quad(_, p) | Seg::Cubic(_, _, p) => at = p,
            Seg::Close => {}
        }
        out.push(seg);
    }
    out
}

/// The path data of these steps, to one decimal.
pub fn data(segments: impl IntoIterator<Item = Seg>) -> String {
    let mut out = String::new();
    for s in segments {
        let _ = match s {
            Seg::Move(p) => write!(out, "M{:.1} {:.1}", p.0, p.1),
            Seg::Line(p) => write!(out, "L{:.1} {:.1}", p.0, p.1),
            Seg::Quad(a, p) => write!(out, "Q{:.1} {:.1} {:.1} {:.1}", a.0, a.1, p.0, p.1),
            Seg::Cubic(a, b, p) => write!(out, "C{:.1} {:.1} {:.1} {:.1} {:.1} {:.1}", a.0, a.1, b.0, b.1, p.0, p.1),
            Seg::Close => write!(out, "Z"),
        };
    }
    out
}

/// An oval as four curves.
pub fn oval(cx: f32, cy: f32, rx: f32, ry: f32) -> [Seg; 6] {
    const K: f32 = 0.552_284_8;
    let (kx, ky) = (rx * K, ry * K);
    [
        Seg::Move((cx + rx, cy)),
        Seg::Cubic((cx + rx, cy + ky), (cx + kx, cy + ry), (cx, cy + ry)),
        Seg::Cubic((cx - kx, cy + ry), (cx - rx, cy + ky), (cx - rx, cy)),
        Seg::Cubic((cx - rx, cy - ky), (cx - kx, cy - ry), (cx, cy - ry)),
        Seg::Cubic((cx + kx, cy - ry), (cx + rx, cy - ky), (cx + rx, cy)),
        Seg::Close,
    ]
}

/// A tag: its name, its attributes, and whether it opens (`<g>`), closes (`</g>`) or both (`<g/>`).
struct Tag<'a> {
    name: &'a str,
    attrs: BTreeMap<&'a str, &'a str>,
    closes: bool,
    opens: bool,
}

/// Just enough XML for these files: tags with attributes in double quotes, and comments.
fn tags(xml: &str) -> impl Iterator<Item = Tag<'_>> {
    let mut rest = xml;
    std::iter::from_fn(move || loop {
        let from = rest.find('<')?;
        rest = &rest[from + 1..];
        if let Some(comment) = rest.strip_prefix("!--") {
            rest = &comment[comment.find("-->")? + 3..];
            continue;
        }
        let end = rest.find('>')?;
        let mut body = &rest[..end];
        rest = &rest[end + 1..];
        let closes = body.starts_with('/');
        body = body.trim_start_matches('/');
        let single = body.ends_with('/');
        body = body.trim_end_matches('/');
        let name = body.split_whitespace().next().unwrap_or("");
        let mut left = &body[name.len()..];
        let mut attrs = BTreeMap::new();
        while let Some((key, after)) = left.split_once("=\"") {
            let Some((value, more)) = after.split_once('"') else { break };
            attrs.insert(key.trim(), value);
            left = more;
        }
        return Some(Tag { name, attrs, closes: closes || single, opens: !closes });
    })
}

fn colour(value: &str, opacity: f32) -> Color {
    let hex = value.trim_start_matches('#');
    let full: String = if hex.len() == 3 { hex.chars().flat_map(|c| [c, c]).collect() } else { hex.into() };
    let c = Color::hex(u32::from_str_radix(&full, 16).unwrap_or(0));
    Color::rgba(c.r, c.g, c.b, (opacity.clamp(0.0, 1.0) * 255.0).round() as u8)
}

fn number(attrs: &BTreeMap<&str, &str>, name: &str, or: f32) -> f32 {
    attrs.get(name).and_then(|v| v.parse().ok()).unwrap_or(or)
}

fn gradients<'a>(files: &[&'a str]) -> BTreeMap<&'a str, Paint> {
    let mut out = BTreeMap::new();
    for file in files {
        let mut open: Option<(&str, Paint)> = None;
        for tag in tags(file) {
            let a = &tag.attrs;
            match tag.name {
                "linearGradient" | "radialGradient" if tag.opens => {
                    let paint = if tag.name == "linearGradient" {
                        Paint::Linear((number(a, "x1", 0.0), number(a, "y1", 0.0)), (number(a, "x2", 1.0), number(a, "y2", 0.0)), vec![])
                    } else {
                        Paint::Radial((number(a, "cx", 0.5), number(a, "cy", 0.5)), number(a, "r", 0.5), vec![])
                    };
                    open = a.get("id").map(|id| (*id, paint));
                }
                "linearGradient" | "radialGradient" => out.extend(open.take()),
                "stop" => {
                    if let Some((_, Paint::Linear(_, _, stops) | Paint::Radial(_, _, stops))) = &mut open {
                        stops.push((number(a, "offset", 0.0), colour(a.get("stop-color").unwrap_or(&"#000"), number(a, "stop-opacity", 1.0))));
                    }
                }
                _ => {}
            }
        }
    }
    out
}

fn paint(value: &str, gradients: &BTreeMap<&str, Paint>) -> Option<Paint> {
    if value == "none" {
        None
    } else if let Some(id) = value.strip_prefix("url(#") {
        gradients.get(id.trim_end_matches(')')).cloned()
    } else {
        Some(Paint::Solid(colour(value, 1.0)))
    }
}

/// `rotate(angle cx cy)`.
fn turn(value: &str) -> Option<(f32, f32, f32)> {
    let inside = value.trim().strip_prefix("rotate(")?.strip_suffix(')')?;
    let mut n = inside.split([' ', ',']).filter(|s| !s.is_empty()).map(|s| s.parse::<f32>().ok());
    Some((n.next()??, n.next()??, n.next()??))
}

/// Groups by id. Later files may use gradients of earlier ones. What it does not know is left out.
pub fn parse(files: &[&str]) -> BTreeMap<String, Vec<Shape>> {
    let gradients = gradients(files);
    let mut out: BTreeMap<String, Vec<Shape>> = BTreeMap::new();
    for file in files {
        // The fill each open group hands down, and the id of the outermost one.
        let mut fills: Vec<Option<&str>> = vec![];
        let mut group: Option<&str> = None;
        for tag in tags(file) {
            let a = &tag.attrs;
            if tag.name == "g" {
                if tag.opens {
                    if fills.is_empty() {
                        group = a.get("id").copied();
                    }
                    fills.push(a.get("fill").copied().or_else(|| fills.last().copied().flatten()));
                }
                if tag.closes {
                    fills.pop();
                }
                continue;
            }
            let (Some(group), false) = (group, fills.is_empty()) else { continue };
            let path = match tag.name {
                "path" => data(segments(a.get("d").unwrap_or(&""))),
                "ellipse" => data(oval(number(a, "cx", 0.0), number(a, "cy", 0.0), number(a, "rx", 0.0), number(a, "ry", 0.0))),
                "circle" => data(oval(number(a, "cx", 0.0), number(a, "cy", 0.0), number(a, "r", 0.0), number(a, "r", 0.0))),
                _ => continue,
            };
            // SVG fills black when nothing says otherwise.
            let fill = a.get("fill").copied().or_else(|| fills.last().copied().flatten()).unwrap_or("#000");
            out.entry(group.to_string()).or_default().push(Shape {
                path,
                fill: paint(fill, &gradients),
                stroke: a.get("stroke").and_then(|s| paint(s, &gradients)).map(|p| (p, number(a, "stroke-width", 1.0))),
                alpha: number(a, "opacity", 1.0),
                turn: a.get("transform").and_then(|t| turn(t)),
            });
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn path_data_absolute_and_relative() {
        use Seg::*;
        assert_eq!(segments("M1 2 L3,4 l-1 -1 v-13 H9 h1Z"), [Move((1.0, 2.0)), Line((3.0, 4.0)), Line((2.0, 3.0)), Line((2.0, -10.0)), Line((9.0, -10.0)), Line((10.0, -10.0)), Close]);
        assert_eq!(segments("m1 1 2 2 q1 0 1 1"), [Move((1.0, 1.0)), Line((3.0, 3.0)), Quad((4.0, 3.0), (4.0, 4.0))]);
        assert_eq!(segments("M0 0C1-1 2.5.5 3 3"), [Move((0.0, 0.0)), Cubic((1.0, -1.0), (2.5, 0.5), (3.0, 3.0))]);
        assert_eq!(data(segments("M1 2 A 3 3 0 0 1 4 4 L5 5")), "M1.0 2.0", "stops at an arc");
    }

    #[test]
    fn groups_fills_gradients_and_turns() {
        let a = r##"<svg><defs><radialGradient id="r" cx=".4" r=".8"><stop offset="0" stop-color="#FFF"/><stop offset="1" stop-color="#000" stop-opacity="0"/></radialGradient></defs>
            <!-- a comment with <g id="no"> --> <g id="one"><g fill="#F00"><circle cx="1" cy="1" r="1"/></g><path d="M0 0L1 1" fill="none" stroke="url(#r)" stroke-width="3"/></g></svg>"##;
        let b = r##"<svg><g id="two"><ellipse cx="5" cy="5" rx="2" ry="1" fill="url(#r)" opacity=".5" transform="rotate(-35 5 5)"/><path d="M0 0"/></g></svg>"##;
        let groups = parse(&[a, b]);
        assert_eq!(groups.keys().collect::<Vec<_>>(), ["one", "two"]);
        assert_eq!(groups["one"][0].fill, Some(Paint::Solid(Color::rgb(255, 0, 0))));
        assert!(groups["one"][1].fill.is_none());
        let Some((Paint::Radial(c, r, stops), 3.0)) = &groups["one"][1].stroke else { panic!() };
        assert_eq!((*c, *r, stops.len(), stops[1].1.a), ((0.4, 0.5), 0.8, 2, 0));
        assert_eq!((groups["two"][0].alpha, groups["two"][0].turn), (0.5, Some((-35.0, 5.0, 5.0))));
        assert_eq!(groups["two"][1].fill, Some(Paint::Solid(Color::rgb(0, 0, 0))));
    }

    #[test]
    fn the_bunny_pictures_have_all_their_parts() {
        let groups = parse(&[include_str!("../../assets/pet/bunny.svg"), include_str!("../../assets/pet/bunny_faces.svg")]);
        for id in ["shadow", "tail", "ear_left", "ear_right", "body", "feet", "scarf", "arm_left", "arm_right", "head", "cheeks", "eyes", "brows", "mouth", "nose", "mouth_chew_closed", "mouth_chew_open", "eyes_loving", "eyes_sleepy", "mouth_sleepy", "eyes_sad", "brows_sad", "mouth_sad", "brows_worried", "mouth_worried", "eyes_surprised", "brows_surprised", "mouth_surprised", "eyes_excited", "mouth_excited", "eyes_playful", "mouth_playful", "eyes_shy", "mouth_shy", "eyes_calm", "mouth_calm", "eyes_hungry", "mouth_hungry", "eyes_eating"] {
            assert!(groups.get(id).is_some_and(|g| !g.is_empty() && g.iter().all(|s| s.path.len() > 4 && (s.fill.is_some() || s.stroke.is_some()))), "{id}");
        }
        assert_eq!(groups["feet"].len(), 10);
    }
}
