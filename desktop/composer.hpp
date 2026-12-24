#pragma once
#include <QtWidgets>

class Composer final : public QDialog {
    QMap<QString, QLineEdit *> headers;
    QScrollArea *scroll;
    QPlainTextEdit *body;
    QCheckBox *receipt;
    QLabel error;
    QString parentId;
    bool sending = false;
    bool saving = false;
    bool initialReceipt = false;

public:
    QDialogButtonBox buttons{QDialogButtonBox::Save | QDialogButtonBox::Cancel};

    explicit Composer(QWidget *parent) : QDialog(parent) {
        setWindowTitle(tr("Local draft"));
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
        error.setTextFormat(Qt::PlainText);
        error.setWordWrap(true);
        layout->addWidget(&error);
        layout->addWidget(&buttons);
        buttons.button(QDialogButtonBox::Save)->setText(tr("Save draft"));
        connect(&buttons, &QDialogButtonBox::rejected, this, &Composer::reject);
    }

    void edit(const QJsonObject &fields, bool live = false) {
        sending = live;
        parentId = fields.value("parent").toString();
        setWindowTitle(live ? tr("New message") : tr("Local draft"));
        auto primary = buttons.button(QDialogButtonBox::Save);
        primary->setText(live ? tr("Send…") : tr("Save draft"));
        primary->setIcon(live ? QIcon::fromTheme("mail-send") : style()->standardIcon(QStyle::SP_DialogSaveButton));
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
        QJsonObject values{{"body", body->toPlainText()}, {"receipt", receipt->isChecked()}, {"parent", parentId}};
        for (auto it = headers.begin(); it != headers.end(); ++it)
            values.insert(it.key(), it.value()->text());
        return values;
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
        form.addRow(tr("&SMTP server (TLS 465)"), &server);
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
        if (!changes().isEmpty() && QMessageBox::question(this, sending ? tr("New message") : tr("Local draft"),
            tr("Discard unsaved edits?"), QMessageBox::Discard | QMessageBox::Cancel,
            QMessageBox::Cancel) != QMessageBox::Discard) return;
        QDialog::reject();
    }

    void done(int result) override {
        for (auto field : headers) field->clear();
        body->clear();
        QDialog::done(result);
    }
};
