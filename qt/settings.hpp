#pragma once
#include <QtWidgets>
#include <smallthingz/bettermail/list_presentation.hpp>
#include "cache_presentation.hpp"
#include <atomic>
#include <memory>
#include <limits>
#include <utility>

class MailSettings final : public QWidget {
    QSettings prefs{"SmallThingz", "BetterMail"};
    QPalette desktop = QApplication::palette();
    bool applying = false;
    enum Section { General, MessageList, Storage };
    QListWidget *navigation = new QListWidget;
    QComboBox *compactNavigation = new QComboBox;
    QStackedWidget *sectionPages = new QStackedWidget;
    std::array<QScrollArea *, 3> sectionScrolls{};
    int navigationWidth = 0;
    bool navigationReady = false;
    int selectedSection = General;

    void showSection(int row) {
        if (row < General || row > Storage || row == selectedSection) return;
        if (selectedSection == Storage) {
            if (scanWork || !pendingScanPath.isEmpty()) storageStatus(tr("Not calculated"));
            cancelStorageScan();
            interruptedStorage = false;
        }
        selectedSection = row;
        {
            QSignalBlocker wide(navigation), narrow(compactNavigation);
            navigation->setCurrentRow(row);
            compactNavigation->setCurrentIndex(row);
        }
        sectionPages->setCurrentIndex(row);
        if (row == Storage && isVisible()) refreshStorage();
    }

    void measureNavigation() {
        const auto metrics = fontMetrics();
        const int unit = metrics.height();
        const int icon = qMax(unit, style()->pixelMetric(QStyle::PM_SmallIconSize, nullptr, this));
        const int padding = qMax(2 * unit, 4 * style()->pixelMetric(QStyle::PM_FocusFrameHMargin, nullptr, this));
        int width = 0;
        for (int i = 0; i < navigation->count(); ++i)
            width = qMax(width, metrics.horizontalAdvance(navigation->item(i)->text()) + icon + padding);
        navigationWidth = qBound(11 * unit, width, 20 * unit);
        navigation->setIconSize(QSize(icon, icon));
        compactNavigation->setIconSize(QSize(icon, icon));
    }

    void adaptNavigation() {
        if (!navigationReady) return;
        const auto metrics = fontMetrics();
        // Native forms already wrap long labels. Reserve a readable form
        // column, not 29 font *heights* (which prematurely hides the desktop
        // rail at ordinary laptop widths with a larger system font).
        const int formWidth = qMax(22 * metrics.height(), 42 * metrics.averageCharWidth());
        const int chrome = layout() ? layout()->contentsMargins().left() + layout()->contentsMargins().right()
                                          + qMax(0, layout()->spacing()) : 0;
        const bool compact = width() < navigationWidth + formWidth + chrome;
        if (compact == navigation->isHidden()) {
            navigation->setFixedWidth(navigationWidth);
            return;
        }
        const bool transfer = compact ? navigation->hasFocus() : compactNavigation->hasFocus();
        if (compact) navigation->hide();
        navigation->setFixedWidth(navigationWidth);
        if (!compact) navigation->show();
        compactNavigation->setVisible(compact);
        if (transfer) (compact ? static_cast<QWidget *>(compactNavigation)
                                : static_cast<QWidget *>(navigation))->setFocus();
    }

    void resizeEvent(QResizeEvent *event) override {
        QWidget::resizeEvent(event);
        adaptNavigation();
    }
    QLabel *account = new QLabel;
    QLabel *storage = new QLabel;
    std::array<QLabel *, MailCachePresentation::Count> categories{
        new QLabel, new QLabel, new QLabel, new QLabel
    };
    QComboBox *theme = new QComboBox;
    QComboBox *dateFormat = new QComboBox;
    QSpinBox *lines = new QSpinBox;
    QCheckBox *names = new QCheckBox(tr("Show correspondent names"));
    QCheckBox *sender = new QCheckBox(tr("Sender above subject"));
    QCheckBox *pictures = new QCheckBox(tr("Sender avatars"));
    struct StorageScan {
        std::atomic_bool cancelled{false};
        std::array<std::atomic<qint64>, MailCachePresentation::Count> totals{};
    };
    std::shared_ptr<StorageScan> scanWork;
    QString pendingScanPath;
    bool interruptedStorage = false;

    void cancelStorageScan() {
        pendingScanPath.clear();
        if (scanWork) scanWork->cancelled.store(true, std::memory_order_relaxed);
    }

