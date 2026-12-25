#pragma once
#include <QtWidgets>
#include <QMimeDatabase>
#include <QShortcut>
#include <QTextDocument>
#include <QUuid>
#include <functional>

class Composer final : public QDialog {
    QMap<QString, QLineEdit *> headers;
    QScrollArea *scroll;
    QPlainTextEdit *body;
    QCheckBox *receipt;
    QLabel error;
    QWidget *attachments;
    QListWidget *files;
    QToolButton *removeFile;
    QLabel *total;
    qint64 attachedBytes = 0;

    void updateFiles() {
        // Show only the native rows that actually exist, capped at three;
        // larger attachment lists remain scrollable instead of stealing the
        // message editor's vertical space.
        const int rows = qMin(3, files->count());
        if (rows) {
            int height = 2 * files->frameWidth();
            for (int row = 0; row < rows; ++row) {
                const int hint = files->sizeHintForRow(row);
                height += hint > 0 ? hint : files->fontMetrics().height() + 6;
            }
            files->setFixedHeight(height);
        }
        files->setVisible(rows > 0);
        removeFile->setVisible(files->count() > 0);
        removeFile->setEnabled(files->currentRow() >= 0);
        total->setText(files->count() ? QLocale().formattedDataSize(attachedBytes) : QString());
    }

    void attachFiles() {
        const auto paths = QFileDialog::getOpenFileNames(this, tr("Attach files"));
        if (paths.isEmpty()) return;
        if (paths.size() > 16 - files->count()) return finishSaving(tr("Attach up to 16 files."));
        // Capture bytes at selection so a subsequent path replacement cannot change the send.
        QList<QByteArray> data;
        qint64 bytes = attachedBytes;
        for (const auto &path : paths) {
            QFileInfo info(path);
            const auto name = info.fileName();
            static const QRegularExpression unsafeName(QStringLiteral(R"([\\\p{Cc}\x{061c}\x{200e}\x{200f}\x{202a}-\x{202e}\x{2066}-\x{2069}])"));
            if (name.trimmed().isEmpty() || name.toUtf8().size() > 255 || name.contains(unsafeName))
                return finishSaving(tr("Choose a file with a shorter, plain filename."));
            QFile file(path);
            if (!info.isFile() || !file.open(QIODevice::ReadOnly) || file.isSequential())
                return finishSaving(tr("Cannot read the selected file."));
            const auto size = file.size();
            if (size < 0 || size > 12 * 1024 * 1024 - bytes)
                return finishSaving(tr("Attachments can total up to 12 MiB."));
            auto contents = file.read(size + 1);
            if (file.error() != QFileDevice::NoError || contents.size() != size || !file.atEnd())
                return finishSaving(tr("File changed or could not be read."));
            bytes += size;
            data.append(contents);
        }
        for (qsizetype i = 0; i < paths.size(); ++i) {
            const auto name = QFileInfo(paths[i]).fileName();
            auto item = new QListWidgetItem(name, files);
            item->setToolTip(Qt::convertFromPlainText(name + " · " + QLocale().formattedDataSize(data[i].size())));
            item->setData(Qt::UserRole, data[i]);
        }
        attachedBytes = bytes;
        files->setCurrentRow(files->count() - 1);
        updateFiles();
        finishSaving({});
        files->setFocus();
        scroll->ensureWidgetVisible(files, 0, 8);
    }

    QString parentId;
    bool saving = false;
    bool initialReceipt = false;
    QJsonObject localOwner, localReceipt;
    QString localCreateToken;
    QPushButton *localSave = nullptr;
    bool uncertain = false;
    bool initialSaveUncertain = false;
    bool hasContent() const {
        if (files->count() || !body->toPlainText().isEmpty()) return true;
        for (auto field : headers) if (!field->text().isEmpty()) return true;
        return false;
    }

public:
    QDialogButtonBox buttons{QDialogButtonBox::Save | QDialogButtonBox::Cancel};
    std::function<void()> saveLocal, discardLocal;
    const QJsonObject &draftOwner() const { return localOwner; }
    const QJsonObject &draftReceipt() const { return localReceipt; }
    const QString &draftCreateToken() const { return localCreateToken; }
    bool deliveryUncertain() const { return uncertain; }
    bool draftSaveUnconfirmed() const { return initialSaveUncertain && localReceipt.isEmpty(); }
    void setDraftReceipt(const QJsonObject &value) {
        localReceipt = value;
        initialSaveUncertain = false;
        uncertain = value.value("uncertain").toBool();
    }
    void markUncertain() { uncertain = true; }
    void markDraftSaveUncertain() { if (localReceipt.isEmpty()) initialSaveUncertain = true; }

