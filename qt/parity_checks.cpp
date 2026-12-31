// Focused offline synthetic Qt parity fixture. Compile/link only Qt6Widgets
// when explicitly admitted; include both pinned native/applications/bettermail/include
// and qt/include. Not part of the production/default CMake build.
#include "attachments.hpp"
#include "mail_selection.hpp"
#include "details.hpp"
#include "preference_sync.hpp"
#include <smallthingz/bettermail/desktop_layout.hpp>
#include <QElapsedTimer>
#include <QTemporaryDir>
#include <QtTest/QtTest>
#include <cstdio>

static bool waitFor(const std::function<bool()> &predicate) {
    QElapsedTimer timer;
    timer.start();
    while (!predicate() && timer.elapsed() < 5000) {
        QCoreApplication::processEvents(QEventLoop::AllEvents, 10);
        QThread::msleep(1);
    }
    return predicate();
}

static int refreshNavigationChecks() {
    const QJsonObject first{{"id",0},{"key","first"}};
    const QJsonObject second{{"id",1},{"key","second"}};
    QJsonObject before{{"owner",QJsonArray{"fixture","one"}},{"folder",0},
        {"folders",QJsonArray{QJsonObject{{"id",0},{"key","inbox"}}}},{"rows",QJsonArray{first,second}}};
    if (!MailSelection::mailboxPresentationAvailable(true,"refresh",before) ||
        MailSelection::mailboxPresentationAvailable(true,"refresh",QJsonObject{}) ||
        MailSelection::mailboxPresentationAvailable(true,"batch",before) ||
        MailSelection::mailboxPresentationAvailable(true,"read",before) ||
        !MailSelection::mailboxPresentationAvailable(false,"read",before)) return 97;
    auto after = before;
    auto movedFirst=first,movedSecond=second;
    movedFirst["id"]=1;movedSecond["id"]=0;
    after["rows"]=QJsonArray{movedSecond,movedFirst};
    auto otherOwner=after;otherOwner["owner"]=QJsonArray{"fixture","two"};
    auto otherFolder=after;otherFolder["folders"]=QJsonArray{QJsonObject{{"id",0},{"key","other"}}};
    if (!MailSelection::preserveVisibleSelection("refresh",false,false,before,after) ||
        !MailSelection::preserveVisibleSelection("warm",true,false,before,after) ||
        MailSelection::preserveVisibleSelection("refresh",false,true,before,after) ||
        MailSelection::preserveVisibleSelection("refresh",false,false,before,otherOwner) ||
        MailSelection::preserveVisibleSelection("refresh",false,false,before,otherFolder) ||
        MailSelection::preserveVisibleSelection("read",false,false,before,after)) return 97;
    // Preferences and printing are local. No additional transport command
    // may be admitted; old filter/selection/navigation policy stays exact.
    for (const auto &command : {QString("refresh"), QString("star"), QString("seen"), QString("batch")}) {
        const auto controls = MailSelection::captureLocalControls(command, before, 7);
        const auto local = [&](const QJsonObject &page, quint64 epoch = 7) {
            return MailSelection::localControlsAvailable(true, controls, command, page, epoch);
        };
        if (!controls || !local(before) || !local(after) || local(otherOwner) || local(otherFolder) ||
            local(after,8) || local(QJsonObject{}) ||
            MailSelection::localControlsAvailable(true,controls,"read",after,7)) return 99;
    }
    for (const auto &command : {QString("read"), QString("cache"), QString("connect"), QString("oauth"),
                               QString("folder"), QString("attachment"), QString("submit"), QString("older")}) {
        if (MailSelection::captureLocalControls(command,before,7) ||
            MailSelection::localControlsAvailable(true,std::nullopt,command,before,7) ||
            !MailSelection::localControlsAvailable(false,std::nullopt,command,before,7)) return 99;
    }
    auto noOwner=before; noOwner.remove("owner");
    auto noFolder=before; noFolder.remove("folders");
    auto duplicate=before; duplicate["folders"]=QJsonArray{
        QJsonObject{{"id",0},{"key","inbox"}}, QJsonObject{{"id",0},{"key","inbox"}}};
    if (MailSelection::captureLocalControls("refresh",noOwner,7) ||
        MailSelection::captureLocalControls("refresh",noFolder,7) ||
        MailSelection::captureLocalControls("refresh",duplicate,7)) return 99;
    std::puts("DESKTOP_LOCAL_CONTROLS_BUSY_SCOPE_PASS");
    const MailSelection::RefreshReadReceipt receipt{before,"first",7};
    const auto admit=[&](const QJsonObject &page,const MailSelection::Rows &rows,quint64 epoch=7,bool visible=true,bool busy=false) {
        return MailSelection::admitRefreshRead(receipt,page,rows,epoch,visible,busy);
    };
    if (admit(after,{movedFirst}) != std::optional<qint64>(1) ||
        admit(after,{first}) || admit(after,{movedSecond}) || admit(after,{movedFirst,movedSecond}) ||
        admit(after,{}) || admit(after,{movedFirst},8) || admit(after,{movedFirst},7,false) ||
        admit(after,{movedFirst},7,true,true) || admit(otherOwner,{movedFirst}) ||
        admit(otherFolder,{movedFirst})) return 97;
    auto online = before; online["signedIn"]="synthetic";
    auto reordered=after;reordered["signedIn"]="synthetic";
    movedFirst["star"]=true;
    reordered["rows"]=QJsonArray{movedSecond,movedFirst};
    const auto flag=MailSelection::captureRefreshFlag(online,{first,second},7,true);
    if (!flag || MailSelection::refreshFlagAction(*flag)!="star" ||
        MailSelection::admitRefreshFlag(*flag,reordered,{movedSecond,movedFirst},7,true,false)!=
            std::optional<QJsonArray>{QJsonArray{"second","first"}} ||
        MailSelection::admitRefreshFlag(*flag,reordered,{first,second},7,true,false) ||
        MailSelection::admitRefreshFlag(*flag,reordered,{movedFirst},7,true,false) ||
        MailSelection::admitRefreshFlag(*flag,reordered,{movedSecond,movedFirst},8,true,false) ||
        MailSelection::admitRefreshFlag(*flag,reordered,{movedSecond,movedFirst},7,false,false) ||
        MailSelection::admitRefreshFlag(*flag,reordered,{movedSecond,movedFirst},7,true,true) ||
        MailSelection::captureRefreshFlag(before,{first},7,true) ||
        MailSelection::captureRefreshFlag(online,{first,first},7,true)) return 98;
    auto cached=reordered;cached["cached"]=true;
    auto changed=reordered;changed["signedIn"]="different";
    auto changedOwner=reordered;changedOwner["owner"]=otherOwner["owner"];
    auto changedFolder=reordered;changedFolder["folders"]=otherFolder["folders"];
    if (MailSelection::admitRefreshFlag(*flag,cached,{movedSecond,movedFirst},7,true,false) ||
        MailSelection::admitRefreshFlag(*flag,changed,{movedSecond,movedFirst},7,true,false) ||
        MailSelection::admitRefreshFlag(*flag,changedOwner,{movedSecond,movedFirst},7,true,false) ||
        MailSelection::admitRefreshFlag(*flag,changedFolder,{movedSecond,movedFirst},7,true,false)) return 98;
    auto retired=flag;
    MailSelection::retireDepartedRefreshFlag(retired,{movedFirst});
    MailSelection::retireDepartedRefreshFlag(retired,{movedSecond,movedFirst});
    if (retired) return 98;
    const auto unstar=MailSelection::captureRefreshFlag(reordered,{movedFirst},7,true);
    const auto seen=MailSelection::captureRefreshFlag(online,{first},7,false);
    if (!unstar || MailSelection::refreshFlagAction(*unstar)!="unstar" ||
        !seen || MailSelection::refreshFlagAction(*seen)!="read") return 98;
    auto folderPage=online;
    folderPage["folders"]=QJsonArray{QJsonObject{{"id",0},{"key","inbox"}},
        QJsonObject{{"id",1},{"key","drafts"}}, QJsonObject{{"id",2},{"key","sent"}}};
    const auto folderChoice=MailSelection::captureRefreshFolder(folderPage,1,7);
    const auto latest=MailSelection::captureRefreshFolder(folderPage,2,7);
    auto folderReply=folderPage;
    folderReply["folders"]=QJsonArray{QJsonObject{{"id",0},{"key","inbox"}},
        QJsonObject{{"id",1},{"key","sent"}}, QJsonObject{{"id",2},{"key","drafts"}}};
    if (!folderChoice || !latest || MailSelection::captureRefreshFolder(folderPage,0,7) ||
        MailSelection::captureRefreshFolder(folderPage,99,7) ||
        MailSelection::admitRefreshFolder(*folderChoice,folderReply,7,true,false)!=std::optional<qint64>(2) ||
        MailSelection::admitRefreshFolder(*latest,folderReply,7,true,false)!=std::optional<qint64>(1) ||
        MailSelection::admitRefreshFolder(*folderChoice,folderReply,8,true,false) ||
        MailSelection::admitRefreshFolder(*folderChoice,folderReply,7,false,false) ||
        MailSelection::admitRefreshFolder(*folderChoice,folderReply,7,true,true)) return 96;
    auto malformed=folderReply;
    auto reject=[&] { return !MailSelection::admitRefreshFolder(*folderChoice,malformed,7,true,false); };
    malformed["folders"]=QJsonArray{QJsonObject{{"id",0},{"key","inbox"}},QJsonObject{{"id",1},{"key","sent"}}};
    if (!reject()) return 96;
    malformed["folders"]=QJsonArray{QJsonObject{{"id",0},{"key","inbox"}},QJsonObject{{"id",1},{"key","drafts"}},QJsonObject{{"id",2},{"key","drafts"}}};
    if (!reject() || MailSelection::captureRefreshFolder(malformed,1,7)) return 96;
    malformed["folders"]=QJsonArray{QJsonObject{{"id",0},{"key","inbox"}},QJsonObject{{"id",1},{"key","drafts"}},QJsonObject{{"id",1},{"key","sent"}}};
    if (!reject() || MailSelection::captureRefreshFolder(malformed,1,7)) return 96;
    malformed=folderReply;malformed["owner"]=otherOwner["owner"];
    if (!reject()) return 96;
    malformed=folderReply;malformed["signedIn"]="different";
    if (!reject()) return 96;
    malformed=folderReply;malformed["folder"]=1;
    if (!reject()) return 96;
    malformed=folderReply;malformed["folders"]=otherFolder["folders"];
    if (!reject()) return 96;
    std::puts("DESKTOP_DEFERRED_REFRESH_FOLDER_SCOPE_PASS");
    std::puts("DESKTOP_DEFERRED_REFRESH_FLAG_SCOPE_PASS");
    std::puts("DESKTOP_REFRESH_LOCAL_PRESENTATION_PASS");
    return 0;
}