    void startStorageScan() {
        if (scanWork || pendingScanPath.isEmpty()) return;
        auto path = std::exchange(pendingScanPath, QString{});
        auto work = scanWork = std::make_shared<StorageScan>();
        // The worker owns its data only, never widgets; cancellation is checked
        // between entries. One scan at most, with only the latest reopen queued.
        auto *thread = QThread::create([work, path] {
            MailCachePresentation::Totals totals{};
            const QDir root(path);
            QDirIterator entries(path, QDir::Files | QDir::NoSymLinks | QDir::Hidden, QDirIterator::Subdirectories);
            while (!work->cancelled.load(std::memory_order_relaxed) && entries.hasNext()) {
                entries.next();
                const auto info = entries.fileInfo();
                if (!info.isFile()) continue;
                const auto relative = root.relativeFilePath(info.absoluteFilePath());
                const auto kind = MailCachePresentation::category(QStringView(relative));
                totals[kind] = MailCachePresentation::addBytes(totals[kind], info.size());
            }
            for (size_t i = 0; i < totals.size(); ++i)
                work->totals[i].store(totals[i], std::memory_order_release);
        });
        connect(thread, &QThread::finished, this, [this, work] {
            if (scanWork != work) return;
            scanWork.reset();
            // Atomic completion signal delivers after the worker stops; cancelled
            // work is never displayed, including rapid close/reopen.
            if (!work->cancelled.load(std::memory_order_relaxed) && isVisible() && selectedSection == Storage) {
                MailCachePresentation::Totals totals{};
                const QLocale locale;
                for (size_t i = 0; i < totals.size(); ++i) {
                    totals[i] = work->totals[i].load(std::memory_order_acquire);
                    categories[i]->setText(locale.formattedDataSize(totals[i]));
                }
                storage->setText(locale.formattedDataSize(MailCachePresentation::total(totals)));
            }
            startStorageScan();
        });
        connect(thread, &QThread::finished, thread, &QObject::deleteLater);
        thread->start();
    }

    void storageStatus(const QString &message) {
        storage->setText(message);
        for (auto *label : categories) label->setText(QStringLiteral("—"));
    }

    void refreshStorage() {
        interruptedStorage = false;
        cancelStorageScan();
        const auto path = QStandardPaths::writableLocation(QStandardPaths::CacheLocation);
        if (path.isEmpty()) { storageStatus(tr("Unavailable")); return; }
        storageStatus(tr("Calculating…"));
        pendingScanPath = path;
        startStorageScan();
    }

    void applyTheme() {
        auto palette = desktop;
        const int mode = theme->currentIndex();
        const bool dark = palette.color(QPalette::Window).lightness() < 128;
        if (mode && (mode == 2) != dark) {
            // Retain desktop accent, contrast and translucency across both variants.
            for (auto group : {QPalette::Active, QPalette::Inactive, QPalette::Disabled}) {
                for (int i = 0; i < QPalette::NColorRoles; ++i) {
                    const auto role = QPalette::ColorRole(i);
                    if (role == QPalette::NoRole || role == QPalette::Highlight || role == QPalette::HighlightedText)
                        continue;
                    auto color = desktop.color(group, role).toHsl();
                    color.setHsl(color.hslHue(), color.hslSaturation(), 255 - color.lightness(), color.alpha());
                    palette.setColor(group, role, color);
                }
            }
        }
        QScopedValueRollback<bool> guard(applying, true);
        QApplication::setPalette(palette);
        QToolTip::setPalette(palette);
    }

    void changeEvent(QEvent *event) override {
        QWidget::changeEvent(event);
        if (navigationReady && (event->type() == QEvent::FontChange || event->type() == QEvent::StyleChange ||
                                event->type() == QEvent::ApplicationFontChange)) {
            measureNavigation();
            adaptNavigation();
        }
        if (!applying && event->type() == QEvent::ApplicationPaletteChange && !theme->currentIndex())
            desktop = QApplication::palette();
    }

    void hideEvent(QHideEvent *event) override {
        if (scanWork || !pendingScanPath.isEmpty()) {
            interruptedStorage = true;
            storageStatus(tr("Not calculated"));
        }
        cancelStorageScan();
        QWidget::hideEvent(event);
    }

    void showEvent(QShowEvent *event) override {
        QWidget::showEvent(event);
        adaptNavigation();
        // A restore without navigation (e.g. after minimizing) must resume
        // cancelled work. Ordinary Settings navigation calls openFor()
        // immediately after show and clears the flag, avoiding double scans.
        if (interruptedStorage) QMetaObject::invokeMethod(this, [this] {
            if (interruptedStorage && isVisible() && selectedSection == Storage) refreshStorage();
        }, Qt::QueuedConnection);
    }

public:
    ~MailSettings() override { cancelStorageScan(); }
    QPushButton *back = new QPushButton(QIcon::fromTheme("go-previous", style()->standardIcon(QStyle::SP_ArrowBack)), tr("Back"));
    // Presentation changes reformat retained rows; geometry changes relayout
    // them; avatar-only changes repaint. No mailbox reload is needed.
    std::function<void(bool relabel, bool relayout)> onListChange;

