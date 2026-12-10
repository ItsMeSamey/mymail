//! Explicit bridge identities for the existing desktop pane-preference owner.
//! These are not Android stored keys; the caller retains atomic IO and rollback.
use super::display::{DateTimeFormat,DisplayChange};
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum PaneChange { SenderFirst(bool), CorrespondentNames(bool), PreviewLines(u8), DateFormat(usize) }
impl PaneChange {
 pub fn from_display(change:DisplayChange)->Option<Self>{match change{
 DisplayChange::SenderAboveSubject(v)=>Some(Self::SenderFirst(v)),
 DisplayChange::CorrespondentNames(v)=>Some(Self::CorrespondentNames(v)),
 DisplayChange::PreviewLines(v)=>u8::try_from(v).ok().filter(|v|*v<=6).map(Self::PreviewLines),
 DisplayChange::DateTimeFormat(v)=>Some(Self::DateFormat(match v {DateTimeFormat::Contextual=>0,DateTimeFormat::Full=>1,DateTimeFormat::Iso=>2})),_=>None}}
 pub const fn disk_key(self)->&'static str {match self{Self::SenderFirst(_)=>"sender-above-subject",Self::CorrespondentNames(_)=>"show-correspondent-names",Self::PreviewLines(_)=>"preview-lines",Self::DateFormat(_)=>"inbox-date-format"}}
}
