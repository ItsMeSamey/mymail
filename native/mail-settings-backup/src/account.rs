//! Account backup descriptions and pure, segmented compatibility transformations.
//! Values returned by validation are storage strings, not backup pretty strings.
use crate::model::SettingsMap;

#[derive(Clone, Copy)]
pub enum Kind { String, Boolean, Color, IntegerRange(i32,i32), IntegerSet(&'static [i32]), Choice(&'static [&'static str]), DeletePolicy }
#[derive(Clone, Copy)]
pub struct Description { pub key: &'static str, pub introduced: i32, pub removed: Option<i32>, pub default: Option<&'static str>, pub kind: Kind }
const FOLDER_MODES: &[&str] = &["NONE","ALL","FIRST_CLASS","FIRST_AND_SECOND_CLASS","NOT_SECOND_CLASS"];
const POLL: &[&str] = &["-1","15","30","60","120","180","360","720","1440"];
const IDLE: &[&str] = &["2","3","6","12","24","36","48","60"];
macro_rules! d { ($k:literal,$v:literal,$default:expr,$kind:expr) => { Description {key:$k,introduced:$v,removed:None,default:$default,kind:$kind} }; ($k:literal,$v:literal,$r:literal,$default:expr,$kind:expr) => { Description {key:$k,introduced:$v,removed:Some($r),default:$default,kind:$kind} }; }
use Kind::*;
pub const DESCRIPTIONS: &[Description] = &[
 d!("alwaysBcc",11,Some(""),String), d!("alwaysShowCcBcc",13,Some("false"),Boolean),
 d!("archiveFolderName",1,None,String), d!("autoExpandFolderName",1,None,String),
 d!("automaticCheckIntervalMinutes",1,Some("15"),Choice(POLL)), d!("chipColor",1,Some("-16776961"),Color),
 d!("defaultQuotedTextShown",1,Some("true"),Boolean), d!("deletePolicy",1,Some("0"),DeletePolicy),
 d!("displayCount",1,Some("25"),Choice(&["10","25","50","100","250","500","1000","2500","5000","10000","0"])),
 d!("draftsFolderName",1,None,String),
 d!("expungePolicy",1,Some("EXPUNGE_IMMEDIATELY"),Choice(&["EXPUNGE_IMMEDIATELY","EXPUNGE_ON_POLL","EXPUNGE_MANUALLY"])),
 d!("folderDisplayMode",1,100,Some("NOT_SECOND_CLASS"),Choice(FOLDER_MODES)),
 d!("folderPushMode",1,98,Some("NONE"),Choice(FOLDER_MODES)),
 d!("folderSyncMode",1,99,Some("FIRST_CLASS"),Choice(FOLDER_MODES)),
 d!("idleRefreshMinutes",1,Some("24"),Choice(IDLE)), d!("led",1,80,Some("true"),Boolean), d!("ledColor",1,80,Some("-16776961"),Color),
 d!("markMessageAsReadOnView",7,Some("true"),Boolean), d!("markMessageAsReadOnDelete",63,Some("true"),Boolean),
 d!("maxPushFolders",1,Some("10"),IntegerRange(0,1000)),
 d!("maximumAutoDownloadMessageSize",1,Some("131072"),Choice(&["1024","2048","4096","8192","16384","32768","65536","131072","262144","524288","1048576","2097152","5242880","10485760","0"])),
 d!("maximumPolledMessageAge",1,Some("-1"),Choice(&["-1","0","1","2","7","14","21","28","56","84","168","365"])),
 d!("messageFormat",1,Some("HTML"),Choice(&["TEXT","HTML","AUTO"])), d!("messageFormatAuto",2,112,Some("false"),Boolean),
 d!("messageReadReceipt",1,Some("false"),Boolean), d!("notifyMailCheck",1,Some("false"),Boolean), d!("notifyNewMail",1,Some("false"),Boolean),
 d!("folderNotifyNewMailMode",34,96,Some("ALL"),Choice(FOLDER_MODES)), d!("notifySelfNewMail",1,Some("true"),Boolean),
 d!("quotePrefix",1,Some(">"),String), d!("quoteStyle",1,Some("PREFIX"),Choice(&["PREFIX","HEADER"])),
 d!("replyAfterQuote",1,Some("false"),Boolean), d!("ring",1,Some("true"),Boolean),
 d!("ringtone",1,Some("content://settings/system/notification_sound"),String), d!("sentFolderName",1,None,String),
 d!("sortTypeEnum",9,Some("SORT_DATE"),Choice(&["SORT_DATE","SORT_ARRIVAL","SORT_SUBJECT","SORT_SENDER","SORT_UNREAD","SORT_FLAGGED","SORT_ATTACHMENT"])),
 d!("sortAscending",9,Some("false"),Boolean), d!("showPicturesEnum",1,Some("NEVER"),Choice(&["NEVER","ALWAYS","ONLY_FROM_CONTACTS"])),
 d!("signatureBeforeQuotedText",1,Some("false"),Boolean), d!("spamFolderName",1,None,String), d!("stripSignature",2,Some("true"),Boolean),
 d!("subscribedFoldersOnly",1,Some("false"),Boolean), d!("syncRemoteDeletions",1,Some("true"),Boolean), d!("trashFolderName",1,None,String),
 d!("useCompression.MOBILE",1,81,Some("true"),Boolean), d!("useCompression.OTHER",1,81,Some("true"),Boolean), d!("useCompression.WIFI",1,81,Some("true"),Boolean),
 d!("vibrate",1,Some("false"),Boolean), d!("vibratePattern",1,Some("0"),Choice(&["0","1","2","3","4","5"])), d!("vibrateTimes",1,Some("5"),IntegerRange(1,10)),
 d!("remoteSearchNumResults",18,Some("25"),Choice(&["10","25","50","100","250","500","1000","0"])), d!("remoteSearchFullText",18,Some("false"),Boolean),
 d!("notifyContactsMailOnly",42,Some("false"),Boolean), d!("openPgpHideSignOnly",50,Some("true"),Boolean), d!("openPgpEncryptSubject",51,Some("true"),Boolean),
 d!("openPgpEncryptAllDrafts",55,Some("true"),Boolean), d!("autocryptMutualMode",50,Some("false"),Boolean), d!("uploadSentMessages",52,Some("true"),Boolean),
 d!("archiveFolderSelection",54,Some("AUTOMATIC"),Choice(&["AUTOMATIC","MANUAL"])), d!("draftsFolderSelection",54,Some("AUTOMATIC"),Choice(&["AUTOMATIC","MANUAL"])),
 d!("sentFolderSelection",54,Some("AUTOMATIC"),Choice(&["AUTOMATIC","MANUAL"])), d!("spamFolderSelection",54,Some("AUTOMATIC"),Choice(&["AUTOMATIC","MANUAL"])), d!("trashFolderSelection",54,Some("AUTOMATIC"),Choice(&["AUTOMATIC","MANUAL"])),
 d!("ignoreChatMessages",76,Some("false"),Boolean),
 d!("notificationLight",80,Some("Disabled"),Choice(&["Disabled","AccountColor","SystemDefaultColor","White","Red","Green","Blue","Yellow","Cyan","Magenta"])),
 d!("useCompression",81,Some("true"),Boolean), d!("sendClientId",88,91,Some("true"),Boolean),
 d!("hideUserAgent",115,Some("false"),Boolean), d!("hideTimeZone",115,Some("false"),Boolean), d!("sendClientInfo",91,Some("true"),Boolean),
 d!("avatarType",104,Some("MONOGRAM"),Choice(&["MONOGRAM","IMAGE","ICON"])), d!("avatarMonogram",104,Some("XX"),String), d!("avatarImageUri",104,None,String), d!("avatarIconName",104,None,String),
 d!("folderPathDelimiter",106,Some("/"),String),
];

pub fn descriptions(version: i32) -> impl Iterator<Item=Description> {
 DESCRIPTIONS.iter().copied().filter(move |d| d.introduced <= version && d.removed.map_or(true,|v| version < v)).map(move |mut d| {
  match d.key {
   "archiveFolderName"|"draftsFolderName"|"sentFolderName"|"spamFolderName"|"trashFolderName" if version<53 => d.default=Some("-NONE-"),
   "autoExpandFolderName" if version<78 => d.default=Some("INBOX"),
   "automaticCheckIntervalMinutes" if version<107 => d.default=Some(if version<61 {"-1"} else {"60"}),
   "folderPushMode" if version<72 => d.default=Some("FIRST_CLASS"),
   "idleRefreshMinutes" if version<74 => d.kind=IntegerSet(&[1,2,3,6,12,24,36,48,60]),
   "maximumAutoDownloadMessageSize" if version<93 => d.default=Some("32768"),
   "maxPushFolders" if version<117 => d.kind=IntegerRange(0,100),
   _=>{}
  } d
 })
}
fn parse(d: Description, value: &str) -> Option<std::string::String> {
 let parsed = match d.kind {
  String => Some(value.to_owned()),
  Boolean => matches!(value,"true"|"false").then(||value.to_owned()),
  IntegerRange(min,max) => value.parse::<i32>().ok().filter(|n| (min..=max).contains(n)).map(|n|n.to_string()),
  Choice(choices) => choices.contains(&value).then(||value.to_owned()),
  IntegerSet(choices) => value.parse::<i32>().ok().filter(|n|choices.contains(n)).map(|n|n.to_string()),
  DeletePolicy => match value {"NEVER"=>Some("0".into()),"DELETE"=>Some("2".into()),"MARK_AS_READ"=>Some("3".into()),_=>None},
  Color => if value.encode_utf16().count()==7 {value.chars().next().filter(|first|first.len_utf16()==1).and_then(|first|value.get(first.len_utf8()..)).and_then(|s|i32::from_str_radix(s,16).ok()).map(|n|(n | 0xff000000_u32 as i32).to_string())} else {None},
 };
 if d.key=="markMessageAsReadOnView" {parsed.map(|_|"true".into())} else {parsed}
}
pub fn validate(version:i32, imported:&SettingsMap, use_defaults:bool)->SettingsMap {
 descriptions(version).filter_map(|d| {
  let value=imported.get(d.key).and_then(|v|parse(d,v)).or_else(||if use_defaults {d.default.map(str::to_owned)} else {None});
  value.map(|v|(d.key.to_owned(),v))
 }).collect()
}
/// IntegerResourceSetting has asymmetric conversion: backup imports match the
/// resource strings exactly, while stored values are first parsed as integers.
fn is_integer_resource(key: &str) -> bool {
 matches!(key, "automaticCheckIntervalMinutes" | "displayCount" |
  "idleRefreshMinutes" | "maximumAutoDownloadMessageSize" |
  "maximumPolledMessageAge" | "vibratePattern" | "remoteSearchNumResults")
}

/// Convert storage values to the compatible backup representation. Invalid
/// stored settings are omitted, as in SettingsExporter.writeAccountSettingIfValid.
pub fn to_backup(version:i32, settings:&SettingsMap)->SettingsMap {
 let mut normalized=settings.clone();
 normalize_fixed(&mut normalized);
 let settings=&normalized;
 descriptions(version).filter_map(|d| {
  let raw=settings.get(d.key)?;
  let value=match d.kind {
   Color=>format!("#{:06x}", raw.parse::<i32>().ok()? & 0xffffff),
   DeletePolicy=>match raw.parse::<i32>().ok()?{0=>"NEVER",2=>"DELETE",3=>"MARK_AS_READ",_=>return None}.to_owned(),
   Choice(choices) if is_integer_resource(d.key)=>{
    let canonical=raw.parse::<i32>().ok()?.to_string();
    // The legacy pseudo-enum returns null for an unmapped integer; its
    // serializer writes an empty value element rather than dropping the key.
    choices.iter().find(|wire| **wire==canonical).copied().unwrap_or("").to_owned()
   },
   _=>parse(d,raw)?,
  }; Some((d.key.to_owned(),value))
 }).collect()
}
/// Upgrade one interval. The caller interleaves combined account/folder/server upgrades.
/// `path_prefix` is decoded from incoming server extras by the server owner; no URI,
/// credential, or platform serializer is accessed here.
pub fn upgrade(from:i32,to:i32,settings:&SettingsMap,path_prefix:Option<&str>)->SettingsMap {
 let mut result=settings.clone();
 for version in from.saturating_add(1)..=to {
  match version {
   53=>for key in ["archiveFolderName","autoExpandFolderName","draftsFolderName","sentFolderName","spamFolderName","trashFolderName"] {if result.get(key).is_some_and(|v|v=="-NONE-"){result.remove(key);}},
   54=>for key in ["archiveFolderSelection","draftsFolderSelection","sentFolderSelection","spamFolderSelection","trashFolderSelection"] {result.insert(key.into(),"MANUAL".into());},
   74=>if result.get("idleRefreshMinutes").is_some_and(|v|v=="1") {result.insert("idleRefreshMinutes".into(),"2".into());},
   80=>if let (Some(enabled),Some(color))=(result.get("led"),result.get("ledColor").and_then(|v|v.parse::<i32>().ok())) {
    let color=color & 0xffffff;
    let account=result.get("chipColor").and_then(|v|v.parse::<i32>().ok()).unwrap_or(0) & 0xffffff;
    let light=if enabled!="true" {"Disabled"} else if color==account {"AccountColor"} else {match color {0xffffff=>"White",0xff0000=>"Red",0x00ff00=>"Green",0x0000ff=>"Blue",0xffff00=>"Yellow",0x00ffff=>"Cyan",0xff00ff=>"Magenta",_=>"SystemDefaultColor"}};
    result.insert("notificationLight".into(),light.into());
   },
   81=>{let enabled=["useCompression.WIFI","useCompression.MOBILE","useCompression.OTHER"].iter().all(|k|result.get(*k).is_some_and(|v|v=="true"));result.insert("useCompression".into(),enabled.to_string());},
   91=>{if let Some(value)=result.get("sendClientId").cloned(){result.insert("sendClientInfo".into(),value);}else{result.remove("sendClientInfo");}},
   106=>{result.insert("folderPathDelimiter".into(),path_prefix.filter(|v|!v.trim().is_empty()).unwrap_or("/").into());},
   107=>if result.get("automaticCheckIntervalMinutes").map_or(true,|v|v=="60") {result.insert("automaticCheckIntervalMinutes".into(),"15".into());},
   112=>if result.remove("messageFormatAuto").is_some_and(|v|v=="true") {result.insert("messageFormat".into(),"AUTO".into());},
   _=>{}
  }
  // Only newly introduced keys gain defaults. Changed defaults never overwrite users.
  for d in descriptions(version).filter(|d|d.introduced==version) {
   // The Kotlin v91 upgrader inserts an explicit null when the old field is
   // absent. This string-only map represents that null by absence, and must
   // not replace it with the newly introduced field's default.
   if version==91 && d.key=="sendClientInfo" && !result.contains_key("sendClientId") {continue;}
   if let Some(default)=d.default {result.entry(d.key.into()).or_insert_with(||default.into());}
  }
  for d in DESCRIPTIONS.iter().filter(|d|d.removed==Some(version)) {result.remove(d.key);}
 }
 result
}
/// Product policy at the final import/export boundary, not during historical upgrades.
pub fn normalize_fixed(settings:&mut SettingsMap) {
 for (key,value) in [
  ("displayCount","0"),("maximumPolledMessageAge","-1"),("maximumAutoDownloadMessageSize","131072"),
  ("idleRefreshMinutes","24"),("deletePolicy","2"),("markMessageAsReadOnDelete","true"),
  ("messageFormat","HTML"),("messageReadReceipt","false"),("defaultQuotedTextShown","true"),
  ("quotePrefix",">"),("replyAfterQuote","false"),("stripSignature","true"),("alwaysShowCcBcc","false"),
  ("notifyContactsMailOnly","false"),("ignoreChatMessages","false"),("notifyMailCheck","false"),
  ("markMessageAsReadOnView","true"),
 ] {settings.insert(key.into(),value.into());}
}
