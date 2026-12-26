//! Local provider-identity receipt ownership. These are plain, unexported
//! app records; no credentials, token parser, key, UI/peer deserialization,
//! or authority to open a sync channel. The provider-specific adapter MUST
//! independently verify identity, issuer, audience/client and consent using
//! a legitimate local grant. This slot only validates shape and exact
//! current worker ownership. No such adapter is enabled today.
use std::num::NonZeroU64;

const CHANGED:&str="Provider identity owner changed";
const INVALID:&str="Unverified provider identity";
fn opaque(s:&str,max:usize)->bool{
    !s.is_empty()&&s.len()<=max&&!s.chars().any(char::is_control)
}
#[derive(Clone,Eq,PartialEq)]
pub(super) struct Mailbox{host:String,user:String}
impl Mailbox{
    pub(super) fn new(host:&str,user:&str)->Option<Self>{
        if !opaque(host,512)||host!=host.trim().to_ascii_lowercase()||
            !opaque(user,512)||user!=user.trim(){return None;}
        Some(Self{host:host.into(),user:user.into()})
    }
}
#[derive(Clone,Copy,Eq,PartialEq)]
pub(super) enum Provider{Google,MicrosoftPublicCloud}
/// Nonsecret approved local registration label and revision, never raw
/// client credentials or a profile selected/inferred from a peer or email.
#[derive(Clone,Eq,PartialEq)]
pub(super) struct Profile{provider:Provider,id:String,revision:NonZeroU64}
impl Profile{
    pub(super) fn new(provider:Provider,id:&str,revision:NonZeroU64)->Option<Self>{
        if !opaque(id,128)||!id.bytes().all(|v|v.is_ascii_alphanumeric()||b"-_.".contains(&v)){
            return None;
        }
        Some(Self{provider,id:id.into(),revision})
    }
}
/// Input from the *trusted local provider verifier*, not signed/verified by
/// this data type. Never construct from UI fields, a peer hint, email alone,
/// an unverified token decode, or a bare access/refresh token.
pub(super) enum VerifiedFields{
    Google{issuer:String,subject:String,mailbox:Mailbox,profile:Profile,consent:NonZeroU64},
    Microsoft{issuer:String,tenant:String,object:String,mailbox:Mailbox,profile:Profile,consent:NonZeroU64},
}
#[derive(Eq,PartialEq)]
enum Principal{Google(String),Microsoft{tenant:String,object:String}}
fn uuid(s:&str)->bool{
    let blocks=s.split('-').collect::<Vec<_>>();
    blocks.len()==5&&blocks.iter().zip([8,4,4,4,12]).all(|(b,n)|b.len()==n&&
        b.bytes().all(|v|v.is_ascii_digit()||(b'a'..=b'f').contains(&v)))&&s.bytes().any(|v|v!=b'0'&&v!=b'-')
}
impl VerifiedFields{
    fn extract(self)->Result<(Principal,Mailbox,Profile,NonZeroU64),&'static str>{
        match self{
            Self::Google{issuer,subject,mailbox,profile,consent}=>{
                // Both documented Google issuer spellings normalize to the
                // same provider, but subject remains exact/case-sensitive.
                if profile.provider!=Provider::Google||!matches!(issuer.as_str(),"https://accounts.google.com"|"accounts.google.com")||
                    !opaque(&subject,255)||!subject.bytes().all(|v|v.is_ascii_alphanumeric()||b"-_.".contains(&v)){
                    return Err(INVALID);
                }
                Ok((Principal::Google(subject),mailbox,profile,consent))
            }
            Self::Microsoft{issuer,tenant,object,mailbox,profile,consent}=>{
                // This first shape is Microsoft public-cloud v2 ONLY.
                // A different issuer/profile must not silently fall back.
                if profile.provider!=Provider::MicrosoftPublicCloud||!uuid(&tenant)||!uuid(&object)||
                    issuer!=format!("https://login.microsoftonline.com/{tenant}/v2.0"){
                    return Err(INVALID);
                }
                Ok((Principal::Microsoft{tenant,object},mailbox,profile,consent))
            }
        }
    }
}
#[derive(Clone,Eq,PartialEq)]
struct Binding{generation:NonZeroU64,mailbox:Mailbox,profile:Profile}
/// One exact in-flight verification request, not an approval/session grant.
/// Consumed at admission; no serde/Debug or public constructor.
pub(super) struct Ticket(Binding);
pub(super) struct Receipt{binding:Binding,principal:Principal,consent:NonZeroU64}
impl Receipt{
    // Compare provider-confirmed stable identity only, not mailbox aliases
    // or device-local client/consent revisions. This exposes no raw subject.
    pub(super) fn same_principal(&self,other:&Self)->bool{self.principal==other.principal}
}
pub(super) struct Slot{
    generation:Option<NonZeroU64>,
    pending:Option<Binding>,
    receipt:Option<Receipt>,
}
impl Default for Slot{
    fn default()->Self{Self{generation:NonZeroU64::new(1),pending:None,receipt:None}}
}
impl Slot{
    pub(super) fn retire(&mut self){
        self.pending=None;self.receipt=None;
        // Never wrap or reuse a retired generation, including A->B->A.
        self.generation=self.generation.and_then(|n|n.get().checked_add(1)).and_then(NonZeroU64::new);
    }
    pub(super) fn capture(&mut self,mailbox:Mailbox,profile:Profile)->Result<Ticket,&'static str>{
        // New local probe supersedes any old approval/ticket. No persistence
        // or provider call here, only an exact volatile worker binding.
        self.retire();
        let binding=Binding{generation:self.generation.ok_or(CHANGED)?,mailbox,profile};
        self.pending=Some(binding.clone());Ok(Ticket(binding))
    }
    pub(super) fn admit(&mut self,ticket:Ticket,current:&Mailbox,profile:&Profile,verified:VerifiedFields)->Result<(),&'static str>{
        let b=ticket.0;
        if self.pending.as_ref()!=Some(&b)||self.generation!=Some(b.generation){
            // Late response must not retire a newer still-current ticket.
            return Err(CHANGED);
        }
        // Consume exactly once; even a matching invalid response cannot be
        // retried with substituted fields under this ticket.
        self.pending=None;
        if &b.mailbox!=current||&b.profile!=profile{return Err(CHANGED);}
        let (principal,mailbox,observed_profile,consent)=verified.extract()?;
        if mailbox!=b.mailbox||observed_profile!=b.profile{return Err(CHANGED);}
        self.receipt=Some(Receipt{binding:b,principal,consent});Ok(())
    }
    pub(super) fn current(&self,mailbox:&Mailbox,profile:&Profile,consent:NonZeroU64)->Option<&Receipt>{
        let r=self.receipt.as_ref()?;
        (self.pending.is_none()&&self.generation==Some(r.binding.generation)&&
            &r.binding.mailbox==mailbox&&&r.binding.profile==profile&&r.consent==consent).then_some(r)
    }
}
// Existing real dispatch account transitions. Normal list, refresh, star,
// attachments, waiting OAuth poll and read-only Central discovery do not
// invalidate a still-current provider receipt. Completed OAuth poll retires
// explicitly in Client before finishing its new authorization.
pub(super) fn retires_account(action:Option<&str>)->bool{
    matches!(action,Some("cache"|"logout"|"forget-cache"|"connect"|"maildir"|"restore"|"oauth"|"resume"))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn rev(n:u64)->NonZeroU64{NonZeroU64::new(n).unwrap()}
    fn mailbox(user:&str)->Mailbox{Mailbox::new("mail.example.invalid",user).unwrap()}
    fn google()->Profile{Profile::new(Provider::Google,"registered-synthetic-google",rev(1)).unwrap()}
    fn google_fields(mailbox:Mailbox,profile:Profile,subject:&str)->VerifiedFields{
        VerifiedFields::Google{issuer:"https://accounts.google.com".into(),subject:subject.into(),mailbox,profile,consent:rev(7)}
    }
    #[test]
    fn stable_provider_identity_slot_rejects_aba_and_substituted_claims(){
        let mut slot=Slot::default();let a=mailbox("a@example.invalid");let b=mailbox("b@example.invalid");let profile=google();
        let old=slot.capture(a.clone(),profile.clone()).unwrap();
        slot.retire();let _b=slot.capture(b.clone(),profile.clone()).unwrap();
        slot.retire();let fresh=slot.capture(a.clone(),profile.clone()).unwrap();
        assert!(slot.admit(old,&a,&profile,google_fields(a.clone(),profile.clone(),"subject1")).is_err());
        assert!(slot.admit(fresh,&a,&profile,google_fields(a.clone(),profile.clone(),"subject1")).is_ok());
        assert!(slot.current(&a,&profile,rev(7)).is_some());
        assert!(slot.current(&a,&profile,rev(8)).is_none());
        assert!(slot.current(&b,&profile,rev(7)).is_none());
        let wrong=slot.capture(a.clone(),profile.clone()).unwrap();
        assert!(slot.admit(wrong,&a,&profile,google_fields(b.clone(),profile.clone(),"subject1")).is_err());
        assert!(slot.current(&a,&profile,rev(7)).is_none());
        let email=slot.capture(a.clone(),profile.clone()).unwrap();
        assert!(slot.admit(email,&a,&profile,google_fields(a.clone(),profile.clone(),"a@example.invalid")).is_err());
        let bad_issuer=slot.capture(a.clone(),profile.clone()).unwrap();
        let bad=VerifiedFields::Google{issuer:"https://example.invalid".into(),subject:"subject1".into(),mailbox:a.clone(),profile:profile.clone(),consent:rev(7)};
        assert!(slot.admit(bad_issuer,&a,&profile,bad).is_err());
        let t=slot.capture(a.clone(),profile.clone()).unwrap();
        assert!(slot.admit(t,&a,&profile,google_fields(a.clone(),profile.clone(),"subject1")).is_ok());
        let another=Profile::new(Provider::Google,"registered-synthetic-google",rev(2)).unwrap();
        assert!(slot.current(&a,&another,rev(7)).is_none());
        slot.retire();assert!(slot.current(&a,&profile,rev(7)).is_none());
        slot.generation=NonZeroU64::new(u64::MAX);
        assert!(slot.capture(a,profile).is_err());assert!(slot.generation.is_none());
    }
    #[test]
    fn verified_fields_keep_provider_stable_subjects_distinct(){
        let a=mailbox("a@example.invalid");let b=mailbox("b@example.invalid");
        let google=google();
        let mut first=Slot::default();let t=first.capture(a.clone(),google.clone()).unwrap();
        first.admit(t,&a,&google,google_fields(a.clone(),google.clone(),"subject1")).unwrap();
        let mut second=Slot::default();let t=second.capture(b.clone(),google.clone()).unwrap();
        second.admit(t,&b,&google,google_fields(b.clone(),google.clone(),"subject1")).unwrap();
        assert!(first.current(&a,&google,rev(7)).unwrap().same_principal(second.current(&b,&google,rev(7)).unwrap()));
        let ms=Profile::new(Provider::MicrosoftPublicCloud,"registered-synthetic-ms",rev(2)).unwrap();
        let tenant="12345678-1234-1234-1234-123456789abc";
        let object="87654321-4321-4321-4321-cba987654321";
        let t=second.capture(b.clone(),ms.clone()).unwrap();
        let claims=VerifiedFields::Microsoft{issuer:format!("https://login.microsoftonline.com/{tenant}/v2.0"),
            tenant:tenant.into(),object:object.into(),mailbox:b.clone(),profile:ms.clone(),consent:rev(3)};
        second.admit(t,&b,&ms,claims).unwrap();
        assert!(!first.current(&a,&google,rev(7)).unwrap().same_principal(second.current(&b,&ms,rev(3)).unwrap()));
        let wrong=second.capture(b.clone(),ms.clone()).unwrap();
        let claims=VerifiedFields::Microsoft{issuer:"https://login.microsoftonline.com/common/v2.0".into(),
            tenant:tenant.into(),object:object.into(),mailbox:b.clone(),profile:ms.clone(),consent:rev(3)};
        assert!(second.admit(wrong,&b,&ms,claims).is_err());
        for action in ["cache","logout","forget-cache","connect","maildir","restore","oauth","resume"]{
            assert!(retires_account(Some(action)));
        }
        for action in ["refresh","read","star","attachment","oauth-poll","oauth-cancel","centeral-discover"]{
            assert!(!retires_account(Some(action)));
        }
    }
}
