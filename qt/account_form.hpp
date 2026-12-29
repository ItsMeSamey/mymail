#pragma once
#include <QtWidgets>
#include <QDnsLookup>
#include <smallthingz/bettermail/settings_icon.hpp>

class AccountForm final : public QWidget {
    QFormLayout *form = new QFormLayout(this);
    QLabel *identity = new QLabel;
    bool chosen = false;
    QString suggestion;
    QDnsLookup *lookup = nullptr;

    static QString imapHost(const QString &domain) {
        if (domain == "gmail.com" || domain == "googlemail.com") return "imap.gmail.com";
        static const QSet<QString> microsoft{
            "outlook.com", "hotmail.com", "live.com", "msn.com", "outlook.co.uk", "hotmail.co.uk", "live.co.uk",
            "outlook.de", "hotmail.de", "live.de", "outlook.fr", "hotmail.fr", "live.fr", "hotmail.it", "live.it",
            "hotmail.es", "live.ca", "live.nl", "live.com.au", "outlook.com.au", "outlook.jp"};
        if (microsoft.contains(domain)) return "outlook.office365.com";
        if (domain == "icloud.com" || domain == "me.com" || domain == "mac.com") return "imap.mail.me.com";
        if (domain == "fastmail.com" || domain == "fastmail.fm") return "imap.fastmail.com";
        static const QSet<QString> yahoo{
            "yahoo.com", "ymail.com", "rocketmail.com", "yahoo.co.uk", "yahoo.ca", "yahoo.com.au", "yahoo.de",
            "yahoo.fr", "yahoo.it", "yahoo.es", "yahoo.in", "yahoo.co.in", "yahoo.com.br"};
        if (yahoo.contains(domain)) return "imap.mail.yahoo.com";
        if (domain == "aol.com") return "imap.aol.com";
        if (domain == "zohomail.com" || domain == "zoho.com") return "imap.zoho.com";
        if (domain == "gmx.com" || domain == "gmx.us") return "imap.gmx.com";
        if (domain == "gmx.net" || domain == "gmx.de" || domain == "gmx.at" || domain == "gmx.ch") return "imap.gmx.net";
        if (domain == "web.de" || domain == "mail.com") return "imap." + domain;
        return {};
    }

    void cancelLookup() {
        if (auto job = std::exchange(lookup, nullptr)) {
            job->abort();
            job->deleteLater();
        }
    }

    void checkDomain() {
        if (lookup || !next->isVisible() || !next->isEnabled()) return;
        const auto domain = user->text().trimmed().section('@', -1).toLower();
        next->setEnabled(false);
        report(tr("Checking the mail provider for %1…").arg(domain));
        auto job = lookup = new QDnsLookup(QDnsLookup::MX, domain + ".", this);
        auto finish = [this, job = QPointer<QDnsLookup>(job), focus = QPointer<QWidget>(QApplication::focusWidget())](const QStringList &hosts) {
            if (!job || lookup != job) return;
            cancelLookup();
            int match = -1;
            for (const auto &host : hosts) {
                const auto id = mxProvider(host);
                if (id < 0 || (match >= 0 && match != id)) { match = -1; break; }
                match = id;
            }
            // DNS only suggests a provider. Never use an MX target as a login server.
            {
                const QSignalBlocker block(provider);
                provider->setCurrentIndex(match < 0 ? 2 : match);
            }
            updateFields();
            const bool advance = focus && focus->hasFocus() && isAncestorOf(focus);
            if (match < 0) {
                report(tr("Check the IMAP server or choose a provider."));
                if (advance) { host->setFocus(); host->selectAll(); }
            } else {
                report(tr("Detected %1. Confirm the provider before signing in.").arg(provider->currentText()));
                if (advance) submit->setFocus();
            }
        };
        QTimer::singleShot(3000, job, [finish] { finish({}); });
        resolve(job, finish);
    }

    void detect() {
        const auto email = user->text().trimmed();
        const auto domain = email.section('@', -1).toLower();
        const bool complete = email.count('@') == 1 && !email.startsWith('@') &&
            !email.contains(QRegularExpression("\\s")) && !domain.startsWith('.') && !domain.endsWith('.') &&
            domain.contains('.') && !QUrl::toAce(domain).isEmpty();
        const auto known = complete ? imapHost(domain) : QString();
        if (!chosen) {
            const QSignalBlocker block(provider);
            provider->setCurrentIndex(known.isEmpty() ? -1 : known == "imap.gmail.com" ? 0 : known == "outlook.office365.com" ? 1 : 2);
        }
        const auto old = suggestion;
        suggestion = complete && known.isEmpty() ? "imap." + domain : known;
        if (host->text().isEmpty() || host->text() == old) host->setText(suggestion);
        updateFields();
        next->setEnabled(complete);
        if (complete && provider->currentIndex() < 0)
            report(tr("Continue to find the mail provider for %1.").arg(domain));
    }

    void updateFields() {
        const bool automatic = provider->currentIndex() < 0;
        next->setVisible(automatic);
        submit->setVisible(!automatic);
        form->setRowVisible(host, manual());
        form->setRowVisible(password, manual());
        identity->setText(manual() ? tr("Email or username") : tr("Email"));
        submit->setText(manual() ? tr("Connect") : tr("Sign in"));
        if (!manual()) password->clear();
        validate();
    }

