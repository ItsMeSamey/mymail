#pragma once
#include <QDir>
#include <QFileInfo>
#include <QJsonObject>
#include <QString>

// One immutable startup configuration per actual core process. Later cache
// requests must not recompute it after a previously missing data directory
// has been created; omission retains the core's configured location.
class DraftStorageStartup final {
    QJsonObject pending;
public:
    void newCore(const QString &data, const QString &generic, const QString &home) {
        pending = {};
        // Only an existing accessible platform data anchor, never an
        // arbitrary filesystem ancestor. Canonicalize the trusted anchor
        // while retaining the intended relative application-data path.
        for (const auto &candidate : {generic, home}) {
            if (data.isEmpty() || candidate.isEmpty()) continue;
            const QFileInfo info(candidate);
            if (!info.isDir() || !info.isReadable()) continue;
            const auto relative = QDir(candidate).relativeFilePath(data);
            if (QDir::isAbsolutePath(relative) || relative == ".." || relative.startsWith("../")) continue;
            const auto anchor = info.canonicalFilePath();
            if (anchor.isEmpty()) continue;
            pending["dataAnchor"] = anchor;
            pending["dataPath"] = QDir::cleanPath(QDir(anchor).absoluteFilePath(relative));
            break;
        }
    }
    void applyFirstCache(QJsonObject &request) {
        for (auto it = pending.constBegin(); it != pending.constEnd(); ++it)
            request.insert(it.key(), it.value());
        pending = {};
    }
};
