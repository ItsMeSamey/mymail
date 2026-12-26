package app.smallthingz.bettermail

// Source-only pure JVM fixture: no Android account, transport or native engine.
fun main(){
    val page=Any();val updated=Any();val owner="fixture.invalid" to "reader"
    val source=MailNavigationScope(3,owner,false,"inbox",1L,page)
    val target=source.copy(snapshot=updated)
    fun admits(after:MailNavigationScope=target,current:Any=page,unchanged:Boolean=true,
        selected:String?="message",requested:String?="message",reply:String?="message")=
        retainFlagReader(source,after,current,unchanged,selected,requested,reply)
    check(admits())
    check(!admits(target.copy(owner="fixture.invalid" to "other")))
    check(!admits(target.copy(folderKey="another")))
    check(!admits(target.copy(routeEpoch=4)))
    check(!admits(target.copy(unified=true)))
    check(!admits(target.copy(snapshot=page)))
    check(!admits(current=Any()))
    check(!admits(unchanged=false))
    check(!admits(selected=null))
    check(!admits(requested="different"))
    check(!admits(reply="different"))
    check(!retainFlagReader(source.copy(owner=null),target,page,true,"message","message","message"))
    check(sameRetainedFlagOriginal(7L,123L,7L,123L,"message","message"))
    check(!sameRetainedFlagOriginal(7L,123L,null,null,"message",null))
    check(!sameRetainedFlagOriginal(7L,123L,8L,123L,"message","message"))
    check(!sameRetainedFlagOriginal(7L,123L,7L,124L,"message","message"))
    check(!sameRetainedFlagOriginal(7L,123L,7L,123L,"message","other"))
    check(!sameRetainedFlagOriginal(0L,123L,0L,123L,"message","message"))
    check(!sameRetainedFlagOriginal(7L,0L,7L,0L,"message","message"))
    check(!sameRetainedFlagOriginal(7L,123L,7L,123L,null,null))
}