static int refreshVisibilityChecks() {
    QWidget window;
    QWidget feed(&window);
    MailSelection::MessageList list(&feed);
    const QJsonObject first{{"id",0},{"key","first"}}, second{{"id",1},{"key","second"}};
    const QJsonObject page{{"rows",QJsonArray{first,second}}};
    const MailSelection::RefreshReadReceipt queued{page,"first",7};
    std::optional<MailSelection::RefreshReadReceipt> receipt;
    std::optional<MailSelection::RefreshFlagReceipt> flag;
    std::optional<MailSelection::RefreshFolderReceipt> folder;
    MailSelection::RefreshReadVisibility visibility(window,list,receipt,&flag,&folder);
    const auto actuallyVisible = [&] { return MailSelection::mailboxActuallyVisible(window,list); };
    QObject::connect(&list,&QListWidget::itemSelectionChanged,&list,[&] {
        MailSelection::retireDepartedRefreshRead(receipt,MailSelection::rows(list,page));
    });
    QObject::connect(&list,&QListWidget::currentItemChanged,&list,[&] {
        MailSelection::retireDepartedRefreshRead(receipt,MailSelection::rows(list,page));
    });
    auto *one=new QListWidgetItem("one",&list);
    auto *two=new QListWidgetItem("two",&list);
    one->setData(Qt::UserRole,0); one->setData(MailSelection::StableKeyRole,"first");
    two->setData(Qt::UserRole,1); two->setData(MailSelection::StableKeyRole,"second");
    window.show();
    QCoreApplication::processEvents();
    if (!actuallyVisible()) return 98;
    list.setCurrentItem(one);
    receipt=queued;
    flag=MailSelection::RefreshFlagReceipt{MailSelection::LocalControlScope{"refresh",{},{},{},{},7},
        QSet<QString>{"first"},true,true};
    folder=MailSelection::RefreshFolderReceipt{MailSelection::LocalControlScope{"refresh",{},{},{},{},7},"drafts"};
    feed.hide(); // compact reader hides its parent feed, not the stacked route
    if (actuallyVisible() || receipt || flag || folder) return 98;
    feed.show();
    if (!actuallyVisible() || receipt || flag || folder) return 98;
    receipt=queued;
    folder=MailSelection::RefreshFolderReceipt{MailSelection::LocalControlScope{"refresh",{},{},{},{},7},"drafts"};
    window.hide();
    if (actuallyVisible() || receipt || folder) return 98;
    window.show();
    if (!actuallyVisible() || receipt || folder) return 98;
    receipt=queued;
    list.setCurrentItem(two);
    list.setCurrentItem(one);
    if (receipt) return 98;
    receipt=queued;
    {
        const QSignalBlocker rebuilding(&list);
        list.clearSelection();
        list.setCurrentItem(one,QItemSelectionModel::SelectCurrent);
        // Internal model reconciliation must not retire a still-valid intent.
        if (!receipt) return 98;
    }
    // A filter can deselect under a blocker; its explicit retirement
    // must still discard the intent, even if the row later reappears.
    {
        const QSignalBlocker applyingFilter(&list);
        one->setSelected(false);
        one->setHidden(true);
    }
    MailSelection::retireDepartedRefreshRead(receipt,MailSelection::rows(list,page));
    one->setHidden(false);
    list.setCurrentItem(one);
    if (receipt) return 98;
    std::puts("DESKTOP_REFRESH_VISIBILITY_RETIREMENT_PASS");
    return 0;
}

static int refreshFolderWidgetChecks() {
    QWidget window;
    auto *layout=new QVBoxLayout(&window);
    QComboBox folders;
    QListView rail;
    for (int i=0;i<3;++i) folders.addItem(QStringLiteral("Folder %1").arg(i),i);
    rail.setModel(folders.model());
    layout->addWidget(&folders);
    layout->addWidget(&rail);
    window.resize(240,240);
    const QJsonObject page{{"owner",QJsonArray{"synthetic","one"}},{"folder",0},
        {"folders",QJsonArray{QJsonObject{{"id",0},{"key","inbox"}},
            QJsonObject{{"id",1},{"key","drafts"}},QJsonObject{{"id",2},{"key","sent"}}}},
        {"rows",QJsonArray{}}};
    std::optional<MailSelection::RefreshFolderReceipt> queued;
    int restoreNotices=0, explicitActivations=0;
    QObject::connect(rail.selectionModel(),&QItemSelectionModel::currentChanged,&rail,
        [&](const QModelIndex &current,const QModelIndex &previous) {
            if (current.row()==0 && previous.isValid() && previous.row()!=0) ++restoreNotices;
        });
    auto select=[&](int row) {
        ++explicitActivations;
        MailSelection::restoreFolderSelection(folders,rail,0);
        if (row==0) queued.reset();
        else queued=MailSelection::captureRefreshFolder(page,folders.itemData(row).toLongLong(),7);
    };
    QObject::connect(&rail,&QListView::clicked,&rail,[&](const QModelIndex &index){select(index.row());});
    QObject::connect(&rail,&QListView::activated,&rail,[&](const QModelIndex &index){select(index.row());});
    QObject::connect(&folders,&QComboBox::activated,&folders,select);
    window.show();rail.setFocus();
    MailSelection::restoreFolderSelection(folders,rail,0);
    QCoreApplication::processEvents();
    auto truthful=[&] {
        const auto selected=rail.selectionModel()->selectedIndexes();
        return folders.currentIndex()==0 && rail.currentIndex().row()==0 && selected.size()==1 && selected.first().row()==0;
    };
    // Explicit mouse activation restores both current selection and view repaint notification.
    QTest::mouseClick(rail.viewport(),Qt::LeftButton,Qt::NoModifier,rail.visualRect(folders.model()->index(2,0)).center());
    if (!queued || queued->key!="sent" || !truthful() || restoreNotices<1 || explicitActivations<1) return 96;
    const int beforeKey=explicitActivations, beforeRestore=restoreNotices;
    QTest::keyClick(&rail,Qt::Key_Down);
    if (explicitActivations!=beforeKey || rail.currentIndex().row()!=1) return 96;
    QTest::keyClick(&rail,Qt::Key_Return);
    if (!queued || queued->key!="drafts" || !truthful() || restoreNotices<=beforeRestore || explicitActivations<=beforeKey) return 96;
    // Click actual current folder to cancel, with no false selected target.
    QTest::mouseClick(rail.viewport(),Qt::LeftButton,Qt::NoModifier,rail.visualRect(folders.model()->index(0,0)).center());
    if (queued || !truthful()) return 96;
    std::puts("DESKTOP_DEFERRED_REFRESH_FOLDER_WIDGET_PASS");
    return 0;
}

static int failedBatchRanges() {
    QListWidget list;
    list.setSelectionMode(QAbstractItemView::ExtendedSelection);
    QJsonArray rows, keys;
    for (int i = 0; i < 512; ++i) {
        const auto key = QString("imap:8:%1").arg(i + 1);
        rows.append(QJsonObject{{"id", i}, {"key", key}});
        if (i % 5) keys.append(key);
        auto *item = new QListWidgetItem(key, &list);
        item->setData(Qt::UserRole, i);
        item->setData(MailSelection::StableKeyRole, key);
    }
    const QJsonObject page{{"rows", rows}, {"owner", QJsonArray{"fixture", "one"}},
        {"folder", 0}, {"folders", QJsonArray{QJsonObject{{"id", 0}, {"key", "INBOX"}}}}};
    list.item(12)->setHidden(true);
    list.item(23)->setData(MailSelection::StableKeyRole, "stale");
    list.setCurrentRow(0, QItemSelectionModel::NoUpdate);
    QSignalSpy changes(list.selectionModel(), &QItemSelectionModel::selectionChanged);
    MailSelection::restoreFailedBatch(list, page, page, keys, 7, 7);
    if (changes.count() != 1 || list.currentRow() != 0) return 19;
    for (int i = 0; i < list.count(); ++i)
        if (list.item(i)->isSelected() != (i % 5 != 0 && i != 12 && i != 23)) return 19;
    MailSelection::restoreFailedBatch(list, page, page, keys, 7, 8);
    if (!list.selectedItems().isEmpty()) return 19;
    std::puts("FAILED_BATCH_RANGES PASS");
    return 0;
}

