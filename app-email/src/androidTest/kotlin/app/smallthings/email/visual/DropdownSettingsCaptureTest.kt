package app.smallthings.email.visual

import android.content.Intent
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.interaction.PostRemoveNavigation
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsActivity
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class DropdownSettingsCaptureTest {
    @Test
    fun bottomOverflowCueBrowsesWithoutCommittingAccountChoice() {
        accountChoice("dropdown-account-bottom-cue", AnchoredChoiceFixture::exerciseBottomOverflowCue)
    }

    @Test
    fun dispatcherBackCommitsBrowsedAccountChoice() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualFixture") == "dropdown-account-dispatcher-back")
        check(Build.VERSION.SDK_INT >= 33)
        accountChoice("dropdown-account-dispatcher-back", AnchoredChoiceFixture::exerciseDispatcherBack)
    }

    private fun accountChoice(
        fixture: String,
        exercise: AnchoredChoiceFixture.(String, String, String, () -> Int) -> Unit,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-dropdowns")
        check(args.getString("visualFixture") == fixture)
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val session = HomeOverviewVisualFixtures.seed(context, populateInbox = false)
        try {
            IsolatedVisualDisplay.runIfRequested {
                val account = session.accountId
                val capture = WindowCapture(instrumentation, { listOf(account.toString()) }, session::assertOwnedAccountsOnly)
                val manager = GlobalContext.get().get<LegacyAccountManager>()
                val host = IsolatedVisualDisplay.startActivity(Intent(context, AccountSettingsActivity::class.java)
                    .putExtra("accountUuid", account.toString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                fun label(key: String) = host.getString(host.resources.getIdentifier(key, "string", host.packageName)
                    .also { check(it != 0) })
                session.assertOwnedAccountsOnly()
                exercise(AnchoredChoiceFixture(host, capture),
                    label("account_settings_remote_search_num_label"),
                    label("account_settings_remote_search_num_results_entries_25"),
                    label("account_settings_remote_search_num_results_entries_50"),
                ) { checkNotNull(manager.findById(account)).remoteSearchNumResults }
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun exerciseChoice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-dropdowns")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = checkNotNull(args.getString("visualFixture"))
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        val settings = GlobalContext.get().get<GeneralSettingsManager>()
        val prior = settings.getConfig().interaction.messageViewPostRemoveNavigation
        val externalOwnerFixture = id == "dropdown-general-owner-change"
        fun choosePostRemove(value: String) = settings.update { current ->
            current.copy(interaction = current.interaction.copy(messageViewPostRemoveNavigation = value))
        }

        try {
            IsolatedVisualDisplay.runIfRequested {
                val account = session.accountId
                fun launch(target: FeatureLauncherTarget) = FeatureLauncherActivity.getIntent(context, target)
                val (intent, titleKey) = when (id) {
                    "dropdown-general", "dropdown-general-owner-change" ->
                        GeneralSettingsActivity.getIntent(context, "interaction_preferences") to
                            "general_settings_post_remove_action_title"
                    "dropdown-account" -> Intent(context, AccountSettingsActivity::class.java)
                        .putExtra("accountUuid", account.toString()) to "account_settings_remote_search_num_label"
                    "dropdown-reading" -> launch(FeatureLauncherTarget.AccountReadingMailSettings(account)) to "account_settings_show_pictures_label"
                    "dropdown-debug" -> launch(FeatureLauncherTarget.SecretDebugSettingsNotification) to "debug_settings_notifications_system_notification"
                    "dropdown-server" -> launch(FeatureLauncherTarget.AccountEditIncomingSettings(account)) to "account_server_settings_security_label"
                    else -> error("Unsupported dropdown fixture")
                }
                val original = PostRemoveNavigation.ReturnToMessageList.name
                if (externalOwnerFixture) choosePostRemove(original)
                val host = IsolatedVisualDisplay.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                fun label(key: String) = host.getString(host.resources.getIdentifier(key, "string", host.packageName)
                    .also { check(it != 0) })
                val capture = WindowCapture(instrumentation, { listOf(account.toString()) }, session::assertOwnedAccountsOnly)
                val fixture = AnchoredChoiceFixture(host, capture)
                if (externalOwnerFixture) {
                    val external = PostRemoveNavigation.ShowNextMessage.name
                    fixture.exerciseExternalOwnerChange(
                        label = label(titleKey),
                        originalLabel = label("general_settings_post_remove_action_return_to_list"),
                        stagedLabel = label("general_settings_post_remove_action_show_previous_message"),
                        externalLabel = label("general_settings_post_remove_action_show_next_message"),
                        readValue = { settings.getConfig().interaction.messageViewPostRemoveNavigation },
                        originalValue = original,
                        stagedValue = PostRemoveNavigation.ShowPreviousMessage.name,
                        externalValue = external,
                        changeOwner = ::choosePostRemove,
                    )
                    return@runIfRequested
                }
                val manager = GlobalContext.get().get<LegacyAccountManager>()
                fun persistedAccount() = checkNotNull(manager.findById(account))
                val read: (() -> String)? = when (id) {
                    "dropdown-general" -> ({ settings.getConfig().interaction.messageViewPostRemoveNavigation })
                    "dropdown-account" -> ({ persistedAccount().remoteSearchNumResults.toString() })
                    "dropdown-reading" -> ({ persistedAccount().showPictures.name })
                    else -> null
                }
                fixture.exercise(label(titleKey), id, read)
            }
        } finally {
            try {
                if ((id == "dropdown-general" || externalOwnerFixture) &&
                    settings.getConfig().interaction.messageViewPostRemoveNavigation != prior
                ) {
                    session.assertOwnedAccountsOnly()
                    choosePostRemove(prior)
                }
            } finally {
                session.close()
            }
        }
    }
}
