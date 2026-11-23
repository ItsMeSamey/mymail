package app.smallthings.email.feature.mail.database.globaldb.migration.internal

import app.smallthings.email.feature.mail.storage.globaldb.migration.AppMigrationState
import app.smallthings.email.feature.mail.storage.globaldb.migration.AppMigrationStateRepository

class FakeAppMigrationStateRepository(
    private var currentState: AppMigrationState = AppMigrationState.NotStarted,
) : AppMigrationStateRepository {
    override suspend fun get(): AppMigrationState = currentState

    override suspend fun update(state: AppMigrationState) {
        currentState = state
    }
}
