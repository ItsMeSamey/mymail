// Run the window against a private, deterministic core. Both owners reuse the same IMAP UIDs.
#include <QtWidgets>
#include <iostream>
#define main runMailbox
#include "main.cpp"
#undef main

namespace {
QJsonObject owner(int i) {
    return {{"host","mail.invalid"}, {"user",QString("owner%1@example.invalid").arg(i)}};
}

QString path(QString name) { return QDir::home().filePath(name); }
bool exists(QString name) { return QFile::exists(path(name)); }
void signalFile(QString name) { QFile(path(name)).open(QIODevice::WriteOnly); }

int fixture() {
    const QJsonArray folders{
        QJsonObject{{"id",0}, {"key","INBOX"}, {"name","Inbox"}, {"unifiedFolder","inbox"}},
        QJsonObject{{"id",1}, {"key","SENT"}, {"name","Sent"}, {"unifiedFolder","sent"}}};
    auto rows = [&](int index, int folder) {
        QJsonArray result;
        for (int uid : {6, 7}) {
            if (folder && index == 1 && exists(QString("sent%1").arg(uid))) continue;
            if (!folder && uid == 6 && exists(QString("multi%1").arg(index))) continue;
            if (!folder && uid == 7 && exists(QString("deleted%1").arg(index))) continue;
            result.append(QJsonObject{{"key",QString("imap:11:%1").arg(uid)}, {"id",int(result.size())},
                {"sender","Fixture"}, {"read",true}, {"subject",QString("%1 owner%2 uid%3")
                    .arg(folder ? "Sent" : "Inbox").arg(index).arg(uid)}});
        }
        return result;
    };
    int index = -1, folder = -1;
    bool foreground = false;
    auto page = [&] {
        return QJsonObject{{"draftOwner",owner(index)}, {"owner",QJsonArray{"mail.invalid",owner(index)["user"]}},
            {"cached",true}, {"liveConnection",true}, {"trash",true}, {"number",1}, {"folder",folder},
            {"folders",folders}, {"rows",rows(index,folder)}, {"selected",QJsonValue::Null}};
    };
    std::string line;
    while (std::getline(std::cin,line)) {
        const auto request = QJsonDocument::fromJson(QByteArray::fromStdString(line)).object();
        auto action = request.value("action").toString();
        auto command = request.value("changes").toObject();
        QJsonObject reply;
        // An isolated profile starts with its cache and no approved MySync owner.
        if (action == "centeral-credential-import") return 91;
        if (action == "cache" && request["startup"].toBool()) {
            foreground = true;
            signalFile("ready");
        }
        if (action == "backfill") {
            reply = {{"history",true}};
        } else if (action == "unified" || (action == "cache" && request["startup"].toBool())) {
            folder = request["unifiedFolder"] == "sent" ? 1 : 0;
            QJsonArray accounts, merged;
            for (int i : {0, 1})
                accounts.append(QJsonObject{{"index",i},{"owner",owner(i)},{"folders",folders},{"folder",folder},{"cached",true}});
            for (int i : {1, 0}) {
                auto source = rows(i,folder);
                for (int j = source.size() - 1; j >= 0; --j) {
                    auto row = source.at(j).toObject();
                    row["accountIndex"] = i;
                    row["id"] = int(merged.size());
                    merged.append(row);
                }
            }
            reply = {{"unified",true}, {"accountCounts",accounts}, {"rows",merged}, {"folder",folder},
                {"unifiedFolder",folder ? "sent" : "inbox"}, {"folders",QJsonArray{
                    QJsonObject{{"name","Inbox"},{"key","inbox"}},QJsonObject{{"name","Sent"},{"key","sent"}}}}};
            if (exists("deleted1")) signalFile("merged");
        } else if (action == "cache") {
            index = request["id"] == owner(1) ? 1 : request["id"] == owner(0) ? 0 : -1;
            folder = command["folderKey"] == "SENT" ? 1 : 0;
            reply = page();
        } else {
            if (action == "resume") action = command.value("action").toString();
            else command = request;
            if (action == "batch" && folder == 1) {
                const int uid = exists("sent7") ? 6 : 7;
                if (index != 1 || command["folder"].toInt(-1) != 1 || command["path"] != "trash" ||
                    command.value("id") != QJsonArray{QString("imap:11:%1").arg(uid)} || exists("sent6")) {
                    signalFile("wrong");
                    return 31;
                }
                signalFile(QString("sent%1").arg(uid));
                reply = page();
                reply["live"] = true;
            } else if (action == "batch" && exists("multi")) {
                if (folder != 0 || command["folder"].toInt(-1) != 0 || command["path"] != "trash" ||
                    command.value("id") != QJsonArray{"imap:11:6"} || index != (exists("multi0") ? 1 : 0))
                    return 24;
                if (index == 1) {
                    signalFile("second");
                    for (int i = 0; i < 500 && !exists("continue"); ++i) QThread::msleep(10);
                    if (!exists("continue")) return 25;
                }
                signalFile(QString("multi%1").arg(index));
                reply = page();
                reply["live"] = true;
            } else if (action == "read") {
                reply = page();
                const auto row = reply.value("rows").toArray().at(command.value("id").toInt(-1)).toObject();
                const int uid = row.value("key").toString().section(':', -1).toInt();
                if (!uid || command["key"] != row["key"] || command["folder"] != folder) {
                    signalFile("wrong");
                    return 30;
                }
                if (folder == 1 && index == 1 && exists("slowSent")) {
                    if (!foreground || uid != 7 || exists("sentRead")) {
                        signalFile("wrong");
                        return 32;
                    }
                    signalFile("sentRead");
                    for (int i = 0; i < 500 && !exists("releaseSent"); ++i) QThread::msleep(10);
                    if (!exists("releaseSent")) return 33;
                }
                if (foreground && index == 1 && uid == 7 && !exists("releasedRead")) {
                    signalFile("reading");
                    for (int i = 0; i < 500 && !exists("releasedRead"); ++i) QThread::msleep(10);
                    if (!exists("releasedRead")) return 13;
                }
                if (foreground && index == 0) {
                    signalFile("readOther");
                    if (exists("failed") && !exists("lateRead")) {
                        signalFile("readingDirect");
                        for (int i = 0; i < 500 && !exists("lateRead"); ++i) QThread::msleep(10);
                        if (!exists("lateRead")) return 21;
                    }
                }
                reply["selected"] = command["id"];
                reply["body"] = QString("Owner %1 uid%2 open").arg(index).arg(uid);
            } else if (action == "batch") {
                if (folder != 0 || command["folder"].toInt(-1) != 0 || command["path"] != "trash" ||
                    command.value("id") != QJsonArray{"imap:11:7"} || index != (exists("deleted1") ? 0 : 1)) {
                    signalFile("wrong");
                    return 11;
                }
                if (index == 1) {
                    signalFile("held");
                    for (int i = 0; i < 500 && !exists("release"); ++i) QThread::msleep(10);
                    if (!exists("release")) return 12;
                } else if (!exists("failed")) {
                    signalFile("failed");
                    std::cout << "{\"error\":\"Synthetic move failure\"}" << std::endl;
                    continue;
                } else {
                    signalFile("retrying");
                    for (int i = 0; i < 500 && !exists("finish"); ++i) QThread::msleep(10);
                    if (!exists("finish")) return 22;
                }
                signalFile(QString("deleted%1").arg(index));
                reply = page();
                reply["live"] = true;
            } else if (action == "refresh" || action == "warm") {
                reply = page();
                reply["live"] = true;
                if (action == "warm") reply["warmed"] = true;
                if (foreground && exists("multi") && !exists("resume")) {
                    signalFile("refreshing");
                    for (int i = 0; i < 500 && !exists("resume"); ++i) QThread::msleep(10);
                    if (!exists("resume")) return 26;
                }
            }
        }
        std::cout << QJsonDocument(reply).toJson(QJsonDocument::Compact).constData() << std::endl;
    }
    return 0;
}

void driveWindow() {
    auto timer = new QTimer(QCoreApplication::instance());
    QObject::connect(timer, &QTimer::timeout, [step=0, ticks=0]() mutable {
        if (++ticks > 650 || exists("wrong")) {
            qCritical("Delete regression at step %d", step);
            return QCoreApplication::exit(2);
        }
        QMainWindow *window = nullptr;
        for (auto widget : QApplication::topLevelWidgets())
            if (auto w = qobject_cast<QMainWindow *>(widget); w && w->isVisible()) window = w;
        if (!window || !exists("ready")) return;
        window->resize(1150,720);
        auto nav = window->findChild<QComboBox *>("accountNav");
        auto merged = window->findChild<QListWidget *>("inboxRows");
        auto direct = window->findChild<QListWidget *>("accountRows");
        if (!nav || !merged || !direct || nav->count() != 3) return;
        auto button = [&](QString label) -> QAbstractButton * {
            for (auto b : window->findChildren<QAbstractButton *>())
                if (b->isVisible() && (b->text() == label || b->accessibleName() == label)) return b;
            return nullptr;
        };
        auto account = [&](int n) {
            nav->setCurrentIndex(n);
            nav->activated(n);
        };
        auto key = [](QListWidget *view, int code) {
            QKeyEvent event(QEvent::KeyPress, code, Qt::NoModifier);
            QApplication::sendEvent(view,&event);
        };
        auto undoMove = [](QListWidget *view) {
            view->setFocus();
            const auto shortcut = QKeySequence(QKeySequence::Undo)[0];
            QKeyEvent event(QEvent::KeyPress, shortcut.key(), shortcut.keyboardModifiers());
            QApplication::sendEvent(view, &event);
        };
        auto del = [&](QListWidget *view, int row) {
            view->setFocus();
            view->setCurrentRow(row, QItemSelectionModel::NoUpdate);
            key(view,Qt::Key_Delete);
        };
        auto open = [](QListWidget *view, int row) {
            view->setCurrentRow(row, QItemSelectionModel::NoUpdate);
            view->itemActivated(view->item(row));
        };
        auto body = [&](int index, int uid = 7) {
            for (auto reader : window->findChildren<QTextBrowser *>())
                if (reader->isVisible() && reader->toPlainText() == QString("Owner %1 uid%2 open").arg(index).arg(uid)) return true;
            return false;
        };
        switch (step) {
        case 0:
            if (!merged->isVisible() || merged->count() != 4) return;
            del(merged,0);
            if (!merged->item(0)->isHidden() || merged->item(2)->isHidden() || merged->currentRow() != 1)
                return QCoreApplication::exit(3);
            break;
        case 1:
            if (!button("Undo") || !body(1, 6) || merged->currentRow() != 1) return;
            qInfo("PASS keyboard Delete opens the next Unified message before Undo expires");
            undoMove(merged);
            if (merged->item(0)->isHidden() || exists("held")) return QCoreApplication::exit(4);
            qInfo("PASS Delete targets the cursor before read and keyboard Undo restores the row");
            open(merged,0);
            break;
        case 2:
            if (!exists("reading")) return;
            merged->setFocus();
            key(merged,Qt::Key_Space);
            key(merged,Qt::Key_Down);
            key(merged,Qt::Key_Space);
            key(merged,Qt::Key_Down);
            key(merged,Qt::Key_Delete);
            if (!merged->item(0)->isHidden() || !merged->item(1)->isHidden() ||
                merged->currentRow()!=2 || merged->item(2)->isHidden()) return QCoreApplication::exit(27);
            break;
        case 3:
            if (!button("Undo")) return;
            undoMove(merged);
            if (merged->item(0)->isHidden() || merged->item(1)->isHidden()) return QCoreApplication::exit(28);
            qInfo("PASS Space checks, independent cursor, Delete and Undo during a blocked read");
            del(merged,0);
            if (!merged->item(0)->isHidden() || merged->item(2)->isHidden()) return QCoreApplication::exit(14);
            open(merged,2);
            break;
        case 4:
            if (!body(0) || !button("Undo")) return;
            if (exists("releasedRead") || exists("held") || !merged->item(0)->isHidden()) return QCoreApplication::exit(15);
            signalFile("releasedRead");
            break;
        case 5:
            if (!exists("readOther") || !body(0) || !button("Undo")) return;
            button("Undo")->click();
            if (merged->item(0)->isHidden() || merged->currentRow() != 2 || !body(0) || exists("held"))
                return QCoreApplication::exit(16);
            qInfo("PASS deleting during a blocked read then Undo preserves the other owner's same-key reader");
            open(merged,0);
            break;
        case 6: {
            if (!body(1)) return;
            auto bar = window->findChild<QToolBar *>("messageToolbar");
            if (!bar || !bar->isVisible()) return;
            QToolButton *trash = nullptr;
            for (auto action : bar->actions())
                if (action->text() == "Move to trash") trash = qobject_cast<QToolButton *>(bar->widgetForAction(action));
            if (!trash || !trash->isVisible() || !trash->isEnabled()) return;
            trash->click();
            if (!merged->item(0)->isHidden() || merged->item(2)->isHidden()) return QCoreApplication::exit(5);
            break;
        }
        case 7:
            if (!button("Dismiss") || !body(1, 6) || merged->currentRow() != 1) return;
            qInfo("PASS reader Trash also opens the next visible message");
            button("Dismiss")->click();
            break;
        case 8:
            if (!exists("held")) return;
            if (!nav->isEnabled()) return QCoreApplication::exit(6);
            account(2);
            break;
        case 9:
            if (!direct->isVisible() || direct->count() != 2 || !direct->item(1)->text().contains("owner1")) return;
            if (!direct->item(1)->isHidden() || direct->item(0)->isHidden()) return QCoreApplication::exit(17);
            account(1);
            break;
        case 10:
            if (!direct->isVisible() || direct->count() != 2 || !direct->item(1)->text().contains("owner0")) return;
            if (direct->item(1)->isHidden() || exists("deleted1")) return QCoreApplication::exit(7);
            open(direct,1);
            break;
        case 11:
            if (!body(0)) return;
            qInfo("PASS switching to the same owner hides only its pending row and another owner can open the same key");
            del(direct,1);
            if (!direct->item(1)->isHidden() || body(0)) return QCoreApplication::exit(8);
            break;
        case 12:
            if (!button("Dismiss")) return;
            button("Dismiss")->click();
            account(0);
            break;
        case 13:
            if (!merged->isVisible() || merged->count() != 4) return;
            if (!merged->item(0)->isHidden() || !merged->item(2)->isHidden() || merged->item(1)->isHidden() ||
                merged->item(3)->isHidden()) return QCoreApplication::exit(18);
            signalFile("release");
            break;
        case 14:
            if (!exists("failed") || !merged->isVisible() || merged->count() != 3) return;
            if (nav->currentIndex() != 0 || !merged->item(1)->text().contains("owner0 uid7") ||
                merged->item(1)->isHidden()) return QCoreApplication::exit(9);
            qInfo("PASS switching back to Unified shows only the failed delete again");
            account(1);
            break;
        case 15:
            if (!direct->isVisible() || direct->count() != 2 || direct->item(1)->isHidden()) return;
            open(direct,1);
            break;
        case 16:
            if (!exists("readingDirect")) return;
            del(direct,1);
            break;
        case 17:
            if (!button("Dismiss") || !body(0, 6) || direct->currentRow() != 0) return;
            qInfo("PASS deleting the last row previews its predecessor while the old read is blocked");
            button("Dismiss")->click();
            signalFile("lateRead");
            break;
        case 18:
            if (!exists("retrying")) return;
            // The late read reached the UI before the queued batch reached the server.
            if (!direct->item(1)->isHidden() || direct->currentRow() != 0 || !body(0, 6) ||
                !window->findChild<QToolBar *>("messageToolbar")->isVisible())
                return QCoreApplication::exit(23);
            qInfo("PASS direct delete ignores its late read reply");
            signalFile("finish");
            break;
        case 19:
            if (!exists("deleted0") || !direct->isVisible() || direct->count() != 1) return;
            if (!direct->item(0)->text().contains("uid6")) return QCoreApplication::exit(10);
            if (direct->currentRow() != 0 || !body(0, 6)) return;
            account(0);
            break;
        case 20:
            if (!merged->isVisible() || merged->count() != 2 || !exists("merged")) return;
            for (int i : {0, 1})
                if (!merged->item(i)->text().contains("uid6") || merged->item(i)->isHidden()) return QCoreApplication::exit(11);
            qInfo("PASS both owners retain the right messages after merged cache reload");
            signalFile("multi");
            for (auto action : window->findChild<QToolBar *>("mailboxToolbar")->actions())
                if (action->text()=="Refresh") action->trigger();
            break;
        case 21:
            if (!exists("refreshing")) return;
            merged->setFocus();
            key(merged,Qt::Key_Home);
            key(merged,Qt::Key_Space);
            key(merged,Qt::Key_Down);
            key(merged,Qt::Key_Space);
            key(merged,Qt::Key_Delete);
            if (!merged->item(0)->isHidden() || !merged->item(1)->isHidden())
                return QCoreApplication::exit(29);
            break;
        case 22:
            if (!button("Dismiss")) return;
            button("Dismiss")->click();
            signalFile("resume");
            break;
        case 23: {
            if (!exists("second")) return;
            auto search = window->findChild<QToolBar *>("mailboxToolbar")->findChild<QLineEdit *>();
            search->setText("Inbox");
            search->clear();
            for (int i=0; i<merged->count(); ++i)
                if (!merged->item(i)->isHidden()) qFatal("Delete reappeared during next batch");
            signalFile("continue");
            break;
        }
        case 24: {
            if (!exists("multi1") || !merged->isVisible() || merged->count()) return;
            qInfo("PASS keyboard Delete across owners during refresh and filtering between acknowledgements");
            auto rail = window->findChild<QListView *>("folderRail");
            if (!rail || rail->model()->rowCount() < 2) return QCoreApplication::exit(34);
            rail->activated(rail->model()->index(1,0));
            break;
        }
        case 25:
            if (merged->count()!=4 || !merged->item(0)->text().contains("Sent owner1 uid7")) return;
            open(merged,0);
            break;
        case 26: {
            if (!body(1,7)) return;
            auto search = window->findChild<QToolBar *>("mailboxToolbar")->findChild<QLineEdit *>();
            search->setText("uid7");
            del(merged,0);
            if (!merged->item(0)->isHidden() || !merged->item(1)->isHidden() || merged->currentRow()!=2 ||
                merged->item(2)->isHidden() || !merged->item(3)->isHidden() || body(1,7))
                return QCoreApplication::exit(35);
            break;
        }
        case 27:
            if (!button("Undo") || !body(0,7)) return;
            button("Undo")->click();
            window->findChild<QToolBar *>("mailboxToolbar")->findChild<QLineEdit *>()->clear();
            if (!body(0,7) || merged->currentRow()!=2) return QCoreApplication::exit(36);
            qInfo("PASS filtered Delete skips hidden rows and opens the same UID on the correct owner");
            merged->setFocus();
            merged->setCurrentRow(0,QItemSelectionModel::NoUpdate);
            key(merged,Qt::Key_Space);
            merged->setCurrentRow(2,QItemSelectionModel::NoUpdate);
            key(merged,Qt::Key_Delete);
            if (!body(0,7) || merged->currentRow()!=2 || !merged->item(0)->isHidden() ||
                merged->item(2)->isHidden()) return QCoreApplication::exit(37);
            break;
        case 28:
            if (!button("Undo")) return;
            button("Undo")->click();
            if (!body(0,7) || merged->currentRow()!=2 || merged->item(0)->isHidden())
                return QCoreApplication::exit(38);
            qInfo("PASS deleting an unrelated checked row and undoing keeps the open reader");
            open(merged,3);
            break;
        case 29:
            if (!body(0,6)) return;
            signalFile("slowSent");
            open(merged,0);
            break;
        case 30:
            if (!exists("sentRead")) return;
            merged->setFocus();
            // Two presses in the same event turn. The intermediate row must
            // never start a preview, even with the first read still pending.
            key(merged,Qt::Key_Delete);
            key(merged,Qt::Key_Delete);
            if (merged->currentRow()!=2 || !merged->item(0)->isHidden() || !merged->item(1)->isHidden() ||
                merged->item(2)->isHidden() || merged->item(3)->isHidden()) return QCoreApplication::exit(39);
            for (auto reader : window->findChildren<QTextBrowser *>())
                QObject::connect(reader,&QTextBrowser::textChanged,reader,[reader] {
                    if (reader->toPlainText().startsWith("Owner 1")) qFatal("Rendered a deleted message");
                });
            break;
        case 31:
            if (!button("Dismiss") || !body(0,7)) return;
            if (exists("releaseSent") || exists("sent7")) return QCoreApplication::exit(40);
            button("Dismiss")->click();
            signalFile("releaseSent");
            break;
        case 32:
            if (!exists("sent6") || merged->count()!=2 || merged->currentRow()!=0 || !body(0,7)) return;
            if (!merged->item(0)->text().contains("Sent owner0 uid7") || merged->item(0)->isHidden() ||
                !merged->item(1)->text().contains("Sent owner0 uid6") || merged->item(1)->isHidden())
                return QCoreApplication::exit(41);
            qInfo("PASS rapid Delete skips the intermediate preview and rejects the original delayed read");
            return QCoreApplication::exit(0);
        }
        ++step;
    });
    timer->start(20);
}
Q_COREAPP_STARTUP_FUNCTION(driveWindow)
}

int main(int argc, char **argv) {
    if (argc == 2 && QByteArray(argv[1]) == "--core") return fixture();
    const QJsonObject inbox{{"inbox",true}}, exact{{"folderKey","INBOX"}};
    const QString key = "imap:11:7";
    MailChanges::Change staged{owner(1), inbox, {key}, "trash", {}, 1, 0, false};
    if (!staged.masks(owner(1), exact, key) || staged.masks(owner(0), exact, key) ||
        staged.masks(owner(1), {{"folderKey","SENT"}}, key)) return 19;
    staged.source = exact;
    if (!staged.masks(owner(1), inbox, key)) return 20;
    QTemporaryDir home;
    if (!home.isValid()) return 1;
    for (auto key : {"HOME","XDG_DATA_HOME","XDG_CONFIG_HOME","XDG_CACHE_HOME","XDG_RUNTIME_DIR"})
        qputenv(key,home.path().toUtf8());
    qputenv("QT_QPA_PLATFORM","offscreen");
    argv[1] = nullptr;
    return runMailbox(1,argv);
}
