//! One synchronous projection per request. Keep selected Java strings intact
//! (including isolated UTF-16 units); never read body bytes or retain the Part.
use super::{env_table, null_mut, throw_new, with_text, Host, Value, Vm};
use jni_sys::{jboolean, jclass, jlong, jobject, jstring, jvalue, JNIEnv, JNI_TRUE};
use mail_backend::message_domain::attachment_info as info;

enum Request {
    Declared,
    Display,
    Basic,
    View { mime: jstring, uri: jobject, stored: i64, available: jboolean, unavailable: jboolean },
}

#[derive(Default)]
struct Parameters {
    token: Vec<u16>,
    name: Option<jstring>,
    size: Option<jstring>,
}

impl Host {
    fn fields(&mut self, raw: jstring, key: &str, size: bool) -> Result<Parameters, ()> {
        if raw.is_null() { return Ok(Parameters::default()); }
        let header = unsafe { with_text(self.vm.0, raw, Err(()), |s| self.header(s, true)) }?;
        let name = header.get(key);
        let length = if size { header.get("size") } else { None };
        let mut out = Parameters::default();
        for (_, value) in &header.parameters {
            if name.is_some_and(|n| core::ptr::eq(n, value)) {
                out.name = Some(self.value(value)?);
            } else if length.is_some_and(|n| core::ptr::eq(n, value)) {
                out.size = Some(self.value(value)?);
            } else {
                // Preserve platform codec calls, including failures in an unrelated
                // published parameter. Plain unselected values need no JVM object.
                let codec = match value {
                    Value::Extended { .. } => true,
                    Value::Word(raw) => raw.windows(2).any(|w| w == [61, 63]),
                    Value::Plain(_) => false,
                };
                if codec { self.vm.frame(|| self.value(value).map(|_| ()))?; }
            }
        }
        out.token = header.value;
        Ok(out)
    }

    fn part_text(&self, method: &core::ffi::CStr, part: jobject) -> Result<jstring, ()> {
        let id = self.method(method, c"(Lapp/smallthings/email/legacy/mail/Part;)Ljava/lang/String;")?;
        self.optional_text(id, part)
    }

    fn optional_text(&self, id: jni_sys::jmethodID, arg: jobject) -> Result<jstring, ()> {
        let env = self.vm.0;
        let result = unsafe {
            env_table(env).CallStaticObjectMethodA.unwrap()(env, self.owner, id, &jvalue { l: arg })
        };
        self.vm.check()?;
        Ok(result)
    }

    fn generated(&self, mime: jstring, view: bool) -> Result<jstring, ()> {
        // Existing catalog adapter owns Locale.US and reverse lookup.
        let extension = if mime.is_null() { None } else {
            let id = self.method(c"partExtension", c"(Ljava/lang/String;)Ljava/lang/String;")?;
            let text = self.optional_text(id, mime)?;
            if text.is_null() { None } else {
                Some(unsafe { with_text(self.vm.0, text, Err(()), |u| String::from_utf16(u).map_err(|_| ())) }?)
            }
        };
        let (name, end) = info::generated_name(extension.as_deref());
        self.vm.text(if view { &name } else { &name[..end] })
    }

    fn inline_image(&self, token: &[u16], part: jobject, mime: jstring) -> Result<bool, ()> {
        // Android's regex engine owns case folding, which need not equal
        // ASCII case folding. Preserve the legacy order even for null MIME.
        let id = self.method(c"partMatches", c"(Ljava/lang/String;Ljava/lang/String;)Z")?;
        let args = [jvalue { l: self.string(token)? }, jvalue { l: self.vm.text("^(?i:inline)")? }];
        let env = self.vm.0;
        let call = unsafe { env_table(env).CallStaticBooleanMethodA.unwrap() };
        let inline = unsafe { call(env, self.owner, id, args.as_ptr()) };
        self.vm.check()?;
        if inline != JNI_TRUE { return Ok(false); }
        let id = self.method(c"partHasCid", c"(Lapp/smallthings/email/legacy/mail/Part;)Z")?;
        let cid = unsafe { call(env, self.owner, id, &jvalue { l: part }) };
        self.vm.check()?;
        if cid != JNI_TRUE || mime.is_null() { return Ok(false); }
        let id = self.method(c"lowercase", c"(Ljava/lang/String;)Ljava/lang/String;")?;
        let lower = self.call(id, &[jvalue { l: mime }])?;
        unsafe { with_text(env, lower, Err(()), |s| Ok(s.iter().copied().take(6).eq("image/".encode_utf16()))) }
    }

