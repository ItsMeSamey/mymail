#pragma once
#include <QtWidgets>

class MessageDetails final : public QToolButton {
    struct Field { QString role, text, copy; };
    QList<Field> fields;
    QString recipients, date;

    void updateTitle() {
        const auto metrics = fontMetrics();
        const int available = qMax(0, width() - 3 * metrics.height());
        const int space = available - metrics.horizontalAdvance(date + "    ");
        auto label = space > 4 * metrics.averageCharWidth()
            ? metrics.elidedText(recipients, Qt::ElideRight, space) + "    " + date
            : metrics.elidedText(date, Qt::ElideRight, available);
        setText(label.trimmed().replace('&', "&&"));
    }
    void details() {
        QDialog dialog(this);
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
            table.setItem(i, 0, label);
            table.setItem(i, 1, value);
        }
        layout.addWidget(&table);
        QDialogButtonBox actions(QDialogButtonBox::Close);
        auto copy = actions.addButton(tr("Copy"), QDialogButtonBox::ActionRole);
        copy->setIcon(QIcon::fromTheme("edit-copy"));
        copy->setShortcut(QKeySequence::Copy);
        connect(copy, &QPushButton::clicked, &dialog, [&] {
            QStringList values;
            for (auto item : table.selectedItems())
                if (item->column() == 1) values << item->data(Qt::UserRole).toString();
            if (!values.isEmpty()) QApplication::clipboard()->setText(values.join('\n'));
        });
        connect(&actions, &QDialogButtonBox::rejected, &dialog, &QDialog::reject);
        layout.addWidget(&actions);
        table.selectRow(0);
        const auto size = screen()->availableGeometry().size() * .85;
        dialog.resize(QSize(34 * fontMetrics().height(),
            (qMin(table.rowCount(), 11) + 1) * table.verticalHeader()->defaultSectionSize() +
            actions.sizeHint().height() + 30).boundedTo(size));
        dialog.exec();
    }
    void resizeEvent(QResizeEvent *event) override {
        QToolButton::resizeEvent(event);
        updateTitle();
    }

public:
    MessageDetails() {
        setAutoRaise(true);
        setToolButtonStyle(Qt::ToolButtonTextBesideIcon);
        setIcon(QIcon::fromTheme("go-down", style()->standardIcon(QStyle::SP_ArrowDown)));
        setSizePolicy(QSizePolicy::Ignored, QSizePolicy::Fixed);
        setFocusPolicy(Qt::StrongFocus);
        setToolTip(tr("Message details"));
        connect(this, &QToolButton::clicked, this, &MessageDetails::details);
        hide();
    }

    void bind(const QJsonObject &state, const QString &account) {
        fields.clear();
        const auto row = state.value("rows").toArray().at(state.value("selected").toInt(-1)).toObject();
        if (row.isEmpty()) return hide();
        const auto headers = state.value("headers").toObject();
        auto add = [&](QString role, QString text, QString copy = {}) {
            if (!text.isEmpty()) fields.append(Field{role, text, copy.isEmpty() ? text : copy});
        };
        QStringList names;
        auto people = [&](QString key, QString role) {
            for (auto item : headers.value(key).toArray()) {
                const auto person = item.toObject();
                const auto name = person.value("name").toString().simplified();
                const auto address = person.value("address").toString().trimmed();
                if (address.isEmpty()) continue;
                add(role, name.isEmpty() || name == address ? address : name + " <" + address + ">", address);
                if (key == "to" || key == "cc")
                    names << (address.compare(account, Qt::CaseInsensitive) == 0
                        ? tr("me") : name.isEmpty() ? address : name);
            }
        };
        people("from", tr("From"));
        if (fields.isEmpty()) add(tr("From"), row.value("address").toString(row.value("sender").toString()));
        people("to", tr("To"));
        people("cc", tr("Cc"));
        people("bcc", tr("Bcc"));
        people("replyTo", tr("Reply-To"));
        add(tr("Subject"), row.value("subject").toString());
        date.clear();
        if (row.value("date").isDouble()) {
            const auto stamp = QDateTime::fromMSecsSinceEpoch(row.value("date").toInteger());
            date = QLocale().toString(stamp, QLocale::ShortFormat);
            add(tr("Date"), QLocale().toString(stamp, QLocale::LongFormat));
        }
        add(tr("Folder"), state.value("folders").toArray().at(state.value("folder").toInt(-1)).toObject().value("name").toString());
        add(tr("Account"), account);
        recipients = names.isEmpty() ? toolTip() : tr("To %1").arg(names.join(", "));
        setAccessibleName(toolTip() + ", " + recipients + " " + date);
        updateTitle();
        setVisible(!fields.isEmpty());
    }
};
