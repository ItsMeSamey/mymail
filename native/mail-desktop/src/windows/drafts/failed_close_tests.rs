use super::*;
use crate::tests::Fixture;
use std::{env, process::Command, time::{Duration, Instant}};

#[link(name = "user32")]
unsafe extern "system" {
    fn GetWindow(window: Hwnd, command: u32) -> Hwnd;
    fn PostMessageW(window: Hwnd, msg: u32, wp: usize, lp: isize) -> i32;
    fn SetWindowsHookExW(kind: i32, proc: unsafe extern "system" fn(i32, usize, isize) -> isize,
                         module: isize, thread: u32) -> isize;
    fn CallNextHookEx(hook: isize, code: i32, wp: usize, lp: isize) -> isize;
    fn UnhookWindowsHookEx(hook: isize) -> i32;
}
#[link(name = "kernel32")]
unsafe extern "system" { fn GetCurrentThreadId() -> u32; }

thread_local! {
    static OWNER: Cell<Hwnd> = const { Cell::new(0) };
    static PROMPTS: Cell<usize> = const { Cell::new(0) };
    static UPDATED_TITLES: Cell<usize> = const { Cell::new(0) };
    static RETAINED: Cell<usize> = const { Cell::new(0) };
}
const EXERCISE: u32 = 0x8001;
const CURRENT_SAVE_ERROR: &str = "fixture: newly selected save error";

// Answer only native message boxes owned by this test's editor on its GUI thread.
unsafe extern "system" fn answer(code: i32, wp: usize, lp: isize) -> isize {
    let prompt = wp as Hwnd;
    if code == 5 && OWNER.get() != 0 && GetWindow(prompt, 4) == OWNER.get() { // HCBT_ACTIVATE, GW_OWNER
        let step = PROMPTS.get();
        PROMPTS.set(step + 1);
        if native_text(prompt).as_deref() == Ok(CURRENT_SAVE_ERROR) {
            UPDATED_TITLES.set(UPDATED_TITLES.get() + 1);
        }
        match step {
            0 => { PostMessageW(prompt, WM_KEYDOWN, 0x1b, 1); } // Escape
            1 => { PostMessageW(prompt, WM_KEYDOWN, 0x0d, 1); } // default choice
            _ => { PostMessageW(GetDlgItem(prompt, OK as i32), 0xf5, 0, 0); } // affirmative BM_CLICK
        }
    }
    CallNextHookEx(0, code, wp, lp)
}

unsafe extern "system" fn exercise(window: Hwnd, msg: u32, wp: usize, lp: isize) -> isize {
    if msg == EXERCISE {
        let edit = state::<Edit<'_>>(window, msg, lp).unwrap();
        let key = edit.session.borrow().title();
        let mut next = Labels::resolve(key, &["fr"]);
        // SaveFailed currently falls back across these locales. Distinguish a
        // stale pre-change prompt snapshot without inventing a translation.
        next.draft[L::SaveFailed.index()] = CURRENT_SAVE_ERROR;
        edit.relabel(window, next);
        SendMessageW(window, WM_COMMAND, RECEIPT as usize, 0);
        SendMessageW(GetDlgItem(window, REPLY_MORE as i32), 0xf5, 0, 0);
        caption(window, REPLY_TO, "pending-reply@");
        caption(window, 203, "Uncommitted subject");
        for step in 0..3 {
            if step == 1 {
                SendMessageW(GetDlgItem(window, CANCEL as i32), 0xf5, 0, 0);
            } else {
                SendMessageW(window, WM_CLOSE, 0, 0);
            }
            if edit.busy.get() { break; } // EndDialog was accepted.
            if edit.session.borrow().is_dirty() && read_text(window, 203).as_deref() == Ok("Uncommitted subject")
                && edit.session.borrow().fields().request_read_receipt
                && GetMenuState(GetSubMenu(GetMenu(window), 0), RECEIPT, 0) & 8 != 0
                && reply_shown(window) && read_text(window, REPLY_TO).as_deref() == Ok("pending-reply@")
                && read_text(window, STATUS).as_deref() == Ok(edit.labels.get().get(L::RetrySave))
            {
                RETAINED.set(RETAINED.get() + 1);
            }
        }
        if !edit.busy.get() { EndDialog(window, 9); } // A failing regression must retire the modal.
        return 1;
    }
    let result = edit_proc(window, msg, wp, lp);
    if msg == INIT {
        OWNER.set(window);
        PostMessageW(window, EXERCISE, 0, 0);
    }
    result
}

