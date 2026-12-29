//! Typed MySync C ABI binding. No endpoint token, subprocess or network
//! transport in MyMail. The service authenticates our actual process.
use super::{BAD,CHANGED,UNAVAILABLE};
use serde_json::Value;
use std::{ptr::{self,NonNull},slice};

pub(super) const UNKNOWN:&str="MySync operation status unknown. Reconcile the original change before retrying.";
const DENIED:&str="MySync did not authorize this operation";
const CANCELLED:&str="MySync operation cancelled";
const MAX_METADATA:usize=262144;
const PLAIN_MAX:usize=32768;
const SEALED_MAX:usize=32814;
#[repr(C)] struct RawClient { _private:[u8;0] }
#[repr(C)] struct RawCancel { _private:[u8;0] }
#[repr(C)] struct RawBuffer { _private:[u8;0] }
#[repr(C)]
#[derive(Clone,Copy)]
struct RawSlice { data:*const u8, len:usize }
impl From<&[u8]> for RawSlice {
    fn from(input:&[u8])->Self{
        Self{data:if input.is_empty(){ptr::null()}else{input.as_ptr()},len:input.len()}
    }
}
#[repr(C)]
struct RawIdentity {account:[u8;64],device:[u8;64]}
#[link(name="mysync")]
unsafe extern "C" {
    fn mysync_v1_abi_version()->u32;
    fn mysync_v1_client_open(cancel:*mut RawCancel,out:*mut *mut RawClient,identity:*mut RawIdentity)->i32;
    fn mysync_v1_client_free(client:*mut RawClient);
    fn mysync_v1_mail_register_app(client:*const RawClient,cancel:*mut RawCancel)->i32;
    fn mysync_v1_mail_register_resource(client:*const RawClient,cancel:*mut RawCancel,resource:u32)->i32;
    fn mysync_v1_mail_get(client:*const RawClient,cancel:*mut RawCancel,resource:u32,key:RawSlice,out:*mut *mut RawBuffer)->i32;
    fn mysync_v1_mail_put(client:*const RawClient,cancel:*mut RawCancel,resource:u32,key:RawSlice,value:RawSlice)->i32;
    fn mysync_v1_mail_seed_credentials(client:*const RawClient,cancel:*mut RawCancel,key:RawSlice,value:RawSlice)->i32;
    fn mysync_v1_mail_seal(client:*const RawClient,cancel:*mut RawCancel,input:RawSlice,out:*mut *mut RawBuffer)->i32;
    fn mysync_v1_mail_open(client:*const RawClient,cancel:*mut RawCancel,input:RawSlice,out:*mut *mut RawBuffer)->i32;
    fn mysync_v1_mail_devices(client:*const RawClient,cancel:*mut RawCancel,kind:u32,out:*mut *mut RawBuffer)->i32;
    fn mysync_v1_mail_session(client:*const RawClient,cancel:*mut RawCancel,id:RawSlice,out:*mut *mut RawBuffer)->i32;
    fn mysync_v1_mail_session_peer(client:*const RawClient,cancel:*mut RawCancel,id:RawSlice,out:*mut *mut RawBuffer)->i32;
    fn mysync_v1_buffer_data(buffer:*const RawBuffer)->*const u8;
    fn mysync_v1_buffer_len(buffer:*const RawBuffer)->usize;
    fn mysync_v1_buffer_free(buffer:*mut RawBuffer);
}
#[derive(Clone,Copy)]
#[repr(u32)]
pub(super) enum Resource { Credentials=1, Settings=2 }
impl Resource{
    fn max(self)->usize{match self{Self::Credentials=>SEALED_MAX,Self::Settings=>PLAIN_MAX}}
}
#[derive(Clone,Copy)]
#[repr(u32)]
pub(super) enum DeviceList{ Own=7,AppData=8 }

fn status(code:i32)->Result<(),&'static str>{
    match code {
        0=>Ok(()), 2=>Err(DENIED),3|9=>Err(UNKNOWN),4=>Err(UNAVAILABLE),
        6=>Err(CANCELLED),7=>Err(CHANGED),5|8=>Err(BAD),_=>Err(UNKNOWN),
    }
}
fn identity(value:&[u8;64])->Result<String,&'static str>{
    let value=std::str::from_utf8(value).map_err(|_|BAD)?;
    if !super::account(value){return Err(BAD);}
    Ok(value.into())
}
struct Buffer(NonNull<RawBuffer>);
impl Drop for Buffer{fn drop(&mut self){unsafe{mysync_v1_buffer_free(self.0.as_ptr())}}}
impl Buffer {
    fn bytes(&self,max:usize)->Result<Vec<u8>,&'static str>{
        let len=unsafe{mysync_v1_buffer_len(self.0.as_ptr())};
        if len>max{return Err(UNKNOWN);}
        let data=unsafe{mysync_v1_buffer_data(self.0.as_ptr())};
        if len==0{return if data.is_null(){Ok(vec![])}else{Err(UNKNOWN)};}
        if data.is_null(){return Err(UNKNOWN);}
        // This copy is the one required ownership transfer into Rust; the
        // shared library owns its returned allocation until Buffer drops.
        Ok(unsafe{slice::from_raw_parts(data,len)}.to_vec())
    }
}

