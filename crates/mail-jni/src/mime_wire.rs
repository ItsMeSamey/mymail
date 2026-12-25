//! Streaming wire import. One reusable JNI input buffer per message. The
//! original Java source and body factories remain caller-owned. No attachment
//! is materialized in Rust, no path is opened here, and no provider is called.
mod leaf;
mod packed;

use core::{ffi::CStr, ptr::null_mut};
use jni_sys::{jboolean, jbyteArray, jclass, jint, jmethodID, jobject, jobjectArray, jstring, jvalue, JNIEnv, JNI_ABORT};
use mail_backend::message_domain::wire::{self, Body, BodyFactory, BodyInfo, Config, Read, Segment};
use crate::buffers::{env_table, exception_pending, throw_new};

#[derive(Clone, Copy)]
pub(super) struct Vm(pub(super) *mut JNIEnv);

impl Vm {
    pub(super) fn check(self) -> Result<(), ()> {
        if unsafe { exception_pending(self.0) } { Err(()) } else { Ok(()) }
    }

    fn method(self, class: jclass, name: &CStr, sig: &CStr) -> Result<jmethodID, ()> {
        let method = unsafe {
            env_table(self.0).GetMethodID.unwrap()(self.0, class, name.as_ptr(), sig.as_ptr())
        };
        if method.is_null() { Err(()) } else { Ok(method) }
    }

    pub(super) fn frame<T>(self, run: impl FnOnce() -> Result<T, ()>) -> Result<T, ()> {
        self.check()?;
        unsafe {
            let jni = env_table(self.0);
            if jni.PushLocalFrame.unwrap()(self.0, 8) < 0 { return Err(()); }
            let result = run();
            jni.PopLocalFrame.unwrap()(self.0, null_mut());
            result
        }
    }

    pub(super) fn text(self, value: &str) -> Result<jstring, ()> {
        self.text_into(value, &mut Vec::new())
    }

    fn text_into(self, value: &str, units: &mut Vec<u16>) -> Result<jstring, ()> {
        units.clear();
        units.try_reserve_exact(value.len()).map_err(|_| ())?;
        units.extend(value.encode_utf16());
        let count = jint::try_from(units.len()).map_err(|_| ())?;
        let result = unsafe { env_table(self.0).NewString.unwrap()(self.0, units.as_ptr(), count) };
        if result.is_null() { Err(()) } else { Ok(result) }
    }