    explicit Composer(QWidget *parent) : QDialog(parent) {
        setWindowTitle(tr("New message"));
        setWindowModality(Qt::WindowModal);
        resize(QSize(580, 510).boundedTo(parent->screen()->availableGeometry().size() * 0.9));
        auto layout = new QVBoxLayout(this);
        scroll = new QScrollArea(this);
        scroll->setFrameShape(QFrame::NoFrame);
        scroll->setWidgetResizable(true);
        auto content = new QWidget;
        auto form = new QFormLayout(content);
        form->setContentsMargins(0, 0, 0, 0);
        form->setRowWrapPolicy(QFormLayout::WrapLongRows);
        form->setFieldGrowthPolicy(QFormLayout::AllNonFixedFieldsGrow);
        form->setSizeConstraint(QLayout::SetMinimumSize);
        scroll->setWidget(content);
        layout->addWidget(scroll, 1);
        auto header = [&](QString key, QString label) {
            auto field = new QLineEdit;
            headers.insert(key, field);
            form->addRow(label, field);
        };
        header("to", tr("&To"));
        header("cc", tr("Cc"));
        header("bcc", tr("Bcc"));
        header("replyTo", tr("Reply-To"));
        header("subject", tr("&Subject"));
        body = new QPlainTextEdit(content);
        receipt = new QCheckBox(tr("Request read receipt"), content);
        body->setAccessibleName(tr("Message"));
        body->setTabChangesFocus(true);
        body->setMinimumHeight(body->fontMetrics().lineSpacing() * 5);
        body->setWordWrapMode(QTextOption::WrapAtWordBoundaryOrAnywhere);
        body->document()->setDocumentMargin(10);
        form->addRow(body);
        form->addRow(receipt);
        attachments = new QWidget(content);
        auto fileLayout = new QVBoxLayout(attachments);
        fileLayout->setContentsMargins(0, 0, 0, 0);
        auto tools = new QHBoxLayout;
        auto attach = new QPushButton(QIcon::fromTheme("mail-attachment"), tr("&Attach…"));
        attach->setAutoDefault(false);
        total = new QLabel;
        removeFile = new QToolButton;
        removeFile->setIcon(QIcon::fromTheme("list-remove", style()->standardIcon(QStyle::SP_DialogCloseButton)));
        removeFile->setObjectName("mailComposerRemoveAttachment");
        removeFile->setToolTip(tr("Remove selected attachment"));
        removeFile->setAccessibleName(removeFile->toolTip());
        tools->addWidget(attach);
        tools->addWidget(total, 1);
        tools->addWidget(removeFile);
        fileLayout->addLayout(tools);
        files = new QListWidget;
        files->setObjectName("mailComposerAttachments");
        files->setAccessibleName(tr("Attachments"));
        files->setTextElideMode(Qt::ElideMiddle);
        files->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
        files->setVerticalScrollBarPolicy(Qt::ScrollBarAsNeeded);
        files->setSpacing(0);
        files->setUniformItemSizes(true);
        files->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
        fileLayout->addWidget(files);
        form->addRow(attachments);
        connect(attach, &QPushButton::clicked, this, &Composer::attachFiles);
        connect(files, &QListWidget::currentRowChanged, this, [this](int row) { removeFile->setEnabled(row >= 0); });
        auto remove = [this] {
            if (auto item = files->takeItem(files->currentRow())) {
                attachedBytes -= item->data(Qt::UserRole).toByteArray().size();
                delete item;
                updateFiles();
            }
        };
        connect(removeFile, &QToolButton::clicked, this, remove);
        auto forget = new QShortcut(QKeySequence::Delete, files);
        forget->setContext(Qt::WidgetShortcut);
        connect(forget, &QShortcut::activated, this, remove);
        error.setTextFormat(Qt::PlainText);
        error.setWordWrap(true);
        layout->addWidget(&error);
        layout->addWidget(&buttons);
        buttons.button(QDialogButtonBox::Save)->setText(tr("Send…"));
        localSave = buttons.addButton(tr("Save local draft"), QDialogButtonBox::ActionRole);
        localSave->setAutoDefault(false);
        connect(localSave, &QPushButton::clicked, this, [this] { if (!saving && saveLocal) saveLocal(); });
        connect(&buttons, &QDialogButtonBox::rejected, this, &Composer::reject);
        updateFiles();
    }

