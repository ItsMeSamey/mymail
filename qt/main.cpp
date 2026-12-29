#include "composer.hpp"
#include "attachments.hpp"
#include "mail_selection.hpp"
#include "warm_preview.hpp"
#include <smallthingz/bettermail/list_presentation.hpp>
#include <smallthingz/bettermail/desktop_widgets.hpp>
#include <optional>
#include "draft_storage.hpp"
#include "details.hpp"
#include "settings.hpp"
#include "preference_sync.hpp"
#include <smallthingz/bettermail/desktop_layout.hpp>
#include <smallthingz/bettermail/reader.hpp>
#include <QSaveFile>
#include <QPrintDialog>
#include <QPrinter>
#include <QStandardPaths>
#include <limits>

int main(int argc, char **argv) {
    QApplication app(argc, argv);
    app.setApplicationName("BetterMail");
    app.setDesktopFileName("smallthingz.bettermail");
    smallthingz::DesktopUi desktopUi(app);
    auto settings = new MailSettings(desktopUi);
    struct MailWindow : QMainWindow {
        std::function<bool()> deferClose;
        void closeEvent(QCloseEvent *event) override {
            if (deferClose && deferClose()) event->ignore();
            else QMainWindow::closeEvent(event);
        }
    } window;
    window.setWindowTitle("BetterMail");
    window.resize(QSize(1120, 720).boundedTo(window.screen()->availableGeometry().size() * 0.92));
    const int unit = window.fontMetrics().height();
    auto bar = window.addToolBar(QObject::tr("Mailbox"));
    bar->setMovable(false);
    bar->setIconSize(QSize(unit + 4, unit + 4));
    bar->setContentsMargins(4, 2, 4, 2);
    bar->setToolButtonStyle(Qt::ToolButtonIconOnly);
    auto action = [&](QString name, QStyle::StandardPixmap icon, QString label, QKeySequence key, bool toolbar = true) {
        auto a = new QAction(QIcon::fromTheme(name, app.style()->standardIcon(icon)), label, &window);
        if (toolbar) bar->addAction(a);
        else window.addAction(a);
        a->setShortcut(key);
        return a;
    };
    auto back = action("go-previous", QStyle::SP_ArrowBack, QObject::tr("Messages"), QKeySequence("Alt+Left"));
    auto connectAccount = action("network-connect", QStyle::SP_DriveNetIcon, QObject::tr("Connect account"), QKeySequence("Ctrl+I"), false);
    const auto connectIcon = connectAccount->icon();
    QString pendingAddress, accountAddress;
    auto directory = action("folder-open", QStyle::SP_DirOpenIcon, QObject::tr("Open Maildir"), QKeySequence("Ctrl+M"), false);
    auto localDrafts = action("document-revert", QStyle::SP_DialogResetButton, QObject::tr("Recover drafts"), {}, false);
    auto credentialMenu = new QMenu(settings->backups);
    settings->backups->setMenu(credentialMenu);
    auto exportCredentials = credentialMenu->addAction(QObject::tr("Back up JSON (includes passwords)"));
    auto exportEncryptedCredentials = credentialMenu->addAction(QObject::tr("Back up encrypted JSON"));
    auto importCredentials = credentialMenu->addAction(QObject::tr("Restore"));
    bool automaticCredentialSyncStarted = false;
    quint64 accountGeneration = 0;
    QSettings syncSettings("SmallThingz", "BetterMail");
    const QString syncOwnerKey = "centeral/syncOwner";
    auto inboxRosterKey = [&] { return "inboxes/" + syncSettings.value(syncOwnerKey).toString(); };
    auto cachedInboxes = [&] { return QJsonArray::fromStringList(syncSettings.value(inboxRosterKey()).toStringList()); };
    QStringList confirmedInboxes;
    QJsonArray centeralImportQueue;
    QString centeralImportOwner;
    bool centeralImportActive = false;
    int accountFailures = 0;
    QString credentialExportPath;
    auto reply = action("mail-reply-sender", QStyle::SP_ArrowBack, QObject::tr("Reply"), QKeySequence("Ctrl+R"));
    auto replyAll = action("mail-reply-all", QStyle::SP_ArrowBack, QObject::tr("Reply all"), QKeySequence("Ctrl+Shift+R"));
    auto forward = action("mail-forward", QStyle::SP_ArrowForward, QObject::tr("Forward as text"), QKeySequence("Ctrl+Shift+F"));
    auto forwardAttachment = action("mail-attachment", QStyle::SP_FileLinkIcon, QObject::tr("Forward original as attachment…"), {});
    forwardAttachment->setToolTip(QObject::tr("Forward the original message, including its headers and attachments"));
    forwardAttachment->setVisible(false);
    auto star = action("starred", QStyle::SP_DialogYesButton, QObject::tr("Star"), QKeySequence("Ctrl+Shift+S"));
    star->setCheckable(true);
    if (!QIcon::hasThemeIcon("starred"))
        qobject_cast<QToolButton *>(bar->widgetForAction(star))->setToolButtonStyle(Qt::ToolButtonTextOnly);
    auto seen = action("mail-mark-unread", QStyle::SP_MessageBoxInformation, QObject::tr("Mark unread"), QKeySequence("Ctrl+U"));
    auto refile = action("folder-move", QStyle::SP_DirOpenIcon, QObject::tr("Move to…"), QKeySequence("Ctrl+Shift+M"));
    auto copyTo = action("folder-copy", QStyle::SP_FileDialogNewFolder, QObject::tr("Copy to…"), QKeySequence("Ctrl+Shift+C"));
    auto print = action("document-print", QStyle::SP_FileIcon, QObject::tr("Print…"), QKeySequence::Print);
    auto archive = action("mail-archive", QStyle::SP_DriveHDIcon, QObject::tr("Archive"), {});
    auto spam = action("mail-mark-junk", QStyle::SP_MessageBoxWarning, QObject::tr("Move to spam"), {});
    auto trash = action("user-trash", QStyle::SP_TrashIcon, QObject::tr("Move to trash"), QKeySequence());
    auto original = action("document-save-as", QStyle::SP_DialogSaveButton, QObject::tr("Save as .eml"), QKeySequence::Save);
    auto files = action("mail-attachment", QStyle::SP_FileLinkIcon, QObject::tr("Attachments"), QKeySequence("Ctrl+Shift+A"));
    auto format = action("format-text-plain", QStyle::SP_FileDialogDetailedView, QObject::tr("Show plain text"), {});
    format->setVisible(false);
    auto images = action("image-x-generic", QStyle::SP_FileIcon, QObject::tr("Load images"), {});
    images->setVisible(false);
    images->setToolTip(QObject::tr("Load remote images for this message. Senders may see that you opened it."));
    qobject_cast<QToolButton *>(bar->widgetForAction(images))->setToolButtonStyle(Qt::ToolButtonTextBesideIcon);
    Composer editor(&window);
    auto folders = new QComboBox;
    folders->setAccessibleName(QObject::tr("Folder"));
    folders->setMinimumContentsLength(8);
    folders->setSizeAdjustPolicy(QComboBox::AdjustToMinimumContentsLengthWithIcon);

    auto filter = new QLineEdit;
    filter->setPlaceholderText(QObject::tr("Search this page"));
    filter->setClearButtonEnabled(true);
    filter->setAccessibleName(filter->placeholderText());
    auto newer = action("go-previous", QStyle::SP_ArrowBack, QObject::tr("Newer"), QKeySequence("Ctrl+PgUp"));
    auto older = action("go-next", QStyle::SP_ArrowForward, QObject::tr("Older"), QKeySequence("Ctrl+PgDown"));

    auto toolbarSpace = [bar] {
        auto space = new QWidget;
        space->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Preferred);
        return bar->addWidget(space);
    };
    auto leftSpace = toolbarSpace();
    filter->setMaximumWidth(36 * unit);
    filter->setMinimumHeight(2 * unit);
    filter->setPlaceholderText(QObject::tr("Search this page     Ctrl+K"));
    bar->addWidget(filter);
    auto rightSpace = toolbarSpace();
    auto compose = action("mail-message-new", QStyle::SP_FileIcon, QObject::tr("Compose"), QKeySequence::New);
    auto composeButton = qobject_cast<QToolButton *>(bar->widgetForAction(compose));
    composeButton->setToolButtonStyle(Qt::ToolButtonTextOnly);
    composeButton->setStyleSheet("QToolButton {background:palette(highlight);color:palette(highlighted-text);"
        "padding:5px 12px;border-radius:4px;font-weight:600;} QToolButton:pressed {background:palette(dark);}");
    auto refresh = action("view-refresh", QStyle::SP_BrowserReload, QObject::tr("Refresh"), QKeySequence::Refresh);
    auto preferences = action("configure", QStyle::SP_FileDialogDetailedView, QObject::tr("Settings"), QKeySequence("Ctrl+,"));
    // Minimal monochrome fallbacks for desktops without an icon theme.
    auto toolbarIcon = [&](auto paint) {
        QPixmap pixmap(bar->iconSize() * 2);
        pixmap.fill(Qt::transparent);
        QPainter p(&pixmap);
        p.setWindow(-10, -10, 20, 20);
        p.setRenderHint(QPainter::Antialiasing);
        p.setPen(QPen(bar->palette().buttonText(), 1.7, Qt::SolidLine, Qt::RoundCap, Qt::RoundJoin));
        paint(p);
        p.end();
        return QIcon(pixmap);
    };
    if (!QIcon::hasThemeIcon("view-refresh"))
        refresh->setIcon(toolbarIcon([](QPainter &p) {
            p.drawArc(QRect(-7,-7,14,14), 40 * 16, 280 * 16);
            p.drawPolyline(QPolygon{{1,-4},{6,-4},{6,-9}});
        }));
    if (!QIcon::hasThemeIcon("configure"))
        preferences->setIcon(toolbarIcon([](QPainter &p) {
            p.drawEllipse(QPoint(), 3, 3);
            p.drawEllipse(QPoint(), 6, 6);
            for (int i = 0; i < 8; ++i) {
                p.drawLine(0, 6, 0, 8);
                p.rotate(45);
            }
        }));
    filter->addAction(QIcon::fromTheme("edit-find", toolbarIcon([](QPainter &p) {
        p.drawEllipse(QPoint(-2,-2), 5, 5);
        p.drawLine(2, 2, 7, 7);
    })), QLineEdit::LeadingPosition);
    auto split = new smallthingz::bettermail::MailSplitter;
    auto pages = new QStackedWidget;
    window.setCentralWidget(pages);
    bool unifiedMode = app.arguments().size() == 1;
    auto welcome = new QWidget;
    auto start = new QVBoxLayout(welcome);
    start->setSpacing(window.fontMetrics().height());
    start->addStretch();
    auto logo = new smallthingz::bettermail::MailLogo;
    start->addWidget(logo, 0, Qt::AlignHCenter);
    auto title = new QLabel(app.applicationName());
    auto font = window.font();
    font.setWeight(QFont::DemiBold);
    font.setPixelSize(window.fontMetrics().height() * 2);
    title->setFont(font);
    title->setAlignment(Qt::AlignCenter);
    start->addWidget(title);
    for (auto command : {connectAccount, directory, localDrafts, preferences}) {
        auto button = new QPushButton(command->text());
        button->setIcon(command->icon());
        button->setMinimumWidth(14 * unit);
        button->setSizePolicy(QSizePolicy::Preferred, QSizePolicy::Fixed);
        button->setFlat(false);
        button->setDefault(command == connectAccount);
        button->setEnabled(command->isEnabled());
        QObject::connect(command, &QAction::enabledChanged, button, &QPushButton::setEnabled);
        if (command == localDrafts) {
            button->setVisible(command->isVisible());
            QObject::connect(command, &QAction::changed, button, [button, command] { button->setVisible(command->isVisible()); });
        }
        QObject::connect(button, &QPushButton::clicked, command, &QAction::trigger);
        welcome->addAction(command);
        start->addWidget(button, 0, Qt::AlignHCenter);
    }
    start->addStretch();
    pages->addWidget(welcome);
    pages->setCurrentWidget(welcome);
    pages->addWidget(split);
    pages->addWidget(settings);
    bar->hide();
    bar->setContextMenuPolicy(Qt::PreventContextMenu);
    QObject::connect(pages, &QStackedWidget::currentChanged, bar, [pages, split, bar] {
        bar->setVisible(pages->currentWidget() == split);
    });
    auto sidebar = new QWidget;
    sidebar->setAutoFillBackground(true);
    sidebar->setBackgroundRole(QPalette::AlternateBase);
    auto sideLayout = new QVBoxLayout(sidebar);
    sideLayout->setContentsMargins(4, 4, 4, 4);
    sideLayout->setSpacing(3);
    auto accountNav = new QListWidget;
    accountNav->setObjectName("accountNav");
    accountNav->setAccessibleName(QObject::tr("Mailboxes"));
    accountNav->setFrameShape(QFrame::NoFrame);
    accountNav->viewport()->setBackgroundRole(QPalette::AlternateBase);
    accountNav->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    accountNav->setTextElideMode(Qt::ElideRight);
    accountNav->setMinimumWidth(9 * unit);
    accountNav->hide();
    sideLayout->addWidget(accountNav);
    auto heading = new QLabel(QObject::tr("Folders"));
    auto headingFont = window.font();
    headingFont.setWeight(QFont::DemiBold);
    heading->setFont(headingFont);
    heading->setContentsMargins(8, 0, 0, 0);
    heading->setMinimumHeight(unit + 6);
    sideLayout->addWidget(heading);
    auto rail = new QListView;
    sideLayout->addWidget(rail);
    rail->viewport()->setBackgroundRole(QPalette::AlternateBase);
    rail->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    rail->setMouseTracking(true);
    rail->setAccessibleName(QObject::tr("Folders"));
    rail->setModel(folders->model());
    rail->setEditTriggers(QAbstractItemView::NoEditTriggers);
    rail->setFrameShape(QFrame::NoFrame);
    rail->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    rail->setMinimumWidth(7 * unit);
    rail->setIconSize(QSize(unit + 2, unit + 2));
    rail->setSpacing(1);
    rail->setTextElideMode(Qt::ElideRight);
    auto feed = new QWidget;
    auto layout = new QVBoxLayout(feed);
    layout->setContentsMargins(0, 0, 0, 0);
    layout->setSpacing(0);
    auto controls = new QHBoxLayout;
    controls->setSpacing(8);
    controls->setContentsMargins(4, 4, 4, 4);
    folders->setMinimumHeight(unit + 6);
    controls->addWidget(folders, 2);
    auto mailboxName = new QLabel;
    if (unifiedMode) mailboxName->setText(QObject::tr("Unified Inbox"));
    mailboxName->setTextFormat(Qt::PlainText);
    mailboxName->setFont(headingFont);
    mailboxName->setContentsMargins(6, 0, 0, 0);
    mailboxName->setMinimumHeight(2 * unit);
    mailboxName->setSizePolicy(QSizePolicy::Ignored, QSizePolicy::Preferred);
    auto messageCount = new QLabel;
    messageCount->setContentsMargins(0, 0, 6, 0);
    controls->addWidget(mailboxName, 1);
    controls->addWidget(messageCount);
    layout->addLayout(controls);
    auto list = new MailSelection::MessageList;
    list->setAccessibleName(QObject::tr("Messages"));
    list->setFrameShape(QFrame::NoFrame);
    list->setSelectionMode(QAbstractItemView::ExtendedSelection);
    list->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    list->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    list->setTextElideMode(Qt::ElideRight);
    list->setUniformItemSizes(true);
    list->setMouseTracking(true);
    list->setItemDelegate(new smallthingz::bettermail::MessageRow<MailSettings>(list, *settings));
    // Use the ordinary message delegate for sender, date and subject.
    // The account remains visible even when the subject must be elided.
    struct UnifiedRow final : QStyledItemDelegate {
        const MailSettings &settings;
        smallthingz::bettermail::MessageRow<MailSettings> message;
        UnifiedRow(QObject *parent, const MailSettings &prefs)
            : QStyledItemDelegate(parent), settings(prefs), message(nullptr, prefs) {}
        QSize sizeHint(const QStyleOptionViewItem &o, const QModelIndex &index) const override {
            return message.sizeHint(o, index) + QSize(0, o.fontMetrics.lineSpacing() + 6);
        }
        void paint(QPainter *p, const QStyleOptionViewItem &o, const QModelIndex &index) const override {
            message.paint(p, o, index);
            const int h = o.fontMetrics.lineSpacing(), inset = qMax(3, h/3);
            const int avatar = settings.avatars() && o.rect.width()-2*inset >= 15*h ? 3*h : 0;
            const auto line = o.rect.adjusted(inset + avatar, o.rect.height()-h-6, -inset, -4);
            auto ink = o.palette.color(o.state & QStyle::State_Selected ? QPalette::HighlightedText : QPalette::Text);
            if (!(o.state & QStyle::State_Selected)) ink.setAlphaF(0.75);
            p->save();
            p->setPen(ink);
            p->setFont(o.font);
            p->drawText(QStyle::visualRect(o.direction, o.rect, line), Qt::AlignVCenter | Qt::AlignLeading,
                o.fontMetrics.elidedText(index.data(Qt::UserRole + 12).toString(), Qt::ElideRight, line.width()));
            p->restore();
        }
    };
    auto inboxRows = new QListWidget;
    inboxRows->setObjectName("inboxRows");
    inboxRows->setAccessibleName(QObject::tr("Unified Inbox"));
    inboxRows->setFrameShape(QFrame::NoFrame);
    inboxRows->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    inboxRows->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    inboxRows->setUniformItemSizes(true);
    inboxRows->setMouseTracking(true);
    inboxRows->setItemDelegate(new UnifiedRow(inboxRows, *settings));
    inboxRows->hide();
    auto reader = new MessageReader;
    reader->setReadOnly(true);
    reader->setAccessibleName(QObject::tr("Message"));
    reader->setFrameShape(QFrame::NoFrame);
    reader->document()->setDocumentMargin(1.4 * unit);
    reader->setTabChangesFocus(true);
    reader->setWordWrapMode(QTextOption::WrapAtWordBoundaryOrAnywhere);
    auto activity = new QWidget;
    activity->setFixedHeight(1);
    activity->setBackgroundRole(QPalette::Highlight);
    layout->addWidget(activity);
    layout->addWidget(list);
    layout->addWidget(inboxRows);
    split->addWidget(sidebar);
    split->addWidget(feed);
    auto readerPane = new QWidget;
    auto readerLayout = new QVBoxLayout(readerPane);
    readerLayout->setContentsMargins(0, 0, 0, 0);
    readerLayout->setSpacing(0);
    auto details = new MessageDetails;
    std::function<void()> forwardRefresh, formatRefresh, printRefresh;
    details->watchReaderWindow(&window);
    QObject::connect(pages, &QStackedWidget::currentChanged, details, [pages, split, details, &forwardRefresh, &formatRefresh, &printRefresh] {
        if (pages->currentWidget() != split) details->retireView();
        if (forwardRefresh) forwardRefresh();
        if (formatRefresh) formatRefresh();
        if (printRefresh) printRefresh();
    });
    readerLayout->addWidget(details);
    readerLayout->addWidget(reader, 1);
    split->addWidget(readerPane);
    split->setChildrenCollapsible(false);
    split->setHandleWidth(4);
    split->setStretchFactor(2, 1);
    feed->setMinimumWidth(210);
    reader->setMinimumWidth(240);
    QList<int> preferred{13 * unit, 25 * unit, 36 * unit};
    bool compact = false;
    bool reading = false;
    auto adjust = [&] {
        const bool narrow = window.width() < qMax(760, window.fontMetrics().averageCharWidth() * 95);
        const bool restore = compact && !narrow;
        const auto *focused = app.focusWidget();
        using MailDesktopLayout::containsFocus;
        if (narrow && !compact)
            reading = MailDesktopLayout::compactReading(reading, focused, feed, rail,
                readerPane, !reader->document()->isEmpty());
        compact = narrow;
        leftSpace->setVisible(!compact);
        rightSpace->setVisible(!compact);
        const bool showReader = compact && reading;
        const bool focusReader = showReader && feed->isVisible() &&
            (containsFocus(feed, focused) || containsFocus(rail, focused));
        const bool focusFeed = compact && !reading &&
            (containsFocus(readerPane, focused) || containsFocus(rail, focused));
        const bool focusRail = restore && containsFocus(folders, focused);
        back->setVisible(showReader);
        sidebar->setVisible(!compact || (!showReader && !accountNav->isHidden()));
        sidebar->setMaximumWidth(compact ? qMax(10 * unit, window.width() / 3) : QWIDGETSIZE_MAX);
        mailboxName->setVisible(!compact || unifiedMode);
        folders->setVisible(compact && !unifiedMode);
        heading->setVisible(!compact && !unifiedMode);
        rail->setVisible(!compact && !unifiedMode);
        inboxRows->setVisible(unifiedMode);
        list->setVisible(!unifiedMode);
        feed->setVisible(!showReader);
        const bool showPane = !compact || reading;
        if (!showPane && !readerPane->isHidden()) details->retireView();
        readerPane->setVisible(showPane);
        if (restore) split->setSizes(preferred);
        pages->updateGeometry();
        if (forwardRefresh) forwardRefresh();
        if (formatRefresh) formatRefresh();
        if (printRefresh) printRefresh();
        if (focusReader) reader->setFocus();
        if (focusFeed) (unifiedMode ? inboxRows : list)->setFocus();
        if (focusRail) rail->setFocus();
    };
    split->setSizes(preferred);
    QObject::connect(split, &QSplitter::splitterMoved, [&] {
        if (!compact) preferred = split->sizes();
    });
    auto escape = new QShortcut(QKeySequence(Qt::Key_Escape), readerPane);
    escape->setContext(Qt::WidgetWithChildrenShortcut);
    QObject::connect(escape, &QShortcut::activated, back, [back] {
        if (back->isVisible()) back->trigger();
    });
    QObject::connect(back, &QAction::triggered, [&] {
        reading = false;
        adjust();
        (unifiedMode ? inboxRows : list)->setFocus();
    });
    auto find = new QShortcut(QKeySequence::Find, &window);
    find->setKeys({QKeySequence::Find, QKeySequence("Ctrl+K")});
    QObject::connect(find, &QShortcut::activated, [&] {
        if (!split->isVisible() || !filter->isEnabled()) return;
        reading = false;
        adjust();
        filter->setFocus();
        filter->selectAll();
    });
    QProcess core;
    QJsonObject state;
    QJsonArray inboxAccounts;
    PreferenceSync preferenceSync(*settings, inboxAccounts, syncSettings);
    bool plainMode = false;
    quint64 mailboxEpoch = 0; // Account/folder replacement may return an identical-looking page.
    std::optional<MailSelection::RefreshReadReceipt> refreshRead;
    std::optional<MailSelection::RefreshFlagReceipt> refreshFlag;
    std::optional<MailSelection::RefreshFolderReceipt> refreshFolder;
    MailSelection::RefreshReadVisibility refreshVisibility(window, *list, refreshRead, &refreshFlag, &refreshFolder);
    const auto mailboxVisible = [&] {
        return pages->currentWidget() == split && MailSelection::mailboxActuallyVisible(window, *list);
    };
    const auto retireDepartedRead = [&] {
        if (refreshRead || refreshFlag) {
            const auto selected = MailSelection::rows(*list, state);
            MailSelection::retireDepartedRefreshRead(refreshRead, selected);
            MailSelection::retireDepartedRefreshFlag(refreshFlag, selected);
        }
    };
    settings->addCommand(connectAccount, QObject::tr("Add account"));
    settings->addCommand(directory, QObject::tr("Open Maildir"));
    settings->addCommand(localDrafts, localDrafts->text());
    settings->onTextSize = [reader, base = reader->font()](int percent) {
        auto font = base;
        if (font.pointSizeF() > 0) font.setPointSizeF(base.pointSizeF() * percent / 100.);
        else font.setPixelSize(qMax(1, qRound(base.pixelSize() * percent / 100.)));
        reader->setFont(font);
        reader->document()->setDefaultFont(font);
    };
    settings->onTextSize(settings->textPercent());
    QPointer<QWidget> previousFocus;
    QObject::connect(preferences, &QAction::triggered, [&] {
        if (pages->currentWidget() == settings) return;
        previousFocus = app.focusWidget();
        pages->setCurrentWidget(settings);
        settings->setAccounts(inboxAccounts, state.value("draftOwner").toObject());
        settings->openSettings();
    });
    QObject::connect(settings->back, &QPushButton::clicked, [&] {
        const bool mailbox = unifiedMode || state.value("rows").isArray();
        pages->setCurrentWidget(mailbox ? static_cast<QWidget *>(split) : welcome);
        if (mailbox) adjust(); // A refresh may have completed while settings hid the reader.
        if (previousFocus && previousFocus->isVisible()) previousFocus->setFocus();
    });
    for (const auto &key : {QKeySequence(Qt::Key_Escape), QKeySequence("Alt+Left")}) {
        auto leave = new QShortcut(key, settings);
        leave->setContext(Qt::WidgetWithChildrenShortcut);
        QObject::connect(leave, &QShortcut::activated, settings->back, &QPushButton::click);
    }
    QProcess *imageJob = nullptr;
    bool imageLimitedOnly = false;
    auto loadImages = [&](bool enabled) {
        if (enabled && imageLimitedOnly) {
            window.statusBar()->showMessage(QObject::tr("Some images were omitted by display limits."), 3500);
            return;
        }
        imageLimitedOnly = false;
        images->setText(QObject::tr("Load images"));
        images->setToolTip(QObject::tr("Load remote images for this message. Senders may see that you opened it."));
        const auto rich = state.value("rich").toString();
        images->setVisible(false);
        if (imageJob) {
            imageJob->kill();
            imageJob = nullptr;
        }
        if (plainMode || !rich.contains("<!--bm-image:")) return;
        auto job = imageJob = new QProcess(&window);
        const auto dir = QStandardPaths::writableLocation(QStandardPaths::CacheLocation);
        const QJsonObject request{{"action", "images"}, {"id", rich},
                                  {"path", QDir(dir).filePath("images")}, {"enabled", enabled}};
        QObject::connect(job, &QProcess::started, job, [job, request] {
            job->write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
            job->closeWriteChannel();
        });
        auto finish = [&, job, enabled] {
            job->deleteLater();
            if (job != imageJob) return;
            imageJob = nullptr;
            if (plainMode) return;
            const auto result = QJsonDocument::fromJson(job->readAllStandardOutput()).object();
            const auto html = result.value("html").toString();
            const bool limited = result.value("limited").toBool();
            const bool missing = result.value("missing").toBool() || (html.isEmpty() && !limited);
            imageLimitedOnly = limited && !missing;
            images->setVisible(missing || limited);
            if (imageLimitedOnly) {
                images->setText(QObject::tr("Images limited"));
                images->setToolTip(QObject::tr("Some images were omitted by display limits."));
            }
            if (enabled && (missing || limited))
                window.statusBar()->showMessage(missing && limited
                    ? QObject::tr("Some images could not be loaded or were omitted by display limits.")
                    : limited ? QObject::tr("Some images were omitted by display limits.")
                              : QObject::tr("Some images could not be loaded."), 3500);
            // Keep the source tokens in state for retries and flag-only updates.
            if (html.count("data:image/") > state.value("rich").toString().count("data:image/"))
                reader->showImages(html);
        };
        QObject::connect(job, &QProcess::finished, job, finish);
        QObject::connect(job, &QProcess::errorOccurred, job, [finish](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) finish();
        });
        job->start(core.program());
    };
    QObject::connect(images, &QAction::triggered, [&] { loadImages(true); });
    QString operation;
    QJsonObject offlineRead;
    bool remember = true;
    const auto launch = app.arguments().value(1);
    auto launchRequest = [&] {
        if (launch == "--compose") return QJsonObject{{"action", "compose"}};
        if (launch.startsWith("mailto:", Qt::CaseInsensitive))
            return QJsonObject{{"action", "mailto"}, {"path", launch}};
        return QJsonObject{{"action", "maildir"}, {"path", launch}};
    };
    bool busy = false;
    std::optional<MailSelection::LocalControlScope> localControls;
    const auto localControlsAvailable = [&](bool value) {
        return MailSelection::localControlsAvailable(value, localControls, operation == "renew" ? "refresh" : operation, state, mailboxEpoch);
    };
    MailPreview::Warm warmPreview;
    QTimer poll;
    poll.setSingleShot(true);
    auto cancelLogin = new QPushButton(QObject::tr("Cancel sign-in"), &window);
    window.statusBar()->addPermanentWidget(cancelLogin);
    cancelLogin->hide();
    auto continueLogin = [&](const QString &command) {
        operation = command;
        cancelLogin->setEnabled(false);
        core.write(QJsonDocument(QJsonObject{{"action", command}, {"remember", remember}}).toJson(QJsonDocument::Compact) + '\n');
    };
    QObject::connect(&poll, &QTimer::timeout, [&] { continueLogin("oauth-poll"); });
    QObject::connect(cancelLogin, &QPushButton::clicked, [&] {
        poll.stop();
        continueLogin("oauth-cancel");
    });
    auto activeRow = [&]() {
        auto rows = state.value("rows").toArray();
        auto index = state.value("selected").toInteger(-1);
        return index >= 0 && index < rows.size()
            ? rows.at(index).toObject() : QJsonObject{};
    };
    const QStringList archives{"archive", "archives", "all mail", "[gmail]/all mail", "[google mail]/all mail"};
    const QStringList junk{"spam", "junk", "junk email", "junk e-mail", "[gmail]/spam", "[google mail]/spam"};
    const QStringList bins{"trash", "deleted items", "bin", "[gmail]/trash", "[gmail]/bin", "[google mail]/trash"};
    auto folderName = [](const QJsonObject &folder) { return folder.value("name").toString().trimmed().toLower(); };
    auto destination = [&](const QStringList &names) {
        QJsonObject match;
        for (const auto entry : state.value("folders").toArray()) {
            const auto folder = entry.toObject();
            if (!names.contains(folderName(folder))) continue;
            if (!match.isEmpty()) return QJsonObject{};
            match = folder;
        }
        return match;
    };
    auto updateForwardAttachment = [&](bool readerSelected, bool value) {
        const auto originalPart = state.value("original").toObject();
        const auto originalSize = originalPart.value("size").toInteger(-1);
        const bool canForwardAttachment = readerSelected && originalPart.value("id").toInteger(-1)>0 &&
            originalSize>0 && originalSize<=12*1024*1024 &&
            MailDetails::readerVisible(*pages,*split,*readerPane);
        forwardAttachment->setVisible(canForwardAttachment);
        forwardAttachment->setEnabled(!value && canForwardAttachment);
    };
    auto updateFormat = [&](bool readerSelected, bool value) {
        const bool canFormat = readerSelected && !state.value("rich").toString().isEmpty() &&
            state.value("original").toObject().value("id").toInteger(-1) > 0 &&
            MailDetails::readerVisible(*pages, *split, *readerPane);
        format->setVisible(canFormat);
        format->setEnabled(!value && canFormat);
        format->setText(plainMode ? QObject::tr("Show HTML") : QObject::tr("Show plain text"));
    };
    auto updatePrint = [&](bool readerSelected, bool value) {
        const bool visible = readerSelected && MailDetails::readerVisible(*pages, *split, *readerPane);
        print->setVisible(visible);
        print->setEnabled(localControlsAvailable(value) && visible && reader->printReady());
    };
    struct Move { QJsonArray keys; QString destination; quint64 epoch; bool reading; };
    QQueue<Move> moves;
    bool committing = false, closing = false;
    std::optional<MailSelection::RefreshFolderReceipt> afterMoves;
    QTimer undoTime;
    undoTime.setSingleShot(true);
    auto toast = new QWidget;
    auto toastLayout = new QHBoxLayout(toast);
    toastLayout->setContentsMargins(4, 0, 4, 0);
    auto notice = new QLabel;
    notice->setTextFormat(Qt::PlainText);
    auto undo = new QPushButton(QObject::tr("Undo"));
    auto dismiss = new QToolButton;
    dismiss->setIcon(app.style()->standardIcon(QStyle::SP_TitleBarCloseButton));
    dismiss->setAccessibleName(QObject::tr("Dismiss"));
    toastLayout->addWidget(notice);
    toastLayout->addWidget(undo);
    toastLayout->addWidget(dismiss);
    window.statusBar()->addPermanentWidget(toast);
    toast->hide();
    auto removed = [&](const QJsonValue &key) {
        return std::any_of(moves.cbegin(), moves.cend(), [&](const Move &m) {
            return m.epoch == mailboxEpoch && m.keys.contains(key);
        });
    };
    auto hidden = [&](QListWidgetItem *item) {
        return removed(item->data(MailSelection::StableKeyRole).toString()) ||
            !item->text().contains(filter->text(), Qt::CaseInsensitive);
    };
    auto background = [&] { return operation == "refresh" || operation == "renew" || committing; };
    std::function<void()> drainMoves;
    QString inboxKey;
    int refreshAccount = -1;
    bool syncingInbox = false;
    QJsonObject previewOwner, previewAccount;
    QString previewKey;
    QProcess *previewJob = nullptr;
    auto stopPreview = [&] {
        if (auto job = std::exchange(previewJob, nullptr)) {
            job->disconnect();
            if (job->state() == QProcess::NotRunning) job->deleteLater();
            else {
                QObject::connect(job, &QProcess::finished, job, &QObject::deleteLater);
                job->kill();
            }
        }
    };
    auto leavePreview = [&] {
        if (!syncingInbox) return;
        stopPreview();
        previewKey.clear();
        previewOwner = previewAccount;
    };
    QObject::connect(back, &QAction::triggered, leavePreview);
    QObject::connect(find, &QShortcut::activated, leavePreview);
    auto accountAt = [&](int index) {
        return inboxAccounts.at(index).toObject().value("owner").toObject();
    };
    auto filterInbox = [&] {
        int count = 0;
        for (int i = 0; i < inboxRows->count(); ++i) {
            auto item = inboxRows->item(i);
            const bool match = previewAccount.isEmpty() || accountAt(item->data(Qt::UserRole).toInt()) == previewAccount;
            if (match) ++count;
            item->setHidden(!match || !item->text().contains(filter->text(), Qt::CaseInsensitive));
        }
        messageCount->setText(QObject::tr("%1 loaded").arg(count));
    };
    bool canCompose = false;
    auto updateCompose = [&] { compose->setEnabled(pages->currentWidget() == split && canCompose); };
    QObject::connect(pages, &QStackedWidget::currentChanged, compose, updateCompose);
    auto pending = [&](bool value) {
        const bool browse = (!value || syncingInbox) && moves.isEmpty();
        accountNav->setEnabled(browse);
        inboxRows->setAttribute(Qt::WA_TransparentForMouseEvents, !browse);
        if (value && !busy) localControls = MailSelection::captureLocalControls(operation == "renew" ? "refresh" : operation, state, mailboxEpoch);
        else if (!value) { localControls.reset(); refreshFlag.reset(); refreshFolder.reset(); }
        busy = value;
        const bool localPresentation = committing || operation == "renew" || MailSelection::mailboxPresentationAvailable(value, operation, state);
        activity->setAutoFillBackground(value && background());
        if (!value && (!moves.isEmpty() || afterMoves || closing)) QTimer::singleShot(0, &window, drainMoves);
        for (auto command : {connectAccount, directory}) command->setEnabled(!value && moves.isEmpty());
        for (auto command : {exportCredentials, exportEncryptedCredentials})
            command->setEnabled(!value && state.value("live").toBool() && !accountAddress.isEmpty());
        preferences->setEnabled(localControlsAvailable(value));
        const bool folderNavigation = !value || (background() && mailboxVisible());
        folders->setEnabled(folderNavigation);
        rail->setEnabled(folderNavigation);
        filter->setEnabled(localPresentation || syncingInbox);
        list->setAttribute(Qt::WA_TransparentForMouseEvents, !localPresentation);
        refresh->setEnabled(!value && (unifiedMode || state.value("rows").isArray()));
        canCompose = unifiedMode ? !value && !inboxAccounts.isEmpty() : localPresentation || operation == "read";
        updateCompose();
        localDrafts->setVisible(!state.value("draftOwner").toObject().isEmpty() || (unifiedMode && !inboxAccounts.isEmpty()));
        localDrafts->setEnabled(!value && localDrafts->isVisible());
        const auto selected = MailSelection::rows(*list, state);
        const bool hasSelection = !selected.isEmpty();
        const bool readerSelected = MailSelection::matchesReader(selected, activeRow());
        const bool queueFlag = value && operation == "refresh" && localControlsAvailable(value) &&
            mailboxVisible() && !refreshFlag && MailSelection::refreshFlagAvailable(state, selected);
        for (auto control : {star, seen}) {
            control->setVisible(hasSelection);
            control->setEnabled(hasSelection && (!value || queueFlag));
        }
        refile->setVisible(hasSelection && state.value("folders").toArray().size() > 1);
        const auto current = folderName(state.value("folders").toArray().at(state.value("folder").toInt(-1)).toObject());
        copyTo->setVisible(refile->isVisible());
        copyTo->setEnabled(!value && copyTo->isVisible());
        updatePrint(readerSelected, value);
        archive->setVisible(hasSelection && !archives.contains(current) && !destination(archives).isEmpty());
        spam->setVisible(hasSelection && !junk.contains(current) && !destination(junk).isEmpty());
        archive->setEnabled(localPresentation && archive->isVisible());
        spam->setEnabled(localPresentation && spam->isVisible());
        trash->setVisible(hasSelection && !bins.contains(current) && state.value("trash").toBool());
        refile->setEnabled(localPresentation && refile->isVisible());
        trash->setEnabled(localPresentation && trash->isVisible());
        original->setVisible(readerSelected && state.value("original").toObject().contains("id"));
        original->setEnabled(!value && original->isVisible());
        files->setVisible(readerSelected && !state.value("files").toArray().isEmpty());
        files->setEnabled(!value && files->isVisible());
        updateFormat(readerSelected, value);
        images->setEnabled(!value && readerSelected && !plainMode);
        if (plainMode) images->setVisible(false);
        details->setEnabled(localPresentation && readerSelected);
        const bool allStarred = MailSelection::allFlagged(selected, "star");
        star->setText(allStarred ? QObject::tr("Remove star") : QObject::tr("Star"));
        star->setChecked(allStarred);
        star->setIconText(allStarred ? QStringLiteral("★") : QStringLiteral("☆"));
        seen->setText(MailSelection::allFlagged(selected, "read") ? QObject::tr("Mark unread") : QObject::tr("Mark read"));
        reply->setVisible(readerSelected && state.value("reply").toBool());
        replyAll->setVisible(readerSelected && !state.value("replyAllFields").toObject().isEmpty() &&
                            state.value("replyAllFields") != state.value("replyFields"));
        reply->setText(replyAll->isVisible() ? QObject::tr("Reply to sender") : QObject::tr("Reply"));
        replyAll->setEnabled(localPresentation && replyAll->isVisible());
        forward->setVisible(readerSelected);
        forward->setEnabled(localPresentation && readerSelected);
        updateForwardAttachment(readerSelected,value);
        older->setVisible(!unifiedMode && state.value("older").toBool());
        newer->setVisible(!unifiedMode && state.value("newer").toBool());
        reply->setEnabled(localPresentation && reply->isVisible());
        older->setEnabled(!value && moves.isEmpty() && state.value("older").toBool());
        newer->setEnabled(!value && moves.isEmpty() && state.value("newer").toBool());
    };
    auto readerSelectionMatches = [&] { return MailSelection::matchesReader(MailSelection::rows(*list, state), activeRow()); };
    forwardRefresh = [&] { updateForwardAttachment(readerSelectionMatches(),busy); };
    formatRefresh = [&] { updateFormat(readerSelectionMatches(), busy); };
    printRefresh = [&] { updatePrint(readerSelectionMatches(), busy); };
    reader->onPrintReadinessChanged = printRefresh;
    QObject::connect(list, &QListWidget::itemSelectionChanged, [&] {
        // Internal reconciliation blocks this signal; local departure does not.
        retireDepartedRead();
        if (core.state() == QProcess::Running) pending(busy);
    });
    QObject::connect(filter, &QLineEdit::textChanged, [&] {
        if (unifiedMode) return filterInbox();
        {
            const QSignalBlocker block(list);
            for (int i = 0; i < list->count(); ++i) {
                auto item = list->item(i);
                const bool hide = hidden(item);
                if (hide) item->setSelected(false);
                item->setHidden(hide);
            }
        }
        retireDepartedRead();
        if (core.state() == QProcess::Running) pending(busy);
    });
    auto labelMessage = [&](QListWidgetItem *item, const QLocale &locale, const QDate &today) {
        const auto mode = settings->dateMode();
        MailListPresentation::refresh(*item, settings->correspondentNames(), mode, true, locale, today);
        const auto timestamp = item->data(MailListPresentation::TimestampRole);
        if (timestamp.isValid() && mode == MailListPresentation::DateMode::Contextual) {
            const auto time = QDateTime::fromMSecsSinceEpoch(timestamp.toLongLong());
            if (time.date() == today) item->setData(MailListPresentation::StampRole,
                locale.toString(time.time(), locale.timeFormat(QLocale::ShortFormat).remove(":ss")));
        }
    };
    settings->onListChange = [&](bool relabel, bool relayout) {
        if (relabel) {
            const QSignalBlocker block(list);
            const QLocale locale;
            const auto today = QDate::currentDate();
            const auto labels = settings->accountLabels(inboxAccounts);
            for (int i = 0; i < labels.size() && i + 1 < accountNav->count(); ++i)
                accountNav->item(i + 1)->setText(labels.at(i));
            for (int i = 0; i < inboxRows->count(); ++i) {
                auto item = inboxRows->item(i);
                item->setData(Qt::UserRole + 12, labels.value(item->data(Qt::UserRole).toInt()));
                labelMessage(item, locale, today);
                const auto suffix = "\n" + item->data(Qt::UserRole + 12).toString();
                item->setText(item->text() + suffix);
                item->setData(Qt::AccessibleTextRole, item->data(Qt::AccessibleTextRole).toString() + suffix);
                item->setToolTip(Qt::convertFromPlainText(item->text()));
            }
            if (unifiedMode) filterInbox();
            for (int i = 0; i < list->count(); ++i) {
                auto *item = list->item(i);
                labelMessage(item, locale, today);
                const bool hide = hidden(item);
                if (hide) item->setSelected(false);
                item->setHidden(hide);
            }
        }
        if (relabel) retireDepartedRead();
        if (relayout) static_cast<QAbstractItemView *>(list)->doItemsLayout();
        list->viewport()->update();
        if (relabel && core.state() == QProcess::Running) pending(busy);
    };
    auto writeRequest = [&](const QJsonObject &request) {
        core.write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
    };
    // One history page in flight. Its reply never owns a foreground action.
    QQueue<QJsonObject> history;
    QJsonObject downloading;
    QTimer historyTimer;
    historyTimer.setSingleShot(true);
    auto queueHistory = [&](const QJsonObject &owner, int page) {
        if (owner.isEmpty() || page < 1) return;
        for (const auto &job : std::as_const(history))
            if (job.value("id") == owner) return;
        history.enqueue({{"action","backfill"},{"id",owner},{"page",page}});
        if (!historyTimer.isActive()) historyTimer.start(60);
    };
    QObject::connect(&historyTimer, &QTimer::timeout, &window, [&] {
        if (history.isEmpty() || !downloading.isEmpty() || core.state() != QProcess::Running) return;
        if (busy || closing || !moves.isEmpty()) { historyTimer.start(250); return; }
        downloading = history.dequeue();
        writeRequest(downloading);
    });
    QTimer syncTimer;
    syncTimer.setSingleShot(true);
    QString queuedOwner;
    quint64 queuedGeneration = 0;
    QObject::connect(&syncTimer, &QTimer::timeout, &window, [&] {
        if (queuedGeneration != accountGeneration || core.state() != QProcess::Running ||
            queuedOwner != syncSettings.value(syncOwnerKey).toString()) {
            return;
        }
        if (busy || QApplication::activeModalWidget()) {
            syncTimer.start(250);
            return;
        }
        operation = "centeral-credential-publish";
        pending(true);
        writeRequest({{"action", operation}, {"automatic", true}, {"account", queuedOwner}});
    });
    QTimer discoverAccounts;
    discoverAccounts.setSingleShot(true);
    int retryDelay = 2000;
    const bool reportStartup = qEnvironmentVariableIntValue("BETTERMAIL_STARTUP_REPORT") == 1;
    QObject::connect(&discoverAccounts, &QTimer::timeout, &window, [&] {
        if (closing || core.state() != QProcess::Running || centeralImportActive) return;
        if (busy || !moves.isEmpty() || QApplication::activeModalWidget() || editor.isVisible() ||
            pages->currentWidget() == settings || reading) {
            discoverAccounts.start(1000);
            return;
        }
        syncingInbox = unifiedMode;
        operation = "centeral-credential-import";
        pending(true);
        writeRequest({{"action", operation}, {"automatic", true},
                      {"account", syncSettings.value(syncOwnerKey).toString()}});
    });
    auto resume = [&](QJsonObject request) {
        const auto owner = state.value("owner").toArray();
        if (state.value("liveConnection").toBool()) {
            writeRequest({{"action", "resume"}, {"liveConnection", true}, {"changes", request}});
            return;
        }
        if (owner.at(0).toString() == "maildir") {
            pending(false);
            window.statusBar()->showMessage(QObject::tr("Offline. Open Maildir to reconnect."));
            if (request.value("action") != "read") directory->trigger();
            return;
        }
        writeRequest({{"action", "resume"}, {"savedLogin", true}, {"changes", request}});
    };
    DraftStorageStartup draftStorage;
    struct BatchReceipt { QJsonObject page; QJsonArray keys; quint64 epoch; };
    std::optional<BatchReceipt> batchReceipt;
    // Leaving the mailbox or compact reader cancels an outstanding click.
    QObject::connect(pages, &QStackedWidget::currentChanged, [&] { refreshRead.reset(); refreshFlag.reset(); refreshFolder.reset(); });
    QObject::connect(back, &QAction::triggered, [&] { refreshRead.reset(); refreshFlag.reset(); refreshFolder.reset(); });
    std::optional<MailDetails::HeaderReceipt> headerReceipt, forwardReceipt, formatReceipt;
    auto send = [&](QString command, QJsonValue id = QJsonValue(), QString path = QString(), QJsonArray batchKeys = {}) {
        if (busy || core.state() != QProcess::Running ||
            (command == "submit" && editor.attachmentsPending()) ||
            (command == "batch" && (batchKeys.isEmpty() || (!committing && batchKeys != MailSelection::keys(MailSelection::rows(*list, state)))))) return;
        operation = command;
        refreshRead.reset();
        refreshFlag.reset();
        refreshFolder.reset();
        if (command == "batch") batchReceipt = BatchReceipt{state, batchKeys, mailboxEpoch};
        else batchReceipt.reset();
        if (command != "message-source" || path != "headers") headerReceipt.reset();
        if (command != "message-source" || path != "forward-attachment") forwardReceipt.reset();
        if (command != "message-source" || path != "plain") formatReceipt.reset();
        pending(true);
        QJsonObject request{{"action", command}, {"id", id}, {"path", path}, {"folder", state.value("folder")}};
        if ((command == "connect" || command == "restore") && !centeralImportActive)
            request["remember"] = remember;
        if (command == "cache") {
            draftStorage.applyFirstCache(request);
            if (id.isNull()) {
                request["startup"] = true;
                request["cachedInboxes"] = cachedInboxes();
            }
            if (id.isObject()) request["changes"] = QJsonObject{{"inbox", true}};
        }
        if (command == "read") {
            request["key"] = state.value("rows").toArray().at(id.toInt()).toObject().value("key");

        }
        if (state.value("cached").toBool() &&
            (command == "read" || command == "folder" || command == "older" || command == "newer"))
            offlineRead = request;
        if (state.value("cached").toBool() && command == "refresh")
            return resume(request);
        if (command == "star" || command == "seen") {
            auto row = activeRow();
            request["key"] = row.value("key");
            request["enabled"] = !row.value(command == "star" ? "star" : "read").toBool();
        }
        if (command == "batch") {
            request["changes"] = QJsonObject{{"destination", id}};
            request["id"] = batchKeys;
        }
        if (state.value("cached").toBool() && (command == "star" || command == "seen" || command == "batch"))
            return resume(request);
        if (command == "submit") {
            request["changes"] = editor.message();
            editor.beginSaving();
        }
        core.write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
    };
    std::function<void()> importNextCenteralAccount;
    importNextCenteralAccount = [&] {
        if (!centeralImportActive || busy || core.state() != QProcess::Running) return;
        if (centeralImportQueue.isEmpty()) {
            centeralImportActive = false;
            if (centeralImportOwner == syncSettings.value(syncOwnerKey).toString())
                syncSettings.setValue(inboxRosterKey(), confirmedInboxes);
            centeralImportOwner.clear();
            operation = "cache";
            pending(true);
            writeRequest({{"action", operation}, {"startup", true}, {"cachedInboxes", cachedInboxes()},
                          {"path", QStandardPaths::writableLocation(QStandardPaths::CacheLocation)}});
            return;
        }
        remember = false;
        const auto record = centeralImportQueue.takeAt(0).toObject();
        if (record.contains("refresh")) send("restore", record);
        else {
            pendingAddress = record.value("user").toString();
            send("connect", record);
        }
    };
    enum class DraftMode { None, List, Open, SaveClose, Discard, BeforeSend, Sent };
    DraftMode draftMode = DraftMode::None;
    QJsonObject draftRequestOwner, draftRequestReceipt;
    QJsonValue pendingSubmit;
    auto openEditor = [&](const QJsonObject &fields, const QJsonObject &receipt = QJsonObject{}) {
        if (!editor.edit(fields, state.value("draftOwner").toObject(), receipt))
            window.statusBar()->showMessage(QObject::tr("Composer attachment data is invalid"), 3500);
    };
    auto beginDraft = [&](DraftMode mode, const QJsonObject &owner, const QJsonObject &receipt = QJsonObject{}) {
        if ((mode==DraftMode::SaveClose || mode==DraftMode::BeforeSend) && editor.attachmentsPending()) return false;
        if (busy || owner.isEmpty() || owner != state.value("draftOwner").toObject() ||
            core.state() != QProcess::Running) return false;
        const auto command = mode == DraftMode::List ? QString("draft-list") :
            mode == DraftMode::Open ? QString("draft-read") :
            mode == DraftMode::Discard || mode == DraftMode::Sent ? QString("draft-delete") : QString("draft-save");
        QJsonObject request{{"action", command}, {"owner", owner}};
        if (!receipt.isEmpty()) {
            request["id"] = receipt.value("id");
            request["revision"] = receipt.value("revision");
        }
        if (mode == DraftMode::SaveClose || mode == DraftMode::BeforeSend) {
            auto fields = editor.message();
            if (mode == DraftMode::BeforeSend) fields["uncertain"] = true;
            request["changes"] = fields;
            if (receipt.isEmpty()) request["createToken"] = editor.draftCreateToken();
        }
        draftMode = mode;
        draftRequestOwner = owner;
        draftRequestReceipt = receipt;
        batchReceipt.reset();
        headerReceipt.reset();
        forwardReceipt.reset();
        formatReceipt.reset();
        operation = command;
        pending(true);
        if (mode != DraftMode::List && mode != DraftMode::Open) editor.beginSaving();
        writeRequest(request);
        return true;
    };
    auto submitEditor = [&](const QJsonValue &login,quint64 token) {
        if (!editor.submissionAvailable(token)) return;
        if (editor.draftSaveUnconfirmed()) {
            editor.finishSaving(QObject::tr("Local draft save unconfirmed. Save again or check Recover drafts in Settings before sending."));
            return;
        }
        if (!editor.draftOwner().isEmpty() && editor.draftOwner() != state.value("draftOwner").toObject()) {
            editor.finishSaving(QObject::tr("Draft account changed. Reopen the account."));
            return;
        }
        if (editor.draftReceipt().isEmpty()) { editor.markUncertain(); send("submit", login); return; }
        pendingSubmit = login;
        if (!beginDraft(DraftMode::BeforeSend, editor.draftOwner(), editor.draftReceipt())) {
            pendingSubmit = {};
            editor.finishSaving(QObject::tr("Draft account changed. Reopen the account."));
        }
    };
    editor.saveLocal = [&] {
        if (editor.attachmentsPending()) return;
        if (!beginDraft(DraftMode::SaveClose, editor.draftOwner(), editor.draftReceipt()))
            editor.finishSaving(QObject::tr("Local drafts unavailable for this account"));
    };
    editor.discardLocal = [&] {
        if (!beginDraft(DraftMode::Discard, editor.draftOwner(), editor.draftReceipt()))
            editor.finishSaving(QObject::tr("Local draft could not be discarded"));
    };
    const auto mailCache = QStandardPaths::writableLocation(QStandardPaths::CacheLocation);
    QAction *awaitingOwner = nullptr;
    auto startDraft = [&](QAction *command) {
        if (unifiedMode && state.value("draftOwner").toObject().isEmpty()) {
            if (busy || inboxAccounts.isEmpty()) return;
            awaitingOwner = command;
            send("cache", inboxAccounts.first().toObject().value("owner"), mailCache);
        } else if (command == compose) openEditor({});
        else beginDraft(DraftMode::List, state.value("draftOwner").toObject());
    };
    QObject::connect(localDrafts, &QAction::triggered, [&] { startDraft(localDrafts); });
    QString savePath;
    QJsonObject requestedFile;
    auto visibleReaderSelected = [&] {
        return MailDetails::readerVisible(*pages, *split, *readerPane) && readerSelectionMatches();
    };
    details->onCompose = [&](const QString &address) {
        if ((!busy || background()) && visibleReaderSelected() && !address.isEmpty())
            openEditor({{"to", address}}); // Explicit prefill only; never submit mail.
    };
    QObject::connect(forwardAttachment, &QAction::triggered, [&] {
        const auto originalPart = state.value("original").toObject();
        const auto id = originalPart.value("id");
        const auto size = originalPart.value("size").toInteger(-1);
        const MailDetails::HeaderReceipt receipt{id,state,mailboxEpoch,details->viewEpoch()};
        if (busy || size<=0 || size>12*1024*1024 ||
            !MailDetails::admitsHeaders(receipt,state,mailboxEpoch,details->viewEpoch(),visibleReaderSelected())) return;
        QMessageBox prompt(QMessageBox::Question, QObject::tr("Forward original as attachment?"),
            QObject::tr("The attached .eml includes the original headers and all original attachments. Choose recipients in the composer; nothing is sent now."),
            QMessageBox::Cancel,&window);
        auto *proceed=prompt.addButton(QObject::tr("Continue to composer"),QMessageBox::AcceptRole);
        prompt.setDefaultButton(QMessageBox::Cancel);
        prompt.exec();
        if (prompt.clickedButton()!=proceed || busy || core.state()!=QProcess::Running ||
            !MailDetails::admitsHeaders(receipt,state,mailboxEpoch,details->viewEpoch(),visibleReaderSelected())) return;
        forwardReceipt=receipt;
        send("message-source",id,"forward-attachment");
    });
    QObject::connect(format, &QAction::triggered, [&] {
        if (busy || core.state() != QProcess::Running || !visibleReaderSelected() || state.value("rich").toString().isEmpty()) return;
        const auto id = state.value("original").toObject().value("id");
        const MailDetails::HeaderReceipt receipt{id, state, mailboxEpoch, details->viewEpoch()};
        if (!MailDetails::admitsHeaders(receipt, state, mailboxEpoch, details->viewEpoch(), visibleReaderSelected())) return;
        if (plainMode) {
            plainMode = false;
            reader->display(state);
            loadImages(false); // Only already cached remote resources, no network.
            pending(false);
            return;
        }
        formatReceipt = receipt;
        send("message-source", id, "plain");
    });
    details->onHeaders = [&](const QJsonValue &id) {
        const MailDetails::HeaderReceipt receipt{id, state, mailboxEpoch, details->viewEpoch()};
        if (busy || core.state() != QProcess::Running ||
            !MailDetails::admitsHeaders(receipt, state, mailboxEpoch, details->viewEpoch(), visibleReaderSelected())) return;
        headerReceipt = receipt;
        send("message-source", id, "headers");
    };
    // One admitted attachment receipt at a time. Never keep a batch of
    // decoded attachments resident or allow a stale sheet to address new mail.
    enum class AttachmentMode { ExplicitSave, UniqueSave, Open };
    struct AttachmentRequest {
        QJsonObject part;
        QString path;
        AttachmentMode mode;
        bool message = false;
    };
    QQueue<AttachmentRequest> attachmentQueue;
    std::optional<AttachmentRequest> attachmentActive;
    std::optional<MailAttachments::Receipt> attachmentOrigin;
    int attachmentCompleted = 0, attachmentTotal = 0;
    std::unique_ptr<QTemporaryDir> openedAttachments;
    auto startAttachment = [&] {
        attachmentActive = attachmentQueue.dequeue();
        operation = "attachment";
        writeRequest({{"action", "attachment"}, {"id", attachmentActive->part.value("id")}});
    };
    auto captureAttachmentView = [&] {
        return MailAttachments::Receipt{state, mailboxEpoch, details->viewEpoch()};
    };
    auto attachmentViewCurrent = [&](const MailAttachments::Receipt &origin) {
        return MailAttachments::admitsView(origin, state, mailboxEpoch, details->viewEpoch(), visibleReaderSelected());
    };
    auto startAttachments = [&](QQueue<AttachmentRequest> requests, const MailAttachments::Receipt &origin) {
        if (requests.isEmpty() || busy || !attachmentViewCurrent(origin) ||
            core.state() != QProcess::Running) return;
        attachmentOrigin = origin;
        attachmentQueue = std::move(requests);
        attachmentCompleted = 0;
        attachmentTotal = attachmentQueue.size();
        pending(true);
        startAttachment();
    };
    auto savePart = [&](const QJsonObject &part, bool message, const MailAttachments::Receipt &origin) {
        if (busy || !part.contains("id") || !attachmentViewCurrent(origin)) return;
        const QDir downloads(QStandardPaths::writableLocation(QStandardPaths::DownloadLocation));
        QFileDialog picker(&window, message ? original->text() : QObject::tr("Save attachment"), downloads.path());
        picker.setAcceptMode(QFileDialog::AcceptSave);
        if (message) {
            picker.setNameFilter(QObject::tr("Email message (*.eml)"));
            picker.setDefaultSuffix("eml");
        }
        picker.selectFile(message ? "message.eml" : MailAttachments::safeName(part.value("name").toString()));
        if (picker.exec() != QDialog::Accepted || picker.selectedFiles().isEmpty()) return;
        QQueue<AttachmentRequest> requests;
        requests.enqueue({part, picker.selectedFiles().first(), AttachmentMode::ExplicitSave, message});
        startAttachments(std::move(requests), origin);
    };
    QObject::connect(original, &QAction::triggered, [&] {
        const auto origin = captureAttachmentView();
        savePart(origin.page.value("original").toObject(), true, origin);
    });
    QObject::connect(files, &QAction::triggered, [&] {
        if (busy || !visibleReaderSelected() || core.state() != QProcess::Running) return;
        const auto origin = captureAttachmentView();
        const auto parts = origin.page.value("files").toArray();
        const auto selected = MailAttachments::choose(&window, parts);
        if (selected.choice == MailAttachments::Choice::Cancelled || busy || !attachmentViewCurrent(origin)) return;
        if (selected.choice == MailAttachments::Choice::SaveAll) {
            const auto directory = QFileDialog::getExistingDirectory(&window, QObject::tr("Save all attachments"),
                QStandardPaths::writableLocation(QStandardPaths::DownloadLocation));
            if (directory.isEmpty()) return;
            QQueue<AttachmentRequest> requests;
            for (const auto &entry : parts) {
                const auto part = entry.toObject();
                if (!part.contains("id")) return;
                requests.enqueue({part, directory, AttachmentMode::UniqueSave});
            }
            startAttachments(std::move(requests), origin);
            return;
        }
        if (selected.row < 0 || selected.row >= parts.size()) return;
        const auto part = parts.at(selected.row).toObject();
        if (!part.contains("id")) return;
        if (selected.choice == MailAttachments::Choice::Save) {
            savePart(part, false, origin);
        } else if (selected.choice == MailAttachments::Choice::Open) {
            if (!openedAttachments) openedAttachments = std::make_unique<QTemporaryDir>(
                QDir(QStandardPaths::writableLocation(QStandardPaths::TempLocation)).filePath("bettermail-open-XXXXXX"));
            if (!openedAttachments->isValid()) {
                window.statusBar()->showMessage(QObject::tr("Could not create a private temporary file."), 3500);
                return;
            }
            QQueue<AttachmentRequest> requests;
            requests.enqueue({part, openedAttachments->path(), AttachmentMode::Open});
            startAttachments(std::move(requests), origin);
        }
    });
    QObject::connect(print, &QAction::triggered, [&] {
        if (!localControlsAvailable(busy) || !visibleReaderSelected()) return;
        const auto document = reader->capturePrint();
        if (!document) {
            window.statusBar()->showMessage(QObject::tr("Message is still rendering. Try printing again shortly."), 3500);
            return;
        }
        const auto origin = state;
        const auto epoch = mailboxEpoch;
        const auto viewEpoch = details->viewEpoch();
        QPrinter printer(QPrinter::HighResolution);
        printer.setDocName(activeRow().value("subject").toString().simplified());
        QPrintDialog dialog(&printer, &window);
        dialog.setOption(QAbstractPrintDialog::PrintSelection, document->hasSelection());
        if (dialog.exec() != QDialog::Accepted) return;
        if (origin != state || epoch != mailboxEpoch || viewEpoch != details->viewEpoch() ||
            !localControlsAvailable(busy) || !visibleReaderSelected() || !reader->admitsPrint(*document)) {
            window.statusBar()->showMessage(QObject::tr("Message or selection changed. Review it and print again."), 5000);
            return;
        }
        reader->print(&printer);
    });
    auto restoreMove = [&](const Move &move) {
        if (move.epoch != mailboxEpoch) return;
        const QSignalBlocker block(list);
        const bool select = list->selectedItems().isEmpty();
        for (int i = 0; i < list->count(); ++i) {
            auto *item = list->item(i);
            if (!move.keys.contains(item->data(MailSelection::StableKeyRole).toString())) continue;
            item->setHidden(hidden(item));
            if (select && !item->isHidden()) item->setSelected(true);
        }
        if (move.keys.contains(activeRow().value("key"))) {
            details->bind(state, accountAddress);
            reader->display(state);
            reading = select && move.reading;
            adjust();
        }
    };
    drainMoves = [&] {
        if (busy || committing || (moves.size() == 1 && undoTime.isActive())) return;
        if (moves.isEmpty()) {
            if (closing) {
                closing = false;
                window.close();
            } else if (afterMoves) {
                const auto target = std::exchange(afterMoves, std::nullopt);
                const auto id = MailSelection::admitRefreshFolder(*target, state, mailboxEpoch, mailboxVisible(), busy);
                if (id) {
                    filter->clear();
                    send("folder", *id);
                }
            }
            return;
        }
        const auto &move = moves.head();
        const bool trashMove = move.destination.isEmpty();
        const auto target = MailSelection::uniqueFolderId(state.value("folders").toArray(), move.destination);
        QSet<QString> current;
        for (const auto row : state.value("rows").toArray()) current.insert(row.toObject().value("key").toString());
        const bool valid = move.epoch == mailboxEpoch &&
            (trashMove ? state.value("trash").toBool() : target && *target != state.value("folder").toInteger()) &&
            std::all_of(move.keys.cbegin(), move.keys.cend(), [&](const auto key) { return current.contains(key.toString()); });
        if (!valid || core.state() != QProcess::Running) {
            closing = false;
            afterMoves.reset();
            restoreMove(moves.dequeue());
            pending(false);
            window.statusBar()->showMessage(QObject::tr("Move canceled. Mailbox changed."), 4000);
            return;
        }
        if (state.value("cached").toBool() && state.value("owner").toArray().at(0).toString() == "maildir") {
            closing = false;
            afterMoves.reset();
            restoreMove(moves.dequeue());
            pending(false);
            window.statusBar()->showMessage(QObject::tr("Open Maildir to reconnect."), 4000);
            return;
        }
        committing = true;
        send("batch", target ? QJsonValue(*target) : QJsonValue(), trashMove ? "trash" : "move", move.keys);
    };
    auto commitNow = [&] {
        undoTime.stop();
        toast->hide();
        drainMoves();
    };
    window.deferClose = [&] {
        if (moves.isEmpty()) return false;
        closing = true;
        commitNow();
        return true;
    };
    QObject::connect(&undoTime, &QTimer::timeout, &window, commitNow);
    QObject::connect(dismiss, &QToolButton::clicked, &window, commitNow);
    QObject::connect(undo, &QPushButton::clicked, &window, [&] {
        if (!undoTime.isActive() || moves.isEmpty()) return;
        undoTime.stop();
        toast->hide();
        restoreMove(moves.takeLast());
        pending(busy);
    });
    auto transferMessage = [&](QAction *command) {
        const auto selected = MailSelection::rows(*list, state);
        if ((busy && !background()) || selected.isEmpty()) return;
        const auto keys = MailSelection::keys(selected);
        const auto origin = state;
        const auto entryEpoch = mailboxEpoch;
        const bool toTrash = command == trash;
        const bool copy = command == copyTo;
        auto target = command == spam ? destination(junk) : command == archive ? destination(archives) : QJsonObject{};
        if ((command == spam || command == archive) && target.isEmpty()) return;
        if (target.isEmpty() && !toTrash) {
            QMenu menu(&window);
            menu.addSection(copy ? QObject::tr("Copy to") : QObject::tr("Move to"));
            for (auto entry : origin.value("folders").toArray()) {
                auto folder = entry.toObject();
                if (folder.value("id") == origin.value("folder")) continue;
                auto option = menu.addAction(folder.value("name").toString().replace("&", "&&"));
                option->setData(folder);
            }
            auto chosen = menu.exec(bar->mapToGlobal(bar->actionGeometry(command).bottomLeft()));
            if (!chosen) return;
            target = chosen->data().toJsonObject();
        }
        if ((busy && !background()) || entryEpoch != mailboxEpoch ||
            keys != MailSelection::keys(MailSelection::rows(*list, state))) return;
        const auto key = target.value("key").toString();
        const auto id = MailSelection::uniqueFolderId(state.value("folders").toArray(), key);
        if (!toTrash && (!id || *id == state.value("folder").toInteger())) return;
        if (copy) return send("batch", *id, "copy", keys);
        afterMoves.reset();
        moves.enqueue({keys, key, mailboxEpoch, reading});
        refreshRead.reset();
        refreshFlag.reset();
        refreshFolder.reset();
        const QSignalBlocker block(list);
        for (auto *item : list->selectedItems()) {
            item->setSelected(false);
            item->setHidden(true);
        }
        if (keys.contains(activeRow().value("key"))) {
            reading = false;
            reader->display({});
            details->bind({}, {});
            adjust();
        }
        notice->setText(QObject::tr("Moved %1 to %2").arg(keys.size()).arg(
            toTrash ? QObject::tr("Trash") : target.value("name").toString()));
        toast->show();
        undoTime.start(5000);
        pending(busy);
        drainMoves();
    };
    for (auto command : {refile, copyTo, archive, spam, trash})
        QObject::connect(command, &QAction::triggered, [&, command] { transferMessage(command); });
    auto flagSelected = [&](bool markStarred) {
        const auto selected = MailSelection::rows(*list, state);
        if (selected.isEmpty()) return;
        if (busy) {
            if (!background() || !localControlsAvailable(busy) || !mailboxVisible() ||
                refreshFlag || core.state() != QProcess::Running) return;
            auto queued = MailSelection::captureRefreshFlag(state, selected, mailboxEpoch, markStarred);
            if (!queued) return;
            // Latest explicit local intent wins: flag replaces queued read.
            refreshRead.reset();
            refreshFolder.reset();
            refreshFlag = std::move(queued);
            pending(busy);
            return;
        }
        const auto role = markStarred ? QString("star") : QString("read");
        const bool enabled = !MailSelection::allFlagged(selected, role);
        if (MailSelection::matchesReader(selected, activeRow())) {
            send(markStarred ? "star" : "seen", state.value("selected"));
        } else {
            const auto action = markStarred ? (enabled ? "star" : "unstar") : (enabled ? "read" : "unread");
            send("batch", {}, action, MailSelection::keys(selected));
        }
    };
    QObject::connect(star, &QAction::triggered, [&] { flagSelected(true); });
    QObject::connect(seen, &QAction::triggered, [&] { flagSelected(false); });
    QObject::connect(compose, &QAction::triggered, [&] { startDraft(compose); });
    QObject::connect(reply, &QAction::triggered, [&] {
        if ((!busy || background()) && readerSelectionMatches()) openEditor(state.value("replyFields").toObject());
    });
    QObject::connect(replyAll, &QAction::triggered, [&] {
        if ((!busy || background()) && readerSelectionMatches()) openEditor(state.value("replyAllFields").toObject());
    });
    QObject::connect(forward, &QAction::triggered, [&] {
        if ((busy && !background()) || !readerSelectionMatches()) return;
        if (reader->document()->isEmpty()) {
            window.statusBar()->showMessage(QObject::tr("Wait for the message to load."), 2000);
            return;
        }
        auto subject = activeRow().value("subject").toString();
        if (!subject.startsWith("Fwd:", Qt::CaseInsensitive)) subject.prepend("Fwd: ");
        auto text = reader->toPlainText();
        text.remove(QChar::ObjectReplacementCharacter);
        openEditor({{"subject", subject}, {"body", QObject::tr("\n\n---------- Forwarded message ----------\n") + text}});
    });
    QObject::connect(&editor.buttons, &QDialogButtonBox::accepted, [&] {
        if (busy) {
            editor.finishSaving(QObject::tr("Mailbox busy. Try sending again in a moment."));
            return;
        }
        const auto token=editor.draftToken();
        if (!editor.submissionAvailable(token)) return;
        if (editor.draftSaveUnconfirmed()) {
            editor.finishSaving(QObject::tr("Local draft save unconfirmed. Save again or check Recover drafts in Settings before sending."));
            return;
        }
        if (!editor.confirmSubject() || !editor.submissionAvailable(token)) return;
        if (editor.deliveryUncertain() && QMessageBox::question(&editor, QObject::tr("Send another copy?"),
            QObject::tr("The previous attempt may have succeeded. Check Sent before trying again."),
            QMessageBox::Yes | QMessageBox::Cancel, QMessageBox::Cancel) != QMessageBox::Yes) return;
        if (!editor.submissionAvailable(token)) return;
        const auto address = state.value("signedIn").toString();
        if (!address.isEmpty()) {
            QMessageBox confirm(QMessageBox::Question, QObject::tr("Send message"),
                QObject::tr("Send from %1?").arg(address), QMessageBox::Cancel, &editor);
            confirm.setTextFormat(Qt::PlainText);
            auto submit = confirm.addButton(QObject::tr("Send"), QMessageBox::AcceptRole);
            confirm.setDefaultButton(QMessageBox::Cancel);
            confirm.exec();
            if (confirm.clickedButton() == submit) submitEditor(QJsonValue(),token);
            return;
        }
        const auto login = editor.confirmSubmission();
        if (!login.isEmpty()) submitEditor(login,token);
    });
    QObject::connect(directory, &QAction::triggered, [&] {
        auto path = QFileDialog::getExistingDirectory(&window, QObject::tr("Open Maildir"));
        if (!path.isEmpty()) send("maildir", {}, path);
    });
    QObject::connect(importCredentials, &QAction::triggered, [&] {
        if (busy || core.state() != QProcess::Running) return;
        const auto path = QFileDialog::getOpenFileName(&window, QObject::tr("Restore backup"), {},
            QObject::tr("BetterMail backups (*.json *.bmcr);;All files (*)"));
        if (path.isEmpty()) return;
        QFile file(path);
        constexpr int limit = 256 * 1024, overhead = 49;
        const auto data = file.open(QIODevice::ReadOnly) ? file.read(limit + overhead + 1) : QByteArray();
        const bool encrypted = data.startsWith("BMCR1");
        if (data.isEmpty() || data.size() > limit + (encrypted ? overhead : 0) || file.error() != QFile::NoError) {
            window.statusBar()->showMessage(QObject::tr("Could not read credential file"), 5000);
            return;
        }
        QJsonObject request{{"data", QString::fromLatin1(data.toBase64())}};
        if (encrypted) {
            bool accepted = false;
            const auto phrase = QInputDialog::getText(&window, QObject::tr("Unlock credentials"), QObject::tr("File passphrase"), QLineEdit::Password, {}, &accepted);
            if (!accepted || phrase.isEmpty()) return;
            request["passphrase"] = phrase;
        }
        if (busy || core.state() != QProcess::Running) return;
        operation = encrypted ? "credential-file-decrypt" : "credential-file-import";
        request["action"] = operation;
        pending(true);
        writeRequest(request);
    });
    auto exportCredentialFile = [&](bool encrypted) {
        if (busy || core.state() != QProcess::Running || state.value("owner").toArray().at(0).toString() == "maildir") return;
        const auto path = QFileDialog::getSaveFileName(&window, QObject::tr("Export credentials"),
            encrypted ? QStringLiteral("bettermail-credentials.bmcr") : QStringLiteral("bettermail-credentials.json"));
        if (path.isEmpty()) return;
        QJsonObject request{{"action", "credential-file-export"}};
        if (encrypted) {
            bool accepted = false;
            const auto passphrase = QInputDialog::getText(&window, QObject::tr("Encrypt credentials"), QObject::tr("File passphrase"), QLineEdit::Password, {}, &accepted);
            if (!accepted || passphrase.isEmpty() || busy || core.state() != QProcess::Running) return;
            request["passphrase"] = passphrase;
        }
        if (busy || core.state() != QProcess::Running) return;
        credentialExportPath = path;
        operation = "credential-file-export";
        pending(true);
        writeRequest(request);
    };
    QObject::connect(exportCredentials, &QAction::triggered, [&] { exportCredentialFile(false); });
    QObject::connect(exportEncryptedCredentials, &QAction::triggered, [&] { exportCredentialFile(true); });
    QObject::connect(connectAccount, &QAction::triggered, [&] {
        QDialog dialog(&window);
        dialog.setWindowTitle(QObject::tr("Add account"));
        QFormLayout form(&dialog);
        form.setRowWrapPolicy(QFormLayout::WrapLongRows);
        QComboBox provider;
        provider.addItem(QObject::tr("Google"), "google");
        provider.addItem(QObject::tr("Microsoft"), "microsoft");
        provider.addItem(QObject::tr("IMAP over TLS"), "manual");
        form.addRow(QObject::tr("Provider"), &provider);
        QLineEdit host, user, password;
        host.setPlaceholderText("imap.example.com");
        password.setEchoMode(QLineEdit::Password);
        form.addRow(QObject::tr("IMAP server · 993"), &host);
        QLabel identity;
        identity.setBuddy(&user);
        form.addRow(&identity, &user);
        QCheckBox staySignedIn(QObject::tr("Remember on this device"));
        staySignedIn.setChecked(true);
        form.addRow(&staySignedIn);
        form.addRow(QObject::tr("App password"), &password);
        QDialogButtonBox buttons(QDialogButtonBox::Ok | QDialogButtonBox::Cancel);
        auto submit = buttons.button(QDialogButtonBox::Ok);
        auto manual = [&] { return provider.currentData().toString() == "manual"; };
        auto validate = [&] {
            submit->setEnabled(!user.text().trimmed().isEmpty() &&
                (!manual() || (!host.text().trimmed().isEmpty() && !password.text().isEmpty())));
        };
        auto mode = [&] {
            form.setRowVisible(&host, manual());
            form.setRowVisible(&password, manual());
            identity.setText(manual() ? QObject::tr("Username") : QObject::tr("Email"));
            submit->setText(manual() ? QObject::tr("Connect") : QObject::tr("Sign in"));
            password.clear();
            validate();
            dialog.adjustSize();
        };
        for (auto input : {&host, &user, &password})
            QObject::connect(input, &QLineEdit::textChanged, &dialog, validate);
        QObject::connect(&provider, &QComboBox::currentIndexChanged, &dialog, mode);
        form.addRow(&buttons);
        QObject::connect(&buttons, &QDialogButtonBox::accepted, &dialog, &QDialog::accept);
        QObject::connect(&buttons, &QDialogButtonBox::rejected, &dialog, &QDialog::reject);
        mode();
        if (dialog.exec() == QDialog::Accepted) {
            remember = staySignedIn.isChecked();
            if (manual()) {
                QJsonObject record{{"host", host.text().trimmed().toLower()}, {"user", user.text().trimmed()},
                                   {"password", password.text()}};
                pendingAddress = record.value("user").toString();
                send("connect", record);
            }
            else send("oauth", QJsonObject{{"provider", provider.currentData().toString()}, {"user", user.text()}});
        }
        password.clear();
    });
    QObject::connect(settings->openInbox, &QPushButton::clicked, settings, [&] {
        const auto owner = settings->selectedOwner();
        if (owner.isEmpty()) return;
        if (busy || !moves.isEmpty()) {
            window.statusBar()->showMessage(QObject::tr("Wait for the current mail operation to finish."), 3000);
            return;
        }
        settings->back->click();
        send("cache", owner, mailCache);
    });
    auto showUnified = [&] { send("cache", QJsonValue(QJsonValue::Null), mailCache); };
    auto openInbox = [&](int index) {
        if (index >= 0 && index < inboxAccounts.size())
            send("cache", inboxAccounts.at(index).toObject().value("owner"), mailCache);
    };
    // A separate core with CacheLocation only cannot load logins or draft data.
    // Its attachment handles and mailbox state never enter the command path.
    auto preview = [&](QJsonObject owner, QString key) {
        stopPreview();
        previewOwner = owner;
        previewKey = key;
        state = {};
        list->clear();
        loadImages(false);
        details->bind({}, {});
        reader->display({});
        reading = false;
        adjust();
        pending(true);
        if (key.isEmpty() || owner.isEmpty()) return;
        auto job = previewJob = new QProcess(&window);
        auto write = [job](QJsonObject request) {
            job->write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
        };
        QObject::connect(job, &QProcess::readyReadStandardOutput, job, [&, job, owner, key, write, id = -1]() mutable {
            if (previewJob != job || !job->canReadLine()) return;
            const auto view = QJsonDocument::fromJson(job->readLine()).object();
            const auto rows = view.value("rows").toArray();
            if (view.value("cached").toBool() &&
                view.value("owner") == QJsonArray{owner.value("host"), owner.value("user")}) {
                if (id < 0) {
                    for (int i = 0; i < rows.size(); ++i) {
                        if (rows.at(i).toObject().value("key") != key) continue;
                        id = i;
                        write({{"action","read"}, {"id",id}, {"key",key}, {"folder",view.value("folder")}});
                        job->closeWriteChannel();
                        return;
                    }
                } else if (view.value("selected").toInt(-1) == id && rows.at(id).toObject().value("key") == key) {
                    reader->display(view);
                    reading = true;
                    adjust();
                    return;
                }
            }
            job->closeWriteChannel();
            window.statusBar()->showMessage(QObject::tr("Message unavailable in the local cache."), 3000);
        });
        QObject::connect(job, &QProcess::finished, job, [&, job] {
            if (previewJob == job) previewJob = nullptr;
            job->deleteLater();
        });
        job->start(core.program());
        write({{"action","cache"}, {"id",owner}, {"path",mailCache}, {"changes",QJsonObject{{"inbox",true}}}});
    };
    auto navigateAccount = [&](QListWidgetItem *item) {
        if (!item || !moves.isEmpty()) return;
        const int row = accountNav->row(item);
        if (busy) {
            if (!syncingInbox) return;
            previewAccount = row > 0 ? accountAt(row - 1) : QJsonObject{};
            inboxRows->setCurrentRow(-1);
            mailboxName->setText(row ? QObject::tr("Inbox") : QObject::tr("Unified Inbox"));
            filterInbox();
            return preview(previewAccount, {});
        }
        if (row == 0) showUnified();
        else openInbox(row - 1);
    };
    QObject::connect(accountNav, &QListWidget::itemClicked, navigateAccount);
    QObject::connect(accountNav, &QListWidget::itemActivated, navigateAccount);
    auto openUnifiedMessage = [&](QListWidgetItem *item) {
        if (!item || !unifiedMode || !moves.isEmpty()) return;
        const auto key = item->data(MailSelection::StableKeyRole).toString();
        if (busy) {
            if (syncingInbox) preview(accountAt(item->data(Qt::UserRole).toInt()), key);
            return;
        }
        inboxKey = key;
        openInbox(item->data(Qt::UserRole).toInt());
    };
    QObject::connect(inboxRows, &QListWidget::itemClicked, openUnifiedMessage);
    QObject::connect(inboxRows, &QListWidget::itemActivated, openUnifiedMessage);
    QElapsedTimer clock;
    clock.start();
    QHash<QByteArray, qint64> lastRefresh;
    auto due = [&](const QJsonObject &owner, bool force) {
        const auto key = QJsonDocument(owner).toJson(QJsonDocument::Compact);
        const auto interval = settings->refreshMinutes(owner) * 60000LL;
        if (!force && (!interval || clock.elapsed() - lastRefresh.value(key, 0) < interval)) return false;
        lastRefresh.insert(key, clock.elapsed());
        return true;
    };
    QQueue<int> refreshTargets;
    auto nextRefresh = [&] {
        if (refreshTargets.isEmpty()) {
            refreshAccount = -1;
            showUnified();
        } else {
            refreshAccount = refreshTargets.dequeue();
            openInbox(refreshAccount);
        }
    };
    auto refreshUnified = [&](bool force = true) {
        if (busy || inboxAccounts.isEmpty() || !moves.isEmpty()) return;
        for (int i = 0; i < inboxAccounts.size(); ++i)
            if (due(inboxAccounts.at(i).toObject().value("owner").toObject(), force)) refreshTargets.enqueue(i);
        if (!refreshTargets.isEmpty()) {
            syncingInbox = true;
            nextRefresh();
        }
    };
    QTimer mailboxSync;
    QObject::connect(&mailboxSync, &QTimer::timeout, &window, [&] {
        if (busy || !split->isVisible() || editor.isVisible() || closing || !moves.isEmpty() ||
            QApplication::activeModalWidget()) return;
        if (unifiedMode) {
            if (!reading) refreshUnified(false);
        } else if ((state.value("live").toBool() || state.value("savedLogin").toBool() ||
                    state.value("liveConnection").toBool()) && due(state.value("draftOwner").toObject(), false))
            send("refresh");
    });
    mailboxSync.start(5000);
    QObject::connect(refresh, &QAction::triggered, [&] {
        if (unifiedMode) refreshUnified();
        else {
            due(state.value("draftOwner").toObject(), true);
            send("refresh");
        }
    });
    QObject::connect(newer, &QAction::triggered, [&] { send("newer"); });
    QObject::connect(older, &QAction::triggered, [&] { send("older"); });
    auto selectFolder = [&](int index) {
        if (index < 0 || index >= folders->count()) return;
        const auto target = folders->itemData(index).toLongLong();
        const auto current = state.value("folder").toInteger(-1);
        if (!moves.isEmpty()) {
            MailSelection::restoreFolderSelection(*folders, *rail, current);
            afterMoves = MailSelection::captureRefreshFolder(state, target, mailboxEpoch);
            if (afterMoves) {
                refreshRead.reset();
                refreshFlag.reset();
                commitNow();
            }
            return;
        }
        if (busy) {
            // Keep the visible folder selection truthful until a new page arrives.
            // A queued target is an intent, not an already-open mailbox.
            MailSelection::restoreFolderSelection(*folders, *rail, current);
            if (!background() || !localControlsAvailable(busy) || !mailboxVisible() ||
                core.state() != QProcess::Running) return;
            if (target == current) {
                refreshRead.reset(); refreshFlag.reset(); refreshFolder.reset();
                pending(busy);
                return;
            }
            auto queued = MailSelection::captureRefreshFolder(state, target, mailboxEpoch);
            if (!queued) return;
            refreshRead.reset(); refreshFlag.reset();
            refreshFolder = std::move(queued);
            pending(busy);
            return;
        }
        if (target == current) return;
        filter->clear();
        send("folder", target);
    };
    QObject::connect(folders, &QComboBox::activated, selectFolder);
    auto choose = [&](const QModelIndex &index) { selectFolder(index.row()); };
    QObject::connect(rail, &QListView::clicked, choose);
    QObject::connect(rail, &QListView::activated, choose);
    QObject::connect(rail->selectionModel(), &QItemSelectionModel::currentChanged,
        rail, [rail](const QModelIndex &current) {
            if (!rail->hasFocus() || !current.isValid()) return;
            auto bounds = rail->visualRect(current);
            QToolTip::showText(rail->viewport()->mapToGlobal(bounds.bottomLeft()),
                               current.data(Qt::ToolTipRole).toString(), rail->viewport(), bounds);
        });
    auto read = [&](QListWidgetItem *item) {
        if (!item || item->isHidden() || list->selectionGesture()) return;
        afterMoves.reset();
        const auto selected = MailSelection::rows(*list, state);
        if (selected.size() != 1 || selected.first().value("key").toString() != item->data(MailSelection::StableKeyRole).toString()) return;
        if (busy) {
            if (core.state() == QProcess::Running && background() && split->isVisible()) {
                // A newer explicit read supersedes an unsubmitted flag.
                if (refreshFlag || refreshFolder) {
                    refreshFlag.reset();
                    refreshFolder.reset();
                    pending(busy);
                }
                refreshRead = MailSelection::RefreshReadReceipt{state, selected.first().value("key").toString(), mailboxEpoch};
            }
            return;
        }
        send("read", selected.first().value("id"));
    };
    reader->navigate = [&](int step) {
        if (!readerPane->isVisible()) return;
        if (!(syncingInbox && reading) && ((busy && !background()) || !state.value("selected").isDouble())) return;
        if (unifiedMode) {
            for (int i = inboxRows->currentRow() + step; auto item = inboxRows->item(i); i += step) {
                if (item->isHidden()) continue;
                inboxRows->setCurrentItem(item);
                openUnifiedMessage(item);
                break;
            }
            return;
        }
        int row = refreshRead ? list->currentRow() : state.value("selected").toInt();
        while (auto *item = list->item(row += step)) {
            if (item->isHidden()) continue;
            list->setCurrentItem(item, QItemSelectionModel::ClearAndSelect);
            list->scrollToItem(item);
            read(item);
            return;
        }
    };
    for (int step : {-1, 1}) {
        auto shortcut = new QShortcut(QKeySequence(step < 0 ? Qt::Key_Left : Qt::Key_Right), readerPane);
        auto listShortcut = new QShortcut(QKeySequence(step < 0 ? Qt::Key_Left : Qt::Key_Right), list);
        listShortcut->setContext(Qt::WidgetShortcut);
        QObject::connect(listShortcut, &QShortcut::activated, reader, [&, step] { reader->navigate(step); });
        shortcut->setContext(Qt::WidgetWithChildrenShortcut);
        QObject::connect(shortcut, &QShortcut::activated, reader, [&, step] { reader->navigate(step); });
    }
    for (QWidget *target : {static_cast<QWidget *>(list), static_cast<QWidget *>(reader)}) {
        auto remove = new QShortcut(QKeySequence::Delete, target);
        remove->setContext(Qt::WidgetShortcut);
        QObject::connect(remove, &QShortcut::activated, trash, &QAction::trigger);
    }
    QObject::connect(list, &QListWidget::itemClicked, read);
    QObject::connect(list, &QListWidget::itemActivated, read);
    QObject::connect(&core, &QProcess::readyReadStandardOutput, [&] {
        while (core.canReadLine()) {
            auto result = QJsonDocument::fromJson(core.readLine()).object();
            // Passive draft acknowledgements never consume a foreground reply.
            if (result.value("draftSynced").isBool()) {
                if (!busy && result.value("draftOwner").isObject() && result.value("draftOwner") == state.value("draftOwner")) {
                    if (!result.value("draftSynced").toBool())
                        window.statusBar()->showMessage(QObject::tr("Provider draft sync pending"), 3500);
                }
                continue;
            }
            if (result.value("history").toBool()) {
                const auto job = std::exchange(downloading, QJsonObject{});
                queueHistory(job.value("id").toObject(), result.value("next").toInt());
                if (!history.isEmpty()) historyTimer.start(60);
                continue;
            }
            const auto reply = warmPreview.receive(result, state, operation, busy, mailboxEpoch);
            if (reply.kind == MailPreview::ReplyKind::Ignore) continue;
            if (reply.kind == MailPreview::ReplyKind::Warning) {
                window.statusBar()->showMessage(result["warning"].toString(), 4000);
                continue;
            }
            const auto &responseOperation = reply.operation;
            if (responseOperation == "centeral-credential-publish") {
                pending(false);
                if (result.value("synced").toBool()) syncSettings.setValue(syncOwnerKey, result.value("account").toString());
                if (centeralImportActive) QTimer::singleShot(0, &window, importNextCenteralAccount);
                if (result.value("syncChanged").toBool() &&
                    result.value("account").toString() == syncSettings.value(syncOwnerKey).toString()) {
                    discoverAccounts.start(0);
                    continue;
                }
                window.statusBar()->showMessage(result.value("synced").toBool() ?
                    QObject::tr("Credentials synced with Centeral") :
                    result.value("error").toString(QObject::tr("Centeral sync failed")), 5000);
                continue;
            }
            const auto credential = result.take("credential").toObject();
            if (result.value("live").toBool() && (responseOperation == "connect" || responseOperation == "restore" ||
                responseOperation == "oauth-poll" || responseOperation == "maildir")) ++accountGeneration;
            const bool imported = centeralImportActive && !centeralImportOwner.isEmpty() &&
                (responseOperation == "connect" || responseOperation == "restore");
            const bool fromStart = imported || refreshAccount >= 0 ||
                result.value("newer").toBool() || result.value("largePending").toBool();
            if ((imported || refreshAccount >= 0 || result.value("warmed").toBool()) &&
                result.value("live").toBool() && (result.value("older").toBool() || fromStart))
                queueHistory(result.value("draftOwner").toObject(), fromStart ? 1 : 2);
            if (!imported && !credential.isEmpty() && (result.value("live").toBool() || responseOperation == "submit")) {
                auto enqueue = [&, generation = accountGeneration,
                    owner = syncSettings.value(syncOwnerKey).toString()] {
                    if (generation != accountGeneration || core.state() != QProcess::Running ||
                        owner != syncSettings.value(syncOwnerKey).toString()) return;
                    queuedOwner = owner;
                    queuedGeneration = generation;
                    syncTimer.start(0);
                };
                enqueue();
            }
            if (imported) {
                if (result.value("live").toBool()) {
                    const auto owner = result.value("draftOwner").toObject();
                    if (owner.contains("host") && owner.contains("user")) {
                        const auto bytes = QJsonDocument(QJsonArray{owner.value("host"), owner.value("user")})
                            .toJson(QJsonDocument::Compact);
                        confirmedInboxes.append(QString::fromLatin1(QCryptographicHash::hash(bytes, QCryptographicHash::Sha256).toHex()));
                    }
                } else {
                    ++accountFailures;
                    if (reportStartup) {
                        const auto error = result.value("error").toString();
                        const auto category = error.contains("Sign in again") ? "renewal" :
                            error.contains("IMAP") ? "mail-server" :
                            error.contains("provider", Qt::CaseInsensitive) ? "provider" :
                            error.contains("connection", Qt::CaseInsensitive) ? "network" : "other";
                        qInfo("BM connection failed category=%s", category);
                    }
                }
                pending(false);
                importNextCenteralAccount();
                continue;
            }
            if (responseOperation == "credential-file-export") {
                pending(false);
                const auto path = std::exchange(credentialExportPath, QString());
                const auto data = QByteArray::fromBase64(result.value("data").toString().toLatin1());
                QSaveFile file(path);
                if (data.isEmpty() || !file.open(QIODevice::WriteOnly) ||
                    !file.setPermissions(QFileDevice::ReadOwner | QFileDevice::WriteOwner) ||
                    file.write(data) != data.size() || !file.commit()) {
                    window.statusBar()->showMessage(result.value("error").toString(QObject::tr("Could not export credentials")), 5000);
                } else window.statusBar()->showMessage(QObject::tr("Credentials exported"), 5000);
                continue;
            }
            if (responseOperation == "credential-file-import" || responseOperation == "credential-file-decrypt" || responseOperation == "centeral-credential-import") {
                pending(false);
                const auto records = result.value("accounts").toArray();
                if (responseOperation == "centeral-credential-import") {
                    if (reportStartup) qInfo("BM discovered accounts=%d error=%d", int(records.size()), result.contains("error"));
                    if (records.isEmpty()) {
                        if (!result.contains("error") && result.value("account") == syncSettings.value(syncOwnerKey).toString())
                            syncSettings.remove(inboxRosterKey());
                        if (syncingInbox && !previewOwner.isEmpty()) showUnified();
                        else syncingInbox = false;
                        discoverAccounts.start(retryDelay);
                        retryDelay = qMin(60000, retryDelay * 2);
                    } else {
                        retryDelay = 2000;
                        centeralImportOwner = result.value("account").toString();
                        syncSettings.setValue(syncOwnerKey, centeralImportOwner);
                        confirmedInboxes.clear();
                        centeralImportQueue = records;
                        centeralImportActive = true;
                        importNextCenteralAccount();
                    }
                    continue;
                }
                if (records.isEmpty()) {
                    window.statusBar()->showMessage(result.value("error").toString(QObject::tr("Invalid credential file")), 5000);
                    continue;
                }
                QStringList choices;
                for (const auto &value : records) {
                    const auto record = value.toObject();
                    choices << record.value("user").toString() + " · " + record.value("host").toString();
                }
                bool chosen = false;
                const auto label = QInputDialog::getItem(&window, QObject::tr("Import credentials"), QObject::tr("Account"), choices, 0, false, &chosen);
                if (chosen && !busy && core.state() == QProcess::Running) {
                    remember = true;
                    const auto record = records.at(choices.indexOf(label)).toObject();
                    if (record.contains("refresh")) send("restore", record);
                    else { pendingAddress = record.value("user").toString(); send("connect", record); }
                }
                continue;
            }
            // A cached inbox is a first paint. It does not establish that the
            // account roster is complete. Run the normal startup check once.
            if (responseOperation == "cache" && !automaticCredentialSyncStarted && launch.isEmpty() &&
                result.value("owner").toArray().at(0).toString() != "maildir") {
                automaticCredentialSyncStarted = true;
                discoverAccounts.start(0);
            }
            if (responseOperation == "cache" && awaitingOwner) {
                auto command = std::exchange(awaitingOwner, nullptr);
                pending(false);
                if (inboxAccounts.isEmpty() || result.value("draftOwner") != inboxAccounts.first().toObject().value("owner")) {
                    window.statusBar()->showMessage(QObject::tr("Open an account to compose."), 3500);
                } else {
                    state["draftOwner"] = result.value("draftOwner");
                    startDraft(command);
                }
                continue;
            }
            const bool finishedSync = syncingInbox && responseOperation == "cache" && refreshAccount < 0;
            if (finishedSync) {
                syncingInbox = false;
                stopPreview();
                if (!result.value("unified").toBool()) {
                    previewAccount = previewOwner = {};
                    previewKey.clear();
                    filterInbox();
                }
            }
            if (responseOperation == "cache" && result.value("unified").toBool()) {
                ++mailboxEpoch;
                state = {};
                accountAddress.clear();
                inboxAccounts = result.value("accountCounts").toArray();
                // Rebind a preview to the foreground core only by owner and stable key.
                // The latest refresh can reorder accounts or remove a message.
                const auto ownerToOpen = std::exchange(previewOwner, QJsonObject{});
                const auto keyToOpen = std::exchange(previewKey, QString{});
                const bool singleAccount = !previewAccount.isEmpty();
                previewAccount = {};
                int reopen = -1;
                for (int i = 0; i < inboxAccounts.size(); ++i)
                    if (!ownerToOpen.isEmpty() && accountAt(i) == ownerToOpen) reopen = i;
                preferenceSync.schedule();
                unifiedMode = true;
                reading = false;
                inboxKey.clear();
                connectAccount->setIcon(connectIcon);
                connectAccount->setToolTip(connectAccount->text());
                accountNav->clear();
                auto all = new QListWidgetItem(QIcon::fromTheme("mail-folder-inbox",
                    app.style()->standardIcon(QStyle::SP_DirHomeIcon)), QObject::tr("Unified Inbox"), accountNav);
                all->setSizeHint(QSize(0, 2 * unit));
                const auto labels = settings->accountLabels(inboxAccounts);
                for (int i = 0; i < inboxAccounts.size(); ++i) {
                    const auto owner = inboxAccounts.at(i).toObject().value("owner").toObject();
                    const auto user = owner.value("user").toString().simplified();
                    const auto &label = labels.at(i);
                    auto item = new QListWidgetItem(smallthingz::bettermail::accountAvatar(user), label, accountNav);
                    item->setSizeHint(QSize(0, 2 * unit));
                    item->setToolTip(Qt::convertFromPlainText(user + " · " + owner.value("host").toString()));
                }
                accountNav->setCurrentRow(singleAccount && reopen >= 0 ? reopen + 1 : 0);
                accountNav->show();
                list->clear();
                folders->clear();
                reader->display({});
                details->bind({}, {});
                const int offset = inboxRows->verticalScrollBar()->value();
                inboxRows->clear();
                for (const auto &value : result.value("rows").toArray()) {
                    const auto row = value.toObject();
                    const int index = row.value("accountIndex").toInt(-1);
                    if (index < 0 || index >= inboxAccounts.size()) continue;
                    const auto label = accountNav->item(index + 1)->text();
                    auto item = new QListWidgetItem(inboxRows);
                    if (index == reopen && !keyToOpen.isEmpty() && row.value("key") == keyToOpen)
                        inboxRows->setCurrentItem(item);
                    auto subject = row["subject"].toString().simplified();
                    if (subject.isEmpty()) subject = QObject::tr("(No subject)");
                    item->setData(MailListPresentation::NameRole, row["sender"].toString().simplified());
                    item->setData(MailListPresentation::AddressRole, row["address"].toString().trimmed());
                    item->setData(MailListPresentation::RawSubjectRole, subject);
                    item->setData(MailListPresentation::TimestampRole, row["date"].isDouble()
                        ? QVariant(row["date"].toInteger()) : QVariant());
                    item->setData(MailListPresentation::ReadRole, row["read"].toBool(true));
                    item->setData(MailListPresentation::StarRole, row["star"].toBool());
                    labelMessage(item, QLocale(), QDate::currentDate());
                    item->setData(Qt::UserRole, index);
                    item->setData(Qt::UserRole + 12, label);
                    item->setData(MailSelection::StableKeyRole, row["key"].toString());
                    item->setText(item->text() + "\n" + label);
                    item->setData(Qt::AccessibleTextRole, item->data(Qt::AccessibleTextRole).toString() + "\n" + label);
                    item->setToolTip(Qt::convertFromPlainText(item->text()));
                    auto font = inboxRows->font();
                    font.setBold(!row["read"].toBool(true));
                    item->setFont(font);
                    item->setHidden(!item->text().contains(filter->text(), Qt::CaseInsensitive));
                }
                mailboxName->setText(QObject::tr("Unified Inbox"));
                messageCount->setText(QObject::tr("%1 loaded").arg(inboxRows->count()));
                if (pages->currentWidget() != settings) {
                    pages->setCurrentWidget(split);
                    adjust();
                }
                inboxRows->verticalScrollBar()->setValue(offset);
                window.statusBar()->clearMessage();
                pending(false);
                const auto selected = inboxRows->currentItem();
                const bool stillListed = selected && !selected->isHidden() && selected->data(Qt::UserRole).toInt() == reopen &&
                    selected->data(MailSelection::StableKeyRole).toString() == keyToOpen;
                if (reopen >= 0 && (singleAccount || stillListed)) {
                    if (stillListed) inboxKey = keyToOpen;
                    unifiedMode = !singleAccount;
                    openInbox(reopen);
                }
                if (reportStartup) qInfo("BM inbox accounts=%d rows=%d failed=%d",
                    int(inboxAccounts.size()), inboxRows->count(), accountFailures);
                if (accountFailures) {
                    window.statusBar()->showMessage(QObject::tr("%1 accounts could not connect").arg(accountFailures), 10000);
                    accountFailures = 0;
                }
                continue;
            }
            if (refreshAccount >= 0 && (responseOperation == "cache" || responseOperation == "refresh")) {
                if (responseOperation == "cache" && (result.value("savedLogin").toBool() || result.value("liveConnection").toBool())) {
                    operation = "refresh";
                    writeRequest({{"action","resume"},{"savedLogin",result.value("savedLogin").toBool()},
                                  {"liveConnection",result.value("liveConnection").toBool()},
                                  {"changes",QJsonObject{{"action","refresh"}}}});
                } else {
                    if (result.contains("error")) window.statusBar()->showMessage(result.value("error").toString(), 6000);
                    pending(false);
                    nextRefresh();
                }
                continue;
            }
            if (result.contains("authorize") || result.value("waiting").toBool()) {
                if (result.contains("authorize")) {
                    const auto url = QUrl(result.value("authorize").toString());
                    if (url.scheme() != "https" ||
                        (url.host() != "accounts.google.com" && url.host() != "login.microsoftonline.com") ||
                        !QDesktopServices::openUrl(url)) {
                        continueLogin("oauth-cancel");
                        continue;
                    }
                    window.statusBar()->showMessage(QObject::tr("Continue in your browser"));
                    cancelLogin->show();
                }
                cancelLogin->setEnabled(true);
                poll.start(350);
                continue;
            }
            cancelLogin->hide();
            if (responseOperation == "cache" && !launch.isEmpty()) {
                const auto request = launchRequest();
                operation = request.value("action").toString();
                writeRequest(request);
                continue;
            }
            if (responseOperation == "cache" && !result.contains("rows")) inboxKey.clear();
            if (responseOperation == "cache" && result.value("empty").toBool()) {
                // Owner-only local state: no fake mailbox rows. Welcome
                // remains visible, with Local drafts accessible if admitted.
                ++mailboxEpoch;
                batchReceipt.reset();
                headerReceipt.reset();
                forwardReceipt.reset();
                formatReceipt.reset();
                plainMode = false;
                state = result;
                loadImages(false);
                list->clear();
                folders->clear();
                reader->display({});
                details->bind({}, {});
                reading = false;
                unifiedMode = false;
                if (pages->currentWidget() != settings) pages->setCurrentWidget(welcome);
                pending(false);
                window.statusBar()->clearMessage();
                continue;
            }
            if (!offlineRead.isEmpty()) {
                const auto request = std::exchange(offlineRead, QJsonObject{});
                if (result.value("error") == "Not cached. Refresh to reconnect.") {
                    resume(request);
                    continue;
                }
            }
            if (responseOperation == "message-source" && forwardReceipt) {
                const auto receipt = std::exchange(forwardReceipt,std::nullopt);
                const auto fields = MailDetails::admitsHeaders(*receipt,state,mailboxEpoch,details->viewEpoch(),visibleReaderSelected())
                    ? MailDetails::forwardedEditor(result,receipt->id) : std::nullopt;
                pending(false);
                if (fields) {
                    window.statusBar()->clearMessage();
                    openEditor(*fields);
                } else window.statusBar()->showMessage(result.value("error").toString(
                    QObject::tr("Original message could not be forwarded as an attachment")),5000);
                continue;
            }
            if (responseOperation == "message-source" && formatReceipt) {
                const auto receipt = std::exchange(formatReceipt, std::nullopt);
                const auto text = MailDetails::admitsHeaders(*receipt, state, mailboxEpoch, details->viewEpoch(), visibleReaderSelected())
                    ? MailDetails::plainText(result, receipt->id) : std::nullopt;
                if (text) {
                    plainMode = true;
                    loadImages(false); // retire any in-flight image job
                    reader->displayPlain(*text);
                    window.statusBar()->clearMessage();
                } else window.statusBar()->showMessage(result.value("error").toString(
                    QObject::tr("Plain text unavailable. Reopen the message.")), 3500);
                pending(false);
                continue;
            }
            if (responseOperation == "message-source" && headerReceipt) {
                const auto receipt = std::exchange(headerReceipt, std::nullopt);
                const auto text = MailDetails::admitsHeaders(*receipt, state, mailboxEpoch, details->viewEpoch(), visibleReaderSelected())
                    ? MailDetails::headerText(result, receipt->id) : std::nullopt;
                pending(false);
                if (text) MailDetails::showHeaders(&window, *text);
                else window.statusBar()->showMessage(result.value("error").toString(
                    QObject::tr("Message headers are unavailable. Reopen the message.")), 3500);
                continue;
            }
            if (responseOperation == "attachment" && attachmentActive) {
                const auto request = *attachmentActive;
                attachmentActive.reset();
                const bool admitted = attachmentOrigin &&
                    MailAttachments::sameMailbox(*attachmentOrigin, state, mailboxEpoch) &&
                    (request.mode != AttachmentMode::Open || attachmentViewCurrent(*attachmentOrigin));
                // Do not decode, stage or launch an external viewer for an
                // Open receipt whose originating reader was retired.
                const bool matchingReceipt = admitted && result.value("id") == request.part.value("id") &&
                    result.value("data").isString();
                const auto bytes = matchingReceipt ?
                    QByteArray::fromBase64Encoding(result.value("data").toString().toLatin1(),
                        QByteArray::AbortOnBase64DecodingErrors) :
                    QByteArray::FromBase64Result{{}, QByteArray::Base64DecodingStatus::IllegalInputLength};
                const bool valid = matchingReceipt && bytes &&
                    bytes.decoded.size() == request.part.value("size").toInteger(-1);
                bool saved = false;
                if (valid && request.mode == AttachmentMode::ExplicitSave) {
                    QSaveFile output(request.path);
                    saved = output.open(QIODevice::WriteOnly) &&
                        output.write(bytes.decoded) == bytes.decoded.size() && output.commit();
                } else if (valid) {
                    const auto path = MailAttachments::saveUnique(QDir(request.path),
                        request.part.value("name").toString(), bytes.decoded);
                    saved = !path.isEmpty();
                    if (saved && request.mode == AttachmentMode::Open) {
                        // No executable/launcher attachment is directly handed to
                        // the desktop. These can still be deliberately saved.
                        saved = MailAttachments::canOpen(path) &&
                            QDesktopServices::openUrl(QUrl::fromLocalFile(path));
                        if (!saved) QFile::remove(path);
                    }
                }
                if (saved) ++attachmentCompleted;
                if (saved && !attachmentQueue.isEmpty()) {
                    window.statusBar()->showMessage(QObject::tr("Saved %1 of %2 attachments…")
                        .arg(attachmentCompleted).arg(attachmentTotal));
                    startAttachment();
                    continue;
                }
                attachmentQueue.clear();
                attachmentOrigin.reset();
                pending(false);
                const auto message = !saved ?
                    (attachmentTotal > 1 ? QObject::tr("Saved %1 of %2 attachments; stopped after a failure.")
                        .arg(attachmentCompleted).arg(attachmentTotal) :
                        result.value("error").toString(request.mode == AttachmentMode::Open ?
                            (!admitted ? QObject::tr("Attachment preview cancelled because its message is no longer open.") :
                                QObject::tr("Could not safely open attachment. You can save it instead.")) :
                            request.message ? QObject::tr("Could not save message") : QObject::tr("Could not save attachment"))) :
                    attachmentTotal > 1 ? QObject::tr("Saved %1 attachments").arg(attachmentCompleted) :
                    request.mode == AttachmentMode::Open ? QObject::tr("Attachment opened") :
                    request.message ? QObject::tr("Message saved") : QObject::tr("Attachment saved");
                window.statusBar()->showMessage(message, 3500);
                continue;
            }
            if (draftMode != DraftMode::None) {
                const auto mode = std::exchange(draftMode, DraftMode::None);
                const auto owner = std::exchange(draftRequestOwner, QJsonObject{});
                const auto admitted = std::exchange(draftRequestReceipt, QJsonObject{});
                pending(false);
                window.statusBar()->clearMessage();
                const bool exactOwner = owner == state.value("draftOwner").toObject();
                const auto receipt = result.value("draft").toObject();
                const bool matching = admitted.isEmpty() ? !receipt.value("id").toString().isEmpty() :
                    receipt.value("id") == admitted.value("id");
                const auto error = result.value("error").toString(QObject::tr("Local drafts unavailable"));
                if (!exactOwner || result.contains("error")) {
                    pendingSubmit = {};
                    if (mode == DraftMode::SaveClose || mode == DraftMode::BeforeSend) editor.markDraftSaveUncertain();
                    if (mode == DraftMode::Sent) {
                        editor.finishSaving({});
                        editor.accept();
                        window.statusBar()->showMessage(QObject::tr("Message sent; local draft could not be removed"), 6000);
                    } else if (editor.isVisible()) editor.finishSaving(error);
                    else window.statusBar()->showMessage(error, 3500);
                    continue;
                }
                auto mirrorDraft = [&](const QJsonObject &item) {
                    if (owner == state.value("draftOwner").toObject() && core.state() == QProcess::Running)
                        writeRequest({{"action","draft-sync"},{"owner",owner},{"draftId",item.value("id")}});
                };
                if (mode == DraftMode::List) {
                    if (!result.value("drafts").isArray()) {
                        window.statusBar()->showMessage(QObject::tr("Local drafts unavailable"),3500);
                        continue;
                    }
                    QDialog dialog(&window);
                    dialog.setWindowTitle(QObject::tr("Recover drafts"));
                    auto layout = new QVBoxLayout(&dialog);
                    auto summary = new QLabel(QObject::tr("Saved on this device only. Not synced to your mail server."));
                    summary->setWordWrap(true);
                    layout->addWidget(summary);
                    auto entries = new QListWidget;
                    for (const auto &value : result.value("drafts").toArray()) {
                        const auto item = value.toObject();
                        auto title = item.value("subject").toString();
                        if (title.isEmpty()) title = QObject::tr("(No subject)");
                        if (item.value("uncertain").toBool()) title.prepend(QObject::tr("Delivery uncertain · "));
                        const auto stamp = QDateTime::fromMSecsSinceEpoch(item.value("updated").toInteger());
                        auto *row = new QListWidgetItem(title + "\n" + item.value("to").toString() +
                            " · " + QLocale().toString(stamp, QLocale::ShortFormat), entries);
                        row->setData(Qt::UserRole, item);
                    }
                    layout->addWidget(entries);
                    if (!entries->count()) layout->addWidget(new QLabel(QObject::tr("No local drafts")));
                    QDialogButtonBox choices(QDialogButtonBox::Open | QDialogButtonBox::Cancel);
                    layout->addWidget(&choices);
                    choices.button(QDialogButtonBox::Open)->setEnabled(false);
                    QObject::connect(entries, &QListWidget::currentItemChanged, &dialog, [&](QListWidgetItem *item, QListWidgetItem *) {
                        choices.button(QDialogButtonBox::Open)->setEnabled(item != nullptr);
                    });
                    QObject::connect(entries, &QListWidget::itemDoubleClicked, &dialog, [&] { dialog.accept(); });
                    QObject::connect(&choices, &QDialogButtonBox::accepted, &dialog, &QDialog::accept);
                    QObject::connect(&choices, &QDialogButtonBox::rejected, &dialog, &QDialog::reject);
                    dialog.resize(400,300);
                    if (dialog.exec() == QDialog::Accepted && entries->currentItem() &&
                        !busy && owner == state.value("draftOwner").toObject())
                        beginDraft(DraftMode::Open, owner, entries->currentItem()->data(Qt::UserRole).toJsonObject());
                } else if (mode == DraftMode::Open) {
                    if (matching && result.value("editor").isObject()) openEditor(result.value("editor").toObject(), receipt);
                    else window.statusBar()->showMessage(QObject::tr("Local draft changed. Reopen it."), 3500);
                } else if (mode == DraftMode::SaveClose || mode == DraftMode::BeforeSend) {
                    const auto revision = receipt.value("revision").toInteger(-1);
                    const auto oldRevision = admitted.value("revision").toInteger(-1);
                    const bool exactRevision = admitted.isEmpty() ? revision == 1 :
                        result.value("unchanged").toBool() ? revision == oldRevision :
                        oldRevision > 0 && oldRevision < std::numeric_limits<qint64>::max() && revision == oldRevision + 1;
                    const auto durability = result.value("durability").toString();
                    if (!matching || !exactRevision || (durability != "synced" && durability != "platform-limited") ||
                        (mode == DraftMode::BeforeSend && !receipt.value("uncertain").toBool())) {
                        pendingSubmit = {};
                        editor.markDraftSaveUncertain();
                        editor.finishSaving(QObject::tr("Local draft save could not be confirmed"));
                        continue;
                    }
                    editor.setDraftReceipt(receipt);
                    editor.finishSaving({});
                    if (mode == DraftMode::BeforeSend) {
                        const auto login = std::exchange(pendingSubmit, QJsonValue{});
                        send("submit", login);
                    } else {
                        if (!receipt.value("uncertain").toBool()) mirrorDraft(receipt);
                        editor.accept();
                        window.statusBar()->showMessage(result.value("durability") == "platform-limited" ?
                            QObject::tr("Draft saved locally. Power loss may erase it.") :
                            QObject::tr("Draft saved on this device"), 3500);
                    }
                } else {
                    if (!result.value("deleted").toBool()) {
                        if (mode == DraftMode::Sent) {
                            editor.finishSaving({});
                            editor.accept();
                            window.statusBar()->showMessage(QObject::tr("Message sent; local draft deletion unconfirmed"),6000);
                        } else editor.finishSaving(QObject::tr("Local draft deletion unconfirmed"));
                    } else {
                        editor.finishSaving({});
                        mirrorDraft(admitted);
                        editor.accept();
                        window.statusBar()->showMessage(mode == DraftMode::Sent ? QObject::tr("Accepted by SMTP server") :
                            QObject::tr("Local draft discarded"),3500);
                    }
                }
                continue;
            }
            const bool moved = committing && responseOperation == "batch";
            if (moved) {
                committing = false;
                const auto move = moves.dequeue();
                batchReceipt.reset();
                if (!result.contains("rows") || result.value("stale").toBool() || result.contains("error")) {
                    closing = false;
                    afterMoves.reset();
                    restoreMove(move);
                }
            }
            if (!result.contains("rows")) {
                if (responseOperation == "refresh" || responseOperation == "renew") { refreshRead.reset(); refreshFlag.reset(); refreshFolder.reset(); }
                pending(false);
                window.statusBar()->clearMessage();
                if (result.contains("editor")) {
                    openEditor(result["editor"].toObject());
                    continue;
                }
                if (result["closed"].toBool()) continue;
                if (responseOperation == "submit") {
                    if (result["sent"].toBool()) {
                        editor.finishSaving({});
                        if (!editor.draftReceipt().isEmpty() &&
                            beginDraft(DraftMode::Sent, editor.draftOwner(), editor.draftReceipt())) continue;
                        const bool retained = !editor.draftReceipt().isEmpty();
                        editor.accept();
                        window.statusBar()->showMessage(retained ? QObject::tr("Message sent; local draft remains") :
                            QObject::tr("Accepted by SMTP server"), 3500);
                    } else {
                        editor.markUncertain();
                        editor.finishSaving(result["error"].toString(QObject::tr("Delivery uncertain. Check before resending.")));
                    }
                    continue;
                }
                for (int i = 0; i < folders->count(); ++i)
                    if (folders->itemData(i).toLongLong() == state.value("folder").toInteger()) {
                        folders->setCurrentIndex(i);
                        rail->setCurrentIndex(folders->model()->index(i, 0));
                    }
                if (moved) {
                    refreshRead.reset();
                } else if (responseOperation == "batch") {
                    if (batchReceipt) {
                        const auto receipt = std::exchange(batchReceipt, std::nullopt);
                        MailSelection::restoreFailedBatch(*list, receipt->page, state, receipt->keys,
                            receipt->epoch, mailboxEpoch);
                    } else {
                        const QSignalBlocker block(list);
                        list->clearSelection();
                    }
                    pending(false);
                } else if ((responseOperation != "refresh" && responseOperation != "renew") || !state.value("rows").isArray()) {
                    list->clearSelection();
                    if (state.value("selected").isDouble())
                        for (int i = 0; i < list->count(); ++i)
                            if (list->item(i)->data(Qt::UserRole).toLongLong() == state.value("selected").toInteger())
                                list->setCurrentItem(list->item(i));
                }
                // A failed refresh did not replace the current mailbox.
                // Keep its visible local selection/filter, but never dispatch
                // the queued message from an unsuccessful reply.
                window.statusBar()->showMessage(result["error"].toString(QObject::tr("Invalid mailbox response")));
                continue;
            }
            if (responseOperation == "batch" && !result["warmed"].toBool()) batchReceipt.reset();
            const bool explicitRefresh = (moved || responseOperation == "refresh" || responseOperation == "renew") && !result.value("warmed").toBool();
            const auto queuedRead = explicitRefresh ? std::exchange(refreshRead, std::nullopt) : std::nullopt;
            const auto queuedFlag = explicitRefresh ? std::exchange(refreshFlag, std::nullopt) : std::nullopt;
            const auto queuedFolder = explicitRefresh ? std::exchange(refreshFolder, std::nullopt) : std::nullopt;
            const bool changedFlag = responseOperation == "seen" || responseOperation == "star";
            if (changedFlag) {
                for (auto key : {"body", "rich", "headers", "reply", "replyFields", "replyAllFields", "files", "original"}) result[key] = state.value(key);
            }
            const bool switched = responseOperation == "connect" || responseOperation == "restore" || responseOperation == "oauth-poll" || responseOperation == "maildir";
            if (switched || responseOperation == "cache") {
                const auto owner = result.value("owner").toArray();
                const auto address = responseOperation == "connect" ? pendingAddress
                    : owner.at(0).toString() == "maildir" ? QString()
                    : result.value("signedIn").toString(owner.at(1).toString());
                accountAddress = address;
                connectAccount->setIcon(address.isEmpty() ? connectIcon : smallthingz::bettermail::accountAvatar(address));
                connectAccount->setToolTip(address.isEmpty() ? connectAccount->text() : address);
            }
            if (switched || (responseOperation == "cache" && inboxKey.isEmpty())) {
                unifiedMode = false;
                filter->clear();
            }
            const auto oldRows = state.value("rows").toArray();
            const bool samePage = !switched && state.value("rows") == result.value("rows") &&
                                  state.value("folder") == result.value("folder");
            const bool reuseRows = !switched && MailSelection::canReuseRows(*list, state, result);
            const auto messageKey = [](const QJsonObject &page) {
                return page.value("rows").toArray().at(page.value("selected").toInt(-1)).toObject().value("key");
            };
            // Refresh clears the core's attachment handles. Keep the displayed text
            // by stable identity, then renew handles without disturbing the cursor.
            bool renew = false;
            if (explicitRefresh && result.value("selected").isNull() &&
                !messageKey(state).toString().isEmpty() && MailSelection::sameScope(state, result)) {
                for (const auto entry : result.value("rows").toArray()) {
                    const auto row = entry.toObject();
                    if (row.value("key") != messageKey(state)) continue;
                    result["selected"] = row.value("id");
                    for (auto key : {"body", "rich", "headers", "reply", "replyFields", "replyAllFields"})
                        result[key] = state.value(key);
                    renew = row.value("read").toBool() && !removed(row.value("key")) &&
                        (state.contains("original") || !state.value("files").toArray().isEmpty());
                    break;
                }
            }
            const bool sameMessage = !switched && messageKey(state) == messageKey(result) &&
                state.value("folder") == result.value("folder") &&
                state.value("body") == result.value("body") &&
                state.value("rich") == result.value("rich") &&
                (explicitRefresh || !plainMode || state.value("original").toObject().value("id") == result.value("original").toObject().value("id"));
            if (!sameMessage) plainMode = false;
            const bool rebuildFolders = switched || state.value("folders") != result.value("folders");
            if (switched || !MailSelection::sameScope(state, result)) ++mailboxEpoch;
            const bool preserveSelection = MailSelection::preserveVisibleSelection(explicitRefresh ? "refresh" : responseOperation,
                result["warmed"].toBool(), switched, state, result);
            const auto preservedKeys = preserveSelection ? MailSelection::keys(MailSelection::rows(*list, state)) : QJsonArray{};
            const auto currentKey = preserveSelection && list->currentItem() ?
                list->currentItem()->data(MailSelection::StableKeyRole).toString() : QString();
            if (pages->currentWidget() == welcome || (switched && pages->currentWidget() == settings) ||
                (pages->currentWidget() == split && bar->isHidden())) {
                pages->setCurrentWidget(split);
                list->setFocus();
            }
            if (removed(messageKey(result))) details->bind({}, {});
            else if (!sameMessage || state.value("headers") != result.value("headers") ||
                state.value("original") != result.value("original"))
                details->bind(result, accountAddress);
            state = result;
            if (explicitRefresh || switched) mailboxSync.start();
            if (responseOperation == "cache" && !inboxKey.isEmpty()) {
                const auto key = std::exchange(inboxKey, QString());
                const auto before = state;
                QTimer::singleShot(0, &window, [&, before, key] {
                    if (busy || state != before) return;
                    for (const auto &row : before.value("rows").toArray())
                        if (row.toObject().value("key") == key) return send("read", row.toObject().value("id"));
                    window.statusBar()->showMessage(QObject::tr("Message changed. Refresh the inbox."), 5000);
                });
            } else if (responseOperation == "cache" && (result.value("savedLogin").toBool() || result.value("liveConnection").toBool())) {
                const auto before = state;
                QTimer::singleShot(0, &window, [&, before] {
                    if (!busy && state == before && !reading) send("refresh");
                });
            }
            if (result["previews"].toBool()) {
                QTimer::singleShot(0, &window, [&] {
                    if (core.state() != QProcess::Running ||
                        !warmPreview.begin(state, busy, mailboxEpoch)) return;
                    state.remove("previews");
                    const QByteArray request("{\"action\":\"warm\"}\n");
                    if (core.write(request) != request.size()) warmPreview.cancelWrite();
                });
            }
            if (rebuildFolders) folders->clear();
            int folderIndex = 0;
            for (auto value : state["folders"].toArray()) {
                auto folder = value.toObject();
                QString label = folder["name"].toString();
                if (folder["unread"].toInteger()) label += QString("   %1").arg(folder["unread"].toInteger());
                if (folder["stars"].toInteger()) label += QString("   ★ %1").arg(folder["stars"].toInteger());
                if (rebuildFolders) {
                    const auto name = folder["name"].toString().toLower();
                    const auto symbol = name == "inbox" ? "mail-folder-inbox" :
                        name == "drafts" ? "mail-folder-drafts" : name == "sent" ? "mail-folder-sent" :
                        name == "trash" ? "user-trash" : name == "junk" ? "mail-mark-junk" : "folder";
                    const auto icon = QIcon::fromTheme(symbol, QIcon::fromTheme("folder", app.style()->standardIcon(QStyle::SP_DirIcon)));
                    folders->addItem(icon, label, folder["id"].toInteger());
                    folders->setItemData(folderIndex, label.toHtmlEscaped().prepend("<qt>").append("</qt>"), Qt::ToolTipRole);
                    folders->setItemData(folderIndex, label, Qt::AccessibleTextRole);
                    folders->setItemData(folderIndex, QSize(7 * unit, 2 * unit), Qt::SizeHintRole);
                }
                if (folder.value("id") == state.value("folder")) {
                    folders->setCurrentIndex(folderIndex);
                    rail->setCurrentIndex(folders->model()->index(folderIndex, 0));
                }
                ++folderIndex;
            }
            if (!unifiedMode) {
                mailboxName->setText(state["folders"].toArray().at(state["folder"].toInt()).toObject()["name"].toString());
                messageCount->setText(QObject::tr("%1 loaded").arg(state["rows"].toArray().size()));
            }
            const int feedOffset = list->verticalScrollBar()->value();
            const auto feedAnchor = (reuseRows || preserveSelection) ? MailSelection::captureScrollAnchor(*list) : MailSelection::ScrollAnchor{};
            const QSignalBlocker selectionUpdate(list);
            const QLocale listLocale;
            const auto listToday = QDate::currentDate();
            const bool topologyChanged = MailSelection::reconcileRows(*list, oldRows, state["rows"].toArray(), reuseRows,
                [&](QListWidgetItem *item, const QJsonObject &row, bool changed) {
                if (changed) {
                    auto subject = row["subject"].toString().simplified();
                    if (subject.isEmpty()) subject = QObject::tr("(No subject)");
                    item->setData(MailListPresentation::NameRole, row.value("sender").toString().simplified());
                    item->setData(MailListPresentation::AddressRole, row.value("address").toString().trimmed());
                    item->setData(MailListPresentation::RawSubjectRole, subject);
                    item->setData(MailListPresentation::TimestampRole, row.value("date").isDouble()
                        ? QVariant(row.value("date").toInteger()) : QVariant());
                    item->setData(MailListPresentation::PreviewRole, row.value("preview").toString());
                    item->setData(MailListPresentation::ReadRole, row.value("read").toBool(true));
                    item->setData(MailListPresentation::StarRole, row.value("star").toBool());
                    labelMessage(item, listLocale, listToday);
                    item->setData(Qt::UserRole, row["id"].toInteger());
                    item->setData(MailSelection::StableKeyRole, row["key"].toString());
                    auto font = list->font();
                    font.setBold(!row["read"].toBool(true));
                    item->setFont(font);
                    item->setHidden(!unifiedMode && hidden(item));
                }
                if (preserveSelection) {
                    if (!item->isHidden() && preservedKeys.contains(row.value("key"))) item->setSelected(true);
                    if (!item->isHidden() && row.value("key").toString() == currentKey)
                        list->setCurrentItem(item, QItemSelectionModel::NoUpdate);
                } else if (row.value("id") == state.value("selected") && !item->isHidden()) list->setCurrentItem(item);
            });
            pending(false); // update actions against the fully installed selection, not the prior model
            if ((reuseRows || preserveSelection) && topologyChanged) {
                // Rows crossing the current filter change the visible layout
                // even though item identity and row height are unchanged.
                static_cast<QAbstractItemView *>(list)->doItemsLayout();
                MailSelection::restoreScrollAnchor(*list, feedAnchor, feedOffset);
            } else if ((explicitRefresh && preserveSelection) ||
                       ((responseOperation == "read" || changedFlag || result["warmed"].toBool()) && (!samePage || !reuseRows))) {
                // Content-only updates do not need a whole model relayout.
                if (!reuseRows) static_cast<QAbstractItemView *>(list)->doItemsLayout();
                list->verticalScrollBar()->setValue(feedOffset);
            }
            if (!sameMessage) {
                reader->display(removed(messageKey(state)) ? QJsonObject{} : state);
                loadImages(false);
            }
            if (!state.value("selected").isDouble()) reading = false;
            else if (responseOperation == "read") reading = true;
            adjust();
            if (compact && reading && responseOperation == "read") reader->setFocus();
            if (unifiedMode) window.statusBar()->clearMessage();
            else window.statusBar()->showMessage(state["status"].toString());
            // The refresh reply is fully installed; resolve the latest
            // admitted click using the new page's exact current stable key.
            // No queued command crosses an account/folder or hidden selection.
            if (queuedFolder) {
                const auto id = result.value("error").toString().isEmpty() ?
                    MailSelection::admitRefreshFolder(*queuedFolder, state, mailboxEpoch, mailboxVisible(), busy) : std::nullopt;
                if (id && core.state() == QProcess::Running) {
                    filter->clear();
                    send("folder", QJsonValue(*id));
                } else window.statusBar()->showMessage(QObject::tr("Folder change canceled. Choose the folder again."), 3500);
            } else if (queuedFlag) {
                const auto keys = result.value("error").toString().isEmpty() ?
                    MailSelection::admitRefreshFlag(*queuedFlag, state, MailSelection::rows(*list, state),
                        mailboxEpoch, mailboxVisible(), busy) : std::nullopt;
                if (keys && core.state() == QProcess::Running)
                    send("batch", {}, MailSelection::refreshFlagAction(*queuedFlag), *keys);
                else window.statusBar()->showMessage(QObject::tr("Flag change canceled. Select the messages again."), 3500);
            } else if (queuedRead && result.value("error").toString().isEmpty()) {
                const auto id = MailSelection::admitRefreshRead(*queuedRead, state, MailSelection::rows(*list, state),
                    mailboxEpoch, split->isVisible(), busy);
                if (id) send("read", QJsonValue(*id));
            } else if (renew && readerSelectionMatches() && !busy && moves.isEmpty() && !afterMoves && !closing) {
                operation = "renew";
                pending(true);
                writeRequest({{"action","read"},{"id",state.value("selected")},{"folder",state.value("folder")},
                              {"key",messageKey(state)}});
            }

            if (responseOperation == "read" && (state.value("savedLogin").toBool() || state.value("liveConnection").toBool()) && !activeRow().value("read").toBool(true)
                && state.value("owner").toArray().at(0).toString() != "maildir") {
                const auto before = state;
                QTimer::singleShot(350, &window, [&, before] {
                    if (!reading || busy || state != before) return;
                    operation = "read";
                    pending(true);
                    resume({{"action","read"},{"id",state.value("selected")},{"folder",state.value("folder")},
                            {"key",activeRow().value("key")}});
                });
            }
        }
    });
    auto stopped = [&](const QString &message) {
        warmPreview.stop();
        historyTimer.stop();
        refreshTargets.clear();
        refreshAccount = -1;
        history.clear();
        downloading = {};
        afterMoves.reset();
        closing = false;
        undoTime.stop();
        toast->hide();
        committing = false;
        while (!moves.isEmpty()) restoreMove(moves.dequeue());
        activity->setAutoFillBackground(false);
        refreshRead.reset();
        refreshFlag.reset();
        refreshFolder.reset();
        batchReceipt.reset();
        headerReceipt.reset();
        forwardReceipt.reset();
        formatReceipt.reset();
        attachmentQueue.clear();
        attachmentActive.reset();
        attachmentOrigin.reset();
        if (draftMode == DraftMode::SaveClose || draftMode == DraftMode::BeforeSend) editor.markDraftSaveUncertain();
        draftMode = DraftMode::None;
        draftRequestOwner = {};
        draftRequestReceipt = {};
        pendingSubmit = {};
        discoverAccounts.stop();
        syncTimer.stop();
        queuedOwner.clear();
        centeralImportQueue = {};
        automaticCredentialSyncStarted = false;
        accountFailures = 0;
        centeralImportOwner.clear();
        centeralImportActive = false;
        poll.stop();
        cancelLogin->hide();
        busy = true;
        for (auto command : {connectAccount, directory, localDrafts}) command->setEnabled(false);
        for (auto command : bar->actions())
            if (command != back) command->setEnabled(false);
        rail->setEnabled(false);
        folders->setEnabled(false);
        filter->setEnabled(true);
        list->setAttribute(Qt::WA_TransparentForMouseEvents, false);
        if (editor.isVisible()) {
            if (operation == "submit") editor.markUncertain();
            editor.finishSaving(operation == "submit" ? QObject::tr("Delivery uncertain. Check before resending.")
                                                       : QObject::tr("Service stopped. Copy edits before closing."));
            editor.buttons.button(QDialogButtonBox::Save)->setEnabled(false);
        }
        window.statusBar()->showMessage(message);
    };
    QObject::connect(&core, &QProcess::errorOccurred, [&](QProcess::ProcessError) {
        stopped(QObject::tr("Mailbox service unavailable"));
    });
    QObject::connect(&core, &QProcess::finished, [&] {
        stopped(QObject::tr("Mailbox service stopped"));
    });
    QObject::connect(&core, &QProcess::started, [&] {
        warmPreview.start();
        draftStorage.newCore(QStandardPaths::writableLocation(QStandardPaths::AppDataLocation),
                             QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation),
                             QDir::homePath());
        pending(false);
        const auto path = QStandardPaths::writableLocation(QStandardPaths::CacheLocation);
        send("cache", launch.isEmpty() ? QJsonValue(QJsonValue::Null) : QJsonValue(false), path);
    });
    pending(true);
    QString program = app.applicationDirPath() + "/bettermail-core";
#ifdef Q_OS_WIN
    program += ".exe";
#endif
    if (unifiedMode) pages->setCurrentWidget(split);
    core.start(program);
    adjust();
    window.show();
    auto widthConnection = QObject::connect(window.windowHandle(), &QWindow::widthChanged, adjust);
    int result = app.exec();
    stopPreview();
    window.deferClose = {};
    settings->onListChange = {};
    settings->onTextSize = {};
    forwardRefresh = {};
    formatRefresh = {};
    reader->onPrintReadinessChanged = {};
    printRefresh = {};
    QObject::disconnect(widthConnection);
    if (imageJob) {
        imageJob->disconnect();
        imageJob->kill();
    }
    core.disconnect();
    core.closeWriteChannel();
    if (!core.waitForFinished(1000)) core.kill();
    return result;
}
