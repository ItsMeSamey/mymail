#include "single_instance.hpp"
#include <array>
#include <iostream>

namespace {
constexpr int contenders = 5;
constexpr int ownerExit = 10;
QString request(int i) { return QString("mailto:launch%1@example.invalid").arg(i); }

int compete(QCoreApplication &app, int index) {
    // All processes must be running before any may acquire the lock.
    std::cout << "ready" << std::endl;
    if (std::cin.get() != 'G') return 5;
    SingleInstance instance;
    if (auto result = instance.start(request(index))) return *result;
    QSet<QString> missing;
    for (int i = 0; i < contenders; ++i)
        if (i != index) missing.insert(request(i));
    instance.onLaunch = [&](const QString &arg) {
        if (!missing.remove(arg)) return app.exit(6);
        if (missing.isEmpty()) QTimer::singleShot(0, &app, [&] { app.exit(ownerExit); });
    };
    QTimer::singleShot(7000, &app, [&] { app.exit(7); });
    return app.exec();
}

bool race() {
    std::array<QProcess,contenders> clients;
    for (int i = 0; i < contenders; ++i)
        clients[i].start(QCoreApplication::applicationFilePath(), {"--race",QString::number(i)});
    for (auto &client : clients) {
        if (!client.canReadLine() && !client.waitForReadyRead(5000)) return false;
        if (client.readLine().trimmed() != "ready") return false;
    }
    for (auto &client : clients)
        if (client.write("G") != 1 || !client.waitForBytesWritten(1000)) return false;
    int owners = 0;
    for (auto &client : clients) {
        if (client.state() != QProcess::NotRunning && !client.waitForFinished(9000)) return false;
        if (client.exitStatus() != QProcess::NormalExit) return false;
        if (client.exitCode() == ownerExit) ++owners;
        else if (client.exitCode() != 0) return false;
    }
    return owners == 1;
}

// Queue the second launch on the listening socket before the first window
// installs its handler. No event processing or timing assumptions in between.
bool whileOpening(SingleInstance &instance, const QString &runtime) {
    QLocalSocket client;
    client.connectToServer(QDir(runtime).filePath("smallthingz.bettermail"));
    if (!client.waitForConnected(2000)) return false;
    const auto payload = QJsonDocument(QJsonObject{{"launch",request(0)}}).toJson(QJsonDocument::Compact) + '\n';
    if (client.write(payload) != payload.size() ||
        (client.bytesToWrite() && !client.waitForBytesWritten(2000))) return false;
    QEventLoop loop;
    QStringList received;
    instance.onLaunch = [&](QString arg) { received.append(arg); };
    QObject::connect(&client, &QLocalSocket::disconnected, &loop, &QEventLoop::quit);
    QTimer::singleShot(3000, &loop, &QEventLoop::quit);
    loop.exec();
    instance.onLaunch = {};
    return client.readAll() == "OK\n" && received == QStringList{request(0)};
}
}

int main(int argc, char **argv) {
    QCoreApplication app(argc, argv);
    if (argc > 1) {
        if (app.arguments().at(1) == "--race") return compete(app,app.arguments().value(2).toInt());
        SingleInstance child;
        if (app.arguments().at(1) == "--abandon") {
            if (child.start({})) return 3;
            std::_Exit(0); // Leave a stale socket and lock.
        }
        return child.start(app.arguments().value(2)).value_or(3);
    }
    QTemporaryDir runtime;
    if (!runtime.isValid() || !qputenv("XDG_RUNTIME_DIR", runtime.path().toUtf8())) return 1;
    if (!race()) return 5;
    qInfo("PASS simultaneous launches elected one owner and delivered each request once");
    if (QProcess::execute(app.applicationFilePath(), {"--abandon"}) != 0) return 2;
    SingleInstance instance;
    if (instance.start({})) return 2;
    if (!whileOpening(instance,runtime.path())) return 6;
    qInfo("PASS launch queued before window startup reached the new handler");
    const QStringList requests{"", "--compose", "mailto:a@example.invalid?subject=Hello%20there",
                               "a relative mailbox"};
    for (auto arg : requests) {
        QProcess child;
        QEventLoop loop;
        QStringList received;
        instance.onLaunch = [&](QString value) { received.append(value); };
        QObject::connect(&child, &QProcess::finished, &loop, &QEventLoop::quit);
        QTimer::singleShot(7000, &loop, &QEventLoop::quit);
        QStringList args{"--client"};
        if (!arg.isEmpty()) args.append(arg);
        child.start(app.applicationFilePath(), args);
        loop.exec();
        if (arg.startsWith("a relative")) arg = QFileInfo(arg).absoluteFilePath();
        if (child.state() != QProcess::NotRunning || child.exitCode() != 0 ||
            child.exitStatus() != QProcess::NormalExit || received != QStringList{arg}) return 4;
    }
    qInfo("PASS single-instance crash recovery, activation and launch forwarding");
}
