package app.smallthings.email.feature.mail.message.list.internal.fakes

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto

@Suppress("TestFunctionName", "ktlint:standard:function-naming")
fun FakeLegacyAccount(
    id: AccountId = AccountIdFactory.create(),
    name: String = "fake",
    email: String = "fake@mail.com",
    incomingServerType: String = Protocols.IMAP,
    archiveFolderId: Long? = null,
): LegacyAccount = LegacyAccount(
    id = id,
    name = name,
    email = email,
    profile = ProfileDto(
        id = id,
        name = name,
        color = -1,
        avatar = AvatarDto(
            accountId = id,
            avatarType = AvatarTypeDto.MONOGRAM,
            avatarMonogram = "FA",
            avatarImageUri = null,
            avatarIconName = null,
        ),
    ),
    incomingServerSettings = ServerSettings(
        type = incomingServerType,
        host = "fake",
        port = -1,
        connectionSecurity = ConnectionSecurity.NONE,
        authenticationType = AuthType.NONE,
        username = "fake",
        password = "fake",
        clientCertificateAlias = null,
    ),
    outgoingServerSettings = ServerSettings(
        type = "fake",
        host = "fake",
        port = -1,
        connectionSecurity = ConnectionSecurity.NONE,
        authenticationType = AuthType.NONE,
        username = "fake",
        password = "fake",
        clientCertificateAlias = null,
    ),
    identities = listOf(Identity(email = email)),
    archiveFolderId = archiveFolderId,
)
