//! Asynchronous GTK setup. The parent owns the dialog, its inputs and
//! its one-shot response; no GTK main-loop nesting or account borrow.
use super::*;
use crate::store::login::{self, Applied, Change, Entry};

unsafe extern "C" {
    fn gtk_dialog_new() -> Widget;
    fn gtk_dialog_get_content_area(dialog: Widget) -> Widget;
    fn gtk_dialog_add_button(dialog: Widget, label: *const c_char, response: i32) -> Widget;
    fn gtk_window_set_transient_for(window: Widget, parent: Widget);
    fn gtk_window_set_modal(window: Widget, modal: i32);
    fn gtk_window_set_destroy_with_parent(window: Widget, enabled: i32);
    fn gtk_container_set_border_width(container: Widget, width: u32);
    fn gtk_entry_set_visibility(entry: Widget, visible: i32);
    fn gtk_entry_set_input_purpose(entry: Widget, purpose: i32);
    fn gtk_entry_new() -> Widget;
    fn gtk_entry_set_text(entry: Widget, text: *const c_char);
    fn gtk_entry_get_text(entry: Widget) -> *const c_char;
    fn gtk_entry_set_max_length(entry: Widget, chars: i32);
}

pub(super) struct Form {
    origin: crate::store::MaildirPickerOrigin,
    pub(super) fields: [Widget; 4],
    manage: bool,
    user: Widget,
    password: Widget,
    error: Widget,
}

unsafe fn available(s: &Window, manage: bool) -> bool {
    let a = &s.account;
    a.alive.load(Ordering::Acquire) && !a.busy.get() && a.dialog.get().is_null()
        && if manage {
            actionable(a.root) && can_open_file(s, a.manage)
                && !super::super::service_ui::changing_service(s.settings)
                && s.app.try_borrow().is_ok_and(|app| app.manages_imap_password())
        } else {
            actionable(a.imap) && can_open_file(s, a.imap)
                && s.app.try_borrow().is_ok_and(|app| app.offers_imap_setup())
        }
}

pub(super) unsafe extern "C" fn open(button: Widget, data: Widget) {
    let s = &*data.cast::<Window>();
    let a = &s.account;
    let manage = button == a.manage;
    if (button != a.imap && !manage) || !actionable(button) || !available(s, manage) { return; }
    let Some(origin) = s.app.borrow().maildir_picker_origin() else { return };
    let d = gtk_dialog_new();
    gtk_widget_set_name(d, c"smallthingz-mail".as_ptr());
    gtk_window_set_title(d, cstring(if manage { crate::catalog::IMAP_MANAGE } else { crate::catalog::ADD_IMAP }).as_ptr());
    gtk_window_set_transient_for(d, a.root);
    gtk_window_set_destroy_with_parent(d, 1);
    gtk_window_set_modal(d, 1);
    let content = gtk_box_new(1, 6);
    gtk_container_set_border_width(content, 16);
    let scroll = gtk_scrolled_window_new(ptr::null_mut(), ptr::null_mut());
    gtk_scrolled_window_set_policy(scroll, 2, 1);
    gtk_container_add(scroll, content);
    gtk_box_pack_start(gtk_dialog_get_content_area(d), scroll, 1, 1, 0);
    gtk_window_set_default_size(d, 420, if manage { 320 } else { 600 });
    let label = |text: &str| {
        let prompt = gtk_label_new_with_mnemonic(cstring(text).as_ptr());
        gtk_label_set_xalign(prompt, 0.0);
        gtk_label_set_line_wrap(prompt, 1);
        gtk_label_set_max_width_chars(prompt, 46);
        gtk_box_pack_start(content, prompt, 0, 1, 0);
        prompt
    };
    label(if manage { crate::catalog::IMAP_CHANGE } else { crate::catalog::IMAP_NOTICE });
    let field = |title: &str, initial: &str| {
        let prompt = label(title);
        let entry = gtk_entry_new();
        // Higher than every legal field. Overlong paste must fail validation.
        gtk_entry_set_max_length(entry, 16384);
        gtk_entry_set_text(entry, cstring(initial).as_ptr());
        gtk_label_set_mnemonic_widget(prompt, entry);
        gtk_box_pack_start(content, entry, 0, 1, 0);
        entry
    };
    let fields = if manage { [ptr::null_mut(); 4] } else {
        [field("_Server", ""), field("_Port", "993"), field("PREAUTH _label", ""), field("_Mailbox", "INBOX")]
    };
    let user = field("_Username", "");
    let password = field("App pass_word", "");
    gtk_entry_set_visibility(password, 0);
    gtk_entry_set_input_purpose(password, 8); // GTK_INPUT_PURPOSE_PASSWORD
    let error = label("");
    if manage { gtk_dialog_add_button(d, c"_Remove sign-in".as_ptr(), 1); }
    gtk_dialog_add_button(d, c"_Cancel".as_ptr(), -6);
    gtk_dialog_add_button(d, c"S_ave".as_ptr(), -3);
    a.chooser_visit.set(a.chooser_visit.get().wrapping_add(1));
    a.opening.set(Some(Offer::Imap(Form { origin, fields, manage, user, password, error })));
    a.dialog.set(d);
    connect(d, c"destroy", destroyed as *const (), data);
    connect(d, c"response", submit as *const (), data);
    gtk_widget_show_all(d);
}

