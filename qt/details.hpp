#pragma once
#include <QtWidgets>
#include <smallthingz/bettermail/list_presentation.hpp>
#include <optional>
#include <functional>

namespace MailDetails {
inline QString shortTime(const QTime &time, const QLocale &locale) {
    return locale.toString(time, locale.timeFormat(QLocale::ShortFormat).remove(":ss"));
}

struct HeaderReceipt {
    QJsonValue id;
    QJsonObject page;
    quint64 epoch, viewEpoch;
};

inline bool readerVisible(const QStackedWidget &pages, const QWidget &mailbox, const QWidget &reader) {
    return pages.currentWidget() == &mailbox && reader.isVisible() && !reader.window()->isMinimized();
}

inline bool admitsHeaders(const HeaderReceipt &receipt, const QJsonObject &page, quint64 epoch,
    quint64 viewEpoch, bool visibleReaderSelected) {
    return visibleReaderSelected && receipt.epoch == epoch && receipt.viewEpoch == viewEpoch && receipt.page == page &&
        receipt.id.isDouble() && receipt.id.toInteger(-1) > 0 &&
        receipt.id == page.value("original").toObject().value("id");
}

inline std::optional<QJsonObject> forwardedEditor(const QJsonObject &result, const QJsonValue &id) {
    if (id != result.value("id") || !result.value("editor").isObject() || !result.value("data").isString())
        return std::nullopt;
    auto editor = result.value("editor").toObject();
    auto part = editor.take("forwarded").toObject();
    const auto size = part.value("size").toInteger(-1);
    const auto data = result.value("data").toString();
    constexpr qint64 max = 12 * 1024 * 1024;
    if (part.value("name") != "message.eml" || part.value("type") != "message/rfc822" ||
        part.value("kind") != "rfc822" || size <= 0 || size > max ||
        data.size() != ((size + 2) / 3) * 4 || editor.contains("attachments") ||
        !editor.value("subject").isString() || !editor.value("body").isString()) return std::nullopt;
    // Exact base64 decoding and byte count are checked by Composer::edit
    // before adoption; the wire backend separately validates RFC822 bytes.
    const QJsonObject attachment{{"name","message.eml"},{"type","message/rfc822"},
        {"kind","rfc822"},{"size",size},{"data",data}};
    // Do not adopt any unexpected recipient, sender or transport fields.
    return QJsonObject{{"subject",editor.value("subject")},{"body",editor.value("body")},
        {"attachments",QJsonArray{attachment}}};
}

inline std::optional<QString> plainText(const QJsonObject &result, const QJsonValue &id) {
    if (id != result.value("id") || !result.value("body").isString()) return std::nullopt;
    const auto text = result.value("body").toString();
    // Core bounds projected UTF-8 to 32 MiB; use same conservative UTF-16
    // code-unit cap without making another full-sized UTF-8 copy.
    if (text.size() > 32 * 1024 * 1024) return std::nullopt;
    return text;
}

inline std::optional<QString> headerText(const QJsonObject &result, const QJsonValue &id) {
    if (id != result.value("id") || !result.value("headers").isArray()) return std::nullopt;
    const auto headers = result.value("headers").toArray();
    if (headers.isEmpty() || headers.size() > 4096) return std::nullopt;
    QString text;
    qsizetype units = 0;
    // Mirrors the core's bounded projection, with room for presentation separators.
    constexpr qsizetype bound = 3 * 256 * 1024;
    for (const auto &entry : headers) {
        const auto row = entry.toObject();
        const auto name = row.value("name"), value = row.value("value");
        if (!name.isString() || !value.isString()) return std::nullopt;
        const auto label = name.toString(), content = value.toString();
        if (label.isEmpty() || label.contains('\n') || label.contains('\r') ||
            label.size() > bound - units || content.size() > bound - units - label.size()) return std::nullopt;
        units += label.size() + content.size();
        if (!text.isEmpty()) text += "\n\n";
        text += label + ": " + content;
    }
    return text;
}
}

