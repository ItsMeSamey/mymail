//! Small independent MySync desktop IPC client for Linux/Unix.
//! Uses documented 4-byte framing and current-user local endpoint only.
//! Never follows replacement endpoints or emits endpoint capability in replies.
mod preferences;
use crate::credential_portability::sync::{self, Snapshot};
use crate::centeral_peer_admission::{admit_own_device,ProviderOwner,Device,Session,SessionPeer,Target,Purpose,APP_ID};
use serde_json::{json,Value};
use std::{env,fs::{File,OpenOptions},io::{Read,Write},net::{Ipv4Addr,SocketAddr,TcpStream},
    os::{fd::{AsRawFd,FromRawFd},unix::fs::{MetadataExt,OpenOptionsExt}},
    path::{Path,PathBuf},sync::atomic::{AtomicU64,Ordering},time::{Duration,Instant}};

const MAX_ENDPOINT:usize=4096;
const MAX_RESPONSE:usize=256*1024;
const TIMEOUT:Duration=Duration::from_secs(3);
static NEXT_GENERATION:AtomicU64=AtomicU64::new(1);
const BAD:&str="MySync returned an invalid connection receipt";
const UNAVAILABLE:&str="MySync is unavailable";
const CHANGED:&str="MySync account or provider changed. Review the connection again.";
const DENIED:&str="MySync did not authorize this operation";

fn account(value:&str)->bool{
    value.len()==64 && value.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b))
}
fn opaque(value:&str,max:usize)->bool{
    !value.is_empty()&&value.len()<=max&&!value.chars().any(char::is_control)
}
fn endpoint_path()->Option<PathBuf>{
    let base=[env::var_os("XDG_RUNTIME_DIR"),env::var_os("XDG_CONFIG_HOME")]
        .into_iter().flatten().map(PathBuf::from).find(|p|p.is_absolute())
        .or_else(||env::var_os("HOME").map(PathBuf::from).filter(|p|p.is_absolute()).map(|p|p.join(".config")))?;
    Some(base.join("centeral").join("endpoint.json"))
}