unsafe extern "C" fn destroyed(d: Widget, data: Widget) {
    let a = &(*data.cast::<Window>()).account;
    if a.dialog.get() == d {
        a.dialog.set(ptr::null_mut());
        a.opening.take();
    }
}

unsafe extern "C" fn submit(d: Widget, id: i32, data: Widget) {
    let s = &*data.cast::<Window>();
    let a = &s.account;
    if a.dialog.get() != d { return; }
    if id != -3 && id != 1 { gtk_widget_destroy(d); return; }
    if !actionable(d) || !mapped_modal(d).is_null() { return; }
    let Some(Offer::Imap(form)) = a.opening.take() else { return };
    if id == 1 && !form.manage { a.opening.set(Some(Offer::Imap(form))); return; }
    let parse = || {
        if id == 1 && form.manage { return Ok(Entry::Password(Change::Forget)); }
        let value = |entry: Widget| {
            if entry.is_null() { return Ok(""); }
            CStr::from_ptr(gtk_entry_get_text(entry)).to_str().map_err(|_| "Invalid text.")
        };
        let [server, port, account, mailbox] = form.fields;
        Entry::parse(value(server)?, value(port)?, value(account)?, value(mailbox)?,
            value(form.user)?, value(form.password)?, form.manage)
    };
    let setup = match parse() {
        Ok(setup) => setup,
        Err(message) => {
            let error = form.error;
            a.opening.set(Some(Offer::Imap(form)));
            gtk_label_set_text(error, cstring(message).as_ptr());
            return;
        }
    };
    let visit = a.chooser_visit.get();
    a.dialog.set(ptr::null_mut());
    gtk_widget_destroy(d);
    if visit != a.chooser_visit.get() || !available(s, form.manage) { return; }
    let setup = match setup {
        Entry::Preauth(setup) => setup,
        Entry::Password(change) => {
            let job = s.app.borrow().sign_in_job(&form.origin, change);
            match job {
                Ok(job) => start_job(s, job),
                Err(e) => s.set_notice(&e),
            }
            return;
        }
    };
    let staged = {
        let Ok(current) = s.app.try_borrow_mut() else { return };
        current.stage_imap_setup(&form.origin, setup)
    };
    match staged {
        Ok(Some(mut next)) => {
            s.prefs.restore_account(&mut next);
            publish_chosen(s, next, None);
        }
        Err(e) => s.set_notice(&e),
        Ok(None) => {}
    }
}

struct Done {
    window: usize,
    alive: Arc<AtomicBool>,
    receipt: login::Receipt,
}

unsafe fn start_job(s: &Window, job: login::Job) {
    let window = s as *const Window as usize;
    let alive = s.account.alive.clone();
    s.account.begin(false);
    s.set_notice("Updating sign-in…");
    if std::thread::Builder::new().name("mail-sign-in".into()).spawn(move || {
        let done = Box::new(Some(Done { window, alive, receipt: job.run() }));
        super::super::g_idle_add_full(0, complete, Box::into_raw(done).cast(), Some(release_sign_in));
    }).is_err() {
        s.account.finish();
        s.set_notice("Could not start sign-in update.");
    }
}

// GLib owns the allocation even if the source is removed before dispatch.
unsafe extern "C" fn release_sign_in(data: Widget) {
    drop(unsafe { Box::from_raw(data.cast::<Option<Done>>()) });
}

unsafe extern "C" fn complete(data: Widget) -> i32 {
    let Some(done) = (unsafe { (*data.cast::<Option<Done>>()).take() }) else { return 0 };
    if !done.alive.load(Ordering::Acquire) { return 0; }
    let s = &*(done.window as *const Window);
    s.account.finish();
    if !done.alive.load(Ordering::Acquire) { return 0; }
    let result = s.app.borrow().finish_sign_in(done.receipt);
    match result {
        Ok(Applied::New(mut next)) => {
            s.prefs.restore_account(&mut next);
            publish_chosen(s, next, None);
        }
        Ok(Applied::Message(note)) => s.set_notice(note),
        Err(e) => s.set_notice(&e),
        Ok(Applied::Retired) => {}
    }
    0
}
