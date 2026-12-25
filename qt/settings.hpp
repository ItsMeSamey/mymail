#pragma once
#include <QtWidgets>

class MailSettings final : public QScrollArea {
    QSettings prefs{"SmallThingz", "BetterMail"};
    QPalette desktop = QApplication::palette();
    bool applying = false;
    QLabel *account = new QLabel;
    QLabel *storage = new QLabel;
    QComboBox *theme = new QComboBox;
    QSpinBox *lines = new QSpinBox;
    QCheckBox *sender = new QCheckBox(tr("Sender above subject"));
    QCheckBox *pictures = new QCheckBox(tr("Contact pictures"));
    QTimer scan;
    std::unique_ptr<QDirIterator> entries;
    qint64 bytes = 0;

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
        QScrollArea::changeEvent(event);
        if (!applying && event->type() == QEvent::ApplicationPaletteChange && !theme->currentIndex())
            desktop = QApplication::palette();
    }

public:
    QPushButton *back = new QPushButton(QIcon::fromTheme("go-previous", style()->standardIcon(QStyle::SP_ArrowBack)), tr("Back"));
    std::function<void()> onListChange;

    MailSettings() {
        setWidgetResizable(true);
        setFrameShape(QFrame::NoFrame);
        auto page = new QWidget;
        auto layout = new QVBoxLayout(page);
        int unit = fontMetrics().height();
        layout->setContentsMargins(unit, unit, unit, unit);
        layout->setSpacing(unit);
        auto panel = new QWidget;
        panel->setMaximumWidth(32 * unit);
        auto form = new QFormLayout(panel);
        form->setFieldGrowthPolicy(QFormLayout::AllNonFixedFieldsGrow);
        form->setRowWrapPolicy(QFormLayout::WrapLongRows);
        form->setVerticalSpacing(unit);
        auto title = new QLabel(tr("Settings"));
        auto font = title->font();
        font.setPixelSize(unit + 3);
        font.setWeight(QFont::DemiBold);
        title->setFont(font);
        title->setAccessibleName(title->text());
        form->addRow(back, title);
        account->setTextFormat(Qt::PlainText);
        account->setTextInteractionFlags(Qt::TextSelectableByMouse | Qt::TextSelectableByKeyboard);
        account->setWordWrap(true);
        form->addRow(tr("Account"), account);
        theme->addItems({tr("System"), tr("Light"), tr("Dark")});
        theme->setCurrentIndex(qBound(0, prefs.value("theme", 0).toInt(), 2));
        form->addRow(tr("&Theme"), theme);
        lines->setRange(0, 5);
        lines->setValue(prefs.value("previewLines", 2).toInt());
        form->addRow(tr("&Preview lines"), lines);
        sender->setChecked(prefs.value("senderAboveSubject", false).toBool());
        pictures->setChecked(prefs.value("contactPicture", true).toBool());
        form->addRow(sender);
        form->addRow(pictures);
        form->addRow(tr("Cached mail and images"), storage);
        layout->addWidget(panel);
        layout->setAlignment(panel, Qt::AlignHCenter);
        panel->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Preferred);
        layout->addStretch();
        setWidget(page);
        connect(theme, &QComboBox::currentIndexChanged, this, [this](int value) {
            prefs.setValue("theme", value);
            applyTheme();
        });
        auto update = [this] {
            prefs.setValue("previewLines", previewLines());
            prefs.setValue("senderAboveSubject", senderFirst());
            prefs.setValue("contactPicture", avatars());
            if (onListChange) onListChange();
        };
        connect(lines, &QSpinBox::valueChanged, this, update);
        connect(sender, &QCheckBox::toggled, this, update);
        connect(pictures, &QCheckBox::toggled, this, update);
        connect(&scan, &QTimer::timeout, this, [this] {
            for (int i = 0; i < 64 && entries->hasNext(); ++i) {
                entries->next();
                bytes += entries->fileInfo().size();
            }
            if (!entries->hasNext()) {
                scan.stop();
                storage->setText(QLocale().formattedDataSize(bytes));
                entries.reset();
            }
        });
        if (theme->currentIndex()) applyTheme();
    }

    QPalette desktopPalette() const { return desktop; }
    int previewLines() const { return lines->value(); }
    bool senderFirst() const { return sender->isChecked(); }
    bool avatars() const { return pictures->isChecked(); }

    void setDesktopPalette(const QPalette &palette) {
        desktop = palette;
        applyTheme();
    }

    void openFor(const QString &address) {
        account->setText(address);
        const auto path = QStandardPaths::writableLocation(QStandardPaths::CacheLocation);
        if (path.isEmpty()) {
            storage->setText(tr("Unavailable"));
            return;
        }
        storage->setText(tr("Calculating…"));
        bytes = 0;
        entries = std::make_unique<QDirIterator>(path, QDir::Files | QDir::NoSymLinks, QDirIterator::Subdirectories);
        scan.start(1);
        verticalScrollBar()->setValue(0);
        back->setFocus();
    }
};
