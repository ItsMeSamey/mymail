//! Validation/upgrade orchestration. Original unknown fields remain available
//! for lossless document roundtrips without becoming active preferences.
use crate::{account, combined, folder, global, identity, model::*, server, CONTENT_VERSION};
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AccountError { MissingIncoming, MissingOutgoing, MissingIdentities, Server(server::Error), Identity(identity::IdentityError), Folder(folder::FolderError) }
#[derive(Clone, PartialEq, Eq)]
pub struct RejectedAccount { pub uuid:String, pub error:AccountError }
#[derive(Clone, PartialEq, Eq)]
pub struct PreparedImport {
 pub original:Contents,
 pub validated:Contents,
 pub global_writes:Option<SettingsMap>,
 pub rejected_accounts:Vec<RejectedAccount>,
 pub rejected_global_keys:Vec<String>,
}
/// Address validity comes from the existing application mailbox parser.
pub fn prepare(original:Contents, include_globals:bool, selected_accounts:&[String], debug_build:bool,
 is_valid_address:impl Fn(&str)->bool)->PreparedImport {
 let globals=if include_globals {original.global_settings.as_ref().map(|s|global::validate_and_upgrade(original.content_version,s,debug_build))}else{None};
 let mut validated=Contents{content_version:CONTENT_VERSION,global_settings:None,accounts:Vec::new()};
 let mut rejected_accounts=Vec::new();
 for source in original.accounts.iter().filter(|a|selected_accounts.contains(&a.uuid)) {
  match validate_account(original.content_version,source,&is_valid_address) {
   Ok(account)=>validated.accounts.push(account),
   Err(error)=>rejected_accounts.push(RejectedAccount{uuid:source.uuid.clone(),error}),
  }
 }
 let (global_writes,rejected_global_keys)=match globals {Some(g)=>(Some(g.settings),g.rejected),None=>(None,Vec::new())};
 PreparedImport{original,validated,global_writes,rejected_accounts,rejected_global_keys}
}
pub fn validate_account(version:i32,source:&Account,is_valid_address:impl Fn(&str)->bool)->Result<Account,AccountError>{
 let incoming=server::validate(version,source.incoming.as_ref().ok_or(AccountError::MissingIncoming)?).map_err(AccountError::Server)?;
 let outgoing=server::validate(version,source.outgoing.as_ref().ok_or(AccountError::MissingOutgoing)?).map_err(AccountError::Server)?;
 let source_identities=source.identities.as_ref().filter(|v|!v.is_empty()).ok_or(AccountError::MissingIdentities)?;
 let identities=source_identities.iter().map(|item|{
  let v=identity::validate(version,item,&is_valid_address).map_err(AccountError::Identity)?;
  Ok(Identity{name:Some(v.name),email:Some(v.email),description:v.description,settings:Some(v.settings)})
 }).collect::<Result<Vec<_>,AccountError>>()?;
 let folders=source.folders.iter().flatten().map(|item|{
  let v=folder::validate(version,item).map_err(AccountError::Folder)?;
  Ok(Folder{name:Some(v.name),settings:Some(v.settings)})
 }).collect::<Result<Vec<_>,AccountError>>()?;
 let mut current=Account{uuid:source.uuid.clone(),name:source.name.clone(),incoming:None,outgoing:None,
  settings:Some(account::validate(version,source.settings.as_ref().unwrap_or(&SettingsMap::new()),true)),
  identities:Some(identities),folders:Some(folders),avatar_image:source.avatar_image.clone()};
 current.incoming=Some(server::upgrade(CONTENT_VERSION,version,&incoming).to_model().map_err(AccountError::Server)?);
 current.outgoing=Some(server::upgrade(CONTENT_VERSION,version,&outgoing).to_model().map_err(AccountError::Server)?);
 let mut from=version;
 for &boundary in combined::VERSIONS.iter().filter(|v|**v>version && **v<=CONTENT_VERSION){
  scalar_upgrade(&mut current,from,boundary-1);
  combined::apply_account_version(&mut current,boundary);
  scalar_upgrade(&mut current,boundary-1,boundary);
  from=boundary;
 }
 scalar_upgrade(&mut current,from,CONTENT_VERSION);
 if let Some(settings)=current.settings.as_mut(){account::normalize_fixed(settings);}
 Ok(current)
}
fn scalar_upgrade(account:&mut Account,from:i32,to:i32){
 if to<=from{return}
 let path_prefix=account.incoming.as_ref().and_then(|s|s.extras.as_ref()).and_then(|m|m.get("pathPrefix")).map(String::as_str);
 account.settings=Some(crate::account::upgrade(from,to,account.settings.as_ref().unwrap_or(&SettingsMap::new()),path_prefix));
 for item in account.identities.iter_mut().flatten(){identity::upgrade(from,to,item.settings.get_or_insert_with(SettingsMap::new));}
 for item in account.folders.iter_mut().flatten(){folder::upgrade(from,to,item.settings.get_or_insert_with(SettingsMap::new));}
}
impl PreparedImport {
 /// Publication intent only; the account owner performs preparation, revalidation
 /// and atomic persistence and returns actual outcome receipts.
 pub fn plan(&self,selection:&crate::transaction::Selection,
 existing:&[crate::transaction::AccountDescription],fresh_ids:&[String],epoch_seconds:i64)
 ->Result<crate::transaction::ImportPlan,crate::transaction::PlanError>{
 crate::transaction::plan_import(&self.original,&self.validated,selection,self.global_writes.clone(),existing,fresh_ids,epoch_seconds)
 }
}
