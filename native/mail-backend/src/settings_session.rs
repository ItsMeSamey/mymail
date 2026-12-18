//! Portable settings reducer. Returned patches require atomic host admission;
//! no filesystem, service, account, or profile effects occur here.
use alloc::{collections::BTreeMap, string::String};
pub mod avatar_editor;
pub mod backup;
pub mod composition;
pub mod controls;
pub mod display;
pub mod desktop;
pub mod fonts;
pub mod general;
pub mod identity_editor;
pub mod interaction;
pub mod network;
pub mod notifications;
pub mod routes;
pub mod search;
pub mod search_navigation;
pub mod swipe;
#[derive(Clone,Debug,PartialEq,Eq)]
pub enum Value { Bool(bool), Int(i32), Text(String) }
pub type Store = BTreeMap<String,Value>;
#[derive(Clone,Debug,PartialEq,Eq)]
pub struct Patch { pub expected_revision:u64, pub expected_values:BTreeMap<String,Option<Value>>, pub writes:Store }
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum Error { Stale, Invalid, Forbidden, DestinationRequired }
#[derive(Clone,Debug)]
pub struct Session { revision:u64, store:Store, debug_build:bool }
#[derive(Clone,Debug)]
pub enum Edit {
 Display(display::DisplayChange), Font(fonts::FontChange), Interaction(interaction::Change),
 Swipe(swipe::Change), Network(network::Change), Privacy(general::PrivacyKey,bool),
 DebugLogging(bool), SyncLogging { enabled:bool, destination_granted:bool, timer_enqueued:bool },
 NotificationOrder(notifications::OrderCommit),
}
impl Session {
 pub fn new(revision:u64, store:Store, debug_build:bool)->Self {Self{revision,store,debug_build}}
 pub fn revision(&self)->u64 {self.revision}
 pub fn store(&self)->&Store {&self.store}
 pub fn rebind(&mut self, revision:u64, store:Store) {self.revision=revision;self.store=store;}
 pub fn display(&self)->display::DisplaySettings {display::DisplaySettings::read(&self.store)}
 pub fn interaction(&self)->interaction::InteractionSettings {interaction::InteractionSettings::read(&self.store)}
 pub fn network(&self)->network::NetworkSettings {network::NetworkSettings::read(&self.store)}
 pub fn fonts(&self)->fonts::FontSettings {fonts::FontSettings::read(|key|match self.store.get(key){Some(Value::Int(v))=>Some(*v),_=>None})}
 pub fn privacy(&self)->general::PrivacySettings {general::PrivacySettings::load(|key|match self.store.get(key){Some(Value::Bool(v))=>Some(*v),_=>None})}
 pub fn debugging(&self)->general::DebuggingSettings {general::DebuggingSettings::load(self.debug_build,|key|match self.store.get(key){Some(Value::Bool(v))=>Some(*v),_=>None})}
 pub fn normalization(&self)->Store {
 general::preferences(self.debug_build).filter_map(|p| {
 let value=match p.value {general::Value::Boolean(v)=>Value::Bool(v),other=>Value::Text(other.wire().into())};
 (self.store.get(p.key)!=Some(&value)).then(||(p.key.into(),value))
 }).collect()
 }
 /// Prepare edits against this snapshot. A revision change alone is not stale;
 /// host admission compares only written fields. Dropdowns compare effective values.
 pub fn edit(&self, _observed_revision:u64, edit:Edit)->Result<Patch,Error> {
 let mut writes=Store::new();
 match edit {
 Edit::Display(change)=>{if matches!(change,display::DisplayChange::PreviewLines(v) if !(0..=6).contains(&v)){return Err(Error::Invalid)}let mut next=self.display();next.apply(change);writes.extend(next.changes_from(&self.display()));},
 Edit::Font(change)=>{if !change.valid(){return Err(Error::Invalid)}let(k,v)=change.storage_pair();writes.insert(k.into(),Value::Int(v));},
 Edit::Interaction(change)=>writes.extend(change.writes().into_iter().map(|(k,v)|(k.into(),v))),
 Edit::Swipe(change)=>{writes.insert(change.storage_key().into(),Value::Text(change.storage_value().into()));},
 Edit::Network(change)=>{let(k,v)=change.write().ok_or(Error::Invalid)?;writes.insert(k.into(),v);},
 Edit::Privacy(key,value)=>{writes.insert(key.wire().into(),Value::Bool(value));},
 Edit::DebugLogging(enabled)=>{if !self.debug_build{return Err(Error::Forbidden)}writes.insert("enableDebugLogging".into(),Value::Bool(enabled));},
 Edit::SyncLogging{enabled,destination_granted,timer_enqueued}=>{if !self.debug_build{return Err(Error::Forbidden)}if enabled&&(!destination_granted || !timer_enqueued){return Err(Error::DestinationRequired)}writes.insert("enableSyncDebugLogging".into(),Value::Bool(enabled));},
 Edit::NotificationOrder(commit)=>{if commit.cutoff>notifications::MAX_VISIBLE_ACTIONS || commit.actions.len()!=notifications::Action::ALL.len() || notifications::Action::ALL.iter().any(|a|commit.actions.iter().filter(|b|*b==a).count()!=1){return Err(Error::Invalid)}let mut next=notifications::NotificationSettings::read(&self.store);let previous=next.encoded();next.apply_order(&commit);writes.extend(next.encoded().into_iter().filter(|(k,v)|previous.get(k)!=Some(v)));},
 }
 writes.retain(|k,v|self.store.get(k)!=Some(v));
 let expected_values=writes.keys().map(|key|(key.clone(),self.store.get(key).cloned())).collect();
 writes.extend(self.normalization());
 Ok(Patch{expected_revision:self.revision,expected_values,writes})
 }
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum Close { Activate, Outside, Back, Escape, Retire }
#[derive(Clone,Debug)]
pub struct ChoiceDraft { expected:Value, edit:Edit }
impl ChoiceDraft {
 pub fn new(session:&Session, edit:Edit)->Result<Self,Error> {if choice_key(&edit).is_none(){return Err(Error::Invalid)}Ok(Self{expected:choice_value(session,&edit).ok_or(Error::Invalid)?,edit})}
 pub fn browse(&mut self, edit:Edit)->Result<(),Error>{if choice_key(&self.edit)!=choice_key(&edit){return Err(Error::Invalid)}self.edit=edit;Ok(())}
 pub fn close(self,reason:Close,owner:&Session,enabled:bool,owner_active:bool)->Result<Option<Patch>,Error>{if !enabled || !owner_active{return Ok(None)}match reason {Close::Escape|Close::Retire=>Ok(None),_=>{if choice_value(owner,&self.edit)!=Some(self.expected){return Err(Error::Stale)}owner.edit(owner.revision,self.edit).map(Some)}}}
}
/// Multi-choice drafts commit only on their explicit primary action.
#[derive(Clone,Debug)]
pub struct ConfirmationDraft {
 changed:bool,
 selected:alloc::collections::BTreeSet<interaction::Confirmation>,
}
impl ConfirmationDraft {
 pub fn new(owner:&Session)->Self {let selected=owner.interaction().confirmations;Self{changed:false,selected}}
 pub fn selected(&self)->&alloc::collections::BTreeSet<interaction::Confirmation>{&self.selected}
 pub fn toggle(&mut self,item:interaction::Confirmation){self.changed=true;if !self.selected.remove(&item){self.selected.insert(item);}}
 pub fn changed(&self)->bool{self.changed}
 pub fn confirm(self,owner:&Session,enabled:bool,owner_active:bool)->Result<Option<Patch>,Error>{if !enabled || !owner_active || !self.changed(){return Ok(None)}owner.edit(owner.revision,Edit::Interaction(interaction::Change::Confirmations(self.selected))).map(Some)}
}
/// Apply to an in-memory authoritative snapshot only. Durable hosts must perform
/// the same per-field expected-value checks and all writes in one transaction.
/// The revision is an observation token, not a global rejection condition.
pub fn admit(revision:&mut u64, store:&mut Store,patch:Patch)->Result<(),Error>{
 if patch.expected_values.iter().any(|(key,value)|store.get(key)!=value.as_ref()){return Err(Error::Stale)}
 if patch.writes.is_empty(){return Ok(())}
 let next=revision.checked_add(1).ok_or(Error::Invalid)?;
 store.extend(patch.writes);*revision=next;Ok(())
}

fn choice_key(edit:&Edit)->Option<&'static str>{match edit {
 Edit::Display(display::DisplayChange::Theme(_))=>Some("theme"),
 Edit::Display(display::DisplayChange::PreviewLines(_))=>Some("preview"),
 Edit::Display(display::DisplayChange::DateTimeFormat(_))=>Some("date"),
 Edit::Font(fonts::FontChange::Size{slot,..})=>Some(slot.storage_key()),
 Edit::Swipe(change)=>Some(change.storage_key()),
 Edit::Interaction(interaction::Change::PostRemove(_))=>Some(interaction::POST_REMOVE_KEY),
 Edit::Interaction(interaction::Change::PostMarkUnread(_))=>Some(interaction::POST_MARK_UNREAD_KEY),
 Edit::Network(change)=>change.clone().write().map(|(key,_)|key),
 _=>None}}

