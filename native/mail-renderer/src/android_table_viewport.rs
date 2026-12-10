//! Windowed table layout and navigation; all view instances are stock Android widgets.

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::errors::Error as JniError;
use jni::objects::{JClass, JIntArray, JObject, JValue};
use jni::sys::{jint, jintArray};

const MAX_WINDOW_ROWS: i32 = 48;
const MAX_LIVE_ROWS: i32 = MAX_WINDOW_ROWS + 3;
const VIEW: &str = "android/view/View";
const GROUP: &str = "android/view/ViewGroup";
const TEXT: &str = "android/widget/TextView";
const TABLE: &str = "android/widget/TableLayout";
const SCROLL: &str = "android/widget/ScrollView";
const ARITHMETIC: &str = "java/lang/ArithmeticException";
const UNSUPPORTED: &str = "org/smallthingz/blitz/UnsupportedDocumentException";

#[derive(Debug)]
enum Error {
    Jni(JniError),
    Unsupported,
}

impl From<JniError> for Error {
    fn from(value: JniError) -> Self {
        Self::Jni(value)
    }
}

type Result<T> = std::result::Result<T, Error>;

macro_rules! m {
    ($e:expr, $obj:expr, $name:literal, $sig:literal, $kind:ident $(, $arg:expr)*) => {
        $e.call_method($obj, $name, $sig, &[$($arg),*])?.$kind()?
    };
}
macro_rules! fld {
    ($e:expr, $obj:expr, $name:literal, $sig:literal, $kind:ident) => {
        $e.get_field($obj, $name, $sig)?.$kind()?
    };
}
fn ints(e: &JNIEnv<'_>, arr: &JIntArray<'_>) -> Result<Vec<i32>> {
    let mut result = vec![0; e.get_array_length(arr)? as usize];
    e.get_int_array_region(arr, 0, &mut result)?;
    Ok(result)
}

fn int_field(e: &mut JNIEnv<'_>, obj: &JObject<'_>, name: &str) -> Result<Vec<i32>> {
    let arr = JIntArray::from(e.get_field(obj, name, "[I")?.l()?);
    let arr = e.auto_local(arr);
    ints(e, &arr)
}

fn checked(n: Option<i32>) -> Result<i32> {
    n.ok_or(Error::Unsupported)
}

fn measure_spec(size: i32, mode: i32) -> i32 {
    (size & 0x3fff_ffff) | mode
}

fn child<'a>(e: &mut JNIEnv<'a>, view: &JObject<'_>, index: i32) -> Result<JObject<'a>> {
    Ok(m!(e, view, "getChildAt", "(I)Landroid/view/View;", l, JValue::Int(index)))
}

fn is_a(e: &mut JNIEnv<'_>, view: &JObject<'_>, class: &str) -> Result<bool> {
    if view.is_null() {
        return Ok(false);
    }
    let cls = e.find_class(class)?;
    let cls = e.auto_local(cls);
    Ok(e.is_instance_of(view, &*cls)?)
}

fn reject(e: &mut JNIEnv<'_>, view: &JObject<'_>) -> Result<()> {
    if !fld!(e, view, "failed", "Z", z) {
        e.set_field(view, "failed", "Z", JValue::Bool(1))?;
        m!(e, view, "postUnsupported", "()V", v);
    }
    Ok(())
}

fn take_expected_exception(e: &mut JNIEnv<'_>, table_unsupported: bool) -> Result<bool> {
    let thrown = e.exception_occurred()?;
    if thrown.is_null() {
        return Ok(false);
    }
    e.exception_clear()?;
    if is_a(e, &thrown, ARITHMETIC)? || (table_unsupported && is_a(e, &thrown, UNSUPPORTED)?) {
        Ok(true)
    } else {
        e.throw(thrown)?;
        Ok(false)
    }
}