    void validate() {
        cancelLookup();
        const auto name = user->text().trimmed();
        const auto server = host->text().trimmed();
        const bool valid = manual() ? !name.isEmpty() && !server.isEmpty() && !password->text().isEmpty() &&
            !server.contains(QRegularExpression("[\\s/:@]")) && !QUrl::toAce(server).isEmpty()
            : name.count('@') == 1 && !name.startsWith('@') && !name.endsWith('@') && !name.contains(QRegularExpression("\\s"));
        submit->setEnabled(valid && provider->currentIndex() >= 0);
        status->hide();
        queued = false;
    }

public:
    QLineEdit *user = new QLineEdit, *host = new QLineEdit, *password = new QLineEdit;
    QComboBox *provider = new QComboBox;
    QLabel *status = new QLabel;
    QProgressBar *progress = new QProgressBar;
    QDialogButtonBox *buttons = new QDialogButtonBox(QDialogButtonBox::Ok | QDialogButtonBox::Cancel);
    QPushButton *submit = buttons->button(QDialogButtonBox::Ok);
    QPushButton *next = buttons->addButton(tr("Continue"), QDialogButtonBox::ActionRole);
    using MxResult = std::function<void(const QStringList &)>;
    std::function<void(QDnsLookup *, MxResult)> resolve = [](QDnsLookup *job, MxResult finish) {
        connect(job, &QDnsLookup::finished, job, [job, finish] {
            QStringList hosts;
            if (job->error() == QDnsLookup::NoError)
                for (const auto &record : job->mailExchangeRecords()) hosts.append(record.exchange());
            finish(hosts);
        });
        job->lookup();
    };
    bool queued = false;

    static int mxProvider(QString host) {
        host = host.toLower();
        if (host.endsWith('.')) host.chop(1);
        static const QSet<QString> google{
            "smtp.google.com", "aspmx.l.google.com", "alt1.aspmx.l.google.com", "alt2.aspmx.l.google.com",
            "alt3.aspmx.l.google.com", "alt4.aspmx.l.google.com", "aspmx2.googlemail.com", "aspmx3.googlemail.com",
            "aspmx4.googlemail.com", "aspmx5.googlemail.com"};
        if (google.contains(host)) return 0;
        if (host.endsWith(".mail.protection.outlook.com") || host.endsWith(".olc.protection.outlook.com") ||
            host == "pamx1.hotmail.com" || host.endsWith(".mx.microsoft")) return 1;
        return -1;
    }
    bool manual() const { return provider->currentData() == "manual"; }
    void setConnecting(bool busy) {
        for (auto field : {user, host, password}) field->setEnabled(!busy);
        provider->setEnabled(!busy);
        progress->setVisible(busy);
        if (busy) {
            submit->setEnabled(false);
            report(tr("Connecting…"));
        } else validate();
    }
    void report(const QString &message) {
        status->setText(message);
        status->show();
    }
    explicit AccountForm() {
        setObjectName("addAccountForm");
        form->setRowWrapPolicy(QFormLayout::WrapLongRows);
        form->setFieldGrowthPolicy(QFormLayout::AllNonFixedFieldsGrow);
        form->setLabelAlignment(Qt::AlignLeft | Qt::AlignVCenter);
        setMaximumWidth(42 * fontMetrics().height());
        form->setContentsMargins(0,0,0,0);
        using Glyph = smallthingz::bettermail::SettingsGlyph;
        for (auto button : {submit, next}) button->setProperty("smallthingzPrimary", true);
        submit->setIcon(settingsIcon(Glyph::Connect));
        next->setIcon(settingsIcon(Glyph::Continue));
        buttons->button(QDialogButtonBox::Cancel)->setIcon(settingsIcon(Glyph::Cancel));
        form->setVerticalSpacing(qMax(6, fontMetrics().height() / 2));
        form->setHorizontalSpacing(fontMetrics().height());
        user->setObjectName("accountEmail");
        user->setPlaceholderText("you@example.com");
        identity->setBuddy(user);
        form->addRow(identity, user);
        provider->setPlaceholderText(tr("Automatic"));
        provider->addItem(tr("Google"), "google");
        provider->addItem(tr("Microsoft"), "microsoft");
        provider->addItem(tr("IMAP over TLS"), "manual");
        form->addRow(tr("Provider"), provider);
        next->setToolTip(tr("Check the email domain using system DNS"));
        connect(next, &QPushButton::clicked, this, &AccountForm::checkDomain);
        host->setObjectName("accountServer");
        host->setPlaceholderText("imap.example.com");
        password->setEchoMode(QLineEdit::Password);
        form->addRow(tr("IMAP server · 993"), host);
        form->addRow(tr("App password"), password);
        status->setWordWrap(true);
        status->setTextFormat(Qt::PlainText);
        form->addRow(status);
        progress->setRange(0, 0);
        progress->setMaximumHeight(qMax(4, fontMetrics().height() / 3));
        progress->setTextVisible(false);
        progress->hide();
        form->addRow(progress);
        form->addRow(buttons);
        for (auto input : {user, host}) connect(input, &QLineEdit::textChanged, password, &QLineEdit::clear);
        connect(user, &QLineEdit::textChanged, this, &AccountForm::detect);
        for (auto input : {host, password})
            connect(input, &QLineEdit::textChanged, this, &AccountForm::validate);
        auto choose = [this] { chosen = true; detect(); };
        connect(provider, &QComboBox::currentIndexChanged, this, choose);
        connect(provider, &QComboBox::activated, this, choose);
        for (auto input : {user, host, password})
            connect(input, &QLineEdit::returnPressed, this, [this] {
                if (next->isVisible()) next->click();
                else if (submit->isEnabled()) submit->click();
                else if (manual() && host->isVisible() && !user->text().trimmed().isEmpty())
                    (host->text().trimmed().isEmpty() ? host : password)->setFocus();
                else user->setFocus();
            });
        detect();
    }
};
