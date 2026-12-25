#include "composer.hpp"
#include "details.hpp"
#include "settings.hpp"
#include "reader.hpp"
#include <QSaveFile>
#include <QPrintDialog>
#include <QPrinter>
#include <QStandardPaths>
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
        return {0, (3 + settings.previewLines()) * (o.fontMetrics.lineSpacing() + 1)};
    }
    void paint(QPainter *p, const QStyleOptionViewItem &option, const QModelIndex &index) const override {
        auto o = option;
        initStyleOption(&o, index);
        const auto sender = index.data(Qt::UserRole + 1).toString();
        const auto subject = index.data(Qt::UserRole + 2).toString();
        const auto stamp = index.data(Qt::UserRole + 3).toString();
        const auto preview = index.data(Qt::UserRole + 4).toString();
        o.text.clear();
        o.widget->style()->drawControl(QStyle::CE_ItemViewItem, &o, p, o.widget);
        p->save();
        p->setClipRect(o.rect);
        const int h = option.fontMetrics.lineSpacing();
        auto area = o.rect.adjusted(h, h/2, -h, -h/2);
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
        const int space = stamp.isEmpty() ? 0 : qMin(area.width()/3, option.fontMetrics.horizontalAdvance(stamp)+2);
        line(row(0).adjusted(0, 0, -space-h/2, 0), settings.senderFirst() ? sender : subject, ink);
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
    bar->setContentsMargins(8, 4, 8, 4);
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
    auto compose = action("mail-message-new", QStyle::SP_FileIcon, QObject::tr("Compose"), QKeySequence::New);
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
    for (auto command : {connectAccount, directory, compose, preferences}) {
        auto button = new QPushButton(command->text());
        button->setIcon(command->icon());
        button->setMinimumSize(14*unit, 2*unit+8);
        button->setFlat(command != connectAccount);
        button->setDefault(command == connectAccount);
        button->setEnabled(command->isEnabled());
        QObject::connect(command, &QAction::enabledChanged, button, &QPushButton::setEnabled);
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
    sideLayout->setContentsMargins(8, 8, 8, 8);
    sideLayout->setSpacing(6);
    auto heading = new QLabel(QObject::tr("Folders"));
    auto headingFont = window.font();
    headingFont.setWeight(QFont::DemiBold);
    heading->setFont(headingFont);
    heading->setContentsMargins(8, 0, 0, 0);
    heading->setMinimumHeight(2 * unit);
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
    rail->setSpacing(3);
    rail->setTextElideMode(Qt::ElideRight);
    auto feed = new QWidget;
    auto layout = new QVBoxLayout(feed);
    layout->setContentsMargins(0, 0, 0, 0);
    layout->setSpacing(0);
    auto controls = new QHBoxLayout;
    controls->setSpacing(8);
    controls->setContentsMargins(8, 8, 8, 8);
    filter->setMinimumHeight(2 * unit);
    folders->setMinimumHeight(2 * unit);
    if (QIcon::hasThemeIcon("edit-find"))
        filter->addAction(QIcon::fromTheme("edit-find"), QLineEdit::LeadingPosition);
    controls->addWidget(folders, 2);
    controls->addWidget(filter, 3);
    layout->addLayout(controls);
    auto list = new QListWidget;
    list->setAccessibleName(QObject::tr("Messages"));
    list->setFrameShape(QFrame::NoFrame);
    list->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    list->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    list->setTextElideMode(Qt::ElideRight);
    list->setUniformItemSizes(true);
    list->setMouseTracking(true);
    list->setItemDelegate(new MessageRow(list, *settings));
    settings->onListChange = [list] {
        static_cast<QAbstractItemView *>(list)->doItemsLayout();
        list->viewport()->update();
    };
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
        if (narrow && !compact) {
            if (filter->hasFocus() || rail->hasFocus()) reading = false;
            else if (reader->hasFocus() && !reader->document()->isEmpty()) reading = true;
        }
        compact = narrow;
        const bool showReader = compact && reading;
        const bool focusReader = showReader && feed->isVisible() &&
            (feed->isAncestorOf(app.focusWidget()) || rail->hasFocus());
        const bool focusFeed = compact && !reading && (reader->hasFocus() || rail->hasFocus());
        const bool focusRail = restore && folders->hasFocus();
        back->setVisible(showReader);
        sidebar->setVisible(!compact);
        folders->setVisible(compact);
        feed->setVisible(!showReader);
        readerPane->setVisible(!compact || reading);
        if (restore) split->setSizes(preferred);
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
    QObject::connect(filter, &QLineEdit::textChanged, [&](const QString &query) {
        for (int i = 0; i < list->count(); ++i)
            list->item(i)->setHidden(!list->item(i)->text().contains(query, Qt::CaseInsensitive));
    });

    QProcess core;
    QJsonObject state;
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
        if (!rich.contains("<!--bm-image:")) return;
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
    auto pending = [&](bool value) {
        busy = value;
        for (auto command : {connectAccount, directory, preferences}) command->setEnabled(!value);
        folders->setEnabled(!value);
        rail->setAttribute(Qt::WA_TransparentForMouseEvents, value);
        filter->setEnabled(!value);
        list->setAttribute(Qt::WA_TransparentForMouseEvents, value);
        refresh->setEnabled(!value && !state.isEmpty());
        compose->setEnabled(!value);
        auto row = activeRow();
        for (auto control : {star, seen}) {
            control->setVisible(!row.isEmpty());
            control->setEnabled(!value && !row.isEmpty());
        }
        refile->setVisible(!row.isEmpty() && state.value("folders").toArray().size() > 1);
        const auto current = folderName(state.value("folders").toArray().at(state.value("folder").toInt(-1)).toObject());
        copyTo->setVisible(refile->isVisible());
        copyTo->setEnabled(!value);
        print->setVisible(!row.isEmpty());
        print->setEnabled(!value);
        archive->setVisible(!row.isEmpty() && !archives.contains(current) && !destination(archives).isEmpty());
        spam->setVisible(!row.isEmpty() && !junk.contains(current) && !destination(junk).isEmpty());
        archive->setEnabled(!value);
        spam->setEnabled(!value);
        trash->setVisible(!row.isEmpty() && state.value("trash").toBool());
        refile->setEnabled(!value);
        trash->setEnabled(!value);
        original->setVisible(!row.isEmpty() && state.value("original").toObject().contains("id"));
        original->setEnabled(!value);
        files->setVisible(!state.value("files").toArray().isEmpty());
        files->setEnabled(!value);
        star->setText(row.value("star").toBool() ? QObject::tr("Remove star") : QObject::tr("Star"));
        star->setChecked(row.value("star").toBool());
        star->setIconText(star->isChecked() ? QStringLiteral("★") : QStringLiteral("☆"));
        seen->setText(row.value("read").toBool() ? QObject::tr("Mark unread") : QObject::tr("Mark read"));
        reply->setVisible(state.value("reply").toBool());
        replyAll->setVisible(!state.value("replyAllFields").toObject().isEmpty() &&
                            state.value("replyAllFields") != state.value("replyFields"));
        reply->setText(replyAll->isVisible() ? QObject::tr("Reply to sender") : QObject::tr("Reply"));
        replyAll->setEnabled(!value);
        forward->setVisible(!row.isEmpty());
        forward->setEnabled(!value);
        older->setVisible(state.value("older").toBool());
        newer->setVisible(state.value("newer").toBool());
        reply->setEnabled(!value && state.value("reply").toBool());
        older->setEnabled(!value && state.value("older").toBool());
        newer->setEnabled(!value && state.value("newer").toBool());
        if (value) window.statusBar()->showMessage(QObject::tr("Loading…"));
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
    auto send = [&](QString command, QJsonValue id = QJsonValue(), QString path = QString()) {
        if (busy || core.state() != QProcess::Running) return;
        operation = command;
        pending(true);
        QJsonObject request{{"action", command}, {"id", id}, {"path", path}, {"folder", state.value("folder")}};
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
            request["id"] = QJsonArray{activeRow().value("key")};
        }
        if (state.value("cached").toBool() && (command == "star" || command == "seen" || command == "batch"))
            return resume(request);
        if (command == "submit") {
            request["changes"] = editor.message();
            editor.beginSaving();
        }
        core.write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
    };
    QString savePath;
    QJsonObject requestedFile;
    auto savePart = [&](const QJsonObject &part, bool message) {
        if (busy || !part.contains("id")) return;
        const auto page = state;
        const QDir downloads(QStandardPaths::writableLocation(QStandardPaths::DownloadLocation));
        QFileDialog picker(&window, message ? original->text() : QObject::tr("Save attachment"), downloads.path());
        picker.setAcceptMode(QFileDialog::AcceptSave);
        if (message) {
            picker.setNameFilter(QObject::tr("Email message (*.eml)"));
            picker.setDefaultSuffix("eml");
        }
        picker.selectFile(message ? "message.eml" : part.value("name").toString());
        if (picker.exec() != QDialog::Accepted || picker.selectedFiles().isEmpty() ||
            busy || page != state || core.state() != QProcess::Running) return;
        savePath = picker.selectedFiles().first();
        requestedFile = part;
        send("attachment", part.value("id"));
    };
    QObject::connect(original, &QAction::triggered, [&] {
        savePart(state.value("original").toObject(), true);
    });
    QObject::connect(files, &QAction::triggered, [&] {
        const auto page = state;
        const auto parts = state.value("files").toArray();
        QMenu menu(&window);
        for (const auto &entry : parts) {
            const auto part = entry.toObject();
            const auto label = part.value("name").toString() + "    " + QLocale().formattedDataSize(part.value("size").toInteger());
            menu.addAction(label);
        }
        auto choice = menu.exec(bar->mapToGlobal(bar->actionGeometry(files).bottomLeft()));
        if (!choice || page != state) return;
        savePart(parts.at(menu.actions().indexOf(choice)).toObject(), false);
    });
    QObject::connect(print, &QAction::triggered, [&] {
        if (reader->document()->isEmpty() || busy || activeRow().isEmpty()) return;
        const auto origin = state;
        QPrinter printer(QPrinter::HighResolution);
        printer.setDocName(activeRow().value("subject").toString().simplified());
        QPrintDialog dialog(&printer, &window);
        dialog.setOption(QAbstractPrintDialog::PrintSelection, reader->textCursor().hasSelection());
        if (dialog.exec() == QDialog::Accepted && origin == state && !busy)
            reader->print(&printer);
    });
    auto transferMessage = [&](QAction *command) {
        const auto row = activeRow();
        if (busy || row.isEmpty()) return;
        const auto origin = state;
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
        const bool starred = row.value("star").toBool();
        if (!copy && (starred || toTrash || junk.contains(folderName(target)) || bins.contains(folderName(target)))) {
            const auto folder = toTrash ? QObject::tr("Trash") : target.value("name").toString();
            const auto question = starred ? QObject::tr("Move this starred message to %1?") : QObject::tr("Move this message to %1?");
            QMessageBox confirm(QMessageBox::Question, QObject::tr("Move message"), question.arg(folder),
                                QMessageBox::Cancel, &window);
            confirm.setTextFormat(Qt::PlainText);
            auto move = confirm.addButton(QObject::tr("Move"), QMessageBox::AcceptRole);
            confirm.setDefaultButton(QMessageBox::Cancel);
            confirm.exec();
            if (confirm.clickedButton() != move) return;
        }
        if (busy || origin != state) {
            window.statusBar()->showMessage(QObject::tr("Mailbox changed. Select the message again."), 3500);
            return;
        }
        send("batch", target.value("id"), copy ? "copy" : toTrash ? "trash" : "move");
    };
    for (auto command : {refile, copyTo, archive, spam, trash})
        QObject::connect(command, &QAction::triggered, [&, command] { transferMessage(command); });
    QObject::connect(star, &QAction::triggered, [&] { send("star", state.value("selected")); });
    QObject::connect(seen, &QAction::triggered, [&] { send("seen", state.value("selected")); });
    QObject::connect(compose, &QAction::triggered, [&] { send("compose"); });
    QObject::connect(reply, &QAction::triggered, [&] {
        editor.edit(state.value("replyFields").toObject());
    });
    QObject::connect(replyAll, &QAction::triggered, [&] {
        editor.edit(state.value("replyAllFields").toObject());
    });
    QObject::connect(forward, &QAction::triggered, [&] {
        if (reader->document()->isEmpty()) {
            window.statusBar()->showMessage(QObject::tr("Wait for the message to load."), 2000);
            return;
        }
        auto subject = activeRow().value("subject").toString();
        if (!subject.startsWith("Fwd:", Qt::CaseInsensitive)) subject.prepend("Fwd: ");
        auto text = reader->toPlainText();
        text.remove(QChar::ObjectReplacementCharacter);
        editor.edit({{"subject", subject}, {"body", QObject::tr("\n\n---------- Forwarded message ----------\n") + text}});
    });
    QObject::connect(&editor.buttons, &QDialogButtonBox::accepted, [&] {
        if (!editor.confirmSubject()) return;
        const auto address = state.value("signedIn").toString();
        if (!address.isEmpty()) {
            QMessageBox confirm(QMessageBox::Question, QObject::tr("Send message"),
                QObject::tr("Send from %1?").arg(address), QMessageBox::Cancel, &editor);
            confirm.setTextFormat(Qt::PlainText);
            auto submit = confirm.addButton(QObject::tr("Send"), QMessageBox::AcceptRole);
            confirm.setDefaultButton(QMessageBox::Cancel);
            confirm.exec();
            if (confirm.clickedButton() == submit) send("submit");
            return;
        }
        const auto login = editor.confirmSubmission();
        if (!login.isEmpty()) send("submit", login);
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
        if (item) send("read", item->data(Qt::UserRole).toLongLong());
    };
    QObject::connect(list, &QListWidget::itemClicked, read);
    QObject::connect(list, &QListWidget::itemActivated, read);
    QObject::connect(&core, &QProcess::readyReadStandardOutput, [&] {
        while (core.canReadLine()) {
            auto result = QJsonDocument::fromJson(core.readLine()).object();
            if (result["warmed"].toBool() && busy) continue;
            if (result.contains("warning")) {
                window.statusBar()->showMessage(result["warning"].toString(), 4000);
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
            if (operation == "cache" && !launch.isEmpty()) {
                const auto request = launchRequest();
                operation = request.value("action").toString();
                writeRequest(request);
                continue;
            }
            if (operation == "cache" && result.value("empty").toBool()) {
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
            if (operation == "connect" && !login.isEmpty()) {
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
            if (!result.contains("rows")) {
                pending(false);
                window.statusBar()->clearMessage();
                if (operation == "attachment") {
                    const bool message = requestedFile == state.value("original").toObject();
                    const auto bytes = QByteArray::fromBase64Encoding(result.value("data").toString().toLatin1(),
                                                                     QByteArray::AbortOnBase64DecodingErrors);
                    QSaveFile output(savePath);
                    const bool valid = result.value("id") == requestedFile.value("id") &&
                        result.value("data").isString() && bytes &&
                        bytes.decoded.size() == requestedFile.value("size").toInteger(-1);
                    savePath.clear();
                    requestedFile = {};
                    if (valid && output.open(QIODevice::WriteOnly) &&
                        output.write(bytes.decoded) == bytes.decoded.size() && output.commit()) {
                        window.statusBar()->showMessage(message ? QObject::tr("Message saved") : QObject::tr("Attachment saved"), 2500);
                    } else {
                        window.statusBar()->showMessage(result.value("error").toString(message ? QObject::tr("Could not save message") : QObject::tr("Could not save attachment")));
                    }
                    continue;
                }
                if (result.contains("editor")) {
                    editor.edit(result["editor"].toObject());
                    continue;
                }
                if (result["closed"].toBool()) continue;
                if (operation == "submit") {
                    if (result["sent"].toBool()) {
                        editor.finishSaving({});
                        editor.accept();
                        window.statusBar()->showMessage(QObject::tr("Accepted by SMTP server"), 3500);
                    } else {
                        editor.finishSaving(result["error"].toString(QObject::tr("Delivery uncertain. Check before resending.")));
                    }
                    continue;
                }
                for (int i = 0; i < folders->count(); ++i)
                    if (folders->itemData(i).toLongLong() == state.value("folder").toInteger()) {
                        folders->setCurrentIndex(i);
                        rail->setCurrentIndex(folders->model()->index(i, 0));
                    }
                list->clearSelection();
                if (state.value("selected").isDouble())
                    for (int i = 0; i < list->count(); ++i)
                        if (list->item(i)->data(Qt::UserRole).toLongLong() == state.value("selected").toInteger())
                            list->setCurrentItem(list->item(i));
                window.statusBar()->showMessage(result["error"].toString(QObject::tr("Invalid mailbox response")));
                continue;
            }
            const bool changedFlag = operation == "seen" || operation == "star";
            if (changedFlag) {
                for (auto key : {"body", "rich", "headers", "reply", "replyFields", "replyAllFields", "files", "original"}) result[key] = state.value(key);
            }
            const bool switched = operation == "connect" || operation == "oauth-poll" || operation == "maildir";
            if (switched || operation == "cache") {
                const auto owner = result.value("owner").toArray();
                const auto address = operation == "connect" ? pendingAddress
                    : owner.at(0).toString() == "maildir" ? QString()
                    : result.value("signedIn").toString(owner.at(1).toString());
                accountAddress = address;
                connectAccount->setIcon(address.isEmpty() ? connectIcon : accountAvatar(address));
                connectAccount->setToolTip(address.isEmpty() ? connectAccount->text() : address);
            }
            if (switched) filter->clear();
            const bool samePage = !switched && state.value("rows") == result.value("rows") &&
                                  state.value("folder") == result.value("folder");
            const auto messageKey = [](const QJsonObject &page) {
                return page.value("rows").toArray().at(page.value("selected").toInt(-1)).toObject().value("key");
            };
            const bool sameMessage = !switched && messageKey(state) == messageKey(result) &&
                state.value("folder") == result.value("folder") &&
                state.value("selected") == result.value("selected") && state.value("body") == result.value("body") &&
                state.value("rich") == result.value("rich");
            const bool rebuildFolders = switched || state.value("folders") != result.value("folders");
            if (pages->currentWidget() == welcome) {
                pages->setCurrentWidget(split);
                bar->show();
                list->setFocus();
            }
            if (!sameMessage || state.value("headers") != result.value("headers"))
                details->bind(result, accountAddress);
            state = result;
            if (result["previews"].toBool()) {
                QTimer::singleShot(220, &window, [&] {
                    if (!busy && state["previews"].toBool()) {
                        state.remove("previews");
                        core.write("{\"action\":\"warm\"}\n");
                    }
                });
            }
            pending(false);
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
            if (!samePage) list->clear();
            list->clearSelection();
            int index = 0;
            for (auto value : state["rows"].toArray()) {
                auto row = value.toObject();
                auto item = samePage ? list->item(index) : new QListWidgetItem(list);
                ++index;
                if (!samePage) {
                    auto sender = row["sender"].toString().simplified();
                    if (sender.isEmpty()) sender = QObject::tr("Unknown sender");
                    auto subject = row["subject"].toString().simplified();
                    if (subject.isEmpty()) subject = QObject::tr("(No subject)");
                    if (row["star"].toBool()) subject.prepend(QStringLiteral("★  "));
                    QString stamp;
                    if (row["date"].isDouble()) {
                        const auto date = QDateTime::fromMSecsSinceEpoch(row["date"].toInteger());
                        stamp = date.date() == QDate::currentDate()
                            ? QLocale().toString(date.time(), QLocale::ShortFormat)
                            : QLocale().toString(date.date(), QLocale::ShortFormat);
                    }
                    item->setData(Qt::UserRole + 1, sender);
                    item->setData(Qt::UserRole + 2, subject);
                    item->setData(Qt::UserRole + 3, stamp);
                    item->setData(Qt::UserRole + 4, row["preview"].toString());
                    const QString title = sender + "\n" + subject + "\n" + stamp + "\n" + row["preview"].toString();
                    item->setText(title);
                    QString announcement = row["read"].toBool(true) ? QString() : QObject::tr("Unread, ");
                    if (row["star"].toBool()) announcement += QObject::tr("Starred, ");
                    item->setData(Qt::AccessibleTextRole, announcement + title);
                    item->setData(Qt::UserRole, row["id"].toInteger());
                    auto font = list->font();
                    font.setBold(!row["read"].toBool(true));
                    item->setFont(font);
                    item->setHidden(!title.contains(filter->text(), Qt::CaseInsensitive));
                }
                if (row.value("id") == state.value("selected")) list->setCurrentItem(item);
            }
            if ((operation == "read" || changedFlag || result["warmed"].toBool()) && !samePage) {
                static_cast<QAbstractItemView *>(list)->doItemsLayout();
                list->verticalScrollBar()->setValue(feedOffset);
            }
            if (!sameMessage) {
                reader->display(state);
                loadImages(false);
            }
            if (!state.value("selected").isDouble()) reading = false;
            else if (operation == "read") reading = true;
            adjust();
            if (compact && reading && operation == "read") reader->setFocus();
            window.statusBar()->showMessage(state["status"].toString());
#ifdef HAVE_KWALLET
            if (operation == "read" && state.value("cached").toBool() && !activeRow().value("read").toBool(true)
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
