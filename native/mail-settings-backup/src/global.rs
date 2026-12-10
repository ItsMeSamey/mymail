//! General settings backup schema (versions 1–119). Pure import/export projection.
//! Wire names intentionally retain historical application identifiers.
use crate::model::SettingsMap;
#[derive(Clone, Copy, Debug)]
pub enum Kind { Boolean, Integer(i32,i32), Choice(&'static str), Font, WebFont, Theme, SubTheme, Color, Language, Time, Text, ActionOrder, StorageLimit }
#[derive(Clone, Copy, Debug)]
pub struct Description { pub key: &'static str, pub since: i32, pub removed: Option<i32>, pub default: &'static str, pub kind: Kind }
impl Description {
 /// The default belonging to the schema active at a supported version.
 pub fn default_at(self, version:i32)->&'static str {
  match self.key {
   "animations" if version<111=>"true",
   "backgroundOperations" if version<83=>"WHEN_CHECKED_AUTO_SYNC",
   "theme" if version<58=>"LIGHT",
   "messageViewTheme" if version<24=>"LIGHT",
   "registeredNameColor" if version<79=>"-16777073",
   "useBackgroundAsUnreadIndicator" if version<59=>"true",
   "notificationQuickDelete" if version<67=>"NEVER",
   _=>self.default,
  }
 }
}
macro_rules! d { ($k:literal,$v:literal,$default:literal,$kind:expr) => { Description {key:$k,since:$v,removed:None,default:$default,kind:$kind} }; }
use Kind::*;
pub const DESCRIPTIONS: &[Description] = &[
 d!("animations",1,"FOLLOW_SYSTEM",Choice("ON|OFF|FOLLOW_SYSTEM")),
 d!("backgroundOperations",1,"ALWAYS",Choice("ALWAYS|NEVER|WHEN_CHECKED_AUTO_SYNC")),
 d!("changeRegisteredNameColor",1,"true",Boolean),
 d!("confirmDelete",1,"false",Boolean), d!("confirmDeleteStarred",2,"false",Boolean), d!("confirmSpam",1,"false",Boolean), d!("confirmMarkAllRead",44,"true",Boolean),
 d!("enableDebugLogging",1,"false",Boolean), d!("enableSyncDebugLogging",103,"false",Boolean), d!("enableSensitiveLogging",1,"false",Boolean),
 d!("fontSizeMessageComposeInput",5,"-1",Font), d!("fontSizeMessageListDate",1,"-1",Font), d!("fontSizeMessageListPreview",1,"-1",Font), d!("fontSizeMessageListSender",1,"-1",Font), d!("fontSizeMessageListSubject",1,"-1",Font),
 d!("fontSizeMessageViewAdditionalHeaders",1,"-1",Font), d!("fontSizeMessageViewCC",1,"-1",Font), d!("fontSizeMessageViewDate",1,"-1",Font), d!("fontSizeMessageViewSender",1,"-1",Font), d!("fontSizeMessageViewSubject",1,"-1",Font), d!("fontSizeMessageViewTime",1,"-1",Font), d!("fontSizeMessageViewTo",1,"-1",Font),
 Description{key:"fontSizeMessageViewContent",since:1,removed:Some(31),default:"3",kind:WebFont},
 Description{key:"hideSpecialAccounts",since:1,removed:Some(69),default:"false",kind:Boolean},
 Description{key:"messageViewReturnToList",since:1,removed:Some(89),default:"false",kind:Boolean},
 Description{key:"messageViewShowNext",since:1,removed:Some(89),default:"false",kind:Boolean},
 Description{key:"hideHostnameWhenConnecting",since:49,removed:Some(56),default:"false",kind:Boolean},
 d!("language",1,"",Language), d!("messageListPreviewLines",1,"2",Integer(0,6)), d!("messageListStars",1,"true",Boolean), d!("messageViewFixedWidthFont",1,"false",Boolean),
 d!("quietTimeEnabled",1,"false",Boolean), d!("quietTimeEnds",1,"7:00",Time), d!("quietTimeStarts",1,"21:00",Time), d!("registeredNameColor",1,"-15690763",Color),
 d!("showContactName",1,"false",Boolean), d!("showCorrespondentNames",1,"true",Boolean), d!("showUnifiedInbox",69,"true",Boolean), d!("isShowAccountSelector",102,"true",Boolean),
 d!("sortTypeEnum",10,"SORT_DATE",Choice("SORT_DATE|SORT_ARRIVAL|SORT_SUBJECT|SORT_SENDER|SORT_UNREAD|SORT_FLAGGED|SORT_ATTACHMENT")), d!("sortAscending",10,"false",Boolean),
 d!("theme",1,"FOLLOW_SYSTEM",Theme), d!("messageViewTheme",16,"USE_GLOBAL",SubTheme), d!("useVolumeKeysForNavigation",1,"false",Boolean), d!("useBackgroundAsUnreadIndicator",19,"false",Boolean), d!("threadedView",20,"true",Boolean),
 d!("splitViewMode",23,"NEVER",Choice("ALWAYS|NEVER|WHEN_IN_LANDSCAPE|WHEN_UNFOLDED")), d!("messageComposeTheme",24,"USE_GLOBAL",SubTheme), d!("fixedMessageViewTheme",24,"true",Boolean),
 d!("showContactPicture",25,"true",Boolean), d!("autofitWidth",28,"true",Boolean), d!("colorizeMissingContactPictures",29,"true",Boolean),
 d!("messageViewDeleteActionVisible",30,"true",Boolean), d!("messageViewArchiveActionVisible",30,"false",Boolean), d!("messageViewMoveActionVisible",30,"false",Boolean), d!("messageViewCopyActionVisible",30,"false",Boolean), d!("messageViewSpamActionVisible",30,"false",Boolean),
 d!("fontSizeMessageViewContentPercent",31,"100",Integer(40,250)), d!("client_id_preset_key",114,"thunderbird_mobile",Text), d!("hideUserAgent",32,"false",Boolean), d!("hideTimeZone",32,"false",Boolean),
 d!("lockScreenNotificationVisibility",37,"MESSAGE_COUNT",Choice("EVERYTHING|SENDERS|MESSAGE_COUNT|APP_NAME|NOTHING")), d!("confirmDeleteFromNotification",38,"true",Boolean), d!("messageListSenderAboveSubject",38,"false",Boolean),
 d!("notificationQuickDelete",38,"ALWAYS",Choice("ALWAYS|FOR_SINGLE_MSG|NEVER")), d!("notificationDuringQuietTimeEnabled",39,"true",Boolean), d!("confirmDiscardMessage",40,"true",Boolean),
 d!("pgpInlineDialogCounter",43,"0",Integer(0,i32::MAX)), d!("pgpSignOnlyDialogCounter",45,"0",Integer(0,i32::MAX)), d!("fontSizeMessageViewBCC",48,"-1",Font), d!("showRecentChanges",73,"true",Boolean), d!("showStarredCount",75,"true",Boolean),
 d!("swipeRightAction",83,"ToggleSelection",Choice("None|ToggleSelection|ToggleRead|ToggleStar|Archive|ArchiveDisabled|ArchiveSetupArchiveFolder|Delete|Spam|Move")),
 d!("swipeLeftAction",83,"ToggleRead",Choice("None|ToggleSelection|ToggleRead|ToggleStar|Archive|ArchiveDisabled|ArchiveSetupArchiveFolder|Delete|Spam|Move")),
 d!("showComposeButtonOnMessageList",85,"true",Boolean), d!("messageListDensity",86,"Default",Choice("Compact|Default|Relaxed")), d!("fontSizeMessageViewAccountName",87,"-1",Font),
 d!("messageViewPostDeleteAction",89,"ReturnToMessageList",Choice("ReturnToMessageList|ShowPreviousMessage|ShowNextMessage")), d!("messageViewPostMarkAsUnreadAction",90,"ReturnToMessageList",Choice("StayOnCurrentMessage|ReturnToMessageList")),
 d!("shouldShowSetupArchiveFolderDialog",105,"true",Boolean), d!("drawerExpandAllFolder",108,"false",Boolean), d!("messageViewBodyContentType",109,"TEXT_HTML",Choice("TEXT_HTML|TEXT_PLAIN")), d!("messageListDateTimeFormat",110,"Contextual",Choice("Contextual|Full|ISO")),
 d!("incognitoKeyboard",116,"false",Boolean), d!("messageActionsOrder",116,"reply,mark_as_read,delete,star,archive,spam",ActionOrder), d!("messageActionsCutoff",116,"3",Integer(0,3)),
 d!("readerReplyForwardMode",118,"Menu",Choice("Menu|TapPrimaryHoldAlternate")), d!("renderedMessageCacheSizeMiB",119,"512",StorageLimit),
];
pub fn descriptions() -> &'static [Description] { DESCRIPTIONS }
const FONTS: &[(&str,&str)] = &[("tiniest","10"),("tiny","12"),("smaller","14"),("small","16"),("medium","18"),("large","20"),("larger","22")];
const WEB_FONTS: &[(&str,&str)] = &[("smallest","1"),("smaller","2"),("normal","3"),("larger","4"),("largest","5")];
fn parse(kind: Kind, value: &str, pretty: bool) -> Option<String> {
 let valid = match kind {
  Boolean => matches!(value,"true"|"false"),
  Integer(min,max) => return value.parse::<i32>().ok().filter(|n| (min..=max).contains(n)).map(|n|n.to_string()),
  Choice(choices) => choices.split('|').any(|x|x==value),
  Font|WebFont => { let table=if matches!(kind,Font){FONTS}else{WEB_FONTS}; let canonical = if pretty {value.to_owned()} else {value.parse::<i32>().ok()?.to_string()}; return table.iter().find(|(p,n)|if pretty {*p==canonical}else{*n==canonical}).map(|(_,n)|n.to_string()); },
  Theme|SubTheme => { let result=if pretty { match value {"light"=>"LIGHT","dark"=>"DARK","follow_system" if matches!(kind,Theme)=>"FOLLOW_SYSTEM","use_global" if matches!(kind,SubTheme)=>"USE_GLOBAL",_=>return None} } else {value}; return match result {"LIGHT"|"DARK"=>Some(result.into()),"FOLLOW_SYSTEM" if matches!(kind,Theme)=>Some(result.into()),"USE_GLOBAL" if matches!(kind,SubTheme)=>Some(result.into()),_=>None}; },
  Color => { return if pretty {value.get(1..).filter(|_|value.len()==7).and_then(|v|u32::from_str_radix(v,16).ok()).map(|n|((n|0xff000000) as i32).to_string())} else {value.parse::<i32>().ok().map(|n|n.to_string())}; },
  Language => return Some(String::new()),
  Time => { let mut parts=value.split(':'); let part=|v:&str,prefix:u8| !v.is_empty() && v.as_bytes().last().is_some_and(u8::is_ascii_digit) && v.as_bytes()[..v.len()-1].iter().all(|c| (b'0'..=prefix).contains(c)); matches!((parts.next(),parts.next(),parts.next()),(Some(h),Some(m),None) if part(h,b'2') && part(m,b'5')) },
  Text => true,
  ActionOrder => {let mut seen=std::collections::BTreeSet::new(); let tokens:Vec<_>=value.split(',').map(|v|v.trim_matches(|c:char| c <= '\u{20}')).collect(); if !tokens.iter().all(|v|["reply","mark_as_read","delete","star","archive","spam"].contains(v)&&seen.insert(*v)){return None;} return Some(tokens.join(","));},
  StorageLimit => return value.parse::<i32>().ok().filter(|n|[0,64,128,256,512,1024,2048,4096].contains(n)).map(|n|n.to_string()),
 };
 valid.then(||value.to_owned())
}
/// Reports keys only, never values that may contain private data.
pub struct ValidatedGlobal { pub settings: SettingsMap, pub rejected: Vec<String> }
const OPTIONAL: &[&str] = &["renderedMessageCacheSizeMiB","incognitoKeyboard","messageActionsOrder","messageActionsCutoff","messageViewPostMarkAsUnreadAction","readerReplyForwardMode","splitViewMode","threadedView"];
pub fn validate_and_upgrade(version:i32, imported:&SettingsMap, is_debug_build:bool)->ValidatedGlobal {
 if version<1 {return ValidatedGlobal {settings:SettingsMap::new(),rejected:vec!["$contentVersion".into()]};}
 let mut settings=SettingsMap::new(); let mut rejected=Vec::new();
 for d in DESCRIPTIONS {
  if d.since>version || d.removed.is_some_and(|v|v<=version){continue;}
  if let Some(raw)=imported.get(d.key) {
   let kind=if d.key=="animations" && version<111 {Boolean} else if d.key=="messageViewTheme" && version<24 {Theme}else{d.kind};
   let parsed=if ((d.key=="theme" && version<58)||(d.key=="messageViewTheme" && version<24)) && raw=="follow_system" {None}else{parse(kind,raw,true)};
   if let Some(value)=parsed {settings.insert(d.key.into(),value);} else {rejected.push(d.key.into());}
  }
 }
 let original=settings.clone();
 for to_version in version.saturating_add(1)..=119 {
  match to_version {
   24=>{if let Some(v)=settings.get("messageViewTheme").cloned(){if settings.get("theme")==Some(&v){settings.insert("messageViewTheme".into(),"USE_GLOBAL".into());}}},
   31=>{if let Some(v)=settings.get("fontSizeMessageViewContent"){let n=match v.as_str(){"1"=>"40","2"=>"75","4"=>"175","5"=>"250",_=>"100"};settings.insert("fontSizeMessageViewContentPercent".into(),n.into());}},
   58=>{if settings.get("theme").is_some_and(|v|v=="LIGHT"){settings.insert("theme".into(),"FOLLOW_SYSTEM".into());}},
   79=>{if settings.get("registeredNameColor").is_some_and(|v|v=="-16777073"){settings.insert("registeredNameColor".into(),"-15690763".into());}},
   89=>{let value=if settings.get("messageViewReturnToList").is_some_and(|v|v=="true"){"ReturnToMessageList"}else if settings.get("messageViewShowNext").is_some_and(|v|v=="true"){"ShowNextMessage"}else{"ShowPreviousMessage"};settings.insert("messageViewPostDeleteAction".into(),value.into());},
   111=>{if let Some(v)=settings.get("animations").cloned(){settings.insert("animations".into(),if v=="true"{"ON"}else{"OFF"}.into());}},
   _=>{}
  }
  for d in DESCRIPTIONS {if d.since==to_version {settings.entry(d.key.into()).or_insert_with(|| { d.default_at(to_version).into() });} if d.removed==Some(to_version){settings.remove(d.key);} }
 }
 if version<119 {for key in OPTIONAL {if !original.contains_key(*key){settings.remove(*key);}} if version<31&&!original.contains_key("fontSizeMessageViewContent"){settings.remove("fontSizeMessageViewContentPercent");}}
 settings=settings.into_iter().map(|(k,v)|(storage_key(&k).to_owned(),v)).collect();
 normalize_fixed(&mut settings,is_debug_build);
 ValidatedGlobal{settings,rejected}
}
pub fn storage_key(key:&str)->&str {match key {"threadedView"=>"isThreadedViewEnabled","useBackgroundAsUnreadIndicator"=>"isUseBackgroundAsUnreadIndicator","messageViewPostMarkAsUnreadAction"=>"messageViewPostMarkAsReadAction",_=>key}}

/// Policy values apply at the storage boundary, including imports that omit them.
pub fn normalize_fixed(values:&mut SettingsMap,is_debug_build:bool) {
 for &(key,value) in FIXED { values.insert(key.into(),value.into()); }
 if !is_debug_build { for key in ["enableDebugLogging","enableSyncDebugLogging"] {values.insert(key.into(),"false".into());} }
}
const FIXED: &[(&str,&str)] = &[
 ("language",""),("fixedMessageViewTheme","true"),("messageViewTheme","USE_GLOBAL"),("messageComposeTheme","USE_GLOBAL"),
 ("animations","FOLLOW_SYSTEM"),("messageListDensity","Compact"),("isUseBackgroundAsUnreadIndicator","true"),("showUnifiedInbox","true"),
 ("showComposeButtonOnMessageList","true"),("showStarredCount","true"),("messageListStars","true"),("colorizeMissingContactPictures","true"),
 ("messageViewDeleteActionVisible","true"),("messageViewArchiveActionVisible","false"),("messageViewMoveActionVisible","false"),("messageViewCopyActionVisible","false"),("messageViewSpamActionVisible","false"),
 ("messageViewFixedWidthFont","false"),("messageViewBodyContentType","TEXT_HTML"),("changeRegisteredNameColor","false"),("backgroundOperations","ALWAYS"),("useVolumeKeysForNavigation","false"),
 ("quietTimeEnabled","false"),("notificationDuringQuietTimeEnabled","true"),("isSummaryDeleteActionEnabled","true"),("showContactPictureInNotification","true"),("lockScreenNotificationVisibility","MESSAGE_COUNT"),("enableSensitiveLogging","false"),
];
/// Whitelisting excludes connection credentials and unknown application state.
/// Absent active entries use schema defaults, matching the historical exporter.
/// Invalid stored entries are omitted rather than silently replaced.
pub fn export(storage:&SettingsMap,is_debug_build:bool)->SettingsMap {
 let mut normalized=storage.clone(); normalize_fixed(&mut normalized,is_debug_build);
 let mut output=SettingsMap::new();
 for d in DESCRIPTIONS.iter().filter(|d|d.removed.is_none()) {
  let value=if let Some(raw)=normalized.get(storage_key(d.key)) {
   let Some(value)=parse(d.kind,raw,false) else {continue;}; value
  } else {d.default.to_owned()};
  let pretty=match d.kind {
   Theme|SubTheme => value.to_lowercase(),
   Font|WebFont => {let table=if matches!(d.kind,Font){FONTS}else{WEB_FONTS};table.iter().find(|(_,n)|*n==value).map(|(p,_)|(*p).to_owned()).unwrap_or_default()},
   Color => format!("#{:06x}",value.parse::<i32>().unwrap_or(0) & 0xffffff),
   Language=>"default".into(),
   _=>value,
  };
  output.insert(d.key.into(),pretty);
 }
 output
}