    pub(super) fn bytes(self, data: &[u8]) -> Result<jbyteArray, ()> {
        let size = jint::try_from(data.len()).map_err(|_| ())?;
        unsafe {
            let jni = env_table(self.0);
            let array = jni.NewByteArray.unwrap()(self.0, size);
            if array.is_null() { return Err(()); }
            if size > 0 {
                jni.SetByteArrayRegion.unwrap()(self.0, array, 0, size, data.as_ptr().cast());
                self.check()?;
            }
            Ok(array)
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeMultipart_writeFrames(
    env: *mut JNIEnv, owner: jclass, sink: jobject, parts: jobject, boundary: jbyteArray,
    count: jint, preamble: jboolean,
) {
    let vm = Vm(env);
    let result = (|| unsafe {
        if sink.is_null() || parts.is_null() || boundary.is_null() || count < 0 { return Err(()); }
        let jni = env_table(env);
        let method = jni.GetStaticMethodID.unwrap()(env, owner, c"frame".as_ptr(),
            c"(Ljava/io/OutputStream;Ljava/util/Iterator;[BIIZ)V".as_ptr());
        if method.is_null() { return Err(()); }
        let n = jni.GetArrayLength.unwrap()(env, boundary);
        if n > jint::MAX / 2 - 6 { return Err(()); }
        let array = {
            let mut raw = Vec::<u8>::new();
            raw.try_reserve_exact(n as usize).map_err(|_| ())?;
            raw.resize(n as usize, 0);
            if n > 0 {
                jni.GetByteArrayRegion.unwrap()(env, boundary, 0, n, raw.as_mut_ptr().cast());
                vm.check()?;
            }
            mail_backend::mime_transfer::MultipartFrames::new(&raw, count as usize, preamble != 0).ok_or(())?
        };
        let data = vm.bytes(array.bytes())?;
        array.visit(|range, child| {
            let args = [jvalue { l: sink }, jvalue { l: parts }, jvalue { l: data },
                jvalue { i: range.start as jint }, jvalue { i: range.len() as jint },
                jvalue { z: child.is_some() as jboolean }];
            jni.CallStaticVoidMethodA.unwrap()(env, owner, method, args.as_ptr());
            vm.check()
        })
    })();
    if result.is_err() {
        unsafe { throw_new(env, c"java/io/IOException", c"Could not write MIME multipart"); }
    }
}

struct Source {
    vm: Vm, source: jobject, scratch: jbyteArray, read: jmethodID,
}

const PENDING_SPACE_LIMIT: usize = 16 * 1024;

// The stream drains output[..written] before every refill. The remaining
// undecided QP whitespace lives immediately after that prefix, never inside
// the array passed to source.read(). No native state outlives the call.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeMessage_decodeFragmentV2(
    env: *mut JNIEnv, _: jclass, input: jbyteArray, count: jint, base64: jboolean,
    state: jni_sys::jintArray, previous: jbyteArray,
) -> jbyteArray {
    use mail_backend::message_domain::transfer::DisplayDecoder;
    const BLOCK: usize = 4096;
    // Count retained blanks as well as emitted bytes. QP can expand each LF
    // to CRLF, plus an incomplete escape carried over from the prior call.
    const MAX_FRAME: jint = (PENDING_SPACE_LIMIT + 2 * BLOCK + 4) as jint;
    let vm = Vm(env);
    let result = (|| -> Result<jbyteArray, ()> {
        if input.is_null() || state.is_null() || !(-1..=BLOCK as jint).contains(&count) {
            return Err(());
        }
        let jni = unsafe { env_table(env) };
        let mut snapshot = [0; 5];
        unsafe { jni.GetIntArrayRegion.unwrap()(env, state, 0, 5, snapshot.as_mut_ptr()); }
        vm.check()?;
        let [second, phase, column, held, offset] = snapshot;
        let capacity = if previous.is_null() { 0 } else {
            unsafe { jni.GetArrayLength.unwrap()(env, previous) }
        };
        if !(0..=PENDING_SPACE_LIMIT as jint).contains(&held) || !(0..=(capacity - held)).contains(&offset) {
            return Err(());
        }
        let mut decoder = DisplayDecoder { quantum: [second, phase, column], blanks: Vec::new() };
        let mut block = [0u8; BLOCK];
        if held != 0 {
            decoder.blanks.try_reserve_exact(held as usize).map_err(|_| ())?;
            decoder.blanks.resize(held as usize, 0);
            unsafe { jni.GetByteArrayRegion.unwrap()(env, previous, offset, held, decoder.blanks.as_mut_ptr().cast()); }
            vm.check()?;
        }
        let n = count.max(0);
        if n != 0 {
            unsafe { jni.GetByteArrayRegion.unwrap()(env, input, 0, n, block.as_mut_ptr().cast()); }
            vm.check()?;
        }
        let limit = held as usize + 2 * n as usize + 4;
        let mut decoded = Vec::new();
        // At most three carried sextets in addition to this block.
        let reserve = if base64 != 0 { 3 * n as usize / 4 + 3 } else { limit };
        decoded.try_reserve_exact(reserve).map_err(|_| ())?;
        decoder.feed(&block[..n as usize], base64 != 0, count < 0, PENDING_SPACE_LIMIT,
            &mut decoded, limit).map_err(|_| ())?;
        let written = decoded.len() as jint;
        let pending = decoder.blanks.len() as jint;
        let needed = written + pending;
        let output = if needed <= capacity {
            previous
        } else {
            let initial = if base64 != 0 { 3 * BLOCK / 4 + 3 } else { BLOCK };
            let size = needed.max(initial as jint).max(capacity * 2).min(MAX_FRAME);
            if size < needed { return Err(()); }
            let array = unsafe { jni.NewByteArray.unwrap()(env, size) };
            if array.is_null() { return Err(()); }
            array
        };
        unsafe {
            if written != 0 {
                jni.SetByteArrayRegion.unwrap()(env, output, 0, written, decoded.as_ptr().cast());
                vm.check()?;
            }
            if pending != 0 {
                jni.SetByteArrayRegion.unwrap()(env, output, written, pending, decoder.blanks.as_ptr().cast());
                vm.check()?;
            }
            snapshot[..3].copy_from_slice(&decoder.quantum);
            snapshot[3] = pending;
            snapshot[4] = written;
            jni.SetIntArrayRegion.unwrap()(env, state, 0, 5, snapshot.as_ptr());
            vm.check()?;
        }
        Ok(output)
    })();
    result.unwrap_or_else(|_| {
        unsafe { throw_new(env, c"java/io/IOException", c"Could not decode MIME body"); }
        null_mut()
    })
}

impl Source {
    fn new(vm: Vm, source: jobject) -> Result<Self, ()> {
        if source.is_null() { return Err(()); }
        unsafe {
            let jni = env_table(vm.0);
            let class = jni.GetObjectClass.unwrap()(vm.0, source);
            if class.is_null() { return Err(()); }
            let scratch = jni.NewByteArray.unwrap()(vm.0, 8192);
            if scratch.is_null() { return Err(()); }
            Ok(Self { vm, source, scratch, read: vm.method(class, c"read", c"([BII)I")? })
        }
    }
}

// One destination array per operation; a null output requests count only.
fn block_writer(vm: Vm, output: jobject) -> Result<impl FnMut(&[u8]) -> Result<(), ()>, ()> {
    let env = vm.0;
    let jni = unsafe { env_table(env) };
    let sink = if output.is_null() { None } else {
        let class = unsafe { jni.GetObjectClass.unwrap()(env, output) };
        if class.is_null() { return Err(()); }
        let method = vm.method(class, c"write", c"([BII)V")?;
        let bytes = unsafe { jni.NewByteArray.unwrap()(env, 8192) };
        if bytes.is_null() { return Err(()); }
        Some((method, bytes))
    };
    Ok(move |chunk: &[u8]| {
        let Some((method, bytes)) = sink else { return Ok(()) };
        if chunk.len() > 8192 { return Err(()); }
        let n = chunk.len() as jint;
        unsafe {
            jni.SetByteArrayRegion.unwrap()(env, bytes, 0, n, chunk.as_ptr().cast());
            vm.check()?;
            let args = [jvalue { l: bytes }, jvalue { i: 0 }, jvalue { i: n }];
            jni.CallVoidMethodA.unwrap()(env, output, method, args.as_ptr());
            vm.check()
        }
    })
}

// No native handle escapes. The encoded source and decoded sink never
// share a Java buffer. Counting doesn't allocate any Java output arrays.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeMessage_decodeStored(
    env: *mut JNIEnv, _: jclass, input: jobject, output: jobject, base64: jboolean,
) -> jni_sys::jlong {
    let vm = Vm(env);
    let result = (|| -> Result<i64, ()> {
        let mut source = Source::new(vm, input)?;
        let sink = block_writer(vm, output)?;
        let encoding = if base64 != 0 { "base64" } else { "quoted-printable" };
        let size = wire::copy_decoded(&mut source, encoding, PENDING_SPACE_LIMIT, sink).map_err(|_| ())?;
        i64::try_from(size).map_err(|_| ())
    })();
    result.unwrap_or_else(|_| {
        unsafe { throw_new(env, c"java/io/IOException", c"Could not decode stored body"); }
        -1
    })
}

impl Read for Source {
    type Error = ();
    fn read(&mut self, output: &mut [u8]) -> Result<usize, ()> {
        if output.is_empty() { return Ok(0); }
        self.vm.check()?;
        let env = self.vm.0;
        let limit = output.len().min(8192) as jint;
        unsafe {
            let jni = env_table(env);
            let args = [jvalue { l: self.scratch }, jvalue { i: 0 }, jvalue { i: limit }];
            let n = jni.CallIntMethodA.unwrap()(env, self.source, self.read, args.as_ptr());
            self.vm.check()?;
            if n == -1 { return Ok(0); }
            if n <= 0 || n > limit {
                throw_new(env, c"java/io/IOException", c"Invalid MIME source read count");
                return Err(());
            }
            jni.GetByteArrayRegion.unwrap()(env, self.scratch, 0, n, output.as_mut_ptr().cast());
            self.vm.check()?;
            Ok(n as usize)
        }
    }
}

enum Stored { Leaf(jint), Framing(Vec<u8>) }

struct Builder {
    vm: Vm, object: jobject,
    open: jmethodID, leaf: jmethodID, part: jmethodID, header: jmethodID,
    leaves: jint, framing_left: usize, current: Option<Vec<u8>>,
    header_units: Vec<u16>,
}

impl Builder {
    fn call(&self, id: jmethodID, args: &[jvalue]) -> Result<(), ()> {
        unsafe { env_table(self.vm.0).CallVoidMethodA.unwrap()(self.vm.0, self.object, id, args.as_ptr()); }
        self.vm.check()
    }