    MailSettings() {
        const int unit = fontMetrics().height();
        auto outer = new QVBoxLayout(this);
        outer->setContentsMargins(unit / 2, unit / 2, unit / 2, unit / 2);
        outer->setSpacing(unit / 2);
        auto header = new QHBoxLayout;
        auto title = new QLabel(tr("Settings"));
        auto font = title->font();
        font.setPointSizeF(font.pointSizeF() > 0 ? font.pointSizeF() * 1.2 : 12);
        font.setWeight(QFont::DemiBold);
        title->setFont(font);
        title->setAccessibleName(title->text());
        header->addWidget(back);
        header->addWidget(title, 1);
        outer->addLayout(header);
        navigation->setObjectName("mailSettingsNavigation");
        navigation->setAccessibleName(tr("Settings section"));
        navigation->setSelectionMode(QAbstractItemView::SingleSelection);
        navigation->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
        navigation->setTextElideMode(Qt::ElideRight);
        navigation->setUniformItemSizes(true);
        compactNavigation->setObjectName("mailSettingsCompactNavigation");
        compactNavigation->setAccessibleName(navigation->accessibleName());
        compactNavigation->setSizeAdjustPolicy(QComboBox::AdjustToMinimumContentsLengthWithIcon);
        const QStringList sections{tr("General"), tr("Message list"), tr("Storage")};
        const QStringList icons{"preferences-desktop", "view-list-details", "drive-harddisk"};
        const QStyle::StandardPixmap fallbacks[]{QStyle::SP_FileDialogContentsView, QStyle::SP_FileDialogDetailedView, QStyle::SP_DriveHDIcon};
        for (int i = 0; i < sections.size(); ++i) {
            auto icon = QIcon::fromTheme(icons[i], style()->standardIcon(fallbacks[i]));
            auto item = new QListWidgetItem(icon, sections[i], navigation);
            item->setToolTip(sections[i]);
            compactNavigation->addItem(icon, sections[i]);
        }
        measureNavigation();
        outer->addWidget(compactNavigation);
        compactNavigation->hide();
        auto body = new QHBoxLayout;
        body->setSpacing(unit / 2);
        body->addWidget(navigation);
        sectionPages->setObjectName("mailSettingsPages");
        sectionPages->setAccessibleName(tr("Settings section contents"));
        body->addWidget(sectionPages, 1);
        outer->addLayout(body, 1);

        auto addPage = [&](Section index) {
            auto scroll = new QScrollArea;
            scroll->setWidgetResizable(true);
            scroll->setFrameShape(QFrame::NoFrame);
            auto content = new QWidget;
            auto layout = new QVBoxLayout(content);
            layout->setContentsMargins(unit, unit / 2, unit, unit / 2);
            layout->setSpacing(unit / 2);
            scroll->setWidget(content);
            sectionPages->addWidget(scroll);
            sectionScrolls[index] = scroll;
            return layout;
        };
        auto group = [&](QVBoxLayout *page, const QString &name) {
            auto box = new QGroupBox(name);
            // Keep native desktop form geometry. Long translated labels and
            // narrow windows wrap rather than forcing a wider top-level window.
            auto form = new QFormLayout(box);
            form->setFieldGrowthPolicy(QFormLayout::FieldsStayAtSizeHint);
            form->setRowWrapPolicy(QFormLayout::WrapLongRows);
            form->setLabelAlignment(Qt::AlignLeft | Qt::AlignVCenter);
            form->setFormAlignment(Qt::AlignLeft | Qt::AlignTop);
            form->setHorizontalSpacing(unit);
            form->setVerticalSpacing(qMax(2, unit / 4));
            page->addWidget(box);
            return form;
        };
        auto general = addPage(General);
        auto form = group(general, tr("Account"));
        account->setTextFormat(Qt::PlainText);
        account->setTextInteractionFlags(Qt::TextSelectableByMouse | Qt::TextSelectableByKeyboard);
        account->setWordWrap(true);
        account->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Preferred);
        form->setFieldGrowthPolicy(QFormLayout::ExpandingFieldsGrow);
        form->addRow(tr("Current account"), account);
        form = group(general, tr("Appearance"));
        theme->setObjectName("mailTheme");
        theme->addItems({tr("System"), tr("Light"), tr("Dark")});
        theme->setCurrentIndex(qBound(0, prefs.value("theme", 0).toInt(), 2));
        form->addRow(tr("&Theme"), theme);
        general->addStretch();

