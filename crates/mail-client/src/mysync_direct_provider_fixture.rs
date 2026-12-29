//! Test-only real MyMail worker against the actual isolated ORE1 provider.
//! No production command or synthetic principal mint is added to MyMail.
use super::*;
use sha2::{Digest,Sha256};
use std::{fs::{self,OpenOptions},io::Write,os::unix::fs::OpenOptionsExt,path::PathBuf,time::{Duration,Instant}};

fn request(client:&mut Client,value:Value)->Value{
    serde_json::from_str(&client.request(&value.to_string())).expect("typed worker response")
}
#[test]
#[ignore="requires independently approved isolated root-owned MyMail executable and real mode11 provider fixture"]
fn real_mymail_worker_historical_owner_and_no_replay(){
    assert_eq!(std::env::var("MYMAIL_OWNED_FIXTURE").as_deref(),Ok("1"));
    assert_eq!(std::env::current_exe().unwrap(),PathBuf::from("/usr/bin/mymail"));
    let fixture=PathBuf::from(std::env::var_os("MYMAIL_FIXTURE_ROOT").expect("private fixture root"));
    for name in ["XDG_RUNTIME_DIR","XDG_STATE_HOME","XDG_CONFIG_HOME","HOME"]{
        let path=PathBuf::from(std::env::var_os(name).expect("private test environment only"));
        assert!(path.starts_with(&fixture)&&path!=fixture);
    }
    let account="a".repeat(64);let local="b".repeat(64);
    let original=json!({"host":"imap.fixture.invalid","user":"owned-fixture@example.invalid","password":"original-test-only"});
    let updated=json!({"host":"imap.fixture.invalid","user":"owned-fixture@example.invalid","password":"updated-test-only"});
    let mut client=Client::default();
    // Inspect the actual provider owner before any writes or use of the
    // synthetic account. A real user's provider cannot pass this gate.
    let discovered=request(&mut client,json!({"action":"centeral-discover"}));
    let owner=&discovered["centeralOwner"];
    assert_eq!(owner["account"],account);
    assert_eq!(owner["local"],local);
    let rejected=request(&mut client,json!({"action":"centeral-credential-import","account":account}));
    assert_eq!(rejected["syncReviewRequired"],true);
    let mut review=owner.clone();review["action"]=json!("centeral-bind-owner");
    let bound=request(&mut client,review.clone());
    assert_eq!(bound["bound"],true);
    let import=json!({"action":"centeral-credential-import","account":account,"local":local});
    let read=request(&mut client,import.clone());
    assert_eq!(read["accounts"],json!([original.clone()]));
    // Only this test-only fixture seeds the exact original authenticated
    // worker record. The real request/merge/seal/put code stays unchanged.
    client.manual_login=Some(updated.clone());
    client.sync_origin=Some(original.clone());
    let mut publish=json!({"action":"centeral-credential-publish","automatic":true,"account":account,"local":local,"pendingUncertain":true});
    assert_eq!(request(&mut client,publish.clone())["syncUncertain"],true);
    assert_eq!(request(&mut client,import.clone())["accounts"],json!([original]));
    publish["pendingUncertain"]=json!(false);
    assert_eq!(request(&mut client,publish.clone())["synced"],true);
    assert_eq!(request(&mut client,import.clone())["accounts"],json!([updated.clone()]));
    assert_eq!(request(&mut client,publish)["synced"],true);
    assert_eq!(request(&mut client,import.clone())["accounts"],json!([updated.clone()]));
    let newer=json!({"host":"imap.fixture.invalid","user":"owned-fixture@example.invalid","password":"newer-test-only"});
    client.manual_login=Some(newer.clone());
    let wait=|name:&str|{
        let start=Instant::now();
        while !fixture.join(name).is_file(){
            assert!(start.elapsed()<Duration::from_secs(30));
            std::thread::sleep(Duration::from_millis(25));
        }
    };
    // The actual service fixture observes the committed ciphertext and
    // prepares an intentionally mismatched synthetic durable receipt.
    fs::write(fixture.join("consumer-published"),b"ready").unwrap();
    wait("receipt-mismatched");
    let mut retry=json!({"action":"centeral-credential-publish","automatic":true,"account":account,"local":local,"pendingUncertain":true});
    assert_eq!(request(&mut client,retry.clone())["syncUncertain"],true);
    assert_eq!(client.manual_login.as_ref(),Some(&newer));
    fs::write(fixture.join("consumer-mismatch-observed"),b"ready").unwrap();
    wait("receipt-exact");
    assert_eq!(request(&mut client,retry.clone())["syncReconciled"],true);
    assert_eq!(client.manual_login.as_ref(),Some(&newer));
    assert_eq!(client.sync_origin.as_ref(),Some(&updated));
    assert_eq!(request(&mut client,import.clone())["accounts"],json!([updated]));
    // Only a later legitimate local edit pass publishes the newer login.
    retry["pendingUncertain"]=json!(false);
    assert_eq!(request(&mut client,retry)["synced"],true);
    assert_eq!(request(&mut client,import)["accounts"],json!([newer.clone()]));

    // Preferences use separate localDevice (not the local settings JSON).
    let settings=json!({"action":"centeral-settings","account":account,"localDevice":local,
        "keys":["theme"],"local":{"theme":2},"previous":{"theme":1}});
    assert_eq!(request(&mut client,settings.clone())["preferences"]["theme"],2);
    let path=PathBuf::from(std::env::var_os("XDG_STATE_HOME").unwrap()).join("mymail/pending-sync-preference.json");
    assert!(!path.exists());
    // Simulate loss of the reply after an already-applied write: only exact
    // remotely observed bytes can reconcile that pre-existing receipt.
    let write_marker=|hash:&str|{
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        let mut file=OpenOptions::new().write(true).create_new(true).mode(0o600).open(&path).unwrap();
        file.write_all(json!({"account":account,"local":local,"key":"theme","digest":hash}).to_string().as_bytes()).unwrap();
        file.sync_all().unwrap();
    };
    write_marker(&format!("{:x}",Sha256::digest(b"1")));
    assert!(request(&mut client,settings.clone()).get("error").is_some());
    assert!(path.exists());
    // Only the fixture itself removes the deliberately negative receipt.
    fs::remove_file(&path).unwrap();
    write_marker(&format!("{:x}",Sha256::digest(b"2")));
    assert_eq!(request(&mut client,settings.clone())["syncReconciled"],true);
    assert!(!path.exists());
    assert_eq!(request(&mut client,settings)["preferences"]["theme"],2);

    // Retain the reviewed original client. The real provider fixture now
    // retires and starts a same-account successor at the same socket path.
    fs::write(fixture.join("consumer-ready"),b"ready").unwrap();
    let start=Instant::now();
    while !fixture.join("provider-replaced").is_file(){
        assert!(start.elapsed()<Duration::from_secs(30));
        std::thread::sleep(Duration::from_millis(25));
    }
    assert_ne!(request(&mut client,review)["bound"],true);
    assert_eq!(client.manual_login.as_ref(),Some(&newer));
}