    fn leaf<E>(&mut self, info: BodyInfo<'_>, reader: &mut dyn Read<Error = E>) -> Result<Stored, ()> {
        self.vm.frame(|| {
            let env = self.vm.0;
            let stream = unsafe {
                env_table(env).CallObjectMethodA.unwrap()(env, self.object, self.open, core::ptr::null())
            };
            self.vm.check()?;
            if stream.is_null() { return Err(()); }
            let args = [jvalue { l: self.vm.text(info.encoding)? },
                jvalue { l: self.vm.text(info.media_type)? }, jvalue { l: stream }];
            if !leaf::with_leaf(reader, stream, || self.call(self.leaf, &args).is_ok()) {
                return Err(());
            }
            let index = self.leaves;
            self.leaves += 1;
            Ok(Stored::Leaf(index))
        })
    }

    fn segment(&self, value: &Option<Stored>) -> Result<jbyteArray, ()> {
        match value {
            None => Ok(null_mut()),
            Some(Stored::Framing(bytes)) => self.vm.bytes(bytes),
            Some(Stored::Leaf(_)) => Err(()),
        }
    }

    fn publish(&mut self, part: wire::Part<Stored>) -> Result<(), ()> {
        self.vm.frame(|| {
            let parent = part.parent.map_or(-1, |id| id.0 as jint);
            let (leaf, media, boundary, before, after) = match &part.body {
                Body::Multipart { boundary, preamble, epilogue, .. } => (
                    -1, self.vm.text(&part.descriptor.media_type)?, self.vm.text(boundary)?,
                    self.segment(preamble)?, self.segment(epilogue)?,
                ),
                Body::Leaf(Stored::Leaf(index)) => (*index, null_mut(), null_mut(), null_mut(), null_mut()),
                Body::Leaf(_) => return Err(()),
                _ => (-1, null_mut(), null_mut(), null_mut(), null_mut()),
            };
            self.call(self.part, &[jvalue { i: parent }, jvalue { i: leaf },
                jvalue { l: media }, jvalue { l: boundary }, jvalue { l: before }, jvalue { l: after }])
        })?;
        part.visit_raw_fields(|name, record| self.field(name, record))
    }