        auto listPage = addPage(MessageList);
        form = group(listPage, tr("Display"));
        lines->setObjectName("mailPreviewLines");
        lines->setRange(0, 5);
        lines->setValue(prefs.value("previewLines", 2).toInt());
        form->addRow(tr("&Preview lines"), lines);
        dateFormat->setObjectName("mailDateFormat");
        dateFormat->addItems({tr("Contextual"), tr("Full"), tr("ISO")});
        dateFormat->setCurrentIndex(qBound(0, prefs.value("dateTimeFormat", 0).toInt(), 2));
        form->addRow(tr("Date and time format"), dateFormat);
        names->setObjectName("mailCorrespondentNames");
        names->setChecked(prefs.value("showCorrespondentNames", true).toBool());
        form->addRow(names);
        sender->setChecked(prefs.value("senderAboveSubject", false).toBool());
        pictures->setChecked(prefs.value("contactPicture", true).toBool());
        pictures->setToolTip(tr("Show generated sender initials"));
        form->addRow(sender);
        form->addRow(pictures);
        listPage->addStretch();

        auto storagePage = addPage(Storage);
        form = group(storagePage, tr("Cache usage"));
        storage->setObjectName("mailCacheSize");
        form->addRow(tr("Cache size"), storage);
        const QStringList labels{tr("Mailbox metadata"), tr("Offline messages"), tr("Remote images"), tr("Other cache")};
        const QStringList objects{"mailCacheMetadata", "mailCacheOffline", "mailCacheImages", "mailCacheOther"};
        for (size_t i = 0; i < categories.size(); ++i) {
            categories[i]->setObjectName(objects.at(i));
            form->addRow(labels.at(i), categories[i]);
        }
        auto refresh = new QPushButton(QIcon::fromTheme("view-refresh", style()->standardIcon(QStyle::SP_BrowserReload)), tr("Refresh"));
        refresh->setObjectName("mailCacheRefresh");
        connect(refresh, &QPushButton::clicked, this, &MailSettings::refreshStorage);
        form->addRow(QString(), refresh);
        storagePage->addStretch();
        storageStatus(tr("Not calculated"));
        navigation->setCurrentRow(General);
        compactNavigation->setCurrentIndex(General);
        connect(navigation, &QListWidget::currentRowChanged, this, &MailSettings::showSection);
        connect(compactNavigation, &QComboBox::currentIndexChanged, this, &MailSettings::showSection);
        connect(theme, &QComboBox::currentIndexChanged, this, [this](int value) {
            prefs.setValue("theme", value);
            applyTheme();
        });
        connect(lines, &QSpinBox::valueChanged, this, [this](int value) {
            prefs.setValue("previewLines", value);
            if (onListChange) onListChange(false, true);
        });
        connect(sender, &QCheckBox::toggled, this, [this](bool value) {
            prefs.setValue("senderAboveSubject", value);
            if (onListChange) onListChange(true, false);
        });
        connect(pictures, &QCheckBox::toggled, this, [this](bool value) {
            prefs.setValue("contactPicture", value);
            if (onListChange) onListChange(false, false);
        });
        connect(names, &QCheckBox::toggled, this, [this](bool value) {
            prefs.setValue("showCorrespondentNames", value);
            if (onListChange) onListChange(true, false);
        });
        connect(dateFormat, &QComboBox::currentIndexChanged, this, [this](int value) {
            prefs.setValue("dateTimeFormat", value);
            if (onListChange) onListChange(true, false);
        });
        navigationReady = true;
        adaptNavigation();
        if (theme->currentIndex()) applyTheme();
    }

    QPalette desktopPalette() const { return desktop; }
    int previewLines() const { return lines->value(); }
    bool senderFirst() const { return sender->isChecked(); }
    bool avatars() const { return pictures->isChecked(); }
    bool correspondentNames() const { return names->isChecked(); }
    MailListPresentation::DateMode dateMode() const {
        return static_cast<MailListPresentation::DateMode>(dateFormat->currentIndex());
    }

    void setDesktopPalette(const QPalette &palette) {
        desktop = palette;
        applyTheme();
    }

    void openFor(const QString &address) {
        account->setText(address);
        if (selectedSection == Storage) refreshStorage();
        sectionScrolls[selectedSection]->verticalScrollBar()->setValue(0);
        adaptNavigation();
        back->setFocus();
    }
};
