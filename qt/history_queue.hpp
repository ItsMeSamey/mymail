#pragma once
#include <QJsonObject>
#include <QQueue>
#include <QTimer>
#include <utility>

// A single passive page may use the core at a time. Foreground operations
// and pending moves wake the queue on completion instead of polling it.
class MailHistoryQueue {
    QQueue<QJsonObject> waiting;
    QJsonObject current;
    bool paused = true;

    void schedule() {
        if (paused || !current.isEmpty() || waiting.isEmpty()) delay.stop();
        else if (!delay.isActive()) delay.start(60);
    }

public:
    QTimer delay;
    MailHistoryQueue() { delay.setSingleShot(true); }

    void setPaused(bool value) {
        paused = value;
        schedule();
    }

    void request(const QJsonObject &owner, int page) {
        if (owner.isEmpty() || page < 1) return;
        for (auto &job : waiting) {
            if (job.value("id") != owner) continue;
            // A new first-page refresh takes precedence over old pagination.
            if (page < job.value("page").toInt()) job["page"] = page;
            return;
        }
        waiting.enqueue({{"action","backfill"},{"id",owner},{"page",page}});
        schedule();
    }

    QJsonObject take() {
        if (paused || !current.isEmpty() || waiting.isEmpty()) return {};
        delay.stop();
        current = waiting.dequeue();
        return current;
    }

    QJsonObject complete(int next) {
        auto finished = std::exchange(current, QJsonObject{});
        request(finished.value("id").toObject(), next);
        schedule();
        return finished;
    }

    void clear() {
        delay.stop();
        waiting.clear();
        current = {};
        paused = true;
    }
};
