//! Shown when this copy still needs its receipt: progress, what went wrong, try again, lock.

use std::cell::Cell;

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::activation::{self, Outcome};
use crate::ui::{self, Sol};

#[derive(Debug, Clone, PartialEq, Eq)]
enum State {
    Asking,
    Done,
    Failed(String),
}

pub struct ActivatePage {
    offset: Signal<f32>,
    state: Signal<State>,
    /// The first try starts when the page is first drawn, not when it is made.
    started: Cell<bool>,
}

fn words(got: crate::api::Result<Outcome>) -> State {
    match got {
        Ok(Outcome::Done) => State::Done,
        Ok(Outcome::Used) => State::Failed("This download was already used on another device. Each download works on one device: get your own from the website.".into()),
        Ok(Outcome::NoCode) => State::Failed("This copy did not come from the website, so it cannot be activated. Download Sol there.".into()),
        Err(e) => State::Failed(e.to_string()),
    }
}

impl ActivatePage {
    pub fn new(_sol: &Sol) -> Self {
        ActivatePage { offset: Signal::new(0.0), state: Signal::new(State::Asking), started: Cell::new(false) }
    }

    fn start(&self, sol: &Sol) {
        self.started.set(true);
        self.state.set(State::Asking);
        let Ok(store) = sol.store() else { return };
        let (parts, state) = (sol.parts.clone(), self.state.clone());
        background(move || words(activation::activate(&parts, &*store)), move |got| state.set(got));
    }

    pub fn view(&self, sol: &Sol) -> View {
        if !self.started.get() {
            self.start(sol);
        }
        let lock = sol.clone();
        let inside = match self.state.get() {
            State::Asking => col((spinner(), text("Asking the website for this copy's receipt…").muted().center())).gap(12.0),
            State::Done => col(text("Activated.")),
            State::Failed(why) => {
                let (again, me) = (sol.clone(), ActivatePage { offset: self.offset.clone(), state: self.state.clone(), started: Cell::new(true) });
                col((text(why), button("Try again").primary().on_click(move || me.start(&again)))).gap(12.0)
            }
        };
        ui::page(sol, &self.offset, "Activate this copy", col((inside, button("Lock").ghost().on_click(move || lock.lock()))).gap(20.0))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::Fault;

    #[test]
    fn each_answer_is_said_in_words() {
        assert_eq!(words(Ok(Outcome::Done)), State::Done);
        assert_eq!(words(Err(Fault::Other("No.".into()))), State::Failed("No.".into()));
        assert!(matches!(words(Ok(Outcome::Used)), State::Failed(w) if w.contains("another device")));
    }
}
