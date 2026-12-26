//! App state that ends with its last user. Min's own signals are bare handles: one made while the window is drawn is gone at
//! the next drawing, any other lasts as long as the app. Sol makes its pages while drawing, and a lock must leave nothing of
//! them in memory. So this one is counted: the value goes when nobody holds it any more, and work that ends late still finds it.

use std::cell::RefCell;
use std::ops::Deref;
use std::rc::Rc;

use min_ui::{Bind, Sender};

type Bin = Vec<Box<dyn FnOnce()>>;
/// Ends what is in it. A value is dropped with it, so it is emptied when Min lets go of the signal it lies in.
#[derive(Default)]
struct Rest(RefCell<Bin>);
impl Drop for Rest {
    fn drop(&mut self) {
        self.0.take().into_iter().for_each(|end| end());
    }
}

thread_local! {
    /// Belongs to the picture that is on screen: its controls may still read what nobody else holds.
    static BIN: RefCell<Option<min_ui::Signal<Rest>>> = const { RefCell::new(None) };
    static WAKE: min_ui::Signal<()> = min_ui::Signal::kept(());
}

/// At the start of each drawing of the window: what is given up from now on ends when this picture is gone.
pub fn new_picture() {
    let bin = min_ui::Signal::new(Rest::default());
    BIN.with(|b| *b.borrow_mut() = Some(bin));
}

/// Draws the window again, from any thread.
pub fn wake() -> Sender<()> {
    WAKE.with(|w| w.sender())
}

struct Owner<T: 'static>(min_ui::Signal<T>);
impl<T> Drop for Owner<T> {
    fn drop(&mut self) {
        let me = self.0;
        // When the thread ends there is no bin any more, and no value either.
        let bin = BIN.try_with(|b| b.try_borrow().ok().and_then(|b| *b)).ok().flatten().filter(|b| b.alive());
        match bin {
            // Without asking for a drawing, or what is made and dropped while drawing would never rest. A lock asks for one.
            Some(bin) => bin.with(|r| r.0.borrow_mut().push(Box::new(move || me.dispose()))),
            None => me.dispose(),
        }
    }
}

pub struct Signal<T: 'static>(Rc<Owner<T>>);

impl<T> Signal<T> {
    pub fn new(value: T) -> Self {
        Signal(Rc::new(Owner(min_ui::Signal::kept(value))))
    }
}
impl<T> Clone for Signal<T> {
    fn clone(&self) -> Self {
        Signal(self.0.clone())
    }
}
impl<T: Default> Default for Signal<T> {
    fn default() -> Self {
        Signal::new(T::default())
    }
}
impl<T> Deref for Signal<T> {
    type Target = min_ui::Signal<T>;
    fn deref(&self) -> &Self::Target {
        &self.0 .0
    }
}
impl<T> Bind<T> for &Signal<T> {
    fn bind(self) -> min_ui::Signal<T> {
        self.0 .0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn it_ends_with_its_last_user() {
        let s = Signal::new(String::from("secret"));
        let (bare, late) = (*s, s.clone());
        drop(s);
        assert_eq!(late.get(), "secret");
        drop(late);
        assert!(!bare.alive());
    }

    #[test]
    fn the_picture_on_screen_may_still_read_it() {
        new_picture();
        let s = Signal::new(1);
        let bare = *s;
        drop(s);
        assert!(bare.alive());
        // Outside a real window nothing ends the bin by itself.
        BIN.with(|b| b.borrow_mut().take()).unwrap().dispose();
        assert!(!bare.alive());
    }
}