int main(int argc, char **argv) {
    const bool refreshOnly = argc == 2 && QByteArray(argv[1]) == "--refresh-navigation-only";
    if (const int rc = refreshNavigationChecks()) return rc;
    // Fixture has no permission to inspect or mutate the real app cache.
    QTemporaryDir directory;
    if (!directory.isValid()) return 1;
    qputenv("HOME", directory.path().toUtf8());
    qputenv("XDG_CACHE_HOME", directory.filePath("cache").toUtf8());
    qputenv("XDG_CONFIG_HOME", directory.filePath("config").toUtf8());
    qputenv("XDG_CONFIG_DIRS", directory.filePath("system-config").toUtf8());
    qputenv("XDG_CURRENT_DESKTOP", "synthetic");
    qputenv("QT_QPA_PLATFORMTHEME", "");
    qputenv("QT_QPA_PLATFORM", "offscreen");
    QApplication app(argc, argv);
    if (const int rc = refreshVisibilityChecks()) return rc;
    if (const int rc = refreshFolderWidgetChecks()) return rc;
    if (const int rc = failedBatchRanges()) return rc;
    if (refreshOnly) return 0;
    app.setOrganizationName("SmallThingz");
    app.setApplicationName("BetterMail");
    smallthingz::DesktopUi desktopUi(app);
    const auto cache = QStandardPaths::writableLocation(QStandardPaths::CacheLocation);
    if (!cache.startsWith(directory.path() + '/') || !QDir().mkpath(cache)) return 2;
    auto write = [](const QString &path, const QByteArray &bytes) {
        QFile f(path);
        return f.open(QIODevice::WriteOnly) && f.write(bytes) == bytes.size();
    };

    QWidget pane;
    QVBoxLayout readerLayout(&pane);
    MessageDetails details(readerLayout);
    readerLayout.addWidget(&details);
    pane.resize(680, 420);
    pane.show();
    auto state = QJsonObject{
        {"rows", QJsonArray{QJsonObject{{"subject","Fixture"},{"sender","Sender"},{"date",0}}}},
        {"selected",0},
        {"headers",QJsonObject{{"cc",QJsonArray{QJsonObject{{"name","Casey"},{"address","casey@example.org"}}}}}}
    };
    details.bind(state, "me@example.org");
    if (!details.accessibleName().contains("Cc Casey") || details.accessibleName().contains("To Casey")) return 3;
    auto headers = state.value("headers").toObject();
    headers["to"] = QJsonArray{QJsonObject{{"name","Me"},{"address","me@example.org"}}};
    state["headers"] = headers;
    details.bind(state, "me@example.org");
    if (!details.accessibleName().contains("To me · Cc Casey")) return 4;
    std::puts("COMPACT_RECIPIENT_ROLES PASS");

    state["original"] = QJsonObject{{"id",17},{"name","message.eml"},{"size",88}};
    details.bind(state, "me@example.org");
    QString composed;
    QJsonValue requested;
    details.onCompose = [&](QString address) { composed = address; };
    details.onHeaders = [&](QJsonValue id) { requested = id; };
    auto expand = [&] {
        details.click();
        QCoreApplication::processEvents();
        return readerLayout.itemAt(1)->widget();
    };
    auto panel = expand();
    if (panel->isWindow() || QApplication::activeModalWidget()) return 21;
    auto table = panel->findChild<QTableWidget *>();
    auto copy = panel->findChild<QAction *>("mailDetailsCopy");
    auto identity = panel->findChild<QAction *>("mailDetailsCopyIdentity");
    auto compose = panel->findChild<QAction *>("mailDetailsCompose");
    if (!table || !copy || !identity || !compose) return 21;
    int recipient = -1;
    for (int i = 0; i < table->rowCount(); ++i)
        if (table->item(i,1)->data(Qt::UserRole).toString() == "casey@example.org") recipient = i;
    if (recipient < 0) return 21;
    table->selectRow(recipient);
    if (!copy->isEnabled() || !identity->isEnabled() || !compose->isEnabled()) return 21;
    copy->trigger();
    if (QApplication::clipboard()->text() != "casey@example.org") return 21;
    identity->trigger();
    if (QApplication::clipboard()->text() != "Casey <casey@example.org>") return 21;
    compose->trigger();
    if (details.hasPanel() || composed != "casey@example.org") return 21;
    auto headersButton = expand()->findChild<QAction *>("mailDetailsHeaders");
    if (!headersButton || !headersButton->isVisible()) return 22;
    headersButton->trigger();
    if (requested != QJsonValue(17)) return 22;
    requested = QJsonValue();
    headersButton = expand()->findChild<QAction *>("mailDetailsHeaders");
    auto newerMessage = state;
    newerMessage["original"] = QJsonObject{{"id",18}};
    details.bind(newerMessage, "me@example.org");
    headersButton->trigger();
    if (!requested.isNull() || details.hasPanel()) return 23;
    details.bind(state, "me@example.org");
    const auto priorViewEpoch = details.viewEpoch();
    headersButton = expand()->findChild<QAction *>("mailDetailsHeaders");
    details.retireView();
    headersButton->trigger();
    if (!requested.isNull() || details.hasPanel() || details.viewEpoch() != priorViewEpoch + 1) return 23;
    std::puts("DETAILS_PARTICIPANT_ACTIONS PASS");

    const MailDetails::HeaderReceipt receipt{QJsonValue(17), state, 5, 2};
    const QJsonObject headerResult{{"id",17},{"headers",QJsonArray{
        QJsonObject{{"name","X-Trace"},{"value","one"}},
        QJsonObject{{"name","X-Trace"},{"value","two folded"}},
        QJsonObject{{"name","Subject"},{"value","<b>literal</b>"}}}}};
    if (!MailDetails::admitsHeaders(receipt,state,5,2,true) ||
        MailDetails::admitsHeaders(receipt,state,6,2,true) ||
        MailDetails::admitsHeaders(receipt,state,5,2,false) ||
        MailDetails::admitsHeaders(receipt,state,5,3,true)) return 24;
    auto replaced = state;
    replaced["original"] = QJsonObject{{"id",18}};
    if (MailDetails::admitsHeaders(receipt,replaced,5,2,true) ||
        MailDetails::headerText(headerResult,QJsonValue(18))) return 24;
    const auto headerText = MailDetails::headerText(headerResult,receipt.id);
    if (!headerText || *headerText != "X-Trace: one\n\nX-Trace: two folded\n\nSubject: <b>literal</b>") return 25;
    auto malformed = headerResult;
    malformed["headers"] = QJsonArray{QJsonObject{{"name","Bad\nName"},{"value","x"}}};
    if (MailDetails::headerText(malformed,receipt.id)) return 25;
    details.showText(*headerText);
    QCoreApplication::processEvents();
    auto *headerDialog = readerLayout.itemAt(1)->widget();
    auto *headerView = headerDialog ? headerDialog->findChild<QPlainTextEdit *>() : nullptr;
    if (!headerView || !headerView->isReadOnly() || headerView->toPlainText() != *headerText) return 26;
    details.closePanel();
    QCoreApplication::processEvents();
    details.hide();
    std::puts("DETAILS_HEADERS_FENCE PASS");

    // Same selected ID/page is insufficient if compact Back or a different
    // navigation page hides the reader. Reopening also retires the prior view epoch.
    QStackedWidget pages;
    auto *mailbox = new QWidget;
    auto *readerPane = new QWidget(mailbox);
    auto *mailLayout = new QVBoxLayout(mailbox);
    mailLayout->addWidget(readerPane);
    auto *otherPage = new QWidget;
    pages.addWidget(mailbox);
    pages.addWidget(otherPage);
    pages.resize(320, 180);
    pages.show();
    QCoreApplication::processEvents();
    if (!MailDetails::admitsHeaders(receipt,state,5,2,MailDetails::readerVisible(pages,*mailbox,*readerPane))) return 27;
    const MailAttachments::Receipt compactPart{state, 5, 2};
    const auto compactPartCurrent = [&](quint64 viewEpoch) {
        return MailAttachments::admitsView(compactPart, state, 5, viewEpoch,
            MailDetails::readerVisible(pages,*mailbox,*readerPane));
    };
    if (!compactPartCurrent(2)) return 33;
    readerPane->hide(); // Compact Back leaves the selected message ID unchanged.
    if (MailDetails::admitsHeaders(receipt,state,5,2,MailDetails::readerVisible(pages,*mailbox,*readerPane))) return 27;
    if (compactPartCurrent(2) || !MailAttachments::sameMailbox(compactPart,state,5)) return 33;
    readerPane->show();
    if (MailDetails::admitsHeaders(receipt,state,5,3,MailDetails::readerVisible(pages,*mailbox,*readerPane))) return 27;
    if (compactPartCurrent(3)) return 33;
    pages.setCurrentWidget(otherPage);
    if (MailDetails::admitsHeaders(receipt,state,5,2,MailDetails::readerVisible(pages,*mailbox,*readerPane))) return 27;
    pages.setCurrentWidget(mailbox);
    readerPane->show();
    details.watchReaderWindow(&pages);
    const auto windowEpoch = details.viewEpoch();
    const MailDetails::HeaderReceipt windowReceipt{QJsonValue(17), state, 5, windowEpoch};
    const MailAttachments::Receipt windowPart{state, 5, windowEpoch};
    const auto windowPartCurrent = [&] {
        return MailAttachments::admitsView(windowPart, state, 5, details.viewEpoch(),
            MailDetails::readerVisible(pages,*mailbox,*readerPane));
    };
    if (!windowPartCurrent()) return 33;
    if (!MailDetails::admitsHeaders(windowReceipt,state,5,details.viewEpoch(),
        MailDetails::readerVisible(pages,*mailbox,*readerPane))) return 27;
    pages.setWindowState(Qt::WindowMinimized);
    QCoreApplication::processEvents();
    if (!pages.isMinimized() || details.viewEpoch() != windowEpoch + 1 ||
        MailDetails::admitsHeaders(windowReceipt,state,5,details.viewEpoch(),
            MailDetails::readerVisible(pages,*mailbox,*readerPane))) return 27;
    if (windowPartCurrent() || !MailAttachments::sameMailbox(windowPart,state,5)) return 33;
    pages.setWindowState(Qt::WindowMinimized);
    QCoreApplication::processEvents();
    if (details.viewEpoch() != windowEpoch + 1) return 27;
    pages.setWindowState(Qt::WindowNoState);
    pages.show();
    QCoreApplication::processEvents();
    if (!MailDetails::readerVisible(pages,*mailbox,*readerPane) || details.viewEpoch() != windowEpoch + 1 ||
        MailDetails::admitsHeaders(windowReceipt,state,5,details.viewEpoch(),true)) return 27;
    if (windowPartCurrent() || !MailAttachments::sameMailbox(windowPart,state,5)) return 33;
    details.watchReaderWindow(nullptr);
    pages.hide();
    std::puts("DETAILS_HIDDEN_READER_FENCE PASS");
    std::puts("DETAILS_MINIMIZE_RESTORE_FENCE PASS");

    // The actual admitted sender address remains actionable even when older
    // cached metadata lacks structured From headers.
    auto fallbackState = state;
    fallbackState["headers"] = QJsonObject{};
    fallbackState["rows"] = QJsonArray{QJsonObject{{"sender","Fallback"},{"address","fallback@example.org"}}};
    details.bind(fallbackState, "me@example.org");
    composed.clear();
    panel = expand();
    compose = panel->findChild<QAction *>("mailDetailsCompose");
    if (!compose || !compose->isEnabled()) return 28;
    compose->trigger();
    if (composed != "fallback@example.org") return 28;
    details.hide();
    std::puts("DETAILS_FALLBACK_PARTICIPANT PASS");

    MailSelection::MessageList list;
    list.setSelectionMode(QAbstractItemView::ExtendedSelection);
    const QJsonObject firstMessage{{"id",0},{"key","first"},{"star",true},{"read",true}};
    const QJsonObject secondMessage{{"id",1},{"key","second"},{"star",false},{"read",false}};
    QJsonObject page{{"owner",QJsonArray{"fixture","one"}},{"folder",0},
        {"folders",QJsonArray{QJsonObject{{"id",0},{"key","inbox"}}}},
        {"rows",QJsonArray{firstMessage,secondMessage}},{"selected",0}};
    auto addMessage = [&](const QJsonObject &row) {
        auto item = new QListWidgetItem(row.value("key").toString(), &list);
        item->setData(Qt::UserRole, row.value("id").toInteger());
        item->setData(MailSelection::StableKeyRole, row.value("key").toString());
        return item;
    };
    auto *firstItem = addMessage(firstMessage);
    auto *secondItem = addMessage(secondMessage);
    firstItem->setSelected(true);
    if (!MailSelection::matchesReader(MailSelection::rows(list,page), firstMessage)) return 13;
    secondItem->setSelected(true);
    const auto selected = MailSelection::rows(list,page);
    const auto keys = MailSelection::keys(selected);
    if (keys != QJsonArray{"first","second"} || MailSelection::matchesReader(selected, firstMessage) ||
        MailSelection::allFlagged(selected,"star") || MailSelection::allFlagged(selected,"read")) return 14;
    if (!MailSelection::admitBatch(page,page,keys,selected,true,1,1) ||
        MailSelection::admitBatch(page,page,keys,selected,false,1,1) ||
        MailSelection::admitBatch(page,page,keys,selected,true,1,2)) return 15;
    auto wrongPage = page;
    wrongPage["owner"] = QJsonArray{"fixture","two"};
    if (MailSelection::sameScope(page,wrongPage) || MailSelection::admitBatch(page,wrongPage,keys,selected,true,1,1)) return 16;
    wrongPage = page;
    wrongPage["folders"] = QJsonArray{QJsonObject{{"id",0},{"key","other"}}};
    if (MailSelection::sameScope(page,wrongPage) || MailSelection::admitBatch(page,wrongPage,keys,selected,true,1,1)) return 17;
    secondItem->setHidden(true);
    if (MailSelection::keys(MailSelection::rows(list,page)) != QJsonArray{"first"} ||
        MailSelection::admitBatch(page,page,keys,MailSelection::rows(list,page),true,1,1)) return 18;
    // Simulate failure while the old reader stays open: selected batch keys,
    // not the old reader, survive. A hidden/stale row or route change never returns.
    secondItem->setHidden(false);
    list.clearSelection();
    firstItem->setSelected(true);
    MailSelection::restoreFailedBatch(list,page,page,keys,1,1);
    if (MailSelection::keys(MailSelection::rows(list,page)) != keys) return 19;
    secondItem->setHidden(true);
    MailSelection::restoreFailedBatch(list,page,page,keys,1,1);
    if (MailSelection::keys(MailSelection::rows(list,page)) != QJsonArray{"first"}) return 19;
    secondItem->setHidden(false);
    secondItem->setData(MailSelection::StableKeyRole, "stale");
    MailSelection::restoreFailedBatch(list,page,page,keys,1,1);
    if (MailSelection::keys(MailSelection::rows(list,page)) != QJsonArray{"first"}) return 19;
    MailSelection::restoreFailedBatch(list,page,page,keys,1,2);
    if (!MailSelection::rows(list,page).isEmpty()) return 19;
    MailSelection::restoreFailedBatch(list,page,wrongPage,keys,1,1);
    if (!MailSelection::rows(list,page).isEmpty()) return 19;
    secondItem->setSelected(true);
    if (!MailSelection::rows(list,page).isEmpty()) return 19;
    std::puts("BATCH_SELECTION_FENCE PASS");
    std::puts("BATCH_FAILURE_SELECTION PASS");

    // Exercise the production reconcile helper against the real QListWidget,
    // including an actual scrollbar anchor and stable current/selected item.
    {
    MailSelection::MessageList retainedRows;
    retainedRows.setSelectionMode(QAbstractItemView::ExtendedSelection);
    retainedRows.setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    retainedRows.setUniformItemSizes(true);
    retainedRows.resize(280, 160);
    QJsonArray syntheticRows;
    for (int i = 0; i < 80; ++i) syntheticRows.append(QJsonObject{
        {"id", i},{"key",QString("row-%1").arg(i)},{"subject",QString("Row %1").arg(i)},{"read",false}});
    auto oldPage = page;
    oldPage["rows"] = syntheticRows;
    auto setRow = [&](QListWidgetItem *item, const QJsonObject &row, bool changed) {
        if (changed) {
            item->setText(row.value("subject").toString());
            item->setData(Qt::UserRole, row.value("id").toInteger());
            item->setData(MailSelection::StableKeyRole, row.value("key").toString());
            item->setData(MailListPresentation::ReadRole, row.value("read").toBool());
            item->setData(Qt::AccessibleTextRole, item->text());
            item->setHidden(!item->text().contains("Row"));
        }
    };
    MailSelection::reconcileRows(retainedRows, {}, syntheticRows, false, setRow);
    retainedRows.show();
    QCoreApplication::processEvents();
    auto *anchor = retainedRows.item(42);
    auto *other = retainedRows.item(43);
    retainedRows.setCurrentItem(anchor);
    retainedRows.scrollToItem(anchor,QAbstractItemView::PositionAtCenter);
    QCoreApplication::processEvents();
    const int offset = retainedRows.verticalScrollBar()->value();
    if (offset <= 0) return 35;
    auto changedRows = syntheticRows;
    auto changedRow = changedRows.at(42).toObject();
    changedRow["read"] = true;
    changedRows.replace(42, changedRow);
    auto newPage = oldPage;
    newPage["rows"] = changedRows;
    if (!MailSelection::canReuseRows(retainedRows, oldPage, newPage)) return 35;
    int updated = 0;
    const bool flagsChangedTopology = MailSelection::reconcileRows(retainedRows, syntheticRows, changedRows, true,
        [&](QListWidgetItem *item, const QJsonObject &row, bool changed) {
            updated += changed;
            setRow(item,row,changed);
            if (row.value("id").toInt()==42) retainedRows.setCurrentItem(item);
        });
    retainedRows.verticalScrollBar()->setValue(offset);
    QCoreApplication::processEvents();
    if (flagsChangedTopology || updated!=1 || retainedRows.item(42)!=anchor || retainedRows.item(43)!=other ||
        retainedRows.currentItem()!=anchor || !anchor->isSelected() ||
        !anchor->data(MailListPresentation::ReadRole).toBool() ||
        anchor->data(Qt::AccessibleTextRole).toString()!="Row 42" ||
        retainedRows.verticalScrollBar()->value()!=offset) return 35;
    auto reordering = newPage;
    auto reordered = changedRows;
    const auto first = reordered.at(0), second = reordered.at(1);
    reordered.replace(0,second); reordered.replace(1,first);
    reordering["rows"] = reordered;
    if (MailSelection::canReuseRows(retainedRows,newPage,reordering)) return 35;
    auto changedOwner = newPage;
    changedOwner["owner"] = QJsonArray{"fixture","different"};
    if (MailSelection::canReuseRows(retainedRows,newPage,changedOwner)) return 35;
    // A changed subject above the viewport exits the active filter. Force
    // only this topology-change layout, and retain the actual visible row
    // plus its pixel offset, not the now-wrong numerical scrollbar value.
    auto visible = MailSelection::captureScrollAnchor(retainedRows);
    if (visible.row <= 1 || visible.key.isEmpty()) return 35;
    auto filteredRows = changedRows;
    auto excluded = filteredRows.at(1).toObject();
    excluded["subject"] = "Excluded";
    filteredRows.replace(1,excluded);
    auto filteredPage = newPage;
    filteredPage["rows"] = filteredRows;
    if (!MailSelection::canReuseRows(retainedRows,newPage,filteredPage)) return 35;
    const int previousOffset=retainedRows.verticalScrollBar()->value();
    const bool filteredTopology = MailSelection::reconcileRows(retainedRows,changedRows,filteredRows,true,
        [&](QListWidgetItem *item,const QJsonObject &row,bool changed) {
            setRow(item,row,changed);
            if (row.value("id").toInt()==42) retainedRows.setCurrentItem(item);
        });
    static_cast<QAbstractItemView &>(retainedRows).doItemsLayout();
    MailSelection::restoreScrollAnchor(retainedRows,visible,previousOffset);
    QCoreApplication::processEvents();
    const auto afterFilter=MailSelection::captureScrollAnchor(retainedRows);
    if (!filteredTopology || !retainedRows.item(1)->isHidden() ||
        retainedRows.item(42)!=anchor || !anchor->isSelected() ||
        afterFilter.key!=visible.key || afterFilter.top!=visible.top ||
        retainedRows.verticalScrollBar()->value()>=previousOffset) return 35;
    auto duplicateRows=filteredRows;
    auto duplicate=duplicateRows.at(43).toObject();
    duplicate["key"]=duplicateRows.at(42).toObject().value("key");
    duplicateRows.replace(43,duplicate);
    auto duplicatePage=filteredPage;
    duplicatePage["rows"]=duplicateRows;
    other->setData(MailSelection::StableKeyRole,duplicate.value("key").toString());
    if (MailSelection::canReuseRows(retainedRows,duplicatePage,duplicatePage)) return 35;
    other->setData(MailSelection::StableKeyRole,"row-43");
    anchor->setData(Qt::UserRole,QVariant{});
    if (MailSelection::canReuseRows(retainedRows,filteredPage,filteredPage)) return 35;
    retainedRows.hide();
    std::puts("MESSAGE_LIST_IDENTITY_REUSE PASS");
    }

    // Native event path: releasing Ctrl before mouse-up remains a selection
    // gesture, not an open. A following unmodified click opens normally.
    MailSelection::MessageList gestures;
    gestures.setSelectionMode(QAbstractItemView::ExtendedSelection);
    auto *one = new QListWidgetItem("One", &gestures);
    auto *two = new QListWidgetItem("Two", &gestures);
    auto *three = new QListWidgetItem("Three", &gestures);
    gestures.resize(280, 180);
    gestures.show();
    QCoreApplication::processEvents();
    int selectionClicks = 0, ordinaryClicks = 0;
    QObject::connect(&gestures, &QListWidget::itemClicked, &gestures, [&](QListWidgetItem *) {
        if (gestures.selectionGesture()) ++selectionClicks;
        else ++ordinaryClicks;
    });
    auto click = [&](QListWidgetItem *item, Qt::KeyboardModifiers down, Qt::KeyboardModifiers up) {
        const auto point = gestures.visualItemRect(item).center();
        auto *window = gestures.windowHandle();
        if (!window || !gestures.visualItemRect(item).isValid() || gestures.itemAt(point) != item)
            qFatal("invalid synthetic gesture geometry");
        const QPoint pos = window->mapFromGlobal(gestures.viewport()->mapToGlobal(point));
        if (!QRect(QPoint(), window->size()).contains(pos)) qFatal("gesture point outside private window");
        // Canonical private QPA event delivery updates Qt's native modifier
        // state. Manually sending QMouseEvent leaves that state unchanged,
        // causing Shift range selection to fail even in a plain QListWidget.
        QTest::mousePress(window, Qt::LeftButton, down, pos);
        QTest::mouseRelease(window, Qt::LeftButton, up, pos);
    };
    gestures.setCurrentItem(one, QItemSelectionModel::NoUpdate);
    click(two, Qt::ControlModifier, Qt::NoModifier);
    if (one->isSelected() || !two->isSelected() || three->isSelected()) return 20;
    gestures.checking = true;
    click(one, Qt::NoModifier, Qt::NoModifier);
    if (gestures.currentItem() != one || one->isSelected() || !two->isSelected() || three->isSelected()) return 20;
    gestures.onToggleCheck = [](QListWidgetItem *item) { item->setSelected(!item->isSelected()); };
    QTest::keyClick(&gestures, Qt::Key_Space);
    if (!one->isSelected() || !two->isSelected()) return 20;
    QTest::keyClick(&gestures, Qt::Key_Space);
    if (one->isSelected() || !two->isSelected()) return 20;
    QList<QListWidgetItem *> previews;
    gestures.onPreview = [&](auto *item) { previews.append(item); };
    QTest::keyClick(&gestures, Qt::Key_Down);
    QTest::keyClick(&gestures, Qt::Key_Down);
    if (!gestures.previewPending() || gestures.currentItem() != three || !previews.isEmpty() || gestures.selectedItems() != QList{two}) return 20;
    QTest::keyClick(&gestures, Qt::Key_Space);
    if (!three->isSelected() || !two->isSelected()) return 20;
    QTest::qWait(160);
    if (gestures.previewPending() || previews != QList{three}) return 20;
    QTest::keyClick(&gestures, Qt::Key_Home);
    click(one, Qt::NoModifier, Qt::NoModifier);
    QTest::qWait(160);
    if (gestures.previewPending() || previews != QList{three}) return 20;
    click(three, Qt::ShiftModifier, Qt::ShiftModifier);
    if (!one->isSelected() || !two->isSelected() || !three->isSelected()) return 20;
    if (selectionClicks != 2 || ordinaryClicks != 2 || gestures.selectionGesture()) return 20;
    QTest::keyClick(&gestures, Qt::Key_Escape);
    if (!gestures.selectedItems().isEmpty()) return 20;
    gestures.checking = false;
    QTest::keyClick(&gestures, Qt::Key_Home);
    if (gestures.currentItem() != one || !gestures.selectedItems().isEmpty()) return 20;
    const QJsonObject targetPage{{"rows", QJsonArray{QJsonObject{{"key","a"},{"id",0}}, QJsonObject{{"key","b"},{"id",1}}}}};
    one->setData(Qt::UserRole, 0); one->setData(MailSelection::StableKeyRole,"a");
    two->setData(Qt::UserRole, 1); two->setData(MailSelection::StableKeyRole,"b");
    auto targets = [&] { return MailSelection::keys(MailSelection::rows(gestures,targetPage)); };
    if (targets() != QJsonArray{"a"}) return 20;
    two->setSelected(true);
    if (targets() != QJsonArray{"b"} || MailSelection::keys(MailSelection::rowForItem(gestures,targetPage,one)) != QJsonArray{"a"}) return 20;
    two->setData(MailSelection::StableKeyRole,"stale");
    if (!targets().isEmpty()) return 20;
    gestures.clearSelection();
    gestures.setCurrentRow(-1);
    if (!targets().isEmpty()) return 20;
    gestures.hide();
    std::puts("BATCH_SELECTION_GESTURE PASS");

    QDir output(directory.path());
    if (!write(output.filePath("file.txt"), "original")) return 5;
    const auto first = MailAttachments::saveUnique(output, "../../file.txt", "saved");
    const auto second = MailAttachments::saveUnique(output, "file.txt", "next");
    QFile original(output.filePath("file.txt"));
    if (first != output.filePath("file (1).txt") || second != output.filePath("file (2).txt") ||
        !original.open(QIODevice::ReadOnly) || original.readAll() != "original") return 6;
    if (MailAttachments::safeName("..") != "attachment.bin" ||
        MailAttachments::safeName("..\\path\\item.txt") != "item.txt") return 7;
    const auto launcher = MailAttachments::saveUnique(output, "fixture.desktop", "[Desktop Entry]");
    if (launcher.isEmpty() || MailAttachments::canOpen(launcher)) return 8;
    for (const auto &name : {"fixture.py", "fixture.pl", "fixture.rb", "fixture.sh", "disguised.txt"}) {
        const auto script = MailAttachments::saveUnique(output, name, "#!/usr/bin/env python\nprint(1)\n");
        if (script.isEmpty() || MailAttachments::canOpen(script)) return 8;
    }
    const auto disguisedLauncher = MailAttachments::saveUnique(output, "shortcut.txt", "[Desktop Entry]\nType=Application\n");
    if (disguisedLauncher.isEmpty() || MailAttachments::canOpen(disguisedLauncher)) return 8;
    if (!MailAttachments::canOpen(first)) return 8;
    std::puts("ATTACHMENT_SAFE_OUTPUT PASS");
    const MailAttachments::Receipt partReceipt{state, 7, 11};
    if (!MailAttachments::admitsView(partReceipt, state, 7, 11, true) ||
        MailAttachments::admitsView(partReceipt, state, 7, 11, false) ||
        MailAttachments::admitsView(partReceipt, state, 7, 12, true) ||
        MailAttachments::admitsView(partReceipt, state, 8, 11, true) ||
        !MailAttachments::sameMailbox(partReceipt, state, 7) ||
        MailAttachments::sameMailbox(partReceipt, state, 8)) return 33;
    auto changedAttachmentPage = state;
    changedAttachmentPage["selected"] = 42;
    if (MailAttachments::sameMailbox(partReceipt, changedAttachmentPage, 7) ||
        MailAttachments::admitsView(partReceipt, changedAttachmentPage, 7, 11, true)) return 33;
    std::puts("ATTACHMENT_READER_RECEIPT PASS");

    // Original contextual/full/ISO format semantics and a raw address/name
    // retained across settings changes (including filter/accessibility data).
    using MailListPresentation::DateMode;
    const QLocale locale(QLocale::English, QLocale::Australia);
    const QDate today(2026, 12, 25);
    const QDateTime stamp(today, QTime(13, 23));
    if (MailListPresentation::dateTime(stamp, DateMode::Iso, locale, today) != "2026-12-25 13:23" ||
        MailListPresentation::dateTime(stamp, DateMode::Contextual, locale, today) != locale.toString(stamp.time(), QLocale::ShortFormat) ||
        !MailListPresentation::dateTime(stamp, DateMode::Full, locale, today).contains("2026")) return 29;
    const QDateTime recent(today.addDays(-3), QTime(7, 0));
    if (MailListPresentation::dateTime(recent, DateMode::Contextual, locale, today) !=
        locale.dayName(recent.date().dayOfWeek(), QLocale::ShortFormat)) return 29;
    const QDateTime older(today.addMonths(-3), QTime(7, 0));
    if (MailListPresentation::dateTime(older, DateMode::Contextual, locale, today) !=
        locale.toString(older.date(), "d MMM")) return 29;
    const QDateTime lastYear(today.addYears(-1), QTime(7, 0));
    if (!MailListPresentation::dateTime(lastYear, DateMode::Contextual, locale, today).contains("2025")) return 29;
    QListWidgetItem retained;
    retained.setData(MailListPresentation::NameRole, "Casey");
    retained.setData(MailListPresentation::AddressRole, "casey@example.org");
    retained.setData(MailListPresentation::RawSubjectRole, "Fixture");
    retained.setData(MailListPresentation::TimestampRole, stamp.toMSecsSinceEpoch());
    retained.setData(MailListPresentation::ReadRole, false);
    retained.setData(MailListPresentation::StarRole, true);
    MailListPresentation::refresh(retained,true,DateMode::Iso,false,locale,today);
    if (retained.data(MailListPresentation::SenderRole).toString() != "Casey" ||
        retained.data(MailListPresentation::StampRole).toString() != "2026-12-25 13:23" ||
        !retained.text().contains("casey@example.org") ||
        !retained.data(Qt::AccessibleTextRole).toString().contains("Fixture\nCasey")) return 30;
    MailListPresentation::refresh(retained,false,DateMode::Contextual,true,locale,today);
    if (retained.data(MailListPresentation::SenderRole).toString() != "casey@example.org" ||
        !retained.text().contains("Casey") ||
        !retained.data(Qt::AccessibleTextRole).toString().contains("casey@example.org\nFixture")) return 30;
    retained.setData(MailListPresentation::AddressRole,QVariant());
    retained.setData(MailListPresentation::TimestampRole,QVariant());
    MailListPresentation::refresh(retained,false,DateMode::Full,true,locale,today);
    if (retained.data(MailListPresentation::SenderRole).toString() != "Casey" ||
        !retained.data(MailListPresentation::StampRole).toString().isEmpty()) return 30;
    std::puts("SETTINGS_LIST_PRESENTATION PASS");

    const QDir cacheDir(cache);
    const auto imagePath = [](QChar digit) { return QStringLiteral("images/") + QString(64, digit) + QStringLiteral(".img"); };
    using MailCachePresentation::category;
    if (category(imagePath('a')) != MailCachePresentation::RemoteImages ||
        category(QStringLiteral("images/fixture")) != MailCachePresentation::Other ||
        category(QStringLiteral("images/nested/") + QString(64, 'a') + ".img") != MailCachePresentation::Other ||
        category(imagePath('A')) != MailCachePresentation::Other ||
        category(imagePath('a') + ".tmp") != MailCachePresentation::Other) return 9;
    if (!cacheDir.mkpath("bettermail-v1/0123456789abcdef") || !cacheDir.mkpath("images/nested") ||
        !write(cacheDir.filePath("bettermail-v1/latest"), QByteArray(100, 'l')) ||
        !write(cacheDir.filePath("bettermail-v1/0123456789abcdef/page"), QByteArray(200, 'p')) ||
        !write(cacheDir.filePath("bettermail-v1/0123456789abcdef/p1234567890abcdef"), QByteArray(300, 'p')) ||
        !write(cacheDir.filePath("bettermail-v1/0123456789abcdef/abcdef0123456789"), QByteArray(1024, 'm')) ||
        !write(cacheDir.filePath(imagePath('a')), QByteArray(2048, 'i')) ||
        !write(cacheDir.filePath("images/fixture"), QByteArray(16, 'u')) ||
        !write(cacheDir.filePath("images/nested/" + QString(64, 'a') + ".img"), QByteArray(24, 'n')) ||
        !write(cacheDir.filePath("bettermail-v1/0123456789abcdef/unknown"), QByteArray(32, 'u')) ||
        !write(cacheDir.filePath(".hidden"), QByteArray(64, 'h')) ||
        !write(cacheDir.filePath("data"), QByteArray(4096, 'x'))) return 9;
    // Real widget ancestry, including focus proxies/viewports, must override
    // the stale last-read state as a desktop mailbox is narrowed.
    {
        QWidget feed, folderRail, readerPane;
        QListWidget messageList(&feed), folders(&folderRail);
        QLineEdit filter(&feed);
        QPlainTextEdit reader(&readerPane);
        QToolButton details(&readerPane);
        using MailDesktopLayout::compactReading;
        if (compactReading(true, &messageList, &feed, &folders, &readerPane, true) ||
            compactReading(true, messageList.viewport(), &feed, &folders, &readerPane, true) ||
            compactReading(true, &filter, &feed, &folders, &readerPane, true) ||
            compactReading(true, folders.viewport(), &feed, &folders, &readerPane, true) ||
            !compactReading(false, reader.viewport(), &feed, &folders, &readerPane, true) ||
            !compactReading(false, &details, &feed, &folders, &readerPane, true) ||
            compactReading(true, &reader, &feed, &folders, &readerPane, false) ||
            !compactReading(true, nullptr, &feed, &folders, &readerPane, true) ||
            compactReading(false, nullptr, &feed, &folders, &readerPane, true)) return 41;
    }
    std::puts("DESKTOP_COMPACT_FOCUS_INTENT PASS");
    MailSettings settings(desktopUi);
    settings.resize(1040, 620);
    settings.show();
    // Offscreen show alone does not establish an active top-level window.
    // Admit real navigation focus before testing its transfer on resize.
    settings.activateWindow();
    if (!settings.windowHandle() || !QTest::qWaitForWindowActive(settings.windowHandle(), 3000)) return 39;
    auto *storage = settings.findChild<QLabel *>("mailCacheSize");
    auto *metadata = settings.findChild<QLabel *>("mailCacheMetadata");
    auto *offline = settings.findChild<QLabel *>("mailCacheOffline");
    auto *images = settings.findChild<QLabel *>("mailCacheImages");
    auto *other = settings.findChild<QLabel *>("mailCacheOther");
    auto *refresh = settings.findChild<QPushButton *>("mailCacheRefresh");
    auto *names = settings.findChild<QComboBox *>("mailCorrespondentNames");
    auto *dates = settings.findChild<QComboBox *>("mailDateFormat");
    auto *size = settings.findChild<QSpinBox *>("mailTextSize");
    auto *nav = settings.findChild<QListWidget *>("mailSettingsNavigation");
    auto *interval = settings.findChild<QComboBox *>("mailRefreshMinutes");
    if (!storage || !metadata || !offline || !images || other || !refresh || !names || dates ||
        !nav || settings.findChild<QComboBox *>("mailAccounts") || !interval || !size || !settings.avatars() || settings.dateMode() != DateMode::Contextual) return 10;
    const QJsonObject ownerA{{"host", "IMAP.EXAMPLE"}, {"user", "Alice"}};
    const QJsonObject ownerB{{"host", "imap.example"}, {"user", "Bob"}};
    const QJsonArray accounts{QJsonObject{{"owner", ownerA}}, QJsonObject{{"owner", ownerB}}};
    settings.setAccounts(accounts);
    int changes = 0;
    settings.onPreferencesChanged = [&] { ++changes; };
    auto nickname = settings.findChild<QLineEdit *>("mailAccountLabel");
    if (!nickname) return 31;
    nickname->setText("Work");
    nickname->setModified(true);
    nickname->editingFinished();
    if (changes != 1 || settings.accountLabels(accounts) != QStringList{"Work","Bob"}) return 31;
    changes = 0;
    auto *customMinutes = settings.findChild<QSpinBox *>("mailCustomMinutes");
    if (!customMinutes || interval->currentData().toInt() != 15) return 31;
    for (int n : {0, 5, 15, 30, 60, 300, 720, 1440, -1})
        if (interval->findData(n) < 0) return 31;
    interval->setCurrentIndex(interval->findData(-1));
    customMinutes->setValue(47);
    nav->setCurrentRow(4);
    if (changes != 1 || interval->currentData().toInt() != 15 || settings.refreshMinutes(ownerA) != 47) return 31;
    const auto key = "refresh." + QString::fromLatin1(QCryptographicHash::hash(
        QByteArray("imap.example\0Alice", 18), QCryptographicHash::Sha256).toBase64());
    if (settings.preferences(accounts).value(key).toInt() != 47) return 31;
    nav->setCurrentRow(3);
    if (interval->currentData().toInt() != -1 || customMinutes->value() != 47) return 31;
    settings.applyPreferences({{key, 1440}}, accounts);
    settings.applyPreferences({{key, 1441}}, accounts);
    if (settings.refreshMinutes(ownerA) != 1440 || interval->currentData().toInt() != 1440) return 31;
    settings.applyPreferences({{key, 0}, {"textSize", 125}, {"unknown", "ignored"}}, accounts);
    if (settings.refreshMinutes(ownerA) != 0 || settings.refreshMinutes(ownerB) != 15 ||
        settings.textPercent() != 125 || changes != 1 || settings.preferences(accounts).contains("unknown")) return 31;
    auto *lines = settings.findChild<QComboBox *>("mailMessageLines");
    if (!lines || settings.messageLines() != 2 || settings.preferences(accounts).contains("lines")) return 31;
    int lineLayouts = 0;
    settings.onListChange = [&](bool, bool layout) { if (layout) ++lineLayouts; };
    lines->setCurrentIndex(1);
    if (settings.messageLines() != 3 || settings.preferences(accounts)["lines"] != 3 || changes != 2) return 31;
    settings.applyPreferences({{"lines", 4}}, accounts);
    if (settings.messageLines() != 3) return 31;
    settings.applyPreferences({{"lines", 2}}, accounts);
    if (settings.messageLines() != 2 || changes != 2 || lineLayouts != 2) return 31;
    settings.onListChange = {};
    std::puts("SETTINGS_MESSAGE_LINES PASS");
    {
        if (settings.pageOrder() || settings.preferences(accounts).contains("pageOrder")) return 31;
        settings.applyPreferences({{"pageOrder", 4}}, accounts);
        settings.applyPreferences({{"pageOrder", 5}}, accounts);
        if (settings.pageOrder() != 4 || settings.preferences(accounts)["pageOrder"] != 4 || changes != 2) return 31;
        settings.applyPreferences({{"pageOrder", 0}}, accounts);
        QListWidget view;
        auto append = [&](int owner, const QString &thread, QString sender, QString subject, QJsonValue stamp) {
            auto *item = new MailPageOrder::Item(&view, view.count());
            item->row = {{"accountIndex", owner}, {"thread", thread}, {"sender", sender},
                {"subject", subject}, {"date", stamp}};
        };
        append(0, "x", "Z", "C", 100);
        append(1, "x", "A", "B", 300);
        append(0, "x", "A", "A", 500);
        append(1, "", " ", "", QJsonValue());
        append(0, "", "a", "A", 100);
        auto order = [&](int mode) {
            MailPageOrder::apply(view, mode);
            QString result;
            for (int i = 0; i < view.count(); ++i)
                result += QString::number(static_cast<MailPageOrder::Item *>(view.item(i))->sourceIndex);
            return result;
        };
        if (order(MailPageOrder::Newest) != "10243" || order(MailPageOrder::Oldest) != "02413" ||
            order(MailPageOrder::Subject) != "41023" || order(MailPageOrder::Sender) != "14023" ||
            order(MailPageOrder::Server) != "02134") return 98;
        auto *filtered = view.item(1);
        filtered->setHidden(true);
        auto *selected = view.item(2);
        view.setCurrentItem(selected);
        append(0, "x", "A", "D", 600);
        if (order(MailPageOrder::Newest) != "102543" || !filtered->isHidden() ||
            view.currentItem() != selected || !selected->isSelected() || selected->isHidden() ||
            MailPageOrder::apply(view, MailPageOrder::Newest) ||
            order(MailPageOrder::Server) != "025134" || !filtered->isHidden()) return 98;
        std::puts("SETTINGS_PAGE_ORDER PASS");
    }
    const QJsonObject inboxFolder{{"name", "Inbox"}, {"key", "INBOX"}};
    const QJsonObject customFolder{{"name", "Work"}, {"key", "Folder/Work"}};
    const QJsonArray accountFolders{QJsonObject{{"owner", ownerA}, {"folders", QJsonArray{inboxFolder, customFolder}}}};
    settings.setAccounts(accountFolders);
    auto *checklist = settings.findChild<QListWidget *>("mailVisibleFolders");
    if (!checklist || checklist->count() != 2 || checklist->item(0)->flags().testFlag(Qt::ItemIsEnabled)) return 31;
    const auto folderKey = "folders." + key.mid(8);
    const QJsonArray hiddenIds{QString::fromLatin1(QCryptographicHash::hash("Folder/Work", QCryptographicHash::Sha256).toHex())};
    checklist->item(1)->setCheckState(Qt::Unchecked);
    if (changes != 3 || settings.folderVisible(ownerA, customFolder) || !settings.folderVisible(ownerB, customFolder) ||
        settings.hiddenFolders({}).value(folderKey) != hiddenIds || settings.preferences({}).contains(folderKey) ||
        settings.preferences(accounts).value(folderKey) != hiddenIds) return 31;
    checklist->item(1)->setCheckState(Qt::Checked);
    if (changes != 4 || settings.preferences(accounts).value(folderKey) != QJsonArray{}) return 31;
    settings.applyPreferences({{folderKey, hiddenIds}}, accounts);
    if (changes != 4 || checklist->item(1)->checkState() != Qt::Unchecked) return 31;
    settings.setAccounts(accounts);
    {
        QJsonObject baseline{{"other", 15}};
        QJsonObject sent{{folderKey, QJsonArray{"initial"}}, {"lines", 2}};
        QJsonObject now{{folderKey, QJsonArray{"mine"}}, {"lines", 3}};
        QJsonObject result{{folderKey, QJsonArray{"initial", "theirs"}}, {"lines", 2}, {"names", false}};
        reconcilePreferences(baseline, result, sent, now);
        if (baseline.value(folderKey) != sent.value(folderKey) || baseline.value("other") != 15 ||
            baseline.value("lines") != 2 || result != QJsonObject{{"names", false}}) return 31;
    }
    {
        const auto avatar = "avatar." + key.mid(8);
        const auto label = "label." + key.mid(8);
        auto initials = settings.findChild<QLineEdit *>("mailInitials");
        auto reset = settings.findChild<QPushButton *>("mailResetPicture");
        if (!initials || !reset || settings.preferences(accounts)[label] != "Work") return 100;
        nickname->setText("Local");
        nickname->setModified(true);
        nickname->setCursorPosition(2);
        settings.applyPreferences({{label,"Remote"},{avatar,"initials:AB"}},accounts);
        settings.setAccounts(accounts);
        if (nickname->text()!="Local" || nickname->cursorPosition()!=2 || initials->text()!="AB" || changes!=4) return 101;
        nickname->editingFinished();
        if (settings.preferences(accounts)[label]!="Local" || changes!=5) return 102;
        settings.applyPreferences({{label,""},{avatar,"initials:ABC"}},accounts);
        if (settings.accountLabels(accounts).first()!="Alice" || !nickname->text().isEmpty() ||
            settings.preferences(accounts)[label]!="" || initials->text()!="AB") return 103;
        nav->setCurrentRow(4);
        if (!initials->text().isEmpty() || reset->isEnabled()) return 104;
        nav->setCurrentRow(3);
        reset->click();
        if (!initials->text().isEmpty() || settings.preferences(accounts)[avatar]!="" || changes!=6) return 105;
        const auto path = directory.filePath("crop.png");
        QImage wide(900,300,QImage::Format_RGB32);
        wide.fill(Qt::red);
        { QPainter painter(&wide); painter.fillRect(300,0,300,300,Qt::blue); }
        if (!wide.save(path)) return 106;
        const auto photo = MailProfile::thumbnail(path);
        const auto decoded = MailProfile::decode(photo);
        if (decoded.size()!=QSize(144,144) || decoded.pixelColor(8,72).blue()<240 ||
            QByteArray::fromBase64(photo.mid(5).toLatin1()).size()>23500) return 107;
        if (!write(path,"invalid") || !MailProfile::thumbnail(path).isEmpty() ||
            !MailProfile::decode("jpeg:AAAA").isNull() || !MailProfile::decode(photo+QString(32000,'A')).isNull()) return 108;
        QImage oversized(17000,1,QImage::Format_RGB32);
        oversized.fill(Qt::blue);
        if (!oversized.save(path) || !MailProfile::thumbnail(path).isEmpty()) return 108;
        settings.applyPreferences({{avatar,QString("initials:")+QChar(0xe000)}},accounts);
        if (initials->text()!=QString(QChar(0xe000)) || !initials->hasAcceptableInput()) return 109;
        settings.applyPreferences({{avatar,QString("initials:A")+QChar(0xa0)}},accounts);
        if (initials->text()!=QString(QChar(0xe000))) return 109;
        settings.applyPreferences({{avatar,"initials:🥝B"},{label,QString(59,'x')+"🥝"}},accounts);
        if (initials->text()!="🥝B" || !nickname->text().isEmpty()) return 109;
        initials->selectAll();
        settings.applyPreferences({{avatar,photo}},accounts);
        QTest::keyClicks(initials,"XYZ");
        if (initials->text()!="XY" || settings.preferences(accounts)[avatar]!="initials:XY") return 109;
        const auto second = "avatar." + QString::fromLatin1(MailSettings::accountId(ownerB).toBase64());
        QSettings syncStore("SmallThingz","BetterMail");
        const QString baselineKey = "centeral/preferences/parity-test";
        const QJsonObject sent = settings.preferences(accounts);
        QJsonObject baseline{{avatar,"initials:XY"}};
        QJsonObject result{{avatar,"jpeg:AAAA"},{second,photo}};
        reconcilePreferences(baseline,result,sent,sent);
        if (baseline[avatar]!="initials:XY" || baseline.contains(second)) return 110;
        syncStore.setValue(baselineKey,QJsonDocument(baseline).toJson(QJsonDocument::Compact));
        settings.applyPreferences(result,accounts,baselineKey);
        if (!waitFor([&]{return settings.preferences(accounts)[second]==photo;}) ||
            settings.preferences(accounts)[avatar]!="initials:XY" || changes!=8) return 110;
        baseline = QJsonDocument::fromJson(syncStore.value(baselineKey).toByteArray()).object();
        if (baseline[avatar]!="initials:XY" || baseline[second]!=photo) return 110;
        syncStore.remove(baselineKey);
        auto icon = settings.accountIcon(ownerB).pixmap(64,64).toImage();
        if (icon.isNull() || icon.pixelColor(icon.rect().center()).blue()<240 || icon.pixelColor(0,0).alpha()) return 111;
        settings.applyPreferences({{avatar,""},{second,""},{label,"Work"}},accounts);
        std::puts("SETTINGS_ACCOUNT_PROFILE PASS");
    }
    std::puts("SETTINGS_VISIBLE_FOLDERS PASS");
    if (nav->count() != 6 || nav->item(3)->text() != "Work" || nav->item(4)->text() != "Bob") return 40;
    nav->setCurrentRow(0);
    auto compact = [&] { return nav->maximumHeight() < QWIDGETSIZE_MAX; };
    auto *sections = settings.findChild<QStackedWidget *>("mailSettingsPages");
    auto *theme = settings.findChild<QComboBox *>("mailTheme");
    if (!sections || !theme || !waitFor([&] {
        return nav->isVisible() && !compact() && theme->isVisible()
            && names->isVisible();
    })) return 40;
    // A selectable plain address must wrap itself, not expand the entire
    // scroll page or hide the content under a zero-width size policy.
    nav->setCurrentRow(3);
    auto *address = settings.findChild<QTextEdit *>("mailServerDetails");
    auto *accountPage = qobject_cast<QScrollArea *>(sections->widget(1));
    if (!address || !accountPage || !address->isReadOnly() || !address->tabChangesFocus()) return 51;
    const QString longAddress = QString(64, 'a') + "@" + QString(55, 'b') + "." +
                                QString(60, 'c') + "." + QString(60, 'd') + ".com";
    const QString shortAddress = "fixture@example.invalid";
    const auto addressFont = settings.font();
    auto *accountLayout = accountPage->widget()->layout();
    const auto normalInsets = accountLayout->contentsMargins();
    for (const auto fontScale : {1.0, 1.5}) {
        auto testFont = addressFont;
        if (testFont.pointSizeF() > 0) testFont.setPointSizeF(testFont.pointSizeF() * fontScale);
        else testFont.setPixelSize(qMax(1, int(testFont.pixelSize() * fontScale)));
        settings.setFont(testFont);
        for (const auto &text : {longAddress, shortAddress}) {
            address->setPlainText(text);
            settings.openSettings();
            for (int width : {1040, 360, 250, 1040}) {
                settings.resize(width, 340);
                if (!waitFor([&] {
                    const auto insets = accountLayout->contentsMargins();
                    const int innerMinimum = qMax(0, accountLayout->minimumSize().width()
                        - insets.left() - insets.right());
                    const int expectedInset = qMin(normalInsets.left(),
                        qMax(0, accountPage->viewport()->width() - innerMinimum) / 2);
                    return insets.left() == expectedInset && insets.right() == expectedInset &&
                        insets.top() == normalInsets.top() && insets.bottom() == normalInsets.bottom() &&
                        interval->width() >= interval->minimumSizeHint().width() &&
                        address->isVisible() && address->width() > 0 &&
                        accountPage->horizontalScrollBar()->maximum() == 0 &&
                        address->horizontalScrollBar()->maximum() == 0 &&
                        address->verticalScrollBar()->maximum() == 0 &&
                        address->document()->size().width() <= address->viewport()->width() + 0.01 &&
                        address->document()->size().height() <= address->viewport()->height() + 0.01;
                })) {
                    const auto insets = accountLayout->contentsMargins();
                    std::fprintf(stderr, "SETTINGS_ADDRESS_GEOMETRY font=%g requested=%d actual=%d viewport=%d page=%d scroll=%d insets=%d/%d min=%d interval=%d/%d document=%gx%g textViewport=%dx%d\n",
                        fontScale,width,settings.width(),accountPage->viewport()->width(),accountPage->widget()->width(),
                        accountPage->horizontalScrollBar()->maximum(),insets.left(),insets.right(),
                        accountLayout->minimumSize().width(),interval->width(),interval->minimumSizeHint().width(),
                        address->document()->size().width(),address->document()->size().height(),
                        address->viewport()->width(),address->viewport()->height());
                    return 51;
                }
                if (width == 1040 && accountLayout->contentsMargins() != normalInsets) {
                    std::fprintf(stderr, "SETTINGS_WIDE_GUTTER_NOT_RESTORED\n"); return 51;
                }
                address->selectAll();
                address->copy();
                if (address->toPlainText() != text || address->textCursor().selectedText() != text ||
                    QApplication::clipboard()->text() != text) { std::fprintf(stderr, "SETTINGS_ADDRESS_COPY\n"); return 51; }
            }
        }
    }
    // Native content still owns its minimum when even the whole viewport is
    // too small. Zero decorative inset must not turn into clipped controls.
    settings.resize(360, 340);
    if (!waitFor([&] { return nav->isVisible() && compact(); })) {
        std::fprintf(stderr, "SETTINGS_COMPACT_WIDTH_NOT_RETIRED\n"); return 51;
    }
    QTest::qWait(30); // Settle wrapped labels and vertical scrollbar before measuring the viewport.
    const int minWidth = settings.width() - accountPage->viewport()->width() +
        accountLayout->minimumSize().width() - normalInsets.left() - normalInsets.right();
    settings.resize(minWidth + normalInsets.left(), 340);
    if (!waitFor([&] {
        const auto inset = accountLayout->contentsMargins().left();
        return inset > 0 && inset < normalInsets.left() && !accountPage->horizontalScrollBar()->maximum();
    })) { qWarning() << "SETTINGS_NO_GUTTER_COMPRESSION" << minWidth << settings.width() << accountPage->viewport()->width() << accountLayout->minimumSize() << accountLayout->contentsMargins() << normalInsets << accountPage->horizontalScrollBar()->maximum(); return 51; }
    settings.resize(minWidth - 10, 340);
    if (!waitFor([&] {
        const auto insets = accountLayout->contentsMargins();
        return insets.left() == 0 && insets.right() == 0 &&
            accountPage->widget()->width() > accountPage->viewport()->width() &&
            accountPage->horizontalScrollBar()->maximum() > 0 &&
            interval->width() >= interval->minimumSizeHint().width();
    })) {
        const auto insets = accountLayout->contentsMargins();
        std::fprintf(stderr, "SETTINGS_IRREDUCIBLE_WIDTH actual=%d viewport=%d page=%d scroll=%d insets=%d/%d minimum=%d interval=%d/%d\n",
            settings.width(),accountPage->viewport()->width(),accountPage->widget()->width(),accountPage->horizontalScrollBar()->maximum(),
            insets.left(),insets.right(),accountLayout->minimumSize().width(),interval->width(),interval->minimumSizeHint().width());
        return 51;
    }
    struct InsetLayoutWatch final : QObject {
        int events = 0;
        bool eventFilter(QObject *object, QEvent *event) override {
            if (event->type() == QEvent::LayoutRequest || event->type() == QEvent::Resize) ++events;
            return QObject::eventFilter(object, event);
        }
    } insetWatch;
    accountPage->widget()->installEventFilter(&insetWatch);
    accountPage->viewport()->installEventFilter(&insetWatch);
    QTest::qWait(30);
    const int narrowSettledEvents = insetWatch.events;
    QTest::qWait(70);
    if (insetWatch.events != narrowSettledEvents) {
        std::fprintf(stderr, "SETTINGS_NARROW_LAYOUT_CHURN\n"); return 51;
    }
    settings.resize(1040, 620);
    if (!waitFor([&] { return accountLayout->contentsMargins() == normalInsets &&
        accountPage->horizontalScrollBar()->maximum() == 0; })) { std::fprintf(stderr, "SETTINGS_FINAL_RESTORE\n"); return 51; }
    QTest::qWait(30);
    const int wideSettledEvents = insetWatch.events;
    QTest::qWait(70);
    if (insetWatch.events != wideSettledEvents) {
        std::fprintf(stderr, "SETTINGS_WIDE_LAYOUT_CHURN\n"); return 51;
    }
    address->setFocus();
    if (!waitFor([&] { return address->hasFocus(); })) { std::fprintf(stderr, "SETTINGS_ADDRESS_FOCUS\n"); return 51; }
    QTest::keyClick(address, Qt::Key_Tab);
    if (!waitFor([&] { return !address->hasFocus(); })) { std::fprintf(stderr, "SETTINGS_ADDRESS_TAB\n"); return 51; }
    nav->setCurrentRow(0);
    settings.setFont(addressFont);
    settings.openSettings();
    settings.resize(1040, 620);
    std::puts("SETTINGS_ADDRESS_WRAP PASS");
    // The persisted app codes delegate to the shared mode controller; native
    // palette updates while forced must become the next System base.
    using smallthingz::ThemeMode;
    const auto initialPalette = app.palette();
    auto systemPalette = initialPalette;
    systemPalette.setColor(QPalette::Window, QColor(32, 48, 64));
    const auto highlight = systemPalette.color(QPalette::Highlight);
    app.setPalette(systemPalette);
    theme->setCurrentIndex(1);
    if (desktopUi.themeMode() != ThemeMode::Light ||
        app.palette().color(QPalette::Window).lightness() < 128 ||
        app.palette().color(QPalette::Highlight) != highlight) return 50;
    auto changedNative = systemPalette;
    changedNative.setColor(QPalette::Window, QColor(40, 52, 64));
    app.setPalette(changedNative);
    if (app.palette().color(QPalette::Window).lightness() < 128) return 50;
    theme->setCurrentIndex(2);
    if (desktopUi.themeMode() != ThemeMode::Dark ||
        app.palette().color(QPalette::Window) != QColor(40, 52, 64)) return 50;
    theme->setCurrentIndex(0);
    if (desktopUi.themeMode() != ThemeMode::System ||
        app.palette().color(QPalette::Window) != QColor(40, 52, 64) ||
        QSettings("SmallThingz", "BetterMail").value("theme").toInt() != 0) return 50;
    std::puts("BETTERMAIL_SHARED_THEME_LIVE_PASS");
    // Restore the fixture's initial platform colors before unrelated tests.
    app.setPalette(initialPalette);
    // The desktop rail stays available at a medium width that still fits
    // a readable form, and is measured again for a live larger UI font.
    const auto originalFont = settings.font();
    const int originalRailWidth = nav->width();
    const auto originalIconSize = nav->iconSize();
    const auto metrics = settings.fontMetrics();
    const int mediumWidth = originalRailWidth
        + qMax(22 * metrics.height(), 42 * metrics.averageCharWidth())
        + settings.layout()->contentsMargins().left() + settings.layout()->contentsMargins().right()
        + qMax(0, settings.layout()->spacing()) + 4;
    settings.resize(mediumWidth, 620);
    if (!waitFor([&] { return nav->isVisible() && !compact() && theme->isVisible(); })) return 49;
    nav->setCurrentRow(3);
    nav->setFocus();
    if (!waitFor([&] { return nickname->isVisible() && nav->hasFocus(); })) return 49;
    auto enlargedFont = originalFont;
    if (enlargedFont.pointSizeF() > 0) enlargedFont.setPointSizeF(enlargedFont.pointSizeF() * 1.5);
    else enlargedFont.setPixelSize(qMax(1, enlargedFont.pixelSize()) * 3 / 2);
    settings.setFont(enlargedFont);
    if (!waitFor([&] { return compact() && nav->isVisible() &&
        nav->width() > originalRailWidth && nav->iconSize().width() >= originalIconSize.width() &&
        nav->currentRow() == 3 && nickname->isVisible() && nav->hasFocus(); })) return 49;
    settings.setFont(originalFont);
    if (!waitFor([&] { return nav->isVisible() && !compact() &&
        nav->width() == originalRailWidth && nav->currentRow() == 3 && nav->hasFocus(); })) return 49;
    nav->setCurrentRow(0);
    settings.resize(1040, 620);
    std::puts("DESKTOP_SETTINGS_LIVE_DENSITY PASS");
    // Desktop rail navigation and narrow fallback retain the section, exact
    // same widgets/preferences, and transfer navigation focus.
    nav->setCurrentRow(3);
    nav->setFocus();
    if (!waitFor([&] { return nickname->isVisible() && interval->isVisible() &&
        !theme->isVisible() && nav->currentRow() == 3; })) return 40;
    if (!waitFor([&] { return nav->hasFocus(); })) return 47;
    settings.resize(360, 340);
    if (!waitFor([&] { return compact() && nav->isVisible() &&
        nav->currentRow() == 3 && nickname->isVisible() && nav->hasFocus(); })) return 40;
    nav->setCurrentRow(nav->count() - 1);
    if (!waitFor([&] { return storage->isVisible() && nav->currentRow() == nav->count() - 1; })) return 40;
    nav->setFocus();
    if (!waitFor([&] { return nav->hasFocus(); })) return 48;
    settings.resize(1040, 620);
    if (!waitFor([&] { return nav->isVisible() && !compact() &&
        nav->currentRow() == nav->count() - 1 && storage->isVisible() && nav->hasFocus(); })) return 40;
    nav->setCurrentRow(0);
    if (!waitFor([&] { return theme->isVisible() && names->isVisible(); })) return 40;
    // Returning to another section retains real controls rather than cloning
    // or rebuilding them. Storage scan tests below exercise exact same page.
    nav->setCurrentRow(3);
    int relabels = 0, relayouts = 0;
    settings.onListChange = [&](bool relabel, bool relayout) { relabels += relabel; relayouts += relayout; };
    if (names->currentText() != "Names") return 31;
    names->setCurrentIndex(0);
    if (names->currentText() != "Email addresses" || settings.correspondentNames() || settings.dateMode() != DateMode::Contextual || relabels != 1 || relayouts != 0) return 31;
    settings.openSettings();
    nav->setCurrentRow(nav->count() - 1);
    settings.hide(); // retire first request including a completion already queued
    if (!write(QDir(cache).filePath("data"), QByteArray(8192, 'y'))) return 11;
    settings.show();
    settings.openSettings();
    const auto dataSize = [](qint64 bytes) { return QLocale().formattedDataSize(bytes); };
    constexpr qint64 totalBytes = 600 + 1024 + 2048;
    if (!waitFor([&] { return storage->text() == dataSize(totalBytes); }) ||
        metadata->text() != dataSize(600) || offline->text() != dataSize(1024) ||
        images->text() != dataSize(2048)) return 12;
    auto *summary = settings.findChild<QLabel *>("mailCacheSummary");
    auto *count = settings.findChild<QLabel *>("mailCacheMetadataCount");
    if (!summary || !count || summary->text() != "5 files on this device" ||
        !count->text().startsWith("3 files · ") || !count->text().endsWith(QLocale().percent()) ||
        storage->alignment() != Qt::AlignCenter) return 51;
    settings.resize(1400, 620);
    if (!waitFor([&] { return theme->isVisible() && storage->isVisible() &&
        storage->mapTo(&settings, QPoint()).x() > theme->mapTo(&settings, QPoint(theme->width(), 0)).x(); })) return 51;
    settings.resize(360, 480);
    if (!waitFor([&] { return !theme->isVisible() && storage->isVisible() &&
        storage->mapTo(&settings, QPoint(0, storage->height())).y() <= metadata->mapTo(&settings, QPoint()).y(); })) return 51;
    settings.resize(1040, 620);
    if (!waitFor([&] { return storage->text() == dataSize(totalBytes); })) return 51;
    auto *heading = settings.findChild<QToolButton *>("mailCacheMetadataHeading");
    auto *items = settings.findChild<QListView *>("mailCacheMetadataItems");
    if (!heading || !items || items->isVisible() || heading->accessibleDescription() != dataSize(600) ||
        items->model()->rowCount() != 3 || !refresh->isVisible()) return 12;
    heading->click();
    if (!items->isVisible() || !items->model()->index(0,0).data().toString().contains(" · ")) return 12;
    if (!write(cacheDir.filePath(imagePath('b')), QByteArray(4096, 'j'))) return 32;
    refresh->click();
    if (!waitFor([&] { return storage->text() == dataSize(totalBytes + 4096); }) ||
        images->text() != dataSize(2048 + 4096) || metadata->text() != dataSize(600) ||
        offline->text() != dataSize(1024)) return 32;
    refresh->click();
    settings.hide(); // deterministic cancellation before queued completion
    if (!write(cacheDir.filePath(imagePath('c')), QByteArray(512, 'k'))) return 34;
    settings.show(); // no openSettings() on restore
    if (!waitFor([&] { return storage->text() == dataSize(totalBytes + 4096 + 512); }) ||
        images->text() != dataSize(2048 + 4096 + 512)) return 34;
    settings.hide();
    if (!write(cacheDir.filePath(imagePath('d')), QByteArray(128, 'p'))) return 34;
    settings.show();
    QCoreApplication::processEvents(QEventLoop::AllEvents, 10);
    // A completed scan does not restart merely because the window is shown.
    if (storage->text() != dataSize(totalBytes + 4096 + 512)) return 34;
    if (!QFile::remove(cacheDir.filePath("bettermail-v1/0123456789abcdef/abcdef0123456789"))) return 34;
    refresh->click();
    if (!waitFor([&] { return storage->text() == dataSize(totalBytes + 4096 + 512 + 128 - 1024); }) ||
        offline->isVisible() || !metadata->isVisible() || items->isVisible()) return 34;
    if (!cacheDir.exists("data") || !QDir(cacheDir.filePath("bettermail-v1")).removeRecursively() ||
        !QDir(cacheDir.filePath("images")).removeRecursively()) return 51;
    refresh->click();
    if (!waitFor([&] { return storage->text() == dataSize(0); }) || metadata->isVisible() ||
        images->isVisible() || count->isVisible() || !summary->text().startsWith("No mail cached")) return 51;
    settings.hide();
    std::puts("SETTINGS_ADAPTIVE_STORAGE PASS");
    std::puts("SETTINGS_MANAGED_CACHE PASS");
    std::puts("SETTINGS_DESKTOP_NAVIGATION PASS");
    std::puts("SETTINGS_SCAN_RESTORE PASS");
    std::puts("SETTINGS_SCAN_REOPEN PASS");
    std::puts("SETTINGS_CACHE_CATEGORIES PASS");
    return 0;
}
