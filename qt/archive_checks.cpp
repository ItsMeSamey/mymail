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

QString archived(int i) { return QString("archived%1").arg(i); }

QJsonArray folders(int i) {
    QJsonArray result{QJsonObject{{"id",0},{"key","INBOX"},{"name","Inbox"},{"unifiedFolder","inbox"}}};
    if (i == 0) {
        result.append(QJsonObject{{"id",1},{"key","Archiv"},{"name","Archiv"},{"unifiedFolder","archive"}});
    } else {
        result.append(QJsonObject{{"id",1},{"key","Sent"},{"name","Sent"},{"unifiedFolder","sent"}});
        if (exists(archived(1))) return result; // Folder removed on the next unified reload.
        result.append(QJsonObject{{"id",2},{"key","[Gmail]/All Mail"},{"name","All Mail"},{"unifiedFolder","all"}});
    }
    return result;
}

QJsonArray rows(int account) {
    QJsonArray result;
    for (int uid : {7,6}) {
        for (int i : {1,0}) {
            if ((account >= 0 && account != i) || (uid == 7 && exists(archived(i)))) continue;
            QJsonObject row{{"id",int(result.size())},{"key",QString("imap:11:%1").arg(uid)},
                {"sender","Fixture"},{"read",true},{"subject",QString("Owner %1 UID %2").arg(i).arg(uid)}};
            if (account < 0) row["accountIndex"] = i;
            result.append(row);
        }
    }
    return result;
}

int fixture() {
    int index = -1;
    auto page = [&] {
        return QJsonObject{{"draftOwner",owner(index)}, {"owner",QJsonArray{"mail.invalid",owner(index)["user"]}},
            {"cached",true},{"liveConnection",true},{"number",1},{"folder",0},{"folders",folders(index)},
            {"rows",rows(index)},{"selected",QJsonValue::Null}};
    };
    std::string line;
    while (std::getline(std::cin,line)) {
        const auto request = QJsonDocument::fromJson(QByteArray::fromStdString(line)).object();
        const auto command = request["action"] == "resume" ? request["changes"].toObject() : request;
        const auto action = command.value("action").toString();
        QJsonObject reply;
        // An isolated profile starts with its cache and no approved MySync owner.
        if (action == "centeral-credential-import") return 91;
        if (action == "cache" && request["startup"].toBool()) {
            signalFile("ready");
        }
        if (action == "backfill") {
            reply = {{"history",true}};
        } else if (action == "unified" || (action == "cache" && request["startup"].toBool())) {
            QJsonArray accounts;
            for (int i : {0,1})
                accounts.append(QJsonObject{{"index",i},{"owner",owner(i)},{"folders",folders(i)},{"folder",0},{"cached",true}});
            reply = {{"unified",true},{"accountCounts",accounts},{"rows",rows(-1)},{"folder",0},
                {"unifiedFolder","inbox"},{"folders",QJsonArray{QJsonObject{{"name","Inbox"},{"key","inbox"}},
                    QJsonObject{{"name","Archive"},{"key","archive"}},QJsonObject{{"name","All Mail"},{"key","all"}}}}};
        } else if (action == "cache") {
            index = request["id"] == owner(1) ? 1 : request["id"] == owner(0) ? 0 : -1;
            reply = page();
        } else if (action == "read") {
            reply = page();
            reply["selected"] = command["id"];
            reply["body"] = QString("Owner %1 open").arg(index);
        } else if (action == "batch") {
            if (!exists("commit") || index < 0 || exists(archived(index)) ||
                command["folder"].toInt(-1) != 0 || command["path"] != "move" ||
                command["id"] != QJsonArray{"imap:11:7"} ||
                command["changes"].toObject()["destination"].toInt(-1) != index + 1) {
                signalFile("wrong");
                return 3;
            }
            signalFile(archived(index));
            reply = page();
            reply["live"] = true;
        } else if (action == "refresh" || action == "warm") {
            reply = page();
            reply["live"] = true;
            if (action == "warm") reply["warmed"] = true;
        }
        std::cout << QJsonDocument(reply).toJson(QJsonDocument::Compact).constData() << std::endl;
    }
    return 0;
}

