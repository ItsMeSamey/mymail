//! Android parameter adapter. The Rust parser owns grouping, duplicate and
//! malformed-prefix policy. Platform callbacks only supply existing codecs and
//! materialize the final legacy value; no serialized header crosses JNI.
use core::{ffi::CStr, ptr::null_mut};
use jni_sys::{jboolean, jclass, jint, jlong, jmethodID, jobject, jstring, jvalue, JNIEnv, JNI_TRUE};
use mail_backend::mime_params::{self, Header, Run, Value};
use crate::{buffers::{env_table, exception_pending, throw_new}, mime_decode::with_text, mime_wire::Vm};

mod attachments;
mod mcp_wire;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mcp_backend_AttachmentSnapshotPolicy_planV1(
    env: *mut JNIEnv, _: jclass,
) -> jni_sys::jbyteArray {
    use mail_backend::attachment::snapshot::SNAPSHOT_CACHE_PLAN;
    unsafe {
        let jni = env_table(env);
        let len = SNAPSHOT_CACHE_PLAN.len() as jint;
        let result = jni.NewByteArray.unwrap()(env, len);
        if !result.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, result, 0, len, SNAPSHOT_CACHE_PLAN.as_ptr().cast());
        }
        result
    }
}

/// Page original code units or count well-formed UTF-8 bytes. Region copies
/// are limited to one fixed stack buffer; there is no String pin or recoding.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mcp_backend_MailTextPages_inspectV1(
    env: *mut JNIEnv, _: jclass, text: jstring, operation: jint, offset: jint, limit: jint,
) -> jlong {
    use mail_backend::message_domain::text_window::{inspect, Error, Query, Receipt};
    let query = match operation {
        0 => Query::Validate,
        1 => Query::Page { offset, limit },
        2 => Query::Utf8Length,
        3 => Query::JsonPrefix { offset, room: limit },
        _ => return -4,
    };
    if text.is_null() { return -4; }
    unsafe {
        let jni = env_table(env);
        let len = jni.GetStringLength.unwrap()(env, text);
        match inspect(len as usize, query, |start, buffer| {
            jni.GetStringRegion.unwrap()(env, text, start as jint, buffer.len() as jint, buffer.as_mut_ptr());
            !exception_pending(env)
        }) {
            Some(Ok(Receipt::Valid)) => 0,
            Some(Ok(Receipt::Utf8Length(bytes))) => bytes as jlong,
            Some(Ok(Receipt::JsonPrefix(Some((end, next))))) => ((next as jlong) << 32) | end as jlong,
            Some(Ok(Receipt::JsonPrefix(None))) => 0,
            Some(Ok(Receipt::Page { start, end, more })) =>
                ((more as jlong) << 62) | ((start as jlong) << 31) | end as jlong,
            Some(Err(Error::Unicode)) => -1,
            Some(Err(Error::Page)) => -2,
            Some(Err(Error::Offset)) => -3,
            None => -4,
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mcp_backend_MailTextPages_searchPlanV1(
    env: *mut JNIEnv, _: jclass,
) -> jni_sys::jobjectArray {
    let plan = mail_backend::local_query::mcp_search_plan();
    unsafe {
        let jni = env_table(env);
        let string = jni.FindClass.unwrap()(env, c"java/lang/String".as_ptr());
        if string.is_null() { return null_mut(); }
        let result = jni.NewObjectArray.unwrap()(env, plan.len() as jint, string, null_mut());
        jni.DeleteLocalRef.unwrap()(env, string);
        if result.is_null() { return null_mut(); }
        for (index, value) in plan.into_iter().enumerate() {
            let Ok(c) = std::ffi::CString::new(value) else { return null_mut() };
            let text = jni.NewStringUTF.unwrap()(env, c.as_ptr());
            if text.is_null() { return null_mut(); }
            jni.SetObjectArrayElement.unwrap()(env, result, index as jint, text);
            jni.DeleteLocalRef.unwrap()(env, text);
            if exception_pending(env) { return null_mut(); }
        }
        result
    }
}

struct Host {
    vm: Vm,
    owner: jclass,
    supports: jmethodID,
}

impl Host {
    fn method(&self, name: &CStr, signature: &CStr) -> Result<jmethodID, ()> {
        let env = self.vm.0;
        let id = unsafe {
            env_table(env).GetStaticMethodID.unwrap()(env, self.owner, name.as_ptr(), signature.as_ptr())
        };
        if id.is_null() { Err(()) } else { Ok(id) }
    }

    fn string(&self, units: &[u16]) -> Result<jstring, ()> {
        let env = self.vm.0;
        let n = jint::try_from(units.len()).map_err(|_| ())?;
        let text = unsafe { env_table(env).NewString.unwrap()(env, units.as_ptr(), n) };
        if text.is_null() { Err(()) } else { Ok(text) }
    }

    fn call(&self, id: jmethodID, args: &[jvalue]) -> Result<jobject, ()> {
        let env = self.vm.0;
        let value = unsafe { env_table(env).CallStaticObjectMethodA.unwrap()(env, self.owner, id, args.as_ptr()) };
        self.vm.check()?;
        if value.is_null() { Err(()) } else { Ok(value) }
    }

    fn checked<T>(&self, result: Result<T, mime_params::Error>) -> Result<T, ()> {
        self.vm.check()?;
        let error = match result { Ok(value) => return Ok(value), Err(error) => error };
        let env = self.vm.0;
        let id = self.method(c"fail", c"(Ljava/lang/String;I)V")?;
        let args = [jvalue { l: self.string(&error.message)? }, jvalue { i: error.at as jint }];
        unsafe { env_table(env).CallStaticVoidMethodA.unwrap()(env, self.owner, id, args.as_ptr()); }
        Err(())
    }

    fn header(&mut self, input: &[u16], extended: bool) -> Result<Header, ()> {
        let env = self.vm.0;
        let mut failed = false;
        let parsed = mime_params::parse(input, extended, |label| {
            if failed { return false; }
            self.vm.frame(|| {
                if self.supports.is_null() {
                    self.supports = self.method(c"supportsCharset", c"(Ljava/lang/String;)Z")?;
                }
                let arg = jvalue { l: self.string(label)? };
                let value = unsafe {
                    env_table(env).CallStaticBooleanMethodA.unwrap()(env, self.owner, self.supports, &arg)
                };
                self.vm.check()?;
                Ok(value == JNI_TRUE)
            }).unwrap_or_else(|_| { failed = true; false })
        });
        if failed { return Err(()); }
        self.checked(parsed)
    }

    fn value(&self, value: &Value) -> Result<jstring, ()> {
        match value {
            Value::Word(raw) if raw.windows(2).any(|w| w == [61, 63]) => {
                let method = self.method(c"decodeWord", c"(Ljava/lang/String;)Ljava/lang/String;")?;
                self.call(method, &[jvalue { l: self.string(raw)? }])
            }
            Value::Word(raw) | Value::Plain(raw) => self.string(raw),
            Value::Extended { charset, runs } => {
                let method = self.method(c"decodeRun", c"(Ljava/lang/String;[B)Ljava/lang/String;")?;
                let name = self.string(charset)?;
                let mut text = Vec::new();
                for run in runs {
                    match run {
                        Run::Literal(units) => text.extend_from_slice(units),
                        Run::Bytes(bytes) => self.vm.frame(|| {
                            let result = self.call(method, &[jvalue { l: name }, jvalue { l: self.vm.bytes(bytes)? }])?;
                            unsafe { with_text(self.vm.0, result, Err(()), |s| { text.extend_from_slice(s); Ok(()) }) }
                        })?,
                    }
                }
                self.string(&text)
            }
        }
    }

    fn project(&self, header: Header) -> Result<jobject, ()> {
        let env = self.vm.0;
        let count = header.parameters.len() + header.ignored.len();
        let end = jint::try_from(header.parameters.len() * 2).map_err(|_| ())?;
        let mut array = null_mut();
        if count > 0 {
            let length = jint::try_from(count * 2).map_err(|_| ())?;
            let jni = unsafe { env_table(env) };
            let class = unsafe { jni.FindClass.unwrap()(env, c"java/lang/String".as_ptr()) };
            if class.is_null() { return Err(()); }
            array = unsafe { jni.NewObjectArray.unwrap()(env, length, class, null_mut()) };
            if array.is_null() { return Err(()); }
            let ignored = header.ignored.into_iter().map(|(key, text)| (key, Value::Plain(text)));
            for (i, (key, value)) in header.parameters.into_iter().chain(ignored).enumerate() {
                self.vm.frame(|| unsafe {
                    jni.SetObjectArrayElement.unwrap()(env, array, (i * 2) as jint, self.vm.text(&key)?);
                    self.vm.check()?;
                    jni.SetObjectArrayElement.unwrap()(env, array, (i * 2 + 1) as jint, self.value(&value)?);
                    self.vm.check()
                })?;
            }
        }
        let id = self.method(c"project",
            c"(Ljava/lang/String;[Ljava/lang/String;II)Lapp/smallthings/email/legacy/mail/internet/MimeValue;")?;
        self.call(id, &[jvalue { l: self.string(&header.value)? }, jvalue { l: array }, jvalue { i: end },
            jvalue { i: header.error_at.map_or(-1, |i| i as jint) }])
    }
}

unsafe fn read<T>(env: *mut JNIEnv, owner: jclass, input: jstring, fallback: T,
    f: impl FnOnce(&mut Host, &[u16]) -> Result<T, ()>) -> T {
    let mut host = Host { vm: Vm(env), owner, supports: null_mut() };
    unsafe { with_text(env, input, Err(()), |units| f(&mut host, units)) }.unwrap_or_else(|_| {
        unsafe { throw_new(env, c"java/lang/IllegalStateException", c"Cannot project MIME parameters"); }
        fallback
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeParameterDecoder_parse(
    env: *mut JNIEnv, owner: jclass, input: jstring,
) -> jstring {
    unsafe { read(env, owner, input, null_mut(), |host, units| host.string(&host.checked(mime_params::main_value(units))?)) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeParameterDecoder_parameters(
    env: *mut JNIEnv, owner: jclass, input: jstring,
) -> jobject {
    unsafe { read(env, owner, input, null_mut(), |host, units| {
        let header = host.header(units, true)?;
        host.project(header)
    }) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeParameterDecoder_excludes(
    env: *mut JNIEnv, owner: jclass, input: jstring,
) -> jboolean {
    unsafe { read(env, owner, input, 0, |host, units| Ok(host.header(units, true)?.excludes_text_body() as jboolean)) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeParameterDecoder_charset(
    env: *mut JNIEnv, owner: jclass, input: jstring,
) -> jstring {
    unsafe { read(env, owner, input, null_mut(), |host, units| {
        let mut lowercase: jmethodID = null_mut();
        let charset = host.header(units, false)?.basic_charset(|raw| {
            host.vm.frame(|| {
                if lowercase.is_null() {
                    lowercase = host.method(c"lowercase", c"(Ljava/lang/String;)Ljava/lang/String;")?;
                }
                let text = host.call(lowercase, &[jvalue { l: host.string(&raw)? }])?;
                with_text(env, text, Err(()), |s| Ok(s.to_vec()))
            })
        })?;
        match charset { Some(label) => host.string(&label), None => Ok(null_mut()) }
    }) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeParameterDecoder_flowedMode(
    env: *mut JNIEnv, owner: jclass, input: jstring,
) -> jint {
    unsafe { read(env, owner, input, -1, |host, units| {
        let header = host.header(units, true)?;
        let mode = header.flowed(true, |value, expected| {
            let decoded = host.value(value)?;
            with_text(env, decoded, Err(()), |s| Ok(mime_params::ascii_eq(s, expected)))
        })?;
        Ok(mode.map_or(-1, |del| del as jint))
    }) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MessageExtractor_domainProjectionV1(
    env: *mut JNIEnv, _: jclass,
) -> jstring {
    let units: Vec<_> = mail_backend::message_domain::projection::units().collect();
    unsafe { env_table(env).NewString.unwrap()(env, units.as_ptr(), units.len() as jint) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MessageExtractor_domainAttachmentSizeV1(
    env: *mut JNIEnv, _: jclass, size: jstring,
) -> jlong {
    unsafe { with_text(env, size, 0, mail_backend::message_domain::projection::nonnegative_size) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MessageExtractor_extractParts(
    env: *mut JNIEnv, _: jclass, mode: jint, inspect: jobject,
) -> jni_sys::jintArray {
    let jni = env_table(env);
    (|| {
        let class = jni.FindClass.unwrap()(env, c"java/util/function/IntUnaryOperator".as_ptr());
        if class.is_null() || inspect.is_null() || jni.IsInstanceOf.unwrap()(env, inspect, class) == 0 {
            return None;
        }
        let apply = jni.GetMethodID.unwrap()(env, class, c"applyAsInt".as_ptr(), c"(I)I".as_ptr());
        if apply.is_null() { return None; }
        let plan = mail_backend::mime_alternative::extract(mode, |code| {
            let shape = jni.CallIntMethodA.unwrap()(env, inspect, apply, &jvalue { i: code });
            (!exception_pending(env)).then_some(shape)
        })?;
        let n = jint::try_from(plan.len()).ok()?;
        let array = jni.NewIntArray.unwrap()(env, n);
        if array.is_null() { return None; }
        if n != 0 { jni.SetIntArrayRegion.unwrap()(env, array, 0, n, plan.as_ptr()); }
        Some(array)
    })().unwrap_or(null_mut())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MessageExtractor_htmlCharset(
    env: *mut JNIEnv, _owner: jclass, prefix: jni_sys::jbyteArray, length: jint,
) -> jstring {
    use mail_backend::mime_html_hint::{label, PREFIX};
    if prefix.is_null() || !(1..=PREFIX as jint).contains(&length) { return null_mut(); }
    unsafe {
        let jni = env_table(env);
        let mut bytes = [0u8; PREFIX];
        jni.GetByteArrayRegion.unwrap()(env, prefix, 0, length, bytes.as_mut_ptr().cast());
        if exception_pending(env) { return null_mut(); }
        let Some(raw) = label(&bytes[..length as usize]) else { return null_mut(); };
        let mut units = [0u16; PREFIX];
        for (unit, &byte) in units.iter_mut().zip(raw) {
            *unit = if byte.is_ascii() { u16::from(byte) } else { 0xfffd };
        }
        jni.NewString.unwrap()(env, units.as_ptr(), raw.len() as jint)
    }
}
