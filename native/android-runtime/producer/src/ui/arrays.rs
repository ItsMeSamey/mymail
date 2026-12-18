//! Local JNI borrows, only from an entry point's live environment and arguments.
//! Release on every early return, including when a later JNI allocation throws.
#![allow(dead_code)] // The producer selects a subset of the UI modules.
use jni_sys::*;
use std::ptr::null_mut;

pub unsafe fn ints(env: *mut JNIEnv, words: &[jint]) -> jintArray {
    let j = &**env;
    let n = words.len() as jsize;
    let array = j.NewIntArray.unwrap()(env, n);
    if !array.is_null() && n != 0 {
        j.SetIntArrayRegion.unwrap()(env, array, 0, n, words.as_ptr());
    }
    array
}

macro_rules! elements {
    ($name:ident, $array:ty, $item:ty, $get:ident, $release:ident) => {
        pub struct $name {
            env: *mut JNIEnv, array: $array, mode: jint,
            pub ptr: *mut $item, pub len: jsize,
        }
        impl $name {
            // Null / empty values are valid only for optional input spans.
            pub unsafe fn borrow(env: *mut JNIEnv, array: $array) -> Option<Self> {
                let j = &**env;
                let len = if array.is_null() { 0 } else { j.GetArrayLength.unwrap()(env, array) };
                let ptr = if len == 0 { null_mut() } else { j.$get.unwrap()(env, array, null_mut()) };
                if len != 0 && ptr.is_null() { return None; }
                Some(Self { env, array, ptr, len, mode: JNI_ABORT })
            }
            pub fn commit(&mut self) { self.mode = 0; }
        }
        impl Drop for $name {
            fn drop(&mut self) {
                if !self.ptr.is_null() {
                    unsafe { (**self.env).$release.unwrap()(self.env, self.array, self.ptr, self.mode) }
                }
            }
        }
    };
}
elements!(Longs, jlongArray, jlong, GetLongArrayElements, ReleaseLongArrayElements);
elements!(Ints, jintArray, jint, GetIntArrayElements, ReleaseIntArrayElements);
elements!(Bytes, jbyteArray, jbyte, GetByteArrayElements, ReleaseByteArrayElements);

pub unsafe fn frame(env: *mut JNIEnv, n: jint, fill: impl FnOnce(*mut jlong) -> bool) -> jlongArray {
    if n <= 0 { return null_mut(); }
    let array = (**env).NewLongArray.unwrap()(env, n);
    if array.is_null() { return null_mut(); }
    let Some(mut out) = Longs::borrow(env, array) else { return null_mut() };
    if !fill(out.ptr) { return null_mut(); }
    out.commit();
    array
}

/// The SDK borrows the host synchronously while Android resolves a color or
/// shapes/measures a real control. No view, JNIEnv or local ref is retained.
pub struct Callback {
    pub env: *mut JNIEnv,
    pub view: jobject,
    pub method: jmethodID,
}

impl Callback {
    pub unsafe fn lookup(env: *mut JNIEnv, view: jobject, name: &std::ffi::CStr, signature: &std::ffi::CStr) -> Option<Self> {
        if view.is_null() { return None; }
        let j = &**env;
        let class = j.GetObjectClass.unwrap()(env, view);
        if class.is_null() { return None; }
        let method = j.GetMethodID.unwrap()(env, class, name.as_ptr(), signature.as_ptr());
        j.DeleteLocalRef.unwrap()(env, class);
        if method.is_null() { return None; }
        Some(Self { env, view, method })
    }

    pub fn context(&mut self) -> *mut std::ffi::c_void {
        (self as *mut Self).cast()
    }

    pub unsafe fn measure(&self, index: jint, w: jint, h: jint) -> Option<u64> {
        let j = &**self.env;
        if j.ExceptionCheck.unwrap()(self.env) != 0 { return None; }
        let args = [jvalue { i: index }, jvalue { i: w }, jvalue { i: h }];
        let size = j.CallLongMethodA.unwrap()(self.env, self.view, self.method, args.as_ptr());
        (j.ExceptionCheck.unwrap()(self.env) == 0).then_some(size as u64)
    }
}

pub extern "C" fn measure_child(context: *mut std::ffi::c_void, index: i32, width: u32, height: u32) -> u64 {
    unsafe { (&*context.cast::<Callback>()).measure(index, width as i32, height as i32).unwrap_or(0) }
}

pub unsafe fn sized(env: *mut JNIEnv, array: jarray, size: jsize) -> bool {
    !array.is_null() && (**env).GetArrayLength.unwrap()(env, array) == size
}

pub unsafe fn raise(env: *mut JNIEnv, kind: &std::ffi::CStr, message: &std::ffi::CStr) {
    let j = &**env;
    if j.ExceptionCheck.unwrap()(env) != 0 { return; }
    let class = j.FindClass.unwrap()(env, kind.as_ptr());
    if !class.is_null() {
        j.ThrowNew.unwrap()(env, class, message.as_ptr());
        j.DeleteLocalRef.unwrap()(env, class);
    }
}
