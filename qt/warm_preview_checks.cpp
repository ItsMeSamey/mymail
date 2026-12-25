// Focused synthetic native test; no core process, account, network or mail.
#include "warm_preview.hpp"
#include <cstdio>

int main(int argc, char **argv) {
    qputenv("QT_QPA_PLATFORM", "offscreen");
    QApplication app(argc, argv);
    const QJsonArray rows{
        QJsonObject{{"id",0},{"key","one"},{"subject","Casey first"},{"preview",""}},
        QJsonObject{{"id",1},{"key","two"},{"subject","Casey second"},{"preview",""}},
        QJsonObject{{"id",2},{"key","three"},{"subject","Other"},{"preview",""}}};
    const QJsonObject page{
        {"owner",QJsonArray{"fixture.invalid","synthetic"}},
        {"folders",QJsonArray{QJsonObject{{"id",0},{"key","inbox"}}}},
        {"folder",0},{"rows",rows},{"selected",QJsonValue(QJsonValue::Null)},
        {"previews",true}};
    auto current = page;
    auto enriched = page;
    enriched.remove("previews");
    enriched["warmed"] = true;
    auto enrichedRows = rows;
    auto first = enrichedRows.at(0).toObject();
    first["preview"] = "New preview";
    enrichedRows.replace(0,first);
    enriched["rows"] = enrichedRows;

    MailPreview::Warm warm;
    warm.start();
    using MailPreview::ReplyKind;
    if (!warm.begin(current,false,7) || warm.begin(current,false,7)) return 1;
    current.remove("previews");
    // A real list/filter/selection, while the preceding connect operation
    // remains in the foreground command slot and the passive reply arrives.
    QListWidget list;
    list.setSelectionMode(QAbstractItemView::ExtendedSelection);
    QLineEdit filter;
    filter.setText("Casey");
    auto bind = [&](QListWidgetItem *item, const QJsonObject &row, bool changed) {
        if (!changed) return;
        item->setText(row.value("subject").toString()+" "+row.value("preview").toString());
        item->setData(Qt::UserRole,row.value("id").toInteger());
        item->setData(MailSelection::StableKeyRole,row.value("key").toString());
        item->setHidden(!item->text().contains(filter.text(),Qt::CaseInsensitive));
    };
    MailSelection::reconcileRows(list,{},rows,false,bind);
    auto *selectedFirst = list.item(0),*selectedSecond = list.item(1);
    selectedFirst->setSelected(true);
    selectedSecond->setSelected(true);
    const auto selected = MailSelection::keys(MailSelection::rows(list,current));
    if (selected != QJsonArray{"one","two"} || !list.item(2)->isHidden()) return 2;
    const auto warning = warm.receive(QJsonObject{{"warning","synthetic"}},current,"connect",false,7);
    if (warning.kind != ReplyKind::Warning) return 3;
    const auto preview = warm.receive(enriched,current,"connect",false,7);
    if (preview.kind != ReplyKind::Enrich || preview.operation != "warm" ||
        !MailSelection::canReuseRows(list,current,enriched)) return 4;
    MailSelection::reconcileRows(list,rows,enrichedRows,true,[&](QListWidgetItem *item,const QJsonObject &row,bool changed){
        bind(item,row,changed);
        if (!item->isHidden() && selected.contains(row.value("key"))) item->setSelected(true);
    });
    if (list.item(0)!=selectedFirst || list.item(1)!=selectedSecond || filter.text()!="Casey" ||
        !list.item(2)->isHidden() || !list.item(0)->text().contains("New preview") ||
        MailSelection::keys(MailSelection::rows(list,enriched))!=selected) return 5;
    std::puts("PASSIVE_PREVIEW_FILTER_SELECTION PASS");

    // FIFO, including the core's untagged error envelopes and out-of-band
    // read warnings: passive reply never consumes foreground ownership.
    const QJsonObject error{{"error","synthetic failure"}};
    const QJsonObject attachment{{"data","synthetic"}};
    if (!warm.begin(page,false,8)) return 6;
    if (warm.receive(QJsonObject{{"warning","queued read warning"}},page,"attachment",true,8).kind!=ReplyKind::Warning ||
        warm.receive(error,page,"attachment",true,8).kind!=ReplyKind::Ignore) return 7;
    auto actual = warm.receive(attachment,page,"attachment",true,8);
    if (actual.kind!=ReplyKind::Foreground || actual.operation!="attachment") return 8;
    if (!warm.begin(page,false,8) ||
        warm.receive(enriched,page,"draft-save",true,8).kind!=ReplyKind::Ignore) return 9;
    actual = warm.receive(error,page,"draft-save",true,8);
    if (actual.kind!=ReplyKind::Foreground || actual.operation!="draft-save") return 10;
    if (!warm.begin(page,false,8) ||
        warm.receive(error,page,"connect",false,8).kind!=ReplyKind::Ignore) return 11;
    if (warm.receive(enriched,page,"connect",false,8).kind!=ReplyKind::Ignore) return 12;
    std::puts("PASSIVE_PREVIEW_FIFO_OWNERSHIP PASS");

    // Mailbox epoch/scope and reader identity must stay intact. Stop/start
    // retires old process's expectation; the new cache reply is foreground.
    auto readerPage=page;
    readerPage["selected"]=0;
    readerPage["body"]="retained reader";
    auto otherPage=enriched;
    otherPage["owner"]=QJsonArray{"fixture.invalid","different"};
    if (warm.begin(readerPage,false,9) || warm.begin(page,true,9)) return 13;
    if (!warm.begin(page,false,9) ||
        warm.receive(enriched,readerPage,"read",false,9).kind!=ReplyKind::Ignore ||
        readerPage.value("body").toString()!="retained reader") return 14;
    if (!warm.begin(page,false,9) ||
        warm.receive(otherPage,page,"connect",false,9).kind!=ReplyKind::Ignore) return 15;
    if (!warm.begin(page,false,9) ||
        warm.receive(enriched,page,"folder",false,10).kind!=ReplyKind::Ignore) return 16;
    if (!warm.begin(page,false,10)) return 17;
    warm.stop();
    if (warm.begin(page,false,10) ||
        warm.receive(error,page,"attachment",true,10).kind!=ReplyKind::Ignore) return 18;
    warm.start();
    actual=warm.receive(QJsonObject{{"empty",true}},page,"cache",true,11);
    if (actual.kind!=ReplyKind::Foreground || actual.operation!="cache") return 19;
    std::puts("PASSIVE_PREVIEW_EPOCH_READER_STOP PASS");
    return 0;
}
