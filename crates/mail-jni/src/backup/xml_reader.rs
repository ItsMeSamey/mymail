//! Only closed grammar IDs and callback-local opaque refs cross JNI.
use crate::buffers::{env_table, exception_pending, throw_new};
use core::ptr::null_mut;
use jni_sys::{jint, jmethodID, jobject, jvalue, JNIEnv};
use mail_backend::settings_session::backup::xml::reader::{self, Admission, Effect, Port};

struct JvmPort {
    env: *mut JNIEnv,
    adapter: jobject,
    next: jmethodID,
    effect: jmethodID,
    probe: jmethodID,
}

impl JvmPort {
    unsafe fn bind(env: *mut JNIEnv, adapter: jobject) -> Option<Self> {
        let jni = env_table(env);
        let class = jni.GetObjectClass.unwrap()(env, adapter);
        if class.is_null() { return None; }
        let result = (|| {
            let next = jni.GetMethodID.unwrap()(env, class, c"next".as_ptr(), c"(Ljava/lang/Object;)I".as_ptr());
            if next.is_null() { return None; }
            let effect = jni.GetMethodID.unwrap()(env, class, c"effect".as_ptr(),
                c"(ILjava/lang/Object;ILjava/lang/Object;)Ljava/lang/Object;".as_ptr());
            if effect.is_null() { return None; }
            let probe = jni.GetMethodID.unwrap()(env, class, c"probe".as_ptr(), c"(Ljava/lang/Object;I)I".as_ptr());
            if probe.is_null() { return None; }
            Some(Self { env, adapter, next, effect, probe })
        })();
        jni.DeleteLocalRef.unwrap()(env, class);
        result
    }
    fn probe(&self, frame: jobject, field: jint) -> Option<jint> {
        unsafe {
            let jni = env_table(self.env);
            let args = [jvalue { l: frame }, jvalue { i: field }];
            let result = jni.CallIntMethodA.unwrap()(self.env, self.adapter, self.probe, args.as_ptr());
            (!exception_pending(self.env)).then_some(result)
        }
    }
}

impl Port for JvmPort {
    type Ref = jobject;
    fn next(&mut self, scope: Option<jobject>) -> Option<i32> {
        unsafe {
            let jni = env_table(self.env);
            let arg = jvalue { l: scope.unwrap_or(null_mut()) };
            let event = jni.CallIntMethodA.unwrap()(self.env, self.adapter, self.next, &arg);
            (!exception_pending(self.env)).then_some(event)
        }
    }
    fn effect(&mut self, effect: Effect, frame: Option<jobject>, field: i32, value: Option<jobject>)
        -> Option<Option<jobject>>
    {
        unsafe {
            let jni = env_table(self.env);
            let args = [jvalue { i: effect as jint }, jvalue { l: frame.unwrap_or(null_mut()) },
                jvalue { i: field }, jvalue { l: value.unwrap_or(null_mut()) }];
            let result = jni.CallObjectMethodA.unwrap()(self.env, self.adapter, self.effect, args.as_ptr());
            (!exception_pending(self.env)).then_some((!result.is_null()).then_some(result))
        }
    }
    fn admit(&mut self, frame: jobject) -> Option<Admission> {
        Some(match self.probe(frame, -1)? { 0 => Admission::Read, 1 => Admission::Skip, 2 => Admission::Leave, _ => return None })
    }
    fn occupied(&mut self, frame: jobject, field: i32) -> Option<bool> {
        self.probe(frame, field).map(|yes| yes != 0)
    }
    fn push(&mut self) -> Option<()> {
        unsafe { (env_table(self.env).PushLocalFrame.unwrap()(self.env, 8) >= 0).then_some(()) }
    }
    fn pop(&mut self, result: Option<jobject>) -> Option<jobject> {
        let value = unsafe { env_table(self.env).PopLocalFrame.unwrap()(self.env, result.unwrap_or(null_mut())) };
        (!value.is_null()).then_some(value)
    }
    fn discard(&mut self, value: jobject) {
        unsafe { env_table(self.env).DeleteLocalRef.unwrap()(self.env, value); }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_preferences_XmlSettingsParser_parseV1(
    env: *mut JNIEnv, adapter: jobject,
) -> jobject {
    if let Some(result) = JvmPort::bind(env, adapter).and_then(|mut port| reader::parse(&mut port)) { return result; }
    throw_new(env, c"java/lang/IllegalStateException", c"Cannot decode settings document");
    null_mut()
}
