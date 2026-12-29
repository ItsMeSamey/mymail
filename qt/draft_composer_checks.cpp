// Focused synthetic native composer fixture, no mail account or service.
#include "composer.hpp"
#include <QTemporaryDir>
#include <QElapsedTimer>
#include <cstdio>

static bool waitFor(const std::function<bool()> &predicate) {
    QElapsedTimer elapsed;elapsed.start();
    while (!predicate() && elapsed.elapsed()<5000) {
        QCoreApplication::processEvents(QEventLoop::AllEvents,10);
        QThread::msleep(1);
    }
    return predicate();
}
static bool drop(QWidget *widget,const QMimeData &mime,Qt::DropActions actions,Qt::DropAction *accepted=nullptr) {
    QDragEnterEvent enter(QPoint(4,4),actions,&mime,Qt::LeftButton,Qt::NoModifier);
    QApplication::sendEvent(widget,&enter);
    if (!enter.isAccepted()) return false;
    QDropEvent event(QPointF(4,4),actions,&mime,Qt::LeftButton,Qt::NoModifier);
    QApplication::sendEvent(widget,&event);
    if (accepted) *accepted=event.dropAction();
    return event.isAccepted();
}
// Native Wayland QMimeData::retrieveData returns the original QByteArray.
// Base setData() instead canonicalizes its text/uri-list via QUrl, so
// adversarial wire tests use the native-like byte retrieval seam.
class RawUriMime final : public QMimeData {
    QByteArray raw;
public:
    explicit RawUriMime(QByteArray bytes):raw(std::move(bytes)){}
    QStringList formats() const override {return {QStringLiteral("text/uri-list")};}
protected:
    QVariant retrieveData(const QString &format,QMetaType type) const override {
        if (format==QStringLiteral("text/uri-list") && type.id()==QMetaType::QByteArray) return raw;
        return QMimeData::retrieveData(format,type);
    }
};
static int attachmentInputChecks() {
    QTemporaryDir dir;
    if (!dir.isValid()) return 91;
    const auto write=[&](const QString &name,const QByteArray &bytes) {
        QFile file(dir.filePath(name));return file.open(QIODevice::WriteOnly)&&file.write(bytes)==bytes.size();
    };
    if (!write("first.txt","exact-first") || !write("second.txt","second") ||
        !write("pinned.txt","descriptor-owned")) return 91;
#ifdef Q_OS_LINUX
    // Deterministic ownership test independent of worker scheduling.
    auto pinned=MailComposerInput::pin({dir.filePath("pinned.txt")},0,0);
    if (!pinned.job || !QFile::remove(dir.filePath("pinned.txt"))) return 91;
    auto captured=MailComposerInput::capture(pinned.job);
    if (captured.error!=MailComposerInput::Error::None || captured.files.size()!=1 ||
        captured.files.front().bytes!="descriptor-owned") return 91;
#endif
    QWidget parent;parent.show();
    Composer editor(&parent);
    if (!editor.edit(QJsonObject{{"body","original"}})) return 91;
    auto *body=editor.findChild<QPlainTextEdit*>();
    auto *list=editor.findChild<QListWidget*>("mailComposerAttachments");
    auto *cancel=editor.findChild<QPushButton*>("mailComposerCancelAttachment");
    if (!body || !list || !cancel) return 91;
    QCoreApplication::processEvents();
    using MailComposerInput::OfferKind;
    const auto exactUri=QUrl::fromLocalFile(dir.filePath("second.txt")).toEncoded();
    RawUriMime rawLocal("# comment\n"+exactUri+"\n");
    if (MailComposerInput::offer(&rawLocal).kind!=OfferKind::Files ||
        MailComposerInput::offer(&rawLocal).paths!=QStringList{dir.filePath("second.txt")}) return 91;
    RawUriMime localhost("file://localhost"+QUrl::fromLocalFile(dir.filePath("second.txt")).path(QUrl::FullyEncoded).toLatin1()+"\n");
    if (MailComposerInput::offer(&localhost).kind!=OfferKind::Files) return 91;
    RawUriMime remoteRaw("https://example.invalid/a%2f?q=x\n");
    if (MailComposerInput::offer(&remoteRaw).kind!=OfferKind::Text) return 91;
    const std::vector<QByteArray> invalid={
        "file://localhost:/tmp/x\n","file://%6cocalhost/tmp/x\n","file://user@localhost/tmp/x\n",
        "file://host/tmp/x\n","file:///tmp/%GG\n","file:///tmp/%FF\n","file:///tmp/%00\n",
        "file:///tmp/x?\n","file:///tmp/x#\n","file:relative\n","file:////server/x\n",
        "file:///tmp/x\njunk\n","https://example.invalid/%GG\n",
        exactUri+"\nhttps://example.invalid/\n"};
    for (const auto &bytes:invalid) {
        RawUriMime raw(bytes);
        if (raw.data("text/uri-list")!=bytes || MailComposerInput::offer(&raw).kind!=OfferKind::InvalidFiles ||
            drop(body->viewport(),raw,Qt::CopyAction) || editor.attachmentsPending() || list->count()) return 91;
    }
    const auto part=[&](int n){return editor.message().value("attachments").toArray().at(n).toObject();};
    QMimeData local;local.setUrls({QUrl::fromLocalFile(dir.filePath("first.txt"))});
    Qt::DropAction action=Qt::IgnoreAction;
    const auto originalToken=editor.draftToken();
    if (!drop(body->viewport(),local,Qt::CopyAction|Qt::MoveAction,&action) ||
        action!=Qt::CopyAction || !editor.attachmentsPending() || editor.submissionAvailable(originalToken) ||
        editor.buttons.button(QDialogButtonBox::Save)->isEnabled() || !body->isEnabled()) return 92;
    // A real sender may release the temporary export immediately after
    // native Copy completes; pinned inode bytes must survive removal.
    if (!QFile::remove(dir.filePath("first.txt")) || !waitFor([&]{return !editor.attachmentsPending();})) return 92;
    if (list->count()!=1 || body->toPlainText()!="original" ||
        QByteArray::fromBase64(part(0).value("data").toString().toLatin1())!="exact-first" ||
        !editor.buttons.button(QDialogButtonBox::Save)->isEnabled() || !editor.submissionAvailable(originalToken)) return 92;
    QMimeData second;second.setUrls({QUrl::fromLocalFile(dir.filePath("second.txt"))});
    if (drop(body->viewport(),second,Qt::MoveAction) || list->count()!=1) return 93;
    QMimeData mixed;mixed.setUrls({QUrl::fromLocalFile(dir.filePath("second.txt")),QUrl("https://example.invalid")});
    if (drop(body->viewport(),mixed,Qt::CopyAction) || list->count()!=1) return 93;
#ifdef Q_OS_LINUX
    const auto fifo=dir.filePath("pipe");
    if (::mkfifo(QFile::encodeName(fifo).constData(),0600)!=0) return 93;
    QMimeData bad;bad.setUrls({QUrl::fromLocalFile(dir.filePath("second.txt")),QUrl::fromLocalFile(fifo)});
    if (drop(body->viewport(),bad,Qt::CopyAction) || editor.attachmentsPending() || list->count()!=1) return 93;
#endif
    QFile huge(dir.filePath("huge.bin"));
    if (!huge.open(QIODevice::WriteOnly)||!huge.resize(MailComposerInput::ByteLimit+1)) return 93;
    huge.close();
    QMimeData oversized;oversized.setUrls({QUrl::fromLocalFile(dir.filePath("huge.bin"))});
    if (drop(body->viewport(),oversized,Qt::CopyAction) || list->count()!=1) return 93;
    // File URI paste uses the same owner/capture route; text paste stays text.
    auto *clipboard=QApplication::clipboard();
    auto *filePaste=new QMimeData;filePaste->setUrls(second.urls());clipboard->setMimeData(filePaste);
    body->paste();
    if (!editor.attachmentsPending() || !waitFor([&]{return !editor.attachmentsPending();}) ||
        list->count()!=2 || body->toPlainText()!="original") return 94;
    clipboard->setText(" plain");body->moveCursor(QTextCursor::End);body->paste();
    if (body->toPlainText()!="original plain" || list->count()!=2) return 94;
    auto *remote=new QMimeData;remote->setUrls({QUrl("https://example.invalid/link")});
    remote->setText(" https://example.invalid/link");clipboard->setMimeData(remote);body->paste();
    if (!body->toPlainText().endsWith("https://example.invalid/link") || list->count()!=2) return 94;
    // Back must never lose files still in transit.
    if (!drop(body->viewport(),second,Qt::CopyAction) || !editor.attachmentsPending()) return 95;
    editor.reject();
    if (!editor.isVisible() || !waitFor([&]{return !editor.attachmentsPending();}) ||
        list->count()!=3 || !editor.submissionAvailable(originalToken)) return 95;
    // Cancel/reopen before queued completion; the old bytes must not
    // enter the new editor, even if reading already finished.
    if (!drop(body->viewport(),second,Qt::CopyAction) || !editor.attachmentsPending()) return 95;
    cancel->click();
    if (editor.attachmentsPending()) return 95;
    editor.accept();
    if (!editor.edit(QJsonObject{{"body","new draft"}})) return 95;
    if (!waitFor([&] {
        for (auto *b:editor.findChildren<QPushButton*>()) if (b->text()=="&Attach…") return b->isEnabled();
        return false;
    })) return 95;
    if (list->count()!=0 || body->toPlainText()!="new draft" || editor.attachmentsPending() ||
        editor.submissionAvailable(originalToken)) return 95;
    // A picker nested event loop may outlive its draft. Even a valid file
    // selection must not be attached to the replacement editor.
    QPushButton *attach=nullptr;
    for (auto *b:editor.findChildren<QPushButton*>()) if (b->text()=="&Attach…") attach=b;
    if (!attach || !attach->isEnabled()) return 95;
    auto pickerToken=editor.draftToken();
    editor.pickAttachmentFiles=[&] {
        editor.accept();
        editor.edit(QJsonObject{{"body","replacement"}});
        return QStringList{dir.filePath("second.txt")};
    };
    attach->click();
    if (editor.draftToken()==pickerToken || editor.attachmentsPending() || list->count()!=0 ||
        body->toPlainText()!="replacement" || editor.submissionAvailable(pickerToken)) return 95;
    editor.accept();clipboard->clear();
    std::puts("DESKTOP_COMPOSER_NATIVE_FILE_URI_COPY_PASS");
    std::puts("DESKTOP_COMPOSER_PINNED_ASYNC_ATTACHMENT_PASS");
    return 0;
}