// Deliberately no Debug/Clone or public token access.
struct Endpoint{port:u16,token:String}
impl Endpoint{
    fn parse(bytes:&[u8])->Result<Self,&'static str>{
        if bytes.is_empty()||bytes.len()>MAX_ENDPOINT{return Err(BAD);}
        let value:Value=serde_json::from_slice(bytes).map_err(|_|BAD)?;
        let object=value.as_object().filter(|o|o.len()==2).ok_or(BAD)?;
        let port=object.get("port").and_then(Value::as_u64).and_then(|v|u16::try_from(v).ok()).filter(|v|*v>0).ok_or(BAD)?;
        let token=object.get("token").and_then(Value::as_str)
            .filter(|v|v.len()==64&&v.bytes().all(|b|b.is_ascii_hexdigit())).ok_or(BAD)?;
        Ok(Self{port,token:token.to_owned()})
    }
    fn load(path:&Path)->Result<Self,&'static str>{
        if !path.is_absolute()||path.file_name().and_then(|v|v.to_str())!=Some("endpoint.json"){return Err(BAD);}
        let parent=path.parent().ok_or(BAD)?;
        let directory=OpenOptions::new().read(true).custom_flags(libc::O_DIRECTORY|libc::O_NOFOLLOW|libc::O_CLOEXEC)
            .open(parent).map_err(|_|UNAVAILABLE)?;
        let dir=directory.metadata().map_err(|_|UNAVAILABLE)?;
        let uid=unsafe{libc::geteuid()};
        if !dir.is_dir()||dir.uid()!=uid||dir.mode()&0o022!=0{return Err(DENIED);}
        // Anchor the fixed basename to the owned directory. O_NONBLOCK
        // excludes a FIFO race; fstat validates the opened file before read.
        let fd=unsafe{libc::openat(directory.as_raw_fd(),c"endpoint.json".as_ptr(),
            libc::O_RDONLY|libc::O_NOFOLLOW|libc::O_NONBLOCK|libc::O_CLOEXEC)};
        if fd<0{return Err(UNAVAILABLE);}
        let mut file=unsafe{File::from_raw_fd(fd)};
        let before=file.metadata().map_err(|_|UNAVAILABLE)?;
        if !before.is_file()||before.uid()!=uid||before.mode()&0o7777!=0o600||before.nlink()!=1||
            before.len()==0||before.len()>MAX_ENDPOINT as u64{return Err(DENIED);}
        let mut bytes=Vec::with_capacity(before.len() as usize);
        (&mut file).take(MAX_ENDPOINT as u64+1).read_to_end(&mut bytes).map_err(|_|UNAVAILABLE)?;
        let after=file.metadata().map_err(|_|UNAVAILABLE)?;
        if bytes.len() as u64!=before.len()||after.len()!=before.len()||after.mtime()!=before.mtime()||
            after.mtime_nsec()!=before.mtime_nsec()||after.ctime()!=before.ctime()||after.ctime_nsec()!=before.ctime_nsec()||
            after.uid()!=uid||after.mode()&0o7777!=0o600||after.nlink()!=1{return Err(CHANGED);}
        Self::parse(&bytes)
    }
    fn request(&self,read:ReadOperation<'_>)->Result<Value,&'static str>{
        self.request_json(read.json()?)
    }
    fn request_json(&self,request:Value)->Result<Value,&'static str>{
        let payload=serde_json::to_vec(&json!({"token":&self.token,"app_id":APP_ID,"request":request})).map_err(|_|BAD)?;
        if payload.len()>160*1024{return Err(BAD);}
        let address=SocketAddr::from((Ipv4Addr::LOCALHOST,self.port));
        let deadline=Instant::now()+TIMEOUT;
        let socket=TcpStream::connect_timeout(&address,remaining(deadline,Instant::now()).map_err(|_|UNAVAILABLE)?)
            .map_err(|_|UNAVAILABLE)?;
        let mut socket=DeadlineIo{inner:socket,deadline,now:Instant::now};
        write_frame(&mut socket,&payload).map_err(|_|UNAVAILABLE)?;
        let response=read_frame(&mut socket).map_err(|_|UNAVAILABLE)?;
        let value:Value=serde_json::from_slice(&response).map_err(|_|BAD)?;
        if value["result"]=="error"{
            return Err(match value["data"]["code"].as_str(){
                Some("account_changed"|"provider_changed")=>CHANGED,
                Some("permission_denied")=>DENIED,
                Some("not_found")=>UNAVAILABLE,
                _=>DENIED,
            });
        }
        Ok(value)
    }
}
#[derive(Clone,Copy)]
enum ReadOperation<'a>{Identity,Devices,AppDataDevices,Session(&'a str),Peer(&'a str)}
impl ReadOperation<'_>{
    fn json(self)->Result<Value,&'static str>{
        Ok(match self{
            Self::Identity=>json!({"operation":"get_identity"}),
            Self::Devices=>json!({"operation":"list_devices"}),
            Self::AppDataDevices=>json!({"operation":"list_app_data_devices"}),
            Self::Session(id)|Self::Peer(id) if opaque(id,1024)=>json!({
                "operation":if matches!(self,Self::Session(_)){"get_session"}else{"get_session_peer"},"session_id":id}),
            _=>return Err(BAD),
        })
    }
}
// One total monotonic deadline across connect, header, body and every
// partial read/write. A peer cannot extend it by drip-feeding bytes.
fn remaining(deadline:Instant,now:Instant)->std::io::Result<Duration>{
    deadline.checked_duration_since(now).filter(|d|!d.is_zero())
        .ok_or_else(||std::io::ErrorKind::TimedOut.into())
}
trait BudgetedIo:Read+Write{
    fn read_budget(&mut self,remaining:Duration)->std::io::Result<()>;
    fn write_budget(&mut self,remaining:Duration)->std::io::Result<()>;
}
impl BudgetedIo for TcpStream{
    fn read_budget(&mut self,remaining:Duration)->std::io::Result<()>{self.set_read_timeout(Some(remaining))}
    fn write_budget(&mut self,remaining:Duration)->std::io::Result<()>{self.set_write_timeout(Some(remaining))}
}
struct DeadlineIo<T,F>{inner:T,deadline:Instant,now:F}
impl<T:BudgetedIo,F:FnMut()->Instant> Read for DeadlineIo<T,F>{
    fn read(&mut self,bytes:&mut[u8])->std::io::Result<usize>{
        self.inner.read_budget(remaining(self.deadline,(self.now)())?)?;
        self.inner.read(bytes)
    }
}
impl<T:BudgetedIo,F:FnMut()->Instant> Write for DeadlineIo<T,F>{
    fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
        self.inner.write_budget(remaining(self.deadline,(self.now)())?)?;
        self.inner.write(bytes)
    }
    fn flush(&mut self)->std::io::Result<()>{
        self.inner.write_budget(remaining(self.deadline,(self.now)())?)?;
        self.inner.flush()
    }
}
fn write_frame(writer:&mut impl Write,bytes:&[u8])->std::io::Result<()>{
    let length=u32::try_from(bytes.len()).map_err(|_|std::io::ErrorKind::InvalidInput)?;
    if length==0||length as usize>MAX_RESPONSE{return Err(std::io::ErrorKind::InvalidInput.into());}
    writer.write_all(&length.to_be_bytes())?;
    writer.write_all(bytes)
}
fn read_frame(reader:&mut impl Read)->std::io::Result<Vec<u8>>{
    let mut head=[0;4];reader.read_exact(&mut head)?;
    let length=u32::from_be_bytes(head) as usize;
    if length==0||length>MAX_RESPONSE{return Err(std::io::ErrorKind::InvalidData.into());}
    let mut bytes=vec![0;length];reader.read_exact(&mut bytes)?;Ok(bytes)
}
fn data<'a>(value:&'a Value,result:&str)->Result<&'a Value,&'static str>{
    if value["result"]!=result{return Err(BAD);}
    value.get("data").ok_or(BAD)
}
fn string<'a>(value:&'a Value,key:&str,max:usize)->Result<&'a str,&'static str>{
    value[key].as_str().filter(|s|opaque(s,max)).ok_or(BAD)
}
fn boolean(value:&Value,key:&str)->Result<bool,&'static str>{value[key].as_bool().ok_or(BAD)}
fn identity(response:&Value)->Result<String,&'static str>{
    let value=data(response,"identity")?;
    let id=string(value,"public_key",64)?;
    if !account(id){return Err(BAD);}Ok(id.into())
}
fn devices(response:&Value)->Result<(Vec<Device>,Value),&'static str>{
    let rows=data(response,"devices")?.as_array().filter(|v|v.len()<=256).ok_or(BAD)?;
    let mut list=Vec::new();let mut safe=Vec::new();
    for row in rows{
        let id=string(row,"id",1024)?;
        let name=string(row,"name",256)?;
        let platform=string(row,"platform",128)?;
        let current=boolean(row,"current")?;let revoked=boolean(row,"revoked")?;
        if list.iter().any(|d:&Device|d.id==id)||(current&&revoked){return Err(BAD);}
        list.push(Device{id:id.into(),current,revoked});
        safe.push(json!({"id":id,"name":name,"platform":platform,"current":current,"revoked":revoked}));
    }
    if list.iter().filter(|v|v.current).count()!=1{return Err(BAD);}
    Ok((list,Value::Array(safe)))
}
fn session(response:&Value)->Result<Session,&'static str>{
    let v=data(response,"session")?;
    let target=match v["target"]["type"].as_str(){
        Some("device")=>Target::OwnDevice(string(&v["target"],"device_id",1024)?.into()),
        Some("account")=>Target::Account,
        Some("account_device")=>Target::ExternalAccountDevice,
        Some("group")=>Target::Group,
        _=>return Err(BAD),
    };
    Ok(Session{id:string(v,"id",1024)?.into(),owner_app:string(v,"owner_app",1024)?.into(),target,
        protocol:string(v,"protocol",1024)?.into(),reliable_stream:v["transport"]=="reliable_stream",open:v["status"]=="open"})
}
fn peer(response:&Value)->Result<SessionPeer,&'static str>{
    let v=data(response,"session_peer")?;
    let owner=string(v,"account_public_key",64)?;
    if !account(owner){return Err(BAD);}
    Ok(SessionPeer{session_id:string(v,"session_id",1024)?.into(),account_public_key:owner.into(),
        device_id:string(v,"device_id",1024)?.into(),initiated_by_local:boolean(v,"initiated_by_local")?})
}

