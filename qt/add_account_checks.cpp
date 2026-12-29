// Real mailbox and private synthetic service. No network or browser handoff.
#include <QtTest/QTest>
#include <iostream>
#define main runMailbox
#include "main.cpp"
#undef main

namespace {
QString marker(QString name) { return QDir::home().filePath(name); }
void mark(QString name) { QFile(marker(name)).open(QIODevice::WriteOnly); }
int service() {
    const QJsonArray folders{QJsonObject{{"id",0},{"key","INBOX"},{"name","Inbox"},{"unifiedFolder","inbox"}}};
    QJsonArray roster;
    auto page = [&] {
        return QJsonObject{{"draftOwner",roster.last().toObject()["owner"]},{"live",true},
            {"rows",QJsonArray{}},{"folder",0},{"number",1},{"folders",folders}};
    };
    std::string line;
    while (std::getline(std::cin,line)) {
        const auto request=QJsonDocument::fromJson(QByteArray::fromStdString(line)).object();
        const auto action=request.value("action").toString();
        const auto input=request.value("id").toObject();
        QJsonObject result;
        if (action=="cache" && request["startup"].toBool()) {
            if (roster.isEmpty()) result["empty"]=true;
            else result={{"unified",true},{"accountCounts",roster},{"rows",QJsonArray{}},{"folder",0},
                {"unifiedFolder","inbox"},{"folders",QJsonArray{QJsonObject{{"key","inbox"},{"name","Inbox"}}}}};
        } else if (action=="centeral-credential-import") result["accounts"]=QJsonArray{};
        else if (action=="oauth" && input["provider"]=="microsoft" && input["user"]=="sample@custom.invalid")
            result["waiting"]=true;
        else if (action=="oauth-poll" && request["remember"].toBool()) {
            for (int n=0; n<500 && !QFile::exists(marker("verified")); ++n) QThread::msleep(10);
            if (!QFile::exists(marker("verified"))) return 8;
            result["error"]="Synthetic sign-in failed";
        } else if (action=="oauth-cancel") {
            mark("cancelled");
            result["closed"]=true;
        }
        else if (action=="connect" && input["user"]=="offline@custom.invalid") {
            mark("connecting");
            for (int n=0; n<500 && !QFile::exists(marker("fail")); ++n) QThread::msleep(10);
            if (!QFile::exists(marker("fail"))) return 8;
            result["error"]="Offline fixture";
        } else if (action=="connect" && input["host"]=="imap.custom.invalid" &&
                 input["user"]==(roster.isEmpty() ? "sample@custom.invalid" : "second@custom.invalid") &&
                 input["password"]=="synthetic" && request["remember"].toBool()) {
            const QJsonObject owner{{"host",input["host"]},{"user",input["user"]}};
            roster.append(QJsonObject{{"owner",owner},{"index",int(roster.size())},{"folders",folders},{"folder",0},{"cached",true}});
            result=page();
        } else if (action=="refresh") {
            mark("refresh");
            for (int n=0; n<500 && !QFile::exists(marker("continue")); ++n) QThread::msleep(10);
            if (!QFile::exists(marker("continue"))) return 8;
            result=page();
        } else if (action=="backfill") result["history"]=true;
        else { mark("unexpected"); return 9; }
        std::cout << QJsonDocument(result).toJson(QJsonDocument::Compact).constData() << std::endl;
    }
    return 0;
}

void drive() {
    QTimer::singleShot(0, [] {
        QMainWindow *window=nullptr;
        for (auto widget : QApplication::topLevelWidgets())
            if (auto main=qobject_cast<QMainWindow *>(widget); main && main->isVisible()) window=main;
        if (!window) qFatal("Missing mailbox");
        window->resize(990,700);
        auto wait=[](auto ready,const char *why) {
            if (!QTest::qWaitFor(ready,3200) || QFile::exists(marker("unexpected"))) qFatal("Failed: %s",why);
        };
        auto button=[&](QString text) -> QPushButton * {
            for (auto b : window->findChildren<QPushButton *>())
                if (b->isVisible() && b->text()==text) return b;
            return nullptr;
        };
        auto form=[&]() -> AccountForm * {
            for (auto widget : window->findChildren<QWidget *>("addAccountForm"))
                if (widget->isVisible()) return dynamic_cast<AccountForm *>(widget);
            return nullptr;
        };
        wait([&]{return button("Add account");},"signed-out setup");
        QTest::mouseClick(button("Add account"),Qt::LeftButton);
        wait([&]{return form() && form()->user->hasFocus();},"email first");
        auto panel=form();
        for (auto button : panel->buttons->buttons()) {
            auto icon=button->icon().pixmap(20).toImage();
            if (icon.isNull() || icon.pixelColor(0,0).alpha()) qFatal("Missing or opaque form glyph");
        }
        if (panel->submit->isEnabled() || panel->next->isEnabled() || QApplication::activeModalWidget())
            qFatal("Empty form accepted");
        auto isolated=[&] {
            return form() && !window->findChild<QListWidget *>("mailSettingsNavigation")->isVisible() &&
                !form()->findChild<QCheckBox *>() && !window->findChild<QComboBox *>("mailAccounts") &&
                !window->findChild<QTextEdit *>("mailServerDetails")->isVisible() &&
                !window->findChild<QListWidget *>("mailVisibleFolders")->isVisible() &&
                !window->findChild<QLineEdit *>("mailAccountLabel")->isVisible();
        };
        if (!isolated()) qFatal("Setup includes existing account controls");
        for (auto domain : {"gmail.com","googlemail.com","outlook.com","hotmail.com","live.com","msn.com",
                            "outlook.co.uk","hotmail.it","live.com.au","outlook.jp"}) {
            panel->user->setText("test@" + QString(domain).toUpper());
            if (panel->provider->currentIndex()!=(domain[0]=='g' ? 0 : 1) ||
                !panel->submit->isEnabled() || panel->password->isVisible()) qFatal("Wrong provider");
        }
        const QMap<QString,QString> providers{
            {"yahoo.com.br","imap.mail.yahoo.com"},{"me.com","imap.mail.me.com"},{"fastmail.fm","imap.fastmail.com"},{"yahoo.co.uk","imap.mail.yahoo.com"},
            {"aol.com","imap.aol.com"},{"zohomail.com","imap.zoho.com"},{"gmx.de","imap.gmx.net"},
            {"gmx.us","imap.gmx.com"},{"web.de","imap.web.de"},{"mail.com","imap.mail.com"}};
        for (auto it=providers.begin(); it!=providers.end(); ++it) {
            panel->user->setText("test@" + it.key());
            if (!panel->manual() || panel->host->text()!=it.value()) qFatal("Wrong IMAP provider");
        }
        panel->user->setText("test@yahoo.random.example");
        if (panel->provider->currentIndex()!=-1 || panel->manual()) qFatal("Unrelated Yahoo prefix");
        if (AccountForm::mxProvider("aspmx.l.google.com.")!=0 ||
            AccountForm::mxProvider("arbitrary.google.com")!=-1 ||
            AccountForm::mxProvider("alt5.aspmx.l.google.com")!=-1 ||
            AccountForm::mxProvider("aspmx5.googlemail.com")!=0 ||
            AccountForm::mxProvider("tenant.mail.protection.outlook.com")!=1 ||
            AccountForm::mxProvider("evilgoogle.com")!=-1 ||
            AccountForm::mxProvider("mail.protection.outlook.com.invalid")!=-1) qFatal("Unsafe MX match");
        QStringList queries;
        AccountForm::MxResult answer;
        panel->resolve = [&](QDnsLookup *job, AccountForm::MxResult finish) {
            if (job->type()!=QDnsLookup::MX) qFatal("Unexpected lookup");
            queries.append(job->name());
            answer=finish;
        };
        panel->user->setText("alex@studio.example");
        if (!queries.isEmpty() || !panel->next->isVisible() || !panel->next->isEnabled() ||
            panel->password->isVisible() || panel->host->isVisible()) qFatal("Unexpected lookup or manual form");
        QTest::keyClick(panel->user,Qt::Key_Return);
        if (queries!=QStringList{"studio.example."} || panel->next->isEnabled()) qFatal("Unexpected DNS query");
        const auto stale=answer;
        panel->user->setText("alex@new.example");
        QTest::mouseClick(panel->next,Qt::LeftButton);
        stale({"aspmx.l.google.com"});
        if (panel->provider->currentIndex()!=-1 || queries.size()!=2) qFatal("Late provider accepted");
        answer({"tenant.mail.protection.outlook.com."});
        if (panel->provider->currentIndex()!=1 || !panel->submit->isEnabled() || panel->password->isVisible())
            qFatal("Hosted Microsoft provider");
        panel->user->setText("alex@studio.example");
        QTest::keyClick(panel->user,Qt::Key_Return);
        answer({"aspmx.l.google.com","alt1.aspmx.l.google.com."});
        if (panel->provider->currentIndex()!=0 || !panel->submit->isEnabled()) qFatal("Hosted Google provider");
        panel->user->setText("alex@mixed.example");
        panel->next->click();
        answer({"aspmx.l.google.com","mail.extraneous.invalid"});
        if (!panel->manual() || panel->host->text()!="imap.mixed.example" || !panel->password->isVisible())
            qFatal("Untrusted MX used as endpoint");
        panel->password->setText("dummy");
        panel->host->setText("imap.alternate.example");
        if (!panel->password->text().isEmpty() || panel->submit->isEnabled()) qFatal("Password reused after host change");
        panel->host->clear();
        panel->user->setText("alex@offline.example");
        panel->next->click();
        answer({});
        if (!panel->manual() || panel->host->text()!="imap.offline.example") qFatal("Offline fallback");
        panel->user->setText("alex@timeout.example");
        panel->next->click();
        if (!QTest::qWaitFor([&]{return panel->manual();}, 4500) ||
            panel->host->text()!="imap.timeout.example") qFatal("Provider timeout blocked manual setup");
        answer({"aspmx.l.google.com"});
        if (!panel->manual()) qFatal("Timeout accepted late MX");
        panel->user->setText("alex@override.example");
        panel->next->click();
        panel->provider->setCurrentIndex(0);
        answer({"tenant.mail.protection.outlook.com"});
        if (panel->provider->currentIndex()!=0) qFatal("Lookup replaced provider override");
        qInfo("PASS domain-only Continue, stale result, offline fallback, provider and host overrides");
        panel->user->setText("test@gmail.com");
        panel->provider->setCurrentIndex(2);
        if (panel->host->text()!="imap.gmail.com" || !panel->password->isVisible()) qFatal("Gmail manual override");
        panel->user->clear();
        QTest::keyClicks(panel->user,"sample@custom.invalid");
        if (!panel->manual() || !panel->password->isVisible() || panel->submit->isEnabled() ||
            panel->host->text()!="imap.custom.invalid") qFatal("IMAP suggestion");
        panel->provider->setCurrentIndex(1);
        QTest::keyClick(panel->user, Qt::Key_Return);
        wait([&]{return panel->progress->isVisible() && !panel->user->isEnabled() && panel->status->isVisible() &&
            panel->status->text().contains("confirmation from Microsoft");},"waiting for provider");
        wait([&]{return panel->progress->isVisible() && panel->status->text().contains("Connecting");},"verifying");
        mark("verified");
        wait([&]{return !panel->progress->isVisible() && panel->user->isEnabled() && panel->status->text()=="Synthetic sign-in failed";},"inline retry");
        if (panel->user->text()!="sample@custom.invalid") qFatal("Lost email");
        panel->provider->setCurrentIndex(2);
        QTest::keyClick(panel->user, Qt::Key_Return);
        if (!panel->password->hasFocus()) qFatal("Password focus");
        QTest::keyClicks(panel->password,"synthetic");
        QTest::keyClick(panel->password, Qt::Key_Return);
        auto nav=window->findChild<QComboBox *>("accountNav");
        wait([&]{return nav && nav->isVisible() && nav->count()==2 && nav->currentIndex()==1;},"first account");
        qInfo("PASS signed-out email detection, manual override, retry and first account");
        for (auto action : window->findChild<QToolBar *>("mailboxToolbar")->actions())
            if (action->text()=="Refresh") action->trigger();
        wait([]{return QFile::exists(marker("refresh"));},"blocked refresh");
        QTest::mouseClick(nav,Qt::LeftButton);
        auto footer=nav->view()->findChild<QPushButton *>("addAccountFooter");
        wait([&]{return footer && footer->isVisible() && !footer->visibleRegion().isEmpty();},"picker footer");
        QTest::mouseClick(footer, Qt::LeftButton);
        wait([&]{return form() && !nav->view()->isVisible();},"open from picker");
        panel=form();
        panel->resolve = [](QDnsLookup *,AccountForm::MxResult) { qFatal("Manual setup made a request"); };
        QTest::keyClicks(panel->user,"second@custom.invalid");
        panel->provider->setCurrentIndex(2);
        QTest::keyClicks(panel->password,"synthetic");
        QTest::keyClick(panel->password,Qt::Key_Return);
        if (!panel->queued) qFatal("Busy add lost");
        QTest::keyClick(panel->user,Qt::Key_I,Qt::ControlModifier);
        if (form()!=panel || panel->user->text()!="second@custom.invalid") qFatal("Repeated shortcut replaced form");
        mark("continue");
        wait([&]{return nav->isVisible() && nav->count()==3 && nav->currentIndex()==2;},"second account");
        qInfo("PASS switcher footer, submit during refresh and updated roster");
        nav->setCurrentIndex(0);
        nav->activated(0);
        wait([&]{return window->findChild<QListWidget *>("inboxRows")->isVisible();},"unified inbox");
        QTest::mouseClick(nav,Qt::LeftButton);
        wait([&]{return footer->isVisible();},"unified footer");
        QTest::keyClick(nav->view(),Qt::Key_Tab);
        if (!footer->hasFocus()) qFatal("Footer inaccessible with keyboard");
        QTest::keyClick(footer,Qt::Key_Return);
        wait([&]{return form();},"keyboard add account");
        if (!QTest::qWaitFor([&]{return form()->user->hasFocus();},500)) {
            qWarning() << "Focus" << QApplication::activePopupWidget() << QApplication::activeWindow() << QApplication::focusWidget() << nav->view()->isVisible();
            qFatal("Missing email focus");
        }
        QPointer<AccountForm> previous(form());
        QTest::keyClick(form()->user,Qt::Key_Escape);
        auto sections=window->findChild<QListWidget *>("mailSettingsNavigation");
        auto inbox=window->findChild<QListWidget *>("inboxRows");
        auto back=window->findChild<QPushButton *>("mailSettingsBack");
        if (form() || !inbox->isVisible()) qFatal("Escape did not restore inbox");
        QTest::keyClick(window,Qt::Key_Comma,Qt::ControlModifier);
        wait([&]{return previous.isNull() && sections && sections->isVisible() && sections->count()==6;},
             "Settings lists both accounts");
        auto selectRow=[&](int row) {
            QTest::mouseClick(sections->viewport(),Qt::LeftButton,Qt::NoModifier,
                sections->visualItemRect(sections->item(row)).center());
        };
        selectRow(3);
        auto server=window->findChild<QTextEdit *>("mailServerDetails");
        if (!server->isVisible() || !server->toPlainText().contains("sample@custom.invalid")) qFatal("First owner");
        selectRow(4);
        if (!server->toPlainText().contains("second@custom.invalid")) qFatal("Second owner");
        selectRow(2);
        wait(isolated,"settings add isolated");
        form()->buttons->button(QDialogButtonBox::Cancel)->click();
        if (form() || !server->isVisible() || sections->currentRow()!=4 ||
            nav->currentIndex()!=0 || QApplication::activeModalWidget()) qFatal("Cancel changed account");
        qInfo("PASS Unified Inbox, keyboard footer, Settings Accounts, Escape and Cancel");
        auto open=[&] {
            QTest::keyClick(window,Qt::Key_I,Qt::ControlModifier);
            wait([&]{return form() && form()->user->hasFocus();},"reopen setup");
            panel=form();
            panel->resolve=[&](QDnsLookup *,AccountForm::MxResult finish) { answer=finish; };
            panel->user->setText("offline@custom.invalid");
            QTest::keyClick(panel->user,Qt::Key_Return);
        };
        open();
        answer({});
        panel->password->setText("synthetic");
        QTest::keyClick(panel->password,Qt::Key_Return);
        wait([]{return QFile::exists(marker("connecting"));},"offline attempt");
        if (!panel->progress->isVisible() || !panel->status->text().contains("Connecting")) qFatal("Missing connection state");
        back->click();
        if (form() || sections->currentRow()!=4 || !sections->isVisible()) qFatal("Sign-in blocked Settings");
        open();
        mark("fail");
        wait([&]{return window->windowTitle().contains("Offline fixture");},"old sign-in failure");
        if (form()!=panel || !panel->isEnabled() || !panel->user->hasFocus() ||
            !panel->password->text().isEmpty() || !panel->status->text().contains("Checking"))
            qFatal("Old sign-in altered new form");
        qInfo("PASS offline sign-in failure while switching Settings and retrying");
        for (int i=0; i<8; ++i) {
            QTest::keyClick(panel->user,Qt::Key_Escape);
            if (sections->isVisible()) QTest::keyClick(sections,Qt::Key_Escape);
            wait([&]{return inbox->isVisible();},"return to Unified Inbox");
            inbox->setFocus();
            answer({"aspmx.l.google.com"});
            if (!inbox->hasFocus() || form() || nav->currentIndex()!=0) qFatal("Late MX changed inbox");
            open();
        }
        back->setFocus();
        answer({});
        if (!panel->manual() || !back->hasFocus()) qFatal("MX took focus from Settings navigation");
        panel->password->setText("synthetic");
        panel->submit->click();
        back->setFocus();
        wait([&]{return panel->isEnabled() && panel->status->text()=="Offline fixture";},"retry offline");
        if (!back->hasFocus() || !panel->password->text().isEmpty()) qFatal("Retry took focus or retained password");
        qInfo("PASS delayed MX after leaving setup, inbox focus and Settings navigation");
        back->click();
        QTest::keyClick(window,Qt::Key_I,Qt::ControlModifier);
        wait([&]{return form() && form()->user->hasFocus();},"setup for browser cancel");
        panel=form();
        panel->user->setText("sample@custom.invalid");
        panel->provider->setCurrentIndex(1);
        panel->submit->click();
        wait([&]{return panel->status->text().contains("confirmation");},"pending before cancel");
        panel->buttons->button(QDialogButtonBox::Cancel)->click();
        wait([&]{return inbox->isVisible() && QFile::exists(marker("cancelled"));},"cancel provider sign-in");
        qInfo("PASS provider confirmation, verification, error and cancellation");
        QCoreApplication::quit();
    });
}
Q_COREAPP_STARTUP_FUNCTION(drive)
}

int main(int argc, char **argv) {
    if (argc==2 && QByteArray(argv[1])=="--core") return service();
    if (argc!=2 || QByteArray(argv[1])!="--smoke") return 1;
    QTemporaryDir home;
    if (!home.isValid()) return 1;
    for (auto key : {"HOME","XDG_DATA_HOME","XDG_CONFIG_HOME","XDG_CACHE_HOME","XDG_RUNTIME_DIR"})
        qputenv(key,home.path().toUtf8());
    qputenv("QT_QPA_PLATFORM","offscreen");
    argv[1]=nullptr;
    return runMailbox(1,argv);
}