/// Effective choice comparison matches the retained Kotlin owner (including
/// defaults and archive aliases); unrelated preference changes do not retire it.
fn choice_value(owner:&Session,edit:&Edit)->Option<Value>{Some(match edit {
 Edit::Display(display::DisplayChange::Theme(_))=>Value::Text(owner.display().app_theme.wire().into()),
 Edit::Display(display::DisplayChange::PreviewLines(_))=>Value::Int(owner.display().visual.message_list.preview_lines),
 Edit::Display(display::DisplayChange::DateTimeFormat(_))=>Value::Text(owner.display().visual.message_list.date_time_format.wire().into()),
 Edit::Font(fonts::FontChange::Size{slot,..})=>Value::Int(owner.fonts().size(*slot)),
 Edit::Swipe(change)=>{let stored=match owner.store.get(change.storage_key()){Some(Value::Text(v))=>Some(v.as_str()),_=>None};Value::Text(swipe::selected_value(change.side.read(stored)).into())},
 Edit::Interaction(interaction::Change::PostRemove(_))=>Value::Text(owner.interaction().post_remove),
 Edit::Interaction(interaction::Change::PostMarkUnread(_))=>Value::Text(owner.interaction().post_mark_unread.wire().into()),
 Edit::Network(network::Change::StorageLimit{key,..})=>Value::Int(owner.network().limit_mib(*key)),
 Edit::Network(network::Change::RemoteImageCacheSize{..})=>Value::Int(owner.network().remote_image_cache_size_mib),
 _=>return None})}
