// The same test binary runs the real window and its synthetic QProcess service.
#include <QtWidgets>
#include <iostream>
#define main runMailbox
#include "main.cpp"
#undef main

namespace {
QJsonObject owner(int i) {
    return {{"host", "mail.invalid"}, {"user", QString("owner%1@example.invalid").arg(i)}};
}

QString body(int i) { return "Local message for " + owner(i)["user"].toString(); }

QJsonObject message(int i) {
    return {{"id", 1}, {"key", "imap:11:7"}, {"sender", "Fixture"}, {"read", true},
            {"subject", QString("Subject %1").arg(i)}};
}

QString signalPath(QString name) { return QDir::home().filePath(name); }

bool delayUntilPreview(QString started, QString done) {
    QFile(signalPath(started)).open(QIODevice::WriteOnly);
    for (int n = 0; n < 400 && !QFile::exists(signalPath(done)); ++n) QThread::msleep(10);
    return QFile::exists(signalPath(done));
}

int fixture() {
    int current = -1;
    int connected = 1;
    bool checked = false;
    std::string line;
    while (std::getline(std::cin, line)) {
        const auto request = QJsonDocument::fromJson(QByteArray::fromStdString(line)).object();
        const auto action = request.value("action").toString();
        QJsonObject result;
        if (action == "centeral-credential-import") {
            if (checked) return 8;
            checked = true;
            if (!delayUntilPreview("discovering", "previewed")) return 14;
            result = {{"account","synthetic"}, {"accounts",QJsonArray{owner(1), owner(2)}}};
        } else if (action == "connect") {
            if (connected >= 3 || request.value("id") != owner(connected)) return 9;
            result = {{"live",true}, {"draftOwner",owner(connected++)}, {"rows",QJsonArray{}}};
        } else if (action == "backfill") {
            result = {{"history",true},{"next",QJsonValue::Null}};
        } else if (action == "cache" && request.value("startup").toBool()) {
            current = -1;
            QJsonArray accounts, rows;
            for (int i = 0; i < connected; ++i) accounts.append(QJsonObject{{"index", i}, {"owner", owner(i)}});
            for (int i : {2, 0, 1}) {
                if (i >= connected) continue;
                auto row = message(i);
                row["accountIndex"] = i;
                row["id"] = static_cast<int>(rows.size());
                rows.append(row);
            }
            result = {{"unified", true}, {"accountCounts", accounts}, {"rows", rows}};
        } else {
            if (action == "cache" && request["changes"].toObject()["inbox"].toBool()) {
                if (checked && QFile::exists(signalPath("refresh")) && !QFile::exists(signalPath("refreshed"))
                    && !delayUntilPreview("refreshing", "refreshed")) return 16;
                current = -1;
                for (int i = 0; i < 3; ++i) if (request["id"].toObject() == owner(i)) current = i;
            } else if (action != "read" || request["key"] != "imap:11:7" ||
                       request["id"].toInt(-1) != 1 || request["folder"].toInt(-1) != 0) return 2;
            if (current < 0) return 3;
            result = {{"cached", true}, {"draftOwner",owner(current)}, {"live", false}, {"status", "Offline"}, {"selected", QJsonValue::Null}, {"folder", 0}, {"number", 1},
                      {"owner", QJsonArray{"mail.invalid", owner(current)["user"]}},
                      {"folders", QJsonArray{QJsonObject{{"id", 0}, {"name", "Inbox"}, {"key", "INBOX"}}}},
                      {"rows", QJsonArray{QJsonObject{{"id", 0}, {"key", "imap:11:6"}, {"subject", "Decoy"}},
                                         message(current)}}};
            if (action == "read") {
                result["selected"] = 1;
                result["body"] = body(current);
            }
        }
        std::cout << QJsonDocument(result).toJson(QJsonDocument::Compact).constData() << std::endl;
    }
    return 0;
}

void driveWindow() {
    QTimer::singleShot(8000, [] { qCritical("Timed out waiting for mailbox"); QCoreApplication::exit(4); });
    auto timer = new QTimer(QCoreApplication::instance());
    QObject::connect(timer, &QTimer::timeout, [row = 0, reading = false, phase = -2]() mutable {
        QMainWindow *window = nullptr;
        for (auto widget : QApplication::topLevelWidgets())
            if (auto mainWindow = qobject_cast<QMainWindow *>(widget); mainWindow && mainWindow->isVisible())
                window = mainWindow;
        if (!window) return;
        window->resize(930, 640);
        auto nav = window->findChild<QListWidget *>("accountNav");
        auto list = window->findChild<QListWidget *>("inboxRows");
        if (!nav || !list || !nav->isVisible() || !nav->isEnabled()) return;
        auto visibleBody = [&](int index) {
            for (auto reader : window->findChildren<QTextBrowser *>())
                if (reader->isVisible() && reader->toPlainText() == body(index)) return true;
            return false;
        };
        if (phase == -2) {
            if (nav->count() != 2 || !list->isVisible() || list->count() != 1 ||
                !QFile::exists(signalPath("discovering"))) return;
            if (list->testAttribute(Qt::WA_TransparentForMouseEvents)) return QCoreApplication::exit(15);
            ++phase;
            list->setCurrentRow(0);
            return list->itemActivated(list->currentItem());
        }
        if (phase == -1) {
            if (!visibleBody(0)) return;
            qInfo("PASS cached read while roster is pending");
            ++phase;
            QFile(signalPath("previewed")).open(QIODevice::WriteOnly);
            return;
        }
        if (nav->count() != 4) return;
        if (phase == 0) {
            if (!visibleBody(0) || list->currentRow() != 1) return;
            auto bar = window->findChild<QToolBar *>();
            if (!bar || !bar->isVisible()) return;
            QAction *compose = nullptr;
            for (auto action : bar->actions()) {
                if (action->text() == "Compose") compose = action;
                if (action->text() == "Connect account" || action->text() == "Open Maildir" ||
                    action->text() == "Local drafts") return QCoreApplication::exit(10);
            }
            if (!compose || !compose->isEnabled()) return QCoreApplication::exit(11);
            ++phase;
            return compose->trigger();
        }
        if (phase == 1) {
            auto editor = dynamic_cast<Composer *>(QApplication::activeModalWidget());
            if (!editor) return;
            if (editor->draftOwner() != owner(0)) return QCoreApplication::exit(12);
            phase = 5;
            editor->close();
            return;
        }
        if (phase == 5) {
            for (auto action : window->findChild<QToolBar *>()->actions()) {
                if (action->text() != "Refresh" || !action->isEnabled()) continue;
                QFile(signalPath("refresh")).open(QIODevice::WriteOnly);
                ++phase;
                return action->trigger();
            }
            return;
        }
        if (phase == 6) {
            if (!QFile::exists(signalPath("refreshing"))) return;
            nav->setCurrentRow(3);
            nav->itemActivated(nav->currentItem());
            if (list->item(0)->isHidden() || !list->item(1)->isHidden()) return QCoreApplication::exit(17);
            nav->setCurrentRow(0);
            nav->itemActivated(nav->currentItem());
            for (int i : {0, 2}) {
                list->setCurrentRow(i);
                list->itemActivated(list->currentItem());
            }
            ++phase;
            return;
        }
        if (phase == 7) {
            if (!visibleBody(1)) return;
            qInfo("PASS latest owner during refresh");
            ++phase;
            QFile(signalPath("refreshed")).open(QIODevice::WriteOnly);
            return;
        }
        if (phase == 8) {
            if (list->currentRow() != 2 || !visibleBody(1)) return;
            for (auto action : window->findChild<QToolBar *>()->actions())
                if (action->text() == "Refresh" && action->isEnabled()) phase = 2;
            return;
        }
        if (phase == 3) {
            if (list->isVisible()) return;
            if (nav->currentRow() != 2) return QCoreApplication::exit(13);
            ++phase;
            nav->setCurrentRow(0);
            return nav->itemActivated(nav->currentItem());
        }
        if (phase == 4) {
            if (list->isVisible() && nav->currentRow() == 0) QCoreApplication::quit();
            return;
        }
        const int account = (row + 2) % 3;
        if (!reading) {
            if (!list->isVisible() || list->count() != 3) return;
            if (nav->item(0)->text() != "Unified Inbox" || !nav->isVisible()) return QCoreApplication::exit(5);
            for (int i = 0; i < 3; ++i) {
                const auto label = owner(i)["user"].toString();
                const auto text = list->item((i + 1) % 3)->text();
                if (nav->item(i + 1)->text() != owner(i)["user"].toString() || !text.contains(label) || text.contains("mail.invalid") || !text.contains(message(i)["subject"].toString()))
                    return QCoreApplication::exit(5);
            }
            auto viewport = list->viewport();
            const auto pos = list->visualItemRect(list->item(row)).center();
            if (list->itemAt(pos) != list->item(row)) return;
            reading = true;
            for (auto type : {QEvent::MouseButtonPress, QEvent::MouseButtonRelease}) {
                QMouseEvent click(type, pos, viewport->mapToGlobal(pos), Qt::LeftButton,
                    type == QEvent::MouseButtonPress ? Qt::LeftButton : Qt::NoButton, Qt::NoModifier);
                QApplication::sendEvent(viewport, &click);
            }
            return;
        }
        for (auto reader : window->findChildren<QTextBrowser *>()) {
            if (!reader->isVisible() || reader->toPlainText().isEmpty()) continue;
            if (reader->toPlainText() != body(account)) continue;
            qInfo().noquote() << "PASS row" << row << reader->toPlainText();
            if (++row == 3) {
                ++phase;
                nav->setCurrentRow(2);
                return nav->itemActivated(nav->currentItem());
            }
            reading = false;
            if (!nav || !nav->isVisible() || nav->currentRow() != 0) return QCoreApplication::exit(7);
            return;
        }
    });
    timer->start(20);
}
Q_COREAPP_STARTUP_FUNCTION(driveWindow)
}

int main(int argc, char **argv) {
    if (argc == 1) return fixture();
    if (argc != 2 || QByteArray(argv[1]) != "--smoke") return 1;
    QTemporaryDir home;
    if (!home.isValid()) return 1;
    for (auto key : {"HOME", "XDG_DATA_HOME", "XDG_CONFIG_HOME", "XDG_CACHE_HOME", "XDG_RUNTIME_DIR"})
        qputenv(key, home.path().toUtf8());
    qputenv("QT_QPA_PLATFORM", "offscreen");
    argv[1] = nullptr;
    return runMailbox(1, argv);
}