class MessageDetails final : public QToolButton {
    struct Field { QString role, text, copy; bool participant = false; };
    QList<Field> fields;
    QString recipients;
    QLabel *dateLabel = new QLabel(this);
    QJsonValue headerId;
    quint64 viewGeneration = 0;
    QPointer<QWidget> watchedWindow;
    bool watchedMinimized = false;

    void updateTitle() {
        const auto metrics = fontMetrics();
        const int available = qMax(0, width() - 3 * metrics.height());
        const int dateWidth = dateLabel->sizeHint().width();
        const bool showDate = !dateLabel->text().isEmpty() && available >= dateWidth;
        dateLabel->setVisible(showDate);
        if (showDate) dateLabel->setGeometry(width() - dateWidth - 4, 0, dateWidth, height());
        const int space = showDate ? available - dateWidth : available;
        const auto label = metrics.elidedText(recipients, Qt::ElideRight, space);
        setText(label.trimmed().replace('&', "&&"));
    }
    QVBoxLayout &readerLayout;
    QPointer<QWidget> panel;
    void details() {
        if (panel && panel->objectName() == "messageDetails") return closePanel();
        auto box = openPanel("messageDetails");
        auto table = new QTableWidget(fields.size(), 2);
        table->setAccessibleName(tr("Message details"));
        table->setEditTriggers(QAbstractItemView::NoEditTriggers);
        table->setSelectionBehavior(QAbstractItemView::SelectRows);
        table->setShowGrid(false);
        table->setFrameShape(QFrame::NoFrame);
        table->horizontalHeader()->hide();
        table->verticalHeader()->hide();
        table->horizontalHeader()->setSectionResizeMode(0, QHeaderView::ResizeToContents);
        table->horizontalHeader()->setStretchLastSection(true);
        table->setTextElideMode(Qt::ElideMiddle);
        for (int i = 0; i < fields.size(); ++i) {
            const auto &field = fields.at(i);
            auto label = new QTableWidgetItem(field.role);
            label->setForeground(palette().brush(QPalette::PlaceholderText));
            auto value = new QTableWidgetItem(field.text);
            value->setToolTip("<qt>" + field.text.toHtmlEscaped() + "</qt>");
            value->setData(Qt::UserRole, field.copy);
            value->setData(Qt::UserRole + 1, field.participant);
            table->setItem(i, 0, label);
            table->setItem(i, 1, value);
        }
        box->addWidget(table);
        auto actions = new QToolBar;
        actions->setToolButtonStyle(Qt::ToolButtonTextBesideIcon);
        box->addWidget(actions);
        auto copy = actions->addAction(QIcon::fromTheme("edit-copy"), tr("Copy"));
        copy->setObjectName("mailDetailsCopy");
        auto identity = actions->addAction(tr("Copy name and email"));
        identity->setObjectName("mailDetailsCopyIdentity");
        auto compose = actions->addAction(QIcon::fromTheme("mail-message-new"), tr("Compose to…"));
        compose->setObjectName("mailDetailsCompose");
        auto headers = actions->addAction(QIcon::fromTheme("document-properties"), tr("View headers"));
        headers->setObjectName("mailDetailsHeaders");
        headers->setVisible(headerId.toInteger(-1) > 0 && bool(onHeaders));
        auto participant = [table]() -> QTableWidgetItem * {
            const auto selection = table->selectionModel()->selectedRows();
            if (selection.size() != 1) return nullptr;
            auto item = table->item(selection.first().row(), 1);
            return item && item->data(Qt::UserRole + 1).toBool() ? item : nullptr;
        };
        connect(table, &QTableWidget::itemSelectionChanged, this, [=] {
            const auto selected = participant();
            copy->setEnabled(!table->selectedItems().isEmpty());
            copy->setText(selected ? tr("Copy email") : tr("Copy"));
            identity->setVisible(selected && selected->text() != selected->data(Qt::UserRole).toString());
            compose->setVisible(selected && bool(onCompose));
        });
        auto shortcut = new QShortcut(QKeySequence::Copy, table);
        shortcut->setContext(Qt::WidgetShortcut);
        connect(shortcut, &QShortcut::activated, copy, &QAction::trigger);
        connect(copy, &QAction::triggered, this, [table] {
            QStringList values;
            for (auto item : table->selectedItems())
                if (item->column() == 1) values << item->data(Qt::UserRole).toString();
            if (!values.isEmpty()) QApplication::clipboard()->setText(values.join('\n'));
        });
        connect(identity, &QAction::triggered, this, [participant] {
            if (const auto selected = participant()) QApplication::clipboard()->setText(selected->text());
        });
        connect(compose, &QAction::triggered, this, [=] {
            if (const auto selected = participant(); selected && table->isVisible() && isEnabled() && onCompose) {
                const auto address = selected->data(Qt::UserRole).toString();
                closePanel();
                onCompose(address);
            }
        });
        connect(headers, &QAction::triggered, this, [=] {
            if (table->isVisible() && isEnabled() && onHeaders) {
                closePanel();
                onHeaders(headerId);
            }
        });
        table->selectRow(0);
        table->setFocus();
    }
    void resizeEvent(QResizeEvent *event) override {
        QToolButton::resizeEvent(event);
        updateTitle();
    }