pub(super) struct Client { raw:NonNull<RawClient>, pub account:String, pub local:String }
// The C ABI documents immutable clients as safe for concurrent calls;
// freeing happens only after every borrowed use returns.
unsafe impl Send for Client {}
unsafe impl Sync for Client {}
impl Drop for Client{
    fn drop(&mut self){unsafe{mysync_v1_client_free(self.raw.as_ptr())}}
}
impl Client {
    pub fn open()->Result<Self,&'static str>{
        if unsafe{mysync_v1_abi_version()}!=1{return Err(UNAVAILABLE);}
        let mut raw=ptr::null_mut();
        let mut id=RawIdentity{account:[0;64],device:[0;64]};
        let result=unsafe{mysync_v1_client_open(ptr::null_mut(),&mut raw,&mut id)};
        let Some(raw)=NonNull::new(raw) else{
            status(result)?;
            return Err(BAD);
        };
        // Do not leak a malformed library output on any error path.
        let mut client=Self{raw,account:String::new(),local:String::new()};
        status(result)?;
        client.account=identity(&id.account)?;
        client.local=identity(&id.device)?;
        Ok(client)
    }
    fn raw(&self)->*const RawClient{self.raw.as_ptr()}
    fn output(&self,max:usize,allow_absent:bool,call:impl FnOnce(*mut *mut RawBuffer)->i32)
        ->Result<Option<Vec<u8>>,&'static str>{
        let mut output=ptr::null_mut();
        let code=call(&mut output);
        let buffer=NonNull::new(output).map(Buffer);
        if code==1 {
            return if allow_absent&&buffer.is_none(){Ok(None)}else{Err(UNKNOWN)}
        }
        status(code)?;
        let buffer=buffer.ok_or(UNKNOWN)?;
        Ok(Some(buffer.bytes(max)?))
    }
    fn required(&self,max:usize,call:impl FnOnce(*mut *mut RawBuffer)->i32)
        ->Result<Vec<u8>,&'static str>{self.output(max,false,call)?.ok_or(UNKNOWN)}
    pub fn register_app(&self)->Result<(),&'static str>{
        status(unsafe{mysync_v1_mail_register_app(self.raw(),ptr::null_mut())})
    }
    pub fn register_resource(&self,r:Resource)->Result<(),&'static str>{
        status(unsafe{mysync_v1_mail_register_resource(self.raw(),ptr::null_mut(),r as u32)})
    }
    pub fn get(&self,r:Resource,key:&str)->Result<Option<Vec<u8>>,&'static str>{
        self.output(r.max(),true,|out|unsafe{mysync_v1_mail_get(self.raw(),ptr::null_mut(),r as u32,key.as_bytes().into(),out)})
    }
    pub fn put(&self,r:Resource,key:&str,value:&[u8])->Result<(),&'static str>{
        status(unsafe{mysync_v1_mail_put(self.raw(),ptr::null_mut(),r as u32,key.as_bytes().into(),value.into())})
    }
    pub fn seed_credentials(&self,key:&str,value:&[u8])->Result<(),&'static str>{
        status(unsafe{mysync_v1_mail_seed_credentials(self.raw(),ptr::null_mut(),key.as_bytes().into(),value.into())})
    }
    pub fn seal(&self,value:&[u8])->Result<Vec<u8>,&'static str>{
        self.required(SEALED_MAX,|out|unsafe{mysync_v1_mail_seal(self.raw(),ptr::null_mut(),value.into(),out)})
    }
    pub fn open_sealed(&self,value:&[u8])->Result<Vec<u8>,&'static str>{
        self.required(PLAIN_MAX,|out|unsafe{mysync_v1_mail_open(self.raw(),ptr::null_mut(),value.into(),out)})
    }
    pub fn devices(&self,kind:DeviceList)->Result<Value,&'static str>{
        let output=self.required(MAX_METADATA,|out|unsafe{mysync_v1_mail_devices(self.raw(),ptr::null_mut(),kind as u32,out)})?;
        serde_json::from_slice(&output).map_err(|_|UNKNOWN)
    }
    pub fn session(&self,id:&str)->Result<Value,&'static str>{
        let output=self.required(MAX_METADATA,|out|unsafe{mysync_v1_mail_session(self.raw(),ptr::null_mut(),id.as_bytes().into(),out)})?;
        serde_json::from_slice(&output).map_err(|_|UNKNOWN)
    }
    pub fn session_peer(&self,id:&str)->Result<Value,&'static str>{
        let output=self.required(MAX_METADATA,|out|unsafe{mysync_v1_mail_session_peer(self.raw(),ptr::null_mut(),id.as_bytes().into(),out)})?;
        serde_json::from_slice(&output).map_err(|_|UNKNOWN)
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn uncertain_status_cannot_be_reported_as_unavailable(){
        assert_eq!(status(3),Err(UNKNOWN));assert_eq!(status(9),Err(UNKNOWN));
        assert_eq!(status(4),Err(UNAVAILABLE));assert_eq!(status(7),Err(CHANGED));
        assert_eq!(status(2),Err(DENIED));assert_eq!(status(6),Err(CANCELLED));
    }
    #[test] fn exact_identity_and_empty_slice(){
        assert!(identity(&[b'a';64]).is_ok());
        assert!(identity(&[b'A';64]).is_err());
        assert!(RawSlice::from(&[][..]).data.is_null());
    }
}
