//! Android supplies SHA-256. Feed it complete blocks of UTF-16BE, never
//! GetStringChars on a message or UTF-8 replacement of malformed input.
use crate::buffers::{env_table, exception_pending, throw_new};
use crate::jvm_text::{finish, write};
use jni_sys::{jboolean, jbyteArray, jint, jlong, jmethodID, jobject, jobjectArray, jstring, jvalue, JNIEnv, JNI_TRUE};
use mail_backend::reader_extract::cache_keys::{self as keys, Palette, Part};
use std::ptr::{null, null_mut};

struct Stream {
    env: *mut JNIEnv, sha: jobject, update: jmethodID, digest: jmethodID,
    words: [u16; 4096], used: usize, block: jbyteArray, capacity: usize,
}

impl Stream {
    // All references are scoped to this synchronous native call.
    unsafe fn new(env: *mut JNIEnv, sha: jobject) -> Option<Self> {
        if sha.is_null() { return None; }
        let jni = env_table(env);
        let class = jni.GetObjectClass.unwrap()(env, sha);
        if class.is_null() { return None; }
        let update = jni.GetMethodID.unwrap()(env, class, c"update".as_ptr(), c"([BII)V".as_ptr());
        if update.is_null() { return None; }
        let digest = jni.GetMethodID.unwrap()(env, class, c"digest".as_ptr(), c"()[B".as_ptr());
        if digest.is_null() { return None; }
        Some(Self { env, sha, update, digest, words: [0; 4096], used: 0, block: null_mut(), capacity: 0 })
    }

    unsafe fn flush(&mut self) -> Option<()> {
        if self.used == 0 { return Some(()); }
        let env = self.env;
        let jni = env_table(env);
        if self.capacity < self.used {
            if !self.block.is_null() { jni.DeleteLocalRef.unwrap()(env, self.block); }
            self.block = jni.NewByteArray.unwrap()(env, (2 * self.used) as jint);
            if self.block.is_null() { return None; }
            self.capacity = self.used;
        }
        let len = (2 * self.used) as jint;
        jni.SetByteArrayRegion.unwrap()(env, self.block, 0, len, self.words.as_ptr().cast());
        if exception_pending(env) { return None; }
        let args = [jvalue { l: self.block }, jvalue { i: 0 }, jvalue { i: len }];
        jni.CallVoidMethodA.unwrap()(env, self.sha, self.update, args.as_ptr());
        if exception_pending(env) { return None; }
        self.used = 0;
        Some(())
    }

    unsafe fn append(&mut self, words: &[u16]) -> Option<()> {
        if self.used + words.len() > self.words.len() { self.flush()?; }
        self.words[self.used..self.used + words.len()].copy_from_slice(words);
        self.used += words.len();
        Some(())
    }

    unsafe fn text(&mut self, text: jstring, framed: bool) -> Option<()> {
        if text.is_null() { return None; }
        let env = self.env;
        let jni = env_table(env);
        let length = jni.GetStringLength.unwrap()(env, text);
        if framed { self.append(&keys::number(length.into()))?; }
        let mut at = 0;
        while at < length {
            if self.used == self.words.len() { self.flush()?; }
            let n = ((length - at) as usize).min(self.words.len() - self.used);
            let dest = &mut self.words[self.used..self.used + n];
            jni.GetStringRegion.unwrap()(env, text, at, n as jint, dest.as_mut_ptr());
            if exception_pending(env) { return None; }
            for unit in dest { *unit = unit.to_be(); }
            self.used += n;
            at += n as jint;
        }
        Some(())
    }

    unsafe fn emit(&mut self, part: Part<jstring>, classes: jobjectArray) -> Option<()> {
        match part {
            Part::Number(value) => self.append(&keys::number(value)),
            Part::Label(tag) => {
                self.append(&keys::number(tag.encode_utf16().count() as i64))?;
                for unit in tag.encode_utf16() { self.append(&[unit.to_be()])?; }
                Some(())
            }
            Part::Raw(text) => self.text(text, false),
            Part::Field(text) => self.text(text, true),
            Part::Class(index) => {
                let jni = env_table(self.env);
                let text = jni.GetObjectArrayElement.unwrap()(self.env, classes, index);
                if text.is_null() { return None; }
                let result = self.text(text, true);
                jni.DeleteLocalRef.unwrap()(self.env, text);
                result
            }
        }
    }

