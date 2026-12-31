// Real Qt window and the production --core worker, isolated in a temporary
// profile. No account, service endpoint, SMTP submission or personal mail.
#include <QtTest/QTest>
#include <unistd.h>
#include "mail_selection.hpp"
extern "C" int mymail_gui_main(int argc, char **argv);

namespace {
QString mailRoot;

void deliver(const QString &folder, int id) {
    const QString category = folder.isEmpty() ? "Inbox" : folder;
    QFile file(mailRoot + "/" + folder + "/new/" + category + QString::number(id));
    const auto body = QStringLiteral(
        "From: Alex <qa@example.invalid>\r\nTo: Reader <reader@example.invalid>\r\n"
        "Subject: %1 report %2\r\nMessage-ID: <%1%2@example.invalid>\r\n"
        "Date: Tue, 16 Jun 2026 11:10:0%2 +0000\r\n"
        "MIME-Version: 1.0\r\nContent-Type: text/html; charset=utf-8\r\n\r\n"
        "<p>Reference %1-%2</p><table><tr><td>Subtotal</td><td>42</td></tr></table>"
        "<p><a href=\"https://example.invalid/review/%2\">Review order</a></p>\r\n")
        .arg(category).arg(id).toUtf8();
    if (!file.open(QIODevice::WriteOnly | QIODevice::NewOnly) || file.write(body) != body.size())
        qFatal("Cannot populate temporary Maildir");
}

void drive() {
    QTimer::singleShot(0, [] {
        QMainWindow *window = nullptr;
        for (auto *widget : QApplication::topLevelWidgets())
            if (auto *w = qobject_cast<QMainWindow *>(widget); w && w->isVisible()) window = w;
        if (!window) qFatal("Mailbox did not open");
        auto wait = [](auto ready, const char *what) {
            if (!QTest::qWaitFor(ready, 5000)) qFatal("Timeout waiting for %s", what);
        };
        window->resize(1160, 740);
        auto list = window->findChild<QListWidget *>("accountRows");
        auto toolbar = window->findChild<QToolBar *>("mailboxToolbar");
        auto rail = window->findChild<QListView *>("folderRail");
        if (!list || !toolbar || !rail) qFatal("Missing mailbox controls");
        auto search = toolbar->findChild<QLineEdit *>();
        auto command = [&](QString name) {
            for (auto *action : toolbar->actions()) {
                if (action->text() == name && action->isEnabled()) {
                    action->trigger();
                    return;
                }
            }
            qFatal("Command unavailable: %s", qPrintable(name));
        };
        auto row = [&](const QString &key) -> QListWidgetItem * {
            for (int i = 0; i < list->count(); ++i)
                if (list->item(i)->data(MailSelection::StableKeyRole).toString() == key) return list->item(i);
            return nullptr;
        };
        auto open = [&](const QString &key, const QString &reference) {
            wait([&]{ return row(key) && !row(key)->isHidden(); }, "visible message");
            list->scrollToItem(row(key));

            QTest::mouseClick(list->viewport(), Qt::LeftButton, Qt::NoModifier, list->visualItemRect(row(key)).center());
            wait([&] {
                for (auto *reader : window->findChildren<QTextBrowser *>()) {
                    const auto text = reader->toPlainText();
                    if (reader->isVisible() && text.contains(reference) && text.contains("Subtotal") &&
                        text.contains("42") && text.contains("Review order") && !reader->viewport()->grab().isNull())
                        return true;
                }
                return false;
            }, "rendered reference, table and link");
        };
        wait([&]{return list->isVisible() && list->count() == 4;}, "Maildir rows");
        if (!search || !search->isVisible()) qFatal("Search missing");
        open("Inbox3", "Reference Inbox-3");
        auto flags = [&](const QString &letters) {
            for (const auto &file : QDir(mailRoot + "/cur").entryList({"Inbox3:2,*"}, QDir::Files)) {
                bool all = true;
                for (const auto c : letters) all &= file.section(',', -1).contains(c);
                if (all) return true;
            }
            return false;
        };
        wait([&]{return flags("S");}, "Seen persisted");
        list->setFocus();
        QTest::keyClick(list, Qt::Key_S, Qt::ControlModifier | Qt::ShiftModifier);
        wait([&]{return flags("FS");}, "Star persisted");
        qInfo("PASS real Maildir read, HTML content and persisted Seen and Star");
        search->setFocus();
        QTest::keyClicks(search, "report 2");
        wait([&]{return row("Inbox3")->isHidden() && !row("Inbox2")->isHidden();}, "filter");
        search->clear();
        wait([&]{return !row("Inbox3")->isHidden();}, "clear filter");
        deliver("", 4);
        command("Refresh");
        wait([&]{return list->count() == 5 && row("Inbox4");}, "refresh delivery");
        // Do not sleep here. The old reader can still be renewing its handles.
        open("Inbox4", "Reference Inbox-4");
        if (!flags("FS")) qFatal("Refresh lost original flags");
        qInfo("PASS search, clear, delivery, refresh, new message and old flags");
        list->setFocus();
        QTest::keyClick(list, Qt::Key_Delete);
        wait([&]{return row("Inbox4") && row("Inbox4")->isHidden();}, "pending delete");
        auto click = [&](const QString &name) {
            QAbstractButton *target = nullptr;
            wait([&]{
                for (auto *button : window->findChildren<QAbstractButton *>())
                    if (button->isVisible() && (button->text() == name || button->accessibleName() == name)) {
                        target = button;
                        return true;
                    }
                return false;
            }, qPrintable(name));
            QTest::mouseClick(target, Qt::LeftButton);
        };
        // The successor read can already be queued when Undo restores Inbox4.
        click("Undo");
        wait([&]{return row("Inbox4") && !row("Inbox4")->isHidden();}, "undo restored message");
        open("Inbox4", "Reference Inbox-4");
        QTest::keyClick(list, Qt::Key_Delete);
        wait([&]{return row("Inbox4") && row("Inbox4")->isHidden();}, "second pending delete");
        click("Dismiss");
        wait([&]{return list->count() == 4 && !row("Inbox4");}, "committed trash transfer");
        qInfo("PASS pending delete, Undo, confirmed move to Trash");
        auto folder = [&](const QString &name) {
            for (int i = 0; i < rail->model()->rowCount(); ++i) {
                auto index = rail->model()->index(i, 0);
                if (!index.data().toString().contains(name)) continue;
                rail->scrollTo(index);
                QTest::mouseClick(rail->viewport(), Qt::LeftButton, Qt::NoModifier, rail->visualRect(index).center());
                return;
            }
            qFatal("Missing folder %s", qPrintable(name));
        };
        folder("Archive");
        open("Archive1", "Reference Archive-1");
        folder("Trash");
        wait([&]{return list->count() == 1 && !row("Archive1");}, "trashed message");
        open(list->item(0)->data(MailSelection::StableKeyRole).toString(), "Reference Inbox-4");
        folder("Inbox");
        wait([&]{return list->count() == 4 && row("Inbox3");}, "Inbox restored");
        qInfo("PASS Archive, Trash reads transferred content and Inbox restored");
        command("Compose");
        QDialog *draft = nullptr;
        wait([&] {
            for (auto *widget : QApplication::topLevelWidgets())
                if (auto *c = qobject_cast<QDialog *>(widget); c && c->isVisible()) draft = c;
            return draft != nullptr;
        }, "compose window");
        auto body = draft->findChild<QPlainTextEdit *>();
        if (!body) qFatal("No editable draft body");
        QTest::keyClicks(body, "Synthetic note");
        if (!body->toPlainText().contains("Synthetic note")) qFatal("Draft input missing");
        body->selectAll();
        QTest::keyClick(body, Qt::Key_Backspace);
        QTest::keyClick(draft, Qt::Key_Escape);
        wait([&]{return !draft->isVisible();}, "blank draft dismissal");
        qInfo("PASS compose, edit and dismiss without sending");
        QCoreApplication::quit();
    });
}
Q_COREAPP_STARTUP_FUNCTION(drive)
}

