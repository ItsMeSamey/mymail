package app.smallthings.email.compat.html.cleaner
import java.nio.file.Files
import org.junit.Test

class PortableFilesTest {
    @Test fun persistedMemberRetainsBothOriginalMembersAndRetiresWithFileEpoch() {
        val dir = Files.createTempDirectory("synthetic-portable-file").toFile()
        try {
            val files = ProjectionFiles(dir, 65536, 4096) {}
            val owner = ReaderHtmlCache.ProjectionOwner(1,"account",2,3,"uid",4,100,true)
            val style = ReaderHtmlCache.ProjectionStyle(false,false,1,2,3,4,"quote","canvas")
            val a = ProjectionRecord.address(owner,style,"signed source",10)
            val c = ProjectionRecord.Address(a.fileName,ByteArray(32){10})
            val p=ReaderHtmlCache.ProjectionResult("projected",false)
            val h=ReaderHtmlCache.ProjectionResult("sanitized",false)
            val legacy=ProjectionRecord.combine(checkNotNull(ProjectionRecord.encode(a,p)),checkNotNull(ProjectionRecord.encode(c,h)))
            val epoch=files.epoch
            check(files.write(epoch,a,legacy,true){true})
            check(files.readWire(epoch,a)==null)
            val wire=ByteArray(140){it.toByte()}
            check(files.attachWire(epoch,a,wire){true})
            val disk=dir.listFiles()!!.single()
            check(disk.name == a.fileName + ".ahead")
            val restarted=ProjectionFiles(dir,65536,4096){}
            check(restarted.read(restarted.epoch,a)==p && restarted.read(restarted.epoch,c,true)==h)
            check(checkNotNull(restarted.readWire(restarted.epoch,a)).contentEquals(wire))
            val changed=ProjectionRecord.address(owner,style.copy(dark=true),"signed source",10)
            check(!restarted.attachWire(restarted.epoch,changed,wire){true})
            check(ProjectionRecord.wrapWire(legacy,ByteArray(ProjectionRecord.MAX_WIRE+1))==null)
            // Under tight quota the optional addition must never evict its verified source.
            files.trim(8192)
            val freshEpoch = files.epoch
            val b = ProjectionRecord.address(owner.copy(id = 5), style, "second", 10)
            val bRecord = checkNotNull(ProjectionRecord.encode(b, p))
            check(files.write(freshEpoch, b, bRecord) { true })
            val unchanged = disk.readBytes()
            check(!files.attachWire(freshEpoch, a, ByteArray(4096) { 1 }) { true })
            check(disk.readBytes().contentEquals(unchanged) && files.read(freshEpoch, b) == p)
            check(!files.attachWire(epoch, a, wire) { true })
            // Simulate an edited message retaining the same filename. The old wire cannot replace its record.
            val edited = ProjectionRecord.address(owner, style, "edited", 10)
            check(files.write(freshEpoch, edited, checkNotNull(ProjectionRecord.encode(edited, p))) { true })
            check(!files.attachWire(freshEpoch, a, wire) { true })
            check(files.read(freshEpoch, edited) == p && files.readWire(freshEpoch, edited) == null)
            val third = ProjectionRecord.address(owner.copy(id = 6), style, "third", 10)
            check(files.write(freshEpoch, third, checkNotNull(ProjectionRecord.encode(third, p))) { true })
            check(files.read(freshEpoch, third) == p && dir.listFiles()!!.size == 2)
            files.remove()
            check(!files.attachWire(epoch,a,wire){true})
            check(files.readWire(epoch,a)==null && files.bytes()==0L)
        } finally {dir.deleteRecursively()}
    }
}
