#include "composer.hpp"
#include "attachments.hpp"
#include "mail_selection.hpp"
#include "warm_preview.hpp"
#include "list_presentation.hpp"
#include <optional>
#include "draft_storage.hpp"
#include "details.hpp"
#include "settings.hpp"
#include "desktop_layout.hpp"
#include "reader.hpp"
#include <QSaveFile>
#include <QPrintDialog>
#include <QPrinter>
#include <QStandardPaths>
#include <limits>
#ifdef HAVE_KWALLET
#include <KWallet>
#include <QCryptographicHash>

// Unlock only for a requested reconnect or after a successful manual sign-in.
static void accountWallet(QWidget *window, QJsonArray owner, QJsonObject login,
                          std::function<void(QJsonObject)> done) {
    using KWallet::Wallet;
    const QString folder = "smallthingz.bettermail";
    const auto key = QString::fromLatin1(QCryptographicHash::hash(
        QJsonDocument(owner).toJson(QJsonDocument::Compact), QCryptographicHash::Sha256).toHex());
    const auto name = Wallet::NetworkWallet();
    const bool save = login.contains("password");
    if (!save && Wallet::keyDoesNotExist(name, folder, key)) return done(login);
    auto wallet = Wallet::openWallet(name, window->winId(), Wallet::Asynchronous);
    if (!wallet) return done({});
    wallet->setParent(window);
    QObject::connect(wallet, &Wallet::walletOpened, window, [=](bool opened) {
        wallet->deleteLater();
        if (!opened || !(wallet->setFolder(folder) ||
            (save && wallet->createFolder(folder) && wallet->setFolder(folder)))) return done({});
        if (save) {
            const auto record = QString::fromUtf8(QJsonDocument(login).toJson(QJsonDocument::Compact));
            return done(wallet->writePassword(key, record) == 0 ? login : QJsonObject{});
        }
        if (!login.isEmpty()) {
            if (wallet->removeEntry(key) != 0) return done({});
            return done(login);
        }
        QString record;
        if (wallet->readPassword(key, record) != 0) return done({});
        const auto saved = QJsonDocument::fromJson(record.toUtf8()).object();
        // Never combine a password with host or username supplied by the cache.
        if (owner != QJsonArray{saved.value("host"), saved.value("user")} ||
            !saved.value("password").isString()) return done({});
        done(saved);
    });
}
#endif
#ifdef HAVE_KCOLORSCHEME
#include <KColorScheme>
#include <KConfigGroup>
#include <KSharedConfig>

static void followDesktop(QApplication &app, MailSettings *settings) {
    // MyWM's generic Qt backend doesn't import the desktop's KDE palette.
    const auto theme = qEnvironmentVariable("QT_QPA_PLATFORMTHEME");
    if (!qEnvironmentVariable("XDG_CURRENT_DESKTOP").split(':').contains("mywm", Qt::CaseInsensitive)
        || (!theme.isEmpty() && !(theme == "xdgdesktopportal" && theme == qEnvironmentVariable("MYWM_QT_THEME_DEFAULT"))))
        return;

    const auto path = QStandardPaths::writableLocation(QStandardPaths::GenericConfigLocation) + "/kdeglobals";
    auto files = new QFileSystemWatcher(&app);
    auto timer = new QTimer(files);
    timer->setSingleShot(true);
    timer->setInterval(100);
    auto apply = [files, path, settings, native = settings->desktopPalette(), icons = QIcon::themeName()] {
        if (!files->files().contains(path) && QFile::exists(path)) files->addPath(path);
        auto config = KSharedConfig::openConfig(path, KConfig::SimpleConfig);
        config->reparseConfiguration();
        auto palette = config->hasGroup("Colors:Window") ? KColorScheme::createApplicationPalette(config) : native;
        settings->setDesktopPalette(palette);
        QIcon::setThemeName(config->group("Icons").readEntry("Theme", icons));
    };
    files->addPath(QFileInfo(path).absolutePath());
    QObject::connect(files, &QFileSystemWatcher::fileChanged, timer, [timer] { timer->start(); });
    QObject::connect(files, &QFileSystemWatcher::directoryChanged, timer, [files, timer, path] {
        if (!files->files().contains(path) && QFile::exists(path)) timer->start();
    });
    QObject::connect(timer, &QTimer::timeout, settings, apply);
    apply();
}
#endif

