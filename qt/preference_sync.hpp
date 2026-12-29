#pragma once
#include "settings.hpp"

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
        QJsonArray keys{"theme", "textSize", "names", "lines"};
        for (auto entry : accounts) {
            const auto account = entry.toObject().value("owner").toObject();
            const auto host = account.value("host").toString().trimmed().toLower();
            const auto user = account.value("user").toString().trimmed();
            if (host.isEmpty() || user.isEmpty() || host == "maildir") continue;
            const auto id = QCryptographicHash::hash(host.toUtf8() + '\0' + user.toUtf8(), QCryptographicHash::Sha256);
            keys.append("refresh." + QString::fromLatin1(id.toBase64()));
            keys.append("folders." + QString::fromLatin1(id.toBase64()));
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
        for (auto it = values.constBegin(); it != values.constEnd(); ++it) baseline.insert(it.key(), it.value());
        store.setValue(baselineKey(), QJsonDocument(baseline).toJson(QJsonDocument::Compact));
        const auto now = settings.preferences(accounts);
        for (const auto &key : values.keys())
            if (now.value(key) != sent.value(key)) values.remove(key);
        settings.applyPreferences(values, accounts);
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
