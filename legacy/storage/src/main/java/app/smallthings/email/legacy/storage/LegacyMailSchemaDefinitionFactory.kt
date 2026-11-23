package app.smallthings.email.legacy.storage

import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.mailstore.SchemaDefinitionFactory

class LegacyMailSchemaDefinitionFactory : SchemaDefinitionFactory {
    override fun createSchemaDefinition(): LockableDatabase.SchemaDefinition {
        return StoreSchemaDefinition()
    }
}
