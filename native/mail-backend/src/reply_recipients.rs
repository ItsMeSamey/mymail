//! Direct-reply precedence when there are no verified sending identities.
//! The caller validates original routing fields, including explicit Reply-To.
pub fn direct_target<'a>(reply_to: Option<&'a str>, list_post: bool, from: Option<&'a str>) -> Option<&'a str> {
    match reply_to {
        Some(address) => Some(address),
        None if list_post => None, // A list target is not an author.
        None => from,
    }
}