    fn attachment(&mut self, part: jobject, raw: jstring, request: Request) -> Result<jobject, ()> {
        let need_size = matches!(request, Request::Basic | Request::View { stored: -1, .. });
        let disposition = self.fields(raw, "filename", need_size)?;
        let name = match disposition.name {
            Some(name) => Some(name),
            None => {
                let content_type = self.part_text(c"partContentType", part)?;
                self.fields(content_type, "name", false)?.name
            }
        };
        if matches!(request, Request::Declared) { return Ok(name.unwrap_or(null_mut())); }
        let name = match (name, &request) {
            (Some(name), _) => name,
            (None, Request::View { mime, .. }) => self.generated(*mime, true)?,
            (None, _) => self.generated(self.part_text(c"partMime", part)?, false)?,
        };
        let size = || -> Result<Option<i64>, ()> {
            match disposition.size {
                None => Ok(None),
                Some(raw) => unsafe { with_text(self.vm.0, raw, Err(()), |u| Ok(info::android_header_size(u))) },
            }
        };
        match request {
            Request::Declared | Request::Display => Ok(name),
            Request::Basic => {
                let size = size()?;
                let id = self.method(c"makeBasic", c"(Ljava/lang/String;JZ)Lapp/smallthings/email/legacy/message/extractors/BasicPartInfo;")?;
                self.call(id, &[jvalue { l: name }, jvalue { j: size.unwrap_or_default() },
                    jvalue { z: size.is_some() as jboolean }])
            }
            Request::View { mime, uri, stored, available, unavailable } => {
                let inline = unavailable != JNI_TRUE && !raw.is_null()
                    && self.inline_image(&disposition.token, part, mime)?;
                let length = info::view_size(Some(stored), size()?).unwrap_or(-1);
                let id = self.method(c"makeView", c"(Ljava/lang/String;Ljava/lang/String;JLandroid/net/Uri;ZLapp/smallthings/email/legacy/mail/Part;ZZ)Lapp/smallthings/email/legacy/mailstore/AttachmentViewInfo;")?;
                self.call(id, &[jvalue { l: mime }, jvalue { l: name }, jvalue { j: length },
                    jvalue { l: uri }, jvalue { z: inline as jboolean }, jvalue { l: part },
                    jvalue { z: available }, jvalue { z: unavailable }])
            }
        }
    }
}

fn project(env: *mut JNIEnv, owner: jclass, part: jobject, raw: jstring, request: Request) -> jobject {
    let mut host = Host { vm: Vm(env), owner, supports: null_mut() };
    let result = (|| {
        host.vm.check()?;
        if part.is_null() || unsafe { env_table(env).EnsureLocalCapacity.unwrap()(env, 24) } < 0 {
            return Err(());
        }
        host.vm.check()?;
        host.attachment(part, raw, request)
    })();
    result.unwrap_or_else(|_| {
        unsafe { throw_new(env, c"java/lang/IllegalStateException", c"Cannot project MIME attachment"); }
        null_mut()
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeParameterDecoder_partName(
    env: *mut JNIEnv, owner: jclass, part: jobject, raw: jstring, display: jboolean,
) -> jstring {
    project(env, owner, part, raw, if display == JNI_TRUE { Request::Display } else { Request::Declared })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeParameterDecoder_partBasic(
    env: *mut JNIEnv, owner: jclass, part: jobject, raw: jstring,
) -> jobject {
    project(env, owner, part, raw, Request::Basic)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeParameterDecoder_partView(
    env: *mut JNIEnv, owner: jclass, part: jobject, raw: jstring, mime: jstring, uri: jobject,
    stored: jlong, available: jboolean, unavailable: jboolean,
) -> jobject {
    project(env, owner, part, raw, Request::View { mime, uri, stored, available, unavailable })
}