int main(int argc, char **argv) {
    if (argc == 2 && QByteArray(argv[1]) == "--core") {
        const auto binary = qgetenv("MYMAIL_QA_WORKER");
        if (binary.isEmpty() || !QDir::isAbsolutePath(QString::fromUtf8(binary))) return 1;
        execl(binary.constData(), binary.constData(), "--core", static_cast<char *>(nullptr));
        return 2;
    }
    if (argc != 2 || !QFileInfo(argv[1]).isExecutable()) return 1;
    QTemporaryDir home;
    if (!home.isValid()) return 1;
    qputenv("MYMAIL_QA_WORKER", QFileInfo(argv[1]).canonicalFilePath().toUtf8());
    for (const auto name : {"HOME","XDG_DATA_HOME","XDG_CONFIG_HOME","XDG_CACHE_HOME","XDG_RUNTIME_DIR"})
        qputenv(name, home.path().toUtf8());
    qputenv("QT_QPA_PLATFORM","offscreen");
    mailRoot = home.path() + "/Mail";
    for (QString folder : {"","Archive","Trash"})
        for (QString part : {"new","cur","tmp"})
            if (!QDir().mkpath(mailRoot + "/" + folder + "/" + part)) return 1;
    for (int n=0; n<4; ++n) deliver("", n);
    deliver("Archive", 1);
    auto path = mailRoot.toUtf8();
    argv[1] = path.data();
    return mymail_gui_main(argc, argv);
}