fn measure(e: &mut JNIEnv<'_>, view: &JObject<'_>, width: i32, height: i32) -> Result<()> {
    if !fld!(e, view, "failed", "Z", z) {
        let reference = fld!(e, view, "reference", "Lorg/smallthingz/blitz/TableViewport$Reference;", l);
        match e.call_method(&reference, "measure", "(II)V", &[JValue::Int(width), JValue::Int(height)]) {
            Ok(_) => {
                let w = m!(e, &reference, "getMeasuredWidthAndState", "()I", i);
                let h = m!(e, &reference, "getMeasuredHeightAndState", "()I", i);
                m!(e, view, "setMeasuredDimension", "(II)V", v, JValue::Int(w), JValue::Int(h));
                return Ok(());
            }
            Err(JniError::JavaException) if take_expected_exception(e, false)? => reject(e, view)?,
            Err(err) => return Err(err.into()),
        }
    }
    let w = e.call_static_method(VIEW, "resolveSize", "(II)I", &[JValue::Int(0), JValue::Int(width)])?.i()?;
    let h = e.call_static_method(VIEW, "resolveSize", "(II)I", &[JValue::Int(1), JValue::Int(height)])?.i()?;
    m!(e, view, "setMeasuredDimension", "(II)V", v, JValue::Int(w), JValue::Int(h));
    Ok(())
}

fn reference_measure(e: &mut JNIEnv<'_>, view: &JObject<'_>, height: i32) -> Result<()> {
    let counts = int_field(e, view, "counts")?;
    let mut natural = m!(e, view, "getPaddingTop", "()I", i)
        .wrapping_add(m!(e, view, "getPaddingBottom", "()I", i));
    for (index, count) in counts.into_iter().enumerate() {
        let row = child(e, view, index as i32)?;
        let row = e.auto_local(row);
        let measured = m!(e, &*row, "getMeasuredHeight", "()I", i);
        natural = checked(natural.checked_add(checked(count.checked_mul(measured))?))?;
    }
    let w = m!(e, view, "getMeasuredWidthAndState", "()I", i);
    let state = m!(e, view, "getMeasuredHeightAndState", "()I", i) & 0xff00_0000u32 as i32;
    let h = e.call_static_method(VIEW, "resolveSizeAndState", "(III)I",
        &[JValue::Int(natural), JValue::Int(height), JValue::Int(state)])?.i()?;
    m!(e, view, "setMeasuredDimension", "(II)V", v, JValue::Int(w), JValue::Int(h));
    Ok(())
}

fn reference_counts<'a>(e: &mut JNIEnv<'a>, classes: &JIntArray<'_>, count: i32) -> Result<JIntArray<'a>> {
    let mut counts = vec![0; usize::try_from(count).map_err(|_| Error::Unsupported)?];
    for id in ints(e, classes)? {
        let n = counts.get_mut(id as usize).ok_or(Error::Unsupported)?;
        *n += 1;
    }
    let arr = e.new_int_array(count)?;
    e.set_int_array_region(&arr, 0, &counts)?;
    Ok(arr)
}

fn at(e: &mut JNIEnv<'_>, text: &JObject<'_>, p: i32) -> Result<u16> {
    Ok(m!(e, text, "charAt", "(I)C", c, JValue::Int(p)))
}

// A numeric hard line may share a witness shape only if it fits without wrapping.
fn safe_numeric_lines(e: &mut JNIEnv<'_>, view: &JObject<'_>) -> Result<bool> {
    if is_a(e, view, TEXT)? {
        let layout = m!(e, view, "getLayout", "()Landroid/text/Layout;", l);
        if layout.is_null() {
            return Ok(false);
        }
        let layout = e.auto_local(layout);
        let text = m!(e, view, "getText", "()Ljava/lang/CharSequence;", l);
        let text = e.auto_local(text);
        let len = m!(e, &*text, "length", "()I", i);
        let newline = u16::from(b'\n');
        for line in 0..m!(e, &*layout, "getLineCount", "()I", i) {
            if m!(e, &*layout, "getEllipsisCount", "(I)I", i, JValue::Int(line)) != 0 {
                return Ok(false);
            }
            let start = m!(e, &*layout, "getLineStart", "(I)I", i, JValue::Int(line));
            if start == 0 || at(e, &text, start - 1)? == newline {
                continue;
            }
            let mut p = start - 1;
            while p >= 0 && at(e, &text, p)? != newline {
                p -= 1;
            }
            for p in p + 1..len {
                let ch = at(e, &text, p)?;
                if ch == newline {
                    break;
                }
                if (u16::from(b'0')..=u16::from(b'9')).contains(&ch) {
                    return Ok(false);
                }
            }
        }
    } else if is_a(e, view, GROUP)? {
        for i in 0..m!(e, view, "getChildCount", "()I", i) {
            let v = child(e, view, i)?;
            let v = e.auto_local(v);
            if !safe_numeric_lines(e, &v)? {
                return Ok(false);
            }
        }
    }
    Ok(true)
}

