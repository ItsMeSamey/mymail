#include "composer.hpp"
#include "account_form.hpp"
#include "single_instance.hpp"
#include "attachments.hpp"
#include "mail_selection.hpp"
#include "mail_changes.hpp"
#include "warm_preview.hpp"
#include "history_queue.hpp"
#include <smallthingz/bettermail/list_presentation.hpp>
#include <smallthingz/bettermail/desktop_widgets.hpp>
#include <smallthingz/bettermail/folder_icon.hpp>
#include <smallthingz/bettermail/sidebar.hpp>
#include <optional>
#include "draft_storage.hpp"
#include "details.hpp"
#include "settings.hpp"
#include "preference_sync.hpp"
#include "core_process.hpp"
#include <smallthingz/bettermail/desktop_layout.hpp>
#include <smallthingz/bettermail/reader.hpp>
#include <QSaveFile>
#include <QPrintDialog>
#include <QPrinter>
#include <QStandardPaths>
#include <limits>

#ifdef BETTERMAIL_FIXTURE_CORE
int main(int argc, char **argv) {
#else
extern "C" Q_DECL_EXPORT int mymail_gui_main(int argc, char **argv) {
#endif
    struct MailApp : QApplication {
        using QApplication::QApplication;
        std::function<bool()> deferQuit;
        bool event(QEvent *event) override {
            if (event->type() == QEvent::Quit && deferQuit && deferQuit()) {
                event->ignore();
                return true;
            }
            return QApplication::event(event);
        }
    } app(argc, argv);
    // Qt derives existing cache, draft and settings paths from this internal name.
    app.setApplicationName("BetterMail");
    app.setApplicationDisplayName("MyMail");
    app.setDesktopFileName("smallthingz.bettermail");
    SingleInstance instance;
    if (auto exitCode = instance.start(app.arguments().value(1))) return *exitCode;
    smallthingz::DesktopUi desktopUi(app);
    auto settings = new MailSettings(desktopUi);
    struct MailWindow : QMainWindow {
        std::function<bool()> deferClose;
        void closeEvent(QCloseEvent *event) override {
            if (deferClose && deferClose()) event->ignore();
            else QMainWindow::closeEvent(event);
        }
    } window;
    window.setWindowTitle(app.applicationDisplayName());
    // Keep dark controls, text fields and their parents on opaque surfaces,
    // including desktop themes that supply light textures for individual roles.
    auto surfaces = [&window](QPalette palette) {
        if (palette.color(QPalette::Window).lightness() < 128) {
            for (auto role : {QPalette::Base, QPalette::Window, QPalette::AlternateBase, QPalette::Button}) {
                auto color = palette.color(role);
                color.setAlpha(255);
                if (color.lightness() < 12 || color.lightness() >= 128)
                    color = role == QPalette::Base ? QColor("#151719") : role == QPalette::Window ? QColor("#1c1e21") :
                        role == QPalette::Button ? QColor("#2c3034") : QColor("#202327");
                palette.setColor(role, color);
            }
            window.setPalette(palette);
        } else window.setPalette(QPalette());
    };
    QObject::connect(&app, &QGuiApplication::paletteChanged, &window, surfaces);
    surfaces(app.palette());
    window.resize(QSize(1120, 720).boundedTo(window.screen()->availableGeometry().size() * 0.92));
    const int unit = window.fontMetrics().height();
    auto split = new smallthingz::bettermail::MailSplitter;
    auto bar = new QToolBar(QObject::tr("Mailbox"));
    bar->setObjectName("mailboxToolbar");
    auto messageBar = new QToolBar(QObject::tr("Message actions"));
    messageBar->setObjectName("messageToolbar");
    auto selectionBar = new QToolBar(QObject::tr("Selected messages"));
    selectionBar->setObjectName("selectionToolbar");
    for (auto tools : {bar, messageBar, selectionBar}) {
        tools->setFixedHeight(3 * unit);
        tools->setMovable(false);
        tools->setIconSize(QSize(unit + 4, unit + 4));
        tools->setContentsMargins(2, 2, 2, 2);
        tools->setToolButtonStyle(Qt::ToolButtonIconOnly);
        tools->setContextMenuPolicy(Qt::PreventContextMenu);
    }
    auto action = [&](QString name, QStyle::StandardPixmap icon, QString label, QKeySequence key, bool mailbox = true) {
        auto a = new QAction(QIcon::fromTheme(name, app.style()->standardIcon(icon)), label, &window);
        if (mailbox) split->addAction(a);
        else window.addAction(a);
        a->setShortcut(key);
        return a;
    };
    auto back = action("go-previous", QStyle::SP_ArrowBack, QObject::tr("Messages"), QKeySequence("Alt+Left"));
    auto connectAccount = action("network-connect", QStyle::SP_DriveNetIcon, QObject::tr("Connect account"), QKeySequence("Ctrl+I"), false);
    const auto connectIcon = connectAccount->icon();
    QString pendingAddress, accountAddress;
    QJsonObject avatarOwner;
    auto directory = action("folder-open", QStyle::SP_DirOpenIcon, QObject::tr("Open Maildir"), QKeySequence("Ctrl+M"), false);
    auto localDrafts = action("document-edit", QStyle::SP_FileDialogDetailedView, QObject::tr("Drafts"), {}, false);
    localDrafts->setObjectName("savedDrafts");
    localDrafts->setToolTip(QObject::tr("Edit saved drafts"));
    auto credentialMenu = new QMenu(settings->backups);
    settings->backups->setMenu(credentialMenu);
    auto exportCredentials = credentialMenu->addAction(QObject::tr("Back up JSON (includes passwords)"));
    auto exportEncryptedCredentials = credentialMenu->addAction(QObject::tr("Back up encrypted JSON"));
    auto importCredentials = credentialMenu->addAction(QObject::tr("Restore"));
    auto reviewMySync = credentialMenu->addAction(QObject::tr("Review MySync connection"));
    bool automaticCredentialSyncStarted = false;
    quint64 accountGeneration = 0;
    QSettings syncSettings("SmallThingz", "BetterMail");
    const QString syncOwnerKey = "centeral/syncOwner";
    const QString syncLocalKey = "centeral/syncLocal";
    auto syncPendingKey = [&] { return "centeral/uncertain/" + syncSettings.value(syncOwnerKey).toString()
        + "/" + syncSettings.value(syncLocalKey).toString(); };
    auto syncUncertain = [&] { return syncSettings.value(syncPendingKey()).toBool(); };
    bool syncReviewNeeded = false;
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
    auto seen = action("mail-mark-unread", QStyle::SP_MessageBoxInformation, QObject::tr("Mark unread"), QKeySequence("Ctrl+U"));
    auto refile = action("folder-move", QStyle::SP_DirOpenIcon, QObject::tr("Move to…"), QKeySequence("Ctrl+Shift+M"));
    auto copyTo = action("folder-copy", QStyle::SP_FileDialogNewFolder, QObject::tr("Copy to…"), QKeySequence("Ctrl+Shift+C"));
    auto print = action("document-print", QStyle::SP_FileIcon, QObject::tr("Print…"), QKeySequence::Print);
    auto archive = action("mail-archive", QStyle::SP_DriveHDIcon, QObject::tr("Archive"), {});
    archive->setToolTip(QObject::tr("Archive (A)"));
    auto spam = action("mail-mark-junk", QStyle::SP_MessageBoxWarning, QObject::tr("Move to spam"), {});
    auto trash = action("user-trash", QStyle::SP_TrashIcon, QObject::tr("Move to trash"), QKeySequence());
    auto original = action("document-save-as", QStyle::SP_DialogSaveButton, QObject::tr("Save as .eml"), QKeySequence::Save);
    auto files = action("mail-attachment", QStyle::SP_FileLinkIcon, QObject::tr("Attachments"), QKeySequence("Ctrl+Shift+A"));
    auto format = action("format-text-plain", QStyle::SP_FileDialogDetailedView, QObject::tr("Show plain text"), {});
    format->setVisible(false);
    auto images = action("image-x-generic", QStyle::SP_FileIcon, QObject::tr("Load images"), {});
    images->setVisible(false);
    images->setToolTip(QObject::tr("Load remote images for this message. Senders may see that you opened it."));
    Composer editor(&window);
    auto focusEditor = [&] {
        if (editor.isMinimized()) editor.showNormal();
        editor.raise();
        editor.activateWindow();
    };
    // The active core owns the sender, draft store and session until the
    // editor closes. Cache-only browsing has a separate presentation owner.
    struct Sender { QJsonObject owner; QString address; };
    std::optional<Sender> sender;
    auto boundEditor = [&] { return editor.isVisible() && sender && sender->owner == editor.draftOwner(); };
    auto folders = new QComboBox;
    folders->setAccessibleName(QObject::tr("Folder"));
    folders->setMinimumContentsLength(8);
    folders->setSizeAdjustPolicy(QComboBox::AdjustToMinimumContentsLengthWithIcon);

    auto filter = new QLineEdit;
    filter->setClearButtonEnabled(true);
    filter->setAccessibleName(QObject::tr("Search this page"));
    auto newer = action("go-previous", QStyle::SP_ArrowBack, QObject::tr("Newer"), QKeySequence("Ctrl+PgUp"));
    auto older = action("go-next", QStyle::SP_ArrowForward, QObject::tr("Older"), QKeySequence("Ctrl+PgDown"));

    struct FolderTitle final : QLabel {
        using QLabel::QLabel;
        void setText(const QString &name) {
            QLabel::setText(name);
            parentWidget()->setAccessibleName(name);
        }
    };
    auto mailboxName = new FolderTitle(bar);
    mailboxName->setTextFormat(Qt::PlainText);
    mailboxName->hide();
    filter->setMinimumHeight(2 * unit);
    filter->setPlaceholderText(QObject::tr("Search this page"));
    filter->setToolTip(QObject::tr("Search this page (Ctrl+K)"));
    auto searchSlot = bar->addWidget(filter);
    auto sortBy = bar->addAction(QObject::tr("Sort by"));
    sortBy->setObjectName("mailSortBy");
    auto orderMenu = new QMenu(bar);
    sortBy->setMenu(orderMenu);
    auto orderButton = qobject_cast<QToolButton *>(bar->widgetForAction(sortBy));
    orderButton->setFocusPolicy(Qt::StrongFocus);
    orderButton->setPopupMode(QToolButton::InstantPopup);
    orderButton->setStyleSheet("QToolButton::menu-indicator {image:none;}");
    auto orders = new QActionGroup(orderMenu);
    for (const auto &name : {QObject::tr("Server order"), QObject::tr("Newest first"),
            QObject::tr("Oldest first"), QObject::tr("Sender A–Z"), QObject::tr("Subject A–Z")}) {
        auto option = orderMenu->addAction(name);
        option->setCheckable(true);
        option->setData(orders->actions().size());
        orders->addAction(option);
    }
    QObject::connect(orders, &QActionGroup::triggered, settings, [settings](QAction *option) {
        settings->setPageOrder(option->data().toInt());
    });
    auto compose = action("mail-message-new", QStyle::SP_FileIcon, QObject::tr("Compose"), QKeySequence::New);
    auto refresh = action("view-refresh", QStyle::SP_BrowserReload, QObject::tr("Refresh"), QKeySequence::Refresh);
    auto preferences = action("configure", QStyle::SP_FileDialogDetailedView, QObject::tr("Settings"), QKeySequence("Ctrl+,"), false);
    auto editDrafts = new QAction(localDrafts->icon(), localDrafts->toolTip(), bar);
    editDrafts->setObjectName("editSavedDrafts");
    editDrafts->setVisible(false);
    QObject::connect(editDrafts, &QAction::triggered, localDrafts, &QAction::trigger);
    bar->addActions({editDrafts, compose, refresh, newer, older});
    auto clearSelection = selectionBar->addAction(QObject::tr("Clear selection"));
    clearSelection->setToolTip(QObject::tr("Clear selection (Esc)"));
    auto selectionCount = new QLabel;
    selectionCount->setObjectName("selectionCount");
    selectionCount->setContentsMargins(2, 0, 8, 0);
    selectionBar->addWidget(selectionCount);
    selectionBar->addActions({trash, refile, copyTo, star, seen, archive, spam});
    auto editDraft = action("document-edit", QStyle::SP_FileDialogDetailedView, QObject::tr("Edit draft"), {});
    editDraft->setObjectName("editDraft");
    editDraft->setVisible(false);
    messageBar->addActions({editDraft, reply, forward, refile, copyTo, archive, trash});
    auto more = messageBar->addAction(QObject::tr("More actions"));
    auto searchIcon = filter->addAction(QIcon(), QLineEdit::LeadingPosition);
    auto actions = new QMenu(messageBar);
    actions->addActions({replyAll, forwardAttachment, seen,
                         spam, files, images, format, original, print});
    more->setMenu(actions);
    auto moreButton = qobject_cast<QToolButton *>(messageBar->widgetForAction(more));
    moreButton->setPopupMode(QToolButton::InstantPopup);
    moreButton->setStyleSheet("QToolButton::menu-indicator {image:none;}");
    // The shared icon engines follow palette and scale changes at paint time.
    refresh->setIcon(smallthingz::bettermail::settingsIcon(smallthingz::bettermail::SettingsGlyph::Refresh));
    preferences->setIcon(smallthingz::bettermail::settingsIcon(smallthingz::bettermail::SettingsGlyph::General));
    moreButton->setFocusPolicy(Qt::StrongFocus);
    auto updateToolbarIcons = [=](const QPalette &palette) {
        auto toolbarIcon = [&](auto paint) {
            QPixmap pixmap(bar->iconSize() * 3);
            pixmap.fill(Qt::transparent);
            QPainter p(&pixmap);
            p.setWindow(-10, -10, 20, 20);
            p.setRenderHint(QPainter::Antialiasing);
            p.setPen(QPen(palette.buttonText(), 1.6, Qt::SolidLine, Qt::RoundCap, Qt::RoundJoin));
            paint(p);
            p.end();
            return QIcon(pixmap);
        };
        back->setIcon(toolbarIcon([](QPainter &p) {
            p.drawPolyline(QPolygon{{-1,-6},{-7,0},{-1,6}});
            p.drawLine(-7,0,7,0);
        }));
        newer->setIcon(back->icon());
        older->setIcon(toolbarIcon([](QPainter &p) {
            p.drawPolyline(QPolygon{{1,-6},{7,0},{1,6}});
            p.drawLine(-7,0,7,0);
        }));
        sortBy->setIcon(toolbarIcon([](QPainter &p) {
            p.drawLine(-8,-5,2,-5);
            p.drawLine(-8,0,0,0);
            p.drawLine(-8,5,-4,5);
            p.drawLine(5,-6,5,6);
            p.drawPolyline(QPolygon{{2,3},{5,6},{8,3}});
        }));
        compose->setIcon(toolbarIcon([](QPainter &p) {
            QPainterPath pen;
            pen.moveTo(-8,8);
            pen.lineTo(-7,3.8);
            pen.lineTo(4,-7.2);
            pen.quadTo(5.3,-8.5,6.6,-7.2);
            pen.lineTo(7.2,-6.6);
            pen.quadTo(8.5,-5.3,7.2,-4);
            pen.lineTo(-3.8,7);
            pen.closeSubpath();
            p.drawPath(pen);
            p.drawLine(2,-5,5,-2);
        }));
        auto answer = [&](bool outgoing, bool both) {
            return toolbarIcon([&](QPainter &p) {
                if (outgoing != QApplication::isRightToLeft()) p.scale(-1, 1);
                const int x = both ? -3 : -7;
                if (both) p.drawPolyline(QPolygon{{-4,-6},{-9,-1},{-4,4}});
                p.drawPolyline(QPolygon{{x+5,-6},{x,-1},{x+5,4}});
                QPainterPath arrow;
                arrow.moveTo(x,-1);
                arrow.lineTo(3,-1);
                arrow.quadTo(8,-1,8,4);
                arrow.lineTo(8,6);
                p.drawPath(arrow);
            });
        };
        clearSelection->setIcon(toolbarIcon([](QPainter &p) {
            p.drawLine(-5, -5, 5, 5);
            p.drawLine(-5, 5, 5, -5);
        }));
        reply->setIcon(answer(false, false));
        replyAll->setIcon(answer(false, true));
        forward->setIcon(answer(true, false));
        trash->setIcon(smallthingz::bettermail::folderIcon("trash", palette));
        archive->setIcon(smallthingz::bettermail::folderIcon("archive", palette));
        seen->setIcon(smallthingz::bettermail::folderIcon("unread", palette));
        spam->setIcon(smallthingz::bettermail::folderIcon("spam", palette));
        refile->setIcon(toolbarIcon([](QPainter &p) {
            p.setWindow(0,0,24,24);
            smallthingz::bettermail::paintFolder(p);
            p.drawPolyline(QPolygon{{13,10},{16,13},{13,16}});
            p.drawLine(8,13,16,13);
        }));
        copyTo->setIcon(toolbarIcon([](QPainter &p) {
            p.drawRoundedRect(QRect(-3,-4,11,12), 1.5, 1.5);
            p.drawPolyline(QPolygon{{-6,5},{-8,5},{-8,-8},{4,-8},{4,-7}});
        }));
        auto starIcon = smallthingz::bettermail::folderIcon("starred", palette);
        const auto filled = toolbarIcon([](QPainter &p) {
            smallthingz::bettermail::paintStar(p, QRectF(-10,-10,20,20), QColor("#d99508"), true);
        });
        starIcon.addPixmap(filled.pixmap(48), QIcon::Normal, QIcon::On);
        star->setIcon(starIcon);
        more->setIcon(toolbarIcon([](QPainter &p) {
            p.setBrush(p.pen().brush());
            p.setPen(Qt::NoPen);
            for (int x : {-6, 0, 6}) p.drawEllipse(QPointF(x, 0), 1.6, 1.6);
        }));
        searchIcon->setIcon(toolbarIcon([](QPainter &p) {
            p.drawEllipse(QPoint(-2,-2), 5, 5);
            p.drawLine(2, 2, 7, 7);
        }));
    };
    updateToolbarIcons(app.palette());
    QObject::connect(&app, &QGuiApplication::paletteChanged, bar, updateToolbarIcons);
    auto pages = new QStackedWidget;
    window.setCentralWidget(pages);
    bool unifiedMode = app.arguments().size() == 1;
    auto welcome = new QWidget;
    auto start = new QVBoxLayout(welcome);
    start->setSpacing(window.fontMetrics().height());
    start->addStretch();
    auto logo = new smallthingz::bettermail::MailLogo;
    start->addWidget(logo, 0, Qt::AlignHCenter);
    auto title = new QLabel(app.applicationDisplayName());
    auto font = window.font();
    font.setWeight(QFont::DemiBold);
    font.setPixelSize(window.fontMetrics().height() * 2);
    title->setFont(font);
    title->setAlignment(Qt::AlignCenter);
    start->addWidget(title);
    for (auto command : {connectAccount, directory, localDrafts, preferences}) {
        auto button = new QPushButton(command == connectAccount ? QObject::tr("Add account") : command->text());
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
    auto sidebar = new QWidget;
    sidebar->setAutoFillBackground(true);
    sidebar->setBackgroundRole(QPalette::AlternateBase);
    auto sideLayout = new QVBoxLayout(sidebar);
    sideLayout->setContentsMargins(4, 0, 4, 4);
    sideLayout->setSpacing(0);
    auto heading = new QLabel(QObject::tr("Folders"));
    auto headingFont = window.font();
    headingFont.setWeight(QFont::DemiBold);
    heading->setFont(headingFont);
    struct SidebarToggle : QToolButton {
        void paintEvent(QPaintEvent *) override {
            QPainter p(this);
            p.setRenderHint(QPainter::Antialiasing);
            p.translate(QRectF(rect()).center());
            if (underMouse() || hasFocus()) {
                auto tint = palette().highlight().color();
                tint.setAlpha(hasFocus() ? 55 : 30);
                p.setPen(Qt::NoPen);
                p.setBrush(tint);
                p.drawRoundedRect(QRect(-16,-16,32,32), 7, 7);
                p.setBrush(Qt::NoBrush);
            }
            p.setPen(QPen(palette().buttonText(), 1.5));
            p.drawRoundedRect(QRect(-8, -6, 16, 12), 2, 2);
            p.drawLine(-2, -6, -2, 6);
            if (isChecked()) p.fillRect(-6, -4, 3, 8, palette().buttonText());
        }
    };
    auto fold = new SidebarToggle;
    fold->setCheckable(true);
    fold->setObjectName("toggleSidebar");
    fold->setAutoRaise(true);
    fold->setFocusPolicy(Qt::StrongFocus);
    fold->setFixedSize(4 * unit - 8, bar->height());
    auto sideHeader = new QHBoxLayout;
    sideHeader->setSpacing(0);
    sideHeader->addWidget(fold);
    sideHeader->addWidget(heading, 1);
    sideLayout->addLayout(sideHeader);
    // Match the activity strip underneath the adjacent mailbox header.
    sideLayout->addSpacing(1);

    auto rail = new QListView;
    rail->setObjectName("folderRail");
    auto folderRow = new smallthingz::bettermail::SidebarRow(rail);
    rail->setItemDelegate(folderRow);
    sideLayout->addWidget(rail, 1);
    rail->viewport()->setBackgroundRole(QPalette::AlternateBase);
    rail->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    rail->setMouseTracking(true);
    rail->setAccessibleName(QObject::tr("Folders"));
    rail->setModel(folders->model());
    rail->setEditTriggers(QAbstractItemView::NoEditTriggers);
    rail->setFrameShape(QFrame::NoFrame);
    rail->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    rail->setIconSize(QSize(unit + 6, unit + 6));
    rail->setSpacing(0);
    rail->setTextElideMode(Qt::ElideRight);

    const int sidebarRowHeight = smallthingz::bettermail::sidebarHeight(window.fontMetrics());
    auto draftFallback = new smallthingz::bettermail::SidebarButton;
    draftFallback->setObjectName("draftsFolder");
    draftFallback->setDefaultAction(localDrafts);
    draftFallback->setSizePolicy(QSizePolicy::Ignored, QSizePolicy::Fixed);
    draftFallback->setFixedHeight(sidebarRowHeight);
    draftFallback->setIconSize(rail->iconSize());
    draftFallback->hide();
    sideLayout->addSpacing(3);
    sideLayout->addWidget(draftFallback);
    auto sidebarSettings = new smallthingz::bettermail::SidebarButton;
    sidebarSettings->setDefaultAction(preferences);
    sidebarSettings->setObjectName("sidebarSettings");
    sidebarSettings->setAccessibleName(preferences->text());
    sidebarSettings->setFocusPolicy(Qt::StrongFocus);
    sidebarSettings->setSizePolicy(QSizePolicy::Ignored, QSizePolicy::Fixed);
    sidebarSettings->setFixedHeight(sidebarRowHeight);
    sidebarSettings->setIconSize(rail->iconSize());
    sideLayout->addWidget(sidebarSettings);
    auto accountNav = new smallthingz::bettermail::AccountPicker;
    accountNav->setObjectName("accountNav");
    accountNav->addAccountCommand(connectAccount);
    accountNav->setAccessibleName(QObject::tr("Account"));
    accountNav->setSizeAdjustPolicy(QComboBox::AdjustToMinimumContentsLengthWithIcon);
    accountNav->setSizePolicy(QSizePolicy::Ignored, QSizePolicy::Fixed);
    accountNav->setIconSize(rail->iconSize());
    accountNav->setFixedHeight(sidebarRowHeight);
    accountNav->view()->setMinimumWidth(18 * unit);
    QObject::connect(accountNav, &QComboBox::currentTextChanged, accountNav, [accountNav](const QString &text) {
        accountNav->setToolTip(Qt::convertFromPlainText(text));
    });
    accountNav->hide();
    sideLayout->addSpacing(3);
    sideLayout->addWidget(accountNav);
    QObject::connect(&app, &QGuiApplication::paletteChanged, rail, [=](const QPalette &palette) {
        for (int i = 0; i < folders->count(); ++i)
            folders->setItemIcon(i, smallthingz::bettermail::folderIcon(folders->itemText(i).section("   ", 0, 0), palette));
        if (accountNav->count()) accountNav->setItemIcon(0, smallthingz::bettermail::folderIcon("Inbox", palette));
    });
    auto feed = new QWidget;
    auto layout = new QVBoxLayout(feed);
    layout->setContentsMargins(0, 0, 0, 0);
    layout->setSpacing(0);
    folders->setParent(feed);
    folders->hide();
    if (unifiedMode) mailboxName->setText(QObject::tr("Unified Inbox"));
    auto list = new MailSelection::MessageList;
    list->setObjectName("accountRows");
    list->setAccessibleName(QObject::tr("Messages"));
    list->setFrameShape(QFrame::NoFrame);
    list->setSelectionMode(QAbstractItemView::ExtendedSelection);
    list->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    list->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    list->setTextElideMode(Qt::ElideRight);
    list->setMouseTracking(true);
    // Reserve the trailing strip for a flag. Consume the full gesture so
    // changing a flag never selects the row or sends a read command.
    struct MailRow final : QStyledItemDelegate {
        MailSelection::MessageList *view;
        smallthingz::bettermail::MessageRow<MailSettings> message;
        std::function<void(QListWidgetItem *)> &toggle;
        std::optional<QPersistentModelIndex> pressed;
        std::function<void(QListWidgetItem *)> select;
        bool pressedStar = false;
        QTimer resize;
        mutable QHash<QString, QSize> sizes;
        mutable int measuredWidth = -1, measuredLines = 0;
        mutable QFont measuredFont;
        const MailSettings &settings;
        QRect avatarRect(QRect row) const {
            auto content = QStyle::visualRect(view->layoutDirection(), row, row.adjusted(0, 0, -starRect(row).width(), 0));
            return message.avatarRect(content, view->fontMetrics().lineSpacing(), view->layoutDirection());
        }
        MailRow(MailSelection::MessageList *list, const MailSettings &prefs, std::function<void(QListWidgetItem *)> &star)
            : QStyledItemDelegate(list), view(list), message(nullptr, prefs), toggle(star), settings(prefs) {
            resize.setSingleShot(true);
            connect(&resize, &QTimer::timeout, this, [this] {
                if (view->count() && view->isVisible()) relayout();
            });
            connect(view->model(), &QAbstractItemModel::modelReset, this, [this] { sizes.clear(); });
            view->viewport()->installEventFilter(this);
        }
        QSize sizeHint(const QStyleOptionViewItem &o, const QModelIndex &index) const override {
            const int width = view->viewport()->width() - 2 * view->fontMetrics().height();
            if (width != measuredWidth || settings.messageLines() != measuredLines || measuredFont != o.font) {
                measuredWidth = width;
                measuredLines = settings.messageLines();
                measuredFont = o.font;
                sizes.clear();
            }
            const auto preview = index.data(MailListPresentation::PreviewRole).toString();
            const auto cached = sizes.constFind(preview);
            if (cached != sizes.constEnd()) return *cached;
            const auto size = message.sizeForWidth(o, index, width);
            if (sizes.size() >= 4096) sizes.clear();
            sizes.insert(preview, size);
            return size;
        }
        void relayout() {
            const auto anchor = MailSelection::captureScrollAnchor(*view);
            const int offset = view->verticalScrollBar()->value();
            static_cast<QAbstractItemView *>(view)->doItemsLayout();
            MailSelection::restoreScrollAnchor(*view, anchor, offset);
        }
        QRect starRect(QRect row) const {
            auto strip = row;
            strip.setLeft(row.right() + 1 - 2 * view->fontMetrics().height());
            return QStyle::visualRect(view->layoutDirection(), row, strip);
        }
        bool eventFilter(QObject *target, QEvent *event) override {
            if (target != view->viewport()) return QStyledItemDelegate::eventFilter(target, event);
            const auto type = event->type();
            if (type == QEvent::Resize) {
                auto change = static_cast<QResizeEvent *>(event);
                if (change->oldSize().width() != change->size().width()) resize.start(40);
            }
            if (type == QEvent::ToolTip) {
                auto help = static_cast<QHelpEvent *>(event);
                const auto index = view->indexAt(help->pos());
                const auto avatar = avatarRect(view->visualRect(index));
                if (!index.isValid() || !avatar.contains(help->pos())) return false;
                const bool checked = view->checking && view->selectionModel()->isSelected(index);
                QToolTip::showText(help->globalPos(), checked ? tr("Deselect message") : tr("Select message"),
                                   view->viewport(), avatar);
                return true;
            }
            if (type != QEvent::MouseButtonPress && type != QEvent::MouseButtonRelease &&
                type != QEvent::MouseButtonDblClick) return false;
            auto mouse = static_cast<QMouseEvent *>(event);
            if (mouse->button() == Qt::RightButton) return true;
            if (mouse->button() != Qt::LeftButton) return false;
            const auto pos = mouse->position().toPoint();
            const auto index = view->indexAt(pos);
            const auto row = view->visualRect(index);
            const bool flag = starRect(row).contains(pos);
            const bool hit = index.isValid() && (flag || avatarRect(row).contains(pos)) &&
                mouse->modifiers() == Qt::NoModifier;
            if (type == QEvent::MouseButtonRelease) {
                const auto down = std::exchange(pressed, std::nullopt);
                if (down && hit && *down == index && pressedStar == flag) {
                    auto &click = flag ? toggle : select;
                    if (click) click(view->item(index.row()));
                }
                return down.has_value();
            }
            pressed.reset();
            pressedStar = flag;
            if (hit) pressed = type == QEvent::MouseButtonPress ? index : QModelIndex{};
            return hit;
        }
        void paint(QPainter *p, const QStyleOptionViewItem &o, const QModelIndex &index) const override {
            const auto flag = starRect(o.rect);
            // Highlight follows the cursor. Check marks follow explicit selection.
            auto text = o;
            const bool cursor = view->currentIndex() == index;
            const bool checked = view->checking && (o.state & QStyle::State_Selected);
            text.state.setFlag(QStyle::State_Selected, cursor || checked);
            if (cursor || checked) smallthingz::bettermail::selectMessagePalette(text.palette, cursor);
            message.paintWithTrailing(p, text, index, flag.width(), checked);
            const bool selected = cursor || checked;
            const bool starred = index.data(MailListPresentation::StarRole).toBool();
            const auto avatar = avatarRect(o.rect);
            if (checked && !avatar.isEmpty()) {
                p->save();
                p->setRenderHint(QPainter::Antialiasing);
                p->setPen(Qt::NoPen);
                p->setBrush(o.palette.base());
                p->drawEllipse(avatar);
                p->translate(QRectF(avatar).center());
                p->scale(avatar.width() / 24., avatar.height() / 24.);
                p->setPen(QPen(o.palette.text(), 2.5, Qt::SolidLine, Qt::RoundCap, Qt::RoundJoin));
                p->drawPolyline(QPolygon{{-6,0},{-2,4},{6,-4}});
                p->restore();
            }
            auto ink = text.palette.color(selected ? QPalette::HighlightedText : QPalette::Text);
            if (!selected) ink.setAlphaF(0.75);
            p->save();
            const int diameter = o.fontMetrics.height() + 4;
            QRectF glyph(0, 0, diameter, diameter);
            glyph.moveCenter(QRectF(flag).center());
            smallthingz::bettermail::paintStar(*p, glyph, starred && !selected ? QColor("#d99508") : ink, starred);
            p->restore();
        }
    };
    auto inboxRows = new MailSelection::MessageList;
    inboxRows->setSelectionMode(QAbstractItemView::ExtendedSelection);
    std::function<void(QListWidgetItem *)> toggleUnifiedStar, toggleAccountStar;
    inboxRows->setObjectName("inboxRows");
    inboxRows->setAccessibleName(QObject::tr("Unified Inbox"));
    inboxRows->setFrameShape(QFrame::NoFrame);
    inboxRows->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    inboxRows->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    inboxRows->setMouseTracking(true);
    inboxRows->setItemDelegate(new MailRow(inboxRows, *settings, toggleUnifiedStar));
    list->setItemDelegate(new MailRow(list, *settings, toggleAccountStar));
    inboxRows->hide();
    settings->onPageOrder = [=](int order) {
        auto selected = orders->actions().at(order);
        selected->setChecked(true);
        sortBy->setToolTip(QObject::tr("Sort by · %1").arg(selected->text()));
        for (auto *view : {list, inboxRows}) {
            if (!MailPageOrder::apply(*view, order)) continue;
            if (auto *item = view->currentItem(); item && !item->isHidden()) view->scrollToItem(item);
            else view->scrollToTop();
        }
    };
    settings->onPageOrder(settings->pageOrder());
    auto reader = new MessageReader;
    reader->backgroundRendering = true;
    reader->setReadOnly(true);
    reader->setAccessibleName(QObject::tr("Message"));
    reader->setFrameShape(QFrame::NoFrame);
    reader->document()->setDocumentMargin(1.4 * unit);
    reader->setTabChangesFocus(true);
    reader->setWordWrapMode(QTextOption::WrapAtWordBoundaryOrAnywhere);
    auto activity = new QWidget;
    activity->setFixedHeight(1);
    activity->setBackgroundRole(QPalette::Highlight);
    auto listHeader = new QStackedWidget;
    listHeader->setSizePolicy(QSizePolicy::Ignored, QSizePolicy::Fixed);
    listHeader->setFixedHeight(bar->height());
    listHeader->addWidget(bar);
    listHeader->addWidget(selectionBar);
    layout->addWidget(listHeader);
    layout->addWidget(activity);
    layout->addWidget(list);
    layout->addWidget(inboxRows);
    split->addWidget(sidebar);
    split->addWidget(feed);
    auto readerPane = new QWidget;
    readerPane->setObjectName("readerPane");
    auto readerLayout = new QVBoxLayout(readerPane);
    readerLayout->setContentsMargins(0, 0, 0, 0);
    readerLayout->setSpacing(0);
    auto details = new MessageDetails(*readerLayout);
    std::function<void()> forwardRefresh, formatRefresh, printRefresh;
    details->watchReaderWindow(&window);
    reader->onWebAddress = [details](const QString &address) { details->showText(address, true); };
    QObject::connect(pages, &QStackedWidget::currentChanged, details, [pages, split, details, &forwardRefresh, &formatRefresh, &printRefresh] {
        if (pages->currentWidget() != split) details->retireView();
        if (forwardRefresh) forwardRefresh();
        if (formatRefresh) formatRefresh();
        if (printRefresh) printRefresh();
    });
    auto header = new QWidget;
    header->setObjectName("readerHeader");
    header->setFixedHeight(messageBar->height());
    auto headerLayout = new QHBoxLayout(header);
    headerLayout->setContentsMargins(6, 0, 0, 0);
    headerLayout->setSpacing(0);
    auto compactBack = new QToolButton;
    compactBack->setObjectName("backToMessages");
    compactBack->setDefaultAction(back);
    compactBack->setAutoRaise(true);
    compactBack->setIconSize(messageBar->iconSize());
    compactBack->hide();
    headerLayout->addWidget(compactBack);
    headerLayout->addWidget(details, 1);
    headerLayout->addWidget(messageBar);
    readerLayout->addWidget(header);
    readerLayout->addWidget(reader, 1);
    // The loading surface never owns a message handle or enables reader actions.
    auto loading = new QWidget;
    loading->setObjectName("messageLoading");
    auto loadingLayout = new QVBoxLayout(loading);
    loadingLayout->setContentsMargins(unit, unit, unit, unit);
    loadingLayout->setSpacing(unit / 2);
    auto loadingLabel = [&](const char *name) {
        auto label = new QLabel;
        label->setObjectName(name);
        label->setTextFormat(Qt::PlainText);
        label->setWordWrap(true);
        label->setSizePolicy(QSizePolicy::Ignored, QSizePolicy::Preferred);
        loadingLayout->addWidget(label);
        return label;
    };
    auto loadingBack = new QToolButton;
    loadingBack->setDefaultAction(back);
    loadingBack->setAutoRaise(true);
    loadingLayout->addWidget(loadingBack, 0, Qt::AlignLeading);
    auto loadingSubject = loadingLabel("loadingSubject");
    auto subjectFont = loadingSubject->font();
    subjectFont.setBold(true);
    loadingSubject->setFont(subjectFont);
    auto loadingSender = loadingLabel("loadingSender");
    auto progress = new QProgressBar;
    progress->setRange(0, 0);
    progress->setTextVisible(false);
    progress->setFixedHeight(4);
    progress->setAccessibleName(QObject::tr("Loading message"));
    loadingLayout->addWidget(progress);
    auto loadingPreview = loadingLabel("loadingPreview");
    loadingLayout->addStretch();
    loading->hide();
    readerLayout->addWidget(loading, 1);
    split->addWidget(readerPane);
    split->setChildrenCollapsible(false);
    split->setHandleWidth(4);
    split->setStretchFactor(1, 1);
    split->setStretchFactor(2, 1);
    feed->setMinimumWidth(210);
    reader->setMinimumWidth(240);
    QList<int> preferred{15 * unit, 25 * unit, 36 * unit};
    bool compact = false;
    bool reading = false, batchSelecting = false;
    bool folded = false, expandedNarrow = false;
    auto placeActions = [&] {
        listHeader->setCurrentWidget(batchSelecting ? selectionBar : bar);
        messageBar->setVisible(!batchSelecting);
        for (auto view : {list, inboxRows}) {
            const bool checking = batchSelecting && view == (unifiedMode ? inboxRows : list);
            if (std::exchange(view->checking, checking) != checking) view->viewport()->update();
        }
        // In a single pane keep the list live until the body arrives. Dock
        // below it so pending reads never move the row under the pointer.
        const bool docked = compact && !reading;
        if ((loading->parentWidget() == feed) != docked) {
            const bool active = !loading->isHidden();
            if (docked) layout->addWidget(loading);
            else readerLayout->addWidget(loading, 1);
            for (auto label : {loadingSubject, loadingSender, loadingPreview})
                label->setWordWrap(!docked);
            loadingLayout->setContentsMargins(unit, docked ? unit / 2 : unit, unit, docked ? unit / 2 : unit);
            loading->setVisible(active);
        }
        loadingBack->setVisible(compact && reading);
        header->setVisible(reading && loading->isHidden());
        reader->setVisible(reading && loading->isHidden());
    };
    auto adjust = [&] {
        const bool narrow = window.width() < qMax(760, window.fontMetrics().averageCharWidth() * 95);
        const bool restore = compact && !narrow;
        const auto *focused = app.focusWidget();
        using MailDesktopLayout::containsFocus;
        if (narrow && !compact)
            reading = MailDesktopLayout::compactReading(reading, focused, feed, rail,
                readerPane, !reader->document()->isEmpty());
        compact = narrow;
        if (restore) expandedNarrow = false;
        const bool icons = compact ? !expandedNarrow : folded;
        const bool resized = icons != folderRow->iconsOnly;
        const bool opening = reading && readerPane->isHidden();
        if (resized || fold->toolTip().isEmpty()) {
            folderRow->iconsOnly = accountNav->iconsOnly = icons;
            sidebar->setMinimumWidth((icons ? 4 : 11) * unit);
            sidebar->setMaximumWidth((icons ? 4 : 24) * unit);
            heading->setVisible(!icons);
            fold->setChecked(icons);
            fold->setToolTip(icons ? QObject::tr("Expand folders") : QObject::tr("Collapse folders"));
            fold->setAccessibleName(fold->toolTip());
            draftFallback->setToolButtonStyle(icons ? Qt::ToolButtonIconOnly : Qt::ToolButtonTextBesideIcon);
            sidebarSettings->setToolButtonStyle(icons ? Qt::ToolButtonIconOnly : Qt::ToolButtonTextBesideIcon);
            rail->viewport()->update();
            accountNav->update();
        }
        const bool showReader = compact && reading;
        const bool focusReader = showReader && feed->isVisible() && containsFocus(feed, focused);
        const bool focusFeed = !reading && containsFocus(readerPane, focused);
        back->setVisible(reading);
        compactBack->setVisible(showReader);
        placeActions();
        inboxRows->setVisible(unifiedMode);
        list->setVisible(!unifiedMode);
        feed->setVisible(!showReader);
        if (!reading && !readerPane->isHidden()) details->retireView();
        readerPane->setVisible(reading || !compact);
        if (restore || resized || opening)
            split->setSizes({icons ? 4 * unit : preferred[0], preferred[1], preferred[2]});
        pages->updateGeometry();
        if (forwardRefresh) forwardRefresh();
        if (formatRefresh) formatRefresh();
        if (printRefresh) printRefresh();
        if (focusReader) reader->setFocus();
        if (focusFeed) (unifiedMode ? inboxRows : list)->setFocus();
    };
    QObject::connect(fold, &QToolButton::clicked, [&] {
        if (compact) expandedNarrow = !expandedNarrow;
        else folded = !folded;
        adjust();
    });
    split->setSizes(preferred);
    QObject::connect(split, &QSplitter::splitterMoved, [&] {
        if (compact) return;
        const auto sizes = split->sizes();
        if (!folded) preferred[0] = sizes.at(0);
        preferred[1] = sizes.at(1);
        preferred[2] = sizes.at(2);
    });
    QTimer noticeTime;
    noticeTime.setSingleShot(true);
    auto clearNotice = [&] {
        noticeTime.stop();
        window.setWindowTitle(app.applicationDisplayName());
        filter->setPlaceholderText(QObject::tr("Search this page"));
        filter->setToolTip(QObject::tr("Search this page (Ctrl+K)"));
    };
    QObject::connect(&noticeTime, &QTimer::timeout, &window, clearNotice);
    auto notify = [&](const QString &text, int duration = 5000) {
        // A notice can move between the search field and title as focus changes.
        // Clear its previous surface before showing the new status.
        clearNotice();
        if (text.isEmpty()) return;
        if (filter->isVisible() && filter->text().isEmpty() && !filter->hasFocus()) {
            filter->setPlaceholderText(text.simplified());
            filter->setToolTip(Qt::convertFromPlainText(text));
        } else window.setWindowTitle(text.simplified() + " | " + app.applicationDisplayName());
        noticeTime.start(duration);
    };
    auto escape = new QShortcut(QKeySequence(Qt::Key_Escape), readerPane);
    escape->setContext(Qt::WidgetWithChildrenShortcut);
    QObject::connect(escape, &QShortcut::activated, back, [&, back] {
        if (details->hasPanel()) {
            details->closePanel();
            return details->setFocus();
        }
        if (batchSelecting) return clearSelection->trigger();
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
    QString coreProtocolFailure;
    QJsonObject state;
    QJsonArray inboxAccounts;
    settings->onAvatarChanged = [&](const QByteArray &id) {
        for (int i = 0; i < inboxAccounts.size() && i+1 < accountNav->count(); ++i) {
            const auto owner = inboxAccounts.at(i).toObject().value("owner").toObject();
            if (MailSettings::accountId(owner) == id) accountNav->setItemIcon(i+1,settings->accountIcon(owner));
        }
        if (!accountAddress.isEmpty() && MailSettings::accountId(avatarOwner) == id)
            connectAccount->setIcon(settings->accountIcon(avatarOwner));
    };
    auto setRoster = [&](const QJsonArray &accounts, int current) {
        bool sameRoster = accountNav->count() == accounts.size() + 1;
        for (int i = 0; sameRoster && i < accounts.size(); ++i)
            sameRoster = inboxAccounts.at(i).toObject().value("owner") == accounts.at(i).toObject().value("owner");
        inboxAccounts = accounts;
        // Keep a keyboard or mouse choice in progress across background refreshes.
        if (!sameRoster) {
            accountNav->hidePopup();
            accountNav->clear();
            accountNav->addItem(smallthingz::bettermail::folderIcon("Inbox", app.palette()), QObject::tr("Unified Inbox"));
            const auto labels = settings->accountLabels(inboxAccounts);
            for (int i = 0; i < inboxAccounts.size(); ++i) {
                const auto owner = inboxAccounts.at(i).toObject().value("owner").toObject();
                const auto user = owner.value("user").toString().simplified();
                const auto &label = labels.at(i);
                accountNav->addItem(settings->accountIcon(owner), label);
                accountNav->setItemData(i + 1, Qt::convertFromPlainText(user + " · " + owner.value("host").toString()), Qt::ToolTipRole);
            }
        }
        accountNav->setCurrentIndex(current);
        accountNav->show();
    };
    PreferenceSync preferenceSync(*settings, inboxAccounts, syncSettings, [&](QString error) {
        notify(QObject::tr("Sync mail preferences: %1").arg(error));
    });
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
    settings->addAccountCommand(connectAccount);
    settings->addCommand(directory, QObject::tr("Open Maildir"));
    settings->onTextSize = [reader, base = reader->font()](int percent) {
        auto font = base;
        if (font.pointSizeF() > 0) font.setPointSizeF(base.pointSizeF() * percent / 100.);
        else font.setPixelSize(qMax(1, qRound(base.pixelSize() * percent / 100.)));
        reader->setFont(font);
        reader->document()->setDefaultFont(font);
    };
    settings->onTextSize(settings->textPercent());
    bool setupFromSettings = false;
    QPointer<QWidget> previousFocus;
    QObject::connect(preferences, &QAction::triggered, [&] {
        if (pages->currentWidget() == settings) return;
        previousFocus = app.focusWidget();
        pages->setCurrentWidget(settings);
        settings->setAccounts(inboxAccounts, state.value("draftOwner").toObject());
        settings->openSettings();
    });
    QObject::connect(settings->back, &QPushButton::clicked, [&] {
        if (settings->closeAccountForm() && setupFromSettings) return;
        const bool mailbox = unifiedMode || state.value("rows").isArray();
        pages->setCurrentWidget(mailbox ? static_cast<QWidget *>(split) : welcome);
        if (mailbox) adjust(); // A refresh may have completed while settings hid the reader.
        if (previousFocus && previousFocus->isVisible()) previousFocus->setFocus();
    });
    for (const auto &key : {QKeySequence(Qt::Key_Escape), QKeySequence("Alt+Left")}) {
        auto leave = new QShortcut(key, settings);
        leave->setContext(Qt::WidgetWithChildrenShortcut);
        QObject::connect(leave, &QShortcut::activated, settings, [settings] {
            settings->back->click();
        });
    }
    auto cancelPreview = [](QProcess *&slot) {
        if (auto job = std::exchange(slot, nullptr)) {
            job->disconnect();
            if (job->state() == QProcess::NotRunning) job->deleteLater();
            else {
                QObject::connect(job, &QProcess::finished, job, &QObject::deleteLater);
                job->kill();
            }
        }
    };
    QProcess *imageJob = nullptr;
    bool imageLimitedOnly = false;
    // A canceled read or pending move can clear the surface while the
    // underlying mailbox still owns the same selected key and content.
    bool readerMatchesState = false;
    auto clearReader = [&] {
        readerMatchesState = false;
        // A cached preview may lead the foreground mailbox. Retire the
        // previous document's image response before replacing its body.
        cancelPreview(imageJob);
        images->setVisible(false);
        imageLimitedOnly = false;
        reader->display({});
        details->bind({}, {});
    };
    auto loadImages = [&](bool enabled) {
        if (enabled && imageLimitedOnly) {
            notify(QObject::tr("Some images were omitted by display limits."), 3500);
            return;
        }
        imageLimitedOnly = false;
        images->setText(QObject::tr("Load images"));
        images->setToolTip(QObject::tr("Load remote images for this message. Senders may see that you opened it."));
        const auto rich = state.value("rich").toString();
        images->setVisible(false);
        cancelPreview(imageJob);
        if (plainMode || !rich.contains("<!--bm-image:")) return;
        auto job = imageJob = new QProcess(&window);
        job->setObjectName("messageImages");
        const auto dir = QStandardPaths::writableLocation(QStandardPaths::CacheLocation);
        const QJsonObject request{{"action", "images"}, {"id", rich},
                                  {"path", QDir(dir).filePath("images")}, {"enabled", enabled}};
        QObject::connect(job, &QProcess::started, job, [job, request] {
            job->write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
            job->closeWriteChannel();
        });
        auto finish = [&, job, enabled](QString failure) {
            job->deleteLater();
            if (job != imageJob) return;
            imageJob = nullptr;
            if (plainMode) return;
            const auto result = failure.isEmpty()
                ? MailCoreProcess::decode(job->readAllStandardOutput(), failure) : QJsonObject{};
            if (failure.isEmpty()) failure = result.value("error").toString();
            if (!failure.isEmpty()) {
                images->setVisible(true);
                if (enabled) notify(QObject::tr("Load images: %1").arg(failure), 5000);
                return;
            }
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
                notify(missing && limited
                    ? QObject::tr("Some images could not be loaded or were omitted by display limits.")
                    : limited ? QObject::tr("Some images were omitted by display limits.")
                              : QObject::tr("Some images could not be loaded."), 3500);
            // Keep the source tokens in state for retries and flag-only updates.
            if (html.count("data:image/") > state.value("rich").toString().count("data:image/"))
                reader->showImages(html);
        };
        QObject::connect(job, &QProcess::finished, job, [job, finish](int code, QProcess::ExitStatus status) {
            finish(MailCoreProcess::exitFailure(*job, code, status));
        });
        QObject::connect(job, &QProcess::errorOccurred, job, [job, finish](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) finish(job->errorString());
        });
        MailCoreProcess::start(*job);
    };
    QObject::connect(images, &QAction::triggered, [&] { loadImages(true); });
    QString operation;
    QJsonObject offlineRead;
    bool remember = true;
    auto launch = app.arguments().value(1);
    auto launchRequest = [](const QString &launch) {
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
    QPointer<AccountForm> accountAttempt;
    QTimer poll, verifying;
    verifying.setSingleShot(true);
    QObject::connect(&verifying, &QTimer::timeout, [&] {
        if (accountAttempt && settings->currentAccountForm() == accountAttempt && operation == "oauth-poll")
            accountAttempt->report(QObject::tr("Connecting…"));
    });
    poll.setSingleShot(true);
    auto cancelLogin = new QPushButton(QObject::tr("Cancel sign-in"), &window);
    auto loginShortcut = new QShortcut(QKeySequence(Qt::Key_Escape), &window);
    loginShortcut->setEnabled(false);
    QObject::connect(loginShortcut, &QShortcut::activated, cancelLogin, &QPushButton::click);
    start->insertWidget(start->count() - 1, cancelLogin, 0, Qt::AlignHCenter);
    cancelLogin->hide();
    auto continueLogin = [&](const QString &command) {
        operation = command;
        cancelLogin->setEnabled(false);
        core.write(QJsonDocument(QJsonObject{{"action", command}, {"remember", remember}}).toJson(QJsonDocument::Compact) + '\n');
    };
    QObject::connect(&poll, &QTimer::timeout, [&] {
        if (!accountAttempt || settings->currentAccountForm() != accountAttempt) return continueLogin("oauth-cancel");
        // Pending polls reply immediately. Account verification can take longer.
        verifying.start(1000);
        continueLogin("oauth-poll");
    });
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
    const QStringList bins{"trash", "deleted items", "bin", "[gmail]/trash", "[gmail]/bin", "[google mail]/trash"};
    auto folderName = [](const QJsonObject &folder) { return folder.value("name").toString().trimmed().toLower(); };
    auto updateForwardAttachment = [&](bool readerSelected, bool value) {
        const auto originalPart = state.value("original").toObject();
        const auto originalSize = originalPart.value("size").toInteger(-1);
        const bool canForwardAttachment = readerSelected && originalPart.value("id").toInteger(-1)>0 &&
            originalSize>0 && originalSize<=12*1024*1024 &&
            MailDetails::readerVisible(*pages,*split,*reader);
        forwardAttachment->setVisible(canForwardAttachment);
    };
    auto updateFormat = [&](bool readerSelected, bool value) {
        const bool canFormat = readerSelected && !state.value("rich").toString().isEmpty() &&
            state.value("original").toObject().value("id").toInteger(-1) > 0 &&
            MailDetails::readerVisible(*pages, *split, *reader);
        format->setVisible(canFormat);
        format->setText(plainMode ? QObject::tr("Show HTML") : QObject::tr("Show plain text"));
    };
    auto updatePrint = [&](bool readerSelected, bool value) {
        const bool visible = readerSelected && MailDetails::readerVisible(*pages, *split, *reader);
        print->setVisible(visible);
        print->setEnabled(visible && reader->printReady());
    };
    using Move = MailChanges::Change;
    quint64 moveGroup = 0, undoGroup = 0;
    QQueue<Move> moves;
    // A successful move can precede the next mailbox snapshot by several
    // batches. Filtering or undoing another batch must not reveal its rows.
    QList<Move> appliedMoves;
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
    undo->setToolTip(QObject::tr("Undo move (%1)").arg(QKeySequence(QKeySequence::Undo).toString(QKeySequence::NativeText)));
    auto dismiss = new QToolButton;
    dismiss->setIcon(app.style()->standardIcon(QStyle::SP_TitleBarCloseButton));
    dismiss->setAccessibleName(QObject::tr("Dismiss"));
    toastLayout->addWidget(notice);
    toastLayout->addWidget(undo);
    toastLayout->addWidget(dismiss);
    notice->setSizePolicy(QSizePolicy::Ignored, QSizePolicy::Preferred);
    toast->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Preferred);
    auto undoSlot = bar->insertWidget(searchSlot, toast);
    undoSlot->setVisible(false);
    auto updateStatus = [&] {
        searchSlot->setVisible(!undoSlot->isVisible());
        loginShortcut->setEnabled(!cancelLogin->isHidden() && pages->currentWidget() != settings);
        if (!cancelLogin->isHidden() && pages->currentWidget() != welcome)
            window.setWindowTitle(QObject::tr("Continue in your browser (Esc to cancel) | %1").arg(app.applicationDisplayName()));
    };
    auto accountSource = [&] {
        const auto folder = state.value("folders").toArray().at(state.value("folder").toInt(-1)).toObject();
        return QJsonObject{{"folderKey",folder.value("key")},{"number",state.value("number").toInt(1)}};
    };
    auto masked = [&](const QJsonObject &owner, const QJsonObject &source, const QString &key) {
        const auto matches = [&](const Move &m) { return m.masks(owner, source, key); };
        return std::any_of(moves.cbegin(), moves.cend(), matches) ||
            std::any_of(appliedMoves.cbegin(), appliedMoves.cend(), matches);
    };
    auto removed = [&](const QJsonValue &key) {
        return (!moves.isEmpty() || !appliedMoves.isEmpty()) && masked(state.value("draftOwner").toObject(), accountSource(), key.toString());
    };
    auto filteredOut = [&](QListWidgetItem *item) {
        const auto query = filter->text();
        return !query.isEmpty() && !item->text().contains(query, Qt::CaseInsensitive);
    };
    auto hidden = [&](QListWidgetItem *item) {
        if (moves.isEmpty() && appliedMoves.isEmpty()) return filteredOut(item);
        return removed(item->data(MailSelection::StableKeyRole).toString()) || filteredOut(item);
    };
    auto background = [&] { return operation == "refresh" || operation == "renew" || committing; };
    std::function<void()> drainMoves;
    QString inboxKey;
    QString unifiedFolder = "inbox";
    std::function<void()> resumeNavigation, rebindMailbox, resumePreview;
    QJsonArray unifiedFolders;
    QJsonObject displayedVisibility;
    bool fetchMissingFolders = false;
    auto folderSource = [&](QJsonObject owner) -> QJsonObject {
        if (unifiedFolder == "inbox") return {{"inbox",true}};
        for (auto entry : inboxAccounts) {
            const auto account = entry.toObject();
            if (account.value("owner") != owner) continue;
            const auto folder = account.value("folders").toArray().at(account.value("folder").toInt(-1)).toObject();
            if (folder.value("unifiedFolder") == unifiedFolder)
                return {{"folderKey",folder.value("key")}};
        }
        return {};
    };
    QQueue<int> refreshTargets;
    int refreshAccount = -1;
    bool syncingInbox = false;
    QJsonObject previewOwner;
    QString previewKey;
    QProcess *previewJob = nullptr;
    auto stopPreview = [&] { cancelPreview(previewJob); };
    auto leavePreview = [&] {
        stopPreview();
        previewKey.clear();
        previewOwner = {};
    };
    QObject::connect(back, &QAction::triggered, leavePreview);
    QObject::connect(find, &QShortcut::activated, leavePreview);
    auto accountAt = [&](int index) {
        return inboxAccounts.at(index).toObject().value("owner").toObject();
    };
    auto unifiedRow = [](QListWidgetItem *item) {
        return QJsonObject{{"accountIndex", item->data(Qt::UserRole).toInt()},
            {"key", item->data(MailSelection::StableKeyRole).toString()},
            {"star", item->data(MailListPresentation::StarRole).toBool()},
            {"read", item->data(MailListPresentation::ReadRole).toBool()}};
    };
    auto matchesCursor = [&](const QJsonObject &owner, const QString &key) {
        auto item = (unifiedMode ? inboxRows : list)->currentItem();
        if (!item || item->isHidden() || key.isEmpty() ||
            item->data(MailSelection::StableKeyRole).toString() != key) return false;
        return owner == (unifiedMode ? accountAt(item->data(Qt::UserRole).toInt())
                                     : state.value("draftOwner").toObject());
    };
    auto selectedMessages = [&] {
        if (!unifiedMode) return MailSelection::rows(*list, state);
        MailSelection::Rows result;
        if (batchSelecting) {
            for (auto item : inboxRows->selectedItems())
                if (!item->isHidden()) result.append(unifiedRow(item));
        } else if (auto item = inboxRows->currentItem(); item && !item->isHidden()) {
            result.append(unifiedRow(item));
        }
        return result;
    };
    auto readerSelectionMatches = [&] {
        return reading && !batchSelecting && matchesCursor(state.value("draftOwner").toObject(),
            activeRow().value("key").toString());
    };
    auto localFolderKey = [&](int index, const QString &slot) {
        QString key;
        for (auto entry : inboxAccounts.at(index).toObject().value("folders").toArray()) {
            auto f = entry.toObject();
            if (f.value("unifiedFolder") != slot) continue;
            if (!key.isEmpty()) return QString{};
            key = f.value("key").toString();
        }
        return key;
    };
    auto commonTargets = [&](const MailSelection::Rows &rows) {
        QSet<int> indices;
        for (const auto &row : rows) indices.insert(row.value("accountIndex").toInt(-1));
        QJsonArray targets;
        for (const auto entry : unifiedFolders) {
            const auto key = entry.toObject().value("key").toString();
            if (key != unifiedFolder && !indices.isEmpty() &&
                std::all_of(indices.cbegin(), indices.cend(), [&](int i) { return !localFolderKey(i, key).isEmpty(); }))
                targets.append(entry);
        }
        return targets;
    };
    auto unifiedSource = [&](int index) {
        const auto key = localFolderKey(index, unifiedFolder);
        if (key.isEmpty()) return folderSource(accountAt(index));
        return QJsonObject{{"folderKey",key}};
    };
    auto specialTargets = [&](const MailSelection::Rows &rows, bool archiveAction) {
        QMap<int, QString> targets;
        for (const auto &row : rows) {
            const int index = unifiedMode ? row.value("accountIndex").toInt(-1) : -1;
            if (targets.contains(index)) continue;
            const auto mailbox = unifiedMode ? inboxAccounts.at(index).toObject() : state;
            const auto key = MailSelection::specialDestination(mailbox.value("folders").toArray(), archiveAction);
            const auto source = unifiedMode ? unifiedSource(index) : accountSource();
            if (key.isEmpty() || source.value("folderKey") == key) return QMap<int, QString>{};
            targets.insert(index, key);
        }
        return targets;
    };
    auto hiddenUnified = [&](QListWidgetItem *item) {
        if (moves.isEmpty() && appliedMoves.isEmpty()) return filteredOut(item);
        const auto index = item->data(Qt::UserRole).toInt();
        return masked(accountAt(index), unifiedSource(index), item->data(MailSelection::StableKeyRole).toString()) ||
            filteredOut(item);
    };
    auto filterInbox = [&] {
        for (int i = 0; i < inboxRows->count(); ++i) {
            auto item = inboxRows->item(i);
            const bool hide = hiddenUnified(item);
            if (hide) item->setSelected(false);
            item->setHidden(hide);
        }
    };
    bool canCompose = false;
    auto updateCompose = [&] { compose->setEnabled(pages->currentWidget() == split && canCompose); };
    QObject::connect(pages, &QStackedWidget::currentChanged, compose, updateCompose);
    auto context = new QMenu(split);
    // A read may be waiting on IMAP. Sidebar changes can use a separate
    // cache-only view until the foreground core has consumed that reply.
    QJsonObject navigation;
    QProcess *pageJob = nullptr;
    // Live commands on the current page retain the sender session. A
    // cache bind or resume replaces it, even for the same account.
    auto editingLivePage = [&] {
        return boundEditor() && !unifiedMode && navigation.isEmpty() &&
            state.value("draftOwner") == sender->owner && !sender->owner.isEmpty() &&
            state.value("live").toBool() && !state.value("cached").toBool();
    };
    bool showingSnapshot = false;
    auto replaceable = [&] {
        return operation == "read" || operation == "renew" || operation == "replace-read" ||
            operation == "cache" || operation == "navigation-source" || operation == "folder" ||
            operation == "refresh" || operation == "older" || operation == "newer";
    };
    // Commands that require a live handle may outlast the visible page.
    // Coalesce repeated clicks and revalidate the target before dispatch.
    QMap<QAction *, std::function<void()>> requested;
    auto updateDraftEntry = [&] {
        const auto owner = state.value("draftOwner").toObject();
        const bool available = unifiedMode ? !inboxAccounts.isEmpty() : !owner.isEmpty();
        const auto sources = unifiedMode ? unifiedFolders : state.value("folders").toArray();
        bool providerFolder = false, inDrafts = false;
        for (int i = 0; i < sources.size(); ++i) {
            const auto folder = sources.at(i).toObject();
            if (folder.value(unifiedMode ? "key" : "unifiedFolder") != "drafts") continue;
            if (!unifiedMode && !settings->folderVisible(owner, folder)) continue;
            providerFolder = true;
            inDrafts = unifiedMode ? unifiedFolder == "drafts" : folder.value("id").toInt(i) == state.value("folder").toInt(-1);
            if (inDrafts) break;
        }
        localDrafts->setVisible(available);
        draftFallback->setVisible(available && !providerFolder);
        editDrafts->setVisible(available && inDrafts);
    };
    std::function<void()> afterComposeRefresh;
    auto deferUntilReady = [&](QAction *command, bool message = false) {
        const bool waitForEditor = command == refresh && editor.isVisible() && !editingLivePage();
        if (!busy && !waitForEditor) return false;
        const auto owner = state.value("draftOwner").toObject();
        const auto key = activeRow().value("key").toString();
        const auto scope = unifiedMode ? unifiedFolder : accountSource().value("folderKey").toString();
        auto &queued = waitForEditor ? afterComposeRefresh : requested[command];
        queued = [&, command, owner, key, scope, message, merged = unifiedMode] {
            if (merged != unifiedMode || !command->isVisible()) return;
            if (merged ? scope != unifiedFolder : owner != state.value("draftOwner") ||
                scope != accountSource().value("folderKey")) return;
            if (message && (!matchesCursor(owner, key) || !readerSelectionMatches())) return;
            command->trigger();
        };
        if (waitForEditor) notify(QObject::tr("Refresh queued until the draft closes."));
        return true;
    };
    QTimer ready;
    ready.setSingleShot(true);
    QObject::connect(&ready, &QTimer::timeout, &window, [&] {
        while (!busy && !requested.isEmpty() && core.state() == QProcess::Running) {
            if (requested.firstKey() == connectAccount &&
                (centeralImportActive || !navigation.isEmpty() || committing)) return;
            auto action = requested.take(requested.firstKey());
            action();
        }
    });
    MailHistoryQueue history;
    auto pending = [&](bool value) {
        // A cache-only snapshot never acquires or releases the foreground command.
        if (showingSnapshot) value = busy;
        if (value && !busy) localControls = MailSelection::captureLocalControls(operation == "renew" ? "refresh" : operation, state, mailboxEpoch);
        else if (!value) { localControls.reset(); refreshFlag.reset(); refreshFolder.reset(); }
        busy = value;
        history.setPaused(busy || closing || !moves.isEmpty());
        if (!busy) loading->hide();
        if (!value && !editor.isVisible() && !navigation.isEmpty() && resumeNavigation)
            QTimer::singleShot(0, &window, resumeNavigation);
        else if (!value && (!editor.isVisible() || editingLivePage()) && !syncingInbox && !previewKey.isEmpty() && resumePreview)
            QTimer::singleShot(0, &window, resumePreview);
        activity->setAutoFillBackground(value && background());
        if (!value && (!moves.isEmpty() || afterMoves || closing)) QTimer::singleShot(0, &window, drainMoves);
        if (!value && !editor.isVisible() && navigation.isEmpty() && moves.isEmpty() && !closing && afterComposeRefresh)
            requested[refresh] = std::exchange(afterComposeRefresh, {});
        if (!value && !requested.isEmpty()) ready.start(0);
        for (auto command : {exportCredentials, exportEncryptedCredentials})
            command->setEnabled(!value && state.value("live").toBool() && !accountAddress.isEmpty());
        // Network activity owns the command stream, never the local controls.
        canCompose = unifiedMode ? !inboxAccounts.isEmpty() : state.value("rows").isArray();
        updateCompose();
        updateDraftEntry();
        if (batchSelecting && !(unifiedMode ? inboxRows : list)->selectionModel()->hasSelection())
            batchSelecting = false;
        const auto selected = selectedMessages();
        const bool hasSelection = !selected.isEmpty();
        if (!hasSelection) batchSelecting = false;
        const bool merged = unifiedMode;
        const bool readerSelected = readerSelectionMatches();
        if (batchSelecting) selectionCount->setText(QObject::tr("%1 selected").arg(selected.size()));
        const auto targets = merged ? commonTargets(selected) : QJsonArray{};
        for (auto control : {star, seen}) control->setVisible(hasSelection);
        refile->setVisible(hasSelection && (merged ? !targets.isEmpty() : state.value("folders").toArray().size() > 1));
        const auto current = folderName(state.value("folders").toArray().at(state.value("folder").toInt(-1)).toObject());
        copyTo->setVisible(refile->isVisible());
        updatePrint(readerSelected, value);
        archive->setVisible(!specialTargets(selected, true).isEmpty());
        spam->setVisible(!specialTargets(selected, false).isEmpty());
        trash->setVisible(merged ? hasSelection && unifiedFolder != "trash" : hasSelection && !bins.contains(current) && state.value("trash").toBool());
        original->setVisible(readerSelected && state.value("original").toObject().contains("id"));
        files->setVisible(readerSelected && !state.value("files").toArray().isEmpty());
        updateFormat(readerSelected, value);
        if (plainMode) images->setVisible(false);
        const bool allStarred = MailSelection::allFlagged(selected, "star");
        star->setText(allStarred ? QObject::tr("Remove star") : QObject::tr("Star"));
        star->setChecked(allStarred);
        star->setIconText(allStarred ? QStringLiteral("★") : QStringLiteral("☆"));
        seen->setText(MailSelection::allFlagged(selected, "read") ? QObject::tr("Mark unread") : QObject::tr("Mark read"));
        editDraft->setVisible(readerSelected && editDrafts->isVisible() && original->isVisible());
        reply->setVisible(readerSelected && !editDraft->isVisible() && state.value("reply").toBool());
        replyAll->setVisible(readerSelected && !editDraft->isVisible() && !state.value("replyAllFields").toObject().isEmpty() &&
                            state.value("replyAllFields") != state.value("replyFields"));
        reply->setText(replyAll->isVisible() ? QObject::tr("Reply to sender") : QObject::tr("Reply"));
        forward->setVisible(readerSelected);
        updateForwardAttachment(readerSelected,value);
        older->setVisible(!unifiedMode && state.value("older").toBool());
        newer->setVisible(!unifiedMode && state.value("newer").toBool());
        more->setVisible(hasSelection);
        placeActions();
    };
    forwardRefresh = [&] { updateForwardAttachment(readerSelectionMatches(),busy); };
    formatRefresh = [&] { updateFormat(readerSelectionMatches(), busy); };
    printRefresh = [&] { updatePrint(readerSelectionMatches(), busy); };
    reader->onPrintReadinessChanged = printRefresh;
    // The open message is a navigation target. Checking avatars never changes
    // the current index, scroll position or the reader's account selection.
    auto endSelection = [&] {
        batchSelecting = false;
        auto view = unifiedMode ? inboxRows : list;
        const QSignalBlocker block(view);
        view->clearSelection();
    };
    for (auto view : {inboxRows, list}) {
        QObject::connect(view, &QListWidget::currentItemChanged, view, [&, view] {
            if ((view == inboxRows) != unifiedMode) return;
            details->closePanel();
            retireDepartedRead();
            pending(busy);
        });
        QObject::connect(view, &QListWidget::itemSelectionChanged, view, [&, view] {
            if ((view == inboxRows) != unifiedMode) return;
            if (view == list) retireDepartedRead();
            if (view->selectionGesture() || view->selectedItems().size() > 1)
                batchSelecting = true;
            if (batchSelecting && view->selectedItems().isEmpty()) endSelection();
            pending(busy);
        });
    }
    QObject::connect(filter, &QLineEdit::textChanged, [&] {
        if (unifiedMode) {
            filterInbox();
            if (batchSelecting) pending(busy);
            return;
        }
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
    auto snippet = [](const QJsonObject &row) {
        const auto text = row.value("preview").toString().simplified();
        return text == row.value("subject").toString().simplified() ? QString() : text;
    };
    auto showLoading = [&](const QJsonObject &row) {
        if (row.isEmpty()) return;
        loadingSubject->setText(row.value("subject").toString().simplified().left(256));
        loadingSender->setText(row.value("sender").toString().simplified().left(128));
        loadingPreview->setText(snippet(row).left(512));
        loading->show();
        placeActions();
    };
    auto labelMessage = [&](QListWidgetItem *item, const QLocale &locale, const QDate &today) {
        const auto mode = settings->dateMode();
        MailListPresentation::refresh(*item, settings->correspondentNames(), mode, true, locale, today);
        item->setData(MailListPresentation::SubjectRole, item->data(MailListPresentation::RawSubjectRole));
        const auto timestamp = item->data(MailListPresentation::TimestampRole);
        if (timestamp.isValid() && mode == MailListPresentation::DateMode::Contextual) {
            const auto time = QDateTime::fromMSecsSinceEpoch(timestamp.toLongLong());
            if (time.date() == today) item->setData(MailListPresentation::StampRole,
                MailDetails::shortTime(time.time(), locale));
        }
        if (item->listWidget() == inboxRows) {
            const auto suffix = "\n" + item->data(Qt::UserRole + 12).toString();
            item->setText(item->text() + suffix);
            item->setData(Qt::AccessibleTextRole, item->data(Qt::AccessibleTextRole).toString() + suffix);
            item->setToolTip(Qt::convertFromPlainText(item->text()));
        }
    };
    settings->onListChange = [&](bool relabel, bool relayout) {
        if (relabel) {
            const QSignalBlocker block(list);
            const QLocale locale;
            const auto today = QDate::currentDate();
            const auto labels = settings->accountLabels(inboxAccounts);
            for (int i = 0; i < labels.size() && i + 1 < accountNav->count(); ++i)
                accountNav->setItemText(i + 1, labels.at(i));
            for (int i = 0; i < inboxRows->count(); ++i) {
                auto item = inboxRows->item(i);
                item->setData(Qt::UserRole + 12, labels.value(item->data(Qt::UserRole).toInt()));
                labelMessage(item, locale, today);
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
        for (auto view : {static_cast<QAbstractItemView *>(list), static_cast<QAbstractItemView *>(inboxRows)}) {
            if (relayout) static_cast<MailRow *>(view->itemDelegate())->relayout();
            view->viewport()->update();
        }
        if (relabel && core.state() == QProcess::Running) pending(busy);
    };
    auto writeRequest = [&](const QJsonObject &request) {
        core.write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
    };
    // Backfill can finish after startup installed the cached page. Update only
    // missing text on the same owner, folder and stable message, never the reader.
    auto applyPreviews = [&](const QJsonObject &job, const QJsonObject &reply) {
        const auto owner = job.value("id").toObject();
        const auto folder = reply.value("previewFolder").toString();
        if (job.value("page") != 1 || owner.isEmpty() || folder.isEmpty()) return;
        int account = -1;
        if (unifiedMode) {
            for (int i = 0; i < inboxAccounts.size(); ++i)
                if (accountAt(i) == owner) { account = i; break; }
            if (account < 0 || unifiedSource(account).value("folderKey") != folder) return;
        } else if (state.value("draftOwner") != owner || accountSource().value("folderKey") != folder) return;
        QHash<QString, QJsonObject> patches;
        for (const auto &entry : reply.value("previewRows").toArray()) {
            const auto row = entry.toObject();
            const auto key = row.value("key").toString();
            if (key.startsWith("imap:") && !snippet(row).isEmpty()) patches.insert(key, row);
        }
        if (patches.isEmpty()) return;
        auto view = unifiedMode ? inboxRows : list;
        const auto anchor = MailSelection::captureScrollAnchor(*view);
        const int offset = view->verticalScrollBar()->value();
        const QSignalBlocker block(view);
        bool changed = false;
        const QLocale locale;
        const auto today = QDate::currentDate();
        for (int i = 0; i < view->count(); ++i) {
            auto item = static_cast<MailPageOrder::Item *>(view->item(i));
            if (unifiedMode && item->data(Qt::UserRole).toInt() != account) continue;
            const auto patch = patches.value(item->data(MailSelection::StableKeyRole).toString());
            if (patch.isEmpty() || !item->data(MailListPresentation::PreviewRole).toString().isEmpty()) continue;
            auto conflict = [&](const QString &key) {
                return patch.contains(key) && item->row.contains(key) && item->row.value(key) != patch.value(key);
            };
            const auto text = snippet(patch);
            if (conflict("mid") || conflict("size") ||
                (patch.contains("size") && item->row.contains("bytes") && patch.value("size") != item->row.value("bytes")) ||
                text == item->data(MailListPresentation::RawSubjectRole).toString()) continue;
            item->row["preview"] = text;
            item->setData(MailListPresentation::PreviewRole, text);
            labelMessage(item, locale, today);
            item->setHidden(unifiedMode ? hiddenUnified(item) : hidden(item));
            changed = true;
        }
        if (!changed) return;
        static_cast<QAbstractItemView *>(view)->doItemsLayout();
        MailSelection::restoreScrollAnchor(*view, anchor, offset);
    };
    QObject::connect(&history.delay, &QTimer::timeout, &window, [&] {
        if (core.state() != QProcess::Running) return;
        const auto job = history.take();
        if (!job.isEmpty()) writeRequest(job);
    });
    QTimer syncTimer;
    syncTimer.setSingleShot(true);
    QString queuedOwner, queuedLocal;
    quint64 queuedGeneration = 0;
    bool queuedCredentialEdit=false;
    QObject::connect(&syncTimer, &QTimer::timeout, &window, [&] {
        if (!queuedCredentialEdit || queuedGeneration != accountGeneration || core.state() != QProcess::Running ||
            queuedOwner != syncSettings.value(syncOwnerKey).toString() ||
            queuedLocal != syncSettings.value(syncLocalKey).toString() ||
            queuedLocal.isEmpty() || syncUncertain() || syncReviewNeeded) {
            return;
        }
        if (busy || QApplication::activeModalWidget()) {
            syncTimer.start(250);
            return;
        }
        queuedCredentialEdit=false;
        operation = "centeral-credential-publish";
        pending(true);
        writeRequest({{"action", operation}, {"automatic", true}, {"account", queuedOwner},
                      {"local", queuedLocal}, {"pendingUncertain", false}});
    });
    QTimer discoverAccounts;
    discoverAccounts.setSingleShot(true);
    int retryDelay = 2000;
    const bool reportStartup = qEnvironmentVariableIntValue("BETTERMAIL_STARTUP_REPORT") == 1;
    QObject::connect(&discoverAccounts, &QTimer::timeout, &window, [&] {
        if (closing || core.state() != QProcess::Running || centeralImportActive ||
            syncReviewNeeded || syncSettings.value(syncLocalKey).toString().isEmpty()) return;
        if (busy || !moves.isEmpty() || QApplication::activeModalWidget() || editor.isVisible() ||
            pages->currentWidget() == settings || reading) {
            discoverAccounts.start(1000);
            return;
        }
        syncingInbox = unifiedMode;
        operation = "centeral-credential-import";
        pending(true);
        writeRequest({{"action", operation}, {"automatic", true},
                      {"account", syncSettings.value(syncOwnerKey).toString()},
                      {"local", syncSettings.value(syncLocalKey).toString()},
                      {"pendingUncertain", syncUncertain()}});
    });
    auto resume = [&](QJsonObject request) {
        const auto owner = state.value("owner").toArray();
        if (state.value("liveConnection").toBool()) {
            writeRequest({{"action", "resume"}, {"liveConnection", true}, {"changes", request}});
            return;
        }
        if (owner.at(0).toString() == "maildir") {
            pending(false);
            notify(QObject::tr("Offline. Open Maildir to reconnect."));
            if (request.value("action") != "read") directory->trigger();
            return;
        }
        writeRequest({{"action", "resume"}, {"savedLogin", true}, {"changes", request}});
    };
    DraftStorageStartup draftStorage;
    struct BatchReceipt { QJsonObject page; QJsonArray keys; quint64 epoch; bool inlineStar; };
    std::optional<BatchReceipt> batchReceipt;
    // Leaving the mailbox or compact reader cancels an outstanding click.
    QObject::connect(pages, &QStackedWidget::currentChanged, [&] { refreshRead.reset(); refreshFlag.reset(); refreshFolder.reset(); });
    QObject::connect(back, &QAction::triggered, [&] { refreshRead.reset(); refreshFlag.reset(); refreshFolder.reset(); });
    std::optional<MailDetails::HeaderReceipt> headerReceipt, forwardReceipt, formatReceipt;
    QAction *awaitingOwner = nullptr;
    auto send = [&](QString command, QJsonValue id = QJsonValue(), QString path = QString(), QJsonArray batchKeys = {},
                    QListWidgetItem *inlineTarget = nullptr) {
        if (editor.isVisible() && command != "submit" &&
            !(command == "cache" && awaitingOwner == compose) &&
            !(navigation.isEmpty() && (command == "read" || command == "message-source")) &&
            !(editingLivePage() && (command == "refresh" || command == "batch" || command == "star" ||
                command == "seen" || command == "folder" || command == "newer" || command == "older"))) {
            notify(QObject::tr("Finish editing the draft before changing the mailbox."));
            return;
        }
        if (busy || core.state() != QProcess::Running ||
            (command == "submit" && (!boundEditor() || editor.attachmentsPending())) ||
            (command == "batch" && (batchKeys.isEmpty() || (!committing && batchKeys != MailSelection::keys(
                inlineTarget ? MailSelection::rowForItem(*list, state, inlineTarget) : MailSelection::rows(*list, state)))))) return;
        operation = command;
        refreshRead.reset();
        refreshFlag.reset();
        refreshFolder.reset();
        if (command == "batch") batchReceipt = BatchReceipt{state, batchKeys, mailboxEpoch, inlineTarget != nullptr};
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
                request["unifiedFolder"] = unifiedFolder;
                displayedVisibility = settings->hiddenFolders(inboxAccounts);
                request["hiddenFolders"] = displayedVisibility;
            }
            if (id.isObject()) request["changes"] = inboxKey.isEmpty()
                ? QJsonObject{{"inbox", true}} : folderSource(id.toObject());
        }
        if (command == "read") {
            const auto row = state.value("rows").toArray().at(id.toInt()).toObject();
            request["key"] = row.value("key");
            showLoading(row);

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
                          {"unifiedFolder", unifiedFolder},
                          {"hiddenFolders", settings->hiddenFolders(inboxAccounts)},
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
    enum class DraftMode { None, List, Locate, Copy, Open, AutoSave, SaveClose, ClearClose, Discard, BeforeSend, Sent };
    std::optional<MailDetails::HeaderReceipt> draftReader;
    quint64 draftEpoch = 0;
    DraftMode draftMode = DraftMode::None;
    quint64 autoSaveToken = 0;
    QAction finishDraft(&editor);
    QJsonObject draftRequestOwner, draftRequestReceipt;
    QJsonValue pendingSubmit;
    auto openEditor = [&](const QJsonObject &fields, const QJsonObject &receipt = QJsonObject{}) {
        if (editor.isVisible()) return focusEditor();
        if (busy || !navigation.isEmpty() || committing) {
            notify(QObject::tr("Mailbox is changing. Try composing again in a moment."));
            return;
        }
        sender = Sender{state.value("draftOwner").toObject(), state.value("signedIn").toString()};
        if (!editor.edit(fields, sender->owner, receipt)) {
            sender.reset();
            notify(QObject::tr("Composer attachment data is invalid"), 3500);
        }
    };
    auto beginDraft = [&](DraftMode mode, const QJsonObject &owner, const QJsonObject &receipt = QJsonObject{}) {
        if ((mode==DraftMode::AutoSave || mode==DraftMode::SaveClose || mode==DraftMode::BeforeSend) && editor.attachmentsPending()) return false;
        if (busy || owner.isEmpty() || core.state() != QProcess::Running) return false;
        if (editor.isVisible() ? (!boundEditor() || sender->owner != owner) : owner != state.value("draftOwner"))
            return false;
        if (mode == DraftMode::List) draftReader.reset();
        const auto command = mode == DraftMode::List || mode == DraftMode::Locate ? QString("draft-list") :
            mode == DraftMode::Copy ? QString("message-source") :
            mode == DraftMode::Open ? QString("draft-read") :
            mode == DraftMode::Discard || mode == DraftMode::ClearClose || mode == DraftMode::Sent ? QString("draft-delete") : QString("draft-save");
        QJsonObject request{{"action", command}, {"owner", owner}};
        if (mode == DraftMode::Copy) {
            request["path"] = "draft-copy";
            request["id"] = receipt.value("id");
            request["key"] = receipt.value("key");
            request["folderKey"] = receipt.value("folderKey");
        } else if (mode != DraftMode::Locate && !receipt.isEmpty()) {
            request["id"] = receipt.value("id");
            request["revision"] = receipt.value("revision");
        }
        if (mode == DraftMode::AutoSave || mode == DraftMode::SaveClose || mode == DraftMode::BeforeSend) {
            auto fields = editor.message();
            if (mode == DraftMode::BeforeSend) fields["uncertain"] = true;
            request["changes"] = fields;
            if (receipt.isEmpty()) request["createToken"] = editor.draftCreateToken();
        }
        draftMode = mode;
        draftEpoch = mailboxEpoch;
        draftRequestOwner = owner;
        draftRequestReceipt = receipt;
        batchReceipt.reset();
        headerReceipt.reset();
        forwardReceipt.reset();
        formatReceipt.reset();
        operation = command;
        pending(true);
        if (mode == DraftMode::AutoSave) autoSaveToken = editor.draftToken();
        else if (mode == DraftMode::SaveClose || mode == DraftMode::ClearClose || mode == DraftMode::BeforeSend || mode == DraftMode::Sent) editor.beginSaving();
        writeRequest(request);
        return true;
    };
    auto submitEditor = [&](const QJsonValue &login,quint64 token) {
        if (!editor.submissionAvailable(token)) return;
        if (editor.draftSaveUnconfirmed()) {
            editor.finishSaving(QObject::tr("Draft save unconfirmed. Save again or check Drafts before sending."));
            return;
        }
        if (!boundEditor() || busy || core.state() != QProcess::Running) {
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
    editor.autoSave = [&] {
        if (busy) return false;
        if (!beginDraft(DraftMode::AutoSave, editor.draftOwner(), editor.draftReceipt()))
            editor.showError(QObject::tr("Draft could not be saved for this account."));
        return true;
    };
    // Finish against the acknowledged revision, with the latest editor text.
    auto deferEditorAction = [&](bool sendAfterSave) {
        requested[&finishDraft] = [&, token = editor.draftToken(), sendAfterSave] {
            if (!editor.submissionAvailable(token)) return;
            if (sendAfterSave) editor.buttons.button(QDialogButtonBox::Save)->click();
            else editor.reject();
        };
    };
    editor.clearLocal = [&] {
        const auto receipt = editor.draftReceipt();
        if (receipt.isEmpty() && draftMode != DraftMode::AutoSave) return editor.done(QDialog::Rejected);
        if (busy && core.state() == QProcess::Running) return deferEditorAction(false);
        if (!boundEditor() || core.state() != QProcess::Running)
            return editor.confirmDiscard(QObject::tr("Draft account unavailable"));
        if (receipt.value("id").toString().isEmpty() || receipt.value("revision").toInteger() <= 0 ||
            !beginDraft(DraftMode::ClearClose, editor.draftOwner(), receipt))
            editor.finishSaving(QObject::tr("Local draft could not be removed"));
    };
    editor.saveLocal = [&] {
        if (busy && core.state() == QProcess::Running) return deferEditorAction(false);
        if (!boundEditor() || core.state() != QProcess::Running)
            return editor.confirmDiscard(QObject::tr("Draft account unavailable"));
        if (!beginDraft(DraftMode::SaveClose, editor.draftOwner(), editor.draftReceipt()))
            editor.finishSaving(QObject::tr("Local drafts unavailable for this account"));
    };
    const auto mailCache = QStandardPaths::writableLocation(QStandardPaths::CacheLocation);
    QJsonObject awaitingDraftOwner;
    auto startDraft = [&](QAction *command, int index = -1) {
        if (editor.isVisible()) return focusEditor();
        if (deferUntilReady(command)) return;
        const auto bound = state.value("draftOwner").toObject();
        auto owner = bound;
        if (unifiedMode && (bound.isEmpty() || command == localDrafts)) {
            if (inboxAccounts.isEmpty()) return;
            if (index < 0 && command == localDrafts) {
                const auto selected = selectedMessages();
                if (selected.size() == 1) index = selected.first().value("accountIndex").toInt(-1);
                if (index < 0 && !bound.isEmpty())
                    for (int i = 0; i < inboxAccounts.size(); ++i)
                        if (accountAt(i) == bound) index = i;
            }
            if (index < 0) index = 0;
            owner = accountAt(index);
            if (owner.isEmpty()) return;
        }
        if (!unifiedMode || owner == bound) {
            if (command == compose) openEditor({});
            else if (!beginDraft(DraftMode::List, bound)) notify(QObject::tr("Drafts unavailable"), 3500);
            return;
        }
        if (command == compose && !editor.edit({}, owner)) return;
        if (command == localDrafts) {
            // A cache bind retires the previous reader's attachment handles.
            leavePreview();
            inboxKey.clear();
            inboxRows->cancelPreview();
            if (reading) back->trigger();
            state = {};
            clearReader();
            awaitingDraftOwner = owner;
        }
        awaitingOwner = command;
        send("cache", owner, mailCache);
    };
    QObject::connect(localDrafts, &QAction::triggered, [&] { startDraft(localDrafts); });
    QString savePath;
    QJsonObject requestedFile;
    auto visibleReaderSelected = [&] {
        return MailDetails::readerVisible(*pages, *split, *reader) && readerSelectionMatches();
    };
    auto currentDraftReader = [&] {
        return draftReader && MailDetails::admitsHeaders(*draftReader,state,mailboxEpoch,
            details->viewEpoch(),visibleReaderSelected()) && !editor.isVisible();
    };
    QObject::connect(editDraft, &QAction::triggered, [&] {
        if (deferUntilReady(editDraft, true) || !editDraft->isVisible()) return;
        const auto id = state.value("original").toObject().value("id");
        draftReader = MailDetails::HeaderReceipt{id,state,mailboxEpoch,details->viewEpoch()};
        const auto folder = accountSource().value("folderKey").toString();
        const auto key = activeRow().value("key").toString();
        if (!currentDraftReader() || folder.isEmpty() || key.isEmpty()) return;
        beginDraft(DraftMode::Locate, state.value("draftOwner").toObject(),
            {{"id",id},{"key",key},{"folderKey",folder}});
    });
    details->onCompose = [&](const QString &address) {
        if (visibleReaderSelected() && !address.isEmpty())
            openEditor({{"to", address}}); // Explicit prefill only; never submit mail.
    };
    QObject::connect(forwardAttachment, &QAction::triggered, [&] {
        if (deferUntilReady(forwardAttachment, true)) return;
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
        if (deferUntilReady(format, true)) return;
        if (busy || core.state() != QProcess::Running || !visibleReaderSelected() || state.value("rich").toString().isEmpty()) return;
        const auto id = state.value("original").toObject().value("id");
        const MailDetails::HeaderReceipt receipt{id, state, mailboxEpoch, details->viewEpoch()};
        if (!MailDetails::admitsHeaders(receipt, state, mailboxEpoch, details->viewEpoch(), visibleReaderSelected())) return;
        if (plainMode) {
            plainMode = false;
            reader->display(state);
            readerMatchesState = true;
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
        if (deferUntilReady(original, true)) return;
        const auto origin = captureAttachmentView();
        savePart(origin.page.value("original").toObject(), true, origin);
    });
    QObject::connect(files, &QAction::triggered, [&] {
        if (deferUntilReady(files, true)) return;
        if (busy || !visibleReaderSelected() || core.state() != QProcess::Running) return;
        const auto origin = captureAttachmentView();
        const auto parts = origin.page.value("files").toArray();
        if (parts.isEmpty()) return;
        MailAttachments::show(details->openPanel("messageAttachments"), parts, [&, origin, parts](MailAttachments::Selection selected) {
            details->closePanel();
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
                    notify(QObject::tr("Could not create a private temporary file."), 3500);
                    return;
                }
                QQueue<AttachmentRequest> requests;
                requests.enqueue({part, openedAttachments->path(), AttachmentMode::Open});
                startAttachments(std::move(requests), origin);
            }
        });
    });
    QObject::connect(print, &QAction::triggered, [&] {
        if (!visibleReaderSelected()) return;
        const auto document = reader->capturePrint();
        if (!document) {
            notify(QObject::tr("Message is still rendering. Try printing again shortly."), 3500);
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
            !visibleReaderSelected() || !reader->admitsPrint(*document)) {
            notify(QObject::tr("Message or selection changed. Review it and print again."), 5000);
            return;
        }
        reader->print(&printer);
    });
    auto restoreMove = [&](const Move &move) {
        if (!move.removes()) return;
        auto view = unifiedMode ? inboxRows : list;
        const QSignalBlocker block(view);
        if (unifiedMode) filterInbox();
        else for (int i = 0; i < list->count(); ++i) list->item(i)->setHidden(hidden(list->item(i)));
        if (move.epoch == mailboxEpoch && move.reading && !reading &&
            move.masks(state.value("draftOwner").toObject(), accountSource(), activeRow().value("key").toString())) {
            for (int i = 0; i < view->count(); ++i) {
                auto item = view->item(i);
                if (item->isHidden() || item->data(MailSelection::StableKeyRole).toString() != activeRow().value("key")) continue;
                if (unifiedMode && accountAt(item->data(Qt::UserRole).toInt()) != move.owner) continue;
                view->setCurrentItem(item, QItemSelectionModel::NoUpdate);
                details->bind(state, accountAddress);
                reader->display(state);
                readerMatchesState = true;
                reading = true;
                break;
            }
        }
        adjust();
    };
    drainMoves = [&] {
        if (busy || committing || (!moves.isEmpty() && moves.head().group == undoGroup && undoTime.isActive())) return;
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
        if (editor.isVisible() && (!editingLivePage() || move.owner != sender->owner || move.epoch != mailboxEpoch)) {
            notify(QObject::tr("Mailbox changes queued until the draft closes."));
            return;
        }
        if (!editor.isVisible() && !move.owner.isEmpty() && move.owner.value("host") != "maildir" && core.state() == QProcess::Running) {
            committing = true;
            operation = "batch-source";
            pending(true);
            writeRequest({{"action","cache"},{"id",move.owner},{"path",mailCache},{"changes",move.source}});
            return;
        }
        const bool trashMove = move.action == "trash";
        const auto target = MailSelection::uniqueFolderId(state.value("folders").toArray(), move.destination);
        QSet<QString> current;
        for (const auto row : state.value("rows").toArray()) current.insert(row.toObject().value("key").toString());
        const bool valid = move.epoch == mailboxEpoch &&
            (trashMove ? state.value("trash").toBool() : move.destination.isEmpty() ||
                (target && *target != state.value("folder").toInteger())) &&
            std::all_of(move.keys.cbegin(), move.keys.cend(), [&](const auto key) { return current.contains(key.toString()); });
        if (!valid || core.state() != QProcess::Running) {
            closing = false;
            afterMoves.reset();
            restoreMove(moves.dequeue());
            pending(false);
            notify(QObject::tr("Move canceled. Mailbox changed."), 4000);
            return;
        }
        if (state.value("cached").toBool() && state.value("owner").toArray().at(0).toString() == "maildir") {
            closing = false;
            afterMoves.reset();
            restoreMove(moves.dequeue());
            pending(false);
            notify(QObject::tr("Open Maildir to reconnect."), 4000);
            return;
        }
        committing = true;
        send("batch", target ? QJsonValue(*target) : QJsonValue(), move.action, move.keys);
    };
    auto commitNow = [&] {
        undoTime.stop();
        undoSlot->setVisible(false);
        updateStatus();
        drainMoves();
    };
    window.deferClose = [&] {
        if (editor.isVisible()) {
            focusEditor();
            return true;
        }
        if (moves.isEmpty()) return false;
        closing = true;
        commitNow();
        return true;
    };
    app.deferQuit = window.deferClose;
    QObject::connect(&undoTime, &QTimer::timeout, &window, commitNow);
    QObject::connect(dismiss, &QToolButton::clicked, &window, commitNow);
    QObject::connect(undo, &QPushButton::clicked, &window, [&] {
        if (!undoTime.isActive() || moves.isEmpty()) return;
        undoTime.stop();
        undoSlot->setVisible(false);
        updateStatus();
        for (int i = moves.size() - 1; i >= 0; --i)
            if (moves.at(i).group == undoGroup) restoreMove(moves.takeAt(i));
        pending(busy);
    });
    auto localMail = [&] {
        return !unifiedMode && (state.value("draftOwner").toObject().value("host") == "maildir" ||
            state.value("owner").toArray().at(0) == "maildir");
    };
    auto queueChange = [&](const MailSelection::Rows &rows, QString action, QString target = {},
                           const QMap<int, QString> &special = {}) {
        if (closing || rows.isEmpty() || core.state() != QProcess::Running) return false;
        QMap<int, QJsonArray> groups;
        for (const auto &row : rows) {
            const int index = unifiedMode ? row.value("accountIndex").toInt(-1) : -1;
            const auto key = row.value("key").toString();
            if (key.isEmpty() || groups[index].contains(key)) return false;
            groups[index].append(key);
        }
        QQueue<Move> jobs;
        ++moveGroup;
        for (auto group = groups.cbegin(); group != groups.cend(); ++group) {
            const auto owner = unifiedMode ? accountAt(group.key()) : state.value("draftOwner").toObject();
            const auto source = unifiedMode ? unifiedSource(group.key()) : accountSource();
            const auto dest = !special.isEmpty() ? special.value(group.key()) :
                unifiedMode && !target.isEmpty() ? localFolderKey(group.key(), target) : target;
            if ((!localMail() && owner.isEmpty()) ||
                (!localMail() && !source.value("inbox").toBool() && source.value("folderKey").toString().isEmpty()) ||
                ((!target.isEmpty() || !special.isEmpty()) && (dest.isEmpty() || source.value("folderKey") == dest))) return false;
            for (auto key : group.value()) if (masked(owner, source, key.toString())) return false;
            jobs.enqueue({owner, source, group.value(), action, dest, moveGroup, mailboxEpoch, reading});
        }
        for (const auto &job : jobs) moves.enqueue(job);
        if (!jobs.head().removes()) drainMoves();
        return true;
    };
    auto transferMessage = [&](QAction *command, const QJsonObject &target) {
        auto view = unifiedMode ? inboxRows : list;
        const auto selected = selectedMessages();
        if (!command->isEnabled() || selected.isEmpty()) return;
        const bool toTrash = command == trash, copy = command == copyTo;
        const auto key = target.value("key").toString();
        QMap<int, QString> special;
        if (command == archive || command == spam) special = specialTargets(selected, command == archive);
        if (!toTrash && key.isEmpty() && special.isEmpty()) return;
        if (!queueChange(selected, copy ? "copy" : toTrash ? "trash" : "move", key, special) || copy) return;
        undoGroup = moveGroup;
        afterMoves.reset();
        refreshRead.reset();
        refreshFlag.reset();
        refreshFolder.reset();
        const QSignalBlocker block(view);
        const int cursor = view->currentRow();
        for (int i = 0; i < view->count(); ++i) {
            auto item = view->item(i);
            if (unifiedMode ? hiddenUnified(item) : hidden(item)) {
                item->setSelected(false);
                item->setHidden(true);
            }
        }

        // The visible body may be a cache preview while the foreground core
        // still owns a different account. Never compare UIDs across owners.
        const bool previewRemoved = !previewKey.isEmpty() &&
            masked(previewOwner, unifiedMode ? folderSource(previewOwner) : accountSource(), previewKey);
        if (previewRemoved || (previewKey.isEmpty() && removed(activeRow().value("key")))) {
            leavePreview();
            reading = false;
            clearReader();
        }
        if (batchSelecting) endSelection();
        if (cursor >= 0 && view->item(cursor)->isHidden()) {
            int next = cursor + 1;
            while (next < view->count() && view->item(next)->isHidden()) ++next;
            if (next == view->count()) {
                next = cursor - 1;
                while (next >= 0 && view->item(next)->isHidden()) --next;
            }
            // These list changes are signal-blocked. Open the successor on the next
            // event turn so a second Delete or a folder switch can supersede it.
            view->cancelPreview();
            view->setCurrentRow(next, QItemSelectionModel::NoUpdate);
            if (next >= 0) {
                view->scrollToItem(view->currentItem());
                view->schedulePreview(0);
            }
        }
        adjust();
        notice->setText(toTrash ? QObject::tr("Moving %1 to Trash").arg(selected.size()) :
            QObject::tr("Moving %1 messages").arg(selected.size()));
        undoSlot->setVisible(true);
        updateStatus();
        undoTime.start(5000);
        pending(busy);
        drainMoves();
    };
    auto archiveMessages = [&](bool fromReader) {
        if (fromReader && !batchSelecting && !readerSelectionMatches()) return;
        pending(busy);
        if (!archive->isEnabled() || !archive->isVisible()) {
            if (!selectedMessages().isEmpty()) notify(QObject::tr("Archive unavailable for this selection."));
            return;
        }
        transferMessage(archive, {});
    };
    QObject::connect(archive, &QAction::triggered, [&] { archiveMessages(reading); });
    QObject::connect(spam, &QAction::triggered, [&] { transferMessage(spam, {}); });
    QObject::connect(trash, &QAction::triggered, [&] {
        // A cursor move may still be waiting for its preview. The reader's
        // trash icon must never remove a different message during that delay.
        if (reading && !batchSelecting && !readerSelectionMatches()) return;
        transferMessage(trash, {});
    });
    for (auto command : {refile, copyTo}) {
        auto menu = new QMenu(messageBar);
        command->setMenu(menu);
        for (auto tools : {messageBar, selectionBar}) {
            if (auto button = qobject_cast<QToolButton *>(tools->widgetForAction(command)))
                button->setPopupMode(QToolButton::InstantPopup);
        }
        QObject::connect(command, &QAction::triggered, menu, [&, command, menu] {
            auto tools = batchSelecting ? selectionBar : messageBar;
            menu->popup(tools->mapToGlobal(tools->actionGeometry(command).bottomLeft()));
        });
        QObject::connect(menu, &QMenu::aboutToShow, menu, [&, menu, command] {
            menu->clear();
            if (reading && !batchSelecting && !readerSelectionMatches()) return;
            const auto selection = selectedMessages();
            const bool merged = unifiedMode;
            const auto targets = merged ? commonTargets(selection) : state.value("folders").toArray();
            for (const auto entry : targets) {
                const auto folder = entry.toObject();
                auto name = folder.value("name").toString();
                if (name.isEmpty() || (!merged && (folder.value("id") == state.value("folder") ||
                    !MailSelection::uniqueFolderId(targets, folder.value("key").toString())))) continue;
                const auto icon = smallthingz::bettermail::folderIcon(name, menu->palette());
                auto option = menu->addAction(icon, name.replace("&", "&&"));
                QObject::connect(option, &QAction::triggered, menu, [&, command, folder, selection, epoch = mailboxEpoch] {
                    if (reading && !batchSelecting && !readerSelectionMatches()) return;
                    if (epoch == mailboxEpoch && selection == selectedMessages()) transferMessage(command, folder);
                });
            }
        });
    }
    auto flagSelected = [&](bool markStarred) {
        const auto selected = selectedMessages();
        if (!localMail()) {
            const bool enabled = !MailSelection::allFlagged(selected, markStarred ? "star" : "read");
            queueChange(selected, markStarred ? (enabled ? "star" : "unstar") : (enabled ? "read" : "unread"));
            return;
        }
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
        if (readerSelectionMatches()) openEditor(state.value("replyFields").toObject());
    });
    QObject::connect(replyAll, &QAction::triggered, [&] {
        if (readerSelectionMatches()) openEditor(state.value("replyAllFields").toObject());
    });
    QObject::connect(forward, &QAction::triggered, [&] {
        if (!readerSelectionMatches()) return;
        if (reader->document()->isEmpty()) {
            notify(QObject::tr("Wait for the message to load."), 2000);
            return;
        }
        auto subject = activeRow().value("subject").toString();
        if (!subject.startsWith("Fwd:", Qt::CaseInsensitive)) subject.prepend("Fwd: ");
        auto text = reader->toPlainText();
        text.remove(QChar::ObjectReplacementCharacter);
        openEditor({{"subject", subject}, {"body", QObject::tr("\n\n---------- Forwarded message ----------\n") + text}});
    });
    QObject::connect(&editor.buttons, &QDialogButtonBox::accepted, [&] {
        if (draftMode == DraftMode::AutoSave) return deferEditorAction(true);
        if (busy) {
            editor.finishSaving(QObject::tr("Mailbox busy. Try sending again in a moment."));
            return;
        }
        const auto token=editor.draftToken();
        if (!editor.submissionAvailable(token)) return;
        if (editor.draftSaveUnconfirmed()) {
            editor.finishSaving(QObject::tr("Draft save unconfirmed. Save again or check Drafts before sending."));
            return;
        }
        if (!editor.confirmSubject() || !editor.submissionAvailable(token)) return;
        if (editor.deliveryUncertain() && QMessageBox::question(&editor, QObject::tr("Send another copy?"),
            QObject::tr("The previous attempt may have succeeded. Check Sent before trying again."),
            QMessageBox::Yes | QMessageBox::Cancel, QMessageBox::Cancel) != QMessageBox::Yes) return;
        if (!editor.submissionAvailable(token)) return;
        if (!boundEditor()) return editor.showError(QObject::tr("Draft account is unavailable."));
        const auto address = sender->address;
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
        if (editor.isVisible()) return focusEditor();
        if (deferUntilReady(directory)) return;
        auto path = QFileDialog::getExistingDirectory(&window, QObject::tr("Open Maildir"));
        if (!path.isEmpty()) send("maildir", {}, path);
    });
    QObject::connect(reviewMySync, &QAction::triggered, [&] {
        if (editor.isVisible() || busy || core.state() != QProcess::Running) return;
        operation = "centeral-discover";
        pending(true);
        writeRequest({{"action", operation}});
    });
    QObject::connect(importCredentials, &QAction::triggered, [&] {
        if (editor.isVisible()) return focusEditor();
        if (busy || core.state() != QProcess::Running) return;
        const auto path = QFileDialog::getOpenFileName(&window, QObject::tr("Restore backup"), {},
            QObject::tr("MyMail backups (*.json *.bmcr);;All files (*)"));
        if (path.isEmpty()) return;
        QFile file(path);
        constexpr int limit = 256 * 1024, overhead = 49;
        const auto data = file.open(QIODevice::ReadOnly) ? file.read(limit + overhead + 1) : QByteArray();
        const bool encrypted = data.startsWith("BMCR1");
        if (data.isEmpty() || data.size() > limit + (encrypted ? overhead : 0) || file.error() != QFile::NoError) {
            notify(QObject::tr("Could not read credential file"), 5000);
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
            encrypted ? QStringLiteral("mymail-credentials.bmcr") : QStringLiteral("mymail-credentials.json"));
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
    QPointer<QWidget> attemptFocus;
    QObject::connect(connectAccount, &QAction::triggered, [&] {
        if (auto current = settings->currentAccountForm()) {
            current->findChild<QLineEdit *>("accountEmail")->setFocus();
            return;
        }
        setupFromSettings = pages->currentWidget() == settings;
        if (!setupFromSettings) preferences->trigger();
        auto panel = new AccountForm;
        QObject::connect(panel->buttons, &QDialogButtonBox::rejected, settings->back, &QPushButton::click);
        QObject::connect(panel->buttons, &QDialogButtonBox::accepted, panel, [&, panel] {
            if (!panel->isVisible() || !panel->submit->isEnabled()) return;
            if (editor.isVisible()) {
                panel->report(QObject::tr("Close the draft before connecting another account."));
                return focusEditor();
            }
            if (core.state() == QProcess::NotRunning)
                return panel->report(QObject::tr("Mailbox service unavailable. Try again after it restarts."));
            if (busy || centeralImportActive || !navigation.isEmpty() || committing) {
                // The visible form owns its inputs. Editing or closing it cancels the request.
                panel->queued = true;
                panel->report(QObject::tr("Waiting for the mailbox. Edit or cancel to stop."));
                requested[connectAccount] = [form = QPointer<AccountForm>(panel)] {
                    if (form && form->isVisible() && form->queued) form->submit->click();
                };
                return;
            }
            accountAttempt = panel;
            panel->queued = false;
            remember = true;
            const auto email = panel->user->text().trimmed();
            if (panel->manual()) {
                pendingAddress = email;
                send("connect", QJsonObject{{"host", panel->host->text().trimmed().toLower()}, {"user", email},
                                            {"password", panel->password->text()}});
                panel->password->clear();
            } else send("oauth", QJsonObject{{"provider", panel->provider->currentData().toString()}, {"user", email}});
            const bool focused = panel->isAncestorOf(app.focusWidget());
            panel->setConnecting(true);
            attemptFocus = focused ? app.focusWidget() : nullptr;
        });
        settings->showAccountForm(panel);
        panel->user->setFocus();
        QTimer::singleShot(0, panel, [panel, focus = QPointer<QWidget>(app.focusWidget())] {
            if (!panel->isVisible() || !panel->isEnabled() ||
                (QApplication::focusWidget() && QApplication::focusWidget() != focus)) return;
            if (!panel->window()->isActiveWindow()) panel->window()->activateWindow();
            panel->user->setFocus();
        });
    });
    std::function<void(QJsonObject)> receive;
    auto matchesNavigation = [&](const QJsonObject &page) {
        if (!page.value("rows").isArray()) return false;
        if (navigation.value("startup").toBool())
            return page.value("unified").toBool() && page.value("unifiedFolder") == navigation.value("unifiedFolder");
        const auto owner = navigation.value("id").toObject();
        if (owner.isEmpty() || (page.contains("draftOwner") && page.value("draftOwner") != owner)) return false;
        if (page.contains("owner") || !page.contains("draftOwner")) {
            if (page.value("owner") != QJsonArray{owner.value("host"), owner.value("user")}) return false;
        }
        const auto folder = page.value("folders").toArray().at(page.value("folder").toInt(-1)).toObject();
        const auto source = navigation.value("changes").toObject();
        return source.value("inbox").toBool()
            ? folder.value("unifiedFolder") == "inbox" || folder.value("name").toString().compare("inbox", Qt::CaseInsensitive) == 0
            : folder.value("key") == source.value("folderKey");
    };
    auto navigateCached = [&](QJsonObject owner, QString key) {
        if (noticeTime.isActive()) clearNotice();
        const bool inFlight = busy;
        cancelPreview(pageJob);
        stopPreview();
        ++mailboxEpoch;
        offlineRead = {};
        refreshRead.reset();
        refreshFlag.reset();
        refreshFolder.reset();
        previewOwner = {};
        previewKey.clear();
        inboxKey.clear();
        reading = batchSelecting = false;
        if (inFlight && replaceable() && (!editor.isVisible() || !awaitingOwner)) {
            // Drain only disposable replies. An in-flight move or draft still
            // owns its acknowledgement even after changing accounts.
            operation = "retired-read";
            refreshTargets.clear();
            refreshAccount = -1;
            syncingInbox = false;
            awaitingOwner = nullptr;
        }
        navigation = {{"action","cache"}, {"path",mailCache}};
        QJsonObject local;
        fetchMissingFolders = owner.isEmpty();
        if (owner.isEmpty()) {
            accountNav->setCurrentIndex(0);
            unifiedFolder = key;
            displayedVisibility = settings->hiddenFolders(inboxAccounts);
            navigation["startup"] = true;
            navigation["unifiedFolder"] = key;
            navigation["cachedInboxes"] = cachedInboxes();
            navigation["hiddenFolders"] = displayedVisibility;
            QJsonArray owners;
            for (const auto entry : inboxAccounts) {
                auto account = entry.toObject().value("owner").toObject();
                const auto host = account.value("host").toString().trimmed().toLower();
                const auto user = account.value("user").toString().trimmed();
                const auto digest = QCryptographicHash::hash(host.toUtf8() + '\0' + user.toUtf8(), QCryptographicHash::Sha256);
                account["hiddenFolders"] = displayedVisibility.value("folders." + QString::fromLatin1(digest.toBase64()));
                owners.append(account);
            }
            local = {{"action","unified"}, {"id",owners}, {"path",mailCache}, {"unifiedFolder",key}};
        } else {
            navigation["id"] = owner;
            navigation["changes"] = key.isEmpty() ? QJsonObject{{"inbox",true}} : QJsonObject{{"folderKey",key}};
            local = navigation;
        }
        // Retire handles from the previous owner immediately. The selected
        // folder remains usable even if the old server has stopped responding.
        // Preserve the folder keys while loading. A second click must resolve
        // against the new owner, even before its cache process starts.
        const bool switching = unifiedMode != owner.isEmpty() ||
            (!owner.isEmpty() && state.value("draftOwner") != owner);
        auto sources = owner.isEmpty() ? unifiedFolders : state.value("folders").toArray();
        if (switching && !owner.isEmpty()) {
            sources = {};
            for (int i = 0; i < inboxAccounts.size(); ++i) {
                if (accountAt(i) != owner) continue;
                accountNav->setCurrentIndex(i + 1);
                sources = inboxAccounts.at(i).toObject().value("folders").toArray();
                break;
            }
        }
        unifiedMode = owner.isEmpty();
        if (switching) folders->clear();
        state = {{"rows",QJsonArray{}}, {"folders",sources}};
        if (!unifiedMode) state["draftOwner"] = owner;
        for (int i = 0; i < sources.size(); ++i) {
            const auto folder = sources.at(i).toObject();
            const auto name = folder.value("name").toString();
            if (switching) {
                folders->addItem(smallthingz::bettermail::folderIcon(name, app.palette()), name, i);
                folders->setItemData(i, Qt::convertFromPlainText(name), Qt::ToolTipRole);
                rail->setRowHidden(i, !unifiedMode && !settings->folderVisible(owner, folder));
            }
            if (key.isEmpty() ? name.compare("inbox", Qt::CaseInsensitive) == 0 : folder.value("key") == key) {
                state["folder"] = i;
                folders->setCurrentIndex(i);
                rail->setCurrentIndex(folders->model()->index(i, 0));
            }
        }
        list->clear();
        inboxRows->clear();
        clearReader();
        filter->clear();
        adjust();
        if (!inFlight && !editor.isVisible()) {
            operation = "cache";
            pending(true);
            writeRequest(navigation);
            return;
        }
        pending(inFlight);
        auto job = pageJob = new QProcess(&window);
        auto finishPage = [&, job, owner](QString failure) {
            job->deleteLater();
            if (pageJob != job) return;
            pageJob = nullptr;
            auto result = failure.isEmpty()
                ? MailCoreProcess::decode(job->readAllStandardOutput(), failure) : QJsonObject{};
            if (failure.isEmpty()) failure = result.value("error").toString();
            if (!failure.isEmpty()) {
                notify(QObject::tr("Open cached folder: %1").arg(failure), 5000);
                return;
            }
            if (!matchesNavigation(result)) {
                notify(QObject::tr("Cached reply does not match the selected folder."), 3000);
                return;
            }
            if (!owner.isEmpty()) result["draftOwner"] = owner;
            receive(result);
        };
        QObject::connect(job, &QProcess::finished, job, [job, finishPage](int code, QProcess::ExitStatus status) {
            finishPage(MailCoreProcess::exitFailure(*job, code, status));
        });
        QObject::connect(job, &QProcess::errorOccurred, job, [job, finishPage](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) finishPage(job->errorString());
        });
        MailCoreProcess::start(*job);
        job->write(QJsonDocument(local).toJson(QJsonDocument::Compact) + '\n');
        job->closeWriteChannel();
    };
    auto showUnified = [&] { send("cache", QJsonValue(QJsonValue::Null), mailCache); };
    auto openInbox = [&](int index) {
        if (index >= 0 && index < inboxAccounts.size())
            send("cache", inboxAccounts.at(index).toObject().value("owner"), mailCache);
    };
    // A separate core with CacheLocation only cannot load logins or draft data.
    // Its attachment handles and mailbox state never enter the command path.
    auto readCached = [&](QJsonObject owner, QString key, QJsonObject source) {
        if (key.isEmpty() || owner.isEmpty()) return;
        auto job = previewJob = new QProcess(&window);
        auto write = [job](QJsonObject request) {
            job->write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
        };
        QObject::connect(job, &QProcess::readyReadStandardOutput, job, [&, job, owner, key, source, write, id = -1]() mutable {
            if (previewJob != job || !job->canReadLine()) return;
            const auto view = QJsonDocument::fromJson(job->readLine()).object();
            const auto rows = view.value("rows").toArray();
            const auto folder = view.value("folders").toArray().at(view.value("folder").toInt(-1)).toObject();
            const bool exact = source.contains("folderKey") ? folder.value("key") == source.value("folderKey") :
                source.value("inbox").toBool() && (folder.value("unifiedFolder") == "inbox" ||
                    folder.value("name").toString().compare("inbox", Qt::CaseInsensitive) == 0);
            if (exact && view.value("cached").toBool() &&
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
                    if (!matchesCursor(owner, key) || previewOwner != owner || previewKey != key) return;
                    loading->hide();
                    details->bind(view, owner.value("user").toString());
                    readerMatchesState = false;
                    reader->display(view);
                    reading = true;
                    adjust();
                    return;
                }
            }
            job->closeWriteChannel();
            // The foreground read can still fetch a missing body.
        });
        auto retirePreview = [&, job] {
            if (previewJob == job) previewJob = nullptr;
            job->deleteLater();
        };
        QObject::connect(job, &QProcess::finished, job, retirePreview);
        QObject::connect(job, &QProcess::errorOccurred, job, [retirePreview](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) retirePreview();
        });
        MailCoreProcess::start(*job);
        write({{"action","cache"}, {"id",owner}, {"path",mailCache}, {"changes",source}});
    };
    auto navigateAccount = [&](int row) {
        if (row < 0 || row > inboxAccounts.size()) return;
        if (row == 0) return navigateCached({}, "inbox");
        navigateCached(accountAt(row - 1), {});
    };
    QObject::connect(accountNav, &QComboBox::activated, navigateAccount);
    auto replaceRead = [&](QJsonObject owner, QString key, QJsonObject source) {
        if (key.isEmpty() || owner.isEmpty() || source.isEmpty()) return;
        stopPreview();
        previewOwner = owner;
        previewKey = key;
        if ((!editor.isVisible() || editingLivePage()) && navigation.isEmpty() && (operation == "read" || operation == "renew" ||
                (operation == "cache" && !inboxKey.isEmpty()))) {
            operation = "replace-read";
            inboxKey.clear();
            offlineRead = {};
        }
        // Never show a previous row's body underneath the new selection.
        clearReader();
        pending(busy);
        // Maildir has no remote cache. The foreground worker will read the latest cursor.
        if (!localMail()) readCached(owner, key, source);
    };
    auto openUnifiedMessage = [&](QListWidgetItem *item) {
        if (!item || item->isHidden() || !unifiedMode || inboxRows->selectionGesture()) return;
        const auto key = item->data(MailSelection::StableKeyRole).toString();
        if (busy || editor.isVisible()) {
            const auto owner = accountAt(item->data(Qt::UserRole).toInt());
            replaceRead(owner, key, folderSource(owner));
            if (busy) showLoading(static_cast<MailPageOrder::Item *>(item)->row);
            return;
        }
        inboxKey = key;
        openInbox(item->data(Qt::UserRole).toInt());
        if (busy) showLoading(static_cast<MailPageOrder::Item *>(item)->row);
    };
    QObject::connect(inboxRows, &QListWidget::itemClicked, openUnifiedMessage);
    QObject::connect(inboxRows, &QListWidget::itemActivated, openUnifiedMessage);
    // Maildir writes share the foreground worker. Keep one intent per key,
    // resolving the item again after any read or refresh has reordered rows.
    QMap<QString, bool> localStars;
    std::optional<MailSelection::LocalControlScope> starScope;
    auto sameStarScope = [&] {
        return localMail() && MailSelection::localControlsAvailable(true, starScope, "star", state, mailboxEpoch);
    };
    std::function<void()> applyLocalStars = [&] {
        if (!sameStarScope()) return localStars.clear();
        while (!localStars.isEmpty()) {
            const auto key = localStars.firstKey();
            const auto desired = localStars.take(key);
            const auto matches = list->model()->match(list->model()->index(0, 0), MailSelection::StableKeyRole,
                                                       key, 2, Qt::MatchExactly);
            if (matches.size() != 1) continue;
            auto item = list->item(matches.first().row());
            const auto rows = MailSelection::rowForItem(*list, state, item);
            if (rows.isEmpty() || rows.first().value("star").toBool() == desired) continue;
            if (!localStars.isEmpty()) requested[star] = applyLocalStars;
            return send("batch", {}, desired ? "star" : "unstar", {key}, item);
        }
    };
    toggleAccountStar = [&](QListWidgetItem *item) {
        if (!item || item->isHidden() || unifiedMode) return;
        const auto rows = MailSelection::rowForItem(*list, state, item);
        if (rows.isEmpty()) return;
        const bool starred = rows.first().value("star").toBool();
        if (!localMail()) {
            queueChange(rows, starred ? "unstar" : "star");
            return;
        }
        if (!requested.contains(star) || !sameStarScope()) {
            localStars.clear();
            starScope = MailSelection::captureLocalControls("star", state, mailboxEpoch);
        }
        const auto key = rows.first().value("key").toString();
        const bool inFlight = batchReceipt && batchReceipt->inlineStar && batchReceipt->keys.contains(key);
        if (!localStars.remove(key)) localStars.insert(key, inFlight ? starred : !starred);
        if (busy) requested[star] = applyLocalStars;
        else applyLocalStars();
    };
    toggleUnifiedStar = [&](QListWidgetItem *item) {
        if (unifiedMode && item && !item->isHidden())
            queueChange({unifiedRow(item)}, item->data(MailListPresentation::StarRole).toBool() ? "unstar" : "star");
    };
    context->setObjectName("messageContext");
    context->addActions({star, seen, refile, copyTo, archive, spam, trash});
    context->addSeparator();
    context->addAction(clearSelection);
    QObject::connect(clearSelection, &QAction::triggered, [&] {
        if (!batchSelecting) return;
        endSelection();
        pending(busy);
    });
    auto deselect = new QShortcut(QKeySequence(Qt::Key_Escape), selectionBar);
    deselect->setContext(Qt::WidgetWithChildrenShortcut);
    QObject::connect(deselect, &QShortcut::activated, clearSelection, &QAction::trigger);
    for (auto view : {inboxRows, list}) {
        auto check = [&, view](QListWidgetItem *item, bool toggle) {
            const QSignalBlocker block(view);
            if (!batchSelecting || (!toggle && !item->isSelected())) view->clearSelection();
            batchSelecting = true;
            item->setSelected(!toggle || !item->isSelected());
            if (view->selectedItems().isEmpty()) endSelection();
            retireDepartedRead();
            pending(busy);
        };
        auto delegate = static_cast<MailRow *>(view->itemDelegate());
        delegate->select = [&, view, check](QListWidgetItem *item) {
            if (!item || item->isHidden()) return;
            view->setFocus(Qt::MouseFocusReason);
            check(item, true);
        };
        view->onToggleCheck = delegate->select;
        view->setContextMenuPolicy(Qt::CustomContextMenu);
        QObject::connect(view, &QWidget::customContextMenuRequested, view, [&, view, check](QPoint pos) {
            if (!view->isVisible()) return;
            auto item = view->itemAt(pos);
            if (!item || item->isHidden()) return;
            check(item, false);
            if (!selectedMessages().isEmpty()) context->popup(view->viewport()->mapToGlobal(pos));
        });
    }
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
    auto nextRefresh = [&] {
        if (refreshTargets.isEmpty()) {
            refreshAccount = -1;
            showUnified();
        } else {
            refreshAccount = refreshTargets.dequeue();
            openInbox(refreshAccount);
        }
    };
    auto refreshUnified = [&](bool force = true, bool missingOnly = false) {
        if (busy || inboxAccounts.isEmpty()) return;
        if (reading && previewKey.isEmpty()) {
            previewOwner = state.value("draftOwner").toObject();
            previewKey = activeRow().value("key").toString();
        }
        for (int i = 0; i < inboxAccounts.size(); ++i) {
            const auto account = inboxAccounts.at(i).toObject();
            if (unifiedFolder != "inbox" && !account.value("folder").isDouble()) continue;
            if (missingOnly && account.value("cached").toBool(true) &&
                !account.value("refreshRequired").toBool() && !account.value("missingBodies").toBool()) continue;
            if (due(account.value("owner").toObject(), force)) refreshTargets.enqueue(i);
        }
        if (!refreshTargets.isEmpty()) {
            syncingInbox = true;
            nextRefresh();
        }
    };
    auto updateVisibility = [&] {
        if (editor.isVisible() || busy || !split->isVisible() || reading || !moves.isEmpty()) return false;
        const auto visibility = settings->hiddenFolders(inboxAccounts);
        if (visibility == displayedVisibility) return false;
        displayedVisibility = visibility;
        if (unifiedMode) {
            showUnified();
            return true;
        }
        const auto owner = state.value("draftOwner").toObject();
        const auto sources = state.value("folders").toArray();
        for (int i = 0; i < sources.size(); ++i)
            rail->setRowHidden(i, !settings->folderVisible(owner, sources.at(i).toObject()));
        updateDraftEntry();
        if (folders->currentIndex() >= 0 && rail->isRowHidden(folders->currentIndex())) {
            send("cache", owner, mailCache);
            return true;
        }
        return false;
    };
    QObject::connect(settings->back, &QPushButton::clicked, &window, [&] { updateVisibility(); });
    QTimer mailboxSync;
    QObject::connect(&mailboxSync, &QTimer::timeout, &window, [&] {
        if (batchSelecting || context->isVisible()) return;
        if (busy || !split->isVisible() || editor.isVisible() || closing || !moves.isEmpty() ||
            QApplication::activeModalWidget()) return;
        if (updateVisibility()) return;
        if (unifiedMode) {
            if (!reading) refreshUnified(false);
        } else if ((state.value("live").toBool() || state.value("savedLogin").toBool() ||
                    state.value("liveConnection").toBool()) && due(state.value("draftOwner").toObject(), false))
            send("refresh");
    });
    mailboxSync.start(5000);
    QObject::connect(refresh, &QAction::triggered, [&] {
        if (core.state() == QProcess::NotRunning) return core.start();
        if (busy && (operation == "refresh" || refreshAccount >= 0)) return;
        if (deferUntilReady(refresh)) return;
        if (unifiedMode) refreshUnified();
        else {
            due(state.value("draftOwner").toObject(), true);
            send("refresh");
        }
    });
    QObject::connect(newer, &QAction::triggered, [&] { if (!deferUntilReady(newer)) send("newer"); });
    QObject::connect(older, &QAction::triggered, [&] { if (!deferUntilReady(older)) send("older"); });
    auto selectFolder = [&](int index) {
        if (index < 0 || index >= folders->count()) return;
        if (!editingLivePage() && (!localMail() || editor.isVisible()) && (unifiedMode || !state.value("draftOwner").toObject().isEmpty())) {
            const auto sources = unifiedMode ? unifiedFolders : state.value("folders").toArray();
            const auto key = sources.at(index).toObject().value("key").toString();
            if (key.isEmpty()) return;
            return navigateCached(unifiedMode ? QJsonObject{} : state.value("draftOwner").toObject(), key);
        }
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
        if (target == current) {
            if (compact && reading) back->trigger();
            return;
        }
        filter->clear();
        send("folder", target);
    };
    QObject::connect(folders, &QComboBox::activated, selectFolder);
    auto choose = [&](const QModelIndex &index) { selectFolder(index.row()); };
    QObject::connect(rail, &QListView::clicked, choose);
    QObject::connect(rail, &QListView::activated, choose);
    // Only the foreground core can own attachment and server handles. Let
    // in-flight mutations finish, then bind the newest visible mailbox.
    resumeNavigation = [&] {
        if (editor.isVisible() || busy || navigation.isEmpty() || core.state() != QProcess::Running) return;
        cancelPreview(pageJob);
        operation = "cache";
        pending(true);
        writeRequest(navigation);
    };
    rebindMailbox = [&] {
        if (busy || localMail()) return;
        if (!navigation.isEmpty()) return resumeNavigation();
        if (reading && previewKey.isEmpty()) {
            previewOwner = state.value("draftOwner").toObject();
            previewKey = activeRow().value("key").toString();
        }
        if (unifiedMode) return showUnified();
        const auto owner = state.value("draftOwner").toObject();
        if (owner.isEmpty()) return;
        navigation = {{"action","cache"}, {"path",mailCache}, {"id",owner}, {"changes",accountSource()}};
        resumeNavigation();
    };
    auto read = [&](QListWidgetItem *item) {
        if (!item || item->isHidden() || list->selectionGesture()) return;
        afterMoves.reset();
        const auto selected = MailSelection::rowForItem(*list, state, item);
        if (selected.size() != 1 || selected.first().value("key").toString() != item->data(MailSelection::StableKeyRole).toString()) return;
        if (busy || (editor.isVisible() && !editingLivePage())) {
            if (!localMail() || operation == "read" || operation == "renew" || operation == "replace-read" ||
                (editor.isVisible() && !editingLivePage())) {
                replaceRead(state.value("draftOwner").toObject(), selected.first().value("key").toString(), accountSource());
                if (busy) showLoading(selected.first());
            } else if (background()) {
                refreshRead = MailSelection::RefreshReadReceipt{state, selected.first().value("key").toString(), mailboxEpoch};
            }
            return;
        }
        send("read", selected.first().value("id"));
    };
    resumePreview = [&] {
        if ((editor.isVisible() && !editingLivePage()) || busy || syncingInbox || !navigation.isEmpty() || previewKey.isEmpty()) return;
        const bool current = matchesCursor(previewOwner, previewKey);
        leavePreview();
        if (!current) return;
        if (unifiedMode) openUnifiedMessage(inboxRows->currentItem());
        else read(list->currentItem());
    };
    QObject::connect(&editor, &QDialog::finished, &window, [&] {
        sender.reset();
        pending(busy);
    });
    // Paint the local envelope on the next event loop turn. Keep network
    // dispatch debounced, and never let a cancelled timer retain a shell.
    auto scheduledShell = [&](QListWidgetItem *item) {
        if (busy) return;
        if (!item) {
            if (!loading->isHidden()) {
                loading->hide();
                placeActions();
            }
            return;
        }
        showLoading(static_cast<MailPageOrder::Item *>(item)->row);
    };
    list->onScheduled = inboxRows->onScheduled = scheduledShell;
    list->onPreview = read;
    inboxRows->onPreview = openUnifiedMessage;
    reader->navigate = [&](int step) {
        auto view = unifiedMode ? inboxRows : list;
        for (int i = view->currentRow() + step; auto item = view->item(i); i += step) {
            if (item->isHidden()) continue;
            view->setCurrentItem(item, QItemSelectionModel::NoUpdate);
            view->scrollToItem(item);
            view->schedulePreview();
            return;
        }
    };
    for (int step : {-1, 1}) {
        auto shortcut = new QShortcut(QKeySequence(step < 0 ? Qt::Key_Left : Qt::Key_Right), reader);
        for (auto view : {list, inboxRows}) {
            auto listShortcut = new QShortcut(shortcut->key(), view);
            listShortcut->setContext(Qt::WidgetShortcut);
            QObject::connect(listShortcut, &QShortcut::activated, reader, [&, step] { reader->navigate(step); });
        }
        shortcut->setContext(Qt::WidgetWithChildrenShortcut);
        QObject::connect(shortcut, &QShortcut::activated, reader, [&, step] { reader->navigate(step); });
    }
    for (QWidget *target : {static_cast<QWidget *>(list), static_cast<QWidget *>(inboxRows), static_cast<QWidget *>(reader)}) {
        auto archiveKey = new QShortcut(QKeySequence(Qt::Key_A), target);
        archiveKey->setContext(Qt::WidgetShortcut);
        archiveKey->setAutoRepeat(false);
        QObject::connect(archiveKey, &QShortcut::activated, archive, [&, target] {
            if (target == reader || target == (unifiedMode ? inboxRows : list)) archiveMessages(target == reader);
        });
        // Share the timed button's admission checks. Widget scope leaves
        // search, composer and settings text undo entirely with their editors.
        auto undoMove = new QShortcut(QKeySequence::Undo, target);
        undoMove->setContext(Qt::WidgetShortcut);
        undoMove->setAutoRepeat(false);
        undoMove->setEnabled(undoSlot->isVisible());
        QObject::connect(undoSlot, &QAction::visibleChanged, undoMove, [undoSlot, undoMove] {
            undoMove->setEnabled(undoSlot->isVisible());
        });
        QObject::connect(undoMove, &QShortcut::activated, undo, &QPushButton::click);
        auto remove = new QShortcut(QKeySequence::Delete, target);
        remove->setContext(Qt::WidgetShortcut);
        QObject::connect(remove, &QShortcut::activated, trash, [&, target] {
            auto view = unifiedMode ? inboxRows : list;
            if (target == reader && !batchSelecting && !readerSelectionMatches()) return;
            if (target != reader && target != view) return;
            pending(busy);
            if (trash->isEnabled()) transferMessage(trash, {});
        });
    }
    QObject::connect(list, &QListWidget::itemClicked, read);
    QObject::connect(list, &QListWidget::itemActivated, read);
    receive = [&](QJsonObject snapshot) {
        while (!snapshot.isEmpty() || core.canReadLine()) {
            const bool local = !snapshot.isEmpty();
            QScopedValueRollback<bool> presenting(showingSnapshot, local);
            auto result = local ? std::exchange(snapshot, QJsonObject{})
                                : MailCoreProcess::decode(core.readLine(), coreProtocolFailure);
            if (!local && !coreProtocolFailure.isEmpty()) {
                // A malformed FIFO reply destroys request ownership. Never
                // consume the next reply as if it confirmed this operation.
                core.kill();
                return;
            }
            // Passive draft acknowledgements never consume a foreground reply.
            if (result.value("draftSynced").isBool()) {
                if (!busy && result.value("draftOwner").isObject() && result.value("draftOwner") == state.value("draftOwner")) {
                    if (!result.value("draftSynced").toBool())
                        notify(QObject::tr("Provider draft sync pending"), 3500);
                }
                continue;
            }
            if (result.value("history").toBool()) {
                const auto job = history.complete(result.value("next").toInt());
                applyPreviews(job, result);
                continue;
            }
            const auto reply = local ? MailPreview::Reply{MailPreview::ReplyKind::Foreground, "cache"}
                : warmPreview.receive(result, state, operation, busy, mailboxEpoch);
            if (reply.kind == MailPreview::ReplyKind::Ignore) continue;
            if (reply.kind == MailPreview::ReplyKind::Warning) {
                notify(result["warning"].toString(), 4000);
                continue;
            }
            const auto &responseOperation = reply.operation;
            if (responseOperation == "replace-read") {
                stopPreview();
                const auto owner = std::exchange(previewOwner, QJsonObject{});
                const auto key = std::exchange(previewKey, QString{});
                const auto item = (unifiedMode ? inboxRows : list)->currentItem();
                const bool current = item && !item->isHidden() &&
                    item->data(MailSelection::StableKeyRole).toString() == key && pages->currentWidget() == split;
                pending(false);
                if (unifiedMode) {
                    if (!current || accountAt(item->data(Qt::UserRole).toInt()) != owner) showUnified();
                    else {
                        inboxKey = key;
                        send("cache", owner, mailCache);
                    }
                } else if (current && state.value("draftOwner") == owner) {
                    read(item);
                } else {
                    reading = false;
                    adjust();
                }
                continue;
            }
            if (responseOperation == "retired-read") {
                if (editor.isVisible()) {
                    pending(false);
                    continue;
                }
                // A stale read (or a superseded rebind) has left the FIFO.
                // Reopen only the latest target on the command-owning core.
                cancelPreview(pageJob);
                operation = "cache";
                writeRequest(navigation);
                continue;
            }
            if (responseOperation == "navigation-source") {
                // A previously unopened folder has no snapshot. Resolve its
                // stable key against this owner's cache before fetching it.
                const auto key = navigation.value("changes").toObject().value("folderKey").toString();
                const auto id = MailSelection::uniqueFolderId(result.value("folders").toArray(), key);
                if (id && result.value("draftOwner") == navigation.value("id") &&
                    (result.value("savedLogin").toBool() || result.value("liveConnection").toBool())) {
                    operation = "cache";
                    writeRequest({{"action","resume"},{"savedLogin",result.value("savedLogin").toBool()},
                                  {"liveConnection",result.value("liveConnection").toBool()},
                                  {"changes",QJsonObject{{"action","folder"},{"id",*id}}}});
                    continue;
                }
                navigation = {};
                pending(false);
                notify(QObject::tr("This folder is unavailable offline."), 4000);
                continue;
            }
            if (!local && !awaitingOwner && !navigation.isEmpty() && responseOperation == "cache") {
                if (syncingInbox && !navigation.value("startup").toBool() && result.value("unified").toBool()) {
                    // Discovery finished after a switch to a single account.
                    syncingInbox = false;
                    pending(false);
                    continue;
                }
                stopPreview();
                const bool valid = matchesNavigation(result);
                const auto owner = navigation.value("id").toObject();
                if (result.value("empty").toBool() && !owner.isEmpty() &&
                    navigation.value("changes").toObject().contains("folderKey")) {
                    operation = "navigation-source";
                    writeRequest({{"action","cache"},{"path",mailCache},{"id",owner}});
                    continue;
                }
                navigation = {};
                if (pages->currentWidget() == settings) {
                    previewOwner = {};
                    previewKey.clear();
                }
                if (valid && !owner.isEmpty()) {
                    if (previewOwner == owner) inboxKey = previewKey;
                    previewOwner = {};
                    previewKey.clear();
                }
                if (!valid) {
                    previewOwner = {};
                    previewKey.clear();
                    inboxKey.clear();
                    if (!owner.isEmpty()) {
                        // Never adopt an unrelated owner or an obsolete folder.
                        state = {{"rows",QJsonArray{}},{"draftOwner",owner},{"folders",state.value("folders")}};
                        list->clear();
                        pending(false);
                        notify(QObject::tr("Folder unavailable. Choose a folder again."), 4000);
                        continue;
                    }
                }
            }
            if (!local && !navigation.isEmpty() && (responseOperation == "star" || responseOperation == "seen")) {
                pending(false);
                if (result.contains("error")) notify(result.value("error").toString());
                continue;
            }
            // A live write can complete after the user has switched pages.
            // Acknowledge its keys without painting over the new mailbox.
            const bool departedBatch = !local && responseOperation == "batch" && !navigation.isEmpty();
            if (departedBatch) {
                batchReceipt.reset();
                if (!committing) {
                    pending(false);
                    if (result.contains("error")) notify(result.value("error").toString());
                    continue;
                }
            }
            if (!local && committing && !moves.isEmpty() &&
                (responseOperation == "batch-source" || responseOperation == "unified-batch" || departedBatch)) {
                if (responseOperation == "batch-source") {
                    const auto request = moves.head().resume(result);
                    if (!request.isEmpty()) {
                        operation = "unified-batch";
                        writeRequest(request);
                        continue;
                    }
                }
                const auto job = moves.dequeue();
                committing = false;
                const bool applied = (departedBatch || responseOperation == "unified-batch") && job.applied(result);
                if (applied && job.removes()) appliedMoves.append(job);
                if (applied && unifiedMode && (job.removes() || job.action == "copy"))
                    fetchMissingFolders = true;
                if (!applied) {
                    closing = false;
                    restoreMove(job);
                }
                pending(false);
                if (!moves.isEmpty()) drainMoves();
                if (!committing && !closing && !editor.isVisible() && rebindMailbox) rebindMailbox();
                if (!applied) notify(result.value("error").toString(QObject::tr("Mailbox changed. Check the message and try again.")), 5000);
                continue;
            }
            if (responseOperation == "centeral-discover") {
                pending(false);
                auto owner=result.value("centeralOwner").toObject();
                const auto account=owner.value("account").toString(), localDevice=owner.value("local").toString();
                if(account.size()!=64 || localDevice.size()!=64 || owner.value("generation").toString().isEmpty()){
                    notify(result.value("error").toString(QObject::tr("MySync is unavailable")),5000);continue;
                }
                if(syncUncertain()&&(account!=syncSettings.value(syncOwnerKey).toString()||
                    localDevice!=syncSettings.value(syncLocalKey).toString())){
                    notify(QObject::tr("Reconcile the original MySync operation before changing its owner"),5000);continue;
                }
                QMessageBox review(QMessageBox::Question,QObject::tr("Review MySync connection"),
                    QObject::tr("Connect mail to account %1 and local device %2? Existing local logins stay intact.")
                        .arg(account.left(12),localDevice.left(12)),QMessageBox::Cancel,&window);
                auto *approve=review.addButton(QObject::tr("Connect"),QMessageBox::AcceptRole);
                review.setDefaultButton(QMessageBox::Cancel);review.exec();
                if(review.clickedButton()!=approve || busy || core.state()!=QProcess::Running) continue;
                owner["action"]="centeral-bind-owner";operation="centeral-bind-owner";pending(true);writeRequest(owner);continue;
            }
            if (responseOperation == "centeral-bind-owner") {
                pending(false);
                if(!result.value("bound").toBool()){
                    notify(result.value("error").toString(QObject::tr("MySync owner changed")),5000);continue;
                }
                if(syncUncertain()&&(result.value("account").toString()!=syncSettings.value(syncOwnerKey).toString()||
                    result.value("local").toString()!=syncSettings.value(syncLocalKey).toString())){
                    notify(QObject::tr("Reconcile the original MySync operation before changing its owner"),5000);continue;
                }
                syncSettings.setValue(syncOwnerKey,result.value("account").toString());
                syncSettings.setValue(syncLocalKey,result.value("local").toString());
                syncSettings.sync();syncReviewNeeded=false;
                if(result.value("syncUncertain").toBool()){
                    if(!syncUncertain()){syncSettings.setValue(syncPendingKey(),true);syncSettings.sync();}
                    notify(result.value("error").toString(QObject::tr("MySync operation status unknown")),5000);
                }else if(!result.value("seedError").toString().isEmpty()){
                    notify(result.value("seedError").toString(),5000);
                }
                discoverAccounts.start(0);
                continue;
            }
            if (responseOperation == "centeral-credential-publish") {
                pending(false);
                if (result.value("syncUncertain").toBool()) {
                    if(!syncUncertain()){syncSettings.setValue(syncPendingKey(),true);syncSettings.sync();}
                    syncTimer.stop();discoverAccounts.stop();
                    notify(result.value("error").toString(QObject::tr("MySync operation status unknown")),5000);continue;
                }
                if(result.value("syncReviewRequired").toBool()){
                    syncReviewNeeded=true;syncTimer.stop();discoverAccounts.stop();
                    notify(QObject::tr("Review the MySync connection in Backups"),5000);continue;
                }
                if (result.value("synced").toBool() &&
                    (result.value("account").toString()!=syncSettings.value(syncOwnerKey).toString() ||
                     result.value("local").toString()!=syncSettings.value(syncLocalKey).toString())) {
                    syncReviewNeeded=true;continue;
                }
                const bool exactOwner=result.value("account").toString()==queuedOwner &&
                    result.value("local").toString()==queuedLocal &&
                    queuedOwner==syncSettings.value(syncOwnerKey).toString() &&
                    queuedLocal==syncSettings.value(syncLocalKey).toString();
                if(result.value("syncReconciled").toBool()){
                    if(!exactOwner){syncReviewNeeded=true;continue;}
                    if(syncUncertain()){syncSettings.remove(syncPendingKey());syncSettings.sync();}
                    notify(QObject::tr("Original MySync change confirmed"),5000);
                    // Never replay the original. A genuinely newer queued
                    // local credential event can take its own later pass.
                    if(queuedCredentialEdit&&queuedGeneration==accountGeneration)syncTimer.start(0);
                    continue;
                }
                if (centeralImportActive) QTimer::singleShot(0, &window, importNextCenteralAccount);
                if (result.value("syncChanged").toBool() &&
                    result.value("account").toString() == syncSettings.value(syncOwnerKey).toString()) {
                    discoverAccounts.start(0);
                    continue;
                }
                notify(result.value("synced").toBool() ?
                    QObject::tr("Credentials synced with MySync") :
                    result.value("error").toString(QObject::tr("MySync failed to sync")), 5000);
                continue;
            }
            const auto credential = result.take("credential").toObject();
            if (result.value("live").toBool() && (responseOperation == "connect" || responseOperation == "restore" ||
                responseOperation == "oauth-poll" || responseOperation == "maildir")) ++accountGeneration;
            const bool imported = centeralImportActive && !centeralImportOwner.isEmpty() &&
                (responseOperation == "connect" || responseOperation == "restore");
            const bool connected = responseOperation == "connect" || responseOperation == "restore" ||
                responseOperation == "oauth-poll";
            const bool fromStart = connected || refreshAccount >= 0 ||
                result.value("newer").toBool() || result.value("largePending").toBool();
            if ((connected || refreshAccount >= 0 || result.value("warmed").toBool()) &&
                result.value("live").toBool() && (result.value("older").toBool() || fromStart))
                history.request(result.value("draftOwner").toObject(), fromStart ? 1 : 2);
            if (!imported && !credential.isEmpty() && (result.value("live").toBool() || responseOperation == "submit")) {
                auto enqueue = [&, generation = accountGeneration,
                    owner = syncSettings.value(syncOwnerKey).toString(),
                    localDevice = syncSettings.value(syncLocalKey).toString()] {
                    if (generation != accountGeneration || core.state() != QProcess::Running ||
                        owner != syncSettings.value(syncOwnerKey).toString() ||
                        localDevice != syncSettings.value(syncLocalKey).toString() || localDevice.isEmpty()) return;
                    queuedOwner=owner;queuedLocal=localDevice;
                    queuedGeneration=generation;queuedCredentialEdit=true;
                    if(!syncUncertain()&&!syncReviewNeeded)syncTimer.start(0);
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
                    notify(result.value("error").toString(QObject::tr("Could not export credentials")), 5000);
                } else notify(QObject::tr("Credentials exported"), 5000);
                continue;
            }
            if (responseOperation == "credential-file-import" || responseOperation == "credential-file-decrypt" || responseOperation == "centeral-credential-import") {
                pending(false);
                const auto records = result.value("accounts").toArray();
                if (responseOperation == "centeral-credential-import") {
                    if (reportStartup) qInfo("BM discovered accounts=%d error=%d", int(records.size()), result.contains("error"));
                    if(result.value("syncReconciled").toBool()){
                        if(result.value("account").toString()!=syncSettings.value(syncOwnerKey).toString()||
                           result.value("local").toString()!=syncSettings.value(syncLocalKey).toString()){
                            syncReviewNeeded=true;continue;
                        }
                        if(syncUncertain()){syncSettings.remove(syncPendingKey());syncSettings.sync();}
                        if(syncingInbox&&!previewOwner.isEmpty())showUnified();else syncingInbox=false;
                        notify(QObject::tr("Original MySync change confirmed"),5000);
                        if(queuedCredentialEdit&&queuedGeneration==accountGeneration)syncTimer.start(0);
                        continue;
                    }
                    if(result.value("syncUncertain").toBool() || result.value("syncReviewRequired").toBool()){
                        if(result.value("syncUncertain").toBool()){
                            if(!syncUncertain()){syncSettings.setValue(syncPendingKey(),true);syncSettings.sync();}
                        } else syncReviewNeeded=true;
                        discoverAccounts.stop();syncTimer.stop();
                        if(syncingInbox && !previewOwner.isEmpty()) showUnified();else syncingInbox=false;
                        notify(result.value("error").toString(QObject::tr("Review the MySync connection")),5000);
                        continue;
                    }
                    if(!result.contains("error") &&
                       (result.value("account").toString()!=syncSettings.value(syncOwnerKey).toString() ||
                        result.value("local").toString()!=syncSettings.value(syncLocalKey).toString())){
                        syncReviewNeeded=true;discoverAccounts.stop();continue;
                    }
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
                        // The exact owner was reviewed earlier; never replace saved binding from an import reply.
                        confirmedInboxes.clear();
                        centeralImportQueue = records;
                        centeralImportActive = true;
                        importNextCenteralAccount();
                    }
                    continue;
                }
                if (records.isEmpty()) {
                    notify(result.value("error").toString(QObject::tr("Invalid credential file")), 5000);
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
            const bool startup = !local && responseOperation == "cache" && !automaticCredentialSyncStarted && launch.isEmpty() &&
                result.value("owner").toArray().at(0).toString() != "maildir";
            if (startup) {
                automaticCredentialSyncStarted = true;
                discoverAccounts.start(0);
            }
            if (!local && responseOperation == "cache" && awaitingOwner) {
                auto command = std::exchange(awaitingOwner, nullptr);
                pending(false);
                const auto expected = command == compose ? editor.draftOwner() : std::exchange(awaitingDraftOwner, QJsonObject{});
                if (expected.isEmpty() || result.value("draftOwner") != expected) {
                    notify(command == compose ? QObject::tr("Open an account to compose.") : QObject::tr("Drafts unavailable"), 3500);
                } else {
                    if (command == compose) sender = Sender{expected, result.value("signedIn").toString()};
                    if (navigation.isEmpty()) state["draftOwner"] = expected;
                    if (command == localDrafts && !editor.isVisible()) beginDraft(DraftMode::List, expected);
                }
                continue;
            }
            if (responseOperation == "cache" && result.value("error") == "Folder no longer available" &&
                unifiedFolder != "inbox" && refreshAccount < 0) {
                unifiedFolder = "inbox";
                pending(false);
                showUnified();
                continue;
            }
            const bool finishedSync = !local && syncingInbox && responseOperation == "cache" && refreshAccount < 0;
            if (finishedSync) {
                syncingInbox = false;
                stopPreview();
                if (!result.value("unified").toBool()) {
                    previewOwner = {};
                    previewKey.clear();
                    filterInbox();
                }
            }
            if (responseOperation == "cache" && result.value("unified").toBool()) {
                // A refresh may reorder both accounts and messages. Checks,
                // cursor, scroll anchor and read intent have separate identities.
                using Identity = QPair<QJsonObject, QString>;
                const auto folder = result.value("unifiedFolder").toString("inbox");
                const bool reload = unifiedMode && inboxRows->property("displayedFolder") == folder;
                inboxRows->setProperty("displayedFolder", folder);
                auto identity = [&](QListWidgetItem *item) -> Identity {
                    if (!reload || !item || item->isHidden()) return {};
                    return {accountAt(item->data(Qt::UserRole).toInt()), item->data(MailSelection::StableKeyRole).toString()};
                };
                const auto cursor = identity(inboxRows->currentItem());
                QSet<Identity> checks;
                if (reload && batchSelecting)
                    for (auto item : inboxRows->selectedItems()) checks.insert(identity(item));
                const auto anchor = MailSelection::captureScrollAnchor(*inboxRows);
                const auto top = identity(inboxRows->item(anchor.row));
                const int offset = reload ? inboxRows->verticalScrollBar()->value() : 0;
                const bool preview = inboxRows->previewPending();
                inboxRows->cancelPreview();
                const Identity intended{previewOwner, previewKey};
                leavePreview();
                ++mailboxEpoch;
                state = {};
                accountAddress.clear();
                const auto accounts = result.value("accountCounts").toArray();
                setRoster(accounts, 0);
                if (!local) preferenceSync.schedule();
                unifiedMode = true;
                reading = false;
                inboxKey.clear();
                connectAccount->setIcon(connectIcon);
                connectAccount->setToolTip(connectAccount->text());
                list->clear();
                const auto oldFolders = unifiedFolders;
                unifiedFolders = result.value("folders").toArray();
                if (unifiedFolders.isEmpty()) unifiedFolders.append(QJsonObject{{"name","Inbox"},{"key","inbox"}});
                const int activeFolder = result.value("folder").toInt();
                unifiedFolder = result.value("unifiedFolder").toString("inbox");
                for (int i = 0; i < unifiedFolders.size(); ++i) {
                    // Cached provider entries carry the unified role separately from their IMAP key.
                    auto folder = unifiedFolders.at(i).toObject();
                    const auto role = folder.value("unifiedFolder").toString();
                    if (!role.isEmpty()) {
                        folder["key"] = role;
                        unifiedFolders[i] = folder;
                    }
                }
                if (!reload || oldFolders != unifiedFolders || folders->count() != unifiedFolders.size()) {
                    folders->clear();
                    for (int i = 0; i < unifiedFolders.size(); ++i) {
                        const auto folder = unifiedFolders.at(i).toObject();
                        const auto name = folder.value("name").toString(folder.value("key").toString());
                        folders->addItem(smallthingz::bettermail::folderIcon(name, app.palette()), name, i);
                        folders->setItemData(i, Qt::convertFromPlainText(name), Qt::ToolTipRole);
                        folders->setItemData(i, name, Qt::AccessibleTextRole);
                        folders->setItemData(i, QSize(7 * unit, 2 * unit), Qt::SizeHintRole);
                    }
                }
                for (int i = 0; i < folders->count(); ++i) rail->setRowHidden(i, false);
                folders->setCurrentIndex(activeFolder);
                rail->setCurrentIndex(folders->model()->index(activeFolder, 0));
                clearReader();
                QSignalBlocker rebuilding(inboxRows);
                QListWidgetItem *restored = nullptr;
                QListWidgetItem *restoredTop = nullptr;
                inboxRows->clear();
                if (!local) appliedMoves.clear();
                QSet<int> missingSnippets;
                const QLocale inboxLocale;
                const auto inboxToday = QDate::currentDate();
                for (const auto &value : result.value("rows").toArray()) {
                    const auto row = value.toObject();
                    const int index = row.value("accountIndex").toInt(-1);
                    if (index < 0 || index >= inboxAccounts.size()) continue;
                    const auto label = accountNav->itemText(index + 1);
                    auto item = new MailPageOrder::Item(inboxRows, inboxRows->count());
                    item->row = row;
                    auto subject = row["subject"].toString().simplified();
                    if (subject.isEmpty()) subject = QObject::tr("(No subject)");
                    item->setData(MailListPresentation::NameRole, row["sender"].toString().simplified());
                    item->setData(MailListPresentation::AddressRole, row["address"].toString().trimmed());
                    item->setData(MailListPresentation::RawSubjectRole, subject);
                    const auto previewText = snippet(row);
                    if (startup && previewText.isEmpty() && row.value("key").toString().startsWith("imap:"))
                        missingSnippets.insert(index);
                    item->setData(MailListPresentation::PreviewRole, previewText);
                    item->setData(MailListPresentation::TimestampRole, row["date"].isDouble()
                        ? QVariant(row["date"].toInteger()) : QVariant());
                    item->setData(MailListPresentation::ReadRole, row["read"].toBool(true));
                    item->setData(MailListPresentation::StarRole, row["star"].toBool());
                    item->setData(Qt::UserRole, index);
                    item->setData(Qt::UserRole + 12, label);
                    item->setData(MailSelection::StableKeyRole, row["key"].toString());
                    labelMessage(item, inboxLocale, inboxToday);
                    auto font = inboxRows->font();
                    font.setBold(!row["read"].toBool(true));
                    item->setFont(font);
                    item->setHidden(hiddenUnified(item));
                    if (!reload || item->isHidden()) continue;
                    const auto id = identity(item);
                    if (id.first.isEmpty() || id.second.isEmpty()) continue;
                    if (id == top) restoredTop = item;
                    if (id == cursor) restored = item;
                    if (checks.remove(id)) item->setSelected(true);
                }
                for (int account : missingSnippets) history.request(accountAt(account), 1);
                MailPageOrder::apply(*inboxRows, settings->pageOrder());
                const auto restoredAnchor = restoredTop ?
                    MailSelection::ScrollAnchor{inboxRows->row(restoredTop), top.second, anchor.top} : MailSelection::ScrollAnchor{};
                inboxRows->setCurrentItem(restored, QItemSelectionModel::NoUpdate);
                batchSelecting = inboxRows->selectionModel()->hasSelection();
                rebuilding.unblock();
                mailboxName->setText(QObject::tr("Unified %1").arg(folders->currentText()));
                if (pages->currentWidget() != settings) {
                    pages->setCurrentWidget(split);
                    adjust();
                }
                MailSelection::restoreScrollAnchor(*inboxRows, restoredAnchor, offset);
                if (!noticeTime.isActive()) clearNotice();
                pending(false);
                if (restored && pages->currentWidget() == split) {
                    if (preview) inboxRows->schedulePreview();
                    else if (cursor == intended) openUnifiedMessage(restored);
                }
                if (reportStartup) qInfo("BM inbox accounts=%d rows=%d failed=%d",
                    int(inboxAccounts.size()), inboxRows->count(), accountFailures);
                if (!local && (std::exchange(fetchMissingFolders, false) || startup) && !busy)
                    refreshUnified(true, true);
                if (accountFailures) {
                    notify(QObject::tr("%1 accounts could not connect").arg(accountFailures), 10000);
                    accountFailures = 0;
                }
                continue;
            }
            if (!local && refreshAccount >= 0 && (responseOperation == "cache" || responseOperation == "refresh")) {
                if (responseOperation == "cache" && (result.value("savedLogin").toBool() || result.value("liveConnection").toBool())) {
                    QJsonObject changes{{"action","refresh"}};
                    if (unifiedFolder != "inbox") {
                        const auto source = folderSource(accountAt(refreshAccount));
                        const auto folders = result.value("folders").toArray();
                        int target = -1;
                        for (int i = 0; i < folders.size(); ++i)
                            if (folders.at(i).toObject().value("key") == source.value("folderKey")) target = i;
                        if (target < 0) {
                            pending(false);
                            nextRefresh();
                            continue;
                        }
                        changes = QJsonObject{{"action","folder"},{"id",target}};
                    }
                    operation = "refresh";
                    writeRequest({{"action","resume"},{"savedLogin",result.value("savedLogin").toBool()},
                                  {"liveConnection",result.value("liveConnection").toBool()}, {"changes",changes}});
                } else {
                    if (result.contains("error")) notify(result.value("error").toString(), 6000);
                    pending(false);
                    nextRefresh();
                }
                continue;
            }
            if (!local && responseOperation == "oauth-poll") verifying.stop();
            if (result.contains("authorize") || result.value("waiting").toBool()) {
                if (!accountAttempt || settings->currentAccountForm() != accountAttempt) {
                    continueLogin("oauth-cancel");
                    continue;
                }
                if (result.contains("authorize")) {
                    const auto url = QUrl(result.value("authorize").toString());
                    if (url.scheme() != "https" ||
                        (url.host() != "accounts.google.com" && url.host() != "login.microsoftonline.com") ||
                        !QDesktopServices::openUrl(url)) {
                        continueLogin("oauth-cancel");
                        continue;
                    }
                    notify(QObject::tr("Continue in your browser"));
                    cancelLogin->show();
                    updateStatus();
                }
                accountAttempt->report(QObject::tr("Waiting for confirmation from %1. Continue in your browser.")
                    .arg(accountAttempt->provider->currentText()));
                cancelLogin->setEnabled(true);
                poll.start(350);
                continue;
            }
            if (!local && accountAttempt && (responseOperation == "connect" || responseOperation == "oauth" ||
                    responseOperation == "oauth-poll" || responseOperation == "oauth-cancel")) {
                auto panel = std::exchange(accountAttempt, {});
                if (settings->currentAccountForm() == panel) {
                    if (result.value("live").toBool() && result.value("rows").isArray()) settings->closeAccountForm();
                    else {
                        panel->setConnecting(false);
                        panel->report(result.value("error").toString(QObject::tr("Could not connect. Check the account and try again.")));
                        if (attemptFocus && attemptFocus->hasFocus())
                            (panel->manual() ? panel->password : panel->user)->setFocus();
                    }
                }
            }
            cancelLogin->hide();
            updateStatus();
            if (!local && responseOperation == "cache" && !launch.isEmpty()) {
                const auto request = launchRequest(std::exchange(launch, QString{}));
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
                list->clear();
                folders->clear();
                clearReader();
                reading = false;
                unifiedMode = false;
                if (pages->currentWidget() != settings) pages->setCurrentWidget(welcome);
                pending(false);
                clearNotice();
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
                    clearNotice();
                    openEditor(*fields);
                } else notify(result.value("error").toString(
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
                    clearNotice();
                } else notify(result.value("error").toString(
                    QObject::tr("Plain text unavailable. Reopen the message.")), 3500);
                pending(false);
                continue;
            }
            if (responseOperation == "message-source" && headerReceipt) {
                const auto receipt = std::exchange(headerReceipt, std::nullopt);
                const auto text = MailDetails::admitsHeaders(*receipt, state, mailboxEpoch, details->viewEpoch(), visibleReaderSelected())
                    ? MailDetails::headerText(result, receipt->id) : std::nullopt;
                pending(false);
                if (text) details->showText(*text);
                else notify(result.value("error").toString(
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
                    notify(QObject::tr("Saved %1 of %2 attachments…")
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
                notify(message, 3500);
                continue;
            }
            if (!local && draftMode != DraftMode::None) {
                const auto mode = std::exchange(draftMode, DraftMode::None);
                const auto owner = std::exchange(draftRequestOwner, QJsonObject{});
                const auto admitted = std::exchange(draftRequestReceipt, QJsonObject{});
                pending(false);
                clearNotice();
                if (mode == DraftMode::AutoSave && editor.draftToken() != autoSaveToken) continue;
                if ((mode == DraftMode::List || mode == DraftMode::Open || mode == DraftMode::Locate ||
                     mode == DraftMode::Copy) && (mailboxEpoch != draftEpoch || editor.isVisible() ||
                     pages->currentWidget() == settings || (draftReader && !currentDraftReader()))) continue;
                const bool exactOwner = editor.isVisible() ? boundEditor() && sender->owner == owner :
                    owner == state.value("draftOwner").toObject();
                const auto receipt = result.value("draft").toObject();
                const bool matching = admitted.isEmpty() ? !receipt.value("id").toString().isEmpty() :
                    receipt.value("id") == admitted.value("id");
                const auto error = result.value("error").toString(QObject::tr("Local drafts unavailable"));
                if (!exactOwner || result.contains("error")) {
                    pendingSubmit = {};
                    if (mode == DraftMode::AutoSave || mode == DraftMode::SaveClose || mode == DraftMode::BeforeSend) editor.markDraftSaveUncertain();
                    if (mode == DraftMode::Sent) {
                        editor.finishSaving({});
                        editor.accept();
                        notify(QObject::tr("Message sent; local draft could not be removed"), 6000);
                    } else if (mode == DraftMode::AutoSave) editor.showError(error);
                    else if (mode != DraftMode::Discard && editor.isVisible()) editor.finishSaving(error);
                    else notify(error, 3500);
                    continue;
                }
                auto mirrorDraft = [&](const QJsonObject &item) {
                    if (exactOwner && core.state() == QProcess::Running)
                        writeRequest({{"action","draft-sync"},{"owner",owner},{"draftId",item.value("id")}});
                };
                if (mode == DraftMode::Locate) {
                    if (!result.value("drafts").isArray()) {
                        notify(QObject::tr("Drafts unavailable"), 3500);
                        continue;
                    }
                    QJsonArray linked;
                    for (const auto value : result.value("drafts").toArray()) {
                        const auto item = value.toObject();
                        if (item.value("providerFolder") == admitted.value("folderKey") &&
                            item.value("providerKey") == admitted.value("key")) linked.append(item);
                    }
                    if (linked.size() == 1) beginDraft(DraftMode::Open, owner, linked.first().toObject());
                    else if (linked.isEmpty()) beginDraft(DraftMode::Copy, owner, admitted);
                    else notify(QObject::tr("Multiple saved drafts match. Choose one from Edit saved drafts."), 4500);
                } else if (mode == DraftMode::Copy) {
                    if (result.value("owner") != owner || result.value("id") != admitted.value("id") ||
                        result.value("key") != admitted.value("key") || result.value("folderKey") != admitted.value("folderKey") ||
                        !result.value("editor").isObject()) {
                        notify(QObject::tr("Draft changed. Reopen it."),3500);
                        continue;
                    }
                    QMessageBox prompt(QMessageBox::Question, QObject::tr("Edit a copy?"),
                        result.value("plainCopy").toBool() ?
                            QObject::tr("Edit a plain-text copy. The original draft will stay on the server.") :
                            QObject::tr("The original draft will stay on the server."),
                        QMessageBox::Cancel, &window);
                    auto copy = prompt.addButton(QObject::tr("Edit a copy"), QMessageBox::AcceptRole);
                    prompt.setDefaultButton(QMessageBox::Cancel);
                    prompt.exec();
                    if (prompt.clickedButton() == copy && currentDraftReader() && !busy)
                        openEditor(result.value("editor").toObject());
                } else if (mode == DraftMode::List) {
                    if (!result.value("drafts").isArray()) {
                        notify(QObject::tr("Local drafts unavailable"),3500);
                        continue;
                    }
                    auto menu = new QMenu(&window);
                    menu->setObjectName("savedDraftItems");
                    QObject::connect(menu, &QMenu::aboutToHide, menu, &QObject::deleteLater);
                    const auto current = [&, owner, epoch = mailboxEpoch, accounts = inboxAccounts, page = pages->currentWidget()] {
                        return epoch == mailboxEpoch && accounts == inboxAccounts && page == pages->currentWidget() &&
                            owner == state.value("draftOwner") && !busy && !editor.isVisible();
                    };
                    const auto label = [](const QJsonObject &id) {
                        return (id.value("user").toString() + " · " + id.value("host").toString()).replace('&', "&&");
                    };
                    if (unifiedMode && inboxAccounts.size() > 1) {
                        auto accounts = menu->addMenu(label(owner));
                        accounts->setObjectName("draftAccounts");
                        for (int i = 0; i < inboxAccounts.size(); ++i) {
                            const auto id = accountAt(i);
                            auto option = accounts->addAction(label(id));
                            option->setCheckable(true);
                            option->setChecked(id == owner);
                            QObject::connect(option, &QAction::triggered, menu, [&, i, current] {
                                if (current()) startDraft(localDrafts, i);
                            });
                        }
                        menu->addSeparator();
                    } else menu->addSection(label(owner));
                    // Exact owner, mailbox and UID only. A matching subject is not a draft identity.
                    const auto selected = selectedMessages();
                    QString folder, key;
                    if (editDrafts->isVisible() && selected.size() == 1) {
                        const auto index = selected.first().value("accountIndex").toInt(-1);
                        if (!unifiedMode || accountAt(index) == owner) {
                            folder = (unifiedMode ? unifiedSource(index) : accountSource()).value("folderKey").toString();
                            key = selected.first().value("key").toString();
                        }
                    }
                    QAction *linked = nullptr;
                    auto discard = new QMenu(QObject::tr("Delete draft…"), menu);
                    discard->setObjectName("deleteSavedDraft");
                    for (const auto &value : result.value("drafts").toArray()) {
                        const auto item = value.toObject();
                        auto title = item.value("subject").toString().simplified();
                        if (title.isEmpty()) title = QObject::tr("(No subject)");
                        const auto stamp = QDateTime::fromMSecsSinceEpoch(item.value("updated").toInteger());
                        const auto status = item.value("uncertain").toBool() ? QObject::tr("Delivery uncertain") :
                            item.value("providerSynced").toBool() ? QObject::tr("Synced") : QObject::tr("Saved locally");
                        const auto summary = menu->fontMetrics().elidedText(
                            title + "  " + item.value("to").toString().simplified(), Qt::ElideRight, 300);
                        const auto text = (summary + " · " + QLocale().toString(stamp, QLocale::ShortFormat) +
                            " · " + status).replace('&', "&&");
                        auto row = menu->addAction(text);
                        QObject::connect(row, &QAction::triggered, menu, [&, current, owner, item] {
                            if (current()) beginDraft(DraftMode::Open, owner, item);
                        });
                        if (!folder.isEmpty() && !key.isEmpty() && item.value("providerFolder") == folder &&
                            item.value("providerKey") == key) linked = row;
                        auto remove = discard->addAction(text);
                        QObject::connect(remove, &QAction::triggered, menu, [&, current, owner, item, title] {
                            if (!current()) return;
                            auto confirm = new QMessageBox(QMessageBox::Question, QObject::tr("Delete draft?"),
                                QObject::tr("Delete this draft from this device and your mail server?"),
                                QMessageBox::Yes | QMessageBox::Cancel, &window);
                            confirm->setTextFormat(Qt::PlainText);
                            confirm->setInformativeText(owner.value("user").toString() + "\n" + title);
                            confirm->setAttribute(Qt::WA_DeleteOnClose);
                            confirm->setDefaultButton(QMessageBox::Cancel);
                            QObject::connect(confirm, &QDialog::finished, confirm, [&, current, owner, item](int answer) {
                                if (answer == QMessageBox::Yes && current()) beginDraft(DraftMode::Discard, owner, item);
                            });
                            confirm->open();
                        });
                    }
                    if (discard->isEmpty()) menu->addAction(QObject::tr("No local drafts"))->setEnabled(false);
                    else {
                        menu->addSeparator();
                        menu->addMenu(discard);
                    }
                    auto anchor = bar->widgetForAction(editDrafts);
                    if (!anchor || !anchor->isVisible()) anchor = draftFallback->isVisible() ? draftFallback : nullptr;
                    menu->popup(anchor ? anchor->mapToGlobal(anchor->rect().bottomLeft()) : window.mapToGlobal(window.rect().center()));
                    if (linked) {
                        menu->setDefaultAction(linked);
                        menu->setActiveAction(linked);
                    }
                } else if (mode == DraftMode::Open) {
                    if (!editor.isVisible() && matching && receipt.value("revision") == admitted.value("revision") &&
                        result.value("editor").isObject()) openEditor(result.value("editor").toObject(), receipt);
                    else notify(QObject::tr("Local draft changed. Reopen it."), 3500);
                } else if (mode == DraftMode::AutoSave || mode == DraftMode::SaveClose || mode == DraftMode::BeforeSend) {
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
                        const auto failure = QObject::tr("Local draft save could not be confirmed");
                        if (mode == DraftMode::AutoSave) editor.showError(failure);
                        else editor.finishSaving(failure);
                        continue;
                    }
                    editor.setDraftReceipt(receipt);
                    if (mode == DraftMode::AutoSave) {
                        if (!editor.deliveryUncertain()) editor.showError({});
                        continue;
                    }
                    editor.finishSaving({});
                    if (mode == DraftMode::BeforeSend) {
                        const auto login = std::exchange(pendingSubmit, QJsonValue{});
                        send("submit", login);
                    } else {
                        if (!receipt.value("uncertain").toBool()) mirrorDraft(receipt);
                        editor.accept();
                        notify(result.value("durability") == "platform-limited" ?
                            QObject::tr("Draft saved locally. Power loss may erase it.") :
                            QObject::tr("Draft saved on this device"), 3500);
                    }
                } else {
                    if (!result.value("deleted").toBool()) {
                        if (mode == DraftMode::Sent) {
                            editor.finishSaving({});
                            editor.accept();
                            notify(QObject::tr("Message sent; local draft deletion unconfirmed"),6000);
                        } else if (mode == DraftMode::ClearClose) editor.finishSaving(QObject::tr("Local draft deletion unconfirmed"));
                        else notify(QObject::tr("Local draft deletion unconfirmed"),6000);
                    } else {
                        mirrorDraft(admitted);
                        if (mode == DraftMode::ClearClose) {
                            editor.finishSaving({});
                            editor.done(QDialog::Rejected);
                            continue;
                        }
                        if (mode == DraftMode::Sent) {
                            editor.finishSaving({});
                            editor.accept();
                        }
                        notify(mode == DraftMode::Sent ? QObject::tr("Accepted by SMTP server") :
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
                clearNotice();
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
                        notify(retained ? QObject::tr("Message sent; local draft remains") :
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
                        if (!receipt->inlineStar)
                            MailSelection::restoreFailedBatch(*list, receipt->page, state, receipt->keys,
                                receipt->epoch, mailboxEpoch);
                    } else {
                        const QSignalBlocker block(list);
                        list->clearSelection();
                    }
                    pending(false);
                } else if ((responseOperation != "refresh" && responseOperation != "renew") || !state.value("rows").isArray()) {
                    // A stale selected index must not take focus or clear checks.
                    if (responseOperation == "read" && !readerSelectionMatches()) {
                        reading = false;
                        adjust();
                    }
                }
                // A failed refresh did not replace the current mailbox.
                // Keep its visible local selection/filter, but never dispatch
                // the queued message from an unsuccessful reply.
                notify(result["error"].toString(QObject::tr("Invalid mailbox response")));
                continue;
            }
            if (responseOperation == "read" || responseOperation == "renew") {
                const auto row = result.value("rows").toArray().at(result.value("selected").toInt(-1)).toObject();
                const auto owner = result.value("draftOwner").toObject();
                if (!row.isEmpty() && !matchesCursor(owner, row.value("key").toString())) {
                    pending(false);
                    continue;
                }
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
            if (switched && responseOperation != "maildir" && result.value("live").toBool()) {
                const auto owner = result.value("draftOwner").toObject();
                if (!owner.isEmpty()) {
                    auto roster = inboxAccounts;
                    int index = 0;
                    while (index < roster.size() && accountAt(index) != owner) ++index;
                    auto entry = roster.at(index).toObject();
                    entry["owner"] = owner;
                    entry["index"] = index;
                    entry["folders"] = result.value("folders");
                    entry["folder"] = result.value("folder");
                    if (index == roster.size()) roster.append(entry);
                    else roster.replace(index, entry);
                    setRoster(roster, index + 1);
                }
            }
            if (switched || responseOperation == "cache") {
                const auto owner = result.value("owner").toArray();
                const auto address = responseOperation == "connect" ? pendingAddress
                    : owner.at(0).toString() == "maildir" ? QString()
                    : result.value("signedIn").toString(owner.at(1).toString());
                accountAddress = address;
                avatarOwner = result.value("draftOwner").toObject();
                if (avatarOwner.isEmpty()) avatarOwner = {{"host",owner.at(0)},{"user",address}};
                connectAccount->setIcon(address.isEmpty() ? connectIcon : settings->accountIcon(avatarOwner));
                connectAccount->setToolTip(address.isEmpty() ? connectAccount->text() : address);
            }
            if (switched || (responseOperation == "cache" && inboxKey.isEmpty())) {
                unifiedMode = false;
                filter->clear();
            }
            if (!local && responseOperation == "cache" && !unifiedMode) appliedMoves.clear();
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
            const bool sameMailbox = !switched && MailSelection::sameScope(state, result);
            const bool sameMessage = readerMatchesState && sameMailbox && messageKey(state) == messageKey(result) &&
                state.value("body") == result.value("body") &&
                state.value("rich") == result.value("rich") &&
                (explicitRefresh || !plainMode || state.value("original").toObject().value("id") == result.value("original").toObject().value("id"));
            if (!sameMessage) plainMode = false;
            const bool rebuildFolders = !unifiedMode && (switched || responseOperation == "cache" ||
                state.value("folders") != result.value("folders"));
            if (!sameMailbox) ++mailboxEpoch;
            const bool preserveSelection = !unifiedMode && sameMailbox;

            QSet<QString> preservedKeys;
            if (preserveSelection && batchSelecting) {
                for (const auto &selected : MailSelection::rows(*list, state))
                    preservedKeys.insert(selected.value("key").toString());
            }
            const auto currentKey = preserveSelection && list->currentItem() ?
                list->currentItem()->data(MailSelection::StableKeyRole).toString() : QString();
            if (pages->currentWidget() == welcome || (switched && pages->currentWidget() == settings && !settings->currentAccountForm())) {
                pages->setCurrentWidget(split);
                list->setFocus();
            }
            if (removed(messageKey(result))) details->bind({}, {});
            else if (!sameMessage || state.value("headers") != result.value("headers") ||
                state.value("original") != result.value("original"))
                details->bind(result, accountAddress);
            state = result;
            if (explicitRefresh || switched) mailboxSync.start();
            if (!local && responseOperation == "cache" && !inboxKey.isEmpty()) {
                const auto key = std::exchange(inboxKey, QString());
                const auto before = state;
                QTimer::singleShot(0, &window, [&, before, key, epoch = mailboxEpoch] {
                    if (busy || epoch != mailboxEpoch || state != before ||
                        !matchesCursor(before.value("draftOwner").toObject(), key)) return;
                    for (const auto &row : before.value("rows").toArray())
                        if (row.toObject().value("key") == key) return send("read", row.toObject().value("id"));
                    notify(QObject::tr("Message changed. Refresh the inbox."), 5000);
                });
            } else if (!local && responseOperation == "cache" && (result.value("savedLogin").toBool() || result.value("liveConnection").toBool())) {
                const auto before = state;
                QTimer::singleShot(0, &window, [&, before] {
                    if (!busy && !batchSelecting && state == before && !reading) send("refresh");
                });
            }
            if (!local && result["previews"].toBool()) {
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
            if (!unifiedMode) for (auto value : state["folders"].toArray()) {
                auto folder = value.toObject();
                QString label = folder["name"].toString();
                if (folder["unread"].toInteger()) label += QString("   %1").arg(folder["unread"].toInteger());
                if (folder["stars"].toInteger()) label += QString("   ★ %1").arg(folder["stars"].toInteger());
                if (rebuildFolders) {
                    const auto icon = smallthingz::bettermail::folderIcon(folder["name"].toString(), app.palette());
                    folders->addItem(icon, label, folder["id"].toInteger());
                    folders->setItemData(folderIndex, label.toHtmlEscaped().prepend("<qt>").append("</qt>"), Qt::ToolTipRole);
                    folders->setItemData(folderIndex, label, Qt::AccessibleTextRole);
                    folders->setItemData(folderIndex, QSize(7 * unit, 2 * unit), Qt::SizeHintRole);
                }
                rail->setRowHidden(folderIndex, !settings->folderVisible(state.value("draftOwner").toObject(), folder));
                if (folder.value("id") == state.value("folder")) {
                    folders->setCurrentIndex(folderIndex);
                    rail->setCurrentIndex(folders->model()->index(folderIndex, 0));
                }
                ++folderIndex;
            }
            if (!unifiedMode) {
                mailboxName->setText(state["folders"].toArray().at(state["folder"].toInt()).toObject()["name"].toString());
            }
            const int feedOffset = list->verticalScrollBar()->value();
            const auto feedAnchor = (reuseRows || preserveSelection) ? MailSelection::captureScrollAnchor(*list) : MailSelection::ScrollAnchor{};
            const QSignalBlocker selectionUpdate(list);
            const QLocale listLocale;
            const auto listToday = QDate::currentDate();
            const bool previewPending = !unifiedMode && list->previewPending();
            bool previewsChanged = false;
            bool topologyChanged = MailSelection::reconcileRows(*list, oldRows, state["rows"].toArray(), reuseRows,
                [&](QListWidgetItem *item, const QJsonObject &row, bool changed) {
                if (changed) {
                    const auto previewText = snippet(row);
                    if (reuseRows && item->data(MailListPresentation::PreviewRole).toString() != previewText)
                        previewsChanged = true;
                    auto subject = row["subject"].toString().simplified();
                    if (subject.isEmpty()) subject = QObject::tr("(No subject)");
                    item->setData(MailListPresentation::NameRole, row.value("sender").toString().simplified());
                    item->setData(MailListPresentation::AddressRole, row.value("address").toString().trimmed());
                    item->setData(MailListPresentation::RawSubjectRole, subject);
                    item->setData(MailListPresentation::PreviewRole, previewText);
                    item->setData(MailListPresentation::TimestampRole, row.value("date").isDouble()
                        ? QVariant(row.value("date").toInteger()) : QVariant());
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
                    const auto key = row.value("key").toString();
                    const bool visible = !item->isHidden();
                    item->setSelected(visible && preservedKeys.contains(key));
                    if (visible && key == currentKey)
                        list->setCurrentItem(item, QItemSelectionModel::NoUpdate);
                } else if (row.value("id") == state.value("selected") && !item->isHidden()) list->setCurrentItem(item, QItemSelectionModel::NoUpdate);
            });
            if (!reuseRows || oldRows != state["rows"].toArray())
                topologyChanged |= MailPageOrder::apply(*list, settings->pageOrder());
            if (previewPending && !reuseRows && !currentKey.isEmpty() &&
                matchesCursor(state.value("draftOwner").toObject(), currentKey)) list->schedulePreview();
            if (!state.value("selected").isDouble() || removed(messageKey(state))) reading = false;
            else if (responseOperation == "read") reading = true;
            if (switched || (!unifiedMode && !preserveSelection)) batchSelecting = false;
            pending(false); // Update actions against the installed reader and selection.
            if ((reuseRows || preserveSelection) && (topologyChanged || previewsChanged)) {
                // New snippets and filter matches can move the top visible row.
                static_cast<QAbstractItemView *>(list)->doItemsLayout();
                MailSelection::restoreScrollAnchor(*list, feedAnchor, feedOffset);
            } else if ((explicitRefresh && preserveSelection) ||
                       ((responseOperation == "read" || changedFlag || result["warmed"].toBool()) && (!samePage || !reuseRows))) {
                // Content-only updates do not need a whole model relayout.
                if (!reuseRows) static_cast<QAbstractItemView *>(list)->doItemsLayout();
                list->verticalScrollBar()->setValue(feedOffset);
            }
            if (!sameMessage) {
                if (removed(messageKey(state))) clearReader();
                else {
                    reader->display(state);
                    readerMatchesState = true;
                    loadImages(false);
                }
            }
            adjust();
            if (compact && reading && responseOperation == "read") reader->setFocus();
            if (state.contains("error")) notify(state["error"].toString());
            // The refresh reply is fully installed; resolve the latest
            // admitted click using the new page's exact current stable key.
            // No queued command crosses an account/folder or hidden selection.
            if (queuedFolder) {
                const auto id = result.value("error").toString().isEmpty() ?
                    MailSelection::admitRefreshFolder(*queuedFolder, state, mailboxEpoch, mailboxVisible(), busy) : std::nullopt;
                if (id && core.state() == QProcess::Running) {
                    filter->clear();
                    send("folder", QJsonValue(*id));
                } else notify(QObject::tr("Folder change canceled. Choose the folder again."), 3500);
            } else if (queuedFlag) {
                const auto keys = result.value("error").toString().isEmpty() ?
                    MailSelection::admitRefreshFlag(*queuedFlag, state, MailSelection::rows(*list, state),
                        mailboxEpoch, mailboxVisible(), busy) : std::nullopt;
                if (keys && core.state() == QProcess::Running)
                    send("batch", {}, MailSelection::refreshFlagAction(*queuedFlag), *keys);
                else notify(QObject::tr("Flag change canceled. Select the messages again."), 3500);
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

            if (!editor.isVisible() && responseOperation == "read" && (state.value("savedLogin").toBool() || state.value("liveConnection").toBool()) && !activeRow().value("read").toBool(true)
                && state.value("owner").toArray().at(0).toString() != "maildir") {
                const auto before = state;
                QTimer::singleShot(350, &window, [&, before, epoch = mailboxEpoch] {
                    if (editor.isVisible() || !reading || busy || state != before || epoch != mailboxEpoch || pages->currentWidget() != split ||
                        !matchesCursor(state.value("draftOwner").toObject(), activeRow().value("key").toString())) return;
                    operation = "read";
                    pending(true);
                    resume({{"action","read"},{"id",state.value("selected")},{"folder",state.value("folder")},
                            {"key",activeRow().value("key")}});
                });
            }
        }
    };
    QObject::connect(&core, &QProcess::readyReadStandardOutput, [&] { receive({}); });
    QElapsedTimer lastRestart;
    auto stopped = [&](const QString &message) {
        cancelPreview(pageJob);
        warmPreview.stop();
        refreshTargets.clear();
        refreshAccount = -1;
        history.clear();
        afterMoves.reset();
        closing = false;
        undoTime.stop();
        undoSlot->setVisible(false);
        updateStatus();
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
        if (draftMode == DraftMode::SaveClose || draftMode == DraftMode::BeforeSend ||
            (draftMode == DraftMode::AutoSave && editor.draftToken() == autoSaveToken)) editor.markDraftSaveUncertain();
        draftMode = DraftMode::None;
        draftRequestOwner = {};
        draftRequestReceipt = {};
        pendingSubmit = {};
        discoverAccounts.stop();
        syncTimer.stop();
        queuedOwner.clear();queuedLocal.clear();queuedCredentialEdit=false;
        centeralImportQueue = {};
        automaticCredentialSyncStarted = false;
        accountFailures = 0;
        centeralImportOwner.clear();
        centeralImportActive = false;
        poll.stop();
        verifying.stop();
        cancelLogin->hide();
        updateStatus();
        // Keep cached navigation usable. Never replay a write whose
        // acknowledgement was lost when the worker exited.
        syncingInbox = false;
        offlineRead = {};
        inboxKey.clear();
        requested.clear();
        accountAttempt.clear();
        if (auto panel = static_cast<AccountForm *>(settings->currentAccountForm())) {
            panel->queued = false;
            panel->setConnecting(false);
            panel->report(message);
        }
        awaitingOwner = nullptr;
        busy = true;
        sender.reset();
        if (editor.isVisible()) {
            if (operation == "submit") editor.markUncertain();
            editor.finishSaving(operation == "submit" ? QObject::tr("Delivery uncertain. Check before resending.")
                                                       : QObject::tr("Service stopped. Copy edits before closing."));
            editor.buttons.button(QDialogButtonBox::Save)->setEnabled(false);
        }
        notify(message);
    };
    QObject::connect(&core, &QProcess::errorOccurred, [&](QProcess::ProcessError error) {
        if (error == QProcess::FailedToStart) {
            stopped(QObject::tr("Start mailbox worker: %1").arg(core.errorString()));
        } else if (error == QProcess::ReadError || error == QProcess::WriteError) {
            if (coreProtocolFailure.isEmpty())
                coreProtocolFailure = QObject::tr("Mailbox worker pipe: %1").arg(core.errorString());
            core.kill();
        }
    });
    QObject::connect(&core, &QProcess::finished, [&](int code, QProcess::ExitStatus status) {
        auto failure = std::exchange(coreProtocolFailure, QString{});
        if (failure.isEmpty()) failure = MailCoreProcess::exitFailure(core, code, status);
        if (failure.isEmpty()) failure = QObject::tr("Mailbox worker closed its command stream");
        stopped(operation.isEmpty() ? failure : QObject::tr("%1: %2").arg(operation, failure));
        if (!lastRestart.isValid() || lastRestart.elapsed() > 30000) {
            lastRestart.start();
            QTimer::singleShot(1000, &window, [&] {
                if (core.state() == QProcess::NotRunning && !editor.isVisible()) core.start();
            });
        }
    });
    QObject::connect(&core, &QProcess::started, [&] {
        coreProtocolFailure.clear();
        warmPreview.start();
        draftStorage.newCore(QStandardPaths::writableLocation(QStandardPaths::AppDataLocation),
                             QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation),
                             QDir::homePath());
        pending(false);
        if (!navigation.isEmpty()) {
            draftStorage.applyFirstCache(navigation);
            return resumeNavigation();
        }
        const auto path = QStandardPaths::writableLocation(QStandardPaths::CacheLocation);
        send("cache", launch.isEmpty() ? QJsonValue(QJsonValue::Null) : QJsonValue(false), path);
    });
    pending(true);
    if (unifiedMode) pages->setCurrentWidget(split);
    MailCoreProcess::start(core);
    adjust();
    window.show();
    auto widthConnection = QObject::connect(window.windowHandle(), &QWindow::widthChanged, adjust);
    // Another launch activates this mailbox. Keep explicit compose requests
    // until the current editor closes so a second link cannot replace a draft.
    QQueue<QString> launches;
    QTimer launchTimer;
    launchTimer.setInterval(100);
    QObject::connect(&launchTimer, &QTimer::timeout, &window, [&] {
        if (busy || closing || editor.isVisible() || QApplication::activeModalWidget() ||
            core.state() != QProcess::Running) return;
        const auto request = launchRequest(launches.dequeue());
        if (launches.isEmpty()) launchTimer.stop();
        operation = request.value("action").toString();
        pending(true);
        writeRequest(request);
    });
    instance.onLaunch = [&](const QString &arg) {
        auto target = QApplication::activeModalWidget();
        if (!target) target = editor.isVisible() && !arg.isEmpty() ? static_cast<QWidget *>(&editor) : &window;
        if (target->isMinimized()) target->showNormal();
        target->raise();
        target->activateWindow();
        if (arg.isEmpty()) return;
        launches.enqueue(arg);
        launchTimer.start();
    };
    int result = app.exec();
    app.deferQuit = {};
    instance.onLaunch = {};
    cancelPreview(pageJob);
    stopPreview();
    // The event loop is gone. Reap any canceled children before their parent.
    for (auto job : window.findChildren<QProcess *>(QString(), Qt::FindDirectChildrenOnly)) {
        job->disconnect();
        if (job->state() != QProcess::NotRunning) {
            job->kill();
            job->waitForFinished(500);
        }
    }
    list->onScheduled = {};
    inboxRows->onScheduled = {};
    window.deferClose = {};
    settings->onPageOrder = {};
    settings->onListChange = {};
    settings->onTextSize = {};
    forwardRefresh = {};
    formatRefresh = {};
    reader->onPrintReadinessChanged = {};
    printRefresh = {};
    QObject::disconnect(widthConnection);
    cancelPreview(imageJob);
    core.disconnect();
    core.closeWriteChannel();
    if (!core.waitForFinished(1000)) core.kill();
    return result;
}
