package app.smallthings.email.legacy

import app.smallthings.email.compat.feature.account.oauth.featureAccountOAuthModule
import app.smallthings.email.compat.feature.launcher.di.featureLauncherModule
import app.smallthings.email.compat.legacy.ui.folder.uiFolderModule
import app.smallthings.email.legacy.activity.activityModule
import app.smallthings.email.legacy.activity.setup.setUpModule
import app.smallthings.email.legacy.contacts.contactsModule
import app.smallthings.email.legacy.ui.account.accountUiModule
import app.smallthings.email.legacy.ui.base.uiBaseModule
import app.smallthings.email.legacy.ui.choosefolder.chooseFolderUiModule
import app.smallthings.email.legacy.ui.compose.composeModule
import app.smallthings.email.legacy.ui.endtoend.endToEndUiModule
import app.smallthings.email.legacy.ui.folders.foldersUiModule
import app.smallthings.email.legacy.ui.identity.identityUiModule
import app.smallthings.email.legacy.ui.managefolders.manageFoldersUiModule
import app.smallthings.email.legacy.ui.messagedetails.messageDetailsUiModule
import app.smallthings.email.legacy.ui.messagelist.messageListUiModule
import app.smallthings.email.legacy.ui.messagesource.messageSourceModule
import app.smallthings.email.legacy.ui.messageview.messageViewUiModule
import app.smallthings.email.legacy.ui.settings.settingsUiModule
import app.smallthings.email.legacy.ui.uiModule
import app.smallthings.email.legacy.view.viewModule

val legacyUiModules = listOf(
    featureAccountOAuthModule,
    uiBaseModule,
    activityModule,
    uiModule,
    uiFolderModule,
    settingsUiModule,
    endToEndUiModule,
    foldersUiModule,
    messageListUiModule,
    manageFoldersUiModule,
    chooseFolderUiModule,
    contactsModule,
    composeModule,
    viewModule,
    messageSourceModule,
    accountUiModule,
    messageDetailsUiModule,
    messageViewUiModule,
    identityUiModule,
    featureLauncherModule,
    setUpModule,
)
