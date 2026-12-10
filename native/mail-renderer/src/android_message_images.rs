//! Message image-source policy. All streams are Android/Java streams, and only
//! an existing caller-provided resolver can open CID or consented remote URLs.
use std::panic::{AssertUnwindSafe, catch_unwind, resume_unwind};

use jni::JNIEnv;
use jni::errors::{Error, Result};
use jni::objects::{JByteArray, JCharArray, JObject, JObjectArray, JValue};
use jni::sys::{jboolean, jint};

const REQUEST: &str = "Lorg/smallthingz/blitz/MessageBodyView$Request;";
const DOCUMENT: &str = "Lorg/smallthingz/blitz/EmailHtmlView$Document;";
const PROVIDER: &str = "Lorg/smallthingz/blitz/MessageBodyView$ImageProvider;";
const BATCH: &str = "Lorg/smallthingz/blitz/MailImageBatch;";
const MAX_IMAGE_BYTES: i32 = 8 * 1024 * 1024;
const BUFFER_SIZE: i32 = 8192;

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_00024Images_load(
    mut env: JNIEnv,
    images: JObject,
    id: jint,
    allow_remote: jboolean,
) {
    let result = catch_unwind(AssertUnwindSafe(|| {
        load(&mut env, &images, id, allow_remote != 0)
    }));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MessageBodyView_00024Images_readDeferred(
    mut env: JNIEnv,
    images: JObject,
    id: jint,
) {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let sources = sources(&mut env, &images)?;
        let source = env.get_object_array_element(&sources, id)?;
        let remote = provider(&mut env, &images, "remote")?;
        read(&mut env, &images, id, &source, Some(&remote))
    }));
    finish(&mut env, result);
}

fn finish(env: &mut JNIEnv, result: std::thread::Result<Result<()>>) {
    if !matches!(result, Ok(Ok(()))) && matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", "Mail image acquisition failed");
    }
}

fn sources<'local>(env: &mut JNIEnv<'local>, images: &JObject) -> Result<JObjectArray<'local>> {
    let doc = env.get_field(images, "document", DOCUMENT)?.l()?;
    Ok(JObjectArray::from(
        env.get_field(doc, "images", "[Ljava/lang/String;")?.l()?,
    ))
}

fn provider<'local>(
    env: &mut JNIEnv<'local>,
    images: &JObject,
    name: &str,
) -> Result<JObject<'local>> {
    let request = env.get_field(images, "request", REQUEST)?.l()?;
    env.get_field(request, name, PROVIDER)?.l()
}

fn has_scheme(env: &mut JNIEnv, source: &JObject, scheme: &str) -> Result<bool> {
    let prefix = env.new_string(scheme)?;
    env.call_method(
        source,
        "regionMatches",
        "(ZILjava/lang/String;II)Z",
        &[
            JValue::Bool(1),
            JValue::Int(0),
            JValue::Object(prefix.as_ref()),
            JValue::Int(0),
            JValue::Int(scheme.len() as i32),
        ],
    )?
    .z()
}

fn load(env: &mut JNIEnv, images: &JObject, id: jint, allow_remote: bool) -> Result<()> {
    let sources = sources(env, images)?;
    let source = env.get_object_array_element(&sources, id)?;
    if has_scheme(env, &source, "data:")? {
        read(env, images, id, &source, None)?;
    } else if has_scheme(env, &source, "cid:")? {
        let inline = provider(env, images, "inline")?;
        read(env, images, id, &source, Some(&inline))?;
    } else if has_scheme(env, &source, "https:")? || has_scheme(env, &source, "http:")? {
        let remote = provider(env, images, "remote")?;
        if allow_remote {
            read(env, images, id, &source, Some(&remote))?;
        } else if !remote.is_null() {
            let mut deferred = JCharArray::from(env.get_field(images, "deferred", "[C")?.l()?);
            if deferred.is_null() {
                deferred = env.new_char_array(env.get_array_length(&sources)? - 1)?;
                env.set_field(images, "deferred", "[C", JValue::Object(deferred.as_ref()))?;
            }
            let index = env.get_field(images, "deferredCount", "I")?.i()?;
            env.set_char_array_region(&deferred, index, &[id as u16])?;
            env.set_field(images, "deferredCount", "I", JValue::Int(index + 1))?;
        }
    }
    Ok(())
}

fn inline_stream<'local>(env: &mut JNIEnv<'local>, source: &JObject) -> Result<JObject<'local>> {
    let comma = env.call_method(source, "indexOf", "(I)I", &[JValue::Int(i32::from(b','))])?.i()?;
    let payload = env.call_method(
        source, "substring", "(I)Ljava/lang/String;", &[JValue::Int(comma + 1)],
    )?.l()?;
    let charset = env.get_static_field(
        "java/nio/charset/StandardCharsets", "US_ASCII", "Ljava/nio/charset/Charset;",
    )?.l()?;
    let encoded = env.call_method(
        &payload, "getBytes", "(Ljava/nio/charset/Charset;)[B", &[JValue::Object(&charset)],
    )?.l()?;
    let raw = env.new_object(
        "java/io/ByteArrayInputStream", "([B)V", &[JValue::Object(&encoded)],
    )?;
    env.new_object(
        "android/util/Base64InputStream",
        "(Ljava/io/InputStream;I)V",
        &[JValue::Object(&raw), JValue::Int(0)], // android.util.Base64.DEFAULT
    )
}