// Keep selection, hover and focus painting in the active desktop style.
class MessageRow final : public QStyledItemDelegate {
    const MailSettings &settings;
public:
    MessageRow(QObject *parent, const MailSettings &prefs) : QStyledItemDelegate(parent), settings(prefs) {}
    QSize sizeHint(const QStyleOptionViewItem &o, const QModelIndex &) const override {
        const int h = o.fontMetrics.lineSpacing();
        return {0, (2 + settings.previewLines()) * (h + 1) + 2 * qMax(2, h / 5)};
    }
    void paint(QPainter *p, const QStyleOptionViewItem &option, const QModelIndex &index) const override {
        auto o = option;
        initStyleOption(&o, index);
        const auto sender = index.data(MailListPresentation::SenderRole).toString();
        const auto subject = index.data(MailListPresentation::SubjectRole).toString();
        const auto stamp = index.data(MailListPresentation::StampRole).toString();
        const auto preview = index.data(MailListPresentation::PreviewRole).toString();
        o.text.clear();
        o.widget->style()->drawControl(QStyle::CE_ItemViewItem, &o, p, o.widget);
        p->save();
        p->setClipRect(o.rect);
        const int h = option.fontMetrics.lineSpacing();
        const int inset = qMax(3, h / 3), vertical = qMax(2, h / 5);
        auto area = o.rect.adjusted(inset, vertical, -inset, -vertical);
        const bool selected = o.state & QStyle::State_Selected;
        const auto ink = o.palette.color(selected ? QPalette::HighlightedText : QPalette::Text);
        const auto muted = o.palette.color(selected ? QPalette::HighlightedText : QPalette::PlaceholderText);
        auto visual = [&](QRect r) { return QStyle::visualRect(o.direction, o.rect, r); };
        p->setFont(o.font);
        if (preview.isEmpty()) area.translate(0, settings.previewLines() * (h + 1) / 2);
        if (settings.avatars() && area.width() >= 15*h) {
            const QRect avatar = visual({area.left(), area.top(), 2*h, 2*h});
            p->setRenderHint(QPainter::Antialiasing);
            p->setPen(Qt::NoPen);
            p->setBrush(o.palette.brush(selected ? QPalette::Base : QPalette::Highlight));
            p->drawEllipse(avatar);
            p->setPen(o.palette.color(selected ? QPalette::Text : QPalette::HighlightedText));
            p->drawText(avatar, Qt::AlignCenter, sender.left(1).toUpper());
            area.adjust(3*h, 0, 0, 0);
        }
        auto line = [&](QRect box, QString text, QColor color) {
            p->setPen(color);
            p->drawText(visual(box), Qt::AlignVCenter | Qt::AlignLeading,
                        p->fontMetrics().elidedText(text, Qt::ElideRight, box.width()));
        };
        auto row = [&](int n) { return QRect(area.left(), area.top()+n*(h+1), area.width(), h+1); };
        const int dateShare = settings.dateMode() == MailListPresentation::DateMode::Contextual ? 3 : 2;
        const int space = stamp.isEmpty() ? 0 : qMax(0, qMin(area.width()/dateShare, option.fontMetrics.horizontalAdvance(stamp)+2));
        line(row(0).adjusted(0, 0, -(space ? space + h/2 : 0), 0), settings.senderFirst() ? sender : subject, ink);
        p->setFont(option.font);
        if (space) line(row(0).adjusted(area.width()-space, 0, 0, 0), stamp, muted);
        line(row(1), settings.senderFirst() ? subject : sender, ink);
        if (settings.previewLines() && !preview.isEmpty() && area.width() > 0) {
            QTextLayout text(preview, option.font);
            QTextOption wrap;
            wrap.setWrapMode(QTextOption::WrapAtWordBoundaryOrAnywhere);
            text.setTextOption(wrap);
            text.beginLayout();
            for (int i = 0; i < settings.previewLines(); ++i) {
                auto segment = text.createLine();
                if (!segment.isValid()) break;
                segment.setLineWidth(area.width());
                const auto length = i + 1 == settings.previewLines() ? -1 : segment.textLength();
                line(row(2 + i), preview.mid(segment.textStart(), length).trimmed(), muted);
            }
            text.endLayout();
        }
        p->restore();
    }
};

class MailSplitter final : public QSplitter {
    class Handle final : public QSplitterHandle {
    public:
        explicit Handle(QSplitter *owner) : QSplitterHandle(Qt::Horizontal, owner) {
            setFocusPolicy(Qt::StrongFocus);
            setAccessibleName(tr("Resize pane"));
            setToolTip(tr("Resize with Left or Right"));
        }
        void keyPressEvent(QKeyEvent *event) override {
            if (event->key() != Qt::Key_Left && event->key() != Qt::Key_Right)
                return QSplitterHandle::keyPressEvent(event);
            int step = fontMetrics().height();
            moveSplitter(x() + (event->key() == Qt::Key_Right ? step : -step));
        }
    };
    QSplitterHandle *createHandle() override { return new Handle(this); }
};

// Render the same envelope as the launcher, including on desktops without KDE SVG recoloring.
class MailLogo final : public QLabel {
public:
    MailLogo() { updateIcon(); }
protected:
    void changeEvent(QEvent *event) override {
        QLabel::changeEvent(event);
        if (event->type() == QEvent::PaletteChange || event->type() == QEvent::FontChange)
            updateIcon();
    }
private:
    void updateIcon() {
        QFile source(":/launcher.svg");
        auto svg = source.open(QIODevice::ReadOnly) ? source.readAll() : QByteArray{};
        svg.replace("class=\"ColorScheme-Background\" fill=\"currentColor\"", "fill=\"" + palette().window().color().name().toLatin1() + "\"")
           .replace("class=\"ColorScheme-Highlight\" fill=\"currentColor\"", "fill=\"" + palette().highlight().color().name().toLatin1() + "\"")
           .replace("class=\"ColorScheme-Text\" fill=\"currentColor\"", "fill=\"" + palette().windowText().color().name().toLatin1() + "\"");
        QBuffer buffer(&svg);
        buffer.open(QIODevice::ReadOnly);
        QImageReader reader(&buffer, "svg");
        reader.setScaledSize(QSize(512, 512));
        auto image = reader.read();
        QIcon icon;
        if (image.isNull()) icon = QIcon::fromTheme("mail-client");
        else for (int size : {16, 24, 32, 48, 64, 128, 256, 512})
            icon.addPixmap(QPixmap::fromImage(image.scaled(size, size, Qt::KeepAspectRatio, Qt::SmoothTransformation)));
        QApplication::setWindowIcon(icon);
        const int side = 4 * fontMetrics().height();
        setPixmap(icon.pixmap(QSize(side, side), devicePixelRatioF()));
    }
};

