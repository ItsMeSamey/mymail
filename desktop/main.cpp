#include "composer.hpp"
#include "reader.hpp"
#include <QSaveFile>
#include <QStandardPaths>

class MailSplitter final : public QSplitter {
    class Handle final : public QSplitterHandle {
    public:
        explicit Handle(QSplitter *owner) : QSplitterHandle(Qt::Horizontal, owner) {
            setFocusPolicy(Qt::StrongFocus);
            setAccessibleName(tr("Resize pane"));
            setToolTip(tr("Resize with Left or Right"));
        }
        void keyPressEvent(QKeyEvent *event) override {
            if (event->key() != Qt::Key_Left && event->key() != Qt::Key_Right)
                return QSplitterHandle::keyPressEvent(event);
            int step = fontMetrics().height();
            moveSplitter(x() + (event->key() == Qt::Key_Right ? step : -step));
        }
    };
    QSplitterHandle *createHandle() override { return new Handle(this); }
};

int main(int argc, char **argv) {
    QApplication app(argc, argv);
    app.setApplicationName("MyMail");
    QMainWindow window;
    window.setWindowTitle("MyMail");
    window.setWindowIcon(QIcon::fromTheme("internet-mail"));
    window.resize(QSize(1120, 720).boundedTo(window.screen()->availableGeometry().size() * 0.92));
    window.setStyleSheet(R"(
        QToolBar { border: none; padding: 6px; spacing: 5px }
        QToolButton { padding: 6px; border: none }
        QToolButton:hover, QToolButton:focus { background: palette(midlight) }
        QLineEdit, QComboBox { padding: 5px 8px; border: 1px solid palette(mid) }
        QLineEdit:focus, QComboBox:focus { border-color: palette(highlight) }
        QListView { background: palette(alternate-base) }
        QListView::item { padding: 9px 12px }
        QListView::item:hover:!selected { background: palette(midlight) }
        QListView::item:selected { background: palette(highlight); color: palette(highlighted-text) }
        QSplitter::handle { background: palette(window) }
        QSplitter::handle:hover, QSplitter::handle:focus { background: palette(highlight) }
        QStatusBar::item { border: none }
    )");
    auto bar = window.addToolBar(QObject::tr("Mailbox"));
    bar->setMovable(false);
    bar->setToolButtonStyle(Qt::ToolButtonIconOnly);
    auto action = [&](QString name, QStyle::StandardPixmap icon, QString label, QKeySequence key) {
        auto a = bar->addAction(QIcon::fromTheme(name, app.style()->standardIcon(icon)), label);
        a->setShortcut(key);
        return a;
    };
    auto back = action("go-previous", QStyle::SP_ArrowBack, QObject::tr("Messages"), QKeySequence("Alt+Left"));
    auto connectAccount = action("network-connect", QStyle::SP_DriveNetIcon, QObject::tr("Connect IMAP"), QKeySequence("Ctrl+I"));
    auto directory = action("folder-open", QStyle::SP_DirOpenIcon, QObject::tr("Open Maildir"), QKeySequence("Ctrl+M"));
    auto open = action("document-open", QStyle::SP_DialogOpenButton, QObject::tr("Open"), QKeySequence::Open);
    auto refresh = action("view-refresh", QStyle::SP_BrowserReload, QObject::tr("Refresh"), QKeySequence::Refresh);
    auto compose = action("mail-message-new", QStyle::SP_FileIcon, QObject::tr("Compose"), QKeySequence::New);
    auto reply = action("mail-reply-sender", QStyle::SP_ArrowBack, QObject::tr("Reply"), QKeySequence("Ctrl+R"));
    auto star = action("starred", QStyle::SP_DialogYesButton, QObject::tr("Star"), QKeySequence("Ctrl+Shift+S"));
    star->setCheckable(true);
    auto seen = action("mail-mark-unread", QStyle::SP_MessageBoxInformation, QObject::tr("Mark unread"), QKeySequence("Ctrl+U"));
    auto files = action("mail-attachment", QStyle::SP_DialogSaveButton, QObject::tr("Save attachment"), QKeySequence("Ctrl+Shift+A"));
    auto drafts = action("mail-folder-drafts", QStyle::SP_DirIcon, QObject::tr("Drafts"), QKeySequence("Ctrl+D"));
    Composer editor(&window);
    QMenu choices(&window);
    auto folders = new QComboBox;
    folders->setAccessibleName(QObject::tr("Folder"));
    folders->setMinimumContentsLength(8);
    folders->setSizeAdjustPolicy(QComboBox::AdjustToMinimumContentsLengthWithIcon);

    auto filter = new QLineEdit;
    filter->setPlaceholderText(QObject::tr("Filter this page"));
    filter->setClearButtonEnabled(true);
    filter->setAccessibleName(filter->placeholderText());
    auto newer = action("go-previous", QStyle::SP_ArrowBack, QObject::tr("Newer"), QKeySequence("Ctrl+PgUp"));
    auto older = action("go-next", QStyle::SP_ArrowForward, QObject::tr("Older"), QKeySequence("Ctrl+PgDown"));

    auto split = new MailSplitter;
    window.setCentralWidget(split);
    auto rail = new QListView;
    rail->setAccessibleName(QObject::tr("Folders"));
    rail->setModel(folders->model());
    rail->setEditTriggers(QAbstractItemView::NoEditTriggers);
    rail->setFrameShape(QFrame::NoFrame);
    rail->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    rail->setMinimumWidth(76);
    rail->setIconSize(QSize(20, 20));
    rail->setTextElideMode(Qt::ElideRight);
    auto feed = new QWidget;
    auto layout = new QVBoxLayout(feed);
    layout->setContentsMargins(0, 0, 0, 0);
    layout->setSpacing(0);
    auto controls = new QHBoxLayout;
    controls->setContentsMargins(8, 6, 8, 6);
    controls->addWidget(folders, 2);
    controls->addWidget(filter, 3);
    layout->addLayout(controls);
    auto list = new QListWidget;
    list->setAccessibleName(QObject::tr("Messages"));
    list->setFrameShape(QFrame::NoFrame);
    list->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    list->setVerticalScrollMode(QAbstractItemView::ScrollPerPixel);
    list->setTextElideMode(Qt::ElideRight);
    list->setSpacing(0);
    auto reader = new MessageReader;
    reader->setReadOnly(true);
    reader->setAccessibleName(QObject::tr("Message"));
    reader->setFrameShape(QFrame::NoFrame);
    reader->document()->setDocumentMargin(18);
    reader->setTabChangesFocus(true);
    reader->setWordWrapMode(QTextOption::WrapAtWordBoundaryOrAnywhere);
    layout->addWidget(list);
    split->addWidget(rail);
    split->addWidget(feed);
    split->addWidget(reader);
    split->setChildrenCollapsible(false);
    split->setHandleWidth(6);
    split->setStretchFactor(2, 1);
    feed->setMinimumWidth(210);
    reader->setMinimumWidth(240);
    QList<int> preferred{180, 340, 580};
    bool compact = false;
    bool reading = false;
    auto adjust = [&] {
        const bool narrow = window.width() < qMax(760, window.fontMetrics().averageCharWidth() * 95);
        const bool restore = compact && !narrow;
        if (narrow && !compact) {
            if (filter->hasFocus() || rail->hasFocus()) reading = false;
            else if (reader->hasFocus() && !reader->document()->isEmpty()) reading = true;
        }
        compact = narrow;
        const bool showReader = compact && reading;
        const bool focusReader = showReader && feed->isVisible() &&
            (feed->isAncestorOf(app.focusWidget()) || rail->hasFocus());
        const bool focusFeed = compact && !reading && (reader->hasFocus() || rail->hasFocus());
        const bool focusRail = restore && folders->hasFocus();
        back->setVisible(showReader);
        rail->setVisible(!compact);
        folders->setVisible(compact);
        feed->setVisible(!showReader);
        reader->setVisible(!compact || reading);
        if (restore) split->setSizes(preferred);
        if (focusReader) reader->setFocus();
        if (focusFeed) list->setFocus();
        if (focusRail) rail->setFocus();
    };
    split->setSizes(preferred);
    QObject::connect(split, &QSplitter::splitterMoved, [&] {
        if (!compact) preferred = split->sizes();
    });
    auto escape = new QShortcut(QKeySequence(Qt::Key_Escape), reader);
    escape->setContext(Qt::WidgetShortcut);
    QObject::connect(escape, &QShortcut::activated, back, [back] {
        if (back->isVisible()) back->trigger();
    });
    QObject::connect(back, &QAction::triggered, [&] {
        reading = false;
        adjust();
        list->setFocus();
    });
    auto find = new QShortcut(QKeySequence::Find, &window);
    QObject::connect(find, &QShortcut::activated, [&] {
        if (!filter->isEnabled()) return;
        reading = false;
        adjust();
        filter->setFocus();
        filter->selectAll();
    });
    QObject::connect(filter, &QLineEdit::textChanged, [&](const QString &query) {
        for (int i = 0; i < list->count(); ++i)
            list->item(i)->setHidden(!list->item(i)->text().contains(query, Qt::CaseInsensitive));
    });

    QProcess core;
    QJsonObject state;
    QString operation;
    bool busy = false;
    QTimer poll;
    poll.setSingleShot(true);
    auto cancelLogin = new QPushButton(QObject::tr("Cancel sign-in"), &window);
    window.statusBar()->addPermanentWidget(cancelLogin);
    cancelLogin->hide();
    auto continueLogin = [&](const QString &command) {
        operation = command;
        cancelLogin->setEnabled(false);
        core.write(QJsonDocument(QJsonObject{{"action", command}}).toJson(QJsonDocument::Compact) + '\n');
    };
    QObject::connect(&poll, &QTimer::timeout, [&] { continueLogin("oauth-poll"); });
    QObject::connect(cancelLogin, &QPushButton::clicked, [&] {
        poll.stop();
        continueLogin("oauth-cancel");
    });
    auto activeRow = [&]() {
        auto rows = state.value("rows").toArray();
        auto index = state.value("selected").toInteger(-1);
        return state.value("live").toBool() && index >= 0 && index < rows.size()
            ? rows.at(index).toObject() : QJsonObject{};
    };
    auto pending = [&](bool value) {
        busy = value;
        for (auto command : {connectAccount, directory, open}) command->setEnabled(!value);
        folders->setEnabled(!value);
        rail->setAttribute(Qt::WA_TransparentForMouseEvents, value);
        filter->setEnabled(!value);
        list->setAttribute(Qt::WA_TransparentForMouseEvents, value);
        refresh->setEnabled(!value && !state.isEmpty());
        compose->setEnabled(!value);
        drafts->setEnabled(!value && !state.isEmpty() && !state.value("live").toBool());
        auto row = activeRow();
        for (auto control : {star, seen}) {
            control->setVisible(!row.isEmpty());
            control->setEnabled(!value && !row.isEmpty());
        }
        files->setVisible(!state.value("files").toArray().isEmpty());
        files->setEnabled(!value);
        star->setText(row.value("star").toBool() ? QObject::tr("Remove star") : QObject::tr("Star"));
        star->setChecked(row.value("star").toBool());
        seen->setText(row.value("read").toBool() ? QObject::tr("Mark unread") : QObject::tr("Mark read"));
        reply->setEnabled(!value && state.value("reply").toBool());
        older->setEnabled(!value && state.value("older").toBool());
        newer->setEnabled(!value && state.value("newer").toBool());
        if (value) window.statusBar()->showMessage(QObject::tr("Loading…"));
    };
    auto send = [&](QString command, QJsonValue id = QJsonValue(), QString path = QString()) {
        if (busy || core.state() != QProcess::Running) return;
        operation = command;
        pending(true);
        QJsonObject request{{"action", command}, {"id", id}, {"path", path}, {"folder", state.value("folder")}};
        if (command == "star" || command == "seen") {
            auto row = activeRow();
            request["key"] = row.value("key");
            request["enabled"] = !row.value(command == "star" ? "star" : "read").toBool();
        }
        if (command == "save" || command == "submit") {
            request["changes"] = command == "submit" ? editor.message() : editor.changes();
            editor.beginSaving();
        }
        core.write(QJsonDocument(request).toJson(QJsonDocument::Compact) + '\n');
    };
    QString savePath;
    QJsonObject requestedFile;
    QObject::connect(files, &QAction::triggered, [&] {
        const auto parts = state.value("files").toArray();
        QMenu menu(&window);
        for (const auto &entry : parts) {
            const auto part = entry.toObject();
            const auto label = part.value("name").toString() + "    " + QLocale().formattedDataSize(part.value("size").toInteger());
            menu.addAction(label);
        }
        auto choice = menu.exec(bar->mapToGlobal(bar->actionGeometry(files).bottomLeft()));
        if (!choice) return;
        const auto part = parts.at(menu.actions().indexOf(choice)).toObject();
        const QDir downloads(QStandardPaths::writableLocation(QStandardPaths::DownloadLocation));
        const auto path = QFileDialog::getSaveFileName(&window, QObject::tr("Save attachment"),
                                                       downloads.filePath(part.value("name").toString()));
        if (path.isEmpty() || busy || core.state() != QProcess::Running) return;
        savePath = path;
        requestedFile = part;
        send("attachment", part.value("id"));
    });
    QObject::connect(star, &QAction::triggered, [&] { send("star", state.value("selected")); });
    QObject::connect(seen, &QAction::triggered, [&] { send("seen", state.value("selected")); });
    QObject::connect(compose, &QAction::triggered, [&] { send("compose"); });
    QObject::connect(reply, &QAction::triggered, [&] {
        if (state.value("live").toBool()) editor.edit(state.value("replyFields").toObject(), true);
        else send("reply");
    });
    QObject::connect(drafts, &QAction::triggered, [&] { send("drafts"); });
    QObject::connect(&editor.buttons, &QDialogButtonBox::accepted, [&] {
        if (!state.isEmpty() && !state.value("live").toBool()) return send("save");
        const auto address = state.value("signedIn").toString();
        if (!address.isEmpty()) {
            QMessageBox confirm(QMessageBox::Question, QObject::tr("Send message"),
                QObject::tr("Send from %1?").arg(address), QMessageBox::Cancel, &editor);
            confirm.setTextFormat(Qt::PlainText);
            auto submit = confirm.addButton(QObject::tr("Send"), QMessageBox::AcceptRole);
            confirm.setDefaultButton(QMessageBox::Cancel);
            confirm.exec();
            if (confirm.clickedButton() == submit) send("submit");
            return;
        }
        const auto login = editor.confirmSubmission();
        if (!login.isEmpty()) send("submit", login);
    });
    QObject::connect(&editor, &QDialog::rejected, [&] { send("cancel"); });
    QObject::connect(directory, &QAction::triggered, [&] {
        auto path = QFileDialog::getExistingDirectory(&window, QObject::tr("Open Maildir"));
        if (!path.isEmpty()) send("maildir", {}, path);
    });
    QObject::connect(connectAccount, &QAction::triggered, [&] {
        QDialog dialog(&window);
        dialog.setWindowTitle(QObject::tr("IMAP over TLS · 993"));
        QFormLayout form(&dialog);
        form.setRowWrapPolicy(QFormLayout::WrapLongRows);
        QComboBox provider;
        provider.addItem(QObject::tr("Google"), "google");
        provider.addItem(QObject::tr("Microsoft"), "microsoft");
        provider.addItem(QObject::tr("Other IMAP server"), "manual");
        form.addRow(QObject::tr("Account"), &provider);
        QLineEdit host, user, password;
        host.setPlaceholderText("imap.example.com");
        password.setEchoMode(QLineEdit::Password);
        form.addRow(QObject::tr("Server"), &host);
        form.addRow(QObject::tr("Username"), &user);
        form.addRow(QObject::tr("App password"), &password);
        QDialogButtonBox buttons(QDialogButtonBox::Ok | QDialogButtonBox::Cancel);
        auto submit = buttons.button(QDialogButtonBox::Ok);
        auto manual = [&] { return provider.currentData().toString() == "manual"; };
        auto validate = [&] {
            submit->setEnabled(!user.text().trimmed().isEmpty() &&
                (!manual() || (!host.text().trimmed().isEmpty() && !password.text().isEmpty())));
        };
        auto mode = [&] {
            form.setRowVisible(&host, manual());
            form.setRowVisible(&password, manual());
            user.setPlaceholderText(manual() ? QObject::tr("Username") : QObject::tr("Email address"));
            submit->setText(manual() ? QObject::tr("Connect") : QObject::tr("Sign in"));
            password.clear();
            validate();
            dialog.adjustSize();
        };
        for (auto input : {&host, &user, &password})
            QObject::connect(input, &QLineEdit::textChanged, &dialog, validate);
        QObject::connect(&provider, &QComboBox::currentIndexChanged, &dialog, mode);
        form.addRow(&buttons);
        QObject::connect(&buttons, &QDialogButtonBox::accepted, &dialog, &QDialog::accept);
        QObject::connect(&buttons, &QDialogButtonBox::rejected, &dialog, &QDialog::reject);
        mode();
        if (dialog.exec() == QDialog::Accepted) {
            if (manual()) send("connect", QJsonObject{{"host", host.text()}, {"user", user.text()}, {"password", password.text()}});
            else send("oauth", QJsonObject{{"provider", provider.currentData().toString()}, {"user", user.text()}});
        }
        password.clear();
    });
    QObject::connect(open, &QAction::triggered, [&] {
        auto path = QFileDialog::getOpenFileName(&window, QObject::tr("Open account database"));
        if (!path.isEmpty()) send("open", {}, path);
    });
    QObject::connect(refresh, &QAction::triggered, [&] { send("refresh"); });
    QObject::connect(newer, &QAction::triggered, [&] { send("newer"); });
    QObject::connect(older, &QAction::triggered, [&] { send("older"); });
    auto selectFolder = [&](int index) {
        if (busy || index < 0 || folders->itemData(index).toLongLong() == state.value("folder").toInteger(-1)) return;
        filter->clear();
        send("folder", folders->itemData(index).toLongLong());
    };
    QObject::connect(folders, &QComboBox::activated, selectFolder);
    auto choose = [&](const QModelIndex &index) { selectFolder(index.row()); };
    QObject::connect(rail, &QListView::clicked, choose);
    QObject::connect(rail, &QListView::activated, choose);
    QObject::connect(rail->selectionModel(), &QItemSelectionModel::currentChanged,
        rail, [rail](const QModelIndex &current) {
            if (!rail->hasFocus() || !current.isValid()) return;
            auto bounds = rail->visualRect(current);
            QToolTip::showText(rail->viewport()->mapToGlobal(bounds.bottomLeft()),
                               current.data(Qt::ToolTipRole).toString(), rail->viewport(), bounds);
        });
    auto read = [&](QListWidgetItem *item) {
        if (item) send("read", item->data(Qt::UserRole).toLongLong());
    };
    QObject::connect(list, &QListWidget::itemClicked, read);
    QObject::connect(list, &QListWidget::itemActivated, read);
    QObject::connect(&core, &QProcess::readyReadStandardOutput, [&] {
        while (core.canReadLine()) {
            auto result = QJsonDocument::fromJson(core.readLine()).object();
            if (result.contains("authorize") || result.value("waiting").toBool()) {
                if (result.contains("authorize")) {
                    const auto url = QUrl(result.value("authorize").toString());
                    if (url.scheme() != "https" ||
                        (url.host() != "accounts.google.com" && url.host() != "login.microsoftonline.com") ||
                        !QDesktopServices::openUrl(url)) {
                        continueLogin("oauth-cancel");
                        continue;
                    }
                    window.statusBar()->showMessage(QObject::tr("Continue in your browser"));
                    cancelLogin->show();
                }
                cancelLogin->setEnabled(true);
                poll.start(350);
                continue;
            }
            cancelLogin->hide();
            if (!result.contains("rows")) {
                pending(false);
                window.statusBar()->clearMessage();
                if (operation == "attachment") {
                    const auto bytes = QByteArray::fromBase64Encoding(result.value("data").toString().toLatin1(),
                                                                     QByteArray::AbortOnBase64DecodingErrors);
                    QSaveFile output(savePath);
                    const bool valid = result.value("id") == requestedFile.value("id") &&
                        result.value("data").isString() && bytes &&
                        bytes.decoded.size() == requestedFile.value("size").toInteger(-1);
                    savePath.clear();
                    requestedFile = {};
                    if (valid && output.open(QIODevice::WriteOnly) &&
                        output.write(bytes.decoded) == bytes.decoded.size() && output.commit()) {
                        window.statusBar()->showMessage(QObject::tr("Attachment saved"), 2500);
                    } else {
                        window.statusBar()->showMessage(result.value("error").toString(QObject::tr("Could not save attachment")));
                    }
                    continue;
                }
                if (result.contains("editor")) {
                    editor.edit(result["editor"].toObject(), state.isEmpty() || state.value("live").toBool());
                    continue;
                }
                if (result.contains("drafts")) {
                    choices.clear();
                    int index = 0;
                    for (auto title : result["drafts"].toArray()) {
                        auto option = choices.addAction(title.toString().replace("&", "&&"));
                        QObject::connect(option, &QAction::triggered, [&, index] { send("resume", index); });
                        ++index;
                    }
                    if (!index) window.statusBar()->showMessage(QObject::tr("No editable drafts"));
                    else choices.popup(bar->mapToGlobal(bar->actionGeometry(drafts).bottomLeft()));
                    continue;
                }
                if (result["closed"].toBool()) continue;
                if (operation == "submit") {
                    if (result["sent"].toBool()) {
                        editor.finishSaving({});
                        editor.accept();
                        window.statusBar()->showMessage(QObject::tr("Accepted by SMTP server"), 3500);
                    } else {
                        editor.finishSaving(result["error"].toString(QObject::tr("Delivery uncertain. Check before resending.")));
                    }
                    continue;
                }
                if (operation == "save") {
                    editor.finishSaving(result["error"].toString());
                    if (result["saved"].toBool()) {
                        editor.accept();
                        window.statusBar()->showMessage(QObject::tr("Draft saved"), 2500);
                    }
                    continue;
                }
                for (int i = 0; i < folders->count(); ++i)
                    if (folders->itemData(i).toLongLong() == state.value("folder").toInteger()) {
                        folders->setCurrentIndex(i);
                        rail->setCurrentIndex(folders->model()->index(i, 0));
                    }
                list->clearSelection();
                if (state.value("selected").isDouble())
                    for (int i = 0; i < list->count(); ++i)
                        if (list->item(i)->data(Qt::UserRole).toLongLong() == state.value("selected").toInteger())
                            list->setCurrentItem(list->item(i));
                window.statusBar()->showMessage(result["error"].toString(QObject::tr("Invalid mailbox response")));
                continue;
            }
            const bool changedFlag = operation == "seen" || operation == "star";
            if (changedFlag) {
                for (auto key : {"body", "rich", "reply", "replyFields", "files"}) result[key] = state.value(key);
            }
            const bool switched = operation == "open" || operation == "connect" || operation == "oauth-poll" || operation == "maildir";
            if (switched) filter->clear();
            const bool samePage = !switched && state.value("rows") == result.value("rows") &&
                                  state.value("folder") == result.value("folder");
            const bool sameMessage = !switched && state.value("folder") == result.value("folder") &&
                state.value("selected") == result.value("selected") && state.value("body") == result.value("body") &&
                state.value("rich") == result.value("rich");
            const bool rebuildFolders = switched || state.value("folders") != result.value("folders");
            state = result;
            pending(false);
            if (rebuildFolders) folders->clear();
            int folderIndex = 0;
            for (auto value : state["folders"].toArray()) {
                auto folder = value.toObject();
                QString label = folder["name"].toString();
                if (folder["unread"].toInteger()) label += QString("   %1").arg(folder["unread"].toInteger());
                if (folder["stars"].toInteger()) label += QString("   ★ %1").arg(folder["stars"].toInteger());
                if (rebuildFolders) {
                    auto icon = QIcon::fromTheme("folder", app.style()->standardIcon(QStyle::SP_DirIcon));
                    folders->addItem(icon, label, folder["id"].toInteger());
                    folders->setItemData(folderIndex, label.toHtmlEscaped().prepend("<qt>").append("</qt>"), Qt::ToolTipRole);
                    folders->setItemData(folderIndex, label, Qt::AccessibleTextRole);
                }
                if (folder.value("id") == state.value("folder")) {
                    folders->setCurrentIndex(folderIndex);
                    rail->setCurrentIndex(folders->model()->index(folderIndex, 0));
                }
                ++folderIndex;
            }
            const int feedOffset = list->verticalScrollBar()->value();
            if (!samePage) list->clear();
            list->clearSelection();
            int index = 0;
            for (auto value : state["rows"].toArray()) {
                auto row = value.toObject();
                auto item = samePage ? list->item(index) : new QListWidgetItem(list);
                ++index;
                if (!samePage) {
                    QString title = row["star"].toBool() ? QStringLiteral("★  ") : QString();
                    title += row["sender"].toString().simplified();
                    if (row["date"].isDouble())
                        title += "    " + QLocale().toString(QDateTime::fromMSecsSinceEpoch(row["date"].toInteger()), QLocale::ShortFormat);
                    title += "\n" + row["subject"].toString().simplified();
                    auto preview = row["preview"].toString().simplified();
                    if (!preview.isEmpty()) title += "\n" + preview;
                    item->setText(title);
                    QString announcement = row["read"].toBool(true) ? QString() : QObject::tr("Unread, ");
                    if (row["star"].toBool()) announcement += QObject::tr("Starred, ");
                    item->setData(Qt::AccessibleTextRole, announcement + title);
                    item->setData(Qt::UserRole, row["id"].toInteger());
                    auto font = list->font();
                    font.setBold(!row["read"].toBool(true));
                    item->setFont(font);
                    item->setHidden(!title.contains(filter->text(), Qt::CaseInsensitive));
                }
                if (row.value("id") == state.value("selected")) list->setCurrentItem(item);
            }
            if ((operation == "read" || changedFlag) && !samePage) {
                static_cast<QAbstractItemView *>(list)->doItemsLayout();
                list->verticalScrollBar()->setValue(feedOffset);
            }
            if (!sameMessage) reader->display(state);
            if (!state.value("selected").isDouble()) reading = false;
            else if (operation == "read") reading = true;
            adjust();
            if (compact && reading && operation == "read") reader->setFocus();
            window.statusBar()->showMessage(state["status"].toString());
        }
    });
    auto stopped = [&](const QString &message) {
        poll.stop();
        cancelLogin->hide();
        busy = true;
        for (auto command : bar->actions())
            if (command != back) command->setEnabled(false);
        rail->setEnabled(false);
        folders->setEnabled(false);
        filter->setEnabled(true);
        list->setAttribute(Qt::WA_TransparentForMouseEvents, false);
        if (editor.isVisible()) {
            editor.finishSaving(operation == "submit" ? QObject::tr("Delivery uncertain. Check before resending.")
                                                       : QObject::tr("Service stopped. Copy edits before closing."));
            editor.buttons.button(QDialogButtonBox::Save)->setEnabled(false);
        }
        window.statusBar()->showMessage(message);
    };
    QObject::connect(&core, &QProcess::errorOccurred, [&](QProcess::ProcessError) {
        stopped(QObject::tr("Mailbox service unavailable"));
    });
    QObject::connect(&core, &QProcess::finished, [&] {
        stopped(QObject::tr("Mailbox service stopped"));
    });
    QObject::connect(&core, &QProcess::started, [&] {
        pending(false);
        const auto path = app.arguments().value(1);
        if (path == "--compose") send("compose");
        else if (path.startsWith("mailto:", Qt::CaseInsensitive)) send("mailto", {}, path);
        else if (path.isEmpty()) {
            window.statusBar()->showMessage(QObject::tr("Connect IMAP or open a Maildir or offline profile"));
        } else send(QFileInfo(path).isDir() ? "maildir" : "open", {}, path);
    });
    pending(true);
    QString program = app.applicationDirPath() + "/mymail-core";
#ifdef Q_OS_WIN
    program += ".exe";
#endif
    core.start(program);
    adjust();
    window.show();
    auto widthConnection = QObject::connect(window.windowHandle(), &QWindow::widthChanged, adjust);
    int result = app.exec();
    QObject::disconnect(widthConnection);
    core.disconnect();
    core.closeWriteChannel();
    if (!core.waitForFinished(1000)) core.kill();
    return result;
}
