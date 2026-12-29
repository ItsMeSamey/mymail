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
        if (action == "centeral-credential-import") {
            foreground = true;
            signalFile("ready");
            reply = {{"accounts",QJsonArray{}}};
        } else if (action == "backfill") {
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
            if (action == "read") {
                reply = page();
                if (foreground && index == 1 && !exists("releasedRead")) {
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
                reply["body"] = QString("Owner %1 open").arg(index);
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
        auto del = [](QListWidget *view, int row) {
            view->setFocus();
            view->setCurrentRow(row, QItemSelectionModel::NoUpdate);
            QKeyEvent key(QEvent::KeyPress, Qt::Key_Delete, Qt::NoModifier);
            QApplication::sendEvent(view,&key);
        };
        auto open = [](QListWidget *view, int row) {
            view->setCurrentRow(row, QItemSelectionModel::NoUpdate);
            view->itemActivated(view->item(row));
        };
        auto body = [&](int index) {
            for (auto reader : window->findChildren<QTextBrowser *>())
                if (reader->isVisible() && reader->toPlainText() == QString("Owner %1 open").arg(index)) return true;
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
            if (!button("Undo")) return;
            button("Undo")->click();
            if (merged->item(0)->isHidden() || exists("held")) return QCoreApplication::exit(4);
            qInfo("PASS Delete targets the cursor before read and Undo restores the row");
            open(merged,0);
            break;
        case 2:
            if (!exists("reading")) return;
            del(merged,0);
            if (!merged->item(0)->isHidden() || merged->item(2)->isHidden()) return QCoreApplication::exit(14);
            open(merged,2);
            break;
        case 3:
            if (!body(0) || !button("Undo")) return;
            if (exists("releasedRead") || exists("held") || !merged->item(0)->isHidden()) return QCoreApplication::exit(15);
            signalFile("releasedRead");
            break;
        case 4:
            if (!exists("readOther") || !body(0) || !button("Undo")) return;
            button("Undo")->click();
            if (merged->item(0)->isHidden() || merged->currentRow() != 2 || !body(0) || exists("held"))
                return QCoreApplication::exit(16);
            qInfo("PASS deleting during a blocked read then Undo preserves the other owner's same-key reader");
            open(merged,0);
            break;
        case 5: {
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
        case 6:
            if (!button("Dismiss")) return;
            button("Dismiss")->click();
            break;
        case 7:
            if (!exists("held")) return;
            if (!nav->isEnabled()) return QCoreApplication::exit(6);
            account(2);
            break;
        case 8:
            if (!direct->isVisible() || direct->count() != 2 || !direct->item(1)->text().contains("owner1")) return;
            if (!direct->item(1)->isHidden() || direct->item(0)->isHidden()) return QCoreApplication::exit(17);
            account(1);
            break;
        case 9:
            if (!direct->isVisible() || direct->count() != 2 || !direct->item(1)->text().contains("owner0")) return;
            if (direct->item(1)->isHidden() || exists("deleted1")) return QCoreApplication::exit(7);
            open(direct,1);
            break;
        case 10:
            if (!body(0)) return;
            qInfo("PASS switching to the same owner hides only its pending row and another owner can open the same key");
            del(direct,1);
            if (!direct->item(1)->isHidden() || body(0)) return QCoreApplication::exit(8);
            break;
        case 11:
            if (!button("Dismiss")) return;
            button("Dismiss")->click();
            account(0);
            break;
        case 12:
            if (!merged->isVisible() || merged->count() != 4) return;
            if (!merged->item(0)->isHidden() || !merged->item(2)->isHidden() || merged->item(1)->isHidden() ||
                merged->item(3)->isHidden()) return QCoreApplication::exit(18);
            signalFile("release");
            break;
        case 13:
            if (!exists("failed") || !merged->isVisible() || merged->count() != 3) return;
            if (nav->currentIndex() != 0 || !merged->item(1)->text().contains("owner0 uid7") ||
                merged->item(1)->isHidden()) return QCoreApplication::exit(9);
            qInfo("PASS switching back to Unified shows only the failed delete again");
            account(1);
            break;
        case 14:
            if (!direct->isVisible() || direct->count() != 2 || direct->item(1)->isHidden()) return;
            open(direct,1);
            break;
        case 15:
            if (!exists("readingDirect")) return;
            del(direct,1);
            break;
        case 16:
            if (!button("Dismiss")) return;
            button("Dismiss")->click();
            signalFile("lateRead");
            break;
        case 17:
            if (!exists("retrying")) return;
            // The late read reached the UI before the queued batch reached the server.
            if (!direct->item(1)->isHidden() || window->findChild<QToolBar *>("messageToolbar")->isVisible())
                return QCoreApplication::exit(23);
            qInfo("PASS direct delete ignores its late read reply");
            signalFile("finish");
            break;
        case 18:
            if (!exists("deleted0") || !direct->isVisible() || direct->count() != 1) return;
            if (!direct->item(0)->text().contains("uid6")) return QCoreApplication::exit(10);
            account(0);
            break;
        case 19:
            if (!merged->isVisible() || merged->count() != 2 || !exists("merged")) return;
            for (int i : {0, 1})
                if (!merged->item(i)->text().contains("uid6") || merged->item(i)->isHidden()) return QCoreApplication::exit(11);
            qInfo("PASS both owners retain the right messages after merged cache reload");
            return QCoreApplication::exit(0);
        }
        ++step;
    });
    timer->start(20);
}
Q_COREAPP_STARTUP_FUNCTION(driveWindow)
}

int main(int argc, char **argv) {
    if (argc == 1) return fixture();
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
