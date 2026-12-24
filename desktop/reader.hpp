#pragma once
#include <QtWidgets>

// Do not fall back to QTextDocument's filesystem, resource or URL providers.
// A valid empty value also stops fallback to the application's default provider.
class PassiveDocument final : public QTextDocument {
public:
    explicit PassiveDocument(QObject *owner) : QTextDocument(owner) {}

protected:
    QVariant loadResource(int, const QUrl &) override { return QByteArray{}; }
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
        else setPlainText(state.value("body").toString());
        moveCursor(QTextCursor::Start);
    }

    QVariant loadResource(int, const QUrl &) override { return QByteArray{}; }

protected:
    void doSetSource(const QUrl &, QTextDocument::ResourceType) override {}
};