#[derive(PartialEq)]
struct Geometry {
    tops: Vec<i32>,
    widths: Vec<i32>,
    left: i32,
    width: i32,
}

impl Geometry {
    fn measure(e: &mut JNIEnv<'_>, reference: &JObject<'_>) -> Result<Self> {
        let first = child(e, reference, 0)?;
        if first.is_null() {
            return Err(Error::Unsupported);
        }
        let left = m!(e, &first, "getLeft", "()I", i);
        let width = m!(e, &first, "getWidth", "()I", i);
        let top = m!(e, &first, "getTop", "()I", i);
        let columns = m!(e, &first, "getChildCount", "()I", i);
        let mut widths = vec![0; columns as usize];
        let mut heights = Vec::new();
        let mut y = top;
        for i in 0..m!(e, reference, "getChildCount", "()I", i) {
            let row = child(e, reference, i)?;
            let row = e.auto_local(row);
            let h = m!(e, &*row, "getHeight", "()I", i);
            if m!(e, &*row, "getTop", "()I", i) != y || h <= 0
                || m!(e, &*row, "getWidth", "()I", i) != width
                || m!(e, &*row, "getLeft", "()I", i) != left
                || m!(e, &*row, "getChildCount", "()I", i) != columns
            {
                return Err(Error::Unsupported);
            }
            for (j, saved_width) in widths.iter_mut().enumerate() {
                let cell = child(e, &row, j as i32)?;
                let cell = e.auto_local(cell);
                let lp = m!(e, &*cell, "getLayoutParams", "()Landroid/view/ViewGroup$LayoutParams;", l);
                let lp = e.auto_local(lp);
                let w = m!(e, &*cell, "getWidth", "()I", i)
                    .wrapping_add(fld!(e, &*lp, "leftMargin", "I", i))
                    .wrapping_add(fld!(e, &*lp, "rightMargin", "I", i));
                if i == 0 {
                    *saved_width = w;
                }
                if fld!(e, &*lp, "span", "I", i) != 1 || fld!(e, &*lp, "gravity", "I", i) >= 0
                    || fld!(e, &*lp, "column", "I", i) != -1 || w <= 0 || *saved_width != w
                    || m!(e, &*cell, "getVisibility", "()I", i) != 0 || !safe_numeric_lines(e, &cell)?
                {
                    return Err(Error::Unsupported);
                }
            }
            heights.push(h);
            y = m!(e, &*row, "getBottom", "()I", i);
        }
        let classes = int_field(e, reference, "classes")?;
        let mut tops = Vec::with_capacity(classes.len() + 1);
        tops.push(top);
        let mut y = top;
        for id in classes {
            let h = heights.get(id as usize).ok_or(Error::Unsupported)?;
            y = checked(y.checked_add(*h))?;
            tops.push(y);
        }
        Ok(Self { tops, widths, left, width })
    }

    fn load(e: &mut JNIEnv<'_>, view: &JObject<'_>) -> Result<Option<Self>> {
        let tops = JIntArray::from(fld!(e, view, "tops", "[I", l));
        if tops.is_null() {
            return Ok(None);
        }
        let tops = e.auto_local(tops);
        Ok(Some(Self {
            tops: ints(e, &tops)?,
            widths: int_field(e, view, "widths")?,
            left: fld!(e, view, "rowLeft", "I", i),
            width: fld!(e, view, "rowWidth", "I", i),
        }))
    }

    fn save(&self, e: &mut JNIEnv<'_>, view: &JObject<'_>) -> Result<()> {
        for (name, values) in [("tops", &self.tops), ("widths", &self.widths)] {
            let arr = e.new_int_array(values.len() as i32)?;
            let arr = e.auto_local(arr);
            e.set_int_array_region(&*arr, 0, values)?;
            e.set_field(view, name, "[I", JValue::Object(&arr))?;
        }
        e.set_field(view, "rowLeft", "I", JValue::Int(self.left))?;
        e.set_field(view, "rowWidth", "I", JValue::Int(self.width))?;
        Ok(())
    }