static QIcon accountAvatar(const QString &email) {
    // Match NativeMailDrawer's Kotlin String.hashCode over normalized UTF-16.
    static constexpr struct { QRgb fill, ink; } tones[] = {
        {0xffD4E6FF, 0xff204E82},
        {0xffD0EFEA, 0xff145A53},
        {0xffFBE2CB, 0xff7C421C},
        {0xffE6DEFA, 0xff513B82},
        {0xffF9DCE5, 0xff80314F},
        {0xffD9EDD1, 0xff335F2A},
        {0xffF7E9BE, 0xff675011},
        {0xffD3EDF9, 0xff1B546D},
        {0xffF3DEF7, 0xff6B3872},
        {0xffFADDD6, 0xff843E30},
        {0xffE4E6FB, 0xff3D4682},
        {0xffDCE9DF, 0xff345942},
    };
    const auto key = email.trimmed().toLower();
    quint32 hash = 0;
    for (QChar c : key) hash = 31u * hash + c.unicode();
    const auto tone = tones[(hash & 0x7fffffffu) % std::size(tones)];
    QTextBoundaryFinder letters(QTextBoundaryFinder::Grapheme, key);
    letters.toNextBoundary();
    const auto initials = key.left(letters.toNextBoundary()).toUpper();
    QPixmap pixmap(96, 96);
    pixmap.fill(Qt::transparent);
    QPainter painter(&pixmap);
    painter.setRenderHint(QPainter::Antialiasing);
    painter.setPen(QPen(QColor::fromRgba((tone.ink & 0xffffffu) | 0x28000000u), 3));
    painter.setBrush(QColor::fromRgb(tone.fill));
    painter.drawEllipse(QRectF(1.5, 1.5, 93, 93));
    auto font = QApplication::font();
    font.setPixelSize(38);
    font.setWeight(QFont::Medium);
    painter.setFont(font);
    painter.setPen(QColor::fromRgb(tone.ink));
    painter.drawText(pixmap.rect(), Qt::AlignCenter, initials);
    painter.end();
    return QIcon(pixmap);
}

