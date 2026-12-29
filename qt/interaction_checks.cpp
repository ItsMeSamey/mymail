// The same executable runs the real window and its isolated synthetic mail service.
#include <QtTest/QTest>
#include <iostream>
#define main runMailbox
#include "main.cpp"
#undef main

namespace {
QString marker(QString name) { return QDir::home().filePath(name); }
QString body(int i) { return QString("Body %1").arg(i); }

int fixture() {
    const QJsonObject owner{{"host","mail.invalid"}, {"user","test@example.invalid"}};
    const QJsonObject otherOwner{{"host","mail.invalid"}, {"user","other@example.invalid"}};
    const QJsonObject localOwner{{"host","maildir"}, {"user","test-local"}};
    const QJsonArray folders{
        QJsonObject{{"id",0}, {"key","INBOX"}, {"name","Inbox"}, {"unifiedFolder","inbox"}},
        QJsonObject{{"id",1}, {"key","SENT"}, {"name","Sent"}, {"unifiedFolder","sent"}}};
    QJsonArray rows;
    for (int i = 0; i < 36; ++i)
        rows.append(QJsonObject{{"id",i}, {"key", QString("imap:1:%1").arg(i+1)}, {"sender","Test"},
            {"subject",QString("Subject %1").arg(i)}, {"read",true}, {"accountIndex",0}});
    QJsonArray localRows;
    for (int i=0; i<6; ++i)
        localRows.append(QJsonObject{{"id",i},{"key",QString("local-%1").arg(i)},{"subject",QString("Local %1").arg(i)}});
    std::string line;
    while (std::getline(std::cin, line)) {
        auto request = QJsonDocument::fromJson(QByteArray::fromStdString(line)).object();
        auto action = request.value("action").toString();
        QJsonObject result;
        if (action == "cache" && QFile::remove(marker("exit-on-refresh"))) {
            QFile(marker("exited")).open(QIODevice::WriteOnly);
            return 7;
        }
        // Only the foreground worker receives the draft location on startup.
        const bool restarted = request.contains("dataAnchor") && QFile::exists(marker("exited"));
        if (restarted && (request["id"] != otherOwner ||
            request["changes"].toObject()["folderKey"] != "SENT")) return 8;
        if (action == "unified" || (action == "cache" && request["startup"].toBool())) {
            QJsonObject account{{"index",0}, {"owner",owner}, {"folders",folders}, {"folder",0}, {"cached",true}};
            result = {{"unified",true}, {"accountCounts",QJsonArray{account}}, {"rows",rows}, {"folder",0},
                      {"unifiedFolder","inbox"}, {"folders",QJsonArray{QJsonObject{{"id",0},{"name","Inbox"},{"key","inbox"}}}}};
            if (QFile::exists(marker("reorder"))) {
                auto other = account;
                other["owner"] = otherOwner;
                account["index"] = 1;
                auto local = account;
                local["index"] = 2;
                local["owner"] = localOwner;
                result["accountCounts"] = QJsonArray{other, account, local};
                auto reordered = rows;
                for (auto entry : rows) {
                    auto row = entry.toObject();
                    row["accountIndex"] = 1;
                    row["id"] = int(reordered.size());
                    reordered.append(row);
                }
                result["rows"] = reordered;
            }
            if (QFile::exists(marker("release"))) QFile(marker("complete")).open(QIODevice::WriteOnly);
        } else if (request["id"] == localOwner || action == "refresh" || action == "batch") {
            if (action == "refresh") {
                QFile(marker("refresh-local")).open(QIODevice::WriteOnly);
                for (int n=0; n<300 && !QFile::exists(marker("resume-local")); ++n) QThread::msleep(10);
                localRows[0] = QJsonObject{{"id",0},{"key","local-1"},{"subject","Local 1"}};
                localRows[1] = QJsonObject{{"id",1},{"key","local-0"},{"subject","Local 0"}};
                localRows[3] = QJsonObject{{"id",3},{"key","new"},{"subject","New"}};
            } else if (action == "batch") {
                const auto keys = request["id"].toArray();
                QFile writes(marker("stars"));
                writes.open(QIODevice::Append);
                writes.write(QJsonDocument(keys).toJson(QJsonDocument::Compact));
                if (keys == QJsonArray{"local-4"}) result["error"] = "Synthetic failure";
                for (int i=0; i<localRows.size(); ++i) {
                    auto row = localRows.at(i).toObject();
                    if (keys.contains(row["key"])) row["star"] = request["path"] == "star";
                    localRows[i] = row;
                }
            }
            if (result.isEmpty()) result = {{"draftOwner",localOwner},{"owner",QJsonArray{"maildir","test-local"}},
                {"folder",0},{"folders",folders},{"number",1},{"rows",localRows},{"live",true}};
        } else if (action == "cache" || action == "read") {
            if (action == "cache" && QFile::exists(marker("hold")) && !QFile::exists(marker("release"))) {
                QFile(marker("waiting")).open(QIODevice::WriteOnly);
                for (int i=0; i<300 && !QFile::exists(marker("release")); ++i) QThread::msleep(10);
            }
            const auto target = request["id"] == otherOwner ? otherOwner : owner;
            result = {{"cached",true}, {"draftOwner",target}, {"live",false}, {"status","Offline"}, {"folder",0},
                      {"number",1}, {"owner",QJsonArray{target["host"],target["user"]}}, {"folders",folders}, {"rows",rows}};
            if (request["changes"].toObject()["folderKey"] == "SENT") {
                result["folder"] = 1;
                result["rows"] = QJsonArray{QJsonObject{{"id",0},{"key","imap:2:1"},
                    {"subject",restarted ? "Recovered sent" : "Offline sent"}}};
            }
            if (action == "read") {
                int i = request["id"].toInt(-1);
                if (i < 0 || i >= rows.size() || rows.at(i).toObject()["key"] != request["key"]) return 3;
                if (i == 3) {
                    QFile(marker("reading")).open(QIODevice::WriteOnly);
                    for (int n=0; n<800 && !QFile::exists(marker("resume")); ++n) QThread::msleep(10);
                }
                result["body"] = body(i);
                result["selected"] = i;
            }
        } else if (action == "centeral-credential-import") {
            result["accounts"] = QJsonArray{};
            QFile(marker("discovery")).open(QIODevice::WriteOnly);
        } else return 4;
        std::cout << QJsonDocument(result).toJson(QJsonDocument::Compact).constData() << std::endl;
    }
    return 0;
}

struct EnabledWatch : QObject {
    bool eventFilter(QObject *object, QEvent *event) override {
        if (event->type() == QEvent::EnabledChange && !static_cast<QWidget *>(object)->isEnabled())
            qFatal("Disabled control: %s", qPrintable(object->objectName()));
        return false;
    }
};

void drive() {
    QTimer::singleShot(0, [] {
        QMainWindow *window = nullptr;
        for (auto widget : QApplication::topLevelWidgets())
            if (auto main = qobject_cast<QMainWindow *>(widget); main && main->isVisible()) window = main;
        if (!window) qFatal("No mailbox window");
        window->resize(1160,740);
        auto nav = window->findChild<QComboBox *>("accountNav");
        auto unified = window->findChild<QListWidget *>("inboxRows");
        auto account = window->findChild<QListWidget *>("accountRows");
        auto toolbar = window->findChild<QToolBar *>("mailboxToolbar");
        auto batch = window->findChild<QToolBar *>("selectionToolbar");
        auto rail = window->findChild<QListView *>("folderRail");
        if (!toolbar || !rail) qFatal("Missing toolbar or folder list");
        auto search = toolbar->findChild<QLineEdit *>();
        if (!nav || !unified || !account || !batch || !search) qFatal("Mailbox controls missing");
        auto wait = [](auto ready, const char *why) {
            if (!QTest::qWaitFor(ready, 2700)) qFatal("Timeout: %s", why);
        };
        wait([&]{return unified->isVisible() && unified->count()==36 && nav->count()==2;}, "startup");
        // The first paint precedes account discovery. Wait until it releases the core.
        wait([&]{
            if (!QFile::exists(marker("discovery"))) return false;
            for (auto action : window->actions())
                if (action->text()=="Connect account") return action->isEnabled();
            return false;
        }, "startup discovery");
        EnabledWatch watch;
        for (QWidget *control : QList<QWidget *>{nav, rail, unified, account, search, toolbar, batch}) {
            if (!control->isEnabled()) qFatal("Control already disabled");
            control->installEventFilter(&watch);
        }
        auto preview = [&](int row) {
            wait([&]{
                for (auto text : window->findChildren<QTextBrowser *>())
                    if (text->isVisible() && text->toPlainText() == body(row)) return true;
                return false;
            }, qPrintable(body(row)));
        };
        auto exercise = [&](QListWidget *list) {
            list->setFocus();
            auto key = [&](Qt::Key key) { QTest::keyClick(list, key); };
            key(Qt::Key_Home);
            key(Qt::Key_Down);
            key(Qt::Key_Space);
            if (list->currentRow()!=1 || list->selectedItems()!=QList{list->item(1)}) qFatal("Space missed cursor");
            preview(1);
            QFile::remove(marker("reading"));
            QFile::remove(marker("resume"));
            key(Qt::Key_Down);
            key(Qt::Key_Down);
            wait([]{return QFile::exists(marker("reading"));}, "delayed read");
            // Cross both viewport edges repeatedly while the live read is blocked.
            for (int i = 0; i < 120; ++i) {
                const int delta = (i / 30) % 2 ? -1 : 1;
                const int expected = list->currentRow() + delta;
                key(delta == 1 ? Qt::Key_Down : Qt::Key_Up);
                if (list->currentRow() != expected) qFatal("Arrow %d lost", i);
            }
            key(Qt::Key_Down);
            key(Qt::Key_Space);
            if (list->currentRow()!=4 || !list->item(1)->isSelected() || !list->item(4)->isSelected())
                qFatal("Rapid navigation lost checks");
            preview(4);
            QFile(marker("resume")).open(QIODevice::WriteOnly);
            list->scrollToItem(list->item(2));
            QTest::mouseClick(list->viewport(), Qt::LeftButton, Qt::NoModifier, list->visualItemRect(list->item(2)).center());
            preview(2);
            if (!batch->isVisible() || list->currentRow()!=2 || list->selectedItems().size()!=2 ||
                !list->item(1)->isSelected() || !list->item(4)->isSelected()) qFatal("Click changed checks");
            key(Qt::Key_Escape);
            if (!list->selectedItems().isEmpty() || !toolbar->isVisible() || list->currentRow()!=2) qFatal("Escape moved cursor");
            qInfo() << "PASS 120 arrows, Space, click and cached preview during blocked read" << list->objectName();
        };
        QAction *refresh = nullptr;
        for (auto action : toolbar->actions()) if (action->text()=="Refresh") refresh = action;
        if (!refresh || !refresh->isEnabled()) qFatal("Refresh unavailable");
        QFile(marker("hold")).open(QIODevice::WriteOnly);
        refresh->trigger();
        wait([]{return QFile::exists(marker("waiting"));}, "refresh started");
        QTest::keyClick(window, Qt::Key_Comma, Qt::ControlModifier);
        MailSettings *settings = nullptr;
        for (auto child : window->findChildren<QWidget *>())
            if ((settings = dynamic_cast<MailSettings *>(child))) break;
        if (!settings || !settings->isVisible()) qFatal("Settings blocked");
        settings->back->installEventFilter(&watch);
        QFile(marker("release")).open(QIODevice::WriteOnly);
        wait([]{return QFile::exists(marker("complete"));}, "refresh finished");
        QTest::qWait(150);
        if (!settings->isVisible() || !settings->back->isEnabled()) qFatal("Refresh displaced Settings");
        settings->back->click();
        wait([&]{return unified->isVisible() && unified->count()==36;}, "return to mailbox");
        qInfo("PASS refresh while Settings open");
        for (auto action : toolbar->actions()) {
            if (action->text() != "Compose" && action != refresh) continue;
            QObject::connect(action, &QAction::enabledChanged, &watch, [action](bool enabled) {
                if (!enabled) qFatal("Disabled action: %s", qPrintable(action->text()));
            });
        }
        exercise(unified);
        // The same server key appears under both owners after a refresh.
        // Shift the original account and all its rows while an arrow is pending.
        QFile::remove(marker("waiting"));
        QFile::remove(marker("release"));
        QFile(marker("reorder")).open(QIODevice::WriteOnly);
        refresh->trigger();
        wait([]{return QFile::exists(marker("waiting"));}, "second refresh");
        unified->setCurrentRow(7, QItemSelectionModel::NoUpdate);
        unified->scrollToItem(unified->item(5), QAbstractItemView::PositionAtTop);
        QTest::keyClick(unified, Qt::Key_Space);
        QTest::keyClick(unified, Qt::Key_Down);
        const auto top = MailSelection::captureScrollAnchor(*unified);
        QFile(marker("release")).open(QIODevice::WriteOnly);
        wait([&]{return unified->count()==72;}, "account reorder");
        preview(8);
        const auto after = MailSelection::captureScrollAnchor(*unified);
        if (unified->currentRow()!=44 || unified->selectedItems()!=QList{unified->item(43)} ||
            after.row!=top.row+36 || after.top!=top.top)
            qFatal("Refresh lost cursor, checks or anchor (%d %d %d %d %d)", unified->currentRow(),
                int(unified->selectedItems().size()), top.row, after.row, after.top);
        qInfo("PASS owner-aware unified cursor, checks, pending arrow and scroll anchor");
        QTest::keyClick(unified, Qt::Key_Escape);
        nav->setCurrentIndex(2);
        nav->activated(2);
        wait([&]{return account->isVisible() && account->count()==36;}, "account");
        exercise(account);
        nav->setCurrentIndex(0);
        nav->activated(0);
        wait([&]{return unified->isVisible() && unified->count()==72;}, "return to unified");
        QFile(marker("exit-on-refresh")).open(QIODevice::WriteOnly);
        refresh->trigger();
        wait([&]{return search->placeholderText().contains("Mailbox service stopped") ||
                        window->windowTitle().contains("Mailbox service stopped");}, "worker exit");
        nav->setCurrentIndex(1);
        nav->activated(1);
        wait([&]{return account->isVisible() && account->count()==36 && rail->model()->rowCount()==2;},
             "cached account while offline");
        const auto sent = rail->model()->index(1,0);
        QTest::mouseClick(rail->viewport(), Qt::LeftButton, Qt::NoModifier, rail->visualRect(sent).center());
        auto inSent = [&](const QString &subject) {
            return nav->currentIndex()==1 && rail->currentIndex().row()==1 && account->isVisible() &&
                account->count()==1 && account->item(0)->text().contains(subject);
        };
        wait([&]{return inSent("Offline sent");}, "cached folder while offline");
        wait([&]{return inSent("Recovered sent");}, "latest account and folder after restart");
        qInfo("PASS worker exit during refresh, offline navigation and latest target on restart");
        nav->setCurrentIndex(3);
        nav->activated(3);
        wait([&]{return account->count()==6;}, "Maildir");
        account->setCurrentRow(0, QItemSelectionModel::NoUpdate);
        QTest::keyClick(account, Qt::Key_Space);
        refresh->trigger();
        wait([]{return QFile::exists(marker("refresh-local"));}, "Maildir refresh");
        for (int row : {1,2,3,4,5,5}) {
            const auto rect = account->visualItemRect(account->item(row));
            QTest::mouseClick(account->viewport(), Qt::LeftButton, Qt::NoModifier,
                              QPoint(rect.right()-account->fontMetrics().height(),rect.center().y()));
        }
        QFile(marker("resume-local")).open(QIODevice::WriteOnly);
        wait([&]{return search->placeholderText().contains("Synthetic failure") ||
                        window->windowTitle().contains("Synthetic failure");}, "Maildir inline failure");
        QFile writes(marker("stars"));
        if (!writes.open(QIODevice::ReadOnly) || writes.readAll()!=R"(["local-1"]["local-2"]["local-4"])" ||
            !account->item(0)->data(MailListPresentation::StarRole).toBool() ||
            !account->item(2)->data(MailListPresentation::StarRole).toBool() ||
            account->currentRow()!=1 || account->selectedItems()!=QList{account->item(1)})
            qFatal("Maildir star targeted wrong keys or replaced checks");
        qInfo("PASS Maildir stars survive reorder, skip missing keys, preserve cursor and checks on error");
        QCoreApplication::quit();
    });
}
Q_COREAPP_STARTUP_FUNCTION(drive)
}

int main(int argc, char **argv) {
    if (argc == 1) return fixture();
    if (argc != 2 || QByteArray(argv[1]) != "--smoke") return 1;
    QTemporaryDir home;
    if (!home.isValid()) return 1;
    for (auto key : {"HOME","XDG_DATA_HOME","XDG_CONFIG_HOME","XDG_CACHE_HOME","XDG_RUNTIME_DIR"})
        qputenv(key, home.path().toUtf8());
    qputenv("QT_QPA_PLATFORM","offscreen");
    argv[1] = nullptr;
    return runMailbox(1, argv);
}