    fn count(&self) -> i32 {
        self.tops.len() as i32 - 1
    }

    fn row_at(&self, y: i32) -> i32 {
        self.tops[1..].partition_point(|&top| top <= y) as i32
    }

    fn vertical(&self, index: i32) -> Result<(i32, i32)> {
        let i = index as usize;
        let top = *self.tops.get(i).ok_or(Error::Unsupported)?;
        let bottom = *self.tops.get(i + 1).ok_or(Error::Unsupported)?;
        Ok((top, bottom))
    }
}

fn live<'a>(e: &mut JNIEnv<'a>, view: &JObject<'_>) -> Result<JObject<'a>> {
    Ok(fld!(e, view, "live", "Landroid/util/SparseArray;", l))
}

fn layout_row(e: &mut JNIEnv<'_>, view: &JObject<'_>, g: &Geometry, index: i32, slot: &JObject<'_>) -> Result<()> {
    let row = child(e, slot, 0)?;
    let row = e.auto_local(row);
    for (i, width) in g.widths.iter().enumerate() {
        let cell = child(e, &row, i as i32)?;
        let cell = e.auto_local(cell);
        let lp = m!(e, &*cell, "getLayoutParams", "()Landroid/view/ViewGroup$LayoutParams;", l);
        let lp = e.auto_local(lp);
        let w = width.wrapping_sub(fld!(e, &*lp, "leftMargin", "I", i))
            .wrapping_sub(fld!(e, &*lp, "rightMargin", "I", i));
        if fld!(e, &*lp, "width", "I", i) != w {
            e.set_field(&*lp, "width", "I", JValue::Int(w))?;
            m!(e, &*cell, "forceLayout", "()V", v);
            m!(e, &*row, "forceLayout", "()V", v);
            m!(e, slot, "forceLayout", "()V", v);
        }
    }
    let (top, bottom) = g.vertical(index)?;
    let h = bottom.wrapping_sub(top);
    m!(e, slot, "measure", "(II)V", v,
        JValue::Int(measure_spec(g.width, 0x4000_0000)), JValue::Int(0));
    if m!(e, slot, "getMeasuredHeight", "()I", i) != h
        || m!(e, &*row, "getMeasuredHeight", "()I", i) != h
    {
        return reject(e, view);
    }
    m!(e, slot, "layout", "(IIII)V", v, JValue::Int(g.left), JValue::Int(top),
        JValue::Int(g.left.wrapping_add(g.width)), JValue::Int(bottom));
    let left = m!(e, slot, "getLeft", "()I", i);
    let right = m!(e, slot, "getRight", "()I", i);
    m!(e, view, "invalidate", "(IIII)V", v,
        JValue::Int(left), JValue::Int(top), JValue::Int(right), JValue::Int(bottom));
    Ok(())
}

fn has_accessibility_focus(e: &mut JNIEnv<'_>, view: &JObject<'_>) -> Result<bool> {
    if m!(e, view, "isAccessibilityFocused", "()Z", z) {
        return Ok(true);
    }
    if is_a(e, view, GROUP)? {
        for i in 0..m!(e, view, "getChildCount", "()I", i) {
            let child = child(e, view, i)?;
            let child = e.auto_local(child);
            if has_accessibility_focus(e, &child)? {
                return Ok(true);
            }
        }
    }
    Ok(false)
}