    bool eventFilter(QObject *watched, QEvent *event) override {
        // Child hide delivery is platform-dependent during minimization;
        // observe the actual top-level state transition instead.
        if (watchedWindow && watched == watchedWindow.data() && event->type() == QEvent::WindowStateChange) {
            const bool minimized = watchedWindow->isMinimized();
            if (minimized && !watchedMinimized) retireView();
            watchedMinimized = minimized;
        }
        return QToolButton::eventFilter(watched, event);
    }

public:
    std::function<void(QString)> onCompose;
    std::function<void(QJsonValue)> onHeaders;

    bool hasPanel() const { return panel; }
    void closePanel() {
        if (!panel) return;
        panel->hide();
        panel->deleteLater();
        panel = nullptr;
        setArrowType(Qt::DownArrow);
    }
    QVBoxLayout *openPanel(const QString &name) {
        closePanel();
        panel = new QWidget;
        panel->setObjectName(name);
        panel->setMaximumHeight(fontMetrics().height() * 13);
        panel->setSizePolicy(QSizePolicy::Ignored, QSizePolicy::Preferred);
        auto layout = new QVBoxLayout(panel);
        layout->setContentsMargins(6, 2, 6, 2);
        readerLayout.insertWidget(1, panel);
        setArrowType(Qt::UpArrow);
        return layout;
    }
    void showText(const QString &text, bool link = false) {
        auto layout = openPanel(link ? "messageLink" : "messageHeaders");
        auto content = new QPlainTextEdit;
        content->setReadOnly(true);
        content->setUndoRedoEnabled(false);
        content->setAccessibleName(link ? tr("Web address") : tr("Message headers"));
        if (link) content->setMaximumHeight(fontMetrics().lineSpacing() * 5);
        content->setFont(QFontDatabase::systemFont(QFontDatabase::FixedFont));
        content->setWordWrapMode(QTextOption::WrapAtWordBoundaryOrAnywhere);
        content->setPlainText(text);
        layout->addWidget(content, 1);
        auto actions = new QDialogButtonBox(QDialogButtonBox::Close);
        auto copy = actions->addButton(link ? tr("Copy link") : tr("Copy all"), QDialogButtonBox::ActionRole);
        connect(copy, &QPushButton::clicked, content, [this, content, link] {
            QApplication::clipboard()->setText(content->toPlainText());
            if (link) closePanel();
        });
        connect(actions, &QDialogButtonBox::rejected, this, &MessageDetails::closePanel);
        layout->addWidget(actions);
        content->setFocus();
    }
    void retireView() { closePanel(); ++viewGeneration; }
    quint64 viewEpoch() const { return viewGeneration; }

