//! How two devices get to know each other: a short code to scan, a signed invite, a yes, and a number
//! to compare. There is no server and no directory.

pub mod code;
pub mod flow;
pub mod invite;
pub mod request;