fn ensure_row(e: &mut JNIEnv<'_>, view: &JObject<'_>, g: &Geometry, live: &JObject<'_>, index: i32) -> Result<()> {
    if m!(e, live, "indexOfKey", "(I)I", i, JValue::Int(index)) >= 0 {
        return Ok(());
    }
    let rows = fld!(e, view, "rows", "Lorg/smallthingz/blitz/TableViewport$Rows;", l);
    let rows = e.auto_local(rows);
    let row = m!(e, &*rows, "create", "(I)Landroid/widget/TableRow;", l, JValue::Int(index));
    let row = e.auto_local(row);
    let context = m!(e, view, "getContext", "()Landroid/content/Context;", l);
    let context = e.auto_local(context);
    let slot = e.new_object(TABLE, "(Landroid/content/Context;)V", &[JValue::Object(&context)])?;
    let slot = e.auto_local(slot);
    m!(e, &*slot, "setImportantForAccessibility", "(I)V", v, JValue::Int(2));
    let lp = e.new_object("android/widget/TableLayout$LayoutParams", "(II)V",
        &[JValue::Int(-1), JValue::Int(-2)])?;
    let lp = e.auto_local(lp);
    m!(e, &*slot, "addView", "(Landroid/view/View;Landroid/view/ViewGroup$LayoutParams;)V", v,
        JValue::Object(&row), JValue::Object(&lp));
    m!(e, live, "put", "(ILjava/lang/Object;)V", v, JValue::Int(index), JValue::Object(&slot));
    let rank = m!(e, live, "indexOfKey", "(I)I", i, JValue::Int(index));
    let (top, bottom) = g.vertical(index)?;
    let lp = e.new_object("android/view/ViewGroup$LayoutParams", "(II)V",
        &[JValue::Int(g.width), JValue::Int(bottom.wrapping_sub(top))])?;
    let lp = e.auto_local(lp);
    m!(e, view, "addViewInLayout", "(Landroid/view/View;ILandroid/view/ViewGroup$LayoutParams;Z)Z", z,
        JValue::Object(&slot), JValue::Int(rank), JValue::Object(&lp), JValue::Bool(1));
    layout_row(e, view, g, index, &slot)
}

fn reconcile(e: &mut JNIEnv<'_>, view: &JObject<'_>, g: &Geometry, live: &JObject<'_>) -> Result<()> {
    if fld!(e, view, "failed", "Z", z) {
        return Ok(());
    }
    let clip = fld!(e, view, "clip", "Landroid/graphics/Rect;", l);
    let clip = e.auto_local(clip);
    let (from, to) = if m!(e, view, "getLocalVisibleRect", "(Landroid/graphics/Rect;)Z", z, JValue::Object(&clip)) {
        let top = fld!(e, &*clip, "top", "I", i);
        let bottom = fld!(e, &*clip, "bottom", "I", i);
        ((g.row_at(top) - 1).max(0), (g.row_at(bottom) + 2).min(g.count()))
    } else {
        (0, 0)
    };
    if to - from > MAX_WINDOW_ROWS {
        return reject(e, view);
    }
    for i in (0..m!(e, live, "size", "()I", i)).rev() {
        let index = m!(e, live, "keyAt", "(I)I", i, JValue::Int(i));
        if index >= from && index < to {
            continue;
        }
        let slot = m!(e, live, "valueAt", "(I)Ljava/lang/Object;", l, JValue::Int(i));
        let slot = e.auto_local(slot);
        if !m!(e, &*slot, "hasFocus", "()Z", z) && !has_accessibility_focus(e, &slot)? {
            m!(e, view, "removeViewInLayout", "(Landroid/view/View;)V", v, JValue::Object(&slot));
            m!(e, live, "removeAt", "(I)V", v, JValue::Int(i));
        }
    }
    for i in from..to {
        if fld!(e, view, "failed", "Z", z) {
            break;
        }
        ensure_row(e, view, g, live, i)?;
    }
    Ok(())
}

fn layout(e: &mut JNIEnv<'_>, view: &JObject<'_>, width: i32, height: i32) -> Result<()> {
    if fld!(e, view, "failed", "Z", z) {
        return Ok(());
    }
    let reference = fld!(e, view, "reference", "Lorg/smallthingz/blitz/TableViewport$Reference;", l);
    m!(e, &reference, "layout", "(IIII)V", v,
        JValue::Int(0), JValue::Int(0), JValue::Int(width), JValue::Int(height));
    let geometry = Geometry::measure(e, &reference)?;
    let live = live(e, view)?;
    if Geometry::load(e, view)?.as_ref() != Some(&geometry) {
        geometry.save(e, view)?;
        for i in 0..m!(e, &live, "size", "()I", i) {
            let index = m!(e, &live, "keyAt", "(I)I", i, JValue::Int(i));
            let slot = m!(e, &live, "valueAt", "(I)Ljava/lang/Object;", l, JValue::Int(i));
            let slot = e.auto_local(slot);
            layout_row(e, view, &geometry, index, &slot)?;
        }
    }
    reconcile(e, view, &geometry, &live)
}