fn requested_session(id:&str,state:&Session,peer:&SessionPeer)->bool{
    state.id==id&&peer.session_id==id
}
fn same_session_snapshot(first:&Session,first_peer:&SessionPeer,next:&Session,next_peer:&SessionPeer)->bool{
    first==next&&first_peer==next_peer
}

/// Retains the immutable Provider endpoint capability in this process only.
/// The local generation is an opaque app receipt, not the endpoint secret or
/// a hash of it. A subsequent explicit discovery creates a new receipt.
pub(crate) struct DesktopCenteral{endpoint:Endpoint,owner:ProviderOwner}
impl DesktopCenteral{
    fn register_credentials(&self)->Result<(),&'static str>{
        if identity(&self.endpoint.request(ReadOperation::Identity)?)?!=self.owner.account_public_key{return Err(CHANGED);}
        // MySync includes the original display name in its registration check.
        data(&self.endpoint.request_json(json!({"operation":"register_app",
            "display_name":"BetterMail","protocols":["bettermail.sync.v1","bettermail.auth.v1"]}))?,"app")?;
        data(&self.endpoint.request_json(json!({"operation":"register_resource",
            "id":"account-only-v1:bettermail-credentials","display_name":"BetterMail credentials",
            "kind":"key_value","metadata":{"centeral.access_scope":"account_only_v1"}}))?,"resource")?;
        Ok(())
    }
    fn publish_credentials(&self,key:&str,file:&[u8])->Result<(),&'static str>{
        if !key.starts_with(sync::DEVICE_PREFIX)||!opaque(&key[sync::DEVICE_PREFIX.len()..],1024){return Err(BAD);}
        if file.is_empty()||file.len()>32768{return Err(BAD);}
        if identity(&self.endpoint.request(ReadOperation::Identity)?)?!=self.owner.account_public_key{return Err(CHANGED);}
        let sealed=self.endpoint.request_json(json!({"operation":"seal_app_data",
            "resource_id":"account-only-v1:bettermail-credentials","value":file}))?;
        let sealed:Vec<u8>=serde_json::from_value(data(&sealed,"value")?.clone()).map_err(|_|BAD)?;
        if sealed.len()<46||sealed.len()>32814||!sealed.starts_with(b"CTRAP1"){return Err(BAD);}
        let reply=self.endpoint.request_json(json!({"operation":"kv_put",
            "resource_id":"account-only-v1:bettermail-credentials","key":key,"value":sealed}))?;
        if reply["result"]!="applied" {return Err(BAD);}
        if identity(&self.endpoint.request(ReadOperation::Identity)?)?!=self.owner.account_public_key{return Err(CHANGED);}
        Ok(())
    }
    fn credential_file(&self,key:&str)->Result<Option<Vec<u8>>,&'static str>{
        if key!=sync::ANDROID&&key!=sync::DESKTOP&&
            (!key.starts_with(sync::DEVICE_PREFIX)||!opaque(&key[sync::DEVICE_PREFIX.len()..],1024)){return Err(BAD);}
        if identity(&self.endpoint.request(ReadOperation::Identity)?)?!=self.owner.account_public_key{return Err(CHANGED);}
        let response=self.endpoint.request_json(json!({"operation":"kv_get",
            "resource_id":"account-only-v1:bettermail-credentials","key":key}))?;
        let value=data(&response,"value")?;
        if identity(&self.endpoint.request(ReadOperation::Identity)?)?!=self.owner.account_public_key{return Err(CHANGED);}
        if value.is_null(){return Ok(None);}
        let sealed:Vec<u8>=serde_json::from_value(value.clone()).map_err(|_|BAD)?;
        if sealed.len()<46||sealed.len()>32814||!sealed.starts_with(b"CTRAP1"){return Err(BAD);}
        let opened=self.endpoint.request_json(json!({"operation":"open_app_data",
            "resource_id":"account-only-v1:bettermail-credentials","value":sealed}))?;
        let bytes:Vec<u8>=serde_json::from_value(data(&opened,"value")?.clone()).map_err(|_|BAD)?;
        if bytes.is_empty()||bytes.len()>32768{return Err(BAD);}
        Ok(Some(bytes))
    }
    pub(crate) fn credential_snapshot(&self)->Result<(Snapshot,String),&'static str>{
        self.register_credentials()?;
        let (mut devices,_)=devices(&self.endpoint.request(ReadOperation::AppDataDevices)?)?;
        devices.retain(|device|!device.revoked);
        devices.sort_by(|left,right|left.id.cmp(&right.id));
        let current=devices.iter().find(|device|device.current).ok_or(BAD)?;
        let own=format!("{}{}",sync::DEVICE_PREFIX,current.id);
        let mut files=Vec::new();
        for key in [sync::ANDROID.to_string(),sync::DESKTOP.to_string()].into_iter()
            .chain(devices.iter().map(|device|format!("{}{}",sync::DEVICE_PREFIX,device.id))){
            if let Some(file)=self.credential_file(&key)?{files.push(file);}
        }
        Ok((Snapshot::read(&files)?,own))
    }
    pub(crate) fn update_credentials(&self,record:Value,automatic:bool,origin:Option<&Value>)->Result<(),&'static str>{
        // Serialize the desktop read/merge/write even when two windows run separate cores.
        let lock_path=endpoint_path().ok_or(UNAVAILABLE)?.with_file_name("bettermail-sync.lock");
        let lock=OpenOptions::new().write(true).create(true).truncate(false).mode(0o600)
            .custom_flags(libc::O_NOFOLLOW|libc::O_NONBLOCK).open(lock_path).map_err(|_|UNAVAILABLE)?;
        if unsafe{libc::flock(lock.as_raw_fd(),libc::LOCK_EX|libc::LOCK_NB)}!=0 {
            return Err("Another MyMail window is syncing. Retry sync.");
        }
        let (snapshot,key)=self.credential_snapshot()?;
        if automatic { snapshot.check_origin(&record,origin)?; }
        if let Some(file)=snapshot.update(record)? {
            self.publish_credentials(&key,&file)?;
        }
        Ok(())
    }
    pub(crate) fn discover()->Result<Self,&'static str>{
        let endpoint=Endpoint::load(&endpoint_path().ok_or(UNAVAILABLE)?)?;
        let owner=identity(&endpoint.request(ReadOperation::Identity)?)?;
        let generation=NEXT_GENERATION.fetch_update(Ordering::Relaxed,Ordering::Relaxed,|v|v.checked_add(1))
            .map_err(|_|UNAVAILABLE)?;
        Ok(Self{endpoint,owner:ProviderOwner{account_public_key:owner,provider_generation:format!("local-pinned-{generation}")}})
    }
    pub(crate) fn owner(&self)->Value{
        json!({"account":self.owner.account_public_key,"generation":self.owner.provider_generation})
    }
    fn check_owner(&self,request:&Value)->Result<(),&'static str>{
        if request["account"].as_str()!=Some(self.owner.account_public_key.as_str())||
            request["generation"].as_str()!=Some(self.owner.provider_generation.as_str())||
            identity(&self.endpoint.request(ReadOperation::Identity)?)?!=self.owner.account_public_key{return Err(CHANGED);}
        Ok(())
    }
    pub(crate) fn own_devices(&self,request:&Value)->Result<Value,&'static str>{
        self.check_owner(request)?;
        let (_,rows)=devices(&self.endpoint.request(ReadOperation::Devices)?)?;
        self.check_owner(request)?;
        Ok(json!({"owner":self.owner(),"devices":rows}))
    }
    pub(crate) fn own_session(&self,request:&Value)->Result<Value,&'static str>{
        self.check_owner(request)?;
        let id=string(request,"session",1024)?;
        let remote=string(request,"device",1024)?;
        let purpose=match request["purpose"].as_str(){Some("sync")=>Purpose::Sync,Some("credential")=>Purpose::Credential,_=>return Err(BAD)};
        let (initial,_)=devices(&self.endpoint.request(ReadOperation::Devices)?)?;
        let state=session(&self.endpoint.request(ReadOperation::Session(id))?)?;
        let who=peer(&self.endpoint.request(ReadOperation::Peer(id))?)?;
        if !requested_session(id,&state,&who){return Err(CHANGED);}
        let first=admit_own_device(&self.owner,&self.owner,&initial,&state,&who,purpose,remote).ok_or(DENIED)?;
        // Requery the exact session and Provider-authenticated peer too,
        // not just device membership. Terminal peer history alone is not a
        // current open session. This remains a read-only snapshot, not a lease.
        let current_state=session(&self.endpoint.request(ReadOperation::Session(id))?)?;
        let current_peer=peer(&self.endpoint.request(ReadOperation::Peer(id))?)?;
        let (latest,_)=devices(&self.endpoint.request(ReadOperation::Devices)?)?;
        self.check_owner(request)?;
        if !requested_session(id,&current_state,&current_peer)||
            !same_session_snapshot(&state,&who,&current_state,&current_peer){return Err(CHANGED);}
        let route=admit_own_device(&self.owner,&self.owner,&latest,&current_state,&current_peer,purpose,remote).ok_or(DENIED)?;
        if route.local_device!=first.local_device||route.remote_device!=first.remote_device||
            route.session_id!=first.session_id{return Err(CHANGED);}
        Ok(json!({"owner":self.owner(),"session":route.session_id,"localDevice":route.local_device,"remoteDevice":route.remote_device}))
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn account_only_credential_resource_uses_pinned_owner(){
        let listener=std::net::TcpListener::bind((Ipv4Addr::LOCALHOST,0)).unwrap();
        let port=listener.local_addr().unwrap().port();
        let owner="ab".repeat(32);
        let file=b"synthetic credential snapshot".to_vec();
        let sealed=[b"CTRAP1".as_slice(),&[7u8;40]].concat();
        let expected=file.clone();
        let stored=sealed.clone();
        let account=owner.clone();
        let server=std::thread::spawn(move||{
            for operation in ["get_identity","register_app","register_resource","get_identity","seal_app_data","kv_put",
                "get_identity","get_identity","kv_get","get_identity","open_app_data"] {
                let (mut socket,_)=listener.accept().unwrap();
                let request:Value=serde_json::from_slice(&read_frame(&mut socket).unwrap()).unwrap();
                assert_eq!(request["app_id"],APP_ID);
                let body=&request["request"];
                assert_eq!(body["operation"],operation);
                let response=match operation{
                    "get_identity"=>json!({"result":"identity","data":{"public_key":account.clone()}}),
                    "register_app"=>{
                        assert_eq!(body["protocols"],json!(["bettermail.sync.v1","bettermail.auth.v1"]));
                        json!({"result":"app","data":{}})
                    },
                    "register_resource"=>{
                        assert_eq!(body["metadata"]["centeral.access_scope"],"account_only_v1");
                        json!({"result":"resource","data":{}})
                    },
                    "kv_put"=>{
                        assert_eq!(body["key"],"vault-device-v2:self");
                        assert_eq!(body["value"],json!(stored.clone()));
                        json!({"result":"applied"})
                    },
                    "seal_app_data"=>json!({"result":"value","data":stored.clone()}),
                    "kv_get"=>json!({"result":"value","data":stored.clone()}),
                    _=>json!({"result":"value","data":expected.clone()}),
                };
                write_frame(&mut socket,response.to_string().as_bytes()).unwrap();
            }
        });
        let provider=DesktopCenteral{endpoint:Endpoint{port,token:"cd".repeat(32)},
            owner:ProviderOwner{account_public_key:owner,provider_generation:"test".into()}};
        provider.register_credentials().unwrap();
        provider.publish_credentials("vault-device-v2:self",&file).unwrap();
        assert_eq!(provider.credential_file(sync::DESKTOP).unwrap(),Some(file));
        server.join().unwrap();
    }
    #[test]
    fn bounded_framing_and_fake_endpoint_without_connection(){
        let payload=b"{\"result\":\"pong\"}";
        let mut bytes=Vec::new();write_frame(&mut bytes,payload).unwrap();
        assert_eq!(&bytes[..4],&(payload.len() as u32).to_be_bytes());
        assert_eq!(read_frame(&mut &bytes[..]).unwrap(),payload);
        assert!(read_frame(&mut &bytes[..bytes.len()-1]).is_err());
        assert!(read_frame(&mut &((MAX_RESPONSE as u32+1).to_be_bytes())[..]).is_err());
        assert!(read_frame(&mut &[0,0,0,0][..]).is_err());
        assert!(write_frame(&mut Vec::new(),&[]).is_err());
        // Synthetic endpoint metadata only. Never load a real token or socket.
        let fixture=json!({"port":12345,"token":"ab".repeat(32)});
        let e=Endpoint::parse(&serde_json::to_vec(&fixture).unwrap()).unwrap();
        assert_eq!(e.port,12345);
        for invalid in [json!({"port":0,"token":"ab".repeat(32)}),json!({"port":12,"token":"not a token"}),
            json!({"port":12,"token":"ab".repeat(32),"host":"remote.invalid"})]{
            assert!(Endpoint::parse(&serde_json::to_vec(&invalid).unwrap()).is_err());
        }
        assert!(ReadOperation::Session("").json().is_err());
        assert_eq!(ReadOperation::Peer("synthetic").json().unwrap(),json!({"operation":"get_session_peer","session_id":"synthetic"}));
    }
    #[test]
    fn drip_feed_cannot_extend_total_read_or_write_deadline(){
        use std::io::{self,Cursor};
        struct Drip{input:Cursor<Vec<u8>>,output:Vec<u8>,budgets:Vec<Duration>}
        impl Read for Drip{
            fn read(&mut self,b:&mut[u8])->io::Result<usize>{
                let n=b.len().min(1);self.input.read(&mut b[..n])
            }
        }
        impl Write for Drip{
            fn write(&mut self,b:&[u8])->io::Result<usize>{
                let n=b.len().min(1);self.output.extend_from_slice(&b[..n]);Ok(n)
            }
            fn flush(&mut self)->io::Result<()>{Ok(())}
        }
        impl BudgetedIo for Drip{
            fn read_budget(&mut self,d:Duration)->io::Result<()>{self.budgets.push(d);Ok(())}
            fn write_budget(&mut self,d:Duration)->io::Result<()>{self.budgets.push(d);Ok(())}
        }
        let start=Instant::now();
        let deadline=start+Duration::from_millis(5);
        let clock=||{let mut tick=0;move||{let time=start+Duration::from_millis(tick);tick+=1;time}};
        let mut body=Vec::new();write_frame(&mut body,b"synthetic").unwrap();
        let mut read=DeadlineIo{inner:Drip{input:Cursor::new(body),output:Vec::new(),budgets:Vec::new()},deadline,now:clock()};
        assert_eq!(read_frame(&mut read).unwrap_err().kind(),io::ErrorKind::TimedOut);
        assert_eq!(read.inner.budgets,[5,4,3,2,1].map(Duration::from_millis));
        let mut write=DeadlineIo{inner:Drip{input:Cursor::new(Vec::new()),output:Vec::new(),budgets:Vec::new()},deadline,now:clock()};
        assert_eq!(write_frame(&mut write,b"synthetic").unwrap_err().kind(),io::ErrorKind::TimedOut);
        assert_eq!(write.inner.budgets,[5,4,3,2,1].map(Duration::from_millis));
        assert_eq!(write.inner.output.len(),5);
    }
    #[test]
    fn final_session_snapshot_must_be_identical_not_terminal_history_or_rebind(){
        let state=Session{id:"one".into(),owner_app:APP_ID.into(),target:Target::OwnDevice("peer".into()),
            protocol:"bettermail.sync.v1".into(),reliable_stream:true,open:true};
        let who=SessionPeer{session_id:"one".into(),account_public_key:"ab".repeat(32),device_id:"peer".into(),initiated_by_local:true};
        assert!(same_session_snapshot(&state,&who,&state,&who));
        assert!(requested_session("one",&state,&who));
        assert!(!requested_session("different",&state,&who));
        let mut wrong=state.clone();wrong.id="different".into();
        let mut wrong_peer=who.clone();wrong_peer.session_id="different".into();
        // A consistent but unrelated same-peer session is not the request.
        assert!(same_session_snapshot(&wrong,&wrong_peer,&wrong,&wrong_peer));
        assert!(!requested_session("one",&wrong,&wrong_peer));
        let mut next=state.clone();next.open=false;
        assert!(!same_session_snapshot(&state,&who,&next,&who));
        next=state.clone();next.target=Target::OwnDevice("different".into());
        assert!(!same_session_snapshot(&state,&who,&next,&who));
        next=state.clone();next.protocol="bettermail.auth.v1".into();
        assert!(!same_session_snapshot(&state,&who,&next,&who));
        let mut other=who.clone();other.device_id="different".into();
        assert!(!same_session_snapshot(&state,&who,&state,&other));
        other=who.clone();other.initiated_by_local=false;
        assert!(!same_session_snapshot(&state,&who,&state,&other));
    }
    #[test]
    fn parses_only_exact_public_owner_and_unique_devices(){
        let good="ab".repeat(32);
        assert_eq!(identity(&json!({"result":"identity","data":{"public_key":good}})).unwrap(),good);
        assert!(identity(&json!({"result":"identity","data":{"public_key":"bad"}})).is_err());
        let local=json!({"id":"self","name":"Fixture local","platform":"linux","current":true,"revoked":false});
        let remote=json!({"id":"peer","name":"Fixture peer","platform":"android","current":false,"revoked":false});
        let (list,_)=devices(&json!({"result":"devices","data":[local,remote]})).unwrap();
        assert_eq!(list.len(),2);
        assert!(devices(&json!({"result":"devices","data":[local,remote,remote]})).is_err());
        assert!(devices(&json!({"result":"devices","data":[remote]})).is_err());
        assert!(peer(&json!({"result":"session_peer","data":{"session_id":"s","account_public_key":good,"device_id":"peer","initiated_by_local":"true"}})).is_err());
    }
}
