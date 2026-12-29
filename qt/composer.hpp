#pragma once
#include <QtWidgets>
#include <QMimeDatabase>
#include <QShortcut>
#include <QTextDocument>
#include <QUuid>
#include <functional>
#include <thread>
#include "composer_input.hpp"

class Composer final : public MailComposerInput::FileDropTarget<QDialog> {
    QMap<QString, QLineEdit *> headers;
    QScrollArea *scroll;
    QPlainTextEdit *body;
    QCheckBox *receipt;
    QLabel error;
    QWidget *attachments;
    QListWidget *files;
    QToolButton *removeFile;
    QLabel *total;
    QLabel *attachmentStatus;
    QPushButton *attachButton;
    QPushButton *cancelAttachmentButton;
    qint64 attachedBytes = 0;
    std::shared_ptr<MailComposerInput::Job> attachmentJob;
    bool sendWasEnabled=false,localSaveWasEnabled=false;
    quint64 draftGeneration=0;
    bool attachmentActive() const { return attachmentJob && !attachmentJob->cancelled.load(); }

    void setAttachmentStatus(const QString &message) {
        attachmentStatus->setText(message);
        attachmentStatus->setVisible(!message.isEmpty());
    }
    QString attachmentError(MailComposerInput::Error code) const {
        using Error=MailComposerInput::Error;
        switch (code) {
        case Error::TooMany: return tr("Attach up to 16 files.");
        case Error::TooLarge: return tr("Attachments can total up to 12 MiB.");
        case Error::Name: return tr("Choose a file with a shorter, plain filename.");
        case Error::Read: return tr("Cannot read the selected file.");
        case Error::Changed: return tr("File changed or could not be read.");
        case Error::Cancelled: return tr("Attachment cancelled.");
        case Error::None: return {};
        }
        return tr("Cannot attach files.");
    }
    void restoreAttachmentActions() {
        buttons.button(QDialogButtonBox::Save)->setEnabled(sendWasEnabled);
        localSave->setEnabled(localSaveWasEnabled);
    }
    void cancelAttachment(bool announce) {
        if (attachmentJob && !attachmentJob->cancelled.exchange(true)) {
            restoreAttachmentActions();
            setAttachmentStatus(announce?tr("Attachment cancelled."):QString());
            // Keep the one worker slot until it really completes. A
            // cancelled slow file cannot accumulate duplicate readers.
            updateFiles();
        }
    }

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
        removeFile->setEnabled(!attachmentActive() && files->currentRow() >= 0);
        attachButton->setEnabled(!attachmentJob);
        cancelAttachmentButton->setVisible(attachmentActive());
        total->setText(files->count() ? QLocale().formattedDataSize(attachedBytes) : QString());
    }

    void attachFiles() {
        if (saving || attachmentJob || !isVisible() || !isEnabled() || !pickAttachmentFiles) return;
        const auto generation=draftGeneration;
        const auto paths=pickAttachmentFiles(); // native picker, nested event loop
        if (generation!=draftGeneration || saving || attachmentJob || !isVisible() || !isEnabled()) return;
        if (!paths.isEmpty()) attachPaths(paths,true);
    }

    bool attachPaths(const QStringList &paths,bool reveal) {
        if (saving || attachmentJob || !isVisible() || !isEnabled()) return false;
        auto input=MailComposerInput::pin(paths,files->count(),attachedBytes);
        if (!input.job) {setAttachmentStatus(attachmentError(input.error));return false;}
        // Open/pin descriptors before accepting a drop. Bulk reads happen
        // off the GUI thread and never perform another pathname lookup.
        auto job=std::move(input.job);
        sendWasEnabled=buttons.button(QDialogButtonBox::Save)->isEnabled();
        localSaveWasEnabled=localSave->isEnabled();
        attachmentJob=job;
        buttons.button(QDialogButtonBox::Save)->setEnabled(false);
        localSave->setEnabled(false);
        setAttachmentStatus(tr("Attaching files…"));
        updateFiles();
        // A private completion context lives independently of the composer.
        // The worker never dereferences the widget/QPointer. A queued
        // callback checks the widget and exact owner only on its GUI thread.
        auto dispatcher=std::shared_ptr<QObject>(new QObject,[](QObject *object){object->deleteLater();});
        QPointer<Composer> target(this);
        try {
            // A cancellable job owns only descriptors/bytes, not application
            // resources. Do not use a global pool that waits on a stalled
            // filesystem read during application shutdown.
            std::thread([job,dispatcher,target,reveal] {
                MailComposerInput::Result result;
                try {result=MailComposerInput::capture(job);}
                catch (const std::exception &) {result.error=MailComposerInput::Error::Read;}
                QMetaObject::invokeMethod(dispatcher.get(),[job,dispatcher,target,reveal,result=std::move(result)]() mutable {
                    if (target) target->finishAttachment(job,std::move(result),reveal);
                },Qt::QueuedConnection);
            }).detach();
        } catch (const std::system_error &) {
            cancelAttachment(false);
            attachmentJob.reset();
            setAttachmentStatus(tr("Cannot start attachment reader."));
            updateFiles();
            return false;
        }
        return true;
    }

    void finishAttachment(const std::shared_ptr<MailComposerInput::Job> &job,
                          MailComposerInput::Result result,bool reveal) {
        if (attachmentJob!=job) return;
        const bool active=!job->cancelled.load();
        attachmentJob.reset();
        if (active) {
            restoreAttachmentActions();
            // The model cannot be modified while this job is admitted.
            // Recheck limits and exact result size prior to atomic commit.
            qint64 bytes=attachedBytes;
            bool valid=!saving && isVisible() && result.error==MailComposerInput::Error::None &&
                files->count()<=MailComposerInput::FileLimit && attachedBytes>=0 && attachedBytes<=MailComposerInput::ByteLimit &&
                result.files.size()==job->files.size() && result.files.size()<=size_t(MailComposerInput::FileLimit-files->count());
            for (const auto &entry:result.files) {
                if (entry.bytes.size()>MailComposerInput::ByteLimit-bytes) {valid=false;break;}
                bytes+=entry.bytes.size();
            }
            if (valid && bytes-attachedBytes==job->bytes) {
                for (auto &entry:result.files) {
                    auto *item=new QListWidgetItem(entry.name,files);
                    item->setToolTip(Qt::convertFromPlainText(entry.name+" · "+QLocale().formattedDataSize(entry.bytes.size())));
                    item->setData(Qt::UserRole,std::move(entry.bytes));
                }
                attachedBytes=bytes;
                files->setCurrentRow(files->count()-1);
                setAttachmentStatus({});
                updateFiles();
                if (reveal) {files->setFocus();scroll->ensureWidgetVisible(files,0,8);}
            } else {
                setAttachmentStatus(attachmentError(result.error==MailComposerInput::Error::None?
                    MailComposerInput::Error::Changed:result.error));
            }
        }
        updateFiles();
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
    // Explicit picker only; native drop/paste never invokes this callback.
    std::function<QStringList()> pickAttachmentFiles;
    const QJsonObject &draftOwner() const { return localOwner; }
    const QJsonObject &draftReceipt() const { return localReceipt; }
    const QString &draftCreateToken() const { return localCreateToken; }
    bool deliveryUncertain() const { return uncertain; }
    bool attachmentsPending() const { return attachmentActive(); }
    quint64 draftToken() const { return draftGeneration; }
    bool submissionAvailable(quint64 token) const {
        return token==draftGeneration && isVisible() && isEnabled() && !saving && !attachmentActive();
    }
    bool draftSaveUnconfirmed() const { return initialSaveUncertain && localReceipt.isEmpty(); }
    void setDraftReceipt(const QJsonObject &value) {
        localReceipt = value;
        initialSaveUncertain = false;
        uncertain = value.value("uncertain").toBool();
    }
    void markUncertain() { uncertain = true; }
    void markDraftSaveUncertain() { if (localReceipt.isEmpty()) initialSaveUncertain = true; }

    explicit Composer(QWidget *parent) : MailComposerInput::FileDropTarget<QDialog>(parent) {
        auto route=[this](auto *target,bool reveal) {
            target->available=[this]{return !saving && !attachmentJob;};
            target->appendFiles=[this,reveal](const QStringList &paths){return attachPaths(paths,reveal);};
            target->setAcceptDrops(true);
        };
        route(this,true);
        pickAttachmentFiles=[this]{return QFileDialog::getOpenFileNames(this,tr("Attach files"));};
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
            auto field = new MailComposerInput::FileDropTarget<QLineEdit>;
            route(field,false);
            headers.insert(key, field);
            form->addRow(label, field);
        };
        header("to", tr("&To"));
        header("cc", tr("Cc"));
        header("bcc", tr("Bcc"));
        header("replyTo", tr("Reply-To"));
        header("subject", tr("&Subject"));
        auto messageBody=new MailComposerInput::Body(content);
        route(messageBody,false);
        messageBody->viewport()->setAcceptDrops(true);
        body=messageBody;
        receipt = new QCheckBox(tr("Request read receipt"), content);
        body->setAccessibleName(tr("Message"));
        body->setTabChangesFocus(true);
        body->setMinimumHeight(body->fontMetrics().lineSpacing() * 5);
        body->setWordWrapMode(QTextOption::WrapAtWordBoundaryOrAnywhere);
        body->document()->setDocumentMargin(10);
        form->addRow(body);
        form->addRow(receipt);
        auto attachmentArea=new MailComposerInput::FileDropTarget<QWidget>(content);
        route(attachmentArea,true);
        attachments=attachmentArea;
        auto fileLayout = new QVBoxLayout(attachments);
        fileLayout->setContentsMargins(0, 0, 0, 0);
        auto tools = new QHBoxLayout;
        attachButton = new QPushButton(QIcon::fromTheme("mail-attachment"), tr("&Attach…"));
        attachButton->setAutoDefault(false);
        cancelAttachmentButton=new QPushButton(tr("Cancel attachment"));
        cancelAttachmentButton->setObjectName("mailComposerCancelAttachment");
        cancelAttachmentButton->setAutoDefault(false);
        cancelAttachmentButton->hide();
        total = new QLabel;
        removeFile = new QToolButton;
        removeFile->setIcon(QIcon::fromTheme("list-remove", style()->standardIcon(QStyle::SP_DialogCloseButton)));
        removeFile->setObjectName("mailComposerRemoveAttachment");
        removeFile->setToolTip(tr("Remove selected attachment"));
        removeFile->setAccessibleName(removeFile->toolTip());
        tools->addWidget(attachButton);
        tools->addWidget(cancelAttachmentButton);
        tools->addWidget(total, 1);
        tools->addWidget(removeFile);
        fileLayout->addLayout(tools);
        auto attachmentList=new MailComposerInput::FileDropTarget<QListWidget>;
        route(attachmentList,true);
        attachmentList->viewport()->setAcceptDrops(true);
        files=attachmentList;
        files->setObjectName("mailComposerAttachments");
        files->setAccessibleName(tr("Attachments"));
        files->setTextElideMode(Qt::ElideMiddle);
        files->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
        files->setVerticalScrollBarPolicy(Qt::ScrollBarAsNeeded);
        files->setSpacing(0);
        files->setUniformItemSizes(true);
        files->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
        fileLayout->addWidget(files);
        attachmentStatus=new QLabel;
        attachmentStatus->setTextFormat(Qt::PlainText);
        attachmentStatus->setWordWrap(true);
        attachmentStatus->hide();
        fileLayout->addWidget(attachmentStatus);
        form->addRow(attachments);
        connect(attachButton,&QPushButton::clicked,this,&Composer::attachFiles);
        connect(cancelAttachmentButton,&QPushButton::clicked,this,[this]{cancelAttachment(true);});
        connect(files,&QListWidget::currentRowChanged,this,[this](int row){removeFile->setEnabled(!attachmentActive() && row>=0);});
        auto remove = [this] {
            if (attachmentActive()) return;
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
        localSave = buttons.addButton(tr("Save draft"), QDialogButtonBox::ActionRole);
        localSave->setAutoDefault(false);
        connect(localSave, &QPushButton::clicked, this, [this] { if (!saving && !attachmentActive() && saveLocal) saveLocal(); });
        connect(&buttons, &QDialogButtonBox::rejected, this, &Composer::reject);
        updateFiles();
    }

    ~Composer() override { if (attachmentJob) attachmentJob->cancelled.store(true); }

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
        ++draftGeneration;
        cancelAttachment(false);
        setAttachmentStatus({});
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
        // Save/send entry points refuse active attachments; another
        // service-driven lifecycle transition still retires stale work.
        cancelAttachment(false);
        saving = true;
        setEnabled(false);
    }

    void finishSaving(QString message) {
        cancelAttachment(false);
        saving = false;
        setEnabled(true);
        error.setText(message);
        error.setVisible(!message.isEmpty());
    }

    void reject() override {
        if (saving) return;
        const auto closing=draftGeneration;
        if (!localOwner.isEmpty() && (hasContent() || !localReceipt.isEmpty() || initialSaveUncertain || attachmentActive())) {
            QMessageBox prompt(QMessageBox::Question, tr("Save or discard message?"),
                localReceipt.isEmpty() ? (initialSaveUncertain ?
                    tr("A previous save may have completed. Save again or check Recover drafts in Settings. Closing keeps any saved copy.") :
                    tr("Save on this device and sync with your provider when available, or discard?")) :
                    tr("Save changes or delete the saved draft from this device and your provider?"),
                QMessageBox::Cancel, this);
            if (attachmentActive()) prompt.setInformativeText(tr("Files are being attached. Wait or cancel them before saving."));
            auto *save = prompt.addButton(tr("Save draft"), QMessageBox::AcceptRole);
            auto *discard = prompt.addButton(initialSaveUncertain ? tr("Close editor") : tr("Discard"), QMessageBox::DestructiveRole);
            prompt.setDefaultButton(QMessageBox::Cancel);
            prompt.exec();
            if (closing!=draftGeneration || !isVisible() || saving) return;
            if (prompt.clickedButton()==save) {
                if (attachmentActive()) {
                    setAttachmentStatus(tr("Wait for files to finish attaching or cancel them before saving."));
                    return;
                }
                if (saveLocal) saveLocal();
            } else if (prompt.clickedButton()==discard) {
                cancelAttachment(false); // explicit discard, not a cancelled close prompt
                if (!localReceipt.isEmpty() && discardLocal) discardLocal();
                else QDialog::reject();
            }
            return;
        }
        if (files->count() || !changes().isEmpty() || attachmentActive()) {
            const auto choice=QMessageBox::question(this,tr("New message"),
                attachmentActive()?tr("Discard unsaved edits and pending attachments?"):tr("Discard unsaved edits?"),
                QMessageBox::Discard|QMessageBox::Cancel,QMessageBox::Cancel);
            if (choice!=QMessageBox::Discard || closing!=draftGeneration || !isVisible() || saving) return;
        }
        QDialog::reject(); // done() retires only on actual close
    }

    void done(int result) override {
        ++draftGeneration;
        cancelAttachment(false);
        setAttachmentStatus({});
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