    fn field(&mut self, name: &str, record: &[u8]) -> Result<(), ()> {
        // Size is a scratch limit only, never an admission limit. NewString
        // copies UTF-16 units (including NUL, BOM and surrogate pairs) before
        // scratch reuse. Android retains its exact malformed-input policy.
        const SHORT: usize = 1024;
        let vm = self.vm;
        vm.frame(|| {
            let name = if name.len() <= SHORT {
                vm.text_into(name, &mut self.header_units)?
            } else {
                vm.text(name)?
            };
            let valid = match record.len() {
                0..=SHORT => core::str::from_utf8(record).ok(),
                _ => None,
            };
            let (text, bytes) = match valid {
                Some(value) => (vm.text_into(value, &mut self.header_units)?, null_mut()),
                None => (null_mut(), vm.bytes(record)?),
            };
            self.call(self.header, &[jvalue { l: name }, jvalue { l: text }, jvalue { l: bytes }])
        })
    }
}

impl BodyFactory for Builder {
    type Body = Stored;
    type Error = ();
    // Up to 64 nested message layers: bound retained undecided bytes
    // separately from ordinary payload (which streams without this cap).
    fn pending_space_limit(&self) -> usize { PENDING_SPACE_LIMIT }
    fn begin_message(&mut self) -> Result<(), ()> { Ok(()) }
    fn pull_leaf<E>(&mut self, info: BodyInfo<'_>, input: &mut dyn Read<Error = E>)
        -> Option<Result<Stored, ()>> {
        Some(self.leaf(info, input))
    }
    fn begin_body(&mut self, info: BodyInfo<'_>) -> Result<(), ()> {
        if info.segment == Segment::Leaf || self.current.is_some() { return Err(()); }
        self.current = Some(Vec::new());
        Ok(())
    }
    fn write_body(&mut self, bytes: &[u8]) -> Result<(), ()> {
        let pending = self.current.as_mut().ok_or(())?;
        self.framing_left = self.framing_left.checked_sub(bytes.len()).ok_or(())?;
        pending.try_reserve(bytes.len()).map_err(|_| ())?;
        pending.extend_from_slice(bytes);
        Ok(())
    }
    fn finish_body(&mut self) -> Result<Stored, ()> {
        self.current.take().map(Stored::Framing).ok_or(())
    }
    fn discard_body(&mut self, _: Stored) -> Result<(), ()> { Ok(()) }
    fn commit_message(&mut self) -> Result<(), ()> { self.vm.check() }
    // The enclosing Java finally owns rollback even after successful parsing,
    // e.g. a VM allocation failure during materialization of the last header.
    fn abort_message(&mut self) { self.current = None; }
}

unsafe fn parse(env: *mut JNIEnv, input: jobject, owner: jobject, profile: jint) -> Result<(), ()> {
    if input.is_null() || owner.is_null() { return Err(()); }
    let vm = Vm(env);
    let jni = unsafe { env_table(env) };
    let mut source = Source::new(vm, input)?;
    let class = unsafe { jni.GetObjectClass.unwrap()(env, owner) };
    if class.is_null() { return Err(()); }
    let mut config = Config::default();
    match profile {
        0 => {}
        1 => config.recursion = wire::Recursion::ExceptAttachedMessages,
        _ => return Err(()),
    }
    let mut builder = Builder {
        vm, object: owner, leaves: 0, current: None, framing_left: config.max_header_bytes,
        open: vm.method(class, c"openLeaf", c"()Ljava/io/InputStream;")?,
        leaf: vm.method(class, c"leaf", c"(Ljava/lang/String;Ljava/lang/String;Ljava/io/InputStream;)V")?,
        part: vm.method(class, c"part", c"(IILjava/lang/String;Ljava/lang/String;[B[B)V")?,
        header: vm.method(class, c"header", c"(Ljava/lang/String;Ljava/lang/String;[B)V")?,
        header_units: Vec::new(),
    };
    // One bounded pass. Framing completeness is not transport completeness;
    // a partial fetch can legitimately end before a multipart closing line.
    let message = wire::parse(&mut source, &mut builder, config).map_err(|_| ())?;
    for part in message.parts { builder.publish(part)?; }
    Ok(())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeMessage_parseWire(
    env: *mut JNIEnv, _: jclass, source: jobject, builder: jobject, profile: jint,
) -> jboolean {
    unsafe { parse(env, source, builder, profile).is_ok() as jboolean }
}


unsafe fn read_stored<T>(vm: Vm, source: jbyteArray, parse: impl FnOnce(&[u8]) -> Result<T, ()>) -> Result<T, ()> {
    let jni = env_table(vm.0);
    let size = usize::try_from(jni.GetArrayLength.unwrap()(vm.0, source)).map_err(|_| ())?;
    if size == 0 { return parse(&[]); }
    let input = jni.GetByteArrayElements.unwrap()(vm.0, source, null_mut());
    if input.is_null() { return Err(()); }
    let plan = parse(core::slice::from_raw_parts(input.cast(), size));
    // The platform or collector may reenter JNI; never retain the blob borrow across emission.
    jni.ReleaseByteArrayElements.unwrap()(vm.0, source, input, JNI_ABORT);
    plan
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_message_MessageHeaderParser_visitStoredV2(
    env: *mut JNIEnv, owner: jobject, source: jbyteArray, collector: jobject, thread_fields: jobjectArray,
) -> jboolean {
    let vm = Vm(env);
    let visit = || -> Result<(), ()> {
        if owner.is_null() || source.is_null() || collector.is_null() == thread_fields.is_null() { return Err(()); }
        let jni = env_table(env);
        if !thread_fields.is_null() {
            if jni.GetArrayLength.unwrap()(env, thread_fields) != 2 { return Err(()); }
            let plan = read_stored(vm, source, wire::stored_thread_spans)?;
            if plan.iter().all(Option::is_none) { return Ok(()); }
            let class = jni.GetObjectClass.unwrap()(env, owner);
            if class.is_null() { return Err(()); }
            let decode = vm.method(class, c"decodeStored", c"([BII)Ljava/lang/String;")?;
            for (slot, span) in plan.into_iter().enumerate() {
                let Some(span) = span else { continue; };
                vm.frame(|| {
                    let args = [jvalue { l: source }, jvalue { i: span.start as jint }, jvalue { i: span.len() as jint }];
                    let text = jni.CallObjectMethodA.unwrap()(env, owner, decode, args.as_ptr());
                    vm.check()?;
                    if text.is_null() { return Err(()); }
                    jni.SetObjectArrayElement.unwrap()(env, thread_fields, slot as jint, text);
                    vm.check()
                })?;
            }
            return Ok(());
        }
        let plan = read_stored(vm, source, wire::stored_header_spans)?;
        if plan.is_empty() { return Ok(()); }
        let class = jni.GetObjectClass.unwrap()(env, owner);
        if class.is_null() { return Err(()); }
        let emit = vm.method(class, c"emitStored",
            c"(Lapp/smallthings/email/legacy/mail/message/MessageHeaderCollector;Ljava/lang/String;[BII)V")?;
        let mut units = Vec::new();
        for (name, span) in plan {
            vm.frame(|| {
                let text = vm.text_into(&name, &mut units)?;
                let args = [jvalue { l: collector }, jvalue { l: text }, jvalue { l: source },
                    jvalue { i: span.start as jint }, jvalue { i: span.len() as jint }];
                jni.CallVoidMethodA.unwrap()(env, owner, emit, args.as_ptr());
                vm.check()
            })?;
        }
        Ok(())
    };
    visit().is_ok() as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_message_MessageHeaderParser_visitStoredValuesV2(
    env: *mut JNIEnv, owner: jobject, source: jbyteArray, collector: jobject, details: jobjectArray,
) -> jboolean {
    let vm = Vm(env);
    let visit = || -> Result<(), ()> {
        if owner.is_null() || source.is_null() || collector.is_null() == details.is_null() {
            return Err(());
        }
        let jni = env_table(env);
        if !details.is_null() {
            if jni.GetArrayLength.unwrap()(env, details) as usize != wire::STORED_DETAIL_FIELDS {
                return Err(());
            }
            let values = read_stored(vm, source, wire::stored_detail_spans)?;
            if values[0].is_none() { return Ok(()); }
            let class = jni.GetObjectClass.unwrap()(env, owner);
            if class.is_null() { return Err(()); }
            let decode = vm.method(class, c"decodeStoredValue", c"([BII)Ljava/lang/String;")?;
            for (slot, span) in values.into_iter().flatten() {
                vm.frame(|| {
                    let args = [jvalue { l: source }, jvalue { i: span.start as jint }, jvalue { i: span.len() as jint }];
                    let value = jni.CallObjectMethodA.unwrap()(env, owner, decode, args.as_ptr());
                    vm.check()?;
                    if value.is_null() { return Err(()); }
                    jni.SetObjectArrayElement.unwrap()(env, details, slot as jint, value);
                    vm.check()
                })?;
            }
            return Ok(());
        }
        let plan = read_stored(vm, source, wire::stored_value_spans)?;
        if plan.is_empty() { return Ok(()); }
        let class = jni.GetObjectClass.unwrap()(env, owner);
        if class.is_null() { return Err(()); }
        let emit = vm.method(class, c"emitStoredValue",
            c"(Lapp/smallthings/email/legacy/mail/message/MessageHeaderCollector;Ljava/lang/String;[BII)V")?;
        let mut units = Vec::new();
        for (name, span) in plan {
            vm.frame(|| {
                let text = vm.text_into(&name, &mut units)?;
                let args = [jvalue { l: collector }, jvalue { l: text }, jvalue { l: source },
                    jvalue { i: span.start as jint }, jvalue { i: span.len() as jint }];
                jni.CallVoidMethodA.unwrap()(env, owner, emit, args.as_ptr());
                vm.check()
            })?;
        }
        Ok(())
    };
    visit().is_ok() as jboolean
}
