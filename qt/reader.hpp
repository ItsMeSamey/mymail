#pragma once
#include <QtWidgets>
#include "reader_frames.hpp"
#include <atomic>
#include <memory>
#include <optional>
#include <functional>

// Do not fall back to QTextDocument's filesystem, resource or URL providers.
// A valid empty value also stops fallback to the application's default provider.
class PassiveDocument final : public QTextDocument {
    QVector<MailReaderFrames::Registered> presentationFrames;
public:
    explicit PassiveDocument(QObject *owner) : QTextDocument(owner) {}

    void resizePresentationFrames(qreal viewportWidth) {
        MailReaderFrames::resize(presentationFrames,viewportWidth-2*documentMargin());
    }

    void setTypedHtml(const QString &html) {
        presentationFrames.clear();
        const auto plan=MailReaderFrames::prepare(html);
        if (plan.frames.isEmpty()) {
            setHtml(html);
            return;
        }
        setHtml(plan.html);
        presentationFrames=MailReaderFrames::registerTables(*this,plan);
        if (presentationFrames.size()!=plan.frames.size()) {
            // The importer must recognize the same exact table topology.
            // Otherwise retain the previous passive representation, never
            // touch an unrelated user/data table by a guessed ordinal.
            presentationFrames.clear();
            setHtml(html);
            return;
        }
        resizePresentationFrames(textWidth());
    }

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
    QThreadPool parser;
    std::atomic_uint64_t revision{0};
    QString renderedImages;
    bool preparing = false;
    bool explicitPlain = false;

    void install(PassiveDocument *next, bool preserveScroll) {
        const int offset = preserveScroll ? verticalScrollBar()->value() : 0;
        QPointer<QTextDocument> old(document());
        next->setParent(this);
        setDocument(next);
        next->resizePresentationFrames(viewport()->width());
        if (old && old->parent() == this) old->deleteLater();
        if (offset) verticalScrollBar()->setValue(offset);
    }

    void prepare(QString text, bool html, bool preserveScroll, bool heading = true) {
        const auto id = ++revision;
        parser.clear();
        const auto margin = document()->documentMargin();
        const auto face = font();
        const auto options = document()->defaultTextOption();
        const auto width = viewport()->width();
        const bool async = text.size() > (html ? 8192 : 32768) || (html && text.contains("data:image/"));
        preparing = async;
        if (async && !preserveScroll && !document()->isEmpty()) {
            auto blank = new PassiveDocument(this);
            blank->setDocumentMargin(margin);
            blank->setDefaultTextOption(options);
            install(blank, false);
        }
        auto build = [=] {
            auto doc = std::make_unique<PassiveDocument>(nullptr);
            doc->setUndoRedoEnabled(false);
            doc->setDefaultFont(face);
            doc->setDefaultTextOption(options);
            doc->setDocumentMargin(margin);
            doc->setTextWidth(width);
            if (html) doc->setTypedHtml(text);
            else {
                doc->setPlainText(text);
                if (heading && !text.isEmpty()) {
                    QTextCursor title(doc.get());
                    title.select(QTextCursor::BlockUnderCursor);
                    QTextCharFormat heading;
                    heading.setFontWeight(QFont::DemiBold);
                    heading.setProperty(QTextFormat::FontSizeAdjustment, 1);
                    title.mergeCharFormat(heading);
                }
            }
            return doc;
        };
        if (!async) {
            install(build().release(), preserveScroll);
            if (onPrintReadinessChanged) onPrintReadinessChanged();
            return;
        }
        if (onPrintReadinessChanged) onPrintReadinessChanged();
        viewport()->update();
        auto gui = thread();
        // Only the worker touches this document until it has been moved to the UI thread.
        parser.start([this, gui, id, build, preserveScroll] {
            auto doc = build();
            if (id != revision) return;
            (void)doc->size(); // Resolve text layout and embedded rasters off the UI thread.
            if (id != revision) return;
            doc->moveToThread(gui);
            QMetaObject::invokeMethod(this, [this, id, preserveScroll, doc = std::move(doc)]() mutable {
                if (id != revision) return;
                preparing = false;
                install(doc.release(), preserveScroll);
                if (onPrintReadinessChanged) onPrintReadinessChanged();
            }, Qt::QueuedConnection);
        });
    }

public:
    struct PrintDocument {
        QPointer<QTextDocument> document;
        quint64 generation;
        int anchor, position;
        bool hasSelection() const { return anchor != position; }
    };

    // The reader can replace its QTextDocument without changing the admitted
    // message JSON (for example, when cached images finish rendering).
    // Never print a different document/cursor than the dialog admitted.
    std::function<void()> onPrintReadinessChanged;
    bool printReady() const { return !preparing && !document()->isEmpty(); }
    std::optional<PrintDocument> capturePrint() const {
        if (!printReady()) return std::nullopt;
        const auto cursor = textCursor();
        return PrintDocument{document(), revision.load(), cursor.anchor(), cursor.position()};
    }
    bool admitsPrint(const PrintDocument &origin) const {
        if (!printReady() || !origin.document || origin.document.data() != document() ||
            origin.generation != revision.load()) return false;
        const auto cursor = textCursor();
        return cursor.anchor() == origin.anchor && cursor.position() == origin.position;
    }

    MessageReader() {
        parser.setMaxThreadCount(1);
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

    ~MessageReader() override {
        ++revision;
        parser.clear();
        parser.waitForDone();
    }

    void display(const QJsonObject &state) {
        explicitPlain = false;
        renderedImages.clear();
        const auto rich = state.value("rich").toString();
        if (!rich.isEmpty()) prepare(rich, true, false);
        else prepare(state.value("body").toString(), false, false);
    }

    // The passive source route returns actual body text, not our synthetic
    // metadata heading. Preserve first paragraph and blank lines verbatim.
    void displayPlain(const QString &text) {
        explicitPlain = true;
        renderedImages.clear();
        prepare(text, false, false, false);
    }

    void showImages(const QString &html) {
        if (html == renderedImages) return;
        renderedImages = html;
        prepare(html, true, true);
    }

    QString emptyStateText() const {
        return explicitPlain ? tr("No plain text content") : tr("Select a message");
    }

    QVariant loadResource(int, const QUrl &) override { return QByteArray{}; }

protected:
    void resizeEvent(QResizeEvent *event) override {
        QTextBrowser::resizeEvent(event);
        if (auto *doc=dynamic_cast<PassiveDocument *>(document()))
            doc->resizePresentationFrames(viewport()->width());
    }

    void paintEvent(QPaintEvent *event) override {
        QTextBrowser::paintEvent(event);
        if (preparing || !document()->isEmpty()) return;
        QPainter painter(viewport());
        painter.setPen(palette().color(QPalette::PlaceholderText));
        painter.drawText(viewport()->rect().adjusted(12, 0, -12, 0),
            Qt::AlignCenter | Qt::TextWordWrap, emptyStateText());
    }

    void doSetSource(const QUrl &, QTextDocument::ResourceType) override {}
};
