#pragma once
#include <QtCore/QCoreApplication>
#include <QtCore/QProcess>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>

namespace MailCoreProcess {
inline void start(QProcess &process) {
    // All workers still have independent process/session/pipe lifetimes, but
    // use exactly the same installed ELF as the GUI.
    process.start(QCoreApplication::applicationFilePath(), {QStringLiteral("--core")});
}
inline QString exitFailure(const QProcess &process, int code, QProcess::ExitStatus status) {
    if (status == QProcess::CrashExit)
        return QObject::tr("Mailbox worker crashed: %1").arg(process.errorString());
    switch (code) {
        case 0: return {};
        case 65: return QObject::tr("Mailbox worker received invalid UTF-8");
        case 66: return QObject::tr("Mailbox worker could not read its command pipe");
        case 67: return QObject::tr("Mailbox worker reply pipe was closed");
        case 68: return QObject::tr("Mailbox worker could not write its reply pipe");
        default: return QObject::tr("Mailbox worker exited with code %1").arg(code);
    }
}
inline QJsonObject decode(const QByteArray &bytes, QString &failure) {
    QJsonParseError error{};
    const auto doc = QJsonDocument::fromJson(bytes, &error);
    if (error.error != QJsonParseError::NoError)
        failure = QObject::tr("Malformed mailbox reply: %1 (byte %2)").arg(error.errorString()).arg(error.offset);
    else if (!doc.isObject())
        failure = QObject::tr("Mailbox reply is not a JSON object");
    return doc.object();
}
}