    unsafe fn end(&mut self) -> Option<jbyteArray> {
        self.flush()?;
        let jni = env_table(self.env);
        let bytes = jni.CallObjectMethodA.unwrap()(self.env, self.sha, self.digest, null());
        if exception_pending(self.env) || bytes.is_null() { return None; }
        (jni.GetArrayLength.unwrap()(self.env, bytes) == 32).then_some(bytes)
    }

    unsafe fn segment(&mut self, parts: &[Part<jstring>]) -> Option<[u8; 32]> {
        for &part in parts { self.emit(part, null_mut())?; }
        let bytes = self.end()?;
        let mut out = [0; 32];
        let jni = env_table(self.env);
        jni.GetByteArrayRegion.unwrap()(self.env, bytes, 0, 32, out.as_mut_ptr().cast());
        jni.DeleteLocalRef.unwrap()(self.env, bytes);
        (!exception_pending(self.env)).then_some(out)
    }
}

unsafe fn signature(env: *mut JNIEnv, sha: jobject, feed: impl FnOnce(&mut Stream) -> Option<()>) -> jbyteArray {
    Stream::new(env, sha).and_then(|mut h| { feed(&mut h)?; h.end() }).unwrap_or_else(|| {
        throw_new(env, c"java/lang/IllegalStateException", c"Reader digest unavailable");
        null_mut()
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_html_cleaner_ReaderKeys_pathV1(
    env: *mut JNIEnv, _: jobject, sha: jobject, account: jstring, has_folder: jboolean,
    folder: jlong, id: jlong, uid: jstring,
) -> jstring {
    finish(env, Stream::new(env, sha).and_then(|mut h| {
        let path = keys::path(account, (has_folder == JNI_TRUE).then_some(folder),
            (!uid.is_null()).then_some((id, uid)), |parts| h.segment(parts))?;
        write(env, path)
    }))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_html_cleaner_ReaderKeys_contentV1(
    env: *mut JNIEnv, _: jobject, sha: jobject, source: jstring,
) -> jstring {
    finish(env, Stream::new(env, sha).and_then(|mut h| {
        let mut result = String::with_capacity(64);
        keys::hex(&mut result, &h.segment(&[Part::Raw(source)])?);
        write(env, result)
    }))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_html_cleaner_ReaderKeys_projectedV1(
    env: *mut JNIEnv, _: jobject, sha: jobject, name: jstring, format: jint, revision: jlong, root: jlong,
    zoom: jint, fit: jboolean, dark: jboolean, original: jboolean, background: jint, ink: jint, muted: jint,
    link: jint, quote: jstring, canvas: jstring, source: jstring,
) -> jbyteArray {
    signature(env, sha, |h| {
        let palette = Palette { zoom, fit: fit == JNI_TRUE, dark: dark == JNI_TRUE, original: original == JNI_TRUE,
            background, ink, muted, link, quote, canvas };
        for part in keys::projected(name, format, revision, root, palette, source) { h.emit(part, null_mut())?; }
        Some(())
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_html_cleaner_ReaderKeys_canonicalV1(
    env: *mut JNIEnv, _: jobject, sha: jobject, name: jstring, revision: jlong, root: jlong, head: jstring,
    prefix: jstring, classes: jobjectArray, source_digest: jstring,
) -> jbyteArray {
    signature(env, sha, |h| {
        if classes.is_null() { return None; }
        let count = env_table(env).GetArrayLength.unwrap()(env, classes);
        keys::canonical(name, revision, root, head, (!prefix.is_null()).then_some(prefix), count, source_digest,
            |part| h.emit(part, classes))
    })
}
