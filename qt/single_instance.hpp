#pragma once
#include <QtCore>
#include <QtNetwork/QLocalServer>
#include <QtNetwork/QLocalSocket>
#include <functional>
#include <optional>

class SingleInstance {
    static constexpr int limit = 64 * 1024;
    std::unique_ptr<QLockFile> lock;
    QLocalServer server;

    void receive(QLocalSocket *client) {
        client->setReadBufferSize(limit);
        QObject::connect(client, &QLocalSocket::disconnected, client, &QObject::deleteLater);
        QTimer::singleShot(5000, client, &QLocalSocket::abort);
        auto read = [this, client] {
            if (!client->canReadLine()) return;
            const auto arg = QJsonDocument::fromJson(client->readLine()).object().value("launch");
            const auto value = arg.toString();
            if (!onLaunch || !arg.isString() || value.contains(QChar::Null) ||
                !(value.isEmpty() || value == "--compose" || value.startsWith("mailto:", Qt::CaseInsensitive)
                    || QDir::isAbsolutePath(value))) return client->abort();
            client->write("OK\n");
            client->disconnectFromServer();
            onLaunch(value);
        };
        QObject::connect(client, &QLocalSocket::readyRead, client, read);
        read();
    }
public:
    std::function<void(QString)> onLaunch;

    // Only the lock holder may clean up a socket left by a crashed process.
    // Keep the lock until the server has closed, including during shutdown.
    std::optional<int> start(QString arg) {
        auto dir = QStandardPaths::writableLocation(QStandardPaths::RuntimeLocation);
        if (dir.isEmpty()) dir = QStandardPaths::writableLocation(QStandardPaths::AppLocalDataLocation);
        if (dir.isEmpty() || !QDir().mkpath(dir)) return 1;
        const auto name = QDir(dir).filePath("smallthingz.bettermail");
        lock = std::make_unique<QLockFile>(name + ".lock");
        lock->setStaleLockTime(0);
        if (!arg.isEmpty() && arg != "--compose" && !arg.startsWith("mailto:", Qt::CaseInsensitive))
            arg = QFileInfo(arg).absoluteFilePath();
        const auto payload = QJsonDocument(QJsonObject{{"launch", arg}}).toJson(QJsonDocument::Compact) + '\n';
        QDeadlineTimer deadline(5000);
        do {
            if (lock->tryLock()) {
                server.setSocketOptions(QLocalServer::UserAccessOption);
                QLocalServer::removeServer(name);
                QObject::connect(&server, &QLocalServer::newConnection, &server, [this] {
                    while (auto client = server.nextPendingConnection()) receive(client);
                });
                if (!server.listen(name)) return 1;
                return std::nullopt;
            }
            if (lock->error() != QLockFile::LockFailedError || payload.size() > limit) return 1;
            QLocalSocket client;
            client.connectToServer(name);
            if (client.waitForConnected(500)) {
                if (client.write(payload) != payload.size()) return 1;
                return client.waitForReadyRead(5000) && client.readLine() == "OK\n" ? 0 : 1;
            }
            QThread::msleep(25);
        } while (!deadline.hasExpired());
        return 1;
    }
};