    void watchReaderWindow(QWidget *window) {
        if (watchedWindow.data() == window) return;
        if (watchedWindow) watchedWindow->removeEventFilter(this);
        watchedWindow = window;
        watchedMinimized = window && window->isMinimized();
        if (window) window->installEventFilter(this);
    }

    explicit MessageDetails(QVBoxLayout &layout) : readerLayout(layout) {
        dateLabel->setObjectName("readerDate");
        dateLabel->setAttribute(Qt::WA_TransparentForMouseEvents);
        dateLabel->setAlignment(Qt::AlignRight | Qt::AlignVCenter);
        setAutoRaise(true);
        setToolButtonStyle(Qt::ToolButtonTextBesideIcon);
        setArrowType(Qt::DownArrow);
        setSizePolicy(QSizePolicy::Ignored, QSizePolicy::Fixed);
        setFocusPolicy(Qt::StrongFocus);
        setToolTip(tr("Message details"));
        connect(this, &QToolButton::clicked, this, &MessageDetails::details);
        hide();
    }

    void bind(const QJsonObject &state, const QString &account) {
        closePanel();
        fields.clear();
        headerId = state.value("original").toObject().value("id");
        const auto row = state.value("rows").toArray().at(state.value("selected").toInt(-1)).toObject();
        if (row.isEmpty()) return hide();
        const auto headers = state.value("headers").toObject();
        auto add = [&](QString role, QString text, QString copy = {}, bool participant = false) {
            if (!text.isEmpty()) fields.append(Field{role, text, copy.isEmpty() ? text : copy, participant});
        };
        QStringList toNames, ccNames;
        auto people = [&](QString key, QString role) {
            for (auto item : headers.value(key).toArray()) {
                const auto person = item.toObject();
                const auto name = person.value("name").toString().simplified();
                const auto address = person.value("address").toString().trimmed();
                if (address.isEmpty()) continue;
                add(role, name.isEmpty() || name == address ? address : name + " <" + address + ">", address, true);
                const auto display = address.compare(account, Qt::CaseInsensitive) == 0
                    ? tr("me") : name.isEmpty() ? address : name;
                if (key == "to") toNames << display;
                else if (key == "cc") ccNames << display;
            }
        };
        people("from", tr("From"));
        if (fields.isEmpty()) {
            const auto address = row.value("address").toString().trimmed();
            const auto sender = row.value("sender").toString().simplified();
            if (!address.isEmpty()) add(tr("From"),
                sender.isEmpty() || sender == address ? address : sender + " <" + address + ">", address, true);
            else add(tr("From"), sender);
        }
        people("to", tr("To"));
        people("cc", tr("Cc"));
        people("bcc", tr("Bcc"));
        people("replyTo", tr("Reply-To"));
        add(tr("Subject"), row.value("subject").toString());
        QString date;
        if (row.value("date").isDouble()) {
            const auto stamp = QDateTime::fromMSecsSinceEpoch(row.value("date").toInteger());
            const auto today = QDate::currentDate();
            date = stamp.date() == today ? MailDetails::shortTime(stamp.time(), QLocale())
                : MailListPresentation::dateTime(stamp, MailListPresentation::DateMode::Contextual, QLocale(), today);
            add(tr("Date"), QLocale().toString(stamp, QLocale::LongFormat));
        }
        add(tr("Folder"), state.value("folders").toArray().at(state.value("folder").toInt(-1)).toObject().value("name").toString());
        add(tr("Account"), account);
        QStringList summaries;
        if (!toNames.isEmpty()) summaries << tr("To %1").arg(toNames.join(", "));
        if (!ccNames.isEmpty()) summaries << tr("Cc %1").arg(ccNames.join(", "));
        recipients = summaries.isEmpty() ? tr("Details") : summaries.join(" · ");
        dateLabel->setText(date);
        setAccessibleName(toolTip() + ", " + recipients + " " + date);
        updateTitle();
        setVisible(!fields.isEmpty());
    }
};
