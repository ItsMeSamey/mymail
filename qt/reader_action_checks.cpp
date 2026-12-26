// Small private Qt fixture; requires the two actual saved synthetic core
// projections, NEVER an arbitrary message or external URL.
#include "reader.hpp"
#include <QtTest/QTest>
#include <cstdio>
#include <cmath>
#include <algorithm>

static QJsonObject readProjection(const QString &path) {
    QFile f(path);
    if(!f.open(QIODevice::ReadOnly)||f.size()>262144)return {};
    return QJsonDocument::fromJson(f.readAll()).object();
}
static void pump(){for(int i=0;i<3;++i)QApplication::processEvents(QEventLoop::AllEvents,20);}
static bool ready(MessageReader &reader) {
    QElapsedTimer elapsed;elapsed.start();
    while(!reader.printReady()&&elapsed.elapsed()<8000){pump();QThread::msleep(5);}
    return reader.printReady()&&!reader.openLinks()&&!reader.openExternalLinks();
}
struct DialogReceipt {
    QStringList urls;
    QTimer timer;
    DialogReceipt() {
        timer.setInterval(1);
        QObject::connect(&timer,&QTimer::timeout,[this]{
            auto *dialog=qobject_cast<QDialog *>(QApplication::activeModalWidget());
            if(!dialog)return;
            auto *preview=dialog->findChild<QPlainTextEdit *>();
            urls.push_back(preview?preview->toPlainText():QStringLiteral("unexpected modal"));
            dialog->reject(); // no external open, copy, clipboard or actual URL fetch
        });
        timer.start();
    }
};
static QPoint windowPoint(MessageReader &r,QPoint p){return r.windowHandle()->mapFromGlobal(r.viewport()->mapToGlobal(p));}
static void press(MessageReader &r,QPoint p){QTest::mousePress(r.windowHandle(),Qt::LeftButton,Qt::NoModifier,windowPoint(r,p));}
static void release(MessageReader &r,QPoint p){QTest::mouseRelease(r.windowHandle(),Qt::LeftButton,Qt::NoModifier,windowPoint(r,p));}
static void click(MessageReader &r,QPoint p){press(r,p);release(r,p);pump();}
struct Hit { QString href; QPoint inset,glyph; QRectF frame; bool valid=false; };
static QVector<Hit> inspect(MessageReader &reader) {
    QVector<Hit> result;
    auto *doc=dynamic_cast<PassiveDocument *>(reader.document());if(!doc)return {};
    auto *lay=doc->documentLayout();
    const auto size=doc->size();
    if(!std::isfinite(size.width())||size.width()>2048||size.height()>2048||size.width()<=0||size.height()<=0||size.width()>reader.viewport()->width()+2)return {};
    QImage canvas(QSize(qCeil(size.width()),qCeil(size.height())),QImage::Format_ARGB32_Premultiplied);
    canvas.fill(Qt::transparent);QPainter painter(&canvas);doc->drawContents(&painter);painter.end();
    for(const auto &a:doc->readerActions()){
        Hit h;h.href=a.spec.href;
        if(!a.table)return {};
        auto cursor=a.table->cellAt(0,0).firstCursorPosition();
        auto block=cursor.block();auto *layout=block.layout();if(!layout)return {};
        auto line=layout->lineForTextPosition(cursor.position()-block.position());if(!line.isValid())return {};
        const auto blockBox=lay->blockBoundingRect(block);
        const QPointF origin(blockBox.left()+line.cursorToX(cursor.position()-block.position()),blockBox.top()+line.y());
        const QPointF delta=QPointF(reader.cursorRect(cursor).topLeft())-origin;
        const QRectF native=lay->frameBoundingRect(a.table);
        const QRectF viewport=native.translated(delta);
        if(native.width()<40||native.height()<23||native.left()<0||native.right()>size.width()+1||native.bottom()>size.height()+1)return {};
        h.frame=viewport;
        QRectF glyphs;
        for(auto it=a.table->cellAt(0,0).begin();!it.atEnd();++it){
            auto b=it.currentBlock();if(!b.isValid())return {};
            const auto rect=lay->blockBoundingRect(b);
            for(auto bit=b.begin();!bit.atEnd();++bit){
                auto part=bit.fragment();if(!part.isValid()||part.charFormat().anchorHref()!=a.spec.href)continue;
                for(int i=0;i<part.length();++i){
                    const int offset=part.position()-b.position()+i;
                    const auto l=b.layout()->lineForTextPosition(offset);if(!l.isValid())return {};
                    const qreal x=l.cursorToX(offset),z=l.cursorToX(offset+1);
                    QRectF glyph(rect.left()+qMin(x,z),rect.top()+l.y(),qAbs(z-x),l.height());
                    if(!glyph.isValid())continue;
                    glyphs=glyphs.united(glyph);
                    const QPoint point=(glyph.center()+delta).toPoint();
                    if(reader.anchorAt(point)==h.href)h.glyph=point;
                }
            }
        }
        if(glyphs.isEmpty()||h.glyph.isNull()||native.width()-glyphs.width()<8||native.height()-glyphs.height()<6)return {};
        // Observe actual painted padding, rather than inferring a CSS box
        // from a format. An outlined button needs real stroke paint on all
        // four measured frame edges, independent of interior text pixels.
        const auto matches=[&](int x,int y,QColor wanted){
            if(!canvas.rect().contains(x,y)||!wanted.isValid())return false;
            const QColor pixel=canvas.pixelColor(x,y);
            return pixel.alpha()>=220&&qAbs(pixel.red()-wanted.red())<=16&&
                qAbs(pixel.green()-wanted.green())<=16&&qAbs(pixel.blue()-wanted.blue())<=16;
        };
        const auto borderColor=[&](int side){
            const auto &b=a.spec.borders[side];
            return b.color.isValid()?b.color:a.spec.foreground.isValid()?a.spec.foreground:reader.palette().color(QPalette::Text);
        };
        const QColor color=a.spec.background.isValid()?a.spec.background:a.spec.foreground.isValid()?a.spec.foreground:reader.palette().color(QPalette::Text);
        int paint=0;
        const QRect bounds=native.toAlignedRect().intersected(canvas.rect());
        for(int y=bounds.top();y<=bounds.bottom();++y)for(int x=bounds.left();x<=bounds.right();++x){
            const QPointF p(x+0.5,y+0.5);
            if(matches(x,y,color)&&!glyphs.contains(p))++paint;
            if(!native.adjusted(2,2,-2,-2).contains(p)||glyphs.adjusted(-2,-2,2,2).contains(p))continue;
            const auto v=(p+delta).toPoint();
            if(reader.viewport()->rect().contains(v)&&reader.anchorAt(v).isEmpty()&&h.inset.isNull())h.inset=v;
        }
        if(paint<8||h.inset.isNull())return {};
        std::array<int,4> edgePixels{},edgeLengths{};
        if(!a.spec.background.isValid()) {
            // Each edge has its own bounded strip within ±3 pixels of the
            // native frame (AA/rounding only). Count unique longitudinal
            // coordinates, not aggregate area or text elsewhere in the box.
            for(int side=0;side<4;++side){
                if(a.spec.borders[side].width<1)return {};
                const bool horizontal=side==0||side==2;
                const int first=horizontal?bounds.left()+3:bounds.top()+3;
                const int last=horizontal?bounds.right()-3:bounds.bottom()-3;
                const int edge=side==0?bounds.top():side==1?bounds.right():side==2?bounds.bottom():bounds.left();
                edgeLengths[side]=qMax(0,last-first+1);
                for(int along=first;along<=last;++along){
                    bool hit=false;
                    for(int d=-3;d<=3;++d){
                        const int x=horizontal?along:edge+d,y=horizontal?edge+d:along;
                        if(!glyphs.adjusted(-1,-1,1,1).contains(QPointF(x+0.5,y+0.5))&&matches(x,y,borderColor(side)))hit=true;
                    }
                    if(hit)++edgePixels[side];
                }
                // The exact outlined synthetic case is solid on every side.
                if(edgeLengths[side]<8||edgePixels[side]*2<edgeLengths[side])return {};
            }
        }
        h.valid=true;result.push_back(h);
        std::printf("READER_CTA_NATIVE %s viewport=%d frame=%.1fx%.1f glyph=%.1fx%.1f paddingPaint=%d edges=%d/%d,%d/%d,%d/%d,%d/%d\n",qPrintable(h.href),reader.viewport()->width(),double(native.width()),double(native.height()),double(glyphs.width()),double(glyphs.height()),paint,edgePixels[0],edgeLengths[0],edgePixels[1],edgeLengths[1],edgePixels[2],edgeLengths[2],edgePixels[3],edgeLengths[3]);
    }
    return result;
}
int main(int argc,char **argv) {
    QApplication app(argc,argv);
    if(argc!=3||QString::fromLocal8Bit(argv[1])!="/fixture/single-message.json"||QString::fromLocal8Bit(argv[2])!="/fixture/adjacent-message.json")return 2;
    const auto single=readProjection(argv[1]),adjacent=readProjection(argv[2]);
    const auto singlePlan=MailReaderActions::prepare(single.value("rich").toString());
    const auto adjacentPlan=MailReaderActions::prepare(adjacent.value("rich").toString());
    if(singlePlan.actions.size()!=1||adjacentPlan.actions.size()!=2)return 3;
    // Ordinary anchors, mixed/linkless cells and data tables stay ordinary.
    if(!MailReaderActions::prepare("<p><a href=\"https://example.org/ordinary\">Ordinary</a></p>").actions.isEmpty())return 3;
    auto unsafe=single.value("rich").toString();unsafe.replace("https://example.org/go","javascript:alert(1)");
    if(!MailReaderActions::prepare(unsafe).actions.isEmpty())return 3;
    auto mixed=single.value("rich").toString();mixed.replace("Explore ","<a href=\"https://example.org/other\">Other</a> ");
    if(!MailReaderActions::prepare(mixed).actions.isEmpty())return 3;
    if(!MailReaderActions::prepare("<table><tr><td>"+single.value("rich").toString()+"</td></tr></table>").actions.isEmpty())return 3;
    std::puts("READER_CTA_PLAN_FENCES_PASS");
    DialogReceipt dialogs;
    MessageReader reader;reader.resize(760,720);reader.show();reader.activateWindow();pump();
    for(const auto *msg:{&single,&adjacent}){
        reader.display(*msg);if(!ready(reader))return 4;
        QPointer<QTextDocument> doc(reader.document());
        for(const int width:{760,240,760}){
            reader.resize(width,720);pump();
            const auto hits=inspect(reader);
            if(hits.size()!=(msg==&single?1:2)||!doc||doc!=reader.document())return 5;
            for(const auto &hit:hits){
                if(!hit.valid)return 5;
                const auto before=dialogs.urls.size();
                click(reader,hit.inset);
                if(dialogs.urls.size()!=before+1||dialogs.urls.back()!=hit.href)return 6;
                click(reader,hit.glyph);
                if(dialogs.urls.size()!=before+2||dialogs.urls.back()!=hit.href)return 6;
                press(reader,hit.inset);
                QTest::mouseMove(reader.windowHandle(),windowPoint(reader,hit.inset+QPoint(QApplication::startDragDistance()+3,0)));
                release(reader,hit.inset);pump();
                if(dialogs.urls.size()!=before+2)return 6;
            }
            // At least one real separable point outside all registered
            // frames and all ordinary link glyphs must not activate an action.
            QPoint outside;
            const auto region=hits.front().frame;
            for(const QPoint p:{QPoint(qRound(region.center().x()),qFloor(region.top())-3),
                                 QPoint(qRound(region.center().x()),qCeil(region.bottom())+3),
                                 QPoint(qFloor(region.left())-3,qRound(region.center().y())),
                                 QPoint(qCeil(region.right())+3,qRound(region.center().y()))}){
                if(!reader.viewport()->rect().contains(p)||!reader.anchorAt(p).isEmpty())continue;
                if(std::none_of(hits.begin(),hits.end(),[&](const Hit &h){return h.frame.adjusted(-1,-1,1,1).contains(p);})){outside=p;break;}
            }
            if(outside.isNull())return 6;
            auto count=dialogs.urls.size();
            click(reader,outside);
            if(dialogs.urls.size()!=count)return 6;
            std::printf("READER_CTA_OUTSIDE_NEGATIVE viewport=%d point=%d,%d\n",width,outside.x(),outside.y());
            // Between press and release, a real resize retires the gesture;
            // restoring the exact geometry still must not revive it.
            press(reader,hits.front().inset);
            reader.resize(width==760?240:760,720);pump();reader.resize(width,720);pump();
            release(reader,hits.front().inset);pump();
            if(dialogs.urls.size()!=count)return 6;
            // A selection appearing during the padding gesture must also
            // refuse the modal. Retain the normal selection afterwards.
            press(reader,hits.front().inset);
            auto chosen=reader.document()->find(msg==&single?"Explore now":"Yes");
            if(chosen.isNull()||!chosen.hasSelection())return 6;
            reader.setTextCursor(chosen);release(reader,hits.front().inset);pump();
            if(dialogs.urls.size()!=count||!reader.textCursor().hasSelection())return 6;
            chosen.clearSelection();reader.setTextCursor(chosen);
        }
        auto selected=reader.document()->find(msg==&single?"Explore now":"Yes");
        reader.setTextCursor(selected);
        auto origin=reader.capturePrint();if(!origin||!origin->hasSelection())return 7;
        reader.resize(240,720);pump();
        if(!reader.admitsPrint(*origin)||doc!=reader.document())return 7;
        reader.resize(760,720);pump();
        if(!reader.admitsPrint(*origin)||doc!=reader.document())return 7;
        selected.clearSelection();reader.setTextCursor(selected);
        auto hits=inspect(reader);if(hits.isEmpty())return 5;
        const auto before=dialogs.urls.size();
        press(reader,hits[0].inset);reader.display(msg==&single?adjacent:single);if(!ready(reader))return 4;
        release(reader,hits[0].inset);pump();
        if(dialogs.urls.size()!=before)return 8;
    }
    std::puts("READER_CTA_NATIVE_GLYPH_PADDING_SELECTION_STALE_PASS");
    return 0;
}
