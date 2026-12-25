#pragma once
#include "mail_selection.hpp"
#include <optional>
#include <utility>

namespace MailPreview {
// Core emits one NDJSON reply per command, in FIFO order. A separate
// {"warning":...} event can follow it. Warm is the only command admitted
// while foreground controls remain enabled; remember its outstanding reply
// before any user-initiated command can overwrite the foreground operation.
enum class ReplyKind { Foreground, Warning, Ignore, Enrich };
struct Reply {
    ReplyKind kind;
    QString operation;
};

class Warm {
    std::optional<quint64> epoch;
    bool accepting = false;
public:
    bool begin(const QJsonObject &page, bool busy, quint64 mailboxEpoch) {
        if (!accepting || epoch || busy || !page.value("previews").toBool() ||
            !page.value("rows").isArray() || !page.value("selected").isNull()) return false;
        epoch = mailboxEpoch;
        return true;
    }

    void cancelWrite() { epoch.reset(); }
    void start() { epoch.reset(); accepting = true; }
    void stop() { epoch.reset(); accepting = false; }

    Reply receive(const QJsonObject &incoming, const QJsonObject &page,
                  const QString &foregroundOperation, bool busy, quint64 mailboxEpoch) {
        if (!accepting) return {ReplyKind::Ignore, {}};
        if (incoming.contains("warning")) return {ReplyKind::Warning, {}};
        if (!epoch) {
            // Never adopt an unowned passive response.
            if (incoming.value("warmed").toBool()) return {ReplyKind::Ignore, {}};
            return {ReplyKind::Foreground, foregroundOperation};
        }
        const auto origin = std::exchange(epoch, std::nullopt);
        // Consume exactly the next non-warning reply, even on error. The
        // following foreground reply still owns its operation, receipts and busy.
        // Passive enrichment can only update the same unselected mailbox.
        if (busy || *origin != mailboxEpoch || !incoming.value("warmed").toBool() ||
            !incoming.value("rows").isArray() || !incoming.value("selected").isNull() ||
            !page.value("selected").isNull() || !MailSelection::sameScope(page, incoming))
            return {ReplyKind::Ignore, {}};
        return {ReplyKind::Enrich, QStringLiteral("warm")};
    }
};
}