void driveWindow() {
    auto timer = new QTimer(QCoreApplication::instance());
    QObject::connect(timer, &QTimer::timeout, [step=0, ticks=0]() mutable {
        if (++ticks > 650 || exists("wrong")) {
            qCritical("Archive regression at step %d", step);
            return QCoreApplication::exit(2);
        }
        QMainWindow *window = nullptr;
        for (auto widget : QApplication::topLevelWidgets())
            if (auto w = qobject_cast<QMainWindow *>(widget); w && w->isVisible()) window = w;
        if (!window || !exists("ready")) return;
        window->resize(1150,720);
        auto nav = window->findChild<QComboBox *>("accountNav");
        auto merged = window->findChild<QListWidget *>("inboxRows");
        if (!nav || !merged || nav->count() != 3) return;
        auto button = [&](QString label) -> QAbstractButton * {
            for (auto b : window->findChildren<QAbstractButton *>())
                if (b->isVisible() && (b->text() == label || b->accessibleName() == label)) return b;
            return nullptr;
        };
        auto archive = [&](QString toolbar) -> QToolButton * {
            auto bar = window->findChild<QToolBar *>(toolbar);
            if (!bar) return nullptr;
            for (auto action : bar->actions()) {
                if (action->text() != "Archive") continue;
                auto b = qobject_cast<QToolButton *>(bar->widgetForAction(action));
                if (b && b->isVisible() && b->isEnabled()) return b;
            }
            return nullptr;
        };
        auto masked = [&](bool first, bool second) {
            return merged->count() == 4 && merged->item(0)->isHidden() == first &&
                merged->item(1)->isHidden() == second && !merged->item(2)->isHidden() && !merged->item(3)->isHidden();
        };
        auto key = [](QWidget *target, Qt::Key code, Qt::KeyboardModifiers mods = Qt::NoModifier, bool repeat = false) {
            target->setFocus();
            QKeyEvent event(QEvent::KeyPress,code,mods,code == Qt::Key_A ? "a" : "",repeat);
            QApplication::sendEvent(target,&event);
        };
        auto checkBoth = [&] {
            merged->setCurrentRow(0,QItemSelectionModel::NoUpdate);
            for (auto code : {Qt::Key_Space,Qt::Key_Down,Qt::Key_Space}) key(merged,code);
        };
        QLineEdit *filter = nullptr;
        for (auto field : window->findChildren<QLineEdit *>())
            if (field->isVisible() && field->accessibleName() == "Search this page") filter = field;
        QTextBrowser *reader = nullptr;
        for (auto browser : window->findChildren<QTextBrowser *>())
            if (browser->isVisible() && browser->toPlainText() == "Owner 1 open") reader = browser;
        switch (step) {
        case 0:
            if (!merged->isVisible() || !masked(false,false) || !filter) return;
            merged->setCurrentRow(0,QItemSelectionModel::NoUpdate);
            key(filter,Qt::Key_A);
            if (filter->text() != "a" || button("Undo")) return QCoreApplication::exit(7);
            filter->clear();
            merged->setCurrentRow(0,QItemSelectionModel::NoUpdate);
            merged->itemActivated(merged->item(0));
            break;
        case 1:
            if (!reader || !archive("messageToolbar")) return;
            key(reader,Qt::Key_A,Qt::ControlModifier);
            if (!reader->textCursor().hasSelection() || !masked(false,false)) return QCoreApplication::exit(8);
            merged->setCurrentRow(1,QItemSelectionModel::NoUpdate);
            key(reader,Qt::Key_A);
            if (!masked(false,false)) return QCoreApplication::exit(9);
            merged->setCurrentRow(0,QItemSelectionModel::NoUpdate);
            key(reader,Qt::Key_A);
            if (!masked(true,false)) return QCoreApplication::exit(10);
            break;
        case 2:
            if (!button("Undo")) return;
            button("Undo")->click();
            merged->setCurrentRow(0,QItemSelectionModel::NoUpdate);
            merged->itemActivated(merged->item(0));
            break;
        case 3:
            if (!reader || !archive("messageToolbar")) return;
            archive("messageToolbar")->click();
            if (!masked(true,false)) return QCoreApplication::exit(4);
            break;
        case 4:
        case 6:
            if (!button("Undo")) return;
            button("Undo")->click();
            if (!masked(false,false)) return QCoreApplication::exit(5);
            checkBoth();
            key(merged,Qt::Key_Down); // Checked rows win over the unrelated cursor.
            break;
        case 5:
        case 7:
            if (!archive("selectionToolbar")) return;
            if (step == 5) archive("selectionToolbar")->click();
            else key(merged,Qt::Key_A);
            if (!masked(true,true)) return QCoreApplication::exit(6);
            break;
        case 8:
            if (!button("Dismiss")) return;
            signalFile("commit");
            button("Dismiss")->click();
            break;
        case 9:
            if (!exists(archived(0)) || !exists(archived(1)) || merged->count() != 2 ||
                merged->item(0)->isHidden() || merged->item(1)->isHidden()) return;
            qInfo("PASS Unified Archive, Undo and Dismiss route duplicate UIDs to Archiv and Gmail All Mail");
            checkBoth();
            key(merged,Qt::Key_A);
            if (archive("selectionToolbar") || button("Undo") || merged->selectedItems().size() != 2 ||
                merged->item(0)->isHidden() || merged->item(1)->isHidden() ||
                !window->windowTitle().contains("Archive unavailable")) return QCoreApplication::exit(11);
            key(merged,Qt::Key_Escape);
            nav->setCurrentIndex(1);
            nav->activated(1);
            break;
        case 10:
        case 11: {
            auto direct = window->findChild<QListWidget *>("accountRows");
            if (!direct || !direct->isVisible() || direct->count() != 1) return;
            if (step == 10) {
                direct->setCurrentRow(0,QItemSelectionModel::NoUpdate);
                key(direct,Qt::Key_A,Qt::NoModifier,true);
                if (direct->item(0)->isHidden()) return QCoreApplication::exit(12);
                key(direct,Qt::Key_A);
                if (!direct->item(0)->isHidden()) return QCoreApplication::exit(13);
                break;
            }
            if (!button("Undo")) return;
            button("Undo")->click();
            if (direct->item(0)->isHidden()) return QCoreApplication::exit(14);
            qInfo("PASS A targets the focused list or reader and rejects mixed selections missing Archive");
            return QCoreApplication::quit();
        }
        }
        ++step;
    });
    timer->start(20);
}
Q_COREAPP_STARTUP_FUNCTION(driveWindow)
}

int main(int argc, char **argv) {
    if (argc == 2 && QByteArray(argv[1]) == "--core") return fixture();
    QTemporaryDir home;
    if (!home.isValid()) return 1;
    for (auto key : {"HOME","XDG_DATA_HOME","XDG_CONFIG_HOME","XDG_CACHE_HOME","XDG_RUNTIME_DIR"})
        qputenv(key,home.path().toUtf8());
    qputenv("QT_QPA_PLATFORM","offscreen");
    argv[1] = nullptr;
    return runMailbox(1,argv);
}