    bool edit(const QJsonObject &fields, const QJsonObject &owner = {}, const QJsonObject &draft = {}) {
        const auto parts = fields.value("attachments").toArray();
        if (parts.size() > 16) return false;
        QList<QPair<QJsonObject,QByteArray>> owned;
        qint64 totalBytes = 0;
        for (const auto &raw : parts) {
            const auto part = raw.toObject();
            const auto name = part.value("name").toString();
            if (part.contains("kind") && (part.value("kind") != "rfc822" ||
                part.value("type") != "message/rfc822")) return false;
            auto bytes = QByteArray::fromBase64Encoding(part.value("data").toString().toLatin1(), QByteArray::AbortOnBase64DecodingErrors);
            if (name.isEmpty() || !bytes || bytes.decoded.size() != part.value("size").toInteger(-1) ||
                bytes.decoded.size() > 12 * 1024 * 1024 - totalBytes) return false;
            totalBytes += bytes.decoded.size();
            owned.append(QPair<QJsonObject,QByteArray>{part, std::move(bytes.decoded)});
        }
        files->clear();
        attachedBytes = totalBytes;
        for (const auto &entry : owned) {
            auto *item = new QListWidgetItem(entry.first.value("name").toString(), files);
            item->setData(Qt::UserRole, entry.second);
            item->setData(Qt::UserRole + 1, entry.first.value("type").toString());
            item->setData(Qt::UserRole + 2, entry.first.value("kind").toString());
            auto tooltip = item->text() + " · " + QLocale().formattedDataSize(entry.second.size());
            if (entry.first.value("kind") == "rfc822") tooltip += "\n" + tr("Original message, including its headers and attachments");
            item->setToolTip(Qt::convertFromPlainText(tooltip));
        }
        updateFiles();
        localOwner = owner;
        localReceipt = draft;
        initialSaveUncertain = false;
        localCreateToken = (QUuid::createUuid().toString(QUuid::WithoutBraces) +
                            QUuid::createUuid().toString(QUuid::WithoutBraces)).remove('-').toLower();
        uncertain = fields.value("uncertain").toBool() || draft.value("uncertain").toBool();
        localSave->setVisible(!localOwner.isEmpty());
        parentId = fields.value("parent").toString();
        auto primary = buttons.button(QDialogButtonBox::Save);
        primary->setIcon(QIcon::fromTheme("mail-send"));
        for (auto it = headers.begin(); it != headers.end(); ++it)
            it.value()->setText(fields.value(it.key()).toString());
        initialReceipt = fields["receipt"].toBool();
        receipt->setChecked(initialReceipt);
        body->setPlainText(fields["body"].toString());
        body->document()->setModified(false);
        finishSaving({});
        open();
        QWidget *target = body;
        if (headers["to"]->text().isEmpty()) target = headers["to"];
        target->setFocus();
        scroll->ensureWidgetVisible(target, 0, 8);
        if (uncertain) finishSaving(tr("Previous delivery may have succeeded. Check Sent before resending."));
        return true;
    }

    QJsonObject changes() const {
        QJsonObject values;
        for (auto it = headers.begin(); it != headers.end(); ++it)
            if (it.value()->isModified()) values.insert(it.key(), it.value()->text());
        if (body->document()->isModified()) values["body"] = body->toPlainText();
        if (initialReceipt != receipt->isChecked()) values["receipt"] = receipt->isChecked();
        return values;
    }

    QJsonObject message() const {
        QJsonObject values{{"body", body->toPlainText()}, {"receipt", receipt->isChecked()}, {"parent", parentId}, {"uncertain", uncertain}};
        for (auto it = headers.begin(); it != headers.end(); ++it)
            values.insert(it.key(), it.value()->text());
        QJsonArray parts;
        QMimeDatabase types;
        for (int i = 0; i < files->count(); ++i) {
            const auto item = files->item(i);
            const auto name = item->text();
            const auto contents = item->data(Qt::UserRole).toByteArray();
            const auto storedType = item->data(Qt::UserRole + 1).toString();
            QJsonObject part{{"name", name},
                {"type", storedType.isEmpty() ? types.mimeTypeForFile(name, QMimeDatabase::MatchExtension).name() : storedType},
                {"size", contents.size()}, {"data", QString::fromLatin1(contents.toBase64())}};
            if (item->data(Qt::UserRole + 2).toString() == "rfc822") part["kind"] = "rfc822";
            parts.append(part);
        }
        values["attachments"] = parts;
        return values;
    }