#[test]
#[ignore="actual isolated sole/paired provider with no historical credentials, reviewed synthetic seed"]
fn real_mymail_reviewed_initial_seed_is_one_use(){
    assert_eq!(std::env::var("MYMAIL_OWNED_FIXTURE").as_deref(),Ok("1"));
    assert_eq!(std::env::current_exe().unwrap(),PathBuf::from("/usr/bin/mymail"));
    let fixture=PathBuf::from(std::env::var_os("MYMAIL_FIXTURE_ROOT").unwrap());
    for name in ["XDG_RUNTIME_DIR","XDG_STATE_HOME","XDG_CONFIG_HOME","HOME"]{
        let path=PathBuf::from(std::env::var_os(name).unwrap());
        assert!(path.starts_with(&fixture)&&path!=fixture);
    }
    let account="a".repeat(64);let local="b".repeat(64);
    let existing=std::env::var("MYMAIL_FIXTURE_KIND").as_deref()==Ok("initial-existing");
    let record=json!({"host":"imap.fixture.invalid","user":"seed-fixture@example.invalid","password":"seed-test-only"});
    let mut client=Client::default();
    assert!(client.authenticated_portable_current().is_err());
    // No authenticated live mailbox can be synthesized by the actual
    // product's review action; the test only supplies a synthetic worker
    // record for the independently exercised admitted adapter.
    client.manual_login=Some(record.clone());
    assert!(client.authenticated_portable_current().is_err());
    let automatic=json!({"action":"centeral-credential-publish","automatic":true,"account":account,"local":local});
    if !existing{assert_ne!(request(&mut client,automatic)["synced"],true);}
    let provider=centeral_desktop::DesktopCenteral::discover().unwrap();
    let owner=provider.owner();
    assert_eq!(owner["account"],account);assert_eq!(owner["local"],local);
    assert!(provider.seed_reviewed_credentials(record.clone()).is_err());
    assert_eq!(provider.confirm_review(&owner).unwrap()["bound"],true);
    assert_eq!(provider.seed_reviewed_credentials(record.clone()).unwrap(),!existing);
    assert_eq!(provider.confirm_review(&owner).unwrap()["bound"],true);
    assert!(provider.seed_reviewed_credentials(json!({"host":"imap.fixture.invalid","user":"second@example.invalid","password":"no-replay"})).is_err());
    let imported=request(&mut client,json!({"action":"centeral-credential-import","account":account,"local":local}));
    let expected=if existing{json!([{"host":"imap.fixture.invalid","user":"owned-fixture@example.invalid","password":"original-test-only"}])}
        else{json!([record])};
    assert_eq!(imported["accounts"],expected);
}

