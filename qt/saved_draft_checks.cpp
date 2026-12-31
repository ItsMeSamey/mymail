// Offscreen window and private core. A local revision can be newer than its server copy.
#include <QtWidgets>
#include <iostream>
#define main runMailbox
#include "main.cpp"
#undef main

namespace {
Composer *visibleComposer() {
    for (auto widget : QApplication::topLevelWidgets())
        if (auto editor = dynamic_cast<Composer *>(widget); editor && editor->isVisible()) return editor;
    return nullptr;
}
QJsonObject owner(int n) {
    return {{"host","mail.invalid"}, {"user",QString("owner%1@example.invalid").arg(n)}};
}
QString marker(QString name) { return QDir::home().filePath(name); }
void mark(QString name) { QFile(marker(name)).open(QIODevice::WriteOnly); }

int fixture() {
    const QJsonObject inbox{{"id",0},{"name","Inbox"},{"key","INBOX"},{"unifiedFolder","inbox"}};
    const QJsonObject drafts{{"id",1},{"name","Saved"},{"key","Saved"},{"unifiedFolder","drafts"}};
    const QJsonArray folders{inbox,drafts};
    const QString key = "imap:12:8";
    const QString id(64, 'b');
    QJsonObject receipt{{"id",id},{"subject","Same subject"},{"revision",4},{"providerSynced",false},
                        {"providerFolder","Saved"},{"providerKey",key}};
    auto other = receipt;
    other["id"] = QString(64, 'a');
    other["providerFolder"] = "Old Drafts";
    other["providerSynced"] = true;
    other["uncertain"] = true;
    int account = -1;
    QString body = "Unsynced changes";
    std::string line;
    while (std::getline(std::cin,line)) {
        const auto request = QJsonDocument::fromJson(QByteArray::fromStdString(line)).object();
        const auto action = request.value("action").toString();
        QJsonObject reply;
        // An isolated profile starts with its cache and no approved MySync owner.
        if (action == "centeral-credential-import") return 91;
        if (action == "cache" && request["startup"].toBool()) {
            mark("ready");
        }
        if (action == "unified" || (action == "cache" && request["startup"].toBool())) {
            const bool saved = request["unifiedFolder"] == "drafts";
            QJsonArray accounts;
            for (int i : {0,1}) accounts.append(QJsonObject{{"index",i},{"owner",owner(i)},{"folders",folders},
                {"folder",saved ? 1 : 0},{"cached",true}});
            QJsonArray rows;
            if (saved) for (int i : {0,1})
                rows.append(QJsonObject{{"id",i},{"key",key},{"accountIndex",i},{"subject","Same subject"},{"read",true}});
            reply = {{"unified",true},{"accountCounts",accounts},{"rows",rows},{"folder",saved ? 1 : 0},
                {"unifiedFolder",saved ? "drafts" : "inbox"},{"folders",QJsonArray{
                    QJsonObject{{"name","Inbox"},{"key","inbox"}},QJsonObject{{"key","Drafts"},{"unifiedFolder","drafts"}}}}};
        } else if (action == "cache" || action == "read") {
            if (action == "cache") account = request["id"] == owner(1) ? 1 : 0;
            const bool saved = action == "read" || request["changes"].toObject()["folderKey"] == "Saved";
            reply = {{"draftOwner",owner(account)},{"cached",true},{"number",1},{"folder",saved ? 1 : 0},
                     {"folders",saved ? folders : QJsonArray{inbox}},{"rows",QJsonArray{}}};
            if (saved) reply["rows"] = QJsonArray{QJsonObject{{"key",key},{"id",0},{"read",true},{"subject","Same subject"}}};
            if (action == "read" && request["key"] == key) {
                reply["rows"] = QJsonArray{QJsonObject{{"key",key},{"id",0},{"read",true},{"subject","Same subject"},
                    {"date",QDateTime(QDate::currentDate(),QTime(11,22,41)).toMSecsSinceEpoch()}}};
                reply["selected"] = 0;
                reply["body"] = "Original";
                reply["original"] = QJsonObject{{"id",31},{"size",78}};
            }
        } else if (action == "message-source" && request["path"] == "draft-copy" &&
                   request["id"] == 31 && request["owner"] == owner(0) && account == 0 &&
                   request["key"] == key && request["folderKey"] == "Saved") {
            reply = {{"id",31},{"owner",owner(0)},{"key",key},{"folderKey","Saved"},{"plainCopy",true},
                     {"editor",QJsonObject{{"body","Provider draft"},{"bcc","copy@example.invalid"}}}};
        } else if (action.startsWith("draft-") && account >= 0 && request["owner"] == owner(account)) {
            if (action == "draft-list") {
                reply = {{"drafts",account ? QJsonArray{other,receipt} : QJsonArray{}}};
            } else if (action == "draft-sync" && account == 1 && request["draftId"] == id) {
                mark("pending");
                reply = {{"draftSynced",false},{"draftOwner",owner(1)}};
            } else if (account == 1 && request["id"] == id && request["revision"] == receipt["revision"]) {
                if (action == "draft-read")
                    reply = {{"draft",receipt},{"editor",QJsonObject{{"body",body},{"subject","Same subject"}}}};
                if (action == "draft-save" && !request.contains("createToken")) {
                    body = request["changes"].toObject()["body"].toString();
                    if (receipt["revision"] == 4 && body == "First edit") {
                        mark("saving");
                        for (int i = 0; i < 250 && !QFile::exists(marker("release")); ++i) QThread::msleep(10);
                        if (!QFile::exists(marker("release"))) return 19;
                        receipt["revision"] = 5;
                    } else if (receipt["revision"] == 5 && body == "Offline edit") {
                        receipt["revision"] = 6;
                    } else return 20;
                    reply = {{"draft",receipt},{"durability","synced"}};
                }
            }
        }
        if (reply.isEmpty()) { mark("unexpected"); return 10; }
        std::cout << QJsonDocument(reply).toJson(QJsonDocument::Compact).constData() << std::endl;
    }
    return 0;
}

void driveWindow() {
    auto timer = new QTimer(QCoreApplication::instance());
    QTimer::singleShot(10000, [] { qCritical("Draft test timed out"); QCoreApplication::exit(11); });
    QObject::connect(timer,&QTimer::timeout,[step=0]() mutable {
        if (QFile::exists(marker("unexpected"))) return QCoreApplication::exit(12);
        QMainWindow *window = nullptr;
        for (auto widget : QApplication::topLevelWidgets())
            if (auto w = qobject_cast<QMainWindow *>(widget); w && w->isVisible()) window = w;
        if (!window || !QFile::exists(marker("ready"))) return;
        auto nav = window->findChild<QComboBox *>("accountNav");
        auto rail = window->findChild<QListView *>("folderRail");
        auto rows = window->findChild<QListWidget *>("inboxRows");
        auto bar = window->findChild<QToolBar *>("mailboxToolbar");
        auto edit = window->findChild<QAction *>("editSavedDrafts");
        auto fallback = window->findChild<QToolButton *>("draftsFolder");
        auto items = qobject_cast<QMenu *>(QApplication::activePopupWidget());
        auto choose = [items](QMenu *menu, QAction *action) {
            // A submenu opened through popup() has no native parent menu
            // chain. Close the old list before waiting for its replacement.
            QPointer<QMenu> previous(items);
            menu->setActiveAction(action);
            QKeyEvent enter(QEvent::KeyPress, Qt::Key_Return, Qt::NoModifier);
            QApplication::sendEvent(menu, &enter);
            if (previous && previous->isVisible()) previous->close();
        };
        if (!nav || nav->count() != 3 || !rail || !rows || !bar || !edit || !fallback) return;
        if (step == 0) {
            if (edit->isVisible() || fallback->isVisible()) return QCoreApplication::exit(13);
            ++step;
            return rail->activated(rail->model()->index(1,0));
        }
        if (step == 1 || step == 4) {
            if (!edit->isVisible() || rows->count() != 2 || (step == 4 && !QFile::exists(marker("pending")))) return;
            rows->setCurrentRow(1,QItemSelectionModel::NoUpdate);
            ++step;
            auto button = qobject_cast<QToolButton *>(bar->widgetForAction(edit));
            if (fallback->isVisible() || !button || !button->isVisible() || button->icon().isNull() ||
                button->toolButtonStyle() != Qt::ToolButtonIconOnly) return QCoreApplication::exit(27);
            return button->click();
        }
        if (step == 2 || step == 5 || step == 20 || step == 21 || step == 23) {
            if (!items || items->objectName() != "savedDraftItems") return;
            auto accounts = items->findChild<QMenu *>("draftAccounts");
            auto remove = items->findChild<QMenu *>("deleteSavedDraft");
            if (QApplication::activeModalWidget() || !accounts || accounts->actions().size() != 2 || !remove ||
                !accounts->actions().at(step == 20 ? 0 : 1)->isChecked()) return QCoreApplication::exit(14);
            if (step == 20) {
                if (!remove->isEmpty()) return QCoreApplication::exit(29);
                step = 21;
                accounts->popup(items->pos());
                return choose(accounts, accounts->actions().last());
            }
            if (remove->actions().size() != 2 || !items->defaultAction() ||
                !items->defaultAction()->text().contains("Saved locally") ||
                !remove->actions().first()->text().contains("Delivery uncertain")) return QCoreApplication::exit(15);
            if (step == 2) {
                step = 20;
                accounts->popup(items->pos());
                return choose(accounts, accounts->actions().first());
            }
            if (step == 21) {
                step = 22;
                remove->popup(items->pos());
                return choose(remove, remove->actions().last());
            }
            step = step == 23 ? 3 : 6;
            return choose(items, items->defaultAction());
        }
        if (step == 22) {
            auto confirm = qobject_cast<QMessageBox *>(QApplication::activeModalWidget());
            if (!confirm) return;
            if (confirm->defaultButton() != confirm->button(QMessageBox::Cancel) ||
                !confirm->informativeText().contains("owner1@example.invalid")) return QCoreApplication::exit(31);
            confirm->button(QMessageBox::Cancel)->click();
            qInfo("PASS nonmodal draft account menu, delivery warning and cancel deletion");
            step = 23;
            return edit->trigger();
        }
        if (step == 30) {
            if (!QFile::exists(marker("saving"))) return;
            auto editor = visibleComposer();
            if (!editor || !editor->isEnabled()) return QCoreApplication::exit(21);
            auto body = editor->findChild<QPlainTextEdit *>();
            body->selectAll();
            body->insertPlainText("Offline edit");
            QKeyEvent escape(QEvent::KeyPress, Qt::Key_Escape, Qt::NoModifier);
            QApplication::sendEvent(editor, &escape);
            if (!editor->isVisible()) return QCoreApplication::exit(32);
            mark("release");
            step = 4;
            return;
        }
        if (step == 3 || step == 6) {
            auto editor = visibleComposer();
            if (!editor) return;
            auto body = editor->findChild<QPlainTextEdit *>();
            if (!body || editor->draftOwner() != owner(1) || editor->draftReceipt()["revision"].toInt() != (step == 3 ? 4 : 6) ||
                body->toPlainText() != (step == 3 ? "Unsynced changes" : "Offline edit")) return QCoreApplication::exit(16);
            if (step == 3) {
                body->selectAll();
                body->insertPlainText("First edit");
                step = 30;
                return;
            }
            qInfo("PASS exact draft owner, provider folder, UID and edits during blocked autosave");
            editor->accept();
            ++step;
            window->resize(720,580);
            rows->setCurrentRow(0,QItemSelectionModel::NoUpdate);
            return rows->itemActivated(rows->currentItem());
        }
        if (step == 7) {
            auto action = window->findChild<QAction *>("editDraft");
            if (!action || !action->isVisible()) return;
            auto date = window->findChild<QLabel *>("readerDate");
            auto actions = window->findChild<QToolBar *>("messageToolbar");
            if (!date || !date->isVisible() || date->text() != "11:22" || !actions ||
                actions->mapTo(window,QPoint()).x() - date->mapTo(window,QPoint(date->width(),0)).x() != 4 ||
                actions->height() != bar->height()) return QCoreApplication::exit(28);
            qInfo("PASS contextual reader date beside actions, toolbar height unchanged");
            step = 70;
            return action->trigger();
        }
        if (step == 70) {
            auto prompt = qobject_cast<QMessageBox *>(QApplication::activeModalWidget());
            if (!prompt) return;
            if (!prompt->text().contains("plain-text")) return QCoreApplication::exit(22);
            for (auto button : prompt->buttons()) {
                if (prompt->buttonRole(button) == QMessageBox::AcceptRole) {
                    step = 71;
                    return button->click();
                }
            }
            return QCoreApplication::exit(23);
        }
        if (step == 71) {
            auto editor = visibleComposer();
            if (!editor) return;
            if (!editor->draftReceipt().isEmpty() || editor->draftOwner() != owner(0) ||
                editor->message()["body"] != "Provider draft" || editor->message()["bcc"] != "copy@example.invalid")
                return QCoreApplication::exit(24);
            qInfo("PASS provider-only draft on compact reader preserves identity and Bcc");
            editor->accept();
            auto back = window->findChild<QToolButton *>("backToMessages");
            if (window->width() >= 760 || !back || !back->isVisible() || !back->isEnabled() ||
                !rail->isVisible() || !rail->isEnabled() || !nav->isEnabled()) return QCoreApplication::exit(25);
            back->click();
            if (!rows->isVisible() || back->isVisible()) return QCoreApplication::exit(26);
            qInfo("PASS compact sidebar and Back to Messages");
            step = 72;
            nav->setCurrentIndex(1);
            return nav->activated(1);
        }
        if (step == 72) {
            if (!fallback->isVisible() || rows->isVisible()) return;
            if (edit->isVisible()) return QCoreApplication::exit(17);
            step = 8;
            return fallback->click();
        }
        if (step == 8 && items && items->isVisible()) {
            if (items->actions().last()->isEnabled() || items->actions().last()->text() != "No local drafts" ||
                items->findChild<QMenu *>("draftAccounts")) return QCoreApplication::exit(18);
            qInfo("PASS local draft access without a provider folder");
            QCoreApplication::quit();
        }
    });
    timer->start(25);
}
Q_COREAPP_STARTUP_FUNCTION(driveWindow)
}

int main(int argc, char **argv) {
    if (argc == 2 && QByteArray(argv[1]) == "--core") return fixture();
    if (argc != 2 || QByteArray(argv[1]) != "--smoke") return 1;
    QTemporaryDir home;
    if (!home.isValid()) return 1;
    for (auto key : {"HOME","XDG_DATA_HOME","XDG_CONFIG_HOME","XDG_CACHE_HOME","XDG_RUNTIME_DIR"})
        qputenv(key,home.path().toUtf8());
    qputenv("QT_QPA_PLATFORM","offscreen");
    QLocale::setDefault(QLocale::c());
    argv[1] = nullptr;
    return runMailbox(1,argv);
}
