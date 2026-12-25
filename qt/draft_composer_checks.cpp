// Focused synthetic native composer fixture, no mail account or service.
#include "composer.hpp"
#include <cstdio>

int main(int argc, char **argv) {
    QApplication app(argc, argv);
    QWidget parent;
    parent.show();
    Composer editor(&parent);
    const QJsonObject owner{{"host","fixture.invalid"},{"user","one@example.invalid"}};
    const QJsonObject receipt{{"id","draft-fixture"},{"revision",3},{"uncertain",true}};
    const QJsonObject part{{"name","note.txt"},{"type","text/plain"},{"size",3},{"data","YWJj"}};
    const QJsonObject fields{{"to","friend@example.invalid"},{"subject","Draft"},
        {"body","one\n\ntwo"},{"receipt",true},{"uncertain",true},{"attachments",QJsonArray{part}}};
    if (!editor.edit(fields,owner,receipt) || editor.draftOwner()!=owner ||
        editor.draftReceipt()!=receipt || !editor.deliveryUncertain()) return 1;
    const auto result=editor.message();
    const auto restored=result.value("attachments").toArray().at(0).toObject();
    if (result.value("body")!=fields.value("body") || !result.value("receipt").toBool() ||
        restored.value("name")!=part.value("name") || restored.value("type")!=part.value("type") ||
        restored.value("size")!=part.value("size") || restored.value("data")!=part.value("data")) return 2;
    int saved=0;
    editor.saveLocal=[&]{++saved;};
    for (auto *button:editor.buttons.buttons())
        if (button->text()=="Save local draft") button->click();
    if (saved!=1 || editor.draftCreateToken().size()!=64) return 3;
    editor.setDraftReceipt(QJsonObject{{"id","draft-fixture"},{"revision",4},{"uncertain",true}});
    if (editor.draftReceipt().value("revision").toInteger()!=4 || !editor.deliveryUncertain()) return 4;
    editor.accept();
    if (!editor.draftOwner().isEmpty() || !editor.draftReceipt().isEmpty() ||
        !editor.draftCreateToken().isEmpty() || editor.deliveryUncertain()) return 5;
    auto bad=fields;
    auto wrong=part; wrong["size"]=4;
    bad["attachments"]=QJsonArray{wrong};
    if (editor.edit(bad,owner,receipt)) return 6;
    if (!editor.edit(QJsonObject{{"body","new"}},owner,{}) || editor.draftSaveUnconfirmed()) return 7;
    editor.markDraftSaveUncertain();
    if (!editor.draftSaveUnconfirmed()) return 8;
    editor.setDraftReceipt(QJsonObject{{"id","recovered"},{"revision",1},{"uncertain",false}});
    if (editor.draftSaveUnconfirmed()) return 9;
    editor.accept();
    if (!editor.draftCreateToken().isEmpty()) return 10;
    auto *list=editor.findChild<QListWidget *>("mailComposerAttachments");
    auto *remove=editor.findChild<QToolButton *>("mailComposerRemoveAttachment");
    if (!list || !remove || !editor.edit(fields,owner,receipt)) return 11;
    auto events=[] { QCoreApplication::processEvents(QEventLoop::AllEvents, 10); };
    events();
    const int one=list->height();
    if (list->isHidden() || one != list->sizeHintForRow(0) + 2*list->frameWidth()) return 12;
    editor.accept();
    auto many=fields;
    QJsonArray four;
    for (int i=0;i<4;++i) {
        auto entry=part; entry["name"]=QStringLiteral("note%1.txt").arg(i);
        four.append(entry);
    }
    many["attachments"]=four;
    if (!editor.edit(many,owner,receipt)) return 13;
    events();
    const int capped=list->height();
    if (list->count()!=4 || capped<=one ||
        capped != list->sizeHintForRow(0)+list->sizeHintForRow(1)+list->sizeHintForRow(2)+2*list->frameWidth()) return 14;
    list->setCurrentRow(3); remove->click(); events();
    if (list->count()!=3 || list->height()!=capped) return 15;
    list->setCurrentRow(2); remove->click(); events();
    if (list->count()!=2 || list->height()>=capped || list->height()<=one) return 16;
    list->setCurrentRow(1); remove->click(); events();
    if (list->count()!=1 || list->height()!=one) return 17;
    list->setCurrentRow(0); remove->click(); events();
    if (list->count()!=0 || !list->isHidden() || !remove->isHidden() ||
        !editor.message().value("attachments").toArray().isEmpty()) return 18;
    editor.accept();
    std::puts("DESKTOP_COMPOSER_ATTACHMENT_ROWS PASS");
    std::puts("LOCAL_DRAFT_COMPOSER PASS");
    return 0;
}
