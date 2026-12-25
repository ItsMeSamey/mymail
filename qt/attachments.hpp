#pragma once
#include <QtWidgets>
#include <QMimeDatabase>
#include <QTemporaryFile>

namespace MailAttachments {
enum class Choice { Cancelled, Open, Save, SaveAll };
struct Selection {
    Choice choice = Choice::Cancelled;
    int row = -1;
};

// Capture the selected reader before entering nested modal event loops.
// Deliberate saves may finish in the background, but only the exact admitted
// mailbox page remains valid; opening a viewer additionally requires the
// same continuously admitted reader view.
struct Receipt {
    QJsonObject page;
    quint64 mailboxEpoch, viewEpoch;
};
inline bool sameMailbox(const Receipt &receipt, const QJsonObject &page, quint64 mailboxEpoch) {
    return receipt.mailboxEpoch == mailboxEpoch && receipt.page == page;
}
inline bool admitsView(const Receipt &receipt, const QJsonObject &page, quint64 mailboxEpoch,
                       quint64 viewEpoch, bool visibleReaderSelected) {
    return visibleReaderSelected && receipt.viewEpoch == viewEpoch && sameMailbox(receipt, page, mailboxEpoch);
}


// A native scrollable attachment sheet, separate from the reader itself.
inline Selection choose(QWidget *owner, const QJsonArray &parts) {
    if (parts.isEmpty()) return {};
    QDialog sheet(owner);
    sheet.setWindowTitle(QObject::tr("Attachments"));
    sheet.setWindowModality(Qt::WindowModal);
    QVBoxLayout layout(&sheet);
    QTreeWidget list;
    list.setColumnCount(2);
    list.setHeaderLabels({QObject::tr("File"), QObject::tr("Size")});
    list.setRootIsDecorated(false);
    list.setUniformRowHeights(true);
    list.setSelectionMode(QAbstractItemView::SingleSelection);
    list.setAlternatingRowColors(true);
    list.setTextElideMode(Qt::ElideMiddle);
    list.header()->setSectionResizeMode(0, QHeaderView::Stretch);
    list.header()->setSectionResizeMode(1, QHeaderView::ResizeToContents);
    QMimeDatabase types;
    for (const auto &entry : parts) {
        const auto part = entry.toObject();
        const auto name = part.value("name").toString();
        auto item = new QTreeWidgetItem(&list, {name, QLocale().formattedDataSize(part.value("size").toInteger())});
        item->setIcon(0, QIcon::fromTheme(types.mimeTypeForFile(name, QMimeDatabase::MatchExtension).iconName(),
            sheet.style()->standardIcon(QStyle::SP_FileIcon)));
        item->setToolTip(0, "<qt>" + name.toHtmlEscaped() + "</qt>");
        item->setTextAlignment(1, Qt::AlignRight | Qt::AlignVCenter);
    }
    layout.addWidget(&list);
    QDialogButtonBox buttons(QDialogButtonBox::Cancel);
    auto open = buttons.addButton(QObject::tr("Open"), QDialogButtonBox::ActionRole);
    open->setIcon(QIcon::fromTheme("document-open"));
    auto save = buttons.addButton(QObject::tr("Save…"), QDialogButtonBox::ActionRole);
    save->setIcon(QIcon::fromTheme("document-save"));
    auto all = buttons.addButton(QObject::tr("Save All…"), QDialogButtonBox::ActionRole);
    all->setIcon(QIcon::fromTheme("document-save-all"));
    layout.addWidget(&buttons);
    const auto done = [&](Choice choice) {
        if (choice == Choice::SaveAll || list.currentItem()) sheet.done(static_cast<int>(choice));
    };
    QObject::connect(open, &QPushButton::clicked, &sheet, [&] { done(Choice::Open); });
    QObject::connect(save, &QPushButton::clicked, &sheet, [&] { done(Choice::Save); });
    QObject::connect(all, &QPushButton::clicked, &sheet, [&] { done(Choice::SaveAll); });
    QObject::connect(&list, &QTreeWidget::itemDoubleClicked, &sheet,
        [&](QTreeWidgetItem *, int) { done(Choice::Open); });
    QObject::connect(&buttons, &QDialogButtonBox::rejected, &sheet, &QDialog::reject);
    list.setCurrentItem(list.topLevelItem(0));
    buttons.button(QDialogButtonBox::Cancel)->setDefault(true);
    const int unit = sheet.fontMetrics().height();
    sheet.resize(QSize(34*unit, int(qBound(qsizetype{9}, parts.size() + qsizetype{5}, qsizetype{22}))*unit)
        .boundedTo(sheet.screen()->availableGeometry().size() * .85));
    const auto result = static_cast<Choice>(sheet.exec());
    return {result, list.indexOfTopLevelItem(list.currentItem())};
}

inline QString safeName(QString name) {
    // Treat both separators as separators, also reject Windows drive/ADS
    // syntax and control characters. Never trust attachment-provided paths.
    name.replace('\\', '/');
    name = name.section('/', -1).trimmed();
    for (qsizetype i = 0; i < name.size(); ++i) {
        const QChar c = name.at(i);
        if (c.isNull() || c.category() == QChar::Other_Control || c.category() == QChar::Other_Format ||
            QStringLiteral(":*?\"<>|").contains(c)) name[i] = '_';
    }
    while (name.endsWith('.') || name.endsWith(' ')) name.chop(1);
    if (name.isEmpty() || name == "." || name == "..") name = "attachment.bin";
    return name;
}

// Stage in the destination directory and rename without overwrite. A second
// writer winning the name after our existence check cannot be clobbered.
inline QString saveUnique(const QDir &directory, const QString &name, const QByteArray &bytes) {
    QTemporaryFile staging(directory.filePath(".bettermail-attachment-XXXXXX"));
    if (!staging.open() || staging.write(bytes) != bytes.size() || !staging.flush()) return {};
    staging.close();
    const QFileInfo original(safeName(name));
    const auto suffix = original.completeSuffix();
    const auto base = original.baseName();
    for (int i = 0; i < 10000; ++i) {
        const auto numbered = i == 0 ? original.fileName() :
            base + QString(" (%1)").arg(i) + (suffix.isEmpty() ? QString() : "." + suffix);
        const auto path = directory.filePath(numbered);
        const QFileInfo existing(path);
        if (existing.exists() || existing.isSymLink()) continue;
        if (staging.rename(path)) {
            staging.setAutoRemove(false);
            return path;
        }
        // Retry only a conflicting name, not arbitrary I/O failures.
        const QFileInfo raced(path);
        if (!raced.exists() && !raced.isSymLink()) return {};
    }
    return {};
}

inline bool canOpen(const QString &path) {
    const QFileInfo file(path);
    if (!file.isFile() || file.isSymLink() || file.isExecutable()) return false;
    // Only a positively identified, conventional data format is eligible for
    // Open. Unknown/active formats remain Save-only, including archives,
    // scripts, HTML/SVG, executable wrappers and desktop shortcuts.
    static const QHash<QString, QStringList> allowed{
        {"txt", {"text/plain"}}, {"log", {"text/plain"}}, {"csv", {"text/csv", "text/plain"}},
        {"pdf", {"application/pdf"}},
        {"png", {"image/png"}}, {"jpg", {"image/jpeg"}}, {"jpeg", {"image/jpeg"}},
        {"gif", {"image/gif"}}, {"webp", {"image/webp"}}, {"bmp", {"image/bmp", "image/x-ms-bmp"}},
        {"tif", {"image/tiff"}}, {"tiff", {"image/tiff"}},
        {"mp3", {"audio/mpeg"}}, {"wav", {"audio/x-wav", "audio/wav"}}, {"flac", {"audio/flac", "audio/x-flac"}},
        {"ogg", {"audio/ogg", "application/ogg"}}, {"opus", {"audio/ogg", "audio/opus"}},
        {"m4a", {"audio/mp4", "audio/x-m4a"}}, {"mp4", {"video/mp4"}}, {"webm", {"video/webm"}},
        {"mkv", {"video/x-matroska"}}, {"mov", {"video/quicktime"}},
    };
    const auto candidate = allowed.constFind(file.suffix().toLower());
    if (candidate == allowed.constEnd()) return false;
    QMimeDatabase types;
    const auto mime = types.mimeTypeForFile(path, QMimeDatabase::MatchContent).name();
    if (!candidate.value().contains(mime)) return false;
    if (mime == "text/plain" || mime == "text/csv") {
        QFile input(path);
        if (!input.open(QIODevice::ReadOnly)) return false;
        auto text = input.read(4096);
        if (text.startsWith("\xef\xbb\xbf")) text.remove(0, 3);
        text = text.trimmed();
        if (text.startsWith("#!") || text.startsWith("[Desktop Entry]") ||
            text.startsWith("[InternetShortcut]")) return false;
    }
    return true;
}
}
