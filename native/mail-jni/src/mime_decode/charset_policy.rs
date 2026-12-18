//! Keep charset names UTF-16 and Android-owned media/stream objects opaque.
use super::{import_iphone, with_text};
use crate::buffers::{env_table, exception_pending, throw_new};
use core::ffi::CStr;
use core::ptr::null_mut;
use jni_sys::{jbyteArray, jclass, jmethodID, jobject, jsize, jstring, jvalue, JNIEnv};
use mail_backend::mail_charset_policy::{self as policy, Platform, Shape, ISO_SUFFIX, SHIFT_SUFFIX};

struct NativeHost {
    env: *mut JNIEnv,
    owner: jclass,
    source: jobject,
    bytes: jbyteArray,
}

impl NativeHost {
    unsafe fn method(&self, name: &CStr, signature: &CStr) -> Result<jmethodID, ()> {
        let jni = env_table(self.env);
        let id = jni.GetStaticMethodID.unwrap()(self.env, self.owner, name.as_ptr(), signature.as_ptr());
        if id.is_null() { Err(()) } else { Ok(id) }
    }

    unsafe fn object(&self, name: &CStr, sig: &CStr, args: &[jvalue]) -> Result<jobject, ()> {
        let method = self.method(name, sig)?;
        let jni = env_table(self.env);
        let result = jni.CallStaticObjectMethodA.unwrap()(self.env, self.owner, method, args.as_ptr());
        if exception_pending(self.env) { Err(()) } else { Ok(result) }
    }

    unsafe fn flag(&self, name: &CStr, sig: &CStr, args: &[jvalue]) -> Result<bool, ()> {
        let method = self.method(name, sig)?;
        let jni = env_table(self.env);
        let result = jni.CallStaticBooleanMethodA.unwrap()(self.env, self.owner, method, args.as_ptr());
        if exception_pending(self.env) { Err(()) } else { Ok(result != 0) }
    }

    unsafe fn len(&self, text: jstring) -> Result<usize, ()> {
        if text.is_null() {
            throw_new(self.env, c"java/lang/NullPointerException", c"Missing charset");
            return Err(());
        }
        Ok(env_table(self.env).GetStringLength.unwrap()(self.env, text) as usize)
    }

    unsafe fn region(&self, text: jstring, from: usize, out: &mut [u16]) -> Result<(), ()> {
        env_table(self.env).GetStringRegion.unwrap()(
            self.env, text, from.try_into().map_err(|_| ())?, out.len().try_into().map_err(|_| ())?, out.as_mut_ptr(),
        );
        if exception_pending(self.env) { Err(()) } else { Ok(()) }
    }

    unsafe fn string(&self, units: &[u16]) -> Result<jstring, ()> {
        let len = jsize::try_from(units.len()).map_err(|_| ())?;
        let text = env_table(self.env).NewString.unwrap()(self.env, units.as_ptr(), len);
        if text.is_null() { Err(()) } else { Ok(text) }
    }
}

impl Platform for NativeHost {
    type Label = jstring;
    type Error = ();

    fn shape(&mut self, label: jstring) -> Result<Shape, ()> {
        unsafe {
            let n = self.len(label)?;
            // Only short prefix/suffix reads; a large malformed label never
            // requires pinning or duplicating the Java string.
            let mut a = [0u16; 12];
            let head = &mut a[..n.min(12)];
            self.region(label, 0, head)?;
            let carrier = n > 17 && policy::same(&head[..2], b"x-");
            let mut shape = Shape {
                koi8_u: n == 6 && policy::same(head, b"koi8-u"),
                numbered_iso_prefix: n > 12 && policy::same(head, b"iso-2022-jp-"),
                ..Shape::default()
            };
            if carrier {
                let mut tail = [0u16; 17];
                self.region(label, n - 17, &mut tail)?;
                shape.iso = n > 19 && policy::same(&tail, ISO_SUFFIX);
                shape.shift = policy::same(&tail[2..], SHIFT_SUFFIX);
                shape.iphone = shape.shift && n == 23 && policy::same(&head[..8], b"x-iphone");
            }
            Ok(shape)
        }
    }

    fn supports(&mut self, label: jstring, strict: bool) -> Result<bool, ()> {
        unsafe { self.flag(c"supports", c"(Ljava/lang/String;Z)Z", &[jvalue { l: label }, jvalue { z: strict.into() }]) }
    }

    fn wrap_iso(&mut self) -> Result<(), ()> {
        let args = [jvalue { l: self.source }, jvalue { l: self.bytes }];
        self.source = unsafe { self.object(c"isoStream", c"(Ljava/io/InputStream;[B)Ljava/io/InputStream;", &args)? };
        self.bytes = null_mut();
        Ok(())
    }

    fn iso_to_shift_label(&mut self, label: jstring) -> Result<jstring, ()> {
        unsafe {
            let n = self.len(label)?;
            let stem_len = n.checked_sub(19).filter(|n| *n > 0).ok_or(())?;
            let mut output = Vec::new();
            if output.try_reserve_exact(n - 2).is_err() {
                throw_new(self.env, c"java/lang/OutOfMemoryError", c"Cannot map charset variant");
                return Err(());
            }
            output.extend([u16::from(b'x'), u16::from(b'-')]);
            output.resize(stem_len + 2, 0);
            self.region(label, 2, &mut output[2..])?;
            output.extend(SHIFT_SUFFIX.iter().copied().map(u16::from));
            self.string(&output)
        }
    }

