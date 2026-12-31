// The same test binary runs the real window and its synthetic QProcess service.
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
    bool checked = false, starred = false;
    QSet<int> markedUnread;
    const QJsonArray folders{
        QJsonObject{{"id", 0}, {"name","Inbox"}, {"key","INBOX"}, {"unifiedFolder","inbox"}},
        QJsonObject{{"id", 1}, {"name","Sent"}, {"key","SENT"}, {"unifiedFolder","sent"}}};
    const QJsonArray unified{
        QJsonObject{{"id", 0}, {"name","Inbox"}, {"key","inbox"}},
        QJsonObject{{"id", 1}, {"name","Sent"}, {"key","sent"}}};
    std::string line;
    while (std::getline(std::cin, line)) {
        const auto request = QJsonDocument::fromJson(QByteArray::fromStdString(line)).object();
        const auto action = request.value("action").toString();
        QJsonObject result;
        if (action == "centeral-settings") {
            if (request["account"] != "synthetic" || request["localDevice"] != "fixture-device") return 50;
            result = {{"account","synthetic"},{"localDevice","fixture-device"},{"preferences",QJsonObject{}}};
        } else if (action == "centeral-credential-import") {
            if (checked || request["account"] != "synthetic" || request["local"] != "fixture-device") return 8;
            checked = true;
            if (!delayUntilPreview("discovering", "previewed")) return 14;
            result = {{"account","synthetic"}, {"local","fixture-device"}, {"accounts",QJsonArray{owner(1), owner(2)}}};
        } else if (action == "connect") {
            if (connected >= 3 || request.value("id") != owner(connected)) return 9;
            result = {{"live",true}, {"draftOwner",owner(connected++)}, {"rows",QJsonArray{}}};
        } else if (action == "backfill") {
            result = {{"history",true},{"next",QJsonValue::Null}};
        } else if (action == "unified" || (action == "cache" && request.value("startup").toBool())) {
            if (action == "unified") {
                if (checked || request["id"].toArray().size() != 3) return 38;
                connected = 3;
            }
            current = -1;
            QJsonArray accounts, rows;
            const int folder = request["unifiedFolder"] == "sent" ? 1 : 0;
            for (int i = 0; i < connected; ++i)
                accounts.append(QJsonObject{{"index", i}, {"owner", owner(i)}, {"folders",folders},
                                            {"folder",folder}, {"cached",true}});
            for (int i : {2, 0, 1}) {
                if (i >= connected) continue;
                auto row = message(i);
                row["accountIndex"] = i;
                row["read"] = !markedUnread.contains(i);
                row["star"] = starred && i == 2 && !folder;
                if (folder) row["subject"] = "Sent message";
                row["id"] = static_cast<int>(rows.size());
                rows.append(row);
            }
            result = {{"unified", true}, {"accountCounts", accounts}, {"rows", rows}, {"folders",unified},
                      {"folder",folder}, {"unifiedFolder",folder ? "sent" : "inbox"}};
        } else if (action == "draft-save") {
            if (!checked || current != 0 || request["owner"] != owner(0) ||
                request["changes"].toObject()["body"] != "Keep this draft") return 44;
            result = {{"draft",QJsonObject{{"id",QString(64,'b')},{"revision",1}}},{"durability","synced"}};
        } else if (action == "draft-sync") {
            if (!checked || current != 0 || request["owner"] != owner(0)) return 45;
            QFile(signalPath("draftSaved")).open(QIODevice::WriteOnly);
            result = {{"draftSynced",true},{"draftOwner",owner(0)}};
        } else if (action == "resume" && request["changes"].toObject()["action"] == "refresh" && current == 1) {
            if (!checked || !QFile::exists(signalPath("draftSaved"))) return 49;
            QFile(signalPath("queuedRefresh")).open(QIODevice::WriteOnly);
            result = {{"live",true},{"draftOwner",owner(1)},{"folder",0},{"number",1},{"folders",folders},
                      {"rows",QJsonArray{QJsonObject{{"id",0},{"key","imap:11:6"}},message(1)}},
                      {"selected",1},{"body",body(1)}};
        } else if (action == "resume") {
            const auto changes = request["changes"].toObject();
            if (!request["liveConnection"].toBool() || changes["action"] != "batch" ||
                changes["id"] != QJsonArray{"imap:11:7"} || changes["folder"].toInt(-1) != 0) return 18;
            if (changes["path"] == "star" && current == 2) starred = true;
            else if (changes["path"] == "unread" && (current == 0 || current == 1) && !markedUnread.contains(current))
                markedUnread.insert(current);
            else return 22;
            result = {{"live",true}, {"draftOwner", owner(current)}};
        } else {
            const auto source = request["changes"].toObject();
            if (action == "cache" && (source["inbox"].toBool() || source.contains("folderKey"))) {
                if (checked && QFile::exists(signalPath("refresh")) && !QFile::exists(signalPath("refreshed"))
                    && !delayUntilPreview("refreshing", "refreshed")) return 16;
                current = -1;
                for (int i = 0; i < 3; ++i) if (request["id"].toObject() == owner(i)) current = i;
            } else if (action != "read" || request["key"] != "imap:11:7" ||
                       request["id"].toInt(-1) != 1 || request["folder"].toInt(-1) != 0) return 2;
            if (current < 0) return 3;
            result = {{"cached", true}, {"draftOwner",owner(current)}, {"live", false}, {"status", "Offline"}, {"selected", QJsonValue::Null}, {"folder", 0}, {"number", 1},
                      {"owner", QJsonArray{"mail.invalid", owner(current)["user"]}},
                      {"folders", folders},
                      {"rows", QJsonArray{QJsonObject{{"id", 0}, {"key", "imap:11:6"}, {"subject", "Decoy"}},
                                         message(current)}}};
            if (source["folderKey"] == "SENT") {
                result["folder"] = 1;
                result["rows"] = QJsonArray{QJsonObject{{"id",0},{"key","imap:14:1"},{"subject","Direct sent"}}};
            }
            if (checked && current == 1 && QFile::exists(signalPath("draftSaved")) &&
                !QFile::exists(signalPath("queuedRefresh"))) result["liveConnection"] = true;
            if (checked && QFile::exists(signalPath("star"))) {
                if (action == "read") return 19;
                result["liveConnection"] = true;
            }
            if (action == "read") {
                if (checked && QFile::exists(signalPath("holdRead")) &&
                    !delayUntilPreview("reading", "releaseRead")) return 39;
                result["signedIn"] = owner(current)["user"];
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
    QObject::connect(timer, &QTimer::timeout, [row = 0, reading = false, phase = -2,
        before = QList<QRect>{}, original = QPointer<QTextBrowser>{}, highlighted = false]() mutable {
        QMainWindow *window = nullptr;
        for (auto widget : QApplication::topLevelWidgets())
            if (auto mainWindow = qobject_cast<QMainWindow *>(widget); mainWindow && mainWindow->isVisible())
                window = mainWindow;
        if (!window) return;
        window->resize(930, 640);
        auto nav = window->findChild<QComboBox *>("accountNav");
        auto list = window->findChild<QListWidget *>("inboxRows");
        if (!nav || !list || !nav->isVisible()) return;
        if (!nav->isEnabled()) {
            if (phase >= 22 && QFile::exists(signalPath("reading"))) return QCoreApplication::exit(40);
            return;
        }
        auto visibleBody = [&](int index) {
            for (auto reader : window->findChildren<QTextBrowser *>())
                if (reader->isVisible() && reader->toPlainText() == body(index)) return true;
            return false;
        };
        if (phase == -2) {
            if (nav->count() != 2 || !list->isVisible() || list->count() != 1 ||
                !QFile::exists(signalPath("discovering"))) return;
            for (auto reader : window->findChild<QWidget *>("readerPane")->findChildren<QTextBrowser *>())
                if (reader->isVisible() || !reader->toPlainText().isEmpty()) return QCoreApplication::exit(28);
            if (!list->selectedItems().isEmpty() || window->findChild<QStatusBar *>() ||
                window->findChild<QWidget *>("readerHeader")->isVisible()) return QCoreApplication::exit(28);
            qInfo("PASS empty reader without selection or status bar");
            if (list->testAttribute(Qt::WA_TransparentForMouseEvents)) return QCoreApplication::exit(15);
            ++phase;
            list->setCurrentRow(0, QItemSelectionModel::NoUpdate);
            return list->itemActivated(list->currentItem());
        }
        if (phase == -1) {
            if (!visibleBody(0) || !window->findChild<QWidget *>("readerHeader")->isVisible()) return;
            qInfo("PASS cached read while roster is pending");
            ++phase;
            QFile(signalPath("previewed")).open(QIODevice::WriteOnly);
            return;
        }
        if (nav->count() != 4) return;
        if (phase == 0) {
            if (!visibleBody(0) || list->currentRow() != 1) return;
            auto bar = window->findChild<QToolBar *>("mailboxToolbar");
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
            auto editor = visibleComposer();
            if (!editor) return;
            if (editor->draftOwner() != owner(0) || editor->isModal() || !window->isEnabled() ||
                QApplication::activeModalWidget()) return QCoreApplication::exit(12);
            editor->findChild<QPlainTextEdit *>()->insertPlainText("Keep this draft");
            editor->findChildren<QLineEdit *>().last()->setText("Test subject");
            phase = 110;
            list->setCurrentRow(0,QItemSelectionModel::NoUpdate);
            return list->itemActivated(list->currentItem());
        }
        if (phase == 110) {
            if (!visibleBody(2)) return;
            window->close();
            if (!window->isVisible() || !visibleComposer()) return QCoreApplication::exit(46);
            phase = 111;
            nav->setCurrentIndex(2);
            return nav->activated(2);
        }
        if (phase == 111) {
            auto direct = window->findChild<QListWidget *>("accountRows");
            if (!direct->isVisible() || direct->count() != 2) return;
            phase = 112;
            direct->setCurrentRow(1,QItemSelectionModel::NoUpdate);
            return direct->itemActivated(direct->currentItem());
        }
        if (phase == 112) {
            if (!visibleBody(1)) return;
            auto editor = visibleComposer();
            if (!editor || editor->draftOwner() != owner(0) || editor->message()["body"] != "Keep this draft")
                return QCoreApplication::exit(47);
            for (auto action : window->findChild<QToolBar *>("mailboxToolbar")->actions())
                if (action->text() == "Refresh") action->trigger();
            phase = 113;
            QTimer::singleShot(0, editor, [] {
                auto box = qobject_cast<QMessageBox *>(QApplication::activeModalWidget());
                if (!box || !box->text().contains("owner0@example.invalid")) qFatal("Sender changed while reading");
                box->button(QMessageBox::Cancel)->click();
            });
            editor->buttons.button(QDialogButtonBox::Save)->click();
            if (!editor->isVisible() || editor->message()["body"] != "Keep this draft") return QCoreApplication::exit(48);
            editor->close();
            return;
        }
        if (phase == 113) {
            if (visibleComposer() || !QFile::exists(signalPath("queuedRefresh")) || !visibleBody(1)) return;
            qInfo("PASS modeless compose, cached reading, sender confirmation, cancel, close on original owner and queued refresh");
            phase = 114;
            nav->setCurrentIndex(0);
            return nav->activated(0);
        }
        if (phase == 114) {
            if (!list->isVisible() || list->count()!=3) return;
            phase = 5;
            return;
        }
        if (phase == 5) {
            for (auto action : window->findChild<QToolBar *>("mailboxToolbar")->actions()) {
                if (action->text() != "Refresh" || !action->isEnabled()) continue;
                QFile(signalPath("refresh")).open(QIODevice::WriteOnly);
                ++phase;
                return action->trigger();
            }
            return;
        }
        if (phase == 6) {
            if (!QFile::exists(signalPath("refreshing"))) return;
            nav->setCurrentIndex(3);
            nav->activated(nav->currentIndex());
            phase = 101;
            return;
        }
        if (phase == 101) {
            auto direct = window->findChild<QListWidget *>("accountRows");
            if (!direct->isVisible() || direct->count() != 2) return;
            if (!direct->item(1)->text().contains("Subject 2")) return QCoreApplication::exit(17);
            nav->setCurrentIndex(0);
            nav->activated(nav->currentIndex());
            phase = 102;
            return;
        }
        if (phase == 102) {
            if (!list->isVisible() || list->count() != 3) return;
            for (int i : {0, 2}) {
                list->setCurrentRow(i, QItemSelectionModel::NoUpdate);
                list->itemActivated(list->currentItem());
            }
            phase = 7;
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
            // A cache preview can be visible while the main worker is still
            // reopening its mailbox. Wait for the live reader actions.
            for (auto action : window->findChild<QToolBar *>("messageToolbar")->actions())
                if (action->text() == "Forward as text" && action->isVisible()) phase = 16;
            return;
        }
        auto avatar = [](QListWidget *list, int index) {
            const int h = list->fontMetrics().lineSpacing();
            auto pos = list->visualItemRect(list->item(index)).topLeft() + QPoint(h + h/3, h + h/5);
            for (auto type : {QEvent::MouseButtonPress, QEvent::MouseButtonRelease}) {
                QMouseEvent click(type, pos, list->viewport()->mapToGlobal(pos), Qt::LeftButton,
                    type == QEvent::MouseButtonPress ? Qt::LeftButton : Qt::NoButton, Qt::NoModifier);
                QApplication::sendEvent(list->viewport(), &click);
            }
        };
        // Each phase runs on a separate timer tick so Qt has laid out both
        // toolbars before we measure. Row zero is a different message.
        if (phase >= 16 && phase <= 21) {
            const bool unified = phase < 19;
            const int step = phase - (unified ? 16 : 19);
            const int open = unified ? 2 : 1;
            auto rows = unified ? list : window->findChild<QListWidget *>("accountRows");
            auto pane = window->findChild<QWidget *>("readerPane");
            auto normal = window->findChild<QToolBar *>("mailboxToolbar");
            auto batch = window->findChild<QToolBar *>("selectionToolbar");
            if (!rows || !rows->isVisible() || !pane || !pane->isVisible() || !normal || !batch)
                return QCoreApplication::exit(30);
            if (!step) {
                if (rows->currentRow() != open || !normal->isVisible()) return;
                original.clear();
                for (auto reader : pane->findChildren<QTextBrowser *>())
                    if (reader->isVisible() &&
                        reader->toPlainText() == body(1)) original = reader;
                if (!original) return;
                highlighted = rows->item(open)->isSelected();
            }
            auto bounds = [window](QWidget *widget) {
                return QRect(widget->mapTo(window, QPoint()), widget->size());
            };
            QList<QRect> geometry{bounds(rows), bounds(rows->viewport()), bounds(pane)};
            for (int i = 0; i < rows->count(); ++i) geometry.append(rows->visualItemRect(rows->item(i)));
            if (original) geometry.append(bounds(original));
            if (!step) before = geometry;
            if (geometry != before) {
                qCritical() << "Avatar changed layout" << phase << before << geometry;
                return QCoreApplication::exit(31);
            }
            if (!original || !original->isVisible() || original->toPlainText() != body(1))
                return QCoreApplication::exit(32);
            if (normal->isVisible() != (step != 1) || batch->isVisible() != (step == 1)) {
                qCritical() << "Selection toolbar" << phase << normal->isVisible() << batch->isVisible() << rows->selectedItems().size();
                return QCoreApplication::exit(33);
            }
            auto count = batch->findChild<QLabel *>("selectionCount");
            if (step == 1 && (!count || count->text() != "1 selected" || rows->currentRow() != open ||
                rows->selectedItems().size() != 1 || !rows->item(0)->isSelected()))
                return QCoreApplication::exit(34);
            if (step < 2) {
                ++phase;
                return avatar(rows, 0);
            }
            if (rows->currentRow() != open || rows->item(open)->isSelected() != highlighted || rows->item(0)->isSelected())
                return QCoreApplication::exit(35);
            avatar(rows, open);
            if (!batch->isVisible() || rows->selectedItems().size() != 1 || !rows->item(open)->isSelected())
                return QCoreApplication::exit(36);
            QKeyEvent escape(QEvent::KeyPress, Qt::Key_Escape, Qt::NoModifier);
            QApplication::sendEvent(rows, &escape);
            if (!normal->isVisible() || !original->isVisible() || rows->item(open)->isSelected() != highlighted) {
                qCritical() << "Escape did not restore the reader" << phase << normal->isVisible()
                            << original->isVisible() << rows->item(open)->isSelected() << highlighted;
                return QCoreApplication::exit(37);
            }
            qInfo() << "PASS stable reader and geometry while selecting" << rows->objectName();
            phase = unified ? 2 : 4;
            if (unified) return;
            nav->setCurrentIndex(0);
            return nav->activated(nav->currentIndex());
        }
        if (phase == 3) {
            if (list->isVisible()) return;
            if (nav->currentIndex() != 2) return QCoreApplication::exit(13);
            auto accountRows = window->findChild<QListWidget *>("accountRows");
            if (!accountRows || !accountRows->isVisible()) return QCoreApplication::exit(26);
            if (accountRows->count() != 2) return;
            avatar(accountRows, 0);
            avatar(accountRows, 1);
            if (accountRows->selectedItems().size() != 2) return QCoreApplication::exit(27);
            avatar(accountRows, 1);
            avatar(accountRows, 0);
            if (!accountRows->selectedItems().isEmpty()) return QCoreApplication::exit(28);
            qInfo("PASS account avatar select and clear");
            phase = 19;
            accountRows->setCurrentRow(1, QItemSelectionModel::NoUpdate);
            return accountRows->itemActivated(accountRows->currentItem());
        }
        auto rail = window->findChild<QListView *>("folderRail");
        if (phase == 4) {
            if (!list->isVisible() || list->count() != 3 || nav->currentIndex() != 0) return;
            auto toggle = window->findChild<QToolButton *>("toggleSidebar");
            if (!rail || !toggle || !rail->isVisible() || rail->model()->rowCount() != 2 ||
                !window->findChild<QWidget *>("readerPane")->isVisible()) return QCoreApplication::exit(20);
            toggle->click();
            if (!rail->isVisible() || !nav->isVisible() || nav->itemIcon(0).isNull()) return QCoreApplication::exit(21);
            toggle->click();
            phase = 9;
            return;
        }
        if (phase == 9) {
            QFile(signalPath("star")).open(QIODevice::WriteOnly);
            ++phase;
            for (auto type : {QEvent::MouseButtonPress, QEvent::MouseButtonRelease}) {
                auto pos = list->visualItemRect(list->item(0)).center();
                pos.setX(list->viewport()->width() - list->fontMetrics().height());
                QMouseEvent click(type, pos, list->viewport()->mapToGlobal(pos), Qt::LeftButton,
                    type == QEvent::MouseButtonPress ? Qt::LeftButton : Qt::NoButton, Qt::NoModifier);
                QApplication::sendEvent(list->viewport(), &click);
            }
            return;
        }
        if (phase == 10) {
            if (!list->item(0)->data(MailListPresentation::StarRole).toBool()) return;
            if (window->findChild<QStatusBar *>()) return QCoreApplication::exit(29);
            qInfo("PASS inline star without read");
            ++phase;
            return rail->activated(rail->model()->index(1,0));
        }
        if (phase == 11) {
            if (rail->currentIndex().row() != 1 || list->count() != 3 || !list->item(0)->text().contains("Sent message")) return;
            qInfo("PASS unified Sent");
            ++phase;
            return rail->activated(rail->model()->index(0,0));
        }
        if (phase == 12 || phase == 13) {
            if (rail->currentIndex().row() != 0 || list->count() != 3 || !list->item(1)->text().contains("Subject 0")) return;
            avatar(list, phase - 11);
            ++phase;
            return;
        }
        if (phase == 14) {
            auto bar = window->findChild<QToolBar *>("selectionToolbar");
            auto count = window->findChild<QLabel *>("selectionCount");
            if (!bar || !bar->isVisible() || list->selectedItems().size() != 2 ||
                !count || count->text() != "2 selected") return QCoreApplication::exit(23);
            const auto pos = list->visualItemRect(list->item(1)).center();
            QContextMenuEvent right(QContextMenuEvent::Mouse, pos, list->viewport()->mapToGlobal(pos));
            QApplication::sendEvent(list->viewport(), &right);
            auto popup = window->findChild<QMenu *>("messageContext");
            if (!popup || !popup->isVisible() || list->selectedItems().size() != 2) return QCoreApplication::exit(24);
            for (auto action : popup->actions()) {
                if (action->text() != "Mark unread" || !action->isEnabled()) continue;
                popup->close();
                ++phase;
                return action->trigger();
            }
            return QCoreApplication::exit(25);
        }
        if (phase == 15) {
            for (int i = 0; i < 3; ++i)
                if (list->item(i)->data(MailListPresentation::ReadRole).toBool() != (i == 0)) return;
            qInfo("PASS avatar selection and cross-account context action");
            QFile::remove(signalPath("star"));
            phase = 22;
        }
        // Do not release the old read until the requested folder is on screen.
        if (phase >= 22) {
            const bool unified = phase < 27;
            const int step = phase - (unified ? 22 : 27);
            auto rows = unified ? list : window->findChild<QListWidget *>("accountRows");
            if (!rows || !rows->isVisible()) return;
            auto ready = [&] {
                for (auto action : window->findChild<QToolBar *>("mailboxToolbar")->actions())
                    if (action->text() == "Refresh") return action->isEnabled();
                return false;
            };
            if (!step) {
                if (!ready() || rows->count() < 2) return;
                QFile::remove(signalPath("releaseRead"));
                QFile::remove(signalPath("reading"));
                QFile(signalPath("holdRead")).open(QIODevice::WriteOnly);
                ++phase;
                rows->setCurrentRow(1, QItemSelectionModel::NoUpdate);
                rows->itemActivated(rows->currentItem());
                if (!nav->isEnabled() || !rail->isEnabled()) return QCoreApplication::exit(41);
                return;
            }
            if (step == 1) {
                if (!QFile::exists(signalPath("reading"))) return;
                if (!rail->isEnabled()) return QCoreApplication::exit(42);
                for (auto action : window->actions())
                    if (action->text() == "Settings" && !action->isEnabled()) return QCoreApplication::exit(43);
                ++phase;
                return rail->activated(rail->model()->index(1, 0));
            }
            if (step == 2) {
                if (rail->currentIndex().row() != 1 || !rows->count() ||
                    !rows->item(0)->text().contains(unified ? "Sent message" : "Direct sent")) return;
                if (!nav->isEnabled() || !rail->isEnabled()) return QCoreApplication::exit(44);
                ++phase;
                if (unified) return rail->activated(rail->model()->index(0, 0));
            }
            if (step <= 3) {
                if (unified && (rail->currentIndex().row() != 0 || rows->count() != 3 ||
                    !rows->item(1)->text().contains("Subject 0"))) return;
                QFile(signalPath("releaseRead")).open(QIODevice::WriteOnly);
                ++phase;
                return;
            }
            if (!ready()) return;
            if (rail->currentIndex().row() != (unified ? 0 : 1) ||
                window->findChild<QWidget *>("readerHeader")->isVisible() ||
                (!unified && (!rows->count() || !rows->item(0)->text().contains("Direct sent"))))
                return QCoreApplication::exit(45);
            qInfo() << "PASS navigation during blocked read and stale reply rejection" << rows->objectName();
            if (!unified) return QCoreApplication::quit();
            QFile::remove(signalPath("reading"));
            ++phase;
            nav->setCurrentIndex(2);
            return nav->activated(2);
        }
        const int account = (row + 2) % 3;
        if (!reading) {
            if (!list->isVisible() || list->count() != 3) return;
            if (nav->itemText(0) != "Unified Inbox" || !nav->isVisible()) return QCoreApplication::exit(5);
            for (int i = 0; i < 3; ++i) {
                const auto label = owner(i)["user"].toString();
                const auto text = list->item((i + 1) % 3)->text();
                if (nav->itemText(i + 1) != owner(i)["user"].toString() || !text.contains(label) || text.contains("mail.invalid") || !text.contains(message(i)["subject"].toString()))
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
                nav->setCurrentIndex(2);
                return nav->activated(nav->currentIndex());
            }
            reading = false;
            if (!nav || !nav->isVisible() || nav->currentIndex() != 0) return QCoreApplication::exit(7);
            return;
        }
    });
    timer->start(20);
}
Q_COREAPP_STARTUP_FUNCTION(driveWindow)
}

int main(int argc, char **argv) {
    if (argc == 2 && QByteArray(argv[1]) == "--core") return fixture();
    if (argc != 2 || QByteArray(argv[1]) != "--smoke") return 1;
    QTemporaryDir home;
    if (!home.isValid()) return 1;
    for (auto key : {"HOME", "XDG_DATA_HOME", "XDG_CONFIG_HOME", "XDG_CACHE_HOME", "XDG_RUNTIME_DIR"})
        qputenv(key, home.path().toUtf8());
    qputenv("QT_QPA_PLATFORM", "offscreen");
    // This scenario exercises a reviewed synthetic roster. The unconfigured
    // startup that must never request a roster lives in interaction_checks.
    QSettings::setPath(QSettings::NativeFormat, QSettings::UserScope, home.path());
    QSettings reviewed("SmallThingz", "BetterMail");
    if (!QDir::cleanPath(reviewed.fileName()).startsWith(home.path() + "/")) return 51;
    reviewed.setValue("centeral/syncOwner", "synthetic");
    reviewed.setValue("centeral/syncLocal", "fixture-device");
    reviewed.sync();
    if (reviewed.status() != QSettings::NoError) return 51;
    argv[1] = nullptr;
    return runMailbox(1, argv);
}
