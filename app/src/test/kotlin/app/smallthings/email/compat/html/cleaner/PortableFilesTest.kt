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
            val disk=dir.listFiles()!!.single()
            check(disk.name == a.fileName + ".ahead")
            val restarted=ProjectionFiles(dir,65536,4096){}
            check(restarted.read(restarted.epoch,a)==p && restarted.read(restarted.epoch,c,true)==h)
            val changed=ProjectionRecord.address(owner,style.copy(dark=true),"signed source",10)
            check(restarted.read(restarted.epoch, changed) == null)
            files.trim(8192)
            val freshEpoch = files.epoch
            val b = ProjectionRecord.address(owner.copy(id = 5), style, "second", 10)
            val bRecord = checkNotNull(ProjectionRecord.encode(b, p))
            check(files.write(freshEpoch, b, bRecord) { true })
            check(files.read(freshEpoch, a) == p && files.read(freshEpoch, b) == p)
            check(files.read(epoch, a) == null)
            val edited = ProjectionRecord.address(owner, style, "edited", 10)
            check(files.write(freshEpoch, edited, checkNotNull(ProjectionRecord.encode(edited, p))) { true })
            check(files.read(freshEpoch, edited) == p && files.read(freshEpoch, a) == null)
            val third = ProjectionRecord.address(owner.copy(id = 6), style, "third", 10)
            check(files.write(freshEpoch, third, checkNotNull(ProjectionRecord.encode(third, p))) { true })
            check(files.read(freshEpoch, third) == p && dir.listFiles()!!.size == 2)
            files.remove()
            check(files.read(freshEpoch, third) == null && files.bytes() == 0L)
        } finally {dir.deleteRecursively()}
    }
}
