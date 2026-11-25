package app.smallthings.email.feature.account.settings.impl.domain.usecase

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import com.eygraber.uri.Uri
import com.eygraber.uri.toKmpUri
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.file.MimeType
import app.smallthings.email.core.file.MimeTypeResolver
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError

class UpdateAvatarImageTest {
    private val id = AccountIdFactory.create()
    private val source = "file:///external/image.jpg".toKmpUri()
    private val old = "file:///app/account_avatars/$id.png"
    private val staged = "file:///app/account_avatars/$id-00000000-0000-0000-0000-000000000001.jpg?v=1".toKmpUri()
    private val events = mutableListOf<String>()
    private val profiles = TestProfiles(AccountProfile(id, "Account", 0, Avatar.Image(id, old)), events)
    private val images = TestImages(staged, events)
    private val mimeTypes = object : MimeTypeResolver {
        override fun getMimeType(uri: Uri): MimeType = MimeType.JPEG
    }
    private val testSubject = UpdateAvatarImage(images, mimeTypes, profiles)

    @Test
    fun `publishes new profile before cleaning old files`() = runTest {
        val result = testSubject(id, source)

        assertThat(result).isInstanceOf(Outcome.Success::class)
        assertThat((profiles.profile.avatar as Avatar.Image).uri).isEqualTo(staged.toString())
        assertThat(events).isEqualTo(listOf("stage", "persist", "cleanup"))
        assertThat(images.retained).isEqualTo(staged)
        assertThat(images.discarded).isFalse()
    }

    @Test
    fun `failed copy preserves profile and does not clean old files`() = runTest {
        images.failUpdate = true

        val result = testSubject(id, source)

        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat((profiles.profile.avatar as Avatar.Image).uri).isEqualTo(old)
        assertThat(events).isEqualTo(listOf("stage"))
        assertThat(images.discarded).isFalse()
    }

    @Test
    fun `failed profile commit discards only unpublished image`() = runTest {
        profiles.failureBefore = IOException("write failed")

        val result = testSubject(id, source)

        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat((profiles.profile.avatar as Avatar.Image).uri).isEqualTo(old)
        assertThat(events).isEqualTo(listOf("stage", "persist", "discard"))
        assertThat(images.discarded).isTrue()
    }

    @Test
    fun `error after actual commit never discards referenced image`() = runTest {
        profiles.failureAfter = IOException("commit acknowledgement failed")

        val result = testSubject(id, source)

        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat((profiles.profile.avatar as Avatar.Image).uri).isEqualTo(staged.toString())
        assertThat(images.discarded).isFalse()
        assertThat(events).isEqualTo(listOf("stage", "persist"))
    }

    @Test
    fun `error after commit preserves a canonical alias of the staged image`() = runTest {
        profiles.storedImageUri = staged.toString().replace("/account_avatars/", "/account_avatars/./")
        profiles.failureAfter = IOException("commit acknowledgement failed")

        val result = testSubject(id, source)

        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat((profiles.profile.avatar as Avatar.Image).uri).isEqualTo(profiles.storedImageUri)
        assertThat(images.discarded).isFalse()
    }

    @Test
    fun `cancelled commit preserves old image and discards only unpublished file`() = runTest {
        profiles.failureBefore = CancellationException("cancelled")
        var cancelled = false

        try {
            testSubject(id, source)
        } catch (_: CancellationException) {
            cancelled = true
        }

        assertThat(cancelled).isTrue()
        assertThat((profiles.profile.avatar as Avatar.Image).uri).isEqualTo(old)
        assertThat(images.discarded).isTrue()
    }

    @Test
    fun `cleanup failure does not undo successful profile commit`() = runTest {
        images.failCleanup = true

        val result = testSubject(id, source)

        assertThat(result).isInstanceOf(Outcome.Success::class)
        assertThat((profiles.profile.avatar as Avatar.Image).uri).isEqualTo(staged.toString())
        assertThat(images.discarded).isFalse()
    }

    @Test
    fun `unsupported format does not stage or change profile`() = runTest {
        val unsupported = object : MimeTypeResolver {
            override fun getMimeType(uri: Uri): MimeType? = null
        }

        val result = UpdateAvatarImage(images, unsupported, profiles)(id, source)

        assertThat(result).isInstanceOf(Outcome.Failure::class)
        assertThat(events.isEmpty()).isTrue()
        assertThat((profiles.profile.avatar as Avatar.Image).uri).isEqualTo(old)
    }

    @Test
    fun `checks picked image type off the caller thread before staging`() = runTest {
        val caller = Thread.currentThread()
        var lookup: Thread? = null
        val types = object : MimeTypeResolver {
            override fun getMimeType(uri: Uri): MimeType {
                lookup = Thread.currentThread()
                check(events.isEmpty())
                return MimeType.JPEG
            }
        }

        val result = UpdateAvatarImage(images, types, profiles)(id, "content://test-images/photo.jpg".toKmpUri())

        assertThat(result).isInstanceOf(Outcome.Success::class)
        assertNotSame(caller, requireNotNull(lookup))
        assertThat(events).isEqualTo(listOf("stage", "persist", "cleanup"))
    }

    @Test
    fun `denied metadata lookup reports failure and preserves the saved image`() = runTest {
        val denied = object : MimeTypeResolver {
            override fun getMimeType(uri: Uri): MimeType = throw SecurityException("Image access denied")
        }

        val result = UpdateAvatarImage(images, denied, profiles)(id, "content://test-images/new.jpg".toKmpUri())

        assertThat((result as Outcome.Failure).error).isInstanceOf(AccountSettingError.StorageError::class)
        assertThat(events.isEmpty()).isTrue()
        assertThat((profiles.profile.avatar as Avatar.Image).uri).isEqualTo(old)
    }

    private class TestImages(private val uri: Uri, private val events: MutableList<String>) : AvatarImageRepository {
        var failUpdate = false
        var failCleanup = false
        var discarded = false
        var retained: Uri? = null

        override suspend fun update(id: AccountId, imageUri: Uri): Uri {
            events += "stage"
            if (failUpdate) throw IOException("copy failed")
            return uri
        }

        override suspend fun delete(id: AccountId) = error("Whole account deletion is not a replacement operation")

        override suspend fun deleteUnused(id: AccountId, currentImageUri: Uri?) {
            events += "cleanup"
            retained = currentImageUri
            if (failCleanup) throw IOException("cleanup failed")
        }

        override suspend fun discard(id: AccountId, imageUri: Uri) {
            check(imageUri == uri)
            events += "discard"
            discarded = true
        }
    }

    private class TestProfiles(
        var profile: AccountProfile,
        private val events: MutableList<String>,
    ) : AccountProfileRepository {
        var failureBefore: Exception? = null
        var failureAfter: Exception? = null
        var storedImageUri: String? = null

        override fun getAll(): Flow<List<AccountProfile>> = flowOf(listOf(profile))
        override fun getById(id: AccountId): Flow<AccountProfile?> = flowOf(profile.takeIf { it.id == id })
        override suspend fun update(accountProfile: AccountProfile) {
            events += "persist"
            failureBefore?.let { throw it }
            profile = storedImageUri?.let { uri ->
                accountProfile.copy(avatar = Avatar.Image(accountProfile.id, uri))
            } ?: accountProfile
            failureAfter?.let { throw it }
        }
    }
}
