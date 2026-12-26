//! A question and a choice for each day, the same on both devices.

use chrono::NaiveDate;

/// Days since 1 January 2026, also before it.
fn days(day: NaiveDate) -> i64 {
    NaiveDate::from_ymd_opt(2026, 1, 1).map_or(0, |start| (day - start).num_days())
}

/// Number and text.
pub fn question(day: NaiveDate) -> (usize, &'static str) {
    let i = days(day).rem_euclid(QUESTIONS.len() as i64) as usize;
    (i, QUESTIONS[i])
}

/// Number and the two choices.
pub fn choice(day: NaiveDate) -> (usize, [&'static str; 2]) {
    // Steps of 7 reach every pair as long as their number cannot be divided by 7.
    let i = (days(day) * 7 + 3).rem_euclid(CHOICES.len() as i64) as usize;
    (i, CHOICES[i])
}

/// New ones go at the end: an answer keeps the number of its question.
const QUESTIONS: [&str; 70] = [
    "What small win are you quietly proud of this week?",
    "Which meeting could have been a message?",
    "What would you do with a surprise day off tomorrow?",
    "What's the best thing you ate lately?",
    "Which skill would you download into your head tonight?",
    "What's taking up the most room in your mind right now?",
    "What did you believe about work at 18 that turned out wrong?",
    "Which song is carrying you through this week?",
    "If your week had a film title, what would it be?",
    "What's one thing I could do to make your week easier?",
    "Which habit are you trying to build, honestly?",
    "What would you buy first if rent were paid for a year?",
    "What's the kindest thing someone did for you at work?",
    "Which app steals most of your evening?",
    "Where would you work from for a month, if anywhere?",
    "What's a compliment you still think about?",
    "What are you looking forward to, even a tiny bit?",
    "What's your most useless talent?",
    "Which chore would you pay anything to never do again?",
    "What did you learn this month that surprised you?",
    "What's your go-to meal when your brain is fried?",
    "Who taught you something you use every day?",
    "What would your out-of-office say if it were honest?",
    "What drains you faster than it should?",
    "What gives you energy back?",
    "Which childhood snack deserves a comeback?",
    "What's a hill you will happily die on?",
    "If you started a tiny side business, what would it sell?",
    "What's one thing you want to say no to more often?",
    "What made you laugh this week?",
    "What would a really good Sunday look like?",
    "Which place from where you grew up should I see?",
    "What's something you're better at than a year ago?",
    "What advice would you give yourself of five years ago?",
    "Which job would you try for one week, just to know?",
    "What's the worst advice you've ever been given?",
    "What do you wish people asked you about?",
    "What's your sign that you need a break?",
    "Which fictional office would you survive longest in?",
    "What's one small luxury that is worth every coin?",
    "What would you like to have done by this time next year?",
    "What's a fear that got smaller lately?",
    "Morning you or night you: who makes the better decisions?",
    "What's the last thing you changed your mind about?",
    "Which trip is still stuck in your drafts?",
    "What should we celebrate this week, even if it's small?",
    "What's in your bag that says a lot about you?",
    "What would you teach a class about with no preparation?",
    "What did today need more of?",
    "Which tradition would you invent and keep up together?",
    "What's something you're putting off, and why?",
    "What's your favourite way to be cheered up?",
    "Which season suits you, and what's your evidence?",
    "What's one thing from today you'd happily repeat?",
    "What would your pet say about your schedule, real or imaginary?",
    "Who would you like to have a long coffee with?",
    "What's a rule you made for yourself that works?",
    "What's the most grown-up thing you did recently?",
    "And the least grown-up one?",
    "What are you curious about these days?",
    "How do you like help: ideas, company or silence?",
    "What's a memory we share that still makes you grin?",
    "What do you think we're good at as a team?",
    "Which project would you start if it couldn't fail?",
    "What's your current comfort show, book or game?",
    "What's one thing you appreciate that nobody notices?",
    "What boundary are you glad you kept?",
    "If today had a soundtrack, what was playing?",
    "What would you like more of next month?",
    "What's one thing you want to tell me today?",
];

const CHOICES: [[&str; 2]; 50] = [
    ["Beach", "Mountains"],
    ["Biryani", "Dosa"],
    ["Movie night", "Long drive"],
    ["Tea", "Coffee"],
    ["Sunrise", "Sunset"],
    ["Rain", "Winter"],
    ["Cats", "Dogs"],
    ["Text", "Call"],
    ["Cook in", "Order in"],
    ["Ilaiyaraaja", "A. R. Rahman"],
    ["Early start", "Late finish"],
    ["Road trip", "Flight"],
    ["Sweet", "Spicy"],
    ["Books", "Series"],
    ["Office", "Home desk"],
    ["City", "Village"],
    ["Ice cream", "Chocolate"],
    ["Photos", "Videos"],
    ["Plan it all", "Wing it"],
    ["Big breakfast", "Big dinner"],
    ["Comedy", "Thriller"],
    ["Stay in", "Go out"],
    ["Surprise gift", "Chosen gift"],
    ["Pizza", "Parotta"],
    ["Bike ride", "Long walk"],
    ["Window seat", "Aisle seat"],
    ["Old songs", "New songs"],
    ["Inbox zero", "4,000 unread"],
    ["Camera on", "Camera off"],
    ["Voice note", "Long message"],
    ["Gym", "Nap"],
    ["Save it", "Spend it"],
    ["Four long days", "Five short days"],
    ["Big party", "Small dinner"],
    ["Headphones", "Speakers"],
    ["Street food", "New cafe"],
    ["Stairs", "Lift"],
    ["Paper list", "Phone list"],
    ["Deadline rush", "Early and calm"],
    ["Dark mode", "Light mode"],
    ["Museum", "Market"],
    ["Board game", "Video game"],
    ["Train", "Bus"],
    ["Monsoon trek", "Poolside"],
    ["Samosa", "Momos"],
    ["Fix it now", "Sleep on it"],
    ["Lead it", "Back it"],
    ["One big trip", "Many small ones"],
    ["Filter coffee", "Cold brew"],
    ["Rewatch", "Something new"],
];

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashSet;

    fn date(s: &str) -> NaiveDate {
        s.parse().unwrap()
    }

    #[test]
    fn the_same_on_both_devices_and_new_each_day() {
        let today = date("2026-12-22");
        assert_eq!(question(date("2026-01-01")), (0, QUESTIONS[0]));
        assert_eq!(question(date("2025-12-31")).0, QUESTIONS.len() - 1);
        assert_ne!(question(today).0, question(today.succ_opt().unwrap()).0);
        assert_eq!(choice(date("2026-01-01")).0, 3);
        assert_ne!(choice(today).0, choice(today.succ_opt().unwrap()).0);
        question(date("2001-01-01"));
        choice(date("2001-01-01"));
    }

    #[test]
    fn every_question_and_choice_comes_round() {
        let start = date("2026-01-01");
        let all: Vec<_> = start.iter_days().take(CHOICES.len()).map(|d| choice(d).0).collect();
        assert_eq!(all.iter().collect::<HashSet<_>>().len(), CHOICES.len());
        assert_eq!(QUESTIONS.iter().collect::<HashSet<_>>().len(), QUESTIONS.len());
        assert_eq!(CHOICES.iter().collect::<HashSet<_>>().len(), CHOICES.len());
    }

    #[test]
    fn the_words_are_for_colleagues_and_friends_too() {
        for text in QUESTIONS.iter().chain(CHOICES.iter().flatten()) {
            let lower = text.to_lowercase();
            for word in ["love", "kiss", "date night", "wedding", "anniversary"] {
                assert!(!lower.contains(word), "{text}");
            }
        }
    }
}
