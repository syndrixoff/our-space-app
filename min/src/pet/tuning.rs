//! How stiff, how damped and how free each soft part of the bunny is.

/// One soft part: a spring with a stop at each end.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Spring {
    pub stiffness: f32,
    pub damping: f32,
    pub min: f32,
    pub max: f32,
}

/// Degrees each ear tip falls outward.
pub const EARS: Spring = Spring { stiffness: 170.0, damping: 7.5, min: -50.0, max: 75.0 };
pub const TAIL: Spring = Spring { stiffness: 140.0, damping: 6.0, min: -40.0, max: 40.0 };
pub const SCARF: Spring = Spring { stiffness: 70.0, damping: 5.0, min: -26.0, max: 26.0 };
/// More is taller and thinner.
pub const SQUASH: Spring = Spring { stiffness: 260.0, damping: 11.0, min: -0.22, max: 0.2 };
pub const HEAD: Spring = Spring { stiffness: 120.0, damping: 12.0, min: -24.0, max: 24.0 };
pub const SWAY: Spring = Spring { stiffness: 90.0, damping: 9.0, min: -14.0, max: 14.0 };
pub const NECK: Spring = Spring { stiffness: 300.0, damping: 13.0, min: -14.0, max: 22.0 };

/// A jump cut short falls with this, in picture units a second a second. Planned hops are never faster.
pub const GRAVITY: f32 = 6_500.0;

/// Past this share of its range a part meets a cushion, so it slows into the stop.
pub const CUSHION_FROM: f32 = 0.75;
pub const CUSHION_STIFFNESS: f32 = 8.0;

// How strongly the body's own acceleration drives each part.
pub const EARS_FROM_LIFT: f32 = 0.4;
pub const EARS_FROM_TURN: f32 = 2.0;
pub const EARS_FROM_SHIFT: f32 = 0.5;
pub const TAIL_FROM_LIFT: f32 = 0.22;
pub const TAIL_FROM_TURN: f32 = 0.8;
pub const SCARF_FROM_SHIFT: f32 = 1.0;
pub const SCARF_FROM_TURN: f32 = 0.6;
pub const SQUASH_FROM_LIFT: f32 = 0.0015;
pub const HEAD_FROM_TURN: f32 = 1.0;
pub const HEAD_FROM_SHIFT: f32 = 0.5;
pub const SWAY_FROM_SHIFT: f32 = 0.4;
pub const NECK_FROM_LIFT: f32 = 0.15;
pub const EARS_FROM_NECK: f32 = 1.2;
pub const EARS_FROM_HEAD: f32 = 0.9;

// Air on the floppy parts, by speed.
pub const EARS_DRAG: f32 = 3.0;
pub const EARS_DRAG_X: f32 = 1.6;
pub const TAIL_DRAG: f32 = 1.2;
pub const SCARF_DRAG_X: f32 = 0.9;
/// The most a speed may change in one step: a take-off gets through, a broken plan cannot kick hard.
pub const MAX_KICK: f32 = 1_500.0;
pub const MAX_TURN_KICK: f32 = 600.0;

// Touch.
pub const POKE_SQUASH: f32 = 1.6;
pub const POKE_SWAY: f32 = 55.0;
pub const STROKE_LEAN: f32 = 9.0;
pub const STROKE_HEAD_LEAN: f32 = 12.0;
/// Faster than this (picture units a second) a stroke is a swipe: the pet wobbles.
pub const SWIPE_SPEED: f32 = 2_200.0;
pub const SWIPE_WOBBLE: f32 = 0.035;
/// An ear flick, degrees a second.
pub const EAR_FLICK: f32 = 520.0;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rest_is_inside_every_range() {
        for s in [EARS, TAIL, SCARF, SQUASH, HEAD, SWAY, NECK] {
            assert!(s.min < 0.0 && s.max > 0.0 && s.stiffness > 0.0 && s.damping > 0.0, "{s:?}");
        }
    }
}