    bool confirmSubject() {
        auto field = headers.value("subject");
        if (!field->text().trimmed().isEmpty()) return true;
        QMessageBox warning(QMessageBox::Question, tr("No subject"), tr("Send without a subject?"),
                            QMessageBox::NoButton, this);
        auto edit = warning.addButton(tr("Add subject"), QMessageBox::RejectRole);
        auto proceed = warning.addButton(tr("Continue"), QMessageBox::AcceptRole);
        warning.setDefaultButton(edit);
        warning.exec();
        if (warning.clickedButton() == proceed) return true;
        field->setFocus();
        scroll->ensureWidgetVisible(field);
        return false;
    }

    // No IMAP or message-derived values are trusted as submission credentials.
    QJsonObject confirmSubmission() {
        QDialog dialog(this);
        dialog.setWindowTitle(tr("Send message"));
        QFormLayout form(&dialog);
        form.setRowWrapPolicy(QFormLayout::WrapLongRows);
        QLineEdit sender, server, username, password;
        password.setEchoMode(QLineEdit::Password);
        server.setPlaceholderText("smtp.example.org");
        form.addRow(tr("&From"), &sender);
        form.addRow(tr("&SMTP server · TLS · 465"), &server);
        form.addRow(tr("&Username"), &username);
        form.addRow(tr("App &password"), &password);
        QDialogButtonBox actions(QDialogButtonBox::Cancel);
        auto submit = actions.addButton(tr("Send"), QDialogButtonBox::AcceptRole);
        submit->setEnabled(false);
        actions.button(QDialogButtonBox::Cancel)->setDefault(true);
        form.addRow(&actions);
        for (auto field : {&sender, &server, &username, &password})
            connect(field, &QLineEdit::textChanged, &dialog, [&] {
                submit->setEnabled(!sender.text().trimmed().isEmpty() && !server.text().trimmed().isEmpty()
                    && !username.text().trimmed().isEmpty() && !password.text().isEmpty());
            });
        connect(&actions, &QDialogButtonBox::accepted, &dialog, &QDialog::accept);
        connect(&actions, &QDialogButtonBox::rejected, &dialog, &QDialog::reject);
        if (dialog.exec() != QDialog::Accepted) return {};
        return {{"from", sender.text().trimmed()}, {"host", server.text()},
                {"user", username.text()}, {"password", password.text()}};
    }

    void beginSaving() {
        saving = true;
        setEnabled(false);
    }

    void finishSaving(QString message) {
        saving = false;
        setEnabled(true);
        error.setText(message);
        error.setVisible(!message.isEmpty());
    }

    void reject() override {
        if (saving) return;
        if (!localOwner.isEmpty() && (hasContent() || !localReceipt.isEmpty() || initialSaveUncertain)) {
            QMessageBox prompt(QMessageBox::Question, tr("Save or discard message?"),
                localReceipt.isEmpty() ? (initialSaveUncertain ?
                    tr("A previous save may have completed. Save again to check, or close and inspect Local drafts; closing does not remove an unconfirmed file.") :
                    tr("Save to Local drafts on this device, or discard?")) :
                    tr("Save changes to this local draft, or delete the saved draft?"),
                QMessageBox::Cancel, this);
            auto *save = prompt.addButton(tr("Save local draft"), QMessageBox::AcceptRole);
            auto *discard = prompt.addButton(initialSaveUncertain ? tr("Close editor") : tr("Discard"), QMessageBox::DestructiveRole);
            prompt.setDefaultButton(QMessageBox::Cancel);
            prompt.exec();
            if (prompt.clickedButton() == save && saveLocal) saveLocal();
            else if (prompt.clickedButton() == discard) {
                if (!localReceipt.isEmpty() && discardLocal) discardLocal();
                else QDialog::reject();
            }
            return;
        }
        if ((files->count() || !changes().isEmpty()) && QMessageBox::question(this, tr("New message"),
            tr("Discard unsaved edits?"), QMessageBox::Discard | QMessageBox::Cancel,
            QMessageBox::Cancel) != QMessageBox::Discard) return;
        QDialog::reject();
    }

    void done(int result) override {
        for (auto field : headers) field->clear();
        body->clear();
        files->clear();
        attachedBytes = 0;
        updateFiles();
        localOwner = {};
        localReceipt = {};
        localCreateToken.clear();
        initialSaveUncertain = false;
        uncertain = false;
        QDialog::done(result);
    }
};
