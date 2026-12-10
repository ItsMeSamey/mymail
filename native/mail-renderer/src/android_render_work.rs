//! Admission for replaceable renderer work on the stock Android executors.

use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JNIEnv;
use jni::errors::{Error, Result};
use jni::objects::{JClass, JObject, JValue};
use jni::sys::{JNI_TRUE, jint};

const WORK: &str = "org/smallthingz/blitz/MailRenderWork";
const RUNNABLE: &str = "Ljava/lang/Runnable;";
const FUTURE: &str = "Ljava/util/concurrent/Future;";
const EXECUTOR: &str = "Ljava/util/concurrent/ThreadPoolExecutor;";
const RETRY_DELAY_MS: i64 = 100;

fn main_handler<'env>(env: &mut JNIEnv<'env>) -> Result<JObject<'env>> {
    env.get_static_field(WORK, "MAIN", "Landroid/os/Handler;")?.l()
}

fn cancel(env: &mut JNIEnv<'_>, work: &JObject<'_>) -> Result<()> {
    let retry = env.get_field(work, "retry", RUNNABLE)?.l()?;
    if !retry.is_null() {
        let main = main_handler(env)?;
        env.call_method(
            &main, "removeCallbacks", "(Ljava/lang/Runnable;)V", &[JValue::Object(&retry)],
        )?;
        env.set_field(work, "retry", RUNNABLE, JValue::Object(&JObject::null()))?;
    }

    let pending = env.get_field(work, "pending", FUTURE)?.l()?;
    if !pending.is_null() {
        env.call_method(&pending, "cancel", "(Z)Z", &[JValue::Bool(JNI_TRUE)])?;
        let workers = env.get_field(work, "workers", EXECUTOR)?.l()?;
        env.call_method(
            &workers, "remove", "(Ljava/lang/Runnable;)Z", &[JValue::Object(&pending)],
        )?;
        env.set_field(work, "pending", FUTURE, JValue::Object(&JObject::null()))?;
    }
    Ok(())
}

fn submit(env: &mut JNIEnv<'_>, work: &JObject<'_>, task: &JObject<'_>) -> Result<()> {
    cancel(env, work)?;
    let workers = env.get_field(work, "workers", EXECUTOR)?.l()?;
    match env.call_method(
        &workers, "submit", "(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;", &[JValue::Object(task)],
    ) {
        Ok(value) => env.set_field(work, "pending", FUTURE, JValue::Object(&value.l()?)),
        Err(Error::JavaException) => {
            let thrown = env.exception_occurred()?;
            env.exception_clear()?;
            if !env.is_instance_of(&thrown, "java/util/concurrent/RejectedExecutionException")? {
                env.throw(thrown)?;
                return Err(Error::JavaException);
            }

            let retry = env.call_method(
                work, "retryCallback", "(Ljava/lang/Runnable;)Ljava/lang/Runnable;", &[JValue::Object(task)],
            )?.l()?;
            env.set_field(work, "retry", RUNNABLE, JValue::Object(&retry))?;
            let main = main_handler(env)?;
            env.call_method(
                &main, "postDelayed", "(Ljava/lang/Runnable;J)Z",
                &[JValue::Object(&retry), JValue::Long(RETRY_DELAY_MS)],
            )?;
            Ok(())
        }
        Err(error) => Err(error),
    }
}

fn retry(env: &mut JNIEnv<'_>, work: &JObject<'_>, task: &JObject<'_>) -> Result<()> {
    env.set_field(work, "retry", RUNNABLE, JValue::Object(&JObject::null()))?;
    submit(env, work, task)
}

fn finish(env: &mut JNIEnv<'_>, result: std::thread::Result<Result<()>>) {
    if !matches!(result, Ok(Ok(()))) && matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", "Unable to schedule renderer work");
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_ViewTree_00024Library_00024SchedulerGate_schedulerAbiVersion(
    _env: JNIEnv<'_>, _class: JClass<'_>,
) -> jint {
    1
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MailRenderWork_submitNative(
    mut env: JNIEnv<'_>, work: JObject<'_>, task: JObject<'_>,
) {
    let result = catch_unwind(AssertUnwindSafe(|| submit(&mut env, &work, &task)));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MailRenderWork_cancelNative(
    mut env: JNIEnv<'_>, work: JObject<'_>,
) {
    let result = catch_unwind(AssertUnwindSafe(|| cancel(&mut env, &work)));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MailRenderWork_retryNative(
    mut env: JNIEnv<'_>, work: JObject<'_>, task: JObject<'_>,
) {
    let result = catch_unwind(AssertUnwindSafe(|| retry(&mut env, &work, &task)));
    finish(&mut env, result);
}
