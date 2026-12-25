// Synthetic native composer forwarding fixture. No network or submission.
#include "composer.hpp"
#include "details.hpp"
#include <cstdio>
int main(int argc,char **argv){
    QApplication app(argc,argv);
    const QByteArray raw("From: fixture@example.invalid\r\nSubject: Original\r\n\r\nbody\r\n");
    const QJsonObject metadata{{"name","message.eml"},{"type","message/rfc822"},{"kind","rfc822"},{"size",raw.size()}};
    const QJsonObject result{{"id",7},{"data",QString::fromLatin1(raw.toBase64())},
        {"editor",QJsonObject{{"subject","Fwd: Original"},{"body",""},{"forwarded",metadata},{"to","unexpected@example.invalid"}}}};
    const auto fields=MailDetails::forwardedEditor(result,QJsonValue(7));
    if(!fields || fields->contains("to") || MailDetails::forwardedEditor(result,QJsonValue(8))) return 1;
    QWidget parent;
    parent.show();
    Composer editor(&parent);
    const QJsonObject owner{{"host","fixture.invalid"},{"user","one@example.invalid"}};
    if(!editor.edit(*fields,owner,{}))return 2;
    const auto message=editor.message();
    const auto attachment=message.value("attachments").toArray().at(0).toObject();
    if(attachment.value("kind")!="rfc822" || attachment.value("type")!="message/rfc822" ||
        attachment.value("size").toInteger()!=raw.size() ||
        QByteArray::fromBase64(attachment.value("data").toString().toLatin1())!=raw ||
        !message.value("to").toString().isEmpty()) return 3;
    editor.accept();
    auto wrong=result;
    auto wrongEditor=wrong.value("editor").toObject();
    auto wrongPart=metadata;
    wrongPart["kind"]="generic";
    wrongEditor["forwarded"]=wrongPart;wrong["editor"]=wrongEditor;
    if(MailDetails::forwardedEditor(wrong,QJsonValue(7)))return 4;
    wrong=result;wrong["data"]="abc";
    if(MailDetails::forwardedEditor(wrong,QJsonValue(7)))return 5;
    auto page=QJsonObject{{"original",QJsonObject{{"id",7}}}};
    const MailDetails::HeaderReceipt receipt{QJsonValue(7),page,1,2};
    if(!MailDetails::admitsHeaders(receipt,page,1,2,true) ||
        MailDetails::admitsHeaders(receipt,page,1,3,true) ||
        MailDetails::admitsHeaders(receipt,page,1,2,false))return 6;
    std::puts("FORWARD_RFC822_COMPOSER PASS");
    return 0;
}