int main(int argc, char **argv) {
    QApplication app(argc, argv);
    app.setApplicationName("BetterMail");
    app.setDesktopFileName("smallthingz.bettermail");
    auto settings = new MailSettings;
#ifdef HAVE_KCOLORSCHEME
    followDesktop(app, settings);
#endif
    QMainWindow window;
    window.setWindowTitle("BetterMail");
    window.resize(QSize(1120, 720).boundedTo(window.screen()->availableGeometry().size() * 0.92));
    const int unit = window.fontMetrics().height();
    auto bar = window.addToolBar(QObject::tr("Mailbox"));
    bar->setMovable(false);
    bar->setIconSize(QSize(unit + 4, unit + 4));
    bar->setContentsMargins(4, 2, 4, 2);
    bar->setToolButtonStyle(Qt::ToolButtonIconOnly);
    auto action = [&](QString name, QStyle::StandardPixmap icon, QString label, QKeySequence key) {
        auto a = bar->addAction(QIcon::fromTheme(name, app.style()->standardIcon(icon)), label);
        a->setShortcut(key);
        return a;
    };
    auto back = action("go-previous", QStyle::SP_ArrowBack, QObject::tr("Messages"), QKeySequence("Alt+Left"));
    auto connectAccount = action("network-connect", QStyle::SP_DriveNetIcon, QObject::tr("Connect account"), QKeySequence("Ctrl+I"));
    const auto connectIcon = connectAccount->icon();
    QString pendingAddress, accountAddress;
    auto directory = action("folder-open", QStyle::SP_DirOpenIcon, QObject::tr("Open Maildir"), QKeySequence("Ctrl+M"));
    auto refresh = action("view-refresh", QStyle::SP_BrowserReload, QObject::tr("Refresh"), QKeySequence::Refresh);
    bar->addSeparator();
    auto compose = action("mail-message-new", QStyle::SP_FileIcon, QObject::tr("Compose"), QKeySequence::New);
    auto localDrafts = action("mail-folder-drafts", QStyle::SP_DirIcon, QObject::tr("Local drafts"), {});
    for (auto command : {connectAccount, compose}) {
        auto button = qobject_cast<QToolButton *>(bar->widgetForAction(command));
        button->setToolButtonStyle(Qt::ToolButtonTextBesideIcon);
    }
    auto preferences = action("configure", QStyle::SP_FileDialogDetailedView, QObject::tr("Settings"), QKeySequence("Ctrl+,"));
    auto spacer = new QWidget;
    spacer->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Preferred);
    bar->addWidget(spacer);
    auto reply = action("mail-reply-sender", QStyle::SP_ArrowBack, QObject::tr("Reply"), QKeySequence("Ctrl+R"));
    auto replyAll = action("mail-reply-all", QStyle::SP_ArrowBack, QObject::tr("Reply all"), QKeySequence("Ctrl+Shift+R"));
    auto forward = action("mail-forward", QStyle::SP_ArrowForward, QObject::tr("Forward as text"), QKeySequence("Ctrl+Shift+F"));
    auto forwardAttachment = action("mail-attachment", QStyle::SP_FileLinkIcon, QObject::tr("Forward original as attachment…"), {});
    forwardAttachment->setToolTip(QObject::tr("Forward the original message, including its headers and attachments"));
    forwardAttachment->setVisible(false);
    bar->addSeparator();
    auto star = action("starred", QStyle::SP_DialogYesButton, QObject::tr("Star"), QKeySequence("Ctrl+Shift+S"));
    star->setCheckable(true);
    if (!QIcon::hasThemeIcon("starred"))
        qobject_cast<QToolButton *>(bar->widgetForAction(star))->setToolButtonStyle(Qt::ToolButtonTextOnly);
    auto seen = action("mail-mark-unread", QStyle::SP_MessageBoxInformation, QObject::tr("Mark unread"), QKeySequence("Ctrl+U"));
    auto refile = action("folder-move", QStyle::SP_DirOpenIcon, QObject::tr("Move to…"), QKeySequence("Ctrl+Shift+M"));
    auto copyTo = action("folder-copy", QStyle::SP_FileDialogNewFolder, QObject::tr("Copy to…"), QKeySequence("Ctrl+Shift+C"));
    bar->addSeparator();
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

    auto split = new MailSplitter;
    auto pages = new QStackedWidget;
    window.setCentralWidget(pages);
    auto welcome = new QWidget;
    auto start = new QVBoxLayout(welcome);
    start->setSpacing(window.fontMetrics().height());
    start->addStretch();
    auto logo = new MailLogo;
    start->addWidget(logo, 0, Qt::AlignHCenter);
    auto title = new QLabel(app.applicationName());
    auto font = window.font();
    font.setWeight(QFont::DemiBold);
    font.setPixelSize(window.fontMetrics().height() * 2);
    title->setFont(font);
    title->setAlignment(Qt::AlignCenter);
    start->addWidget(title);
    for (auto command : {connectAccount, directory, compose, localDrafts, preferences}) {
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
    pages->addWidget(split);
    pages->addWidget(settings);
    bar->hide();
    bar->setContextMenuPolicy(Qt::PreventContextMenu);
    auto sidebar = new QWidget;
    sidebar->setAutoFillBackground(true);
    sidebar->setBackgroundRole(QPalette::AlternateBase);
    auto sideLayout = new QVBoxLayout(sidebar);
    sideLayout->setContentsMargins(4, 4, 4, 4);
    sideLayout->setSpacing(3);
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
    filter->setMinimumHeight(unit + 6);
    folders->setMinimumHeight(unit + 6);
    if (QIcon::hasThemeIcon("edit-find"))
        filter->addAction(QIcon::fromTheme("edit-find"), QLineEdit::LeadingPosition);
    controls->addWidget(folders, 2);
    controls->addWidget(filter, 3);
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
    list->setItemDelegate(new MessageRow(list, *settings));
    auto reader = new MessageReader;
    reader->setReadOnly(true);
    reader->setAccessibleName(QObject::tr("Message"));
    reader->setFrameShape(QFrame::NoFrame);
    reader->document()->setDocumentMargin(1.4 * unit);
    reader->setTabChangesFocus(true);
    reader->setWordWrapMode(QTextOption::WrapAtWordBoundaryOrAnywhere);
    layout->addWidget(list);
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
        const bool showReader = compact && reading;
        const bool focusReader = showReader && feed->isVisible() &&
            (containsFocus(feed, focused) || containsFocus(rail, focused));
        const bool focusFeed = compact && !reading &&
            (containsFocus(readerPane, focused) || containsFocus(rail, focused));
        const bool focusRail = restore && containsFocus(folders, focused);
        back->setVisible(showReader);
        sidebar->setVisible(!compact);
        folders->setVisible(compact);
        feed->setVisible(!showReader);
        const bool showPane = !compact || reading;
        if (!showPane && !readerPane->isHidden()) details->retireView();
        readerPane->setVisible(showPane);
        if (restore) split->setSizes(preferred);
        if (forwardRefresh) forwardRefresh();
        if (formatRefresh) formatRefresh();
        if (printRefresh) printRefresh();
        if (focusReader) reader->setFocus();
        if (focusFeed) list->setFocus();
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
        list->setFocus();
    });
    auto find = new QShortcut(QKeySequence::Find, &window);
    QObject::connect(find, &QShortcut::activated, [&] {
        if (!split->isVisible() || !filter->isEnabled()) return;
        reading = false;
        adjust();
        filter->setFocus();
        filter->selectAll();
    });
    QProcess core;
    QJsonObject state;
    bool plainMode = false;
    quint64 mailboxEpoch = 0; // Account/folder replacement may return an identical-looking page.
    std::optional<MailSelection::RefreshReadReceipt> refreshRead;
    MailSelection::RefreshReadVisibility refreshVisibility(window, *list, refreshRead);
    const auto mailboxVisible = [&] {
        return pages->currentWidget() == split && MailSelection::mailboxActuallyVisible(window, *list);
    };
    const auto retireDepartedRead = [&] {
        if (refreshRead) MailSelection::retireDepartedRefreshRead(refreshRead, MailSelection::rows(*list, state));
    };
    QPointer<QWidget> previousFocus;
    QObject::connect(preferences, &QAction::triggered, [&] {
        if (pages->currentWidget() == settings) return;
        previousFocus = app.focusWidget();
        bar->hide();
        pages->setCurrentWidget(settings);
        settings->openFor(accountAddress.isEmpty() ? (state.isEmpty() ? QObject::tr("Not connected") : QObject::tr("Maildir"))
                                                   : accountAddress);
    });
    QObject::connect(settings->back, &QPushButton::clicked, [&] {
        const bool mailbox = !state.isEmpty();
        pages->setCurrentWidget(mailbox ? static_cast<QWidget *>(split) : welcome);
        bar->setVisible(mailbox);
        if (mailbox) adjust(); // A refresh may have completed while settings hid the reader.
        if (previousFocus && previousFocus->isVisible()) previousFocus->setFocus();
    });
    for (const auto &key : {QKeySequence(Qt::Key_Escape), QKeySequence("Alt+Left")}) {
        auto leave = new QShortcut(key, settings);
        leave->setContext(Qt::WidgetWithChildrenShortcut);
        QObject::connect(leave, &QShortcut::activated, settings->back, &QPushButton::click);
    }
    QProcess *imageJob = nullptr;
    auto loadImages = [&](bool enabled) {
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
            const bool missing = result.value("missing").toBool() || html.isEmpty();
            images->setVisible(missing);
            if (enabled && missing)
                window.statusBar()->showMessage(QObject::tr("Some images could not be loaded."), 3500);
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
    QJsonObject login, offlineRead;
    const auto launch = app.arguments().value(1);
    auto launchRequest = [&] {
        if (launch == "--compose") return QJsonObject{{"action", "compose"}};
        if (launch.startsWith("mailto:", Qt::CaseInsensitive))
            return QJsonObject{{"action", "mailto"}, {"path", launch}};
        return QJsonObject{{"action", "maildir"}, {"path", launch}};
    };
    bool busy = false;
    MailPreview::Warm warmPreview;
    QTimer poll;
    poll.setSingleShot(true);
    auto cancelLogin = new QPushButton(QObject::tr("Cancel sign-in"), &window);
    window.statusBar()->addPermanentWidget(cancelLogin);
    cancelLogin->hide();
    auto continueLogin = [&](const QString &command) {
        operation = command;
        cancelLogin->setEnabled(false);
        core.write(QJsonDocument(QJsonObject{{"action", command}}).toJson(QJsonDocument::Compact) + '\n');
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
        print->setEnabled(!value && visible && reader->printReady());
    };
    auto pending = [&](bool value) {
        busy = value;
        const bool localPresentation = MailSelection::mailboxPresentationAvailable(value, operation, state);
        for (auto command : {connectAccount, directory}) command->setEnabled(!value);
        preferences->setEnabled(localPresentation);
        folders->setEnabled(!value);
        rail->setAttribute(Qt::WA_TransparentForMouseEvents, value);
        filter->setEnabled(localPresentation);
        list->setAttribute(Qt::WA_TransparentForMouseEvents, !localPresentation);
        refresh->setEnabled(!value && state.value("rows").isArray());
        compose->setEnabled(!value);
        localDrafts->setVisible(!state.value("draftOwner").toObject().isEmpty());
        localDrafts->setEnabled(!value && localDrafts->isVisible());
        const auto selected = MailSelection::rows(*list, state);
        const bool hasSelection = !selected.isEmpty();
        const bool readerSelected = MailSelection::matchesReader(selected, activeRow());
        for (auto control : {star, seen}) {
            control->setVisible(hasSelection);
            control->setEnabled(!value && hasSelection);
        }
        refile->setVisible(hasSelection && state.value("folders").toArray().size() > 1);
        const auto current = folderName(state.value("folders").toArray().at(state.value("folder").toInt(-1)).toObject());
        copyTo->setVisible(refile->isVisible());
        copyTo->setEnabled(!value && copyTo->isVisible());
        updatePrint(readerSelected, value);
        archive->setVisible(hasSelection && !archives.contains(current) && !destination(archives).isEmpty());
        spam->setVisible(hasSelection && !junk.contains(current) && !destination(junk).isEmpty());
        archive->setEnabled(!value && archive->isVisible());
        spam->setEnabled(!value && spam->isVisible());
        trash->setVisible(hasSelection && !bins.contains(current) && state.value("trash").toBool());
        refile->setEnabled(!value && refile->isVisible());
        trash->setEnabled(!value && trash->isVisible());
        original->setVisible(readerSelected && state.value("original").toObject().contains("id"));
        original->setEnabled(!value && original->isVisible());
        files->setVisible(readerSelected && !state.value("files").toArray().isEmpty());
        files->setEnabled(!value && files->isVisible());
        updateFormat(readerSelected, value);
        images->setEnabled(!value && readerSelected && !plainMode);
        if (plainMode) images->setVisible(false);
        details->setEnabled(!value && readerSelected);
        const bool allStarred = MailSelection::allFlagged(selected, "star");
        star->setText(allStarred ? QObject::tr("Remove star") : QObject::tr("Star"));
        star->setChecked(allStarred);
        star->setIconText(allStarred ? QStringLiteral("★") : QStringLiteral("☆"));
        seen->setText(MailSelection::allFlagged(selected, "read") ? QObject::tr("Mark unread") : QObject::tr("Mark read"));
        reply->setVisible(readerSelected && state.value("reply").toBool());
        replyAll->setVisible(readerSelected && !state.value("replyAllFields").toObject().isEmpty() &&
                            state.value("replyAllFields") != state.value("replyFields"));
        reply->setText(replyAll->isVisible() ? QObject::tr("Reply to sender") : QObject::tr("Reply"));
        replyAll->setEnabled(!value && replyAll->isVisible());
        forward->setVisible(readerSelected);
        forward->setEnabled(!value && readerSelected);
        updateForwardAttachment(readerSelected,value);
        older->setVisible(state.value("older").toBool());
        newer->setVisible(state.value("newer").toBool());
        reply->setEnabled(!value && reply->isVisible());
        older->setEnabled(!value && state.value("older").toBool());
        newer->setEnabled(!value && state.value("newer").toBool());
        if (value) window.statusBar()->showMessage(QObject::tr("Loading…"));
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
    QObject::connect(filter, &QLineEdit::textChanged, [&](const QString &query) {
        {
            const QSignalBlocker block(list);
            for (int i = 0; i < list->count(); ++i) {
                auto item = list->item(i);
                const bool hidden = !item->text().contains(query, Qt::CaseInsensitive);
                if (hidden) item->setSelected(false);
                item->setHidden(hidden);
            }
        }
        retireDepartedRead();
        if (core.state() == QProcess::Running) pending(busy);
    });
    settings->onListChange = [&](bool relabel, bool relayout) {
        if (relabel) {
            const QSignalBlocker block(list);
            const QLocale locale;
            const auto today = QDate::currentDate();
            for (int i = 0; i < list->count(); ++i) {
                auto *item = list->item(i);
                MailListPresentation::refresh(*item, settings->correspondentNames(), settings->dateMode(),
                    settings->senderFirst(), locale, today);
                const bool hidden = !item->text().contains(filter->text(), Qt::CaseInsensitive);
                if (hidden) item->setSelected(false);
                item->setHidden(hidden);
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
    auto resume = [&](QJsonObject request) {
        const auto owner = state.value("owner").toArray();
        if (owner.at(0).toString() == "maildir") {
            pending(false);
            window.statusBar()->showMessage(QObject::tr("Offline. Open Maildir to reconnect."));
            if (request.value("action") != "read") directory->trigger();
            return;
        }
        auto reconnect = [&, request](QJsonObject saved) {
            if (core.state() != QProcess::Running) return;
            if (saved.isEmpty()) {
                pending(false);
                window.statusBar()->showMessage(QObject::tr("Offline. Choose Connect account to sign in."));
                if (request.value("action") != "read") connectAccount->trigger();
                return;
            }
            writeRequest({{"action", "resume"}, {"id", saved}, {"changes", request}});
        };
#ifdef HAVE_KWALLET
        accountWallet(&window, owner, {}, reconnect);
#else
        reconnect({});
#endif
    };
    DraftStorageStartup draftStorage;
    struct BatchReceipt { QJsonObject page; QJsonArray keys; quint64 epoch; };
    std::optional<BatchReceipt> batchReceipt;
    // Leaving the mailbox or compact reader cancels an outstanding click.
    QObject::connect(pages, &QStackedWidget::currentChanged, [&] { refreshRead.reset(); });
    QObject::connect(back, &QAction::triggered, [&] { refreshRead.reset(); });
    std::optional<MailDetails::HeaderReceipt> headerReceipt, forwardReceipt, formatReceipt;
    auto send = [&](QString command, QJsonValue id = QJsonValue(), QString path = QString(), QJsonArray batchKeys = {}) {
        if (busy || core.state() != QProcess::Running ||
            (command == "batch" && (batchKeys.isEmpty() || batchKeys != MailSelection::keys(MailSelection::rows(*list, state))))) return;
        operation = command;
        refreshRead.reset();
        if (command == "batch") batchReceipt = BatchReceipt{state, batchKeys, mailboxEpoch};
        else batchReceipt.reset();
        if (command != "message-source" || path != "headers") headerReceipt.reset();
        if (command != "message-source" || path != "forward-attachment") forwardReceipt.reset();
        if (command != "message-source" || path != "plain") formatReceipt.reset();
        pending(true);
        QJsonObject request{{"action", command}, {"id", id}, {"path", path}, {"folder", state.value("folder")}};
        if (command == "cache") draftStorage.applyFirstCache(request);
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
    enum class DraftMode { None, List, Open, SaveClose, Discard, BeforeSend, Sent };
    DraftMode draftMode = DraftMode::None;
    QJsonObject draftRequestOwner, draftRequestReceipt;
    QJsonValue pendingSubmit;
    auto openEditor = [&](const QJsonObject &fields, const QJsonObject &receipt = QJsonObject{}) {
        if (!editor.edit(fields, state.value("draftOwner").toObject(), receipt))
            window.statusBar()->showMessage(QObject::tr("Composer attachment data is invalid"), 3500);
    };
    auto beginDraft = [&](DraftMode mode, const QJsonObject &owner, const QJsonObject &receipt = QJsonObject{}) {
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
    auto submitEditor = [&](const QJsonValue &login) {
        if (editor.draftSaveUnconfirmed()) {
            editor.finishSaving(QObject::tr("Local draft save unconfirmed. Save again or reopen Local drafts before sending."));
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
        if (!beginDraft(DraftMode::SaveClose, editor.draftOwner(), editor.draftReceipt()))
            editor.finishSaving(QObject::tr("Local drafts unavailable for this account"));
    };
    editor.discardLocal = [&] {
        if (!beginDraft(DraftMode::Discard, editor.draftOwner(), editor.draftReceipt()))
            editor.finishSaving(QObject::tr("Local draft could not be discarded"));
    };
    QObject::connect(localDrafts, &QAction::triggered, [&] {
        beginDraft(DraftMode::List, state.value("draftOwner").toObject());
    });
    QString savePath;
    QJsonObject requestedFile;
    auto visibleReaderSelected = [&] {
        return MailDetails::readerVisible(*pages, *split, *readerPane) && readerSelectionMatches();
    };
    details->onCompose = [&](const QString &address) {
        if (!busy && visibleReaderSelected() && !address.isEmpty())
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
        if (busy || !visibleReaderSelected()) return;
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
            busy || !visibleReaderSelected() || !reader->admitsPrint(*document)) {
            window.statusBar()->showMessage(QObject::tr("Message or selection changed. Review it and print again."), 5000);
            return;
        }
        reader->print(&printer);
    });
    auto transferMessage = [&](QAction *command) {
        const auto selected = MailSelection::rows(*list, state);
        if (busy || selected.isEmpty()) return;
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
        const bool starred = std::any_of(selected.cbegin(), selected.cend(),
            [](const auto &row) { return row.value("star").toBool(); });
        bool confirmed = true;
        if (!copy && (starred || toTrash || junk.contains(folderName(target)) || bins.contains(folderName(target)))) {
            const auto folder = toTrash ? QObject::tr("Trash") : target.value("name").toString();
            const auto question = selected.size() == 1 ?
                (starred ? QObject::tr("Move this starred message to %1?") : QObject::tr("Move this message to %1?")).arg(folder) :
                (starred ? QObject::tr("Move %1 selected messages, including starred messages, to %2?") :
                    QObject::tr("Move %1 selected messages to %2?")).arg(selected.size()).arg(folder);
            QMessageBox confirm(QMessageBox::Question, QObject::tr("Move message"), question,
                                QMessageBox::Cancel, &window);
            confirm.setTextFormat(Qt::PlainText);
            auto move = confirm.addButton(QObject::tr("Move"), QMessageBox::AcceptRole);
            confirm.setDefaultButton(QMessageBox::Cancel);
            confirm.exec();
            confirmed = confirm.clickedButton() == move;
        }
        if (!confirmed) return;
        if (busy || !MailSelection::admitBatch(origin, state, keys, MailSelection::rows(*list, state), confirmed,
            entryEpoch, mailboxEpoch)) {
            window.statusBar()->showMessage(QObject::tr("Mailbox or selection changed. Select the messages again."), 3500);
            return;
        }
        send("batch", target.value("id"), copy ? "copy" : toTrash ? "trash" : "move", keys);
    };
    for (auto command : {refile, copyTo, archive, spam, trash})
        QObject::connect(command, &QAction::triggered, [&, command] { transferMessage(command); });
    auto flagSelected = [&](bool markStarred) {
        const auto selected = MailSelection::rows(*list, state);
        if (busy || selected.isEmpty()) return;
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
    QObject::connect(compose, &QAction::triggered, [&] { send("compose"); });
    QObject::connect(reply, &QAction::triggered, [&] {
        if (!busy && readerSelectionMatches()) openEditor(state.value("replyFields").toObject());
    });
    QObject::connect(replyAll, &QAction::triggered, [&] {
        if (!busy && readerSelectionMatches()) openEditor(state.value("replyAllFields").toObject());
    });
    QObject::connect(forward, &QAction::triggered, [&] {
        if (busy || !readerSelectionMatches()) return;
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
        if (editor.draftSaveUnconfirmed()) {
            editor.finishSaving(QObject::tr("Local draft save unconfirmed. Save again or reopen Local drafts before sending."));
            return;
        }
        if (!editor.confirmSubject()) return;
        if (editor.deliveryUncertain() && QMessageBox::question(&editor, QObject::tr("Send another copy?"),
            QObject::tr("The previous attempt may have succeeded. Check Sent before trying again."),
            QMessageBox::Yes | QMessageBox::Cancel, QMessageBox::Cancel) != QMessageBox::Yes) return;
        const auto address = state.value("signedIn").toString();
        if (!address.isEmpty()) {
            QMessageBox confirm(QMessageBox::Question, QObject::tr("Send message"),
                QObject::tr("Send from %1?").arg(address), QMessageBox::Cancel, &editor);
            confirm.setTextFormat(Qt::PlainText);
            auto submit = confirm.addButton(QObject::tr("Send"), QMessageBox::AcceptRole);
            confirm.setDefaultButton(QMessageBox::Cancel);
            confirm.exec();
            if (confirm.clickedButton() == submit) submitEditor(QJsonValue());
            return;
        }
        const auto login = editor.confirmSubmission();
        if (!login.isEmpty()) submitEditor(login);
    });
    QObject::connect(&editor, &QDialog::rejected, [&] { send("cancel"); });
    QObject::connect(directory, &QAction::triggered, [&] {
        auto path = QFileDialog::getExistingDirectory(&window, QObject::tr("Open Maildir"));
        if (!path.isEmpty()) send("maildir", {}, path);
    });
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
        form.addRow(QObject::tr("App password"), &password);
#ifdef HAVE_KWALLET
        QCheckBox remember(QObject::tr("Save in KWallet"));
        form.addRow(&remember);
#endif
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
#ifdef HAVE_KWALLET
            form.setRowVisible(&remember, manual());
#endif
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
            if (manual()) {
                QJsonObject record{{"host", host.text().trimmed().toLower()}, {"user", user.text().trimmed()},
                                   {"password", password.text()}};
#ifdef HAVE_KWALLET
                login = record;
                if (!remember.isChecked()) login.remove("password");
#endif
                pendingAddress = record.value("user").toString();
                send("connect", record);
            }
            else send("oauth", QJsonObject{{"provider", provider.currentData().toString()}, {"user", user.text()}});
        }
        password.clear();
    });
    QObject::connect(refresh, &QAction::triggered, [&] { send("refresh"); });
    QObject::connect(newer, &QAction::triggered, [&] { send("newer"); });
    QObject::connect(older, &QAction::triggered, [&] { send("older"); });
    auto selectFolder = [&](int index) {
        if (busy || index < 0 || folders->itemData(index).toLongLong() == state.value("folder").toInteger(-1)) return;
        filter->clear();
        send("folder", folders->itemData(index).toLongLong());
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
        const auto selected = MailSelection::rows(*list, state);
        if (selected.size() != 1 || selected.first().value("key").toString() != item->data(MailSelection::StableKeyRole).toString()) return;
        if (busy) {
            if (core.state() == QProcess::Running && MailSelection::mailboxPresentationAvailable(busy, operation, state) &&
                mailboxVisible()) {
                refreshRead = MailSelection::RefreshReadReceipt{state, selected.first().value("key").toString(), mailboxEpoch};
                window.statusBar()->showMessage(QObject::tr("Refreshing… selected message will open when ready."));
            }
            return;
        }
        send("read", selected.first().value("id"));
    };
    QObject::connect(list, &QListWidget::itemClicked, read);
    QObject::connect(list, &QListWidget::itemActivated, read);
    QObject::connect(&core, &QProcess::readyReadStandardOutput, [&] {
        while (core.canReadLine()) {
            auto result = QJsonDocument::fromJson(core.readLine()).object();
            const auto reply = warmPreview.receive(result, state, operation, busy, mailboxEpoch);
            if (reply.kind == MailPreview::ReplyKind::Ignore) continue;
            if (reply.kind == MailPreview::ReplyKind::Warning) {
                window.statusBar()->showMessage(result["warning"].toString(), 4000);
                continue;
            }
            const auto &responseOperation = reply.operation;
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
                pages->setCurrentWidget(welcome);
                bar->hide();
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
#ifdef HAVE_KWALLET
            if (responseOperation == "connect" && !login.isEmpty()) {
                const auto record = std::exchange(login, QJsonObject{});
                if (result.value("live").toBool()) {
                    accountWallet(&window, {record.value("host"), record.value("user")}, record,
                        [&, save = record.contains("password")](QJsonObject stored) {
                            if (stored.isEmpty())
                                window.statusBar()->showMessage(save ? QObject::tr("KWallet could not save this login.")
                                    : QObject::tr("Could not remove saved login. Check KWallet."));
                        });
                }
            }
#endif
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
                if (mode == DraftMode::List) {
                    if (!result.value("drafts").isArray()) {
                        window.statusBar()->showMessage(QObject::tr("Local drafts unavailable"),3500);
                        continue;
                    }
                    QDialog dialog(&window);
                    dialog.setWindowTitle(QObject::tr("Local drafts"));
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
                        editor.accept();
                        window.statusBar()->showMessage(result.value("durability") == "platform-limited" ?
                            QObject::tr("Local draft saved; power-loss durability is limited") :
                            QObject::tr("Saved to Local drafts"), 3500);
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
                        editor.accept();
                        window.statusBar()->showMessage(mode == DraftMode::Sent ? QObject::tr("Accepted by SMTP server") :
                            QObject::tr("Local draft discarded"),3500);
                    }
                }
                continue;
            }
            if (!result.contains("rows")) {
                if (responseOperation == "refresh") refreshRead.reset();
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
                if (responseOperation == "batch") {
                    if (batchReceipt) {
                        const auto receipt = std::exchange(batchReceipt, std::nullopt);
                        MailSelection::restoreFailedBatch(*list, receipt->page, state, receipt->keys,
                            receipt->epoch, mailboxEpoch);
                    } else {
                        const QSignalBlocker block(list);
                        list->clearSelection();
                    }
                    pending(false);
                } else if (responseOperation != "refresh" || !state.value("rows").isArray()) {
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
            const bool explicitRefresh = responseOperation == "refresh" && !result.value("warmed").toBool();
            const auto queuedRead = explicitRefresh ? std::exchange(refreshRead, std::nullopt) : std::nullopt;
            const bool changedFlag = responseOperation == "seen" || responseOperation == "star";
            if (changedFlag) {
                for (auto key : {"body", "rich", "headers", "reply", "replyFields", "replyAllFields", "files", "original"}) result[key] = state.value(key);
            }
            const bool switched = responseOperation == "connect" || responseOperation == "oauth-poll" || responseOperation == "maildir";
            if (switched || responseOperation == "cache") {
                const auto owner = result.value("owner").toArray();
                const auto address = responseOperation == "connect" ? pendingAddress
                    : owner.at(0).toString() == "maildir" ? QString()
                    : result.value("signedIn").toString(owner.at(1).toString());
                accountAddress = address;
                connectAccount->setIcon(address.isEmpty() ? connectIcon : accountAvatar(address));
                connectAccount->setToolTip(address.isEmpty() ? connectAccount->text() : address);
            }
            if (switched) filter->clear();
            const auto oldRows = state.value("rows").toArray();
            const bool samePage = !switched && state.value("rows") == result.value("rows") &&
                                  state.value("folder") == result.value("folder");
            const bool reuseRows = !switched && MailSelection::canReuseRows(*list, state, result);
            const auto messageKey = [](const QJsonObject &page) {
                return page.value("rows").toArray().at(page.value("selected").toInt(-1)).toObject().value("key");
            };
            const bool sameMessage = !switched && messageKey(state) == messageKey(result) &&
                state.value("folder") == result.value("folder") &&
                state.value("selected") == result.value("selected") && state.value("body") == result.value("body") &&
                state.value("rich") == result.value("rich") &&
                (!plainMode || state.value("original").toObject().value("id") == result.value("original").toObject().value("id"));
            if (!sameMessage) plainMode = false;
            const bool rebuildFolders = switched || state.value("folders") != result.value("folders");
            if (switched || !MailSelection::sameScope(state, result)) ++mailboxEpoch;
            const bool preserveSelection = MailSelection::preserveVisibleSelection(responseOperation,
                result["warmed"].toBool(), switched, state, result);
            const auto preservedKeys = preserveSelection ? MailSelection::keys(MailSelection::rows(*list, state)) : QJsonArray{};
            if (pages->currentWidget() == welcome) {
                pages->setCurrentWidget(split);
                bar->show();
                list->setFocus();
            }
            if (!sameMessage || state.value("headers") != result.value("headers") ||
                state.value("original") != result.value("original"))
                details->bind(result, accountAddress);
            state = result;
            if (result["previews"].toBool()) {
                QTimer::singleShot(220, &window, [&] {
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
            const int feedOffset = list->verticalScrollBar()->value();
            const auto feedAnchor = reuseRows ? MailSelection::captureScrollAnchor(*list) : MailSelection::ScrollAnchor{};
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
                    MailListPresentation::refresh(*item, settings->correspondentNames(), settings->dateMode(),
                        settings->senderFirst(), listLocale, listToday);
                    item->setData(Qt::UserRole, row["id"].toInteger());
                    item->setData(MailSelection::StableKeyRole, row["key"].toString());
                    auto font = list->font();
                    font.setBold(!row["read"].toBool(true));
                    item->setFont(font);
                    item->setHidden(!item->text().contains(filter->text(), Qt::CaseInsensitive));
                }
                if (preserveSelection) {
                    if (!item->isHidden() && preservedKeys.contains(row.value("key"))) item->setSelected(true);
                    if (row.value("id") == state.value("selected"))
                        list->setCurrentItem(item, QItemSelectionModel::NoUpdate);
                } else if (row.value("id") == state.value("selected") && !item->isHidden()) list->setCurrentItem(item);
            });
            pending(false); // update actions against the fully installed selection, not the prior model
            if (reuseRows && topologyChanged) {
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
                reader->display(state);
                loadImages(false);
            }
            if (!state.value("selected").isDouble()) reading = false;
            else if (responseOperation == "read") reading = true;
            adjust();
            if (compact && reading && responseOperation == "read") reader->setFocus();
            window.statusBar()->showMessage(state["status"].toString());
            // The refresh reply is fully installed; resolve the latest
            // admitted click using the new page's exact current stable key.
            // No queued command crosses an account/folder or hidden selection.
            if (queuedRead && result.value("error").toString().isEmpty()) {
                const auto id = MailSelection::admitRefreshRead(*queuedRead, state, MailSelection::rows(*list, state),
                    mailboxEpoch, mailboxVisible(), busy);
                if (id) send("read", QJsonValue(*id));
            }
#ifdef HAVE_KWALLET
            if (responseOperation == "read" && state.value("cached").toBool() && !activeRow().value("read").toBool(true)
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
#endif
        }
    });
    auto stopped = [&](const QString &message) {
        warmPreview.stop();
        refreshRead.reset();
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
        login = {};
        poll.stop();
        cancelLogin->hide();
        busy = true;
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
    core.start(program);
    adjust();
    window.show();
    auto widthConnection = QObject::connect(window.windowHandle(), &QWindow::widthChanged, adjust);
    int result = app.exec();
    settings->onListChange = {};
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