fn read(
    env: &mut JNIEnv,
    images: &JObject,
    id: jint,
    source: &JObject,
    resolver: Option<&JObject>,
) -> Result<()> {
    let decoded = env.get_field(images, "decoded", BATCH)?.l()?;
    if !env.call_method(&decoded, "canDecode", "(I)Z", &[JValue::Int(id)])?.z()?
        || resolver.is_some_and(|provider| provider.is_null())
    {
        return Ok(());
    }

    let result = (|| {
        let stream = if let Some(resolver) = resolver {
            env.call_method(
                resolver,
                "open",
                "(Ljava/lang/String;)Ljava/io/InputStream;",
                &[JValue::Object(source)],
            )?.l()?
        } else {
            inline_stream(env, source)?
        };
        if stream.is_null() {
            return Ok(());
        }
        let reading = catch_unwind(AssertUnwindSafe(|| read_stream(env, images, &decoded, &stream, id)));
        match reading {
            Ok(result) => close_stream(env, &stream, result),
            Err(panic) => {
                let _ = close_stream(env, &stream, Ok(()));
                resume_unwind(panic);
            }
        }
    })();
    match result {
        Err(Error::JavaException) => {
            let exception = env.exception_occurred()?;
            if exception.is_null() {
                return result;
            }
            env.exception_clear()?;
            if env.is_instance_of(&exception, "java/io/IOException")?
                || env.is_instance_of(&exception, "java/lang/SecurityException")?
            {
                // Unavailable images use the document's alternative text.
                Ok(())
            } else {
                env.throw(exception)?;
                Err(Error::JavaException)
            }
        }
        _ => result,
    }
}

fn close_stream(env: &mut JNIEnv, stream: &JObject, reading: Result<()>) -> Result<()> {
    // Match Java try-with-resources: always close, keeping a read/decode
    // exception primary and attaching an exceptional close as suppressed.
    let primary = if env.exception_check()? {
        let exception = env.exception_occurred()?;
        env.exception_clear()?;
        Some(exception)
    } else {
        None
    };
    let closing = env.call_method(stream, "close", "()V", &[]).map(|_| ());
    if let Some(primary) = primary {
        if matches!(closing, Err(Error::JavaException)) && env.exception_check()? {
            let suppressed = env.exception_occurred()?;
            env.exception_clear()?;
            env.call_method(
                &primary,
                "addSuppressed",
                "(Ljava/lang/Throwable;)V",
                &[JValue::Object(suppressed.as_ref())],
            )?;
        }
        env.throw(primary)?;
        Err(Error::JavaException)
    } else {
        reading.and(closing)
    }
}

fn read_stream(
    env: &mut JNIEnv,
    images: &JObject,
    decoded: &JObject,
    stream: &JObject,
    id: jint,
) -> Result<()> {
    let mut buffer = JByteArray::from(env.get_field(images, "buffer", "[B")?.l()?);
    if buffer.is_null() {
        buffer = env.new_byte_array(BUFFER_SIZE)?;
        env.set_field(images, "buffer", "[B", JValue::Object(buffer.as_ref()))?;
    }
    let remaining = env.get_field(images, "remaining", "I")?.i()?;
    let limit = remaining.min(MAX_IMAGE_BYTES);
    let mut bytes = env.new_byte_array(0)?;
    let mut capacity = 0;
    let mut size = 0;
    let thread = env.call_static_method(
        "java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", &[],
    )?.l()?;
    let arrays = env.find_class("java/util/Arrays")?;
    let system = env.find_class("java/lang/System")?;
    loop {
        let count = env.call_method(stream, "read", "([B)I", &[JValue::Object(buffer.as_ref())])?.i()?;
        if count == -1 {
            break;
        }
        if count > limit - size || env.call_method(&thread, "isInterrupted", "()Z", &[])?.z()? {
            return Ok(());
        }
        let end = size + count;
        if end > capacity {
            capacity = limit.min(end.max(capacity * 2));
            let larger = env.call_static_method(
                &arrays, "copyOf", "([BI)[B",
                &[JValue::Object(bytes.as_ref()), JValue::Int(capacity)],
            )?.l()?;
            env.delete_local_ref(bytes)?;
            bytes = JByteArray::from(larger);
        }
        env.call_static_method(
            &system,
            "arraycopy",
            "(Ljava/lang/Object;ILjava/lang/Object;II)V",
            &[
                JValue::Object(buffer.as_ref()),
                JValue::Int(0),
                JValue::Object(bytes.as_ref()),
                JValue::Int(size),
                JValue::Int(count),
            ],
        )?;
        size = end;
    }
    if size > 0 {
        env.set_field(images, "remaining", "I", JValue::Int(remaining - size))?;
        if env.call_method(
            decoded, "decode", "(I[BI)Z",
            &[JValue::Int(id), JValue::Object(bytes.as_ref()), JValue::Int(size)],
        )?.z()? {
            let loaded = env.get_field(images, "loadedCount", "I")?.i()?;
            env.set_field(images, "loadedCount", "I", JValue::Int(loaded + 1))?;
        }
    }
    Ok(())
}
