// Focused source-only synthetic QtCore fixture; not a production build target.
#include "draft_storage.hpp"
#include <QCoreApplication>
#include <QTemporaryDir>
#include <cstdio>

int main(int argc, char **argv) {
    QCoreApplication app(argc, argv);
    QTemporaryDir temp;
    if (!temp.isValid()) return 1;
    QDir root(temp.path());
    const auto home = root.filePath("home");
    const auto generic = QDir(home).filePath("missing/share");
    const auto data = QDir(generic).filePath("bettermail");
    if (!root.mkpath(home)) return 2;
    DraftStorageStartup startup;
    startup.newCore(data, generic, home);
    QJsonObject first{{"action","cache"}};
    startup.applyFirstCache(first);
    if (first.value("dataAnchor").toString() != QFileInfo(home).canonicalFilePath() ||
        first.value("dataPath").toString() != QDir::cleanPath(data)) return 3;
    // First draft makes GenericDataLocation exist. Same core must omit
    // configuration, not reinterpret this as a newly preferred anchor.
    if (!root.mkpath(data)) return 4;
    QJsonObject next{{"action","cache"}};
    startup.applyFirstCache(next);
    if (next.contains("dataAnchor") || next.contains("dataPath")) return 5;
    startup.newCore(data, generic, home);
    QJsonObject restarted{{"action","cache"}};
    startup.applyFirstCache(restarted);
    if (restarted.value("dataAnchor").toString() != QFileInfo(generic).canonicalFilePath()) return 6;
    // No eligible anchor at startup remains unavailable for that core.
    const auto absent = root.filePath("outside");
    startup.newCore(QDir(absent).filePath("app"), absent, home);
    QJsonObject missing{{"action","cache"}};
    startup.applyFirstCache(missing);
    if (missing.contains("dataAnchor") || !root.mkpath(absent)) return 7;
    QJsonObject stillMissing{{"action","cache"}};
    startup.applyFirstCache(stillMissing);
    if (stillMissing.contains("dataAnchor") || stillMissing.contains("dataPath")) return 8;
    std::puts("DRAFT_STARTUP_ANCHOR PASS");
    return 0;
}