int main(int argc, char **argv) {
    const bool attachmentOnly=argc==2 && QByteArray(argv[1])=="--attachment-input-only";
    // Only the explicit focused entry point owns the private offscreen
    // clipboard. The existing ordinary composer fixture does not touch it.
    std::unique_ptr<QTemporaryDir> privateHome;
    if (attachmentOnly) {
        privateHome=std::make_unique<QTemporaryDir>();
        if (!privateHome->isValid()) return 91;
        qputenv("HOME",privateHome->path().toUtf8());
        qputenv("XDG_CONFIG_HOME",privateHome->filePath("config").toUtf8());
        qputenv("XDG_CACHE_HOME",privateHome->filePath("cache").toUtf8());
        qputenv("XDG_DATA_HOME",privateHome->filePath("data").toUtf8());
        qputenv("QT_QPA_PLATFORM","offscreen");
    }
    QApplication app(argc, argv);
    if (attachmentOnly) return attachmentInputChecks();
    QWidget parent;
    parent.show();
    Composer editor(&parent);
    const QJsonObject owner{{"host","fixture.invalid"},{"user","one@example.invalid"}};
    const QJsonObject receipt{{"id","draft-fixture"},{"revision",3},{"uncertain",true}};
    const QJsonObject part{{"name","note.txt"},{"type","text/plain"},{"size",3},{"data","YWJj"}};
    const QJsonObject fields{{"to","friend@example.invalid"},{"subject","Draft"},
        {"body","one\n\ntwo"},{"receipt",true},{"uncertain",true},{"attachments",QJsonArray{part}}};
    if (!editor.edit(fields,owner,receipt) || editor.draftOwner()!=owner ||
        editor.draftReceipt()!=receipt || !editor.deliveryUncertain()) return 1;
    const auto result=editor.message();
    const auto restored=result.value("attachments").toArray().at(0).toObject();
    if (result.value("body")!=fields.value("body") || !result.value("receipt").toBool() ||
        restored.value("name")!=part.value("name") || restored.value("type")!=part.value("type") ||
        restored.value("size")!=part.value("size") || restored.value("data")!=part.value("data")) return 2;
    int saved=0;
    editor.saveLocal=[&]{++saved;};
    for (auto *button:editor.findChildren<QPushButton *>())
        if (button->text()=="Save draft") return 3;
    editor.findChild<QPlainTextEdit *>()->insertPlainText("edited");
    editor.reject();
    if (saved!=1 || editor.draftCreateToken().size()!=64) return 3;
    const auto edited=editor.message();
    editor.saveLocal=[&]{editor.confirmDiscard("Draft account unavailable");};
    QTimer::singleShot(0,&editor,[]{
        auto box=qobject_cast<QMessageBox *>(QApplication::activeModalWidget());
        if (!box || box->defaultButton()!=box->button(QMessageBox::Cancel)) qFatal("Unsafe close");
        box->button(QMessageBox::Cancel)->click();
    });
    if (editor.close() || !editor.isVisible() || editor.message()!=edited) return 75;
    editor.saveLocal=[&]{++saved;};
    editor.setDraftReceipt(QJsonObject{{"id","draft-fixture"},{"revision",4},{"uncertain",true}});
    if (editor.draftReceipt().value("revision").toInteger()!=4 || !editor.deliveryUncertain()) return 4;
    editor.accept();
    if (!editor.draftOwner().isEmpty() || !editor.draftReceipt().isEmpty() ||
        !editor.draftCreateToken().isEmpty() || editor.deliveryUncertain()) return 5;
    auto bad=fields;
    auto wrong=part; wrong["size"]=4;
    bad["attachments"]=QJsonArray{wrong};
    if (editor.edit(bad,owner,receipt)) return 6;
    if (!editor.edit(QJsonObject{{"body","new"}},owner,{}) || editor.draftSaveUnconfirmed()) return 7;
    editor.markDraftSaveUncertain();
    if (!editor.draftSaveUnconfirmed()) return 8;
    editor.setDraftReceipt(QJsonObject{{"id","recovered"},{"revision",1},{"uncertain",false}});
    if (editor.draftSaveUnconfirmed()) return 9;
    editor.accept();
    if (!editor.draftCreateToken().isEmpty()) return 10;
    auto *list=editor.findChild<QListWidget *>("mailComposerAttachments");
    auto *remove=editor.findChild<QToolButton *>("mailComposerRemoveAttachment");
    if (!list || !remove || !editor.edit(fields,owner,receipt)) return 11;
    auto events=[] { QCoreApplication::processEvents(QEventLoop::AllEvents, 10); };
    events();
    const int one=list->height();
    if (list->isHidden() || one != list->sizeHintForRow(0) + 2*list->frameWidth()) return 12;
    editor.accept();
    auto many=fields;
    QJsonArray four;
    for (int i=0;i<4;++i) {
        auto entry=part; entry["name"]=QStringLiteral("note%1.txt").arg(i);
        four.append(entry);
    }
    many["attachments"]=four;
    if (!editor.edit(many,owner,receipt)) return 13;
    events();
    const int capped=list->height();
    if (list->count()!=4 || capped<=one ||
        capped != list->sizeHintForRow(0)+list->sizeHintForRow(1)+list->sizeHintForRow(2)+2*list->frameWidth()) return 14;
    list->setCurrentRow(3); remove->click(); events();
    if (list->count()!=3 || list->height()!=capped) return 15;
    list->setCurrentRow(2); remove->click(); events();
    if (list->count()!=2 || list->height()>=capped || list->height()<=one) return 16;
    list->setCurrentRow(1); remove->click(); events();
    if (list->count()!=1 || list->height()!=one) return 17;
    list->setCurrentRow(0); remove->click(); events();
    if (list->count()!=0 || !list->isHidden() || !remove->isHidden() ||
        !editor.message().value("attachments").toArray().isEmpty()) return 18;
    editor.accept();
    if (!editor.edit({{"to","sender@example.invalid"},{"subject","Re: test"},{"body","  "}},owner)) return 19;
    editor.reject();
    if (editor.isVisible() || saved!=1) return 20;
    if (!editor.edit({},owner) || !editor.message()["receipt"].toBool() || editor.findChild<QCheckBox *>()) return 21;
    auto body=editor.findChild<QPlainTextEdit *>();
    if (!body) return 22;
    int automatic=0;
    editor.autoSave=[&]{ ++automatic; return true; };
    const QString markup="**Bold** *italic* ~~strike~~ `code`";
    body->insertPlainText(markup+"\n> "+markup);
    body->insertPlainText("!");
    if (!waitFor([&]{ return automatic==1; }) || !editor.isEnabled() || !editor.isVisible()) return 23;
    const auto block=body->document()->firstBlock();
    const auto formats=block.layout()->formats();
    if (formats.size()!=4 || formats[0].format.fontWeight()!=QFont::Bold ||
        !formats[1].format.fontItalic() || !formats[2].format.fontStrikeOut() ||
        !block.next().layout()->formats().isEmpty() || editor.message()["body"]!=markup+"\n> "+markup+"!") return 24;
    body->insertPlainText(" latest");
    editor.reject();
    if (saved!=2 || automatic!=1 || !editor.message()["body"].toString().endsWith(" latest")) return 25;
    editor.accept();
    const QJsonObject safe{{"id","draft-fixture"},{"revision",5},{"uncertain",false}};
    int cleared=0;
    editor.clearLocal=[&]{ ++cleared; editor.done(QDialog::Rejected); };
    if (!editor.edit({{"body","keep"}},owner,safe)) return 26;
    editor.reject();
    if (saved!=2 || cleared || editor.isVisible()) return 27;
    if (!editor.edit({{"body","keep"}},owner,receipt)) return 28;
    body->clear();
    editor.reject();
    if (cleared || editor.isVisible()) return 29;
    if (!editor.edit({{"body","remove"},{"attachments",QJsonArray{part}}},owner,safe)) return 30;
    body->clear();
    editor.reject();
    if (saved!=3 || cleared || list->count()!=1) return 31;
    editor.accept();
    if (!editor.edit({{"body","remove"}},owner,safe)) return 32;
    body->clear();
    editor.reject();
    if (cleared!=1 || editor.isVisible()) return 33;
    std::puts("DESKTOP_COMPOSER_CLEAR PASS");
    std::puts("DESKTOP_COMPOSER_AUTOSAVE_FORMATTING PASS");
    std::puts("DESKTOP_COMPOSER_ATTACHMENT_ROWS PASS");
    std::puts("LOCAL_DRAFT_COMPOSER PASS");
    return 0;
}
