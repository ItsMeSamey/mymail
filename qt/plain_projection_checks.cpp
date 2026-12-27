// Focused actual Qt reader projection fixture; synthetic source only.
#include "details.hpp"
#include <smallthingz/bettermail/reader.hpp>
#include <cstdio>
int main(int argc, char **argv) {
    QApplication app(argc, argv);
    QJsonObject page{{"original",QJsonObject{{"id",7}}},{"rich","<p>Rich <b>version</b></p>"}};
    const MailDetails::HeaderReceipt receipt{QJsonValue(7),page,1,2};
    const QString literal = "First paragraph\n\nSecond <b>literal</b>";
    QJsonObject result{{"id",7},{"body",literal}};
    const auto text=MailDetails::plainText(result,receipt.id);
    if (!text || *text!=literal || !MailDetails::admitsHeaders(receipt,page,1,2,true) ||
        MailDetails::admitsHeaders(receipt,page,1,3,true) ||
        MailDetails::admitsHeaders(receipt,page,1,2,false) ||
        MailDetails::plainText(result,QJsonValue(8))) return 1;
    MessageReader reader;
    reader.resize(500,320);
    reader.display(page);
    if (!reader.toPlainText().contains("Rich version")) return 2;
    reader.displayPlain(*text);
    if (reader.toPlainText()!=literal) return 3;
    QTextCursor cursor(reader.document());
    cursor.movePosition(QTextCursor::Start);
    cursor.movePosition(QTextCursor::NextCharacter,QTextCursor::KeepAnchor);
    if (cursor.charFormat().fontWeight() >= QFont::DemiBold) return 4;
    reader.displayPlain(QString{});
    if (!reader.toPlainText().isEmpty() || reader.emptyStateText()!="No plain text content") return 5;
    reader.display(page);
    if (!reader.toPlainText().contains("Rich version") || reader.toPlainText().contains("literal") ||
        reader.emptyStateText()!="Select a message") return 5;
    auto replaced=page;replaced["original"]=QJsonObject{{"id",8}};
    if (MailDetails::admitsHeaders(receipt,replaced,1,2,true)) return 6;
    std::puts("DESKTOP_PLAIN_PROJECTION PASS");
    return 0;
}
