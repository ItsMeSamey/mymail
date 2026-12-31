// The same executable runs the real window and its isolated synthetic mail service.
#include <QtTest/QTest>
#include <QtTest/QSignalSpy>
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
        rows.append(QJsonObject{{"id",i}, {"key", QString("imap:1:%1").arg(i+1)}, {"sender","Test"}, {"date",i+1},
            {"subject",QString("Subject %1").arg(i)}, {"read",true}, {"accountIndex",0}});
    const auto longPreview = QStringLiteral("Cached content should wrap over two lines. ").repeated(4);
    auto shortRow = rows.at(1).toObject();
    shortRow["preview"] = "Short";
    rows[1] = shortRow;
    auto longRow = rows.at(2).toObject();
    longRow["preview"] = longPreview;
    rows[2] = longRow;
    auto stale = rows.at(3).toObject();
    stale["mid"] = "original";
    rows[3] = stale;
    QJsonArray localRows;
    for (int i=0; i<6; ++i)
        localRows.append(QJsonObject{{"id",i},{"key",QString("local-%1").arg(i)},{"subject",QString("Local %1").arg(i)}});
    std::string line;
    while (std::getline(std::cin, line)) {
        auto request = QJsonDocument::fromJson(QByteArray::fromStdString(line)).object();
        auto action = request.value("action").toString();
        QJsonObject result;
        if (action == "images") {
            if (request["enabled"].toBool() || !request["id"].toString().contains("Synthetic receipt")) return 8;
            QFile(marker("image-waiting")).open(QIODevice::WriteOnly);
            for (int n=0; n<1200 && !QFile::exists(marker("image-release")); ++n) QThread::msleep(10);
            std::cout << R"({"html":"<p>Obsolete image document</p><img src='data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGMQaPgARwzEcQBiUhgBrsojNwAAAABJRU5ErkJggg=='>"})" << std::endl;
            return 0;
        }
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
        } else if (action == "message-source" && request["path"] == "headers" && request["id"] == 17) {
            result = {{"id",17},{"headers",QJsonArray{QJsonObject{{"name","Subject"},{"value","Synthetic"}}}}};
        } else if (action == "backfill") {
            result["history"] = true;
            if (!QFile::exists(marker("backfill-started"))) {
                if (request["page"] != 1 || request["id"] != owner) return 13;
                QFile(marker("backfill-started")).open(QIODevice::WriteOnly);
                for (int n=0; n<450 && !QFile::exists(marker("show-preview")); ++n) QThread::msleep(10);
                if (!QFile::exists(marker("show-preview"))) return 14;
                result["previewFolder"] = "INBOX";
                result["previewRows"] = QJsonArray{
                    QJsonObject{{"key","imap:1:1"},{"preview",longPreview}},
                    QJsonObject{{"key","imap:1:2"},{"preview","Never overwrite a cached snippet"}},
                    QJsonObject{{"key","imap:1:4"},{"mid","obsolete"},{"preview","Stale"}},
                    QJsonObject{{"key","imap:2:5"},{"preview","Different UID validity"}}};
                auto updated = rows.at(0).toObject();
                updated["preview"] = longPreview;
                rows[0] = updated;
            }
        } else if (request["id"] == localOwner || action == "refresh" || action == "batch" ||
                   (action == "read" && request["key"].toString().startsWith("local-"))) {
            if (action == "refresh") {
                QFile(marker("refresh-local")).open(QIODevice::WriteOnly);
                for (int n=0; n<300 && !QFile::exists(marker("resume-local")); ++n) QThread::msleep(10);
                localRows[0] = QJsonObject{{"id",0},{"key","local-1"},{"subject","Local 1"}};
                localRows[1] = QJsonObject{{"id",1},{"key","local-0"},{"subject","Local 0"}};
                localRows[3] = QJsonObject{{"id",3},{"key","new"},{"subject","New"}};
            } else if (action == "batch") {
                const auto keys = request["id"].toArray();
                if (request["path"] == "copy") {
                    if (keys != QJsonArray{"local-5"} || request["folder"] != 0 ||
                        request["changes"].toObject()["destination"] != 1) return 10;
                    QFile(marker("copied-local")).open(QIODevice::WriteOnly);
                }
                if (request["path"] == "trash") {
                    if (keys != QJsonArray{"local-5"} || request["folder"] != 0) return 9;
                    localRows.removeLast();
                    QFile(marker("deleted-local")).open(QIODevice::WriteOnly);
                }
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
                {"folder",0},{"folders",folders},{"number",1},{"rows",localRows},{"live",true},{"trash",true}};
            if (action == "read") {
                const int id = request["id"].toInt(-1);
                if (localRows.at(id).toObject()["key"] != request["key"]) return 11;
                if (id == 5) {
                    QFile(marker("held-local")).open(QIODevice::WriteOnly);
                    for (int i=0; i<500 && !QFile::exists(marker("release-local")); ++i) QThread::msleep(10);
                    if (!QFile::exists(marker("release-local"))) return 12;
                }
                result["selected"] = id;
                result["body"] = id == 4 ? "Local successor" : "Local delayed";
            }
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
                if (i == 5 && QFile::remove(marker("fail-read"))) {
                    std::cout << R"({"error":"Offline. Retry when connected."})" << std::endl;
                    continue;
                }
                if (i == 3) {
                    QFile(marker("reading")).open(QIODevice::WriteOnly);
                    for (int n=0; n<800 && !QFile::exists(marker("resume")); ++n) QThread::msleep(10);
                }
                const QString tag = i == 2 ? "A" : "B";
                const bool held = (i == 1 || i == 2) && QFile::rename(marker("hold-"+tag), marker("started-"+tag));
                if (held) {
                    for (int n=0; n<1200 && !QFile::exists(marker("release-"+tag)); ++n) QThread::msleep(10);
                }
                result["body"] = held ? "obsolete "+tag : body(i);
                if (i == 6 && QFile::remove(marker("receipt"))) {
                    result["rich"] = QStringLiteral(R"HTML(<p>Synthetic receipt</p><a href="https://example.invalid/review?a=1&amp;b=2" style="display:inline-block;box-sizing:border-box;max-width:100%;vertical-align:middle;white-space:normal;overflow-wrap:anywhere;text-align:center;text-decoration:none;background-color:#0041d9;color:#ffffff;padding:10px 12px 10px 12px;">Review order</a><table><tr><th>Subtotal</th><td>42</td></tr></table><!--bm-image:fixture-->)HTML");
                }
                result["selected"] = i;
                result["original"] = QJsonObject{{"id",17}};
                result["files"] = QJsonArray{QJsonObject{{"id",8},{"name","example.txt"},{"size",12}}};
            }
        } else if (action == "centeral-credential-import") {
            result["accounts"] = QJsonArray{};
            QFile(marker("discovery")).open(QIODevice::WriteOnly);
        } else return 4;
        std::cout << QJsonDocument(result).toJson(QJsonDocument::Compact).constData() << std::endl;
    }
    return 0;
}

