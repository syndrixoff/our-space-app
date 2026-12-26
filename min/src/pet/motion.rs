//! The bunny's body: planned moves for the acting, springs for the soft parts, 120 steps a second.

use crate::api::Mood;
use crate::pet::acts::{self, Acting, Idle, Move};
use crate::pet::tuning::{self as t, Spring};
use crate::pet::Dice;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Face {
    Happy,
    Excited,
    Loving,
    Playful,
    Shy,
    Calm,
    Sleepy,
    Hungry,
    Sad,
    Worried,
    Surprised,
    Eating,
}

impl Face {
    pub fn of(mood: Mood) -> Self {
        match mood {
            Mood::Happy => Face::Happy,
            Mood::Excited => Face::Excited,
            Mood::Loving => Face::Loving,
            Mood::Playful => Face::Playful,
            Mood::Shy => Face::Shy,
            Mood::Calm => Face::Calm,
            Mood::Sleepy => Face::Sleepy,
            Mood::Hungry => Face::Hungry,
            Mood::Sad => Face::Sad,
            Mood::Worried => Face::Worried,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Part {
    EarLeft,
    EarRight,
    Head,
    Belly,
    Feet,
}

/// All that drawing needs at one moment. Lengths are in the units of the picture (900 high), turns in
/// degrees unless said otherwise.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Pose {
    /// Up from the ground.
    pub lift: f32,
    pub shift_x: f32,
    /// Lean over the feet, clockwise.
    pub tilt: f32,
    /// Around the middle.
    pub flip: f32,
    /// 1 facing us, -1 turned round, between while spinning.
    pub spin_x: f32,
    pub squash_x: f32,
    pub squash_y: f32,
    pub head_tilt: f32,
    pub head_nod: f32,
    pub head_x: f32,
    pub arm_left: f32,
    pub arm_right: f32,
    /// How far each paw is at the face, 0 to 1.
    pub arm_up_left: f32,
    pub arm_up_right: f32,
    /// Over 0.5 the arms are drawn behind the body.
    pub arms_behind: f32,
    pub ear_left: f32,
    pub ear_right: f32,
    pub tail: f32,
    pub scarf: f32,
    /// Where the eyes look, -1 to 1; the head follows with `gaze`.
    pub look: (f32, f32),
    pub gaze: (f32, f32),
    /// 1 is shut.
    pub blink: f32,
    pub mouth_open: f32,
    pub blush: f32,
    pub face: Face,
    /// The face before this one, and how far the change to the new one has come (0 to 1).
    pub prev_face: Face,
    pub change: f32,
    /// The face it comes back to.
    pub mood: Face,
    /// Breathing, -1 to 1, and the head's bob after it.
    pub inhale: f32,
    pub head_bob: f32,
    /// Its own clock; it stops while the pet is not shown.
    pub time_ms: f32,
}

impl Default for Pose {
    fn default() -> Self {
        Pose {
            lift: 0.0, shift_x: 0.0, tilt: 0.0, flip: 0.0, spin_x: 1.0, squash_x: 1.0, squash_y: 1.0,
            head_tilt: 0.0, head_nod: 0.0, head_x: 0.0, arm_left: 0.0, arm_right: 0.0, arm_up_left: 0.0, arm_up_right: 0.0, arms_behind: 0.0,
            ear_left: 0.0, ear_right: 0.0, tail: 0.0, scarf: 0.0, look: (0.0, 0.0), gaze: (0.0, 0.0),
            blink: 0.0, mouth_open: 0.0, blush: 1.0, face: Face::Happy, prev_face: Face::Happy, change: 1.0, mood: Face::Happy, inhale: 0.0, head_bob: 0.0, time_ms: 0.0,
        }
    }
}

/// Seconds of one physics step.
pub const STEP: f32 = 1.0 / 120.0;
/// After a long pause at most this much is caught up.
const MAX_FRAME: f32 = 0.1;
/// How long a new move takes to take over.
const BLEND: f32 = 0.2;
/// How long a touch quiets the pet's own activity.
const IDLE_PAUSE: f32 = 8.0;
const EYE_DART: f32 = 0.35;
const HEAD_FOLLOW: f32 = 0.045;
const FACE_FADE: f32 = 0.2;

pub fn smooth(x: f32) -> f32 {
    let t = x.clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

/// 0 outside `a..c`, rising smoothly to 1 at `b` and falling back.
pub fn bell(s: f32, a: f32, b: f32, c: f32) -> f32 {
    if s <= a || s >= c {
        0.0
    } else if s < b {
        smooth((s - a) / (b - a))
    } else {
        1.0 - smooth((s - b) / (c - b))
    }
}

/// 0 before `a`, 1 by `b`, held, back to 0 between `c` and `d`.
pub fn hold(s: f32, a: f32, b: f32, c: f32, d: f32) -> f32 {
    if s <= a || s >= d {
        0.0
    } else if s < b {
        smooth((s - a) / (b - a))
    } else if s <= c {
        1.0
    } else {
        1.0 - smooth((s - c) / (d - c))
    }
}

/// The height of a hop from `a` to `b`, `height` at its top.
pub fn hop(s: f32, a: f32, b: f32, height: f32) -> f32 {
    if s <= a || s >= b {
        return 0.0;
    }
    let u = (s - a) / (b - a);
    4.0 * height * u * (1.0 - u)
}

/// One soft part: a mass on a spring, pulled toward `target`, never past its limits.
#[derive(Clone, Copy)]
struct Soft {
    tune: Spring,
    x: f32,
    v: f32,
    target: f32,
}

impl Soft {
    fn new(tune: Spring) -> Self {
        Soft { tune, x: 0.0, v: 0.0, target: 0.0 }
    }
    fn push(&mut self, impulse: f32) {
        self.v += impulse;
    }
    /// `loose` under 1 makes it floppier.
    fn step(&mut self, dt: f32, force: f32, loose: f32) {
        let s = self.tune;
        let mut a = s.stiffness * loose * (self.target - self.x) - s.damping * self.v + force;
        let (high, low) = (s.max * t::CUSHION_FROM, s.min * t::CUSHION_FROM);
        if self.x > high && high > 0.0 {
            a -= s.stiffness * t::CUSHION_STIFFNESS * (self.x - high);
        }
        if self.x < low && low < 0.0 {
            a -= s.stiffness * t::CUSHION_STIFFNESS * (self.x - low);
        }
        self.v += a * dt;
        self.x += self.v * dt;
        if self.x < s.min {
            self.x = s.min;
            self.v = self.v.max(0.0);
        } else if self.x > s.max {
            self.x = s.max;
            self.v = self.v.min(0.0);
        }
    }
}

/// What the plan came from: nothing, a move, the pet's own activity, or the secret.
#[derive(Clone, Copy, PartialEq)]
enum Plan {
    Rest,
    Act,
    Idle,
    Secret,
}

pub struct Motion {
    pub pose: Pose,
    /// Reduced motion: only the face changes.
    pub still: bool,
    /// Something is hidden behind the back.
    pub secret: bool,
    dice: Dice,
    mood: Face,
    /// 0 perky ears to 1 drooping.
    droop: f32,
    /// Breathing and idle speed.
    energy: f32,
    ear_left: Soft,
    ear_right: Soft,
    tail: Soft,
    scarf: Soft,
    squash: Soft,
    head: Soft,
    sway: Soft,
    neck: Soft,
    acting: Acting,
    from: Acting,
    act: Option<Move>,
    act_start: f32,
    blend_start: f32,
    // Small differences of this play.
    pace: f32,
    size: f32,
    delay: f32,
    mirror: bool,
    idle: Option<Idle>,
    idle_start: f32,
    quiet_until: f32,
    plan: Plan,
    was_still: bool,
    time: f32,
    pending: f32,
    breath: f32,
    // Last step's movement, to feel the acceleration: lift, sideways, lean.
    last: [f32; 3],
    speed: [f32; 3],
    body_lift: f32,
    fall_speed: f32,
    last_neck: f32,
    last_head: f32,
    neck_speed: f32,
    head_speed: f32,
    neck_accel: f32,
    head_accel: f32,
    next_flick: f32,
    flick: (f32, f32),
    gaze: (f32, f32),
    next_blink: f32,
    double_blink: bool,
    drift_at: f32,
    next_fidget: f32,
    fidget: usize,
    fidget_start: f32,
    fidget_side: f32,
    fidget_shift: f32,
    fidget_tilt: f32,
    fidget_head: f32,
    talk_until: f32,
    next_wander: f32,
    target: (f32, f32),
    look: (f32, f32),
    last_touch: f32,
    touch_face: Option<(Face, f32)>,
    holding: f32,
    stroking: bool,
    face: Face,
    prev_face: Face,
    face_at: f32,
}

const NO_FIDGET: usize = 9;

impl Motion {
    pub fn new(dice: Dice) -> Self {
        Motion {
            pose: Pose::default(), still: false, secret: false, dice,
            mood: Face::Happy, droop: 0.0, energy: 1.0,
            ear_left: Soft::new(t::EARS), ear_right: Soft::new(t::EARS), tail: Soft::new(t::TAIL), scarf: Soft::new(t::SCARF),
            squash: Soft::new(t::SQUASH), head: Soft::new(t::HEAD), sway: Soft::new(t::SWAY), neck: Soft::new(t::NECK),
            acting: [0.0; 22], from: [0.0; 22], act: None, act_start: 0.0, blend_start: -10.0,
            pace: 1.0, size: 1.0, delay: 0.0, mirror: false,
            idle: None, idle_start: 0.0, quiet_until: 0.0, plan: Plan::Rest, was_still: false,
            time: 0.0, pending: 0.0, breath: 0.0, last: [0.0; 3], speed: [0.0; 3], body_lift: 0.0, fall_speed: 0.0,
            last_neck: 0.0, last_head: 0.0, neck_speed: 0.0, head_speed: 0.0, neck_accel: 0.0, head_accel: 0.0,
            next_flick: 1.0, flick: (0.0, 0.0), gaze: (0.0, 0.0), next_blink: 2.2, double_blink: false, drift_at: -1.0,
            next_fidget: 3.0, fidget: NO_FIDGET, fidget_start: -10.0, fidget_side: 1.0, fidget_shift: 0.0, fidget_tilt: 0.0, fidget_head: 0.0,
            talk_until: -1.0, next_wander: 4.0, target: (0.0, 0.0), look: (0.0, 0.0), last_touch: -10.0,
            touch_face: None, holding: 0.0, stroking: false, face: Face::Happy, prev_face: Face::Happy, face_at: -10.0,
        }
    }

    /// The move playing now.
    pub fn playing(&self) -> Option<Move> {
        self.act
    }
    /// One of the rare moments is playing: nothing ordinary should cut it short.
    pub fn in_rare_moment(&self) -> bool {
        matches!(self.act, Some(Move::Rare(_)))
    }
    #[cfg(test)]
    pub fn idling(&self) -> Option<Idle> {
        self.idle
    }

    /// Goes on by this much time (at most 0.1 s is caught up). Call it once per frame.
    pub fn advance(&mut self, seconds: f32) {
        let seconds = seconds.clamp(0.0, MAX_FRAME);
        if self.still != self.was_still {
            self.was_still = self.still;
            if self.still {
                self.reset();
            }
        }
        if self.still {
            // Only time moves on, so faces shown for a while still end.
            self.time += seconds;
        } else {
            self.pending += seconds;
            while self.pending >= STEP {
                self.tick(STEP);
                self.pending -= STEP;
            }
        }
        self.write();
    }

    /// The resting face, and with it how lively it moves.
    pub fn feel(&mut self, mood: Mood) {
        let face = Face::of(mood);
        self.mood = face;
        self.droop = match face {
            Face::Sad => 1.0,
            Face::Sleepy => 0.65,
            Face::Hungry | Face::Worried => 0.3,
            _ => 0.0,
        };
        self.energy = match face {
            Face::Excited | Face::Playful => 1.5,
            Face::Sleepy => 0.55,
            Face::Sad => 0.7,
            _ => 1.0,
        };
    }

    pub fn play(&mut self, m: Move) {
        if self.still {
            if let Some(face) = acts::face(m) {
                self.show_face(face, (acts::seconds(m) * 1000.0) as u32);
            }
            return;
        }
        self.begin_blend();
        self.act = Some(m);
        self.act_start = self.time;
        self.plan = Plan::Act;
        self.pace = 0.9 + self.dice.unit() * 0.22;
        self.size = 0.88 + self.dice.unit() * 0.24;
        self.delay = self.dice.unit() * 0.06;
        self.mirror = self.dice.below(2) == 1;
    }

    pub fn set_idle(&mut self, i: Option<Idle>) {
        if self.still || i == self.idle {
            return;
        }
        self.idle = i;
        self.idle_start = self.time;
        if self.act.is_none() {
            self.begin_blend();
        }
    }

    /// Moves the mouth for this long.
    pub fn talk(&mut self, ms: u32) {
        self.talk_until = self.time + ms as f32 / 1000.0;
    }

    pub fn show_face(&mut self, face: Face, ms: u32) {
        self.touch_face = Some((face, self.time + ms as f32 / 1000.0));
    }

    /// Looks there (-1 to 1 each way); `None`: looks where it likes again.
    pub fn look_at(&mut self, at: Option<(f32, f32)>) {
        match at {
            Some((x, y)) => {
                self.target = (x.clamp(-1.0, 1.0), y.clamp(-1.0, 1.0));
                self.drift_at = -1.0;
                self.touched();
            }
            // A moment later the head drifts back to the front.
            None => self.drift_at = self.time + 1.0,
        }
    }

    /// `side`: -1 from the left to 1 from the right.
    pub fn poke(&mut self, part: Part, side: f32) {
        self.touched();
        self.squash.push(-t::POKE_SQUASH * if part == Part::Belly { 1.0 } else { 0.5 });
        self.sway.push(-side * t::POKE_SWAY);
        match part {
            Part::EarLeft => self.ear_left.push(t::EAR_FLICK),
            Part::EarRight => self.ear_right.push(t::EAR_FLICK),
            _ => {
                if part == Part::Head {
                    self.head.push(side * 40.0);
                }
                let flick = t::EAR_FLICK * if part == Part::Head { 0.3 } else { 0.15 };
                self.ear_left.push(flick);
                self.ear_right.push(flick);
            }
        }
    }

    /// A finger rests on it, 0 to 1 on the way to a hug.
    pub fn hold(&mut self, progress: f32) {
        self.holding = progress.clamp(0.0, 1.0);
        if progress > 0.0 {
            self.touched();
        }
    }

    /// A finger moves across it, in picture units and units per second. `finger_x`: -1 to 1.
    pub fn stroke(&mut self, dx: f32, finger_x: f32, speed: f32) {
        self.touched();
        if speed > t::SWIPE_SPEED {
            self.stroking = false;
            let wobble = dx.clamp(-60.0, 60.0) * t::SWIPE_WOBBLE * speed / 100.0;
            self.sway.push(wobble);
            self.head.push(wobble * 1.4);
            self.ear_left.push(-wobble * 3.0);
            self.ear_right.push(wobble * 3.0);
            self.squash.push(-0.4);
        } else {
            self.stroking = true;
            let x = finger_x.clamp(-1.0, 1.0);
            self.sway.target = x * t::STROKE_LEAN;
            self.head.target = x * t::STROKE_HEAD_LEAN;
            self.scarf.push(dx * 0.8);
        }
    }

    pub fn stroke_end(&mut self) {
        self.stroking = false;
    }

    /// A move or a spring is still going: draw at full rate.
    pub fn busy(&self) -> bool {
        self.act.is_some() || self.time - self.last_touch < 2.0 || self.holding > 0.0 || self.stroking || self.body_lift > 1.0
    }

    fn touched(&mut self) {
        self.last_touch = self.time;
        self.quiet_until = self.time + IDLE_PAUSE;
    }

    fn tick(&mut self, dt: f32) {
        self.time += dt;
        let time = self.time;

        // The plan: a move, else the secret, else the pet's own activity, else rest.
        let mut planned: Acting = [0.0; 22];
        let mut now = Plan::Rest;
        if let Some(m) = self.act {
            let s = (time - self.act_start - self.delay) * self.pace;
            if s >= acts::seconds(m) {
                self.act = None;
            } else {
                if s > 0.0 {
                    acts::pose(m, s, &mut planned);
                }
                self.vary(&mut planned);
                now = Plan::Act;
            }
        }
        if now == Plan::Rest && self.secret {
            acts::secret(time, &mut planned);
            now = Plan::Secret;
        } else if let (Plan::Rest, Some(i), true) = (now, self.idle, time >= self.quiet_until) {
            acts::idle_pose(i, time - self.idle_start, &mut planned);
            now = Plan::Idle;
        }
        if now != self.plan {
            self.begin_blend();
            self.plan = now;
        }
        let w = smooth((time - self.blend_start) / BLEND);
        for (i, p) in planned.iter().enumerate() {
            self.acting[i] = self.from[i] + (p - self.from[i]) * w;
        }

        // Gravity: the plan can lift the pet, but it comes down no faster than a fall.
        let planned_lift = self.acting[acts::LIFT];
        let was = self.body_lift;
        if planned_lift >= self.body_lift {
            self.body_lift = planned_lift;
        } else {
            self.fall_speed += t::GRAVITY * dt;
            self.body_lift = planned_lift.max(self.body_lift - self.fall_speed * dt);
        }
        self.fall_speed = ((was - self.body_lift) / dt).max(0.0);

        // How the body really moves: the soft parts feel its acceleration.
        let at = [self.body_lift, self.acting[acts::SHIFT], self.acting[acts::TILT] + self.acting[acts::FLIP] + self.sway.x];
        let mut a = [0.0; 3];
        for i in 0..3 {
            let speed = (at[i] - self.last[i]) / dt;
            let max = if i == 2 { t::MAX_TURN_KICK } else { t::MAX_KICK };
            a[i] = (speed - self.speed[i]).clamp(-max, max) / dt;
            self.speed[i] = speed;
            self.last[i] = at[i];
        }
        let [ay, ax, turn] = a;
        let (lift_speed, shift_speed) = (self.speed[0], self.speed[1]);

        // Small moves of the pet's own, never the same one twice in a row.
        if self.act.is_none() && time - self.last_touch > 2.0 && time > self.next_fidget {
            let mut f = self.dice.below(4);
            while f == self.fidget {
                f = self.dice.below(4);
            }
            self.fidget = f;
            self.fidget_start = time;
            self.fidget_side = if self.dice.below(2) == 1 { 1.0 } else { -1.0 };
            self.next_fidget = time + 2.5 + self.dice.unit() * 3.5;
            match f {
                1 if self.fidget_side > 0.0 => self.ear_right.push(260.0),
                1 => self.ear_left.push(260.0),
                3 => {
                    self.target = (self.fidget_side * (0.6 + self.dice.unit() * 0.4), self.dice.unit() * 0.4 - 0.25);
                    self.next_wander = time + 2.5;
                }
                _ => {}
            }
        }
        let fs = time - self.fidget_start;
        let weight = if self.fidget == 0 { bell(fs, 0.0, 0.6, 1.6) } else { 0.0 };
        self.fidget_shift = self.fidget_side * 7.0 * weight;
        self.fidget_tilt = self.fidget_side * 3.0 * weight;
        self.fidget_head = if self.fidget == 2 { self.fidget_side * 9.0 * bell(fs, 0.0, 0.5, 1.8) } else { 0.0 };

        // Where each soft part settles: the plan, the mood, and a finger.
        let droop = self.droop * 34.0 - self.pose.head_bob * 1.5;
        self.ear_left.target = self.acting[acts::EAR_L] + droop;
        self.ear_right.target = self.acting[acts::EAR_R] + droop;
        self.tail.target = self.acting[acts::TAIL] + (time * 6.3).sin() * 6.0 * self.energy.clamp(0.4, 1.6);
        self.scarf.target = 0.0;
        self.squash.target = self.acting[acts::SQUASH] - self.holding * 0.07;
        if !self.stroking {
            self.head.target = self.acting[acts::HEAD_TILT] + self.fidget_head;
            self.sway.target = 0.0;
        }

        let loose = (1.0 - self.droop * 0.35) * if self.energy > 1.0 { 1.1 } else { 1.0 };
        let up = ay * t::EARS_FROM_LIFT + lift_speed * t::EARS_DRAG - self.neck_accel * t::EARS_FROM_NECK;
        let side = turn * t::EARS_FROM_TURN + ax * t::EARS_FROM_SHIFT + shift_speed * t::EARS_DRAG_X + self.head_accel * t::EARS_FROM_HEAD;
        self.ear_left.step(dt, up + side, loose);
        self.ear_right.step(dt, up - side, loose);
        self.tail.step(dt, ay * t::TAIL_FROM_LIFT - turn * t::TAIL_FROM_TURN + lift_speed * t::TAIL_DRAG, 1.0);
        self.scarf.step(dt, ax * t::SCARF_FROM_SHIFT - turn * t::SCARF_FROM_TURN + shift_speed * t::SCARF_DRAG_X, 1.0);
        self.squash.step(dt, -ay * t::SQUASH_FROM_LIFT, 1.0);
        self.head.step(dt, -turn * t::HEAD_FROM_TURN - ax * t::HEAD_FROM_SHIFT, 1.0);
        self.sway.step(dt, -ax * t::SWAY_FROM_SHIFT, 1.0);
        self.neck.step(dt, ay * t::NECK_FROM_LIFT, 1.0);
        let neck_speed = (self.neck.x - self.last_neck) / dt;
        let head_speed = (self.head.x - self.last_head) / dt;
        self.neck_accel = (neck_speed - self.neck_speed).clamp(-t::MAX_KICK, t::MAX_KICK) / dt;
        self.head_accel = (head_speed - self.head_speed).clamp(-t::MAX_TURN_KICK, t::MAX_TURN_KICK) / dt;
        self.neck_speed = neck_speed;
        self.head_speed = head_speed;
        self.last_neck = self.neck.x;
        self.last_head = self.head.x;

        // Breathing, blinking and where the eyes wander.
        self.breath += dt * std::f32::consts::TAU / (2.6 / self.energy.clamp(0.5, 2.0));
        self.breath %= std::f32::consts::TAU;
        // A blink every 2 to 6 seconds; one in four comes twice.
        if time > self.next_blink + 0.14 {
            self.double_blink = !self.double_blink && self.dice.unit() < 0.25;
            self.next_blink = time + if self.double_blink { 0.1 } else { 2.0 + self.dice.unit() * 4.0 };
        }
        if self.drift_at >= 0.0 && self.drift_at <= time {
            self.drift_at = -1.0;
            self.target = (0.0, 0.05);
            self.next_wander = time + 3.0;
        }
        if time - self.last_touch > 3.0 && time > self.next_wander {
            self.next_wander = time + 4.0;
            self.target = (self.dice.unit() * 1.4 - 0.7, self.dice.unit() * 0.6 - 0.3);
        }
        // Eyes dart and hold; the head follows more slowly.
        if time > self.next_flick {
            self.next_flick = time + 0.5 + self.dice.unit() * 1.1;
            self.flick = ((self.dice.unit() - 0.5) * 0.1, (self.dice.unit() - 0.5) * 0.07);
        }
        self.look.0 += (self.target.0 + self.flick.0 - self.look.0) * EYE_DART;
        self.look.1 += (self.target.1 + self.flick.1 - self.look.1) * EYE_DART;
        self.gaze.0 += (self.target.0 - self.gaze.0) * HEAD_FOLLOW;
        self.gaze.1 += (self.target.1 - self.gaze.1) * HEAD_FOLLOW;
    }

    fn write(&mut self) {
        let time = self.time;
        let act_face = self.act.and_then(acts::face);
        let face = match self.touch_face {
            Some((f, until)) if time < until => f,
            _ => act_face.unwrap_or(match self.plan {
                Plan::Idle => self.idle.and_then(acts::idle_face).unwrap_or(self.mood),
                Plan::Secret => Face::Playful,
                _ => self.mood,
            }),
        };
        if face != self.face {
            self.prev_face = self.face;
            self.face = face;
            self.face_at = time;
        }
        let a = &self.acting;
        let p = &mut self.pose;
        let inhale = self.breath.sin();
        p.inhale = inhale;
        p.head_bob = (self.breath - 0.7).sin();
        p.lift = self.body_lift;
        p.shift_x = a[acts::SHIFT] + self.fidget_shift;
        p.tilt = a[acts::TILT] + self.sway.x + self.fidget_tilt;
        p.flip = a[acts::FLIP];
        p.spin_x = (a[acts::SPIN] * std::f32::consts::TAU).cos();
        p.squash_y = 1.0 + self.squash.x;
        p.squash_x = 1.0 - self.squash.x * 0.55;
        p.head_tilt = self.head.x;
        p.head_nod = a[acts::HEAD_NOD] + self.neck.x;
        p.head_x = a[acts::HEAD_X];
        p.arm_left = a[acts::ARM_L] - inhale * 2.0;
        p.arm_right = a[acts::ARM_R] - inhale * 2.0;
        p.arm_up_left = a[acts::ARM_UP_L].clamp(0.0, 1.0);
        p.arm_up_right = a[acts::ARM_UP_R].clamp(0.0, 1.0);
        p.arms_behind = a[acts::ARMS_BEHIND];
        p.ear_left = self.ear_left.x;
        p.ear_right = self.ear_right.x;
        p.tail = self.tail.x;
        p.scarf = self.scarf.x;
        let c = |v: f32| v.clamp(-1.2, 1.2);
        p.look = (c(self.look.0 + a[acts::LOOK_X]), c(self.look.1 + a[acts::LOOK_Y]));
        p.gaze = (c(self.gaze.0 + a[acts::LOOK_X]), c(self.gaze.1 + a[acts::LOOK_Y]));
        let blinking = if !self.still && time >= self.next_blink && time <= self.next_blink + 0.14 { 1.0 } else { 0.0 };
        p.blink = a[acts::EYES_SHUT].clamp(0.0, 1.0).max(blinking);
        // Talking: uneven syllables.
        let talking = if time < self.talk_until { 0.15 + 0.45 * ((time * 13.0).sin() * (time * 5.3 + 1.0).sin()).abs() } else { 0.0 };
        p.mouth_open = a[acts::MOUTH_OPEN].clamp(0.0, 1.0).max(talking);
        p.blush = 1.0 + a[acts::BLUSH] + self.holding * 1.1;
        p.face = self.face;
        p.prev_face = self.prev_face;
        p.change = ((time - self.face_at) / FACE_FADE).clamp(0.0, 1.0);
        p.mood = self.mood;
        p.time_ms = time * 1000.0;
    }

    /// Back to rest at once, springs still.
    fn reset(&mut self) {
        self.act = None;
        self.acting = [0.0; 22];
        self.from = [0.0; 22];
        for s in [&mut self.ear_left, &mut self.ear_right, &mut self.tail, &mut self.scarf, &mut self.squash, &mut self.head, &mut self.sway, &mut self.neck] {
            *s = Soft::new(s.tune);
        }
        self.body_lift = 0.0;
        self.fall_speed = 0.0;
        self.last_neck = 0.0;
        self.last_head = 0.0;
        self.neck_speed = 0.0;
        self.head_speed = 0.0;
        self.neck_accel = 0.0;
        self.head_accel = 0.0;
        self.last = [0.0; 3];
        self.speed = [0.0; 3];
        self.holding = 0.0;
        self.stroking = false;
        self.touch_face = None;
        self.plan = Plan::Rest;
        self.quiet_until = 0.0;
        self.fidget = NO_FIDGET;
        self.fidget_shift = 0.0;
        self.fidget_tilt = 0.0;
        self.pending = 0.0;
        self.breath = 0.0;
        self.look = (0.0, 0.0);
        self.gaze = (0.0, 0.0);
    }

    /// Blends on from where the body is now; a whole turn or flip starts from its nearest equal.
    fn begin_blend(&mut self) {
        self.from = self.acting;
        self.from[acts::SPIN] -= self.from[acts::SPIN].round();
        let flips = (self.from[acts::FLIP] / 360.0).round() * 360.0;
        self.from[acts::FLIP] -= flips;
        self.last[2] -= flips;
        self.blend_start = self.time;
    }

    /// This play's size and side.
    fn vary(&self, p: &mut Acting) {
        use acts::*;
        if self.mirror {
            p.swap(ARM_L, ARM_R);
            p.swap(ARM_UP_L, ARM_UP_R);
            p.swap(EAR_L, EAR_R);
            for i in [SHIFT, TILT, SPIN, FLIP, HEAD_TILT, HEAD_X, LOOK_X] {
                p[i] = -p[i];
            }
        }
        for i in [LIFT, SHIFT, TILT, SQUASH, HEAD_TILT, HEAD_NOD, HEAD_X, ARM_L, ARM_R, EAR_L, EAR_R, TAIL, LOOK_X, LOOK_Y, BLUSH] {
            p[i] *= self.size;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pet::acts::Rare;
    use crate::pet::voice::Anim;

    fn motion() -> Motion {
        Motion::new(Dice::new(7))
    }

    fn run(m: &mut Motion, seconds: f32, fps: u32, mut each: impl FnMut(&Motion)) {
        for _ in 0..(seconds * fps as f32) as usize {
            m.advance(1.0 / fps as f32);
            each(m);
        }
    }

    fn near(want: f32, got: f32, within: f32, what: &str) {
        assert!((got - want).abs() <= within, "{what}: {got}, expected about {want}");
    }

    fn jump() -> Move {
        Move::Anim(Anim::Jump)
    }

    #[test]
    fn every_move_ends_back_at_rest() {
        for a in Anim::ALL {
            let mut m = motion();
            run(&mut m, 0.5, 60, |_| {});
            m.play(Move::Anim(a));
            run(&mut m, acts::seconds(Move::Anim(a)) + 2.5, 60, |_| {});
            assert_eq!(m.playing(), None, "{a:?}");
            m.acting.iter().for_each(|v| near(0.0, *v, 0.001, "channel"));
            near(0.0, m.pose.lift, 0.01, "lift");
            near(1.0, m.pose.spin_x, 0.001, "facing us");
            near(0.0, m.squash.x, 0.01, "squash");
            near(0.0, m.sway.x, 0.3, "sway");
            near(0.0, m.head.x, 0.3, "head");
        }
    }

    #[test]
    fn a_jump_makes_the_ears_lag_then_settle() {
        let mut m = motion();
        run(&mut m, 1.0, 60, |_| {});
        let rest = m.ear_left.x;
        let mut most = 0.0f32;
        m.play(jump());
        run(&mut m, acts::seconds(jump()), 60, |m| most = most.max((m.ear_left.x - rest).abs()));
        assert!(most > 12.0, "{most}");
        run(&mut m, 2.0, 60, |_| {});
        assert!(m.ear_left.x.abs() < 3.0, "{}", m.ear_left.x);
    }

    #[test]
    fn the_landing_squashes_and_springs_back() {
        let mut m = motion();
        m.play(jump());
        let (mut flat, mut tall) = (0.0f32, 0.0f32);
        run(&mut m, acts::seconds(jump()), 60, |m| {
            flat = flat.min(m.squash.x);
            tall = tall.max(m.squash.x);
        });
        assert!(flat < -0.08 && tall > 0.04, "{flat} {tall}");
        assert!(flat >= t::SQUASH.min && tall <= t::SQUASH.max);
    }

    #[test]
    fn the_frame_rate_changes_nothing() {
        let mut got = vec![];
        for fps in [60, 30, 144] {
            let mut m = motion();
            m.play(Move::Anim(Anim::Dance));
            run(&mut m, 1.5, fps, |_| {});
            got.push((m.pose.time_ms, m.pose.tilt, m.ear_left.x));
        }
        for g in &got[1..] {
            near(got[0].0, g.0, 17.0, "clock");
            near(got[0].1, g.1, 1.5, "tilt");
            near(got[0].2, g.2, 4.0, "ear");
        }
    }

    #[test]
    fn a_long_pause_is_not_one_huge_step() {
        let mut m = motion();
        m.play(jump());
        m.advance(10.0);
        assert!(m.pose.time_ms <= 110.0);
    }

    #[test]
    fn nothing_flies_off() {
        let mut m = motion();
        for i in 0..200 {
            m.poke(Part::EarLeft, -1.0);
            m.poke(Part::Belly, 1.0);
            m.stroke(60.0, 1.0, 20_000.0);
            m.play(Move::Anim(Anim::ALL[i % 15]));
            m.advance(1.0 / 60.0);
            for s in [m.ear_left, m.squash, m.sway, m.head, m.neck, m.tail] {
                assert!(s.x >= s.tune.min && s.x <= s.tune.max);
            }
            assert!((0.7..=1.3).contains(&m.pose.squash_y));
        }
    }

    #[test]
    fn a_poke_pushes_in_and_away_from_the_finger() {
        let mut m = motion();
        run(&mut m, 0.5, 60, |_| {});
        m.poke(Part::Belly, -1.0);
        let (mut squashed, mut lean) = (0.0f32, 0.0f32);
        run(&mut m, 0.15, 60, |m| {
            squashed = squashed.min(m.squash.x);
            lean = lean.max(m.sway.x);
        });
        assert!(squashed < -0.03 && lean > 1.5, "{squashed} {lean}");
        run(&mut m, 2.0, 60, |_| {});
        near(0.0, m.squash.x, 0.01, "springs back");
    }

    #[test]
    fn a_slow_stroke_pulls_toward_the_finger() {
        let mut m = motion();
        run(&mut m, 0.5, 60, |_| {});
        for _ in 0..60 {
            m.stroke(4.0, 1.0, 400.0);
            m.advance(1.0 / 60.0);
        }
        assert!(m.sway.x > 5.0 && m.head.x > 7.0, "{} {}", m.sway.x, m.head.x);
        m.stroke_end();
        run(&mut m, 2.5, 60, |_| {});
        near(0.0, m.sway.x, 0.5, "straightens up");
    }

    #[test]
    fn a_fast_swipe_makes_a_wobble() {
        let mut m = motion();
        run(&mut m, 0.5, 60, |_| {});
        m.stroke(50.0, 0.5, 6_000.0);
        let (mut crossings, mut last) = (0, 0.0f32);
        run(&mut m, 1.2, 60, |m| {
            if last != 0.0 && (last > 0.0) != (m.sway.x > 0.0) {
                crossings += 1;
            }
            last = m.sway.x;
        });
        assert!(crossings >= 2, "{crossings}");
        run(&mut m, 2.0, 60, |_| {});
        near(0.0, m.sway.x, 0.5, "settles");
    }

    #[test]
    fn a_new_move_takes_over_without_a_snap() {
        for (a, b) in [(Anim::Jump, Anim::Hide), (Anim::Spin, Anim::Wave), (Anim::Dance, Anim::Cry), (Anim::Yawn, Anim::Jump)] {
            let mut m = motion();
            m.play(Move::Anim(a));
            run(&mut m, acts::seconds(Move::Anim(a)) * 0.45, 60, |_| {});
            let (mut lift, mut tilt, mut spin) = (m.acting[acts::LIFT], m.acting[acts::TILT], m.pose.spin_x);
            m.play(Move::Anim(b));
            for _ in 0..40 {
                m.advance(STEP);
                assert!((m.acting[acts::LIFT] - lift).abs() < 12.0, "{a:?} {b:?} lift");
                assert!((m.acting[acts::TILT] - tilt).abs() < 2.0, "{a:?} {b:?} tilt");
                assert!((m.pose.spin_x - spin).abs() < 0.25, "{a:?} {b:?} spin");
                (lift, tilt, spin) = (m.acting[acts::LIFT], m.acting[acts::TILT], m.pose.spin_x);
            }
        }
    }

    #[test]
    fn moves_use_the_arms_and_head() {
        for a in [Anim::Wave, Anim::Dance, Anim::Eat, Anim::Yawn, Anim::Cry, Anim::Hide] {
            let mut m = motion();
            m.play(Move::Anim(a));
            let (mut arms, mut head) = (0.0f32, 0.0f32);
            run(&mut m, acts::seconds(Move::Anim(a)), 60, |m| {
                let p = &m.pose;
                arms = arms.max(p.arm_left.abs()).max(p.arm_right.abs()).max(p.arm_up_left * 100.0).max(p.arm_up_right * 100.0);
                head = head.max(p.head_nod.abs()).max(p.head_tilt.abs()).max(p.head_x.abs());
            });
            assert!(arms > 15.0 && head > 4.0, "{a:?} {arms} {head}");
        }
    }

    #[test]
    fn a_jump_cut_short_falls_and_lands() {
        let mut probe = motion();
        probe.play(jump());
        let (mut peak, mut top) = (0, 0.0f32);
        for step in 1..=108 {
            probe.advance(STEP);
            if probe.pose.lift > top {
                (top, peak) = (probe.pose.lift, step);
            }
        }
        let mut m = motion();
        m.play(jump());
        (0..peak).for_each(|_| m.advance(STEP));
        let from = m.pose.lift;
        assert!(from > 80.0, "{from}");
        m.play(Move::Anim(Anim::Nuzzle));
        let (mut time, mut landed) = (0.0f32, -1.0f32);
        run(&mut m, 1.0, 120, |m| {
            time += STEP;
            let fallen = from - m.pose.lift;
            let allowed = 0.5 * t::GRAVITY * time * (time + STEP) + t::GRAVITY * STEP * time + 0.5;
            assert!(fallen <= allowed, "{fallen} after {time}");
            if landed < 0.0 && m.pose.lift == 0.0 {
                landed = time;
            }
        });
        near((2.0 * from / t::GRAVITY).sqrt(), landed, 0.03, "a free fall");
        assert_eq!(m.pose.lift, 0.0);
    }

    #[test]
    fn the_head_sinks_on_landing_and_bobs_back() {
        let mut m = motion();
        m.play(jump());
        let mut deepest = 0.0f32;
        run(&mut m, 0.9, 120, |m| deepest = deepest.max(m.neck.x));
        assert!(deepest > 4.0, "{deepest}");
        run(&mut m, 1.5, 60, |_| {});
        assert!(m.neck.x.abs() < 1.0);
    }

    #[test]
    fn the_eyes_dart_and_the_head_follows() {
        let mut m = motion();
        run(&mut m, 0.5, 60, |_| {});
        m.look_at(Some((1.0, 0.0)));
        run(&mut m, 0.06, 120, |_| {});
        assert!(m.pose.look.0 > 0.8 && m.pose.gaze.0 < 0.4, "{:?} {:?}", m.pose.look, m.pose.gaze);
        run(&mut m, 1.2, 60, |_| {});
        assert!(m.pose.gaze.0 > 0.9);
    }

    #[test]
    fn tired_ears_hang_looser() {
        let swing = |droop: f32| {
            let mut m = motion();
            m.droop = droop;
            run(&mut m, 1.0, 60, |_| {});
            m.play(jump());
            let (mut high, mut low) = (0.0f32, 1000.0f32);
            run(&mut m, 1.4, 120, |m| {
                high = high.max(m.ear_left.x);
                low = low.min(m.ear_left.x);
            });
            high - low
        };
        assert!(swing(1.0) > swing(0.0));
    }

    #[test]
    fn held_still_only_the_face_changes() {
        let mut m = motion();
        m.play(Move::Anim(Anim::Dance));
        run(&mut m, 0.3, 60, |_| {});
        m.still = true;
        m.advance(0.0);
        assert_eq!(m.pose.lift, 0.0);
        m.play(jump());
        m.set_idle(Some(Idle::HopAbout));
        m.poke(Part::Belly, 0.5);
        m.stroke(40.0, 0.8, 3000.0);
        m.hold(0.8);
        run(&mut m, 0.4, 60, |m| {
            let p = &m.pose;
            assert_eq!((p.lift, p.tilt, p.squash_y, p.ear_left, p.inhale, p.blink), (0.0, 0.0, 1.0, 0.0, 0.0, 0.0));
        });
        assert_eq!(m.pose.face, Face::Excited);
        run(&mut m, 0.6, 60, |_| {});
        assert_eq!((m.pose.face, m.idling()), (Face::Happy, None));
        m.still = false;
        m.play(jump());
        let mut high = 0.0f32;
        run(&mut m, 0.9, 60, |m| high = high.max(m.pose.lift));
        assert!(high > 50.0);
    }

    #[test]
    fn a_secret_puts_the_paws_behind_and_a_move_plays_over_it() {
        let mut m = motion();
        m.secret = true;
        run(&mut m, 1.0, 60, |_| {});
        assert!(m.pose.arms_behind > 0.5 && m.pose.face == Face::Playful);
        m.play(Move::Rare(Rare::Bow));
        assert!(m.in_rare_moment());
        run(&mut m, 4.0, 60, |_| {});
        assert!(!m.in_rare_moment() && m.pose.arms_behind > 0.5);
    }

    #[test]
    fn a_touch_quiets_the_pets_own_activity() {
        let mut m = motion();
        m.set_idle(Some(Idle::Nap));
        run(&mut m, 1.0, 60, |_| {});
        assert!(m.pose.blink > 0.9);
        m.poke(Part::Head, 0.0);
        run(&mut m, 1.0, 60, |_| {});
        assert!(m.acting[acts::EYES_SHUT] < 0.01);
        run(&mut m, 8.0, 60, |_| {});
        assert!(m.acting[acts::EYES_SHUT] > 0.9);
    }

    #[test]
    fn every_mood_has_a_face_and_the_eyes_cross_over() {
        for &mood in Mood::ALL {
            let mut m = motion();
            m.feel(mood);
            m.advance(0.05);
            assert_eq!((m.pose.mood, m.pose.face), (Face::of(mood), Face::of(mood)));
        }
        let mut m = motion();
        m.show_face(Face::Sad, 500);
        m.advance(0.05);
        assert!(m.pose.prev_face == Face::Happy && m.pose.change < 0.5);
        run(&mut m, 0.3, 60, |_| {});
        assert_eq!((m.pose.face, m.pose.change), (Face::Sad, 1.0));
    }
}
