// Exercise the actual installed-form executable, not a surrogate worker.
#include "core_process.hpp"
#include <QtCore/QTemporaryDir>
#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QElapsedTimer>
#include <QtCore/QJsonArray>
#include <QtCore/QThread>

int main(int argc, char **argv) {
    QCoreApplication app(argc, argv);
    if (argc != 2) return 1;
    const auto binary = app.arguments().at(1);
    QTemporaryDir home;
    if (!home.isValid()) return 2;
    auto env = QProcessEnvironment::systemEnvironment();
    for (auto key : {"HOME","XDG_CONFIG_HOME","XDG_DATA_HOME","XDG_CACHE_HOME","XDG_RUNTIME_DIR"})
        env.insert(key, home.path());
    // If a core child constructs QApplication, it must fail rather than
    // accidentally connecting to a live display or the GUI single-instance socket.
    env.insert("QT_QPA_PLATFORM", "bettermail-no-platform-fixture");
    env.remove("DISPLAY");
    env.remove("WAYLAND_DISPLAY");
    env.remove("DBUS_SESSION_BUS_ADDRESS");

    const auto mail = home.filePath("mail");
    for (auto dir : {"new", "cur", "tmp"})
        if (!QDir().mkpath(mail + "/" + dir)) return 3;
    QFile message(mail + "/new/1800000001.fixture");
    if (!message.open(QIODevice::WriteOnly)) return 4;
    message.write("From: fixture@example.invalid\r\nSubject: Self exec\r\nMessage-ID: <one@example.invalid>\r\n\r\nSynthetic body");
    message.close();

    auto start = [&](QProcess &child) {
        child.setProcessEnvironment(env);
        child.start(binary, {"--core"});
        return child.waitForStarted(3000);
    };
    QProcess first, second;
    if (!start(first) || !start(second) || first.processId() == second.processId()) return 5;
    auto exchange = [&](QProcess &child, QByteArray request) {
        child.write(request + '\n');
        QElapsedTimer wait;
        wait.start();
        while (!child.canReadLine() && wait.elapsed() < 3000)
            if (!child.waitForReadyRead(3000 - wait.elapsed())) break;
        QString error;
        return MailCoreProcess::decode(child.readLine(), error);
    };
    const auto open = QJsonDocument(QJsonObject{{"action", "maildir"}, {"path", mail}}).toJson(QJsonDocument::Compact);
    const auto page = exchange(first, open);
    const auto rows = page.value("rows").toArray();
    if (rows.size() != 1 || rows.at(0).toObject().value("subject") != "Self exec") return 6;
    if (exchange(second, R"({"action":"read","id":0})").value("error") != "Open a mailbox") return 7;
    if (exchange(second, "malformed-request").value("error") != "Invalid request") return 8;
    if (exchange(second, open).value("rows").toArray().size() != 1) return 9;
#ifdef Q_OS_LINUX
    // Invalid QPA alone would not prove the worker avoids mapping Qt.
    // Read only the mappings of our two owned, synthetic child processes.
    const auto mappings = [](qint64 pid) {
        QFile maps(QStringLiteral("/proc/%1/maps").arg(pid));
        return maps.open(QIODevice::ReadOnly) ? maps.readAll() : QByteArray{};
    };
    for (auto *child : {&first, &second}) {
        const auto maps = mappings(child->processId());
        if (maps.isEmpty() || maps.contains("libQt6") || maps.contains("libmymail-gui.so")) return 16;
    }
#endif
    for (auto *child : {&first, &second}) {
        child->closeWriteChannel();
        if (!child->waitForFinished(3000) || child->exitStatus() != QProcess::NormalExit || child->exitCode() != 0)
            return 10;
    }
    QProcess broken;
    if (!start(broken)) return 11;
    broken.write(QByteArray("\xff\n", 2));
    broken.closeWriteChannel();
    if (!broken.waitForFinished(3000) || broken.exitStatus() != QProcess::NormalExit || broken.exitCode() != 65 ||
        !MailCoreProcess::exitFailure(broken, 65, QProcess::NormalExit).contains("UTF-8")) return 12;
    QProcess invalid;
    invalid.setProcessEnvironment(env);
    invalid.start(binary, {"--core", "--compose"});
    if (!invalid.waitForFinished(3000) || invalid.exitStatus() != QProcess::NormalExit || invalid.exitCode() != 2)
        return 13;
    QString error;
    if (!MailCoreProcess::decode("not-json", error).isEmpty() || !error.contains("byte")) return 14;
    error.clear();
    if (!MailCoreProcess::decode("[]", error).isEmpty() || error.isEmpty()) return 15;
#ifdef Q_OS_LINUX
    // The same executable must load its real GUI library on a normal launch
    // and still forward a secondary compose into the original instance.
    env.insert("QT_QPA_PLATFORM", "offscreen");
    QProcess gui;
    gui.setProcessEnvironment(env);
    gui.start(binary, {});
    if (!gui.waitForStarted(3000)) return 17;
    QElapsedTimer guiWait;
    guiWait.start();
    while (gui.state() == QProcess::Running && guiWait.elapsed() < 5000) {
        const auto maps = mappings(gui.processId());
        if (maps.contains("libmymail-gui.so") && maps.contains("libQt6Widgets") &&
            QFile::exists(home.filePath("smallthingz.bettermail"))) break;
        QThread::msleep(20);
        gui.waitForReadyRead(1);
    }
    const auto guiMaps = mappings(gui.processId());
    if (!guiMaps.contains("libmymail-gui.so") || !guiMaps.contains("libQt6Widgets") ||
        !QFile::exists(home.filePath("smallthingz.bettermail"))) return 18;
    QProcess secondGui;
    secondGui.setProcessEnvironment(env);
    secondGui.start(binary, {"--compose"});
    if (!secondGui.waitForFinished(6000) || secondGui.exitStatus() != QProcess::NormalExit ||
        secondGui.exitCode() != 0 || gui.state() != QProcess::Running) return 19;
    gui.terminate();
    if (!gui.waitForFinished(2000)) { gui.kill(); gui.waitForFinished(1000); }
#endif
    qInfo("PASS one actual executable: independent headless workers with no Qt maps, exact Maildir and errors, real GUI activation");
    return 0;
}