struct PaintTimer : QObject {
    QElapsedTimer elapsed;
    qint64 first = -1;
    bool eventFilter(QObject *, QEvent *event) override {
        if (event->type() == QEvent::Paint && first < 0)
            QTimer::singleShot(0, this, [this] { if (first < 0) first = elapsed.elapsed(); });
        return false;
    }
};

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
        {
            MailHistoryQueue queue;
            const QJsonObject first{{"user","one"}}, second{{"user","two"}};
            QSignalSpy wakeups(&queue.delay, &QTimer::timeout);
            queue.request(first, 9);
            queue.request(second, 2);
            queue.request(first, 1);
            if (queue.delay.isActive() || !queue.take().isEmpty()) qFatal("History during foreground");
            queue.setPaused(false);
            queue.setPaused(true);
            QTest::qWait(300);
            if (!wakeups.isEmpty() || queue.delay.isActive()) qFatal("History polled while blocked");
            queue.setPaused(false);
            wait([&]{ return wakeups.count() == 1; }, "history release");
            auto job = queue.take();
            if (job["id"] != first || job["page"] != 1 || !queue.take().isEmpty())
                qFatal("Lost first page or sent concurrent history");
            queue.request(first, 1);
            queue.setPaused(true);
            if (queue.complete(8) != job || queue.delay.isActive()) qFatal("History bypassed pending move");
            queue.setPaused(false);
            wait([&]{ return wakeups.count() == 2; }, "history after move");
            if (queue.take()["id"] != second) qFatal("Starved second mailbox");
            queue.complete(0);
            wait([&]{ return wakeups.count() == 3; }, "history successor");
            job = queue.take();
            if (job["id"] != first || job["page"] != 1) qFatal("Stale page displaced refresh");
            queue.complete(2);
            queue.clear();
            queue.setPaused(false);
            if (queue.delay.isActive() || !queue.take().isEmpty()) qFatal("History survived core shutdown");
            qInfo("PASS history sleeps until foreground release and preserves account order");
        }
        auto fold = window->findChild<QToolButton *>("toggleSidebar");
        auto preferences = window->findChild<QToolButton *>("sidebarSettings");
        if (!fold || !preferences || preferences->accessibleName().isEmpty() ||
            preferences->icon().isNull() || !(preferences->focusPolicy() & Qt::TabFocus))
            qFatal("Settings needs a keyboard target, name and icon");
        auto headerTop = [window](QWidget *w) { return w->mapTo(window, QPoint()).y(); };
        if (headerTop(fold) != headerTop(toolbar) || fold->height() != toolbar->height() || headerTop(rail) != headerTop(unified))
            qFatal("Sidebar and mailbox headers do not align");
        const auto prior = fold->isChecked();
        fold->setFocus();
        QTest::keyClick(fold, Qt::Key_Space);
        if (fold->isChecked() == prior || fold->accessibleName() != fold->toolTip())
            qFatal("Keyboard folder toggle did not update accessible state");
        QTest::keyClick(fold, Qt::Key_Space);
        if (fold->isChecked() != prior) qFatal("Could not restore sidebar");
        qInfo() << "PASS aligned headers, accessible settings and keyboard sidebar";
        // This isolated profile has no approved MySync owner. Startup must
        // release foreground commands without importing credentials.
        wait([&]{
            if (QFile::exists(marker("discovery"))) qFatal("Unconfigured MySync import");
            for (auto action : window->actions())
                if (action->text()=="Connect account") return action->isEnabled();
            return false;
        }, "startup foreground commands");
        if (unified->currentItem() || !unified->selectedItems().isEmpty() || batch->isVisible())
            qFatal("Startup selected a message");
        wait([]{return QFile::exists(marker("backfill-started"));}, "automatic first-page previews");
        auto height = [&](int row) { return unified->visualItemRect(unified->item(row)).height(); };
        const int stride = unified->fontMetrics().lineSpacing() + 1;
        const int compact = height(0);
        if (height(1) != compact + stride || height(2) != compact + 2 * stride)
            qFatal("Cached message layout did not fit empty, short and wrapped previews");
        unified->scrollToItem(unified->item(7), QAbstractItemView::PositionAtTop);
        const auto firstVisible = MailSelection::captureScrollAnchor(*unified);
        QFile(marker("show-preview")).open(QIODevice::WriteOnly);
        wait([&]{return height(0)==compact + 2 * stride;}, "render background preview");
        const auto restored = MailSelection::captureScrollAnchor(*unified);
        if (firstVisible.key.isEmpty() || firstVisible.key!=restored.key || firstVisible.top!=restored.top ||
            height(1)!=compact + stride || height(3)!=compact || height(4)!=compact ||
            !unified->item(0)->text().contains("Cached content") || unified->currentItem())
            qFatal("Background preview replaced cached text, matched stale identity or moved the viewport");
        unified->scrollToTop();
        qInfo("PASS cached row heights and automatic preview arrival without refresh or scroll jumps");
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
            auto shell = window->findChild<QWidget *>("messageLoading");
            PaintTimer timer;
            shell->installEventFilter(&timer);
            timer.elapsed.start();
            key(Qt::Key_Down);
            if (!shell->isVisible() || !shell->findChild<QLabel *>("loadingPreview")->text().startsWith("Cached content"))
                qFatal("Keyboard input did not immediately reveal the cached snippet");
            key(Qt::Key_Down);
            wait([]{return QFile::exists(marker("reading"));}, "delayed read");
            wait([&]{ return timer.first >= 0 && shell->isVisible(); }, "loading surface paint");
            if (shell->findChild<QLabel *>("loadingSubject")->text() != "Subject 3" ||
                shell->findChild<QLabel *>("loadingSender")->text() != "Test" ||
                !shell->findChild<QProgressBar *>()->isVisible()) qFatal("Missing pending header");
            qInfo() << "PASS first loading paint ms" << timer.first << list->objectName();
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
            if (shell->isVisible()) qFatal("Late loading surface covered a newer preview");
            QFile(marker("resume")).open(QIODevice::WriteOnly);
            list->scrollToItem(list->item(2));
            QTest::mouseClick(list->viewport(), Qt::LeftButton, Qt::NoModifier, list->visualItemRect(list->item(2)).center());
            preview(2);
            if (!batch->isVisible() || list->currentRow()!=2 || list->selectedItems().size()!=2 ||
                !list->item(1)->isSelected() || !list->item(4)->isSelected()) qFatal("Click changed checks");
            key(Qt::Key_Escape);
            if (!list->selectedItems().isEmpty() || !toolbar->isVisible() || list->currentRow()!=2) qFatal("Escape moved cursor");
            auto *sort = toolbar->findChild<QAction *>("mailSortBy");
            if (!sort || !sort->menu() || sort->menu()->actions().size() != 5) qFatal("Missing sort menu");
            const auto orders = sort->menu()->actions();
            auto button = qobject_cast<QToolButton *>(toolbar->widgetForAction(sort));
            if (!button || !(button->focusPolicy() & Qt::TabFocus)) qFatal("Sort unavailable by keyboard");
            button->setFocus();
            QTimer::singleShot(0, window, [menu = sort->menu()] {
                if (!menu->isVisible()) qFatal("No keyboard sort menu");
                if (!menu->activeAction()) QTest::keyClick(menu, Qt::Key_Down);
                QTest::keyClick(menu, Qt::Key_Down);
                QTest::keyClick(menu, Qt::Key_Return);
            });
            QTest::keyClick(button, Qt::Key_Space);
            // Offscreen Qt can drop window activation after the native menu closes.
            window->activateWindow();
            wait([&]{return window->isActiveWindow();}, "mailbox focus after sort");
            if (!orders[1]->isChecked() || list->currentRow()!=33) qFatal("Keyboard sort failed %d", list->currentRow());
            orders[0]->trigger();
            list->setFocus();
            auto *current = list->item(2);
            auto *checked = list->item(4);
            list->setCurrentItem(checked, QItemSelectionModel::NoUpdate);
            key(Qt::Key_Space);
            list->setCurrentItem(current, QItemSelectionModel::NoUpdate);
            orders[1]->trigger();
            if (list->currentItem() != current || list->currentRow() != 33 || !checked->isSelected() ||
                list->item(31) != checked || !orders[1]->isChecked()) qFatal("Sort lost identity");
            key(Qt::Key_Down);
            preview(1);
            if (list->currentRow() != 34 || list->item(31) != checked || !checked->isSelected())
                qFatal("Sorted read changed the list");
            key(Qt::Key_Escape);
            search->setText("Subject 1");
            orders[4]->trigger();
            if (!current->isHidden() || list->currentItem()->isHidden()) qFatal("Filter lost during sort");
            search->clear();
            orders[0]->trigger();
            if (list->currentRow() != 1 || list->item(2) != current || current->isHidden()) qFatal("Server order lost");
            key(Qt::Key_Space);
            list->setCurrentItem(current, QItemSelectionModel::NoUpdate);
            search->setText("Subject 2");
            search->clear();
            if (batch->isVisible() || !list->selectedItems().isEmpty()) qFatal("Filter retained a hidden check");
            key(Qt::Key_Home);
            preview(0);
            auto pane = window->findChild<QWidget *>("readerPane");
            auto reader = pane->findChild<QTextBrowser *>();
            auto details = pane->findChild<QLabel *>("readerDate")->parentWidget();
            QTest::mouseClick(details, Qt::LeftButton);
            auto panel = [&](const QString &name) {
                return pane->findChild<QWidget *>(name);
            };
            wait([&]{return panel("messageDetails") && panel("messageDetails")->isVisible();}, "inline details");
            panel("messageDetails")->findChild<QAction *>("mailDetailsHeaders")->trigger();
            wait([&]{return panel("messageHeaders") && panel("messageHeaders")->isVisible();}, "inline headers");
            reader->anchorClicked(QUrl("https://example.invalid/link"));
            wait([&]{return panel("messageLink") && panel("messageLink")->isVisible();}, "inline link");
            if (panel("messageLink")->findChild<QPlainTextEdit *>()->toPlainText() != "https://example.invalid/link")
                qFatal("Link preview changed the destination");
            QAction *files = nullptr;
            for (auto action : window->findChildren<QAction *>())
                if (action->text()=="Attachments") files = action;
            if (!files || !files->isEnabled() || !files->isVisible()) qFatal("Attachment action unavailable");
            QTest::keyClick(window, Qt::Key_A, Qt::ControlModifier | Qt::ShiftModifier);
            wait([&]{return panel("messageAttachments") && panel("messageAttachments")->isVisible();}, "inline files");
            if (QApplication::activeModalWidget() || !reader->isVisible() ||
                panel("messageAttachments")->findChild<QTreeWidget *>()->topLevelItem(0)->text(0)!="example.txt")
                qFatal("Attachment panel blocked reader");
            list->setFocus();
            key(Qt::Key_Down);
            if (panel("messageAttachments") && panel("messageAttachments")->isVisible()) qFatal("Stale attachments");
            preview(1);
            qInfo() << "PASS inline details, headers, links and attachments" << list->objectName();
            qInfo() << "PASS sort menu, keyboard preview, checks and filtering" << list->objectName();
            qInfo() << "PASS 120 arrows, Space, click and cached preview during blocked read" << list->objectName();
        };
        QAction *refresh = nullptr;
        for (auto action : toolbar->actions()) if (action->text()=="Refresh") refresh = action;
        if (!refresh || !refresh->isEnabled()) qFatal("Refresh unavailable");
        QFile(marker("hold")).open(QIODevice::WriteOnly);
        refresh->trigger();
        wait([]{return QFile::exists(marker("waiting"));}, "refresh started");
        QToolButton *settingsButton = nullptr;
        for (auto button : window->findChildren<QToolButton *>())
            if (button->isVisible() && button->text()=="Settings") settingsButton = button;
        if (!settingsButton) qFatal("Sidebar settings missing");
        settingsButton->installEventFilter(&watch);
        QTest::mouseClick(settingsButton, Qt::LeftButton);
        MailSettings *settings = nullptr;
        for (auto child : window->findChildren<QWidget *>())
            if ((settings = dynamic_cast<MailSettings *>(child))) break;
        if (!settings || !settings->isVisible()) qFatal("Settings blocked");
        settings->back->installEventFilter(&watch);
        QTest::keyClick(settings, Qt::Key_I, Qt::ControlModifier);
        auto accountForm = settings->findChild<QWidget *>("addAccountForm");
        if (!accountForm || !accountForm->isVisible() || QApplication::activeModalWidget())
            qFatal("Account form blocked during refresh");
        auto provider = accountForm->findChild<QComboBox *>();
        if (!provider || provider->count()!=3) qFatal("Missing providers");
        provider->setCurrentIndex(2);
        for (auto input : accountForm->findChildren<QLineEdit *>())
            if (!input->isVisible()) qFatal("Hidden manual account input");
        QTest::keyClick(provider, Qt::Key_Escape);
        if (accountForm->isVisible() || !settings->isVisible()) qFatal("Account form failed to close");

        QTest::mouseClick(settings->back, Qt::LeftButton);
        QTest::keyClick(window, Qt::Key_Comma, Qt::ControlModifier);
        if (!settings->isVisible()) qFatal("Settings shortcut blocked");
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
        QFile::remove(marker("waiting"));
        QFile::remove(marker("release"));
        refresh->trigger();
        wait([]{return QFile::exists(marker("waiting"));}, "picker refresh");
        QTest::mouseClick(nav, Qt::LeftButton);
        if (!nav->view()->isVisible()) qFatal("Account picker did not open");
        QTest::keyClick(nav->view(), Qt::Key_Down);
        QTest::keyClick(nav->view(), Qt::Key_Down);
        QPersistentModelIndex previous = unified->currentIndex();
        QPersistentModelIndex choice = nav->view()->currentIndex();
        QPersistentModelIndex folder = rail->currentIndex();
        QFile(marker("release")).open(QIODevice::WriteOnly);
        wait([&]{return !previous.isValid() && unified->count()==72;}, "picker refresh reply");
        if (!folder.isValid() || !choice.isValid() || !nav->view()->isVisible() ||
            choice.row()!=2 || nav->view()->currentIndex()!=choice)
            qFatal("Refresh interrupted account selection or rebuilt the sidebar");
        QTest::keyClick(nav->view(), Qt::Key_Return);
        wait([&]{return account->isVisible() && account->count()==36;}, "account");
        exercise(account);
        auto shell = window->findChild<QWidget *>("messageLoading");
        QFile(marker("fail-read")).open(QIODevice::WriteOnly);
        auto clickMessage = [&](int row) {
            auto item = account->item(row);
            account->scrollToItem(item);
            QTest::mouseClick(account->viewport(), Qt::LeftButton, Qt::NoModifier, account->visualItemRect(item).center());
        };
        // Keep the image lookup behind a barrier while the real native
        // action, data table and a newer cached message are exercised.
        QFile::remove(marker("image-release"));
        QFile::remove(marker("image-waiting"));
        QFile(marker("receipt")).open(QIODevice::WriteOnly);
        clickMessage(6);
        auto receiptPane = window->findChild<QWidget *>("readerPane");
        auto receipt = receiptPane->findChild<QTextBrowser *>();
        wait([&]{return receipt->toPlainText().contains("Subtotal") && QFile::exists(marker("image-waiting"));}, "receipt and delayed image");
        QPointer<QProcess> imageWorker = window->findChild<QProcess *>("messageImages");
        if (!imageWorker || imageWorker->state() != QProcess::Running) qFatal("Expected blocked image worker");
        auto document = dynamic_cast<PassiveDocument *>(receipt->document());
        if (!document || document->readerActions().size() != 1) qFatal("Lost native action or table identity");
        receipt->setFocus();
        window->resize(540, 460);
        wait([&]{ return receipt->isVisible() && !account->isVisible(); }, "compact receipt");
        if (receipt->horizontalScrollBar()->maximum() > 0 || receipt->viewport()->grab().isNull())
            qFatal("Narrow receipt clipped the action or table");
        QTest::keyClick(receipt, Qt::Key_Tab);
        if (receipt->textCursor().selectedText().simplified() != "Review order") qFatal("Keyboard missed the receipt action");
        QTest::keyClick(receipt, Qt::Key_Return);
        wait([&]{ auto link = receiptPane->findChild<QWidget *>("messageLink");
            return link && link->isVisible() && link->findChild<QPlainTextEdit *>()->toPlainText() == "https://example.invalid/review?a=1&b=2";
        }, "keyboard action confirmation");
        window->resize(1160, 740);
        wait([&]{ return account->isVisible(); }, "restored list beside receipt");
        account->setFocus();
        QFile::remove(marker("reading"));
        QFile::remove(marker("resume"));
        clickMessage(3);
        wait([]{ return QFile::exists(marker("reading")); }, "foreground read before replacement");
        clickMessage(1);
        preview(1);
        QFile(marker("image-release")).open(QIODevice::WriteOnly);
        wait([&]{ return !imageWorker; }, "retired image worker");
        if (receipt->toPlainText() != body(1)) qFatal("Old image reply replaced the current cached body");
        QFile(marker("resume")).open(QIODevice::WriteOnly);
        wait([&]{ return refresh->isEnabled(); }, "foreground replacement");
        preview(1);
        qInfo("PASS receipt table, keyboard action and stale image reply isolation");
        account->setFocus();
        window->resize(620, 520);
        auto pane = window->findChild<QWidget *>("readerPane");
        wait([&]{ return !pane->isVisible() && account->isVisible(); }, "compact list");
        for (QString tag : {"A","B"}) {
            QFile::remove(marker("started-"+tag));
            QFile::remove(marker("release-"+tag));
            QFile(marker("hold-"+tag)).open(QIODevice::WriteOnly);
        }
        PaintTimer compactTimer;
        auto snippet = shell->findChild<QLabel *>("loadingPreview");
        snippet->installEventFilter(&compactTimer);
        for (auto text : window->findChildren<QTextBrowser *>())
            QObject::connect(text, &QTextBrowser::textChanged, &compactTimer, [text] {
                if (text->toPlainText().startsWith("obsolete ")) qFatal("Stale body committed");
            });
        compactTimer.elapsed.start();
        clickMessage(2);
        wait([&]{ return compactTimer.first >= 0; }, "compact snippet paint");
        if (!snippet->isVisible() || !snippet->text().startsWith("Cached content") || !account->isVisible() ||
            shell->findChild<QLabel *>("loadingSubject")->text() != "Subject 2" ||
            shell->findChild<QLabel *>("loadingSender")->text() != "Test") qFatal("Missing compact envelope");
        qInfo() << "PASS first compact loading paint ms" << compactTimer.first;
        wait([]{return QFile::exists(marker("started-A"));}, "held compact A");
        QTest::keyClicks(search, "S");
        if (search->text() != "S") qFatal("Search blocked by read");
        QTest::keyClick(search, Qt::Key_Backspace);
        clickMessage(1);
        wait([]{return QFile::exists(marker("started-B"));}, "held compact B");
        if (shell->findChild<QLabel *>("loadingSubject")->text() != "Subject 1") qFatal("Stale compact shell");
        QElapsedTimer content;
        content.start();
        clickMessage(2);
        preview(2);
        for (auto text : window->findChildren<QTextBrowser *>())
            if (text->isVisible() && text->toPlainText() == body(2) && text->viewport()->grab().isNull())
                qFatal("Missing body paint");
        qInfo() << "PASS last A to captured body ms" << content.elapsed();
        auto backButton = window->findChild<QToolButton *>("backToMessages");
        wait([&]{ return backButton->isVisible() && !shell->isVisible(); }, "compact body adoption");
        backButton->click();
        wait([&]{ return account->isVisible(); }, "compact back");
        QFile(marker("release-B")).open(QIODevice::WriteOnly);
        QFile(marker("release-A")).open(QIODevice::WriteOnly);
        wait([&]{ return refresh->isEnabled(); }, "stale reads settled");
        if (!account->isVisible() || shell->isVisible()) qFatal("Back undone by stale read");
        clickMessage(5);
        wait([&]{ return !shell->isVisible() && (search->placeholderText().contains("Retry when connected") ||
                window->windowTitle().contains("Retry when connected")); }, "offline read feedback");
        if (!account->isEnabled()) qFatal("Failure disabled the mailbox");
        window->resize(1160, 740);
        wait([&]{return pane->isVisible();}, "restore wide reader");
        clickMessage(5);
        clickMessage(5);
        preview(5);
        wait([&]{return !shell->isVisible() && refresh->isEnabled();}, "repeated open did not settle");
        qInfo("PASS failed read leaves list active and repeated open restores the body");
        nav->setCurrentIndex(0);
        nav->activated(0);
        wait([&]{return unified->isVisible() && unified->count()==72;}, "return to unified");
        QFile(marker("exit-on-refresh")).open(QIODevice::WriteOnly);
        refresh->trigger();
        wait([&]{return search->placeholderText().contains("Mailbox worker exited with code 7") ||
                        window->windowTitle().contains("Mailbox worker exited with code 7");}, "worker exit");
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
        for (auto action : toolbar->actions()) if (action->text()=="Compose") action->trigger();
        Composer *editor = nullptr;
        wait([&]{
            for (auto widget : QApplication::topLevelWidgets())
                if (auto draft = dynamic_cast<Composer *>(widget); draft && draft->isVisible()) editor = draft;
            return editor && editor->isActiveWindow();
        }, "compose on live mailbox");
        QEvent quit(QEvent::Quit);
        QApplication::sendEvent(qApp, &quit);
        if (quit.isAccepted() || window->close() || !editor->isVisible()) qFatal("Quit discarded the editor");
        window->activateWindow();
        account->setFocus();
        wait([&]{return account->hasFocus();}, "focus mailbox while composing");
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
        QTest::keyClick(account, Qt::Key_Escape);
        // The Undo toast temporarily replaces Search in the toolbar.
        search->removeEventFilter(&watch);
        auto localPreview = [&] {
            wait([&]{
                for (auto reader : window->findChildren<QTextBrowser *>())
                    if (reader->isVisible() && reader->toPlainText()=="Local successor") return true;
                return false;
            }, "Maildir successor");
        };
        auto holdRead = [&] {
            QFile::remove(marker("held-local"));
            QFile::remove(marker("release-local"));
            account->setCurrentRow(5, QItemSelectionModel::NoUpdate);
            account->itemActivated(account->item(5));
            wait([]{return QFile::exists(marker("held-local"));}, "held Maildir read");
        };
        account->setCurrentRow(4, QItemSelectionModel::NoUpdate);
        account->itemActivated(account->item(4));
        localPreview();
        holdRead();
        QMenu *copy = nullptr;
        int checked = 0;
        for (auto action : batch->actions()) {
            if (!action->text().startsWith("Move to…") && !action->text().startsWith("Copy to…")) continue;
            auto menu = action->menu();
            menu->aboutToShow();
            if (!menu->actions().isEmpty()) qFatal("Stale reader exposes a destination");
            if (action->text().startsWith("Copy")) copy = menu;
            ++checked;
        }
        if (!copy || checked != 2) qFatal("Missing transfer actions");
        QTest::keyClick(account, Qt::Key_Space);
        copy->aboutToShow();
        if (copy->actions().size()!=1 || copy->actions().first()->text()!="Sent") qFatal("Missing checked destination");
        copy->actions().first()->trigger();
        QTest::keyClick(account, Qt::Key_Escape);
        QFile(marker("release-local")).open(QIODevice::WriteOnly);
        wait([]{return QFile::exists(marker("copied-local"));}, "queued Maildir copy");
        qInfo("PASS pending reader blocks wrong Move and Copy, checked Maildir copy drains after read");
        holdRead();
        QTest::keyClick(account, Qt::Key_Delete);
        QFile(marker("release-local")).open(QIODevice::WriteOnly);
        localPreview();
        qInfo("PASS Maildir Delete replaces delayed read with the surviving message");
        if (!account->item(5)->isHidden()) qFatal("Delete did not hide the targeted row");
        wait([&]{
            for (auto button : window->findChildren<QAbstractButton *>())
                if (button->isVisible() && button->accessibleName()=="Dismiss") {
                    QTest::mouseClick(button, Qt::LeftButton);
                    return true;
                }
            return false;
        }, "dismiss Undo");
        wait([&]{return QFile::exists(marker("deleted-local")) && account->count()==5;}, "live delete while composing");
        if (!search->isVisible() || !search->isEnabled()) qFatal("Undo did not restore Search");
        if (!editor->isVisible() || !editor->isEnabled()) qFatal("Mailbox action closed or disabled the draft");
        QTest::keyClick(editor, Qt::Key_Escape);
        if (editor->isVisible()) qFatal("Escape did not close the blank draft");
        qInfo("PASS live refresh, flag and Delete while composing, guarded close and quit, Escape");
        QCoreApplication::quit();
    });
}
Q_COREAPP_STARTUP_FUNCTION(drive)
}

int main(int argc, char **argv) {
    if (argc == 2 && QByteArray(argv[1]) == "--core") return fixture();
    if (argc != 2 || QByteArray(argv[1]) != "--smoke") return 1;
    QTemporaryDir home;
    if (!home.isValid()) return 1;
    for (auto key : {"HOME","XDG_DATA_HOME","XDG_CONFIG_HOME","XDG_CACHE_HOME","XDG_RUNTIME_DIR"})
        qputenv(key, home.path().toUtf8());
    qputenv("QT_QPA_PLATFORM","offscreen");
    argv[1] = nullptr;
    return runMailbox(1, argv);
}
