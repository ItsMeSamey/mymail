#pragma once
#include <QtWidgets>
#include <atomic>
#include <cerrno>
#include <functional>
#include <memory>
#include <optional>
#include <utility>
#include <vector>
#include <sys/stat.h>
#ifdef Q_OS_WIN
#include <io.h>
#else
#include <fcntl.h>
#include <unistd.h>
#endif

namespace MailComposerInput {
constexpr qsizetype FileLimit=16;
constexpr qint64 ByteLimit=12*1024*1024;
enum class OfferKind { Text, Files, InvalidFiles };
struct Offer { OfferKind kind=OfferKind::Text; QStringList paths; };

// A file manager advertises text/uri-list, not arbitrary pasted text.
// Inspect the wire bytes before Qt's tolerant URL normalization can repair
// malformed escapes or reinterpret a file authority.
inline bool hexadecimal(char c) {
    return (c>='0'&&c<='9')||(c>='a'&&c<='f')||(c>='A'&&c<='F');
}
inline bool strictUriBytes(const QByteArray &line) {
    if (line.isEmpty()) return false;
    for (qsizetype i=0;i<line.size();++i) {
        const unsigned char c=line[i];
        if (c=='%') {
            if (i+2>=line.size() || !hexadecimal(line[i+1]) || !hexadecimal(line[i+2])) return false;
            i+=2;continue;
        }
        if (!((c>='A'&&c<='Z')||(c>='a'&&c<='z')||(c>='0'&&c<='9') ||
              QByteArrayLiteral("-._~:/?#[]@!$&'()*+,;=").contains(char(c)))) return false;
    }
    return true;
}
inline Offer offer(const QMimeData *mime) {
    if (!mime || !mime->hasFormat(QStringLiteral("text/uri-list"))) return {};
    const auto invalid=[] {return Offer{OfferKind::InvalidFiles,{}};};
    const QByteArray raw=mime->data(QStringLiteral("text/uri-list"));
    // 16 PATH_MAX-size UTF-8 paths with percent expansion fit within this
    // bound. Even an explicit malicious clipboard offer stays bounded.
    if (raw.isEmpty() || raw.size()>256*1024 || raw.contains(char(0))) return invalid();
    QStringList paths;bool remote=false,seen=false;
    for (auto line:raw.split('\n')) {
        if (line.endsWith('\r')) line.chop(1);
        if (line.isEmpty() || line.startsWith('#')) continue;
        if (!strictUriBytes(line)) return invalid();
        const auto colon=line.indexOf(':');
        if (colon<=0) return invalid();
        const auto scheme=line.left(colon);
        const auto first=scheme.at(0);
        if (!((first>='A'&&first<='Z')||(first>='a'&&first<='z'))) return invalid();
        for (const auto c:scheme)
            if (!((c>='A'&&c<='Z')||(c>='a'&&c<='z')||(c>='0'&&c<='9')||c=='+'||c=='-'||c=='.')) return invalid();
        const auto url=QUrl::fromEncoded(line,QUrl::StrictMode);
        if (!url.isValid() || url.isRelative() || url.scheme().isEmpty()) return invalid();
        seen=true;
        if (scheme.compare("file",Qt::CaseInsensitive)!=0) {
            remote=true;continue;
        }
        auto pathBytes=line.mid(colon+1);
        if (pathBytes.contains('?') || pathBytes.contains('#')) return invalid();
        if (pathBytes.startsWith("//")) {
            const auto slash=pathBytes.indexOf('/',2);
            if (slash<0) return invalid();
            const auto authority=pathBytes.mid(2,slash-2);
            if (!authority.isEmpty() && authority.compare("localhost",Qt::CaseInsensitive)!=0) return invalid();
            pathBytes=pathBytes.mid(slash);
        }
        if (!pathBytes.startsWith('/') || pathBytes.startsWith("//")) return invalid();
        const auto decoded=QByteArray::fromPercentEncoding(pathBytes);
        const auto utf8=QString::fromUtf8(decoded);
        if (utf8.toUtf8()!=decoded || decoded.contains(char(0)) || decoded.startsWith("//")) return invalid();
        // Qt handles the drive-prefix convention on other desktop OSes.
        // Its normalized local path is accepted only after raw authority,
        // percent encoding and UTF-8 were proven above.
        auto normalized=url;normalized.setHost(QString());
        const auto path=normalized.toLocalFile();
        if (!QDir::isAbsolutePath(path) || path.contains(QChar(u'\0')) ||
            path.startsWith(QStringLiteral("//")) || path.startsWith(QStringLiteral("\\"))) return invalid();
#ifdef Q_OS_LINUX
        if (path!=utf8) return invalid();
#endif
        paths.append(path);
        if (paths.size()>FileLimit) return invalid();
    }
    if (!seen || (remote && !paths.isEmpty())) return invalid();
    if (paths.isEmpty()) return {}; // valid remote-only URI list: native text
    return {OfferKind::Files,paths};
}

// Use the actual native drag events, not a file picker or URL-to-text
// fallback. Accept only Copy, even when the sender proposes Move.
template<class Base> class FileDropTarget : public Base {
protected:
    bool fileDrag(QDropEvent *event,bool commit) {
        const auto input=offer(event->mimeData());
        if (input.kind==OfferKind::Text) return false;
        if (input.kind!=OfferKind::Files || !this->isEnabled() || !available || !available() ||
            !(event->possibleActions() & Qt::CopyAction) ||
            (commit && (!appendFiles || !appendFiles(input.paths)))) {
            event->ignore();return true;
        }
        event->setDropAction(Qt::CopyAction);event->accept();return true;
    }
    void dragEnterEvent(QDragEnterEvent *event) override {
        if (!fileDrag(event,false)) Base::dragEnterEvent(event);
    }
    void dragMoveEvent(QDragMoveEvent *event) override {
        if (!fileDrag(event,false)) Base::dragMoveEvent(event);
    }
    void dropEvent(QDropEvent *event) override {
        if (!fileDrag(event,true)) Base::dropEvent(event);
    }
public:
    using Base::Base;
    std::function<bool()> available;
    std::function<bool(const QStringList&)> appendFiles;
};

class Body final : public FileDropTarget<QPlainTextEdit> {
protected:
    bool canInsertFromMimeData(const QMimeData *source) const override {
        const auto input=offer(source);
        if (input.kind==OfferKind::Text) return QPlainTextEdit::canInsertFromMimeData(source);
        return input.kind==OfferKind::Files && isEnabled() && !isReadOnly() && available && available();
    }
    void insertFromMimeData(const QMimeData *source) override {
        const auto input=offer(source);
        if (input.kind==OfferKind::Text) {
            QPlainTextEdit::insertFromMimeData(source); return;
        }
        if (input.kind==OfferKind::Files && isEnabled() && !isReadOnly() && available && available() && appendFiles)
            appendFiles(input.paths);
    }
public:
    using FileDropTarget<QPlainTextEdit>::FileDropTarget;
};

enum class Error { None, TooMany, TooLarge, Name, Read, Changed, Cancelled };

inline void closeDescriptor(int fd) {
#ifdef Q_OS_WIN
    if (fd>=0) ::_close(fd);
#else
    if (fd>=0) ::close(fd);
#endif
}
struct Descriptor {
    int fd=-1;
    explicit Descriptor(int value=-1):fd(value){}
    ~Descriptor(){closeDescriptor(fd);}
    Descriptor(Descriptor&& other) noexcept:fd(std::exchange(other.fd,-1)){}
    Descriptor& operator=(Descriptor&& other) noexcept {
        if(this!=&other){closeDescriptor(fd);fd=std::exchange(other.fd,-1);}return *this;
    }
    Descriptor(const Descriptor&)=delete;
    Descriptor& operator=(const Descriptor&)=delete;
};
struct Stamp {
    quint64 dev=0,ino=0;
    qint64 size=0,seconds=0,nanos=0;
    bool operator==(const Stamp &other) const {
        return dev==other.dev && ino==other.ino && size==other.size &&
            seconds==other.seconds && nanos==other.nanos;
    }
};
inline std::optional<Stamp> regularStamp(int fd) {
#ifdef Q_OS_WIN
    struct _stat64 st{};
    if (::_fstat64(fd,&st)!=0 || (st.st_mode&_S_IFMT)!=_S_IFREG) return std::nullopt;
    return Stamp{quint64(st.st_dev),quint64(st.st_ino),qint64(st.st_size),qint64(st.st_mtime),0};
#else
    struct stat st{};
    if (::fstat(fd,&st)!=0 || !S_ISREG(st.st_mode)) return std::nullopt;
#if defined(Q_OS_MACOS)
    return Stamp{quint64(st.st_dev),quint64(st.st_ino),qint64(st.st_size),qint64(st.st_mtimespec.tv_sec),qint64(st.st_mtimespec.tv_nsec)};
#else
    return Stamp{quint64(st.st_dev),quint64(st.st_ino),qint64(st.st_size),qint64(st.st_mtim.tv_sec),qint64(st.st_mtim.tv_nsec)};
#endif
#endif
}
struct PinnedFile { QString name; Descriptor file; Stamp stamp; };
struct Job {
    std::atomic_bool cancelled{false};
    std::vector<PinnedFile> files;
    qint64 bytes=0; // new bytes, excluding prior draft attachments
};
struct Admission { Error error=Error::None; std::shared_ptr<Job> job; };

inline Admission pin(const QStringList &paths, qsizetype oldCount, qint64 oldBytes) {
    if (paths.isEmpty()) return {Error::Read,{}};
    if (oldCount<0 || oldCount>FileLimit || paths.size()>FileLimit-oldCount) return {Error::TooMany,{}};
    if (oldBytes<0 || oldBytes>ByteLimit) return {Error::TooLarge,{}};
    auto job=std::make_shared<Job>();
    job->files.reserve(size_t(paths.size()));
    static const QRegularExpression unsafeName(QStringLiteral(R"([\\\p{Cc}\x{061c}\x{200e}\x{200f}\x{202a}-\x{202e}\x{2066}-\x{2069}])"));
    for (const auto &path:paths) {
        if (!QDir::isAbsolutePath(path) || path.contains(QChar(u'\0'))) return {Error::Read,{}};
        const auto name=QFileInfo(path).fileName();
        if (name.trimmed().isEmpty() || name.toUtf8().size()>255 || name.contains(unsafeName))
            return {Error::Name,{}};
#ifdef Q_OS_LINUX
        // O_PATH follows ordinary symlinks but cannot open a FIFO/device
        // for I/O. Reopen the actual pinned regular inode through its fd,
        // never the mutable original pathname. A sender may unlink its
        // temporary export after a successful drop; this fd remains valid.
        const QByteArray encoded=QFile::encodeName(path);
        Descriptor handle(::open(encoded.constData(),O_PATH|O_CLOEXEC));
        const auto original=regularStamp(handle.fd);
        if (!original) return {Error::Read,{}};
        if (original->size<0 || original->size>ByteLimit-oldBytes-job->bytes) return {Error::TooLarge,{}};
        const QByteArray pinned=QByteArrayLiteral("/proc/self/fd/")+QByteArray::number(handle.fd);
        Descriptor descriptor(::open(pinned.constData(),O_RDONLY|O_NONBLOCK|O_CLOEXEC));
        const auto stamp=regularStamp(descriptor.fd);
        if (!stamp || !(*stamp==*original)) return {Error::Changed,{}};
#else
        // Other desktop platforms retain an actual duplicated regular
        // file descriptor before the MIME offer is accepted, not a path.
        QFile file(path);
        if (!QFileInfo(path).isFile() || !file.open(QIODevice::ReadOnly) || file.isSequential())
            return {Error::Read,{}};
#ifdef Q_OS_WIN
        Descriptor descriptor(::_dup(file.handle()));
#else
        Descriptor descriptor(::fcntl(file.handle(),F_DUPFD_CLOEXEC,0));
#endif
        const auto stamp=regularStamp(descriptor.fd);
        if (!stamp) return {Error::Read,{}};
        if (stamp->size<0 || stamp->size>ByteLimit-oldBytes-job->bytes) return {Error::TooLarge,{}};
#endif
        job->bytes+=stamp->size;
        job->files.push_back(PinnedFile{name,std::move(descriptor),*stamp});
    }
    return {Error::None,std::move(job)};
}
struct Captured { QString name; QByteArray bytes; };
struct Result { Error error=Error::None; std::vector<Captured> files; };
inline qint64 readSome(int fd,char *data,size_t count) {
#ifdef Q_OS_WIN
    return ::_read(fd,data,unsigned(count));
#else
    return ::read(fd,data,count);
#endif
}
// Called only by the owned worker. No Qt widget, account, path lookup,
// user cache or storage write. Check cancellation between bounded reads.
inline Result capture(const std::shared_ptr<Job> &job) {
    Result result;
    if (!job || job->files.size()>size_t(FileLimit) || job->bytes<0 || job->bytes>ByteLimit)
        return {Error::Read,{}};
    for (auto &entry:job->files) {
        if (job->cancelled.load()) return {Error::Cancelled,{}};
        const auto current=regularStamp(entry.file.fd);
        if (!current || !(*current==entry.stamp)) return {Error::Changed,{}};
        QByteArray bytes;bytes.resize(qsizetype(entry.stamp.size));
        qint64 at=0;
        while (at<entry.stamp.size) {
            if (job->cancelled.load()) return {Error::Cancelled,{}};
            const auto n=readSome(entry.file.fd,bytes.data()+at,size_t(qMin<qint64>(65536,entry.stamp.size-at)));
            if (n<0 && errno==EINTR) continue;
            if (n<=0) return {Error::Changed,{}};
            at+=n;
        }
        if (job->cancelled.load()) return {Error::Cancelled,{}};
        char extra=0;qint64 tail;
        do {tail=readSome(entry.file.fd,&extra,1);} while (tail<0 && errno==EINTR && !job->cancelled.load());
        const auto finalStamp=regularStamp(entry.file.fd);
        if (job->cancelled.load()) return {Error::Cancelled,{}};
        if (tail!=0 || !finalStamp || !(*finalStamp==entry.stamp)) return {Error::Changed,{}};
        result.files.push_back(Captured{entry.name,std::move(bytes)});
        entry.file=Descriptor(); // release each pinned fd after its bytes are owned
    }
    return result;
}
}
