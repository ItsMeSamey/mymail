#pragma once
#include <QtWidgets>
#include <smallthingz/bettermail/list_presentation.hpp>
#include <optional>
#include <functional>

namespace MailDetails {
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

inline void showHeaders(QWidget *parent, const QString &text) {
    auto *dialog = new QDialog(parent);
    dialog->setObjectName("mailMessageHeadersDialog");
    dialog->setAttribute(Qt::WA_DeleteOnClose);
    dialog->setWindowTitle(QObject::tr("Message headers"));
    dialog->setWindowModality(Qt::WindowModal);
    auto *layout = new QVBoxLayout(dialog);
    auto *content = new QPlainTextEdit;
    content->setReadOnly(true);
    content->setUndoRedoEnabled(false);
    content->setAccessibleName(dialog->windowTitle());
    content->setFont(QFontDatabase::systemFont(QFontDatabase::FixedFont));
    content->setWordWrapMode(QTextOption::WrapAtWordBoundaryOrAnywhere);
    content->setPlainText(text); // Message header fields never become HTML or links.
    layout->addWidget(content, 1);
    auto *actions = new QDialogButtonBox(QDialogButtonBox::Close);
    auto *copy = actions->addButton(QObject::tr("Copy all"), QDialogButtonBox::ActionRole);
    copy->setIcon(QIcon::fromTheme("edit-copy"));
    QObject::connect(copy, &QPushButton::clicked, content, [content] {
        QApplication::clipboard()->setText(content->toPlainText());
    });
    QObject::connect(actions, &QDialogButtonBox::rejected, dialog, &QDialog::reject);
    layout->addWidget(actions);
    const auto unit = dialog->fontMetrics().height();
    dialog->resize(QSize(42 * unit, 24 * unit).boundedTo(dialog->screen()->availableGeometry().size() * .85));
    dialog->open();
}
}

class MessageDetails final : public QToolButton {
    struct Field { QString role, text, copy; bool participant = false; };
    QList<Field> fields;
    QString recipients, date;
    QJsonValue headerId;
    quint64 generation = 0, viewGeneration = 0;
    QPointer<QWidget> watchedWindow;
    bool watchedMinimized = false;