    fn number_matches(&mut self, label: jstring) -> Result<bool, ()> {
        unsafe { self.flag(c"numberedIso", c"(Ljava/lang/String;)Z", &[jvalue { l: label }]) }
    }

    fn ascii(&mut self, label: &'static str) -> Result<jstring, ()> {
        let mut buf = [0u16; 20];
        let target = buf.get_mut(..label.len()).ok_or(())?;
        for (unit, ch) in target.iter_mut().zip(label.bytes()) { *unit = u16::from(ch); }
        unsafe { self.string(target) }
    }

    fn log_fallback(&mut self, old: jstring, new: jstring) -> Result<(), ()> {
        unsafe {
            let method = self.method(c"fallback", c"(Ljava/lang/String;Ljava/lang/String;)V")?;
            let args = [jvalue { l: old }, jvalue { l: new }];
            env_table(self.env).CallStaticVoidMethodA.unwrap()(self.env, self.owner, method, args.as_ptr());
            if exception_pending(self.env) { Err(()) } else { Ok(()) }
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_CharsetSupport_descriptorV2(
    env: *mut JNIEnv, owner: jclass,
) -> jni_sys::jobjectArray {
    let jni = env_table(env);
    let class = jni.FindClass.unwrap()(env, c"java/lang/String".as_ptr());
    if class.is_null() { return null_mut(); }
    let array = jni.NewObjectArray.unwrap()(env, policy::DESCRIPTOR.len() as jsize, class, null_mut());
    if array.is_null() { return null_mut(); }
    let mut host = NativeHost { env, owner, source: null_mut(), bytes: null_mut() };
    for (i, label) in policy::DESCRIPTOR.into_iter().enumerate() {
        let Ok(text) = host.ascii(label) else { return null_mut(); };
        jni.SetObjectArrayElement.unwrap()(env, array, i as jsize, text);
        jni.DeleteLocalRef.unwrap()(env, text);
        if exception_pending(env) { return null_mut(); }
    }
    array
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_CharsetSupport_carrierV2(
    env: *mut JNIEnv, owner: jclass, lower: jstring, message: jobject,
) -> jstring {
    let host = NativeHost { env, owner, source: null_mut(), bytes: null_mut() };
    let result = (|| {
        let mut a = [0u16; 11];
        let len = host.len(lower)?;
        if len > a.len() { return Ok(lower); }
        let units = &mut a[..len];
        host.region(lower, 0, units)?;
        let carrier_encoding = if policy::same(units, b"shift_jis") { Some("shift_jis") }
        else if policy::same(units, b"iso-2022-jp") { Some("iso-2022-jp") } else { None };
        if let Some(encoding) = carrier_encoding.filter(|_| !message.is_null()) {
            let args = [jvalue { l: message }];
            let sig = c"(Lapp/smallthings/email/legacy/mail/Message;)Ljava/lang/String;";
            let author = host.object(c"firstAuthor", sig, &args)?;
            let mut carrier = with_text(env, author, None, |units| mail_backend::mail_jis::carrier(units, false));
            if exception_pending(env) { return Err(()); }
            if carrier.is_none() {
                let mailer = host.object(c"firstMailer", sig, &args)?;
                carrier = with_text(env, mailer, None, |units| mail_backend::mail_jis::carrier(units, true));
                if exception_pending(env) { return Err(()); }
            }
            if let Some(carrier) = carrier {
                // Three ASCII components from fixed dictionaries.
                let mut units = [0u16; 40];
                let mut used = 0;
                for piece in ["x-", carrier, "-", encoding, "-2007"] {
                    for byte in piece.bytes() { units[used] = u16::from(byte); used += 1; }
                }
                return host.string(&units[..used]);
            }
        }
        Ok(lower)
    })();
    result.unwrap_or_else(|()| {
        throw_new(env, c"java/lang/IllegalStateException", c"Cannot normalize MIME charset");
        null_mut()
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_CharsetSupport_exceptionalV2(
    env: *mut JNIEnv, owner: jclass, input: jobject, bytes: jbyteArray, label: jstring, checked: jni_sys::jboolean,
) -> jstring {
    let mut host = NativeHost { env, owner, source: input, bytes };
    let result = (|| {
        let (charset, iphone) = policy::android_read(&mut host, label, checked != 0)?;
        let values = [jvalue { l: host.source }, jvalue { l: host.bytes }, jvalue { l: charset }];
        let text = host.object(c"read", c"(Ljava/io/InputStream;[BLjava/lang/String;)Ljava/lang/String;", &values)?;
        Ok(if iphone { import_iphone(env, text) } else { text })
    })();
    result.unwrap_or_else(|()| {
        throw_new(env, c"java/lang/IllegalStateException", c"Cannot decode MIME charset");
        null_mut()
    })
}
