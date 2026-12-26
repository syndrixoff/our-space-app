//! The planned moves: where each part of the bunny should be at each moment of a jump, a wave, a nap.

use crate::pet::motion::{bell, hold, hop, smooth, Face};
use crate::pet::voice::Anim;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Rare {
    Sneeze,
    Backflip,
    Zoomies,
    Peekaboo,
    Hiccups,
    Bow,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Idle {
    Daydream,
    Groom,
    HopAbout,
    Nap,
    Hum,
    Curious,
    Stretch,
    SnackHunt,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Move {
    Anim(Anim),
    Rare(Rare),
}

/// The parts a move sets, as places in [`Acting`].
pub const LIFT: usize = 0;
pub const SHIFT: usize = 1;
pub const TILT: usize = 2;
pub const SPIN: usize = 3;
pub const SQUASH: usize = 4;
pub const HEAD_TILT: usize = 5;
pub const HEAD_NOD: usize = 6;
pub const HEAD_X: usize = 7;
pub const ARM_L: usize = 8;
pub const ARM_R: usize = 9;
pub const ARM_UP_L: usize = 10;
pub const ARM_UP_R: usize = 11;
pub const EAR_L: usize = 12;
pub const EAR_R: usize = 13;
pub const TAIL: usize = 14;
pub const LOOK_X: usize = 15;
pub const LOOK_Y: usize = 16;
pub const EYES_SHUT: usize = 17;
pub const MOUTH_OPEN: usize = 18;
pub const BLUSH: usize = 19;
pub const FLIP: usize = 20;
pub const ARMS_BEHIND: usize = 21;

/// Distance of every part from rest.
pub type Acting = [f32; 22];

#[cfg(test)]
impl Rare {
    pub const ALL: [Rare; 6] = [Rare::Sneeze, Rare::Backflip, Rare::Zoomies, Rare::Peekaboo, Rare::Hiccups, Rare::Bow];
}

const TAU: f32 = std::f32::consts::TAU;

/// Seconds a move takes.
pub fn seconds(m: Move) -> f32 {
    use Anim as A;
    match m {
        Move::Anim(a) => match a {
            A::Bounce => 0.6,
            A::Jump => 0.9,
            A::Spin => 1.05,
            A::Wiggle => 0.75,
            A::Dance => 1.9,
            A::Nuzzle | A::Blush | A::HeartEyes => 1.3,
            A::Wave => 1.45,
            A::Eat => 1.6,
            A::Yawn => 2.1,
            A::Sleep => 2.8,
            A::Cry => 2.0,
            A::Hide => 1.7,
            A::LookAround => 1.8,
        },
        Move::Rare(r) => match r {
            Rare::Sneeze => 1.5,
            Rare::Backflip => 1.35,
            Rare::Zoomies => 1.9,
            Rare::Peekaboo => 1.7,
            Rare::Hiccups => 1.9,
            Rare::Bow => 2.0,
        },
    }
}

/// The face that goes with it; `None`: the mood's own.
pub fn face(m: Move) -> Option<Face> {
    use Anim as A;
    match m {
        Move::Anim(a) => match a {
            A::Jump | A::Spin | A::Dance => Some(Face::Excited),
            A::Wiggle => Some(Face::Playful),
            A::Nuzzle => Some(Face::Calm),
            A::Blush | A::Hide => Some(Face::Shy),
            A::HeartEyes => Some(Face::Loving),
            A::Eat => Some(Face::Eating),
            A::Yawn | A::Sleep => Some(Face::Sleepy),
            A::Cry => Some(Face::Sad),
            A::Bounce | A::Wave | A::LookAround => None,
        },
        Move::Rare(r) => match r {
            Rare::Backflip | Rare::Zoomies => Some(Face::Excited),
            Rare::Peekaboo => Some(Face::Playful),
            Rare::Hiccups => Some(Face::Surprised),
            Rare::Bow => Some(Face::Happy),
            Rare::Sneeze => None,
        },
    }
}

/// Where the parts are `s` seconds into the move. `out` starts at zero.
pub fn pose(m: Move, s: f32, out: &mut Acting) {
    // One table for the model's 15 moves and the 6 rare ones.
    enum M {
        Bounce, Jump, Spin, Wiggle, Dance, Nuzzle, Blush, HeartEyes, Wave, Eat, Yawn, Sleep, Cry, Hide, LookAround,
        Sneeze, Backflip, Zoomies, Peekaboo, Hiccups, Bow,
    }
    let m = match m {
        Move::Anim(a) => match a {
            Anim::Bounce => M::Bounce,
            Anim::Jump => M::Jump,
            Anim::Spin => M::Spin,
            Anim::Wiggle => M::Wiggle,
            Anim::Dance => M::Dance,
            Anim::Nuzzle => M::Nuzzle,
            Anim::Blush => M::Blush,
            Anim::HeartEyes => M::HeartEyes,
            Anim::Wave => M::Wave,
            Anim::Eat => M::Eat,
            Anim::Yawn => M::Yawn,
            Anim::Sleep => M::Sleep,
            Anim::Cry => M::Cry,
            Anim::Hide => M::Hide,
            Anim::LookAround => M::LookAround,
        },
        Move::Rare(r) => match r {
            Rare::Sneeze => M::Sneeze,
            Rare::Backflip => M::Backflip,
            Rare::Zoomies => M::Zoomies,
            Rare::Peekaboo => M::Peekaboo,
            Rare::Hiccups => M::Hiccups,
            Rare::Bow => M::Bow,
        },
    };
    match m {
        M::Bounce => {
            out[SQUASH] = -0.08 * bell(s, 0.0, 0.07, 0.15) + 0.05 * bell(s, 0.13, 0.24, 0.38) - 0.07 * bell(s, 0.38, 0.43, 0.6);
            out[LIFT] = hop(s, 0.13, 0.42, 44.0);
            let arms = -8.0 * bell(s, 0.0, 0.07, 0.15) + 22.0 * bell(s, 0.13, 0.26, 0.45);
            out[ARM_L] = arms;
            out[ARM_R] = arms;
            out[HEAD_NOD] = 4.0 * bell(s, 0.0, 0.07, 0.15) - 4.0 * bell(s, 0.13, 0.26, 0.42) + 3.0 * bell(s, 0.4, 0.45, 0.6);
            out[EAR_L] = -6.0 * bell(s, 0.13, 0.25, 0.4);
            out[EAR_R] = out[EAR_L];
            out[TAIL] = 10.0 * bell(s, 0.13, 0.3, 0.5);
        }
        M::Jump => {
            out[SQUASH] = -0.14 * bell(s, 0.0, 0.15, 0.22) + 0.09 * bell(s, 0.2, 0.3, 0.5) - 0.12 * bell(s, 0.6, 0.65, 0.9);
            out[LIFT] = hop(s, 0.2, 0.64, 120.0);
            let arms = -22.0 * bell(s, 0.0, 0.15, 0.24) + 70.0 * bell(s, 0.2, 0.36, 0.66);
            out[ARM_L] = arms;
            out[ARM_R] = arms;
            out[HEAD_NOD] = 8.0 * bell(s, 0.0, 0.15, 0.22) - 7.0 * bell(s, 0.2, 0.34, 0.6) + 6.0 * bell(s, 0.62, 0.68, 0.9);
            out[HEAD_TILT] = -4.0 * bell(s, 0.2, 0.35, 0.6);
            out[EAR_L] = 8.0 * bell(s, 0.0, 0.15, 0.22);
            out[EAR_R] = out[EAR_L];
            out[TAIL] = 14.0 * bell(s, 0.2, 0.4, 0.7);
            out[LOOK_Y] = -0.5 * bell(s, 0.2, 0.35, 0.6);
        }
        M::Spin => {
            out[TILT] = -7.0 * bell(s, 0.0, 0.12, 0.22) + 5.0 * bell(s, 0.7, 0.8, 1.05);
            out[SQUASH] = -0.07 * bell(s, 0.0, 0.1, 0.2) + 0.05 * bell(s, 0.2, 0.4, 0.65) - 0.06 * bell(s, 0.68, 0.74, 0.95);
            out[SPIN] = if s > 0.2 && s < 0.7 { smooth((s - 0.2) / 0.5) } else { 0.0 };
            out[LIFT] = hop(s, 0.18, 0.72, 36.0);
            let arms = -6.0 * bell(s, 0.0, 0.1, 0.2) + 40.0 * bell(s, 0.2, 0.45, 0.72);
            out[ARM_L] = arms;
            out[ARM_R] = arms;
            out[HEAD_TILT] = 6.0 * bell(s, 0.72, 0.82, 1.0);
            out[TAIL] = 18.0 * bell(s, 0.25, 0.45, 0.7);
        }
        M::Wiggle => {
            let on = hold(s, 0.06, 0.16, 0.5, 0.68);
            let w = (TAU * 7.0 * s).sin();
            out[SQUASH] = -0.05 * bell(s, 0.0, 0.05, 0.1) + 0.03 * w * on;
            out[SHIFT] = 9.0 * w * on;
            out[TILT] = 5.0 * (TAU * 7.0 * s + 0.8).sin() * on;
            out[HEAD_TILT] = -6.0 * (TAU * 7.0 * s + 1.6).sin() * on;
            out[TAIL] = 28.0 * (TAU * 9.0 * s).sin() * on;
            out[ARM_L] = (4.0 + 14.0 * w.max(0.0)) * on;
            out[ARM_R] = (4.0 + 14.0 * (-w).max(0.0)) * on;
        }
        M::Dance => {
            let on = hold(s, 0.18, 0.3, 1.55, 1.75);
            let u = (s - 0.22) / 0.42 * std::f32::consts::PI;
            let side = (u).sin();
            let beat = side.abs();
            out[TILT] = 9.0 * side * on - 3.0 * bell(s, 0.0, 0.1, 0.2);
            out[SHIFT] = 12.0 * side * on;
            out[LIFT] = 15.0 * beat * on;
            out[SQUASH] = -0.06 * bell(s, 0.0, 0.1, 0.2) - 0.05 * (1.0 - beat) * on;
            out[HEAD_TILT] = -7.0 * side * on;
            out[HEAD_NOD] = -3.0 * beat * on;
            out[ARM_L] = (12.0 + 50.0 * side.max(0.0)) * on;
            out[ARM_R] = (12.0 + 50.0 * (-side).max(0.0)) * on;
            out[EAR_L] = -6.0 * on;
            out[EAR_R] = -6.0 * on;
            out[TAIL] = 14.0 * side * on;
        }
        M::Nuzzle => {
            let on = hold(s, 0.15, 0.35, 0.95, 1.25);
            let pull = bell(s, 0.0, 0.08, 0.18);
            out[HEAD_NOD] = -5.0 * pull + 9.0 * on;
            out[HEAD_X] = 8.0 * on;
            out[HEAD_TILT] = -4.0 * pull + (6.0 + 9.0 * (TAU * 2.2 * (s - 0.3)).sin()) * on;
            out[TILT] = 4.0 * on;
            out[SQUASH] = -0.03 * on;
            out[ARM_L] = -12.0 * on;
            out[ARM_R] = -12.0 * on;
            out[BLUSH] = 0.5 * on;
            out[EAR_L] = 10.0 * on;
            out[EAR_R] = 10.0 * on;
        }
        M::Blush => {
            let on = hold(s, 0.12, 0.3, 0.95, 1.25);
            out[SQUASH] = -0.05 * bell(s, 0.0, 0.08, 0.18) - 0.03 * on;
            out[HEAD_TILT] = (11.0 + 1.5 * (TAU * 1.5 * s).sin()) * on;
            out[HEAD_NOD] = 7.0 * on;
            out[LOOK_X] = -0.6 * on;
            out[LOOK_Y] = 0.55 * on;
            out[ARM_L] = -16.0 * on;
            out[ARM_R] = -16.0 * on;
            out[EAR_L] = 14.0 * on;
            out[EAR_R] = 14.0 * on;
            out[BLUSH] = 1.0 * on;
            out[TILT] = 2.0 * (TAU * 1.2 * s).sin() * on;
            out[SHIFT] = -4.0 * on;
        }
        M::HeartEyes => {
            let on = hold(s, 0.12, 0.25, 0.95, 1.25);
            let sway = (TAU * 1.4 * (s - 0.4)).sin();
            out[SQUASH] = -0.07 * bell(s, 0.0, 0.07, 0.15) + 0.05 * bell(s, 0.13, 0.24, 0.42) - 0.05 * bell(s, 0.44, 0.5, 0.66);
            out[LIFT] = hop(s, 0.13, 0.47, 26.0);
            out[ARM_L] = -18.0 * on;
            out[ARM_R] = -18.0 * on;
            out[HEAD_TILT] = 7.0 * sway * on;
            out[TILT] = 3.0 * (TAU * 1.4 * (s - 0.4) + 0.5).sin() * on;
            out[BLUSH] = 0.6 * on;
            out[TAIL] = 15.0 * on;
            out[EAR_L] = -5.0 * on;
            out[EAR_R] = -5.0 * on;
        }
        M::Wave => {
            let on = hold(s, 0.14, 0.32, 1.1, 1.4);
            let waving = hold(s, 0.3, 0.4, 1.0, 1.12);
            out[ARM_R] = -12.0 * bell(s, 0.0, 0.08, 0.16) + 100.0 * on + 26.0 * (TAU * 3.0 * (s - 0.32)).sin() * waving;
            out[ARM_L] = 6.0 * on;
            out[TILT] = -2.0 * bell(s, 0.0, 0.08, 0.16) - 4.0 * on;
            out[HEAD_TILT] = 8.0 * on;
            out[LIFT] = 4.0 * (TAU * 1.5 * (s - 0.3)).sin().abs() * waving;
            out[SQUASH] = 0.02 * on;
            out[SHIFT] = -3.0 * on;
            out[EAR_R] = -8.0 * on;
        }
        M::Eat => {
            let on = hold(s, 0.14, 0.3, 1.25, 1.55);
            let bite = (TAU * 2.3 * (s - 0.3)).sin();
            out[HEAD_NOD] = -5.0 * bell(s, 0.0, 0.08, 0.16) + (4.0 + 8.0 * bite.max(0.0)) * on;
            out[ARM_L] = (-24.0 + 6.0 * bite) * on;
            out[ARM_R] = (-24.0 + 6.0 * bite) * on;
            out[ARM_UP_L] = 0.18 * on;
            out[ARM_UP_R] = 0.18 * on;
            out[SQUASH] = -0.02 * on + 0.015 * (TAU * 4.6 * s).sin() * on;
            out[EAR_L] = 6.0 * on;
            out[EAR_R] = 6.0 * on;
            out[TAIL] = 8.0 * on;
        }
        M::Yawn => {
            let stretch = bell(s, 0.05, 0.6, 1.15);
            let slump = bell(s, 1.2, 1.5, 2.05);
            out[SQUASH] = 0.08 * stretch - 0.06 * slump;
            out[ARM_L] = 105.0 * stretch;
            out[ARM_R] = 105.0 * stretch;
            out[HEAD_NOD] = -9.0 * stretch + 6.0 * slump;
            out[HEAD_TILT] = 4.0 * stretch;
            out[MOUTH_OPEN] = bell(s, 0.35, 0.8, 1.35);
            out[EYES_SHUT] = hold(s, 0.3, 0.5, 1.2, 1.45);
            out[EAR_L] = -10.0 * stretch + 14.0 * bell(s, 1.1, 1.5, 2.05);
            out[EAR_R] = out[EAR_L];
            out[TAIL] = 10.0 * stretch;
        }
        M::Sleep => {
            let on = hold(s, 0.3, 0.9, 2.2, 2.6);
            let breath = (TAU * 0.45 * s).sin();
            out[SQUASH] = 0.03 * bell(s, 0.0, 0.15, 0.35) + (-0.06 + 0.015 * breath) * on;
            out[HEAD_NOD] = (14.0 + 2.5 * breath) * on;
            out[HEAD_TILT] = 11.0 * on - 4.0 * bell(s, 2.4, 2.55, 2.8);
            out[TILT] = 3.0 * on;
            out[EAR_L] = 22.0 * on;
            out[EAR_R] = 22.0 * on;
            out[ARM_L] = -6.0 * on;
            out[ARM_R] = -6.0 * on;
            out[EYES_SHUT] = on;
            out[TAIL] = -10.0 * on;
        }
        M::Cry => {
            let on = hold(s, 0.25, 0.45, 1.55, 1.95);
            let sobs = bell(s, 0.47, 0.55, 0.73) + bell(s, 0.87, 0.95, 1.13) + bell(s, 1.27, 1.35, 1.53);
            out[SHIFT] = 1.6 * (TAU * 12.0 * s).sin() * bell(s, 0.0, 0.12, 0.28);
            out[SQUASH] = -0.05 * sobs - 0.02 * on;
            out[HEAD_NOD] = 5.0 * sobs + 4.0 * on;
            out[LIFT] = 3.0 * sobs;
            out[ARM_UP_L] = 0.85 * on;
            out[ARM_UP_R] = 0.85 * on;
            out[ARM_L] = (10.0 + 10.0 * (TAU * 3.0 * s).sin()) * on;
            out[ARM_R] = (10.0 - 10.0 * (TAU * 3.0 * s).sin()) * on;
            out[HEAD_TILT] = 3.0 * (TAU * 1.1 * s).sin() * on;
            out[EAR_L] = 24.0 * on;
            out[EAR_R] = 24.0 * on;
            out[TAIL] = -8.0 * on;
        }
        M::Hide => {
            let flinch = bell(s, 0.0, 0.06, 0.14);
            let on = hold(s, 0.12, 0.3, 1.3, 1.62);
            let peek = bell(s, 0.85, 1.0, 1.2);
            out[LIFT] = 9.0 * flinch + hop(s, 1.35, 1.62, 10.0);
            out[SQUASH] = 0.05 * flinch - 0.15 * on;
            out[HEAD_NOD] = 11.0 * on;
            out[ARM_UP_L] = on * (1.0 - 0.6 * peek);
            out[ARM_UP_R] = on;
            out[ARM_L] = -10.0 * on;
            out[ARM_R] = -10.0 * on;
            out[EAR_L] = 48.0 * on;
            out[EAR_R] = 48.0 * on;
            out[TAIL] = -14.0 * on;
            out[LOOK_X] = -0.5 * peek;
        }
        M::LookAround => {
            let left = hold(s, 0.18, 0.38, 0.62, 0.8);
            let right = hold(s, 0.8, 1.0, 1.3, 1.55);
            let side = right - left;
            out[HEAD_NOD] = -4.0 * bell(s, 0.0, 0.08, 0.18);
            out[LOOK_X] = 1.1 * side;
            out[LOOK_Y] = -0.15 * (left + right);
            out[HEAD_X] = 9.0 * side;
            out[HEAD_TILT] = 7.0 * side;
            out[TILT] = -2.0 * side;
            out[EAR_L] = 6.0 * side;
            out[EAR_R] = -6.0 * side;
            out[TAIL] = 8.0 * side;
            out[SQUASH] = 0.02 * (left + right);
        }
        M::Sneeze => {
            let ah = bell(s, 0.05, 0.7, 0.82);
            let choo = bell(s, 0.8, 0.86, 1.05);
            out[HEAD_NOD] = -10.0 * ah + 15.0 * choo;
            out[HEAD_TILT] = -6.0 * ah + 6.0 * (TAU * 4.0 * s).sin() * bell(s, 1.0, 1.15, 1.45);
            out[SQUASH] = 0.05 * ah - 0.12 * choo;
            out[EYES_SHUT] = hold(s, 0.45, 0.65, 0.95, 1.1);
            out[MOUTH_OPEN] = 0.7 * bell(s, 0.3, 0.7, 0.86);
            out[LIFT] = 6.0 * choo;
            out[EAR_L] = 10.0 * choo;
            out[EAR_R] = 10.0 * choo;
        }
        M::Backflip => {
            out[SQUASH] = -0.15 * bell(s, 0.0, 0.16, 0.24) + 0.06 * bell(s, 0.24, 0.35, 0.5) - 0.13 * bell(s, 0.92, 0.98, 1.3);
            out[LIFT] = hop(s, 0.22, 0.96, 170.0);
            out[FLIP] = if s > 0.3 && s < 0.86 { -360.0 * smooth((s - 0.3) / 0.56) } else { 0.0 };
            let arms = -20.0 * bell(s, 0.0, 0.16, 0.24) + 60.0 * bell(s, 0.24, 0.5, 0.9);
            out[ARM_L] = arms;
            out[ARM_R] = arms;
            out[HEAD_NOD] = 8.0 * bell(s, 0.0, 0.16, 0.24) + 5.0 * bell(s, 0.94, 1.0, 1.3);
            out[TAIL] = 18.0 * bell(s, 0.3, 0.6, 0.9);
        }
        M::Zoomies => {
            let way = if s < 0.25 {
                0.0
            } else if s < 0.65 {
                -smooth((s - 0.25) / 0.4)
            } else if s < 1.15 {
                -1.0 + 2.0 * smooth((s - 0.65) / 0.5)
            } else {
                1.0 - smooth((s - 1.15) / 0.45)
            };
            let dash = way * hold(s, 0.2, 0.3, 1.6, 1.75);
            out[SHIFT] = 70.0 * dash;
            out[TILT] = 10.0 * (TAU * 1.25 * (s - 0.25)).sin() * hold(s, 0.25, 0.35, 1.4, 1.65);
            out[LIFT] = 10.0 * (TAU * 4.0 * s).sin().abs() * hold(s, 0.25, 0.35, 1.4, 1.6);
            out[SQUASH] = -0.08 * bell(s, 0.0, 0.12, 0.25);
            out[EAR_L] = 20.0 * hold(s, 0.25, 0.4, 1.4, 1.7);
            out[EAR_R] = out[EAR_L];
            out[ARM_L] = 25.0 * hold(s, 0.25, 0.4, 1.4, 1.7);
            out[ARM_R] = out[ARM_L];
        }
        M::Peekaboo => {
            let hide = hold(s, 0.1, 0.3, 0.9, 1.0);
            let boo = bell(s, 0.92, 1.05, 1.6);
            out[ARM_UP_L] = hide;
            out[ARM_UP_R] = hide;
            out[HEAD_NOD] = 9.0 * hide - 4.0 * boo;
            out[SQUASH] = -0.07 * hide + 0.06 * bell(s, 0.95, 1.05, 1.25);
            out[ARM_L] = 65.0 * boo;
            out[ARM_R] = 65.0 * boo;
            out[LIFT] = hop(s, 0.95, 1.3, 26.0);
            out[EAR_L] = 18.0 * hide - 8.0 * boo;
            out[EAR_R] = out[EAR_L];
        }
        M::Hiccups => {
            let hic = bell(s, 0.28, 0.33, 0.48) + bell(s, 0.83, 0.88, 1.03) + bell(s, 1.38, 1.43, 1.58);
            out[LIFT] = 10.0 * hic;
            out[SQUASH] = 0.07 * hic - 0.03 * bell(s, 0.0, 0.12, 0.25);
            out[HEAD_NOD] = -6.0 * hic;
            out[ARM_L] = -10.0 * hold(s, 0.1, 0.25, 1.6, 1.85);
            out[ARM_R] = out[ARM_L];
        }
        M::Bow => {
            out[SPIN] = if s > 0.1 && s < 0.7 { smooth((s - 0.1) / 0.6) } else { 0.0 };
            out[LIFT] = hop(s, 0.08, 0.72, 18.0);
            let bow = hold(s, 0.85, 1.1, 1.45, 1.85);
            out[HEAD_NOD] = 15.0 * bow;
            out[SQUASH] = -0.06 * bow + 0.04 * bell(s, 0.1, 0.4, 0.7);
            out[ARM_R] = -30.0 * bow;
            out[ARM_L] = 45.0 * bow + 25.0 * bell(s, 0.1, 0.4, 0.7);
            out[EAR_L] = 12.0 * bow;
            out[EAR_R] = 12.0 * bow;
            out[TAIL] = 14.0 * bow;
        }
    }
}

pub fn idle_face(i: Idle) -> Option<Face> {
    match i {
        Idle::Nap => Some(Face::Sleepy),
        Idle::Daydream => Some(Face::Calm),
        Idle::SnackHunt => Some(Face::Hungry),
        _ => None,
    }
}

/// An activity loops for as long as it lasts. `out` starts at zero.
pub fn idle_pose(i: Idle, s: f32, out: &mut Acting) {
    use Idle as I;
    match i {
        I::Daydream => {
            out[TILT] = 3.0 * (TAU * 0.18 * s).sin();
            out[HEAD_TILT] = 6.0 * (TAU * 0.12 * s + 1.0).sin();
            out[LOOK_X] = 0.5 * (TAU * 0.07 * s).sin();
            out[LOOK_Y] = -0.4;
            out[EAR_L] = 4.0;
            out[EAR_R] = 4.0;
        }
        I::Groom => {
            let c = s % 6.0;
            let on = hold(c, 1.2, 1.6, 3.8, 4.2);
            out[ARM_UP_L] = 0.55 * on;
            out[ARM_UP_R] = 0.55 * on;
            out[ARM_L] = 8.0 * (TAU * 3.0 * s).sin() * on;
            out[ARM_R] = -8.0 * (TAU * 3.0 * s).sin() * on;
            out[HEAD_NOD] = 6.0 * on;
            out[HEAD_TILT] = 4.0 * (TAU * 1.5 * s).sin() * on;
            out[EYES_SHUT] = on;
        }
        I::HopAbout => {
            let c = s % 2.6;
            let side = if ((s / 2.6) as i32) % 2 == 0 { 1.0 } else { -1.0 };
            out[SQUASH] = -0.05 * bell(c, 0.1, 0.24, 0.32) + 0.03 * bell(c, 0.3, 0.45, 0.65) - 0.05 * bell(c, 0.64, 0.7, 0.9);
            out[LIFT] = hop(c, 0.3, 0.68, 22.0);
            out[LOOK_X] = 0.6 * side;
            out[HEAD_TILT] = 4.0 * side;
            out[TAIL] = 10.0 * side;
        }
        I::Nap => {
            let breath = (TAU * 0.3 * s).sin();
            out[HEAD_NOD] = 14.0 + 2.5 * breath;
            out[HEAD_TILT] = 10.0;
            out[TILT] = 2.0;
            out[SQUASH] = -0.05 + 0.012 * breath;
            out[EAR_L] = 22.0;
            out[EAR_R] = 22.0;
            out[EYES_SHUT] = 1.0;
            out[TAIL] = -8.0;
        }
        I::Hum => {
            let beat = (TAU * 0.5 * s).sin();
            out[TILT] = 5.0 * beat;
            out[HEAD_TILT] = -6.0 * (TAU * 0.5 * s + 0.6).sin();
            out[HEAD_NOD] = 2.0 * (TAU * 1.0 * s).sin().abs();
            out[ARM_L] = 10.0 + 8.0 * beat;
            out[ARM_R] = 10.0 - 8.0 * beat;
            out[TAIL] = 10.0 * beat;
        }
        I::Curious => {
            let c = s % 7.0;
            let left = hold(c, 1.0, 1.3, 2.1, 2.4);
            let right = hold(c, 3.4, 3.7, 4.5, 4.8);
            let side = right - left;
            out[LOOK_X] = side;
            out[HEAD_X] = 8.0 * side;
            out[HEAD_TILT] = 6.0 * side;
            out[EAR_L] = 6.0 * side - 5.0 * (left + right);
            out[EAR_R] = -6.0 * side - 5.0 * (left + right);
            out[HEAD_NOD] = 2.0 * (TAU * 7.0 * c).sin() * bell(c, 5.4, 5.8, 6.3);
        }
        I::Stretch => {
            let c = s % 9.0;
            let stretch = bell(c, 1.0, 2.0, 3.0);
            out[ARM_L] = 100.0 * stretch;
            out[ARM_R] = 100.0 * stretch;
            out[SQUASH] = 0.06 * stretch - 0.03 * bell(c, 3.0, 3.4, 4.2);
            out[HEAD_NOD] = -6.0 * stretch;
            out[MOUTH_OPEN] = bell(c, 1.6, 2.1, 2.6);
            out[EYES_SHUT] = hold(c, 1.5, 1.8, 2.4, 2.7);
            out[EAR_L] = -8.0 * stretch;
            out[EAR_R] = -8.0 * stretch;
        }
        I::SnackHunt => {
            let c = s % 5.0;
            let sniff = hold(c, 0.5, 0.6, 1.4, 1.5) + hold(c, 3.0, 3.1, 3.9, 4.0);
            out[HEAD_NOD] = 4.0 + 3.0 * (TAU * 6.0 * s).sin() * sniff;
            out[LOOK_Y] = 0.6;
            out[LOOK_X] = 0.6 * (TAU * 0.2 * s).sin();
            out[HEAD_X] = 6.0 * (TAU * 0.2 * s).sin();
            out[EAR_L] = 5.0 * (TAU * 0.4 * s).sin();
            out[EAR_R] = -5.0 * (TAU * 0.4 * s).sin();
        }
    }
}

/// Hands behind the back: something is hidden there.
pub fn secret(s: f32, out: &mut Acting) {
    out[ARMS_BEHIND] = 1.0;
    out[ARM_L] = -30.0;
    out[ARM_R] = -30.0;
    let glance = (TAU * 0.35 * s).sin();
    out[LOOK_X] = 0.8 * if glance > 0.0 { 1.0 } else { -1.0 } * smooth(glance.abs() * 3.0);
    out[TILT] = 3.0 * (TAU * 0.4 * s).sin();
    out[HEAD_TILT] = 6.0 * (TAU * 0.4 * s + 1.0).sin();
    let c = s % 4.0;
    out[SQUASH] = -0.04 * bell(c, 2.55, 2.7, 2.82);
    out[LIFT] = hop(c, 2.8, 3.2, 10.0);
    out[BLUSH] = 0.4;
}

#[cfg(test)]
mod tests {
    use super::*;

    fn all() -> impl Iterator<Item = Move> {
        Anim::ALL.into_iter().map(Move::Anim).chain(Rare::ALL.into_iter().map(Move::Rare))
    }

    #[test]
    fn every_move_starts_and_ends_at_rest() {
        for m in all() {
            for s in [0.0, seconds(m)] {
                let mut out = [0.0; 22];
                pose(m, s, &mut out);
                // A whole turn looks like none.
                out[SPIN] -= out[SPIN].round();
                assert!(out.iter().all(|v| v.abs() < 0.2), "{m:?} at {s}: {out:?}");
            }
            let mut middle = [0.0; 22];
            pose(m, seconds(m) * 0.6, &mut middle);
            assert!(middle.iter().any(|v| v.abs() > 0.01), "{m:?} does nothing");
        }
    }
}