fn predraw(e: &mut JNIEnv<'_>, view: &JObject<'_>) -> Result<()> {
    if fld!(e, view, "failed", "Z", z) {
        return Ok(());
    }
    if let Some(geometry) = Geometry::load(e, view)? {
        let live = live(e, view)?;
        reconcile(e, view, &geometry, &live)?;
        if !fld!(e, view, "failed", "Z", z) && !fld!(e, view, "notified", "Z", z) {
            e.set_field(view, "notified", "Z", JValue::Bool(1))?;
            m!(e, view, "postReady", "()V", v);
        }
    }
    Ok(())
}

fn focused_link(e: &mut JNIEnv<'_>, focus: &JObject<'_>) -> Result<bool> {
    if !is_a(e, focus, TEXT)? || m!(e, focus, "onCheckIsTextEditor", "()Z", z)
        || !m!(e, focus, "getKeyListener", "()Landroid/text/method/KeyListener;", l).is_null()
        || m!(e, focus, "getSelectionStart", "()I", i) != m!(e, focus, "getSelectionEnd", "()I", i)
    {
        return Ok(false);
    }
    let text = m!(e, focus, "getText", "()Ljava/lang/CharSequence;", l);
    if !is_a(e, &text, "android/text/Spanned")? {
        return Ok(false);
    }
    let length = m!(e, &text, "length", "()I", i);
    if length == 0 {
        return Ok(false);
    }
    let class = e.find_class("android/text/style/ClickableSpan")?;
    let links = jni::objects::JObjectArray::from(m!(e, &text, "getSpans", "(IILjava/lang/Class;)[Ljava/lang/Object;", l,
        JValue::Int(0), JValue::Int(length), JValue::Object(&class)));
    if e.get_array_length(&links)? != 1 {
        return Ok(false);
    }
    let link = e.get_object_array_element(&links, 0)?;
    Ok(m!(e, &text, "getSpanStart", "(Ljava/lang/Object;)I", i, JValue::Object(&link)) == 0
        && m!(e, &text, "getSpanEnd", "(Ljava/lang/Object;)I", i, JValue::Object(&link)) == length)
}

fn dispatch(e: &mut JNIEnv<'_>, view: &JObject<'_>, event: &JObject<'_>) -> Result<i32> {
    const HOME: i32 = 122;
    const PAGE_UP: i32 = 92;
    const FOCUS_UP: i32 = 33;
    let key = m!(e, event, "getKeyCode", "()I", i);
    if fld!(e, view, "failed", "Z", z) || m!(e, event, "getAction", "()I", i) != 0
        || !m!(e, event, "hasNoModifiers", "()Z", z) || (key != HOME && key != PAGE_UP)
    {
        return Ok(-1);
    }
    let focused = m!(e, view, "findFocus", "()Landroid/view/View;", l);
    if !focused_link(e, &focused)? {
        return Ok(-1);
    }
    let p = m!(e, view, "getParent", "()Landroid/view/ViewParent;", l);
    let mut p = e.auto_local(p);
    while !p.is_null() {
        if is_a(e, &p, SCROLL)? {
            if m!(e, &*p, "getScrollY", "()I", i) > 0 {
                if key == PAGE_UP {
                    return Ok(i32::from(m!(e, &*p, "pageScroll", "(I)Z", z, JValue::Int(FOCUS_UP))));
                }
                let x = m!(e, &*p, "getScrollX", "()I", i);
                m!(e, &*p, "scrollTo", "(II)V", v, JValue::Int(x), JValue::Int(0));
                return Ok(1);
            }
            break;
        }
        let next = m!(e, &*p, "getParent", "()Landroid/view/ViewParent;", l);
        p = e.auto_local(next);
    }
    Ok(-1)
}

