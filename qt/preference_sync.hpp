#pragma once
#include "settings.hpp"
#include "core_process.hpp"
#include <functional>
#include <utility>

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
    QString owner, localDevice;
    bool reportNext = false;
    bool reportCurrent = false;
    std::function<void(QString)> onError;
    QString baselineKey() const { return "centeral/preferences/" + owner; }
    void start() {
        if (worker.state() != QProcess::NotRunning) return;
        owner = store.value("centeral/syncOwner").toString();
        localDevice=store.value("centeral/syncLocal").toString();
        if(owner.isEmpty()||localDevice.isEmpty()||
            store.value("centeral/uncertain/"+owner+"/"+localDevice).toBool()) return;
        reportCurrent = std::exchange(reportNext, false);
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
        QJsonObject request{{"action", "centeral-settings"}, {"account", owner},{"localDevice",localDevice},
                            {"local", sent}, {"previous", previous}, {"keys", keys}};
        MailCoreProcess::start(worker);
        worker.write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
        worker.closeWriteChannel();
    }
    void finish(QString failure) {
        if(owner!=store.value("centeral/syncOwner").toString()||
           localDevice!=store.value("centeral/syncLocal").toString()) return;
        const auto response = failure.isEmpty()
            ? MailCoreProcess::decode(worker.readAllStandardOutput(), failure) : QJsonObject{};
        if (failure.isEmpty()) failure = response.value("error").toString();
        if (failure.isEmpty() && (response.value("account")!=owner||response.value("localDevice")!=localDevice))
            failure = QObject::tr("Preference reply belongs to a different account");
        if (failure.isEmpty() && !response.value("preferences").isObject())
            failure = QObject::tr("Preference reply has no settings object");
        auto values = response.value("preferences").toObject();
        if (qEnvironmentVariableIntValue("BETTERMAIL_STARTUP_REPORT") == 1)
            qInfo("BM preferences %s keys=%d", failure.isEmpty() ? "completed" : "failed", failure.isEmpty() ? int(values.size()) : 0);
        if (!failure.isEmpty()) {
            // Periodic background sync stays unobtrusive; an explicit local
            // settings edit can show its exact failure once.
            if (reportCurrent && onError) onError(failure);
            return;
        }
        // A partial account list must not erase the last sync point for other accounts.
        auto baseline = QJsonDocument::fromJson(store.value(baselineKey()).toByteArray()).object();
        const auto now = settings.preferences(accounts);
        reconcilePreferences(baseline, values, sent, now);
        const auto encoded=QJsonDocument(baseline).toJson(QJsonDocument::Compact);
        if(store.value(baselineKey()).toByteArray()!=encoded)store.setValue(baselineKey(),encoded);
        settings.applyPreferences(values, accounts, baselineKey());
        if (now != sent) schedule();
    }
public:
    PreferenceSync(MailSettings &view, const QJsonArray &list, QSettings &prefs,
                   std::function<void(QString)> error = {})
        : settings(view), accounts(list), store(prefs), onError(std::move(error)) {
        QObject::connect(&timer, &QTimer::timeout, [&] { timer.start(60000); start(); });
        QObject::connect(&worker, &QProcess::finished, [this](int code, QProcess::ExitStatus status) {
            finish(MailCoreProcess::exitFailure(worker, code, status));
        });
        QObject::connect(&worker, &QProcess::errorOccurred, [this](QProcess::ProcessError error) {
            if (error == QProcess::FailedToStart) finish(worker.errorString());
        });
        settings.onPreferencesChanged = [&] { reportNext = true; schedule(); };
    }
    void schedule() { timer.start(400); }
    ~PreferenceSync() {
        settings.onPreferencesChanged = {};
        worker.disconnect();
        if (worker.state() != QProcess::NotRunning) worker.kill();
    }
};
