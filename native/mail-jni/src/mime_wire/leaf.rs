//! Synchronous pull adapter for Android's existing BodyFactory. Only the
//! matching Java stream may read while that exact call is on the stack.
//! No pointer, token, or raw file handle is ever exposed to the VM.
use core::{cell::Cell, ptr};
use jni_sys::{jbyteArray, jclass, jint, jobject, JNIEnv, JNI_FALSE};
use mail_backend::message_domain::wire::Read;
use crate::buffers::{env_table, exception_pending, throw_new};

struct Pump<'a, E> {
    reader: &'a mut dyn Read<Error = E>,
    failed: bool,
}

#[derive(Clone, Copy)]
struct Active {
    stream: jobject,
    pump: *mut (),
    read: unsafe fn(*mut (), &mut [u8]) -> Option<usize>,
}

thread_local! {
    static CURRENT: Cell<Option<Active>> = const { Cell::new(None) };
}

struct Restore<'a>(&'a Cell<Option<Active>>, Option<Active>);
impl Drop for Restore<'_> {
    fn drop(&mut self) { self.0.set(self.1); }
}

unsafe fn read<E>(ptr: *mut (), output: &mut [u8]) -> Option<usize> {
    // SAFETY: the scoped guard below keeps this Pump of exactly E alive
    // during the call, and the read entry removes CURRENT before borrowing it.
    let pump = unsafe { &mut *ptr.cast::<Pump<'_, E>>() };
    if pump.failed { return None; }
    match pump.reader.read(output) {
        Ok(n) if n <= output.len() => Some(n),
        _ => { pump.failed = true; None }
    }
}

pub(super) fn with_leaf<E>(
    reader: &mut dyn Read<Error = E>, stream: jobject, run: impl FnOnce() -> bool,
) -> bool {
    let mut pump = Pump { reader, failed: false };
    let active = Active { stream, pump: ptr::from_mut(&mut pump).cast(), read: read::<E> };
    // The scope is synchronous; nested parse calls replace then restore the
    // slot. The guard clears the raw pointer before either local can expire.
    CURRENT.with(|slot| {
        let _restore = Restore(slot, slot.replace(Some(active)));
        run()
    }) && !pump.failed
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeMessage_readLeaf(
    env: *mut JNIEnv, _: jclass, stream: jobject, target: jbyteArray, offset: jint, length: jint,
) -> jint {
    unsafe {
        let jni = env_table(env);
        let result = CURRENT.with(|slot| {
            let active = slot.take()?;
            let _restore = Restore(slot, Some(active));
            if stream.is_null() || target.is_null() || offset < 0 || length <= 0 ||
                jni.IsSameObject.unwrap()(env, stream, active.stream) == JNI_FALSE {
                return None;
            }
            let mut bytes = [0u8; 8192];
            let limit = bytes.len().min(length as usize);
            let n = (active.read)(active.pump, &mut bytes[..limit])?;
            if exception_pending(env) { return None; }
            if n == 0 { return Some(-1); }
            jni.SetByteArrayRegion.unwrap()(env, target, offset, n as jint, bytes.as_ptr().cast());
            Some(n as jint)
        });
        result.unwrap_or_else(|| {
            throw_new(env, c"java/io/IOException", c"Inactive or failed MIME leaf stream");
            -1
        })
    }
}
