// Focused native reader ownership test. A fake modal dialog, no physical
// printer, spooler, real account, network or mail.
#include <smallthingz/bettermail/reader.hpp>
#include <cstdio>

static bool waitReady(MessageReader &reader) {
    QElapsedTimer timer;
    timer.start();
    while (!reader.printReady() && timer.elapsed() < 5000) {
        QCoreApplication::processEvents(QEventLoop::AllEvents, 10);
        QThread::msleep(1);
    }
    return reader.printReady();
}

int main(int argc, char **argv) {
    qputenv("QT_QPA_PLATFORM", "offscreen");
    QApplication app(argc, argv);
    {
        MessageReader interactive;
        interactive.backgroundRendering = true;
        interactive.display({{"rich","<p>Obsolete</p>"}});
        interactive.display({{"body","Latest"}});
        if (interactive.printReady() || !waitReady(interactive) ||
            interactive.toPlainText() != "Latest") return 30;
        interactive.display({{"rich","<p>Also obsolete</p>"}});
        interactive.display({});
        if (!interactive.document()->isEmpty()) return 31;
    }
    MessageReader reader;
    reader.resize(500,320);
    int readinessUpdates=0;
    reader.onPrintReadinessChanged=[&]{++readinessUpdates;};
    if (reader.capturePrint()) return 1;
    const QJsonObject page{{"rich","<p>First sentence.</p><p>Second sentence.</p>"}};
    reader.display(page);
    auto full=reader.capturePrint();
    if (!full || full->hasSelection() || !reader.admitsPrint(*full) || readinessUpdates!=1) return 2;

    auto cursor=reader.textCursor();
    cursor.movePosition(QTextCursor::Start);
    cursor.movePosition(QTextCursor::NextCharacter,QTextCursor::KeepAnchor,5);
    reader.setTextCursor(cursor);
    auto selection=reader.capturePrint();
    if (!selection || !selection->hasSelection() || !reader.admitsPrint(*selection) ||
        reader.admitsPrint(*full)) return 3;
    // Same document but a changed selection cannot adopt a prior admission.
    cursor.movePosition(QTextCursor::NextCharacter,QTextCursor::KeepAnchor,1);
    reader.setTextCursor(cursor);
    if (reader.admitsPrint(*selection)) return 4;
    selection=reader.capturePrint();
    if (!selection || !reader.admitsPrint(*selection)) return 5;

    // Same message JSON; image/layout replacement is independent of it.
    // A nested accepted dialog must see stale generation even before the
    // queued new document is installed. No actual printer is created.
    QDialog fake;
    bool pendingRejected=false;
    const QString enriched=QStringLiteral("<p>First sentence.</p>")+
        QString(10000,QLatin1Char('x'))+QStringLiteral("<p>Second sentence.</p>");
    QTimer::singleShot(0,&fake,[&]{
        reader.showImages(enriched); // >8192 invokes the actual async parser
        pendingRejected=!reader.printReady() && !reader.capturePrint() &&
            !reader.admitsPrint(*selection);
        fake.accept();
    });
    if (fake.exec()!=QDialog::Accepted || !pendingRejected || reader.admitsPrint(*selection)) return 6;
    if (!waitReady(reader) || reader.admitsPrint(*selection) || readinessUpdates!=3 ||
        !reader.toPlainText().contains("Second sentence.")) return 7;
    auto newDocument=reader.capturePrint();
    if (!newDocument || !reader.admitsPrint(*newDocument) ||
        newDocument->generation==selection->generation ||
        newDocument->document.data()==selection->document.data()) return 8;
    std::puts("DESKTOP_PRINT_DOCUMENT_GENERATION PASS");
    // A normal full-document admission and a fresh selected-text admission
    // remain usable, including no modal-induced document replacement.
    cursor=reader.textCursor();
    cursor.clearSelection();
    reader.setTextCursor(cursor);
    full=reader.capturePrint();
    if (!full || full->hasSelection()) return 9;
    QDialog accepted;
    QTimer::singleShot(0,&accepted,&QDialog::accept);
    if (accepted.exec()!=QDialog::Accepted || !reader.admitsPrint(*full)) return 10;
    cursor.movePosition(QTextCursor::Start);
    cursor.movePosition(QTextCursor::NextCharacter,QTextCursor::KeepAnchor,3);
    reader.setTextCursor(cursor);
    selection=reader.capturePrint();
    if (!selection || !selection->hasSelection() || !reader.admitsPrint(*selection)) return 11;
    std::puts("DESKTOP_PRINT_FULL_OR_SELECTION_ADMISSION PASS");
    reader.onPrintReadinessChanged={};
    return 0;
}
