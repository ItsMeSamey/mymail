package app.smallthings.email.legacy.mailstore

import app.smallthings.email.legacy.mailstore.LockableDatabase.SchemaDefinition

interface SchemaDefinitionFactory {
    fun createSchemaDefinition(): SchemaDefinition
}