#[test]
#[ignore="actual two cryptographically paired synthetic providers; exact disposable product-test executable"]
fn real_mymail_paired_seed_update_import(){
    assert_eq!(std::env::var("MYMAIL_OWNED_FIXTURE").as_deref(),Ok("1"));
    assert_eq!(std::env::current_exe().unwrap(),PathBuf::from("/usr/bin/mymail"));
    let root=PathBuf::from(std::env::var_os("MYMAIL_FIXTURE_ROOT").unwrap());
    for name in ["XDG_RUNTIME_DIR","XDG_STATE_HOME","XDG_CONFIG_HOME","HOME"]{
        let path=PathBuf::from(std::env::var_os(name).unwrap());assert!(path.starts_with(&root)&&path!=root);
    }
    let account=std::env::var("MYMAIL_FIXTURE_ACCOUNT").unwrap();
    let local=std::env::var("MYMAIL_FIXTURE_LOCAL").unwrap();
    let stage=std::env::var("MYMAIL_PAIRED_STAGE").unwrap();
    assert!(matches!(stage.as_str(),"seed"|"update"|"read"));
    let first=json!({"host":"imap.fixture.invalid","user":"paired@example.invalid","password":"first-test-only"});
    let next=json!({"host":"imap.fixture.invalid","user":"paired@example.invalid","password":"next-test-only"});
    let mut client=Client::default();
    let response=request(&mut client,json!({"action":"centeral-discover"}));let owner=&response["centeralOwner"];
    assert_eq!(owner["account"],account);assert_eq!(owner["local"],local);
    // Parent verifies the actual dynamic library in /proc/maps before any
    // synthetic write; no fixed delay or untrusted substitute endpoint.
    fs::write(root.join(format!("paired-{stage}-ready")),b"ready").unwrap();
    let start=Instant::now();while !root.join(format!("paired-{stage}-go")).is_file(){
        assert!(start.elapsed()<Duration::from_secs(20));std::thread::sleep(Duration::from_millis(20));
    }
    let mut review=owner.clone();review["action"]=json!("centeral-bind-owner");
    assert_eq!(request(&mut client,review)["bound"],true);
    let import=json!({"action":"centeral-credential-import","account":account,"local":local});
    let publish=json!({"action":"centeral-credential-publish","account":account,"local":local,"automatic":true});
    if stage=="seed"{
        // No fake authenticated production session. Worker test supplies an
        // invented record only to the real reviewed direct-owner adapter.
        assert!(client.authenticated_portable_current().is_err());
        client.manual_login=Some(first.clone());
        assert_ne!(request(&mut client,publish.clone())["synced"],true);
        let provider=centeral_desktop::DesktopCenteral::discover().unwrap();
        let review=provider.owner();assert_eq!(review["account"],account);assert_eq!(review["local"],local);
        assert!(provider.seed_reviewed_credentials(first.clone()).is_err());
        assert_eq!(provider.confirm_review(&review).unwrap()["bound"],true);
        assert!(provider.seed_reviewed_credentials(first.clone()).unwrap());
        assert!(provider.seed_reviewed_credentials(next).is_err());
        assert_eq!(request(&mut client,import)["accounts"],json!([first]));
    }else if stage=="update"{
        assert_eq!(request(&mut client,import.clone())["accounts"],json!([first.clone()]));
        client.manual_login=Some(next.clone());client.sync_origin=Some(first);
        let mut uncertain=publish.clone();uncertain["pendingUncertain"]=json!(true);
        assert_eq!(request(&mut client,uncertain)["syncUncertain"],true);
        assert_eq!(request(&mut client,publish.clone())["synced"],true);
        assert_eq!(request(&mut client,publish)["synced"],true);
        assert_eq!(request(&mut client,import)["accounts"],json!([next]));
    }else{assert_eq!(request(&mut client,import)["accounts"],json!([next]));}
}
