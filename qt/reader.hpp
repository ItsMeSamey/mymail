#pragma once
#include <QtWidgets>

// Do not fall back to QTextDocument's filesystem, resource or URL providers.
// A valid empty value also stops fallback to the application's default provider.
class PassiveDocument final : public QTextDocument {
public:
    explicit PassiveDocument(QObject *owner) : QTextDocument(owner) {}

protected:
    QVariant loadResource(int type, const QUrl &url) override {
        if (type != ImageResource || url.scheme() != "data") return QByteArray{};
        const auto uri = url.toEncoded();
        const auto comma = uri.indexOf(',');
        const auto header = uri.left(comma);
        if (comma < 0 || uri.size() > 3 * 1024 * 1024 || !header.startsWith("data:image/") ||
            !header.endsWith(";base64")) return QByteArray{};
        const auto format = header.sliced(11).chopped(7);
        if (format != "png" && format != "jpeg" && format != "gif" && format != "webp")
            return QByteArray{};
        auto bytes = QByteArray::fromBase64(uri.mid(comma + 1), QByteArray::AbortOnBase64DecodingErrors);
        QBuffer buffer(&bytes);
        buffer.open(QIODevice::ReadOnly);
        QImageReader image(&buffer, format);
        image.setAutoDetectImageFormat(false);
        const auto size = image.size();
        if (size.isEmpty() || qint64(size.width()) * size.height() > 8000000) return QByteArray{};
        const int width = qBound(240, int(textWidth() - 2 * documentMargin()), 1200);
        if (size.width() > width) image.setScaledSize(size.scaled(width, size.height(), Qt::KeepAspectRatio));
        return image.read();
    }
};

class MessageReader final : public QTextBrowser {
public:
    MessageReader() {
        setDocument(new PassiveDocument(this));
        setOpenLinks(false);
        setOpenExternalLinks(false);
        setAcceptDrops(false);
        setUndoRedoEnabled(false);
        setTextInteractionFlags(Qt::TextBrowserInteraction | Qt::TextSelectableByKeyboard);
        connect(this, &QTextBrowser::anchorClicked, this, [this](const QUrl &url) {
            if (!url.isValid() || url.host().isEmpty() || !url.userInfo().isEmpty() ||
                (url.scheme() != "http" && url.scheme() != "https")) return;
            // Show the encoded destination independently of the sender's link text.
            const auto address = url.toString(QUrl::FullyEncoded);
            QDialog dialog(this);
            dialog.setWindowTitle(tr("Web address"));
            QVBoxLayout layout(&dialog);
            QPlainTextEdit preview(address);
            preview.setReadOnly(true);
            preview.setAccessibleName(dialog.windowTitle());
            preview.setWordWrapMode(QTextOption::WrapAnywhere);
            preview.setMaximumHeight(preview.fontMetrics().lineSpacing() * 6);
            layout.addWidget(&preview);
            QDialogButtonBox actions(QDialogButtonBox::Cancel);
            actions.addButton(tr("Copy link"), QDialogButtonBox::AcceptRole);
            connect(&actions, &QDialogButtonBox::accepted, &dialog, &QDialog::accept);
            connect(&actions, &QDialogButtonBox::rejected, &dialog, &QDialog::reject);
            layout.addWidget(&actions);
            if (dialog.exec() == QDialog::Accepted) QApplication::clipboard()->setText(address);
        });
    }

    void display(const QJsonObject &state) {
        const auto rich = state.value("rich").toString();
        if (!rich.isEmpty()) setHtml(rich);
        else {
            const auto body = state.value("body").toString();
            setPlainText(body);
            if (!body.isEmpty()) {
                QTextCursor title(document());
                title.select(QTextCursor::BlockUnderCursor);
                QTextCharFormat heading;
                heading.setFontWeight(QFont::DemiBold);
                heading.setProperty(QTextFormat::FontSizeAdjustment, 1);
                title.mergeCharFormat(heading);
            }
        }
        moveCursor(QTextCursor::Start);
    }

    QVariant loadResource(int, const QUrl &) override { return QByteArray{}; }

protected:
    void paintEvent(QPaintEvent *event) override {
        QTextBrowser::paintEvent(event);
        if (!document()->isEmpty()) return;
        QPainter painter(viewport());
        painter.setPen(palette().color(QPalette::PlaceholderText));
        painter.drawText(viewport()->rect().adjusted(12, 0, -12, 0),
            Qt::AlignCenter | Qt::TextWordWrap, tr("Select a message"));
    }

    void doSetSource(const QUrl &, QTextDocument::ResourceType) override {}
};