#[test]
fn stale_draft_close_keeps_edits_until_explicit_abandonment() {
    const CHILD: &str = "SMALLTHINGS_FAILED_DRAFT_CLOSE_TEST";
    const WITNESS: &str = "observed-native-draft-close";
    let fixture = Fixture::new();
    if env::var_os(CHILD).is_none() {
        let dir = fixture.path().with_file_name("isolated");
        std::fs::create_dir(&dir).unwrap();
        let name = format!("{}::stale_draft_close_keeps_edits_until_explicit_abandonment",
            module_path!().split_once("::").unwrap().1);
        let mut child = Command::new(env::current_exe().unwrap()).args(["--exact", &name])
            .env(CHILD, "1").env("LOCALAPPDATA", &dir).env("TEMP", &dir).env("TMP", &dir).spawn().unwrap();
        let deadline = Instant::now() + Duration::from_secs(15);
        loop {
            if let Some(status) = child.try_wait().unwrap() {
                assert!(status.success() && dir.join(WITNESS).is_file());
                return;
            }
            if Instant::now() >= deadline {
                let _ = child.kill();
                child.wait().unwrap();
                panic!("the isolated draft confirmation did not close");
            }
            std::thread::sleep(Duration::from_millis(20));
        }
    }
    assert!(env::var_os("LOCALAPPDATA").is_some());
    assert_eq!(env::var_os("LOCALAPPDATA"), env::var_os("TEMP"));
    fixture.populate();
    let profile = fixture.path();
    let original = std::fs::read(&profile).unwrap();
    let store = Drafts::open(&profile).unwrap();
    let mut stale = DraftSession::new();
    stale.set(Field::Body, "Saved body".into());
    store.persist(&mut stale, SaveKind::Explicit).unwrap();
    let id = stale.key().unwrap().id;
    let other = Drafts::open(&profile).unwrap();
    let mut winner = other.resume(id).unwrap();
    winner.set(Field::Subject, "Separately saved subject".into());
    other.persist(&mut winner, SaveKind::Explicit).unwrap();
    let labels = Labels::current(stale.title());
    let edit = Edit { store: &store, labels: Cell::new(labels), status: Cell::new(None), receipt_menu: Cell::new(0), session: RefCell::new(stale),
        colors: Cell::new(Theme::read()), changed: Cell::new(0), busy: Cell::new(true) };
    unsafe {
        let hook = SetWindowsHookExW(5, answer, 0, GetCurrentThreadId()); // thread-local WH_CBT
        assert_ne!(hook, 0);
        let result = modal(0, 4101, exercise, &edit);
        OWNER.set(0);
        UnhookWindowsHookEx(hook);
        assert_eq!(result, Some(1));
    }
    assert_eq!((PROMPTS.get(), UPDATED_TITLES.get(), RETAINED.get()), (3, 3, 2));
    let reopened = store.resume(id).unwrap();
    assert_eq!(reopened.key(), winner.key());
    assert_eq!(reopened.fields(), winner.fields());
    assert_eq!(store.list().unwrap().len(), 1);
    assert_eq!(std::fs::read(&profile).unwrap(), original);
    std::fs::write(std::path::PathBuf::from(env::var_os("TEMP").unwrap()).join(WITNESS), b"").unwrap();
}
