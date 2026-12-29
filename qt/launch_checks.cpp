// The same isolated executable runs the mailbox, its synthetic service and relaunches.
#include <QtTest/QTest>
#include <iostream>
#define main runMailbox
#include "main.cpp"
#undef main

namespace {
Composer *visibleComposer() {
    for (auto widget : QApplication::topLevelWidgets())
        if (auto editor = dynamic_cast<Composer *>(widget); editor && editor->isVisible()) return editor;
    return nullptr;
}
bool primary = false;
const QString first = "mailto:first@example.invalid?subject=First%20link";
const QString next = "mailto:next@example.invalid?subject=Next%20link";

QString journal() { return QDir::home().filePath("service.log"); }
int fixture() {
    QFile log(journal());
    if (!log.open(QIODevice::WriteOnly | QIODevice::Append)) return 1;
    auto record = [&](QByteArray entry) {
        log.write(entry + '\n');
        log.flush();
    };
    record("started");
    std::string line;
    while (std::getline(std::cin,line)) {
        const auto request = QJsonDocument::fromJson(QByteArray::fromStdString(line)).object();
        const auto action = request.value("action").toString();
        QJsonObject reply;
        if (action == "cache") {
            reply = {{"empty",true}};
        } else if (action == "centeral-credential-import") {
            reply = {{"accounts",QJsonArray{}}};
        } else if (action == "compose") {
            record("compose");
            reply = {{"editor",QJsonObject{}}};
        } else if (action == "mailto" && (request["path"] == first || request["path"] == next)) {
            const bool initial = request["path"] == first;
            record(initial ? "first" : "next");
            reply = {{"editor",QJsonObject{{"to", initial ? "first@example.invalid" : "next@example.invalid"},
                                          {"subject",initial ? "First link" : "Next link"}}}};
        } else {
            record("unexpected");
            return 2;
        }
        std::cout << QJsonDocument(reply).toJson(QJsonDocument::Compact).constData() << std::endl;
    }
    return 0;
}

void drive() {
    if (!primary) return;
    QTimer::singleShot(0, [] {
        auto check = [](bool ok, const char *why) {
            if (!ok) qFatal("Launch regression: %s", why);
        };
        auto mailbox = []() -> QMainWindow * {
            QMainWindow *found = nullptr;
            for (auto widget : QApplication::topLevelWidgets()) {
                auto window = qobject_cast<QMainWindow *>(widget);
                if (!window || !window->isVisible()) continue;
                if (found) return nullptr;
                found = window;
            }
            return found;
        };
        auto events = [] {
            QFile log(journal());
            return log.open(QIODevice::ReadOnly) ? log.readAll() : QByteArray{};
        };
        check(QTest::qWaitFor([&] { return mailbox() && events() == "started\n"; },4000), "initial service");
        QPointer<QMainWindow> window = mailbox();
        check(QGuiApplication::applicationDisplayName() == "MyMail" && window->windowTitle() == "MyMail",
              "desktop display name");
        check(QCoreApplication::applicationName() == "BetterMail" &&
              QGuiApplication::desktopFileName() == "smallthingz.bettermail", "storage and launcher identity");
        auto relaunch = [&](const QString &arg = {}) {
            QStringList args{"--secondary"};
            if (!arg.isEmpty()) args.append(arg);
            QProcess client;
            client.start(QCoreApplication::applicationFilePath(),args);
            check(QTest::qWaitFor([&] { return client.state() == QProcess::NotRunning; },6000) &&
                client.error() != QProcess::FailedToStart && client.exitStatus() == QProcess::NormalExit &&
                client.exitCode() == 0, "secondary process did not forward and exit");
            check(window && mailbox() == window && events().count("started") == 1, "duplicate mailbox or service");
        };
        window->showMinimized();
        check(window->isMinimized(), "minimize");
        relaunch();
        check(!window->isMinimized() && !QApplication::activeModalWidget(), "plain launch did not restore mailbox");
        qInfo("PASS relaunch restored the existing mailbox with one worker");

        auto editor = visibleComposer;
        auto waitEditor = [&](QString to, QString subject) {
            check(QTest::qWaitFor([&] {
                if (!editor() || editor()->parentWidget() != window) return false;
                const auto message = editor()->message();
                return message.value("to") == to && message.value("subject") == subject;
            },3000), "composer fields or parent window");
        };
        relaunch(first);
        waitEditor("first@example.invalid","First link");
        QPointer<Composer> draft = editor();
        auto body = draft->findChild<QPlainTextEdit *>();
        check(body != nullptr, "draft body");
        body->insertPlainText("Unsaved work");
        const auto token = draft->draftToken();
        const auto message = draft->message();
        relaunch(next);
        relaunch("--compose");
        // Let multiple 100 ms launch timer ticks pass while the draft is open.
        QTest::qWait(350);
        check(draft && editor() == draft && draft->draftToken() == token && draft->message() == message &&
            message.value("body") == "Unsaved work" && events() == "started\nfirst\n", "open draft replaced");
        qInfo("PASS another link and --compose leave the active draft intact");

        draft->done(QDialog::Rejected);
        waitEditor("next@example.invalid","Next link");
        editor()->done(QDialog::Rejected);
        waitEditor({},{});
        check(editor()->message().value("body").toString().isEmpty(), "new composer retained draft text");
        editor()->done(QDialog::Rejected);
        check(window && mailbox() == window && events() == "started\nfirst\nnext\ncompose\n", "launch order or extra request");
        qInfo("PASS queued links and blank compose reached the original window in order");
        QCoreApplication::quit();
    });
}
Q_COREAPP_STARTUP_FUNCTION(drive)
}

int main(int argc, char **argv) {
    if (argc == 2 && QByteArray(argv[1]) == "--smoke") {
        QTemporaryDir home;
        if (!home.isValid()) return 1;
        for (auto key : {"HOME","XDG_DATA_HOME","XDG_CONFIG_HOME","XDG_CACHE_HOME","XDG_RUNTIME_DIR"})
            if (!qputenv(key,home.path().toUtf8())) return 1;
        qputenv("QT_QPA_PLATFORM","offscreen");
        qputenv("BM_LAUNCH_FIXTURE","1");
        primary = true;
        argv[1] = nullptr;
        return runMailbox(1,argv);
    }
    if (!qEnvironmentVariableIsSet("BM_LAUNCH_FIXTURE")) return 1;
    if (argc == 2 && QByteArray(argv[1]) == "--core") return fixture();
    if (QByteArray(argv[1]) != "--secondary") return 1;
    // Remove only the test mode argument. All instances use the real entry point.
    for (int i = 1; i < argc; ++i) argv[i] = argv[i+1];
    return runMailbox(argc-1,argv);
}
