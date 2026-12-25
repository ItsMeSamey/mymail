package app.smallthingz.bettermail

// Pure production receipt policy, no Android/account/network.
fun main() {
    val receipt=MailRefreshSelectionReceipt<Any>()
    val old=Any();val next=Any();val unrelated=Any()
    val owner="fixture.invalid" to "owner"
    val before=MailNavigationScope(7,owner,false,"inbox",1,old)
    val after=before.copy(snapshot=next)
    fun record(explicit:Boolean=true,live:Boolean=true,reader:Boolean=true,current:Any=old,
        a:MailNavigationScope=before,b:MailNavigationScope=after) =
        receipt.record(explicit,live,reader,old,next,current,a,b)
    record()
    check(receipt.origin(next,next,7) === old)
    check(receipt.origin(next,unrelated,7)==null)
    check(receipt.origin(unrelated,next,7)==null)
    check(receipt.origin(next,next,8)==null)
    for (wrong in listOf(after.copy(routeEpoch=8),after.copy(owner="fixture.invalid" to "other"),
        after.copy(folderKey="trash"),after.copy(pageNumber=2),after.copy(pageNumber=null),
        after.copy(unified=true),after.copy(snapshot=unrelated))) {
        record(b=wrong);check(receipt.origin(next,next,7)==null)
    }
    record(explicit=false);check(receipt.origin(next,next,7)==null)
    record(live=false);check(receipt.origin(next,next,7)==null)
    record(reader=false);check(receipt.origin(next,next,7)==null)
    record(current=unrelated);check(receipt.origin(next,next,7)==null)
    record(a=before.copy(owner=null));check(receipt.origin(next,next,7)==null)
    record(a=before.copy(snapshot=unrelated));check(receipt.origin(next,next,7)==null)
    record();check(receipt.origin(next,next,7) === old)
    // Non-refresh publication clears the trusted token, even if a later
    // object happens to have the same mailbox metadata.
    record(explicit=false);check(receipt.origin(next,next,7)==null)
    println("MAIL_REFRESH_SELECTION_RECEIPT PASS exact current explicit live page, stale route/owner/folder/page/reference/reader rejected")
}