fn focus_search(e: &mut JNIEnv<'_>, view: &JObject<'_>, focused: &JObject<'_>, direction: i32) -> Result<()> {
    let step = match direction {
        2 | 130 => 1, // FOCUS_FORWARD | FOCUS_DOWN
        1 | 33 => -1, // FOCUS_BACKWARD | FOCUS_UP
        _ => return Ok(()),
    };
    if fld!(e, view, "failed", "Z", z) || focused.is_null() {
        return Ok(());
    }
    let Some(g) = Geometry::load(e, view)? else { return Ok(()) };
    let mut current = e.auto_local(e.new_local_ref(focused)?);
    loop {
        let parent = m!(e, &*current, "getParent", "()Landroid/view/ViewParent;", l);
        let parent = e.auto_local(parent);
        if e.is_same_object(&*parent, view)? {
            break;
        }
        if !is_a(e, &parent, VIEW)? {
            return Ok(());
        }
        current = parent;
    }
    if !is_a(e, &current, TABLE)? {
        return Ok(());
    }
    let live = live(e, view)?;
    let pos = m!(e, &live, "indexOfValue", "(Ljava/lang/Object;)I", i, JValue::Object(&current));
    if pos < 0 {
        return Ok(());
    }
    let next = m!(e, &live, "keyAt", "(I)I", i, JValue::Int(pos)) + step;
    if !(0..g.count()).contains(&next) || m!(e, &live, "indexOfKey", "(I)I", i, JValue::Int(next)) >= 0 {
        return Ok(());
    }
    if m!(e, &live, "size", "()I", i) >= MAX_LIVE_ROWS {
        reconcile(e, view, &g, &live)?;
    }
    if !fld!(e, view, "failed", "Z", z) && m!(e, &live, "indexOfKey", "(I)I", i, JValue::Int(next)) < 0 {
        if m!(e, &live, "size", "()I", i) >= MAX_LIVE_ROWS {
            reject(e, view)?;
        } else {
            ensure_row(e, view, &g, &live, next)?;
        }
    }
    Ok(())
}

fn throw(e: &mut JNIEnv<'_>, class: &str) {
    if matches!(e.exception_check(), Ok(false)) {
        let _ = e.throw_new(class, "Unable to lay out windowed table");
    }
}

fn finish<T>(e: &mut JNIEnv<'_>, result: std::thread::Result<Result<T>>, fallback: T) -> T {
    match result {
        Ok(Ok(value)) => value,
        Ok(Err(Error::Jni(JniError::JavaException))) => fallback,
        _ => {
            throw(e, "java/lang/IllegalStateException");
            fallback
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_TableViewport_00024Reference_nativeCounts(
    mut e: JNIEnv<'_>, _cls: JClass<'_>, classes: JIntArray<'_>, count: jint,
) -> jintArray {
    let result = catch_unwind(AssertUnwindSafe(|| reference_counts(&mut e, &classes, count).map(JIntArray::into_raw)));
    finish(&mut e, result, null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_TableViewport_00024Reference_nativeMeasure(
    mut e: JNIEnv<'_>, view: JObject<'_>, _width: jint, height: jint,
) {
    let result = catch_unwind(AssertUnwindSafe(|| reference_measure(&mut e, &view, height)));
    if matches!(&result, Ok(Err(Error::Unsupported))) {
        throw(&mut e, ARITHMETIC);
    } else {
        finish(&mut e, result, ());
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_TableViewport_nativeMeasure(
    mut e: JNIEnv<'_>, view: JObject<'_>, width: jint, height: jint,
) {
    let result = catch_unwind(AssertUnwindSafe(|| measure(&mut e, &view, width, height)));
    finish(&mut e, result, ());
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_TableViewport_nativeLayout(
    mut e: JNIEnv<'_>, view: JObject<'_>, width: jint, height: jint,
) {
    let result = catch_unwind(AssertUnwindSafe(|| match layout(&mut e, &view, width, height) {
        Err(Error::Unsupported) => reject(&mut e, &view),
        Err(Error::Jni(JniError::JavaException)) if take_expected_exception(&mut e, true)? => reject(&mut e, &view),
        other => other,
    }));
    finish(&mut e, result, ());
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_TableViewport_nativePreDraw(
    mut e: JNIEnv<'_>, view: JObject<'_>,
) {
    let result = catch_unwind(AssertUnwindSafe(|| predraw(&mut e, &view)));
    finish(&mut e, result, ());
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_TableViewport_nativeDispatchKeyEvent(
    mut e: JNIEnv<'_>, view: JObject<'_>, event: JObject<'_>,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| dispatch(&mut e, &view, &event)));
    finish(&mut e, result, -1)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_TableViewport_nativeFocusSearch(
    mut e: JNIEnv<'_>, view: JObject<'_>, focused: JObject<'_>, direction: jint,
) {
    let result = catch_unwind(AssertUnwindSafe(|| focus_search(&mut e, &view, &focused, direction)));
    finish(&mut e, result, ());
}
