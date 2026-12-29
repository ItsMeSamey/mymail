#pragma once
#include "settings.hpp"

// Keep the last list the user actually saw when they edited folders during
// sync. Diffing their edits against the unseen reply would delete remote additions.
inline void reconcilePreferences(QJsonObject &baseline, QJsonObject &values,
                                 const QJsonObject &sent, const QJsonObject &now) {
    for (const auto &key : values.keys()) {
        const bool edited = now.value(key) != sent.value(key);
        // A picture may fail to decode or be ignored during a local file pick.
        // Record a changed remote avatar only when MailProfile installs it.
        if (!edited && key.startsWith("avatar.") && now.value(key) != values.value(key)) continue;
        if (edited && key.startsWith("folders.")) baseline.insert(key, sent.value(key).toArray());
        else baseline.insert(key, values.value(key));
        if (edited) values.remove(key);
    }
}

// Preferences use a separate process. A stalled provider cannot block mail.
class PreferenceSync final {
    MailSettings &settings;
    const QJsonArray &accounts;
    QSettings &store;
    QTimer timer;
    QProcess worker;
    QJsonObject sent;
    QString owner;
    QString baselineKey() const { return "centeral/preferences/" + owner; }
    void start() {
        if (worker.state() != QProcess::NotRunning) return;
        owner = store.value("centeral/syncOwner").toString();
        if (owner.isEmpty()) return;
        const auto previous = QJsonDocument::fromJson(store.value(baselineKey()).toByteArray()).object();
        sent = settings.preferences(accounts);
        QJsonArray keys{"theme", "textSize", "names", "lines", "pageOrder"};
        for (auto entry : accounts) {
            const auto account = entry.toObject().value("owner").toObject();
            const auto host = account.value("host").toString().trimmed().toLower();
            const auto user = account.value("user").toString().trimmed();
            if (host.isEmpty() || user.isEmpty() || host == "maildir") continue;
            const auto id = QCryptographicHash::hash(host.toUtf8() + '\0' + user.toUtf8(), QCryptographicHash::Sha256);
            const auto suffix = QString::fromLatin1(id.toBase64());
            for (const char *key : {"refresh.", "folders.", "label.", "avatar."}) keys.append(key + suffix);
        }
        QJsonObject request{{"action", "centeral-settings"}, {"account", owner},
                            {"local", sent}, {"previous", previous}, {"keys", keys}};
        worker.start(QCoreApplication::applicationDirPath() + "/bettermail-core");
        worker.write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
        worker.closeWriteChannel();
    }
    void finish(bool exited) {
        const auto response = QJsonDocument::fromJson(worker.readAllStandardOutput()).object();
        const bool ok = exited && owner == store.value("centeral/syncOwner").toString() &&
            response.value("account") == owner && response.value("preferences").isObject();
        auto values = response.value("preferences").toObject();
        if (qEnvironmentVariableIntValue("BETTERMAIL_STARTUP_REPORT") == 1)
            qInfo("BM preferences %s keys=%d", ok ? "completed" : "failed", ok ? int(values.size()) : 0);
        if (!ok) return;
        // A partial account list must not erase the last sync point for other accounts.
        auto baseline = QJsonDocument::fromJson(store.value(baselineKey()).toByteArray()).object();
        const auto now = settings.preferences(accounts);
        reconcilePreferences(baseline, values, sent, now);
        store.setValue(baselineKey(), QJsonDocument(baseline).toJson(QJsonDocument::Compact));
        settings.applyPreferences(values, accounts, baselineKey());
        if (now != sent) schedule();
    }
public:
    PreferenceSync(MailSettings &view, const QJsonArray &list, QSettings &prefs)
        : settings(view), accounts(list), store(prefs) {
        QObject::connect(&timer, &QTimer::timeout, [&] { timer.start(60000); start(); });
        QObject::connect(&worker, &QProcess::finished, [this](int code, QProcess::ExitStatus status) {
            finish(status == QProcess::NormalExit && !code);
        });
        QObject::connect(&worker, &QProcess::errorOccurred, [this](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) finish(false);
        });
        settings.onPreferencesChanged = [&] { schedule(); };
    }
    void schedule() { timer.start(400); }
    ~PreferenceSync() {
        settings.onPreferencesChanged = {};
        worker.disconnect();
        if (worker.state() != QProcess::NotRunning) worker.kill();
    }
};