    void updateTitle() {
        const auto metrics = fontMetrics();
        const int available = qMax(0, width() - 3 * metrics.height());
        const int space = available - metrics.horizontalAdvance(date + "    ");
        auto label = space > 4 * metrics.averageCharWidth()
            ? metrics.elidedText(recipients, Qt::ElideRight, space) + "    " + date
            : metrics.elidedText(recipients, Qt::ElideRight, available);
        setText(label.trimmed().replace('&', "&&"));
    }
    void details() {
        const auto origin = generation;
        const auto original = headerId;
        QString composeAddress;
        bool requestHeaders = false;
        QDialog dialog(this);
        dialog.setObjectName("mailMessageDetailsDialog");
        dialog.setWindowTitle(tr("Message details"));
        QVBoxLayout layout(&dialog);
        QTableWidget table(fields.size(), 2);
        table.setAccessibleName(dialog.windowTitle());
        table.setEditTriggers(QAbstractItemView::NoEditTriggers);
        table.setSelectionBehavior(QAbstractItemView::SelectRows);
        table.setShowGrid(false);
        table.setFrameShape(QFrame::NoFrame);
        table.horizontalHeader()->hide();
        table.verticalHeader()->hide();
        table.horizontalHeader()->setSectionResizeMode(0, QHeaderView::ResizeToContents);
        table.horizontalHeader()->setStretchLastSection(true);
        table.setTextElideMode(Qt::ElideMiddle);
        for (int i = 0; i < fields.size(); ++i) {
            const auto &field = fields.at(i);
            auto label = new QTableWidgetItem(field.role);
            label->setForeground(palette().brush(QPalette::PlaceholderText));
            auto value = new QTableWidgetItem(field.text);
            value->setToolTip("<qt>" + field.text.toHtmlEscaped() + "</qt>");
            value->setData(Qt::UserRole, field.copy);
            value->setData(Qt::UserRole + 1, field.participant);
            table.setItem(i, 0, label);
            table.setItem(i, 1, value);
        }
        layout.addWidget(&table);
        QDialogButtonBox actions(QDialogButtonBox::Close);
        auto copy = actions.addButton(tr("Copy"), QDialogButtonBox::ActionRole);
        copy->setObjectName("mailDetailsCopy");
        copy->setIcon(QIcon::fromTheme("edit-copy"));
        copy->setShortcut(QKeySequence::Copy);
        auto participantActions = actions.addButton(tr("Participant…"), QDialogButtonBox::ActionRole);
        participantActions->setObjectName("mailDetailsParticipant");
        auto *menu = new QMenu(participantActions);
        auto identity = menu->addAction(QIcon::fromTheme("edit-copy"), tr("Copy name and email"));
        identity->setObjectName("mailDetailsCopyIdentity");
        auto compose = menu->addAction(QIcon::fromTheme("mail-message-new"), tr("Compose to…"));
        compose->setObjectName("mailDetailsCompose");
        participantActions->setMenu(menu);
        auto headers = actions.addButton(tr("View headers"), QDialogButtonBox::ActionRole);
        headers->setObjectName("mailDetailsHeaders");
        headers->setIcon(QIcon::fromTheme("document-properties"));
        headers->setVisible(original.isDouble() && original.toInteger(-1) > 0 && bool(onHeaders));
        auto participant = [&]() -> QTableWidgetItem * {
            const auto selection = table.selectionModel()->selectedRows();
            if (selection.size() != 1) return nullptr;
            auto item = table.item(selection.first().row(), 1);
            return item && item->data(Qt::UserRole + 1).toBool() ? item : nullptr;
        };
        auto updateActions = [&] {
            const auto selected = participant();
            copy->setEnabled(!table.selectedItems().isEmpty());
            copy->setText(selected ? tr("Copy email") : tr("Copy"));
            identity->setEnabled(selected && selected->text() != selected->data(Qt::UserRole).toString());
            compose->setEnabled(selected && bool(onCompose));
            participantActions->setEnabled(identity->isEnabled() || compose->isEnabled());
        };
        connect(&table, &QTableWidget::itemSelectionChanged, &dialog, updateActions);
        connect(copy, &QPushButton::clicked, &dialog, [&] {
            QStringList values;
            for (auto item : table.selectedItems())
                if (item->column() == 1) values << item->data(Qt::UserRole).toString();
            if (!values.isEmpty()) QApplication::clipboard()->setText(values.join('\n'));
        });
        connect(identity, &QAction::triggered, &dialog, [&] {
            if (const auto selected = participant()) QApplication::clipboard()->setText(selected->text());
        });
        connect(compose, &QAction::triggered, &dialog, [&] {
            if (const auto selected = participant(); selected && generation == origin && isEnabled()) {
                composeAddress = selected->data(Qt::UserRole).toString();
                dialog.accept();
            }
        });
        connect(headers, &QPushButton::clicked, &dialog, [&] {
            if (generation == origin && isEnabled() && original == headerId) {
                requestHeaders = true;
                dialog.accept();
            }
        });
        connect(&actions, &QDialogButtonBox::rejected, &dialog, &QDialog::reject);
        layout.addWidget(&actions);
        table.selectRow(0);
        updateActions();
        const auto size = screen()->availableGeometry().size() * .85;
        dialog.resize(QSize(34 * fontMetrics().height(),
            (qMin(table.rowCount(), 11) + 1) * table.verticalHeader()->defaultSectionSize() +
            actions.sizeHint().height() + 30).boundedTo(size));
        if (dialog.exec() != QDialog::Accepted || generation != origin || !isEnabled()) return;
        if (requestHeaders && original == headerId && onHeaders) onHeaders(original);
        else if (!composeAddress.isEmpty() && onCompose) onCompose(composeAddress);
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

    // A detail popup from a hidden/retired reader must not resume an action
    // when the same message later becomes visible again.
    void retireView() { ++generation; ++viewGeneration; }
    quint64 viewEpoch() const { return viewGeneration; }

    void watchReaderWindow(QWidget *window) {
        if (watchedWindow.data() == window) return;
        if (watchedWindow) watchedWindow->removeEventFilter(this);
        watchedWindow = window;
        watchedMinimized = window && window->isMinimized();
        if (window) window->installEventFilter(this);
    }

    MessageDetails() {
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
        ++generation;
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
        date.clear();
        if (row.value("date").isDouble()) {
            const auto stamp = QDateTime::fromMSecsSinceEpoch(row.value("date").toInteger());
            date = MailListPresentation::dateTime(stamp, MailListPresentation::DateMode::Contextual, QLocale(), QDate::currentDate());
            add(tr("Date"), QLocale().toString(stamp, QLocale::LongFormat));
        }
        add(tr("Folder"), state.value("folders").toArray().at(state.value("folder").toInt(-1)).toObject().value("name").toString());
        add(tr("Account"), account);
        QStringList summaries;
        if (!toNames.isEmpty()) summaries << tr("To %1").arg(toNames.join(", "));
        if (!ccNames.isEmpty()) summaries << tr("Cc %1").arg(ccNames.join(", "));
        recipients = summaries.isEmpty() ? tr("Details") : summaries.join(" · ");
        setAccessibleName(toolTip() + ", " + recipients + " " + date);
        updateTitle();
        setVisible(!fields.isEmpty());
    }
};
