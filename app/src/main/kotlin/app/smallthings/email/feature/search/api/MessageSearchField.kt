package app.smallthings.email.feature.search.legacy.api

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.search.legacy.SearchConditionTreeNode
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

/**
 * Represents a field that can be searched in messages.
 * Each enum value corresponds to a specific message attribute that can be used in search queries.
 *
 * @property fieldName The name of the database column associated with this search field.
 * @property fieldType The type of the search field, which determines how it can be queried.
 * @property customQueryTemplate An optional custom query template for fields that require special handling.
 */
@Serializable
enum class MessageSearchField(
    override val fieldName: String,
    override val fieldType: SearchFieldType,
    override val customQueryTemplate: String? = null,
) : SearchField {
    CC("cc_list", SearchFieldType.TEXT),
    DATE("date", SearchFieldType.NUMBER),
    FLAG("flags", SearchFieldType.TEXT),
    ID("id", SearchFieldType.NUMBER),
    SENDER("sender_list", SearchFieldType.TEXT),
    SUBJECT("subject", SearchFieldType.TEXT),
    UID("uid", SearchFieldType.TEXT),
    TO("to_list", SearchFieldType.TEXT),
    FOLDER("folder_id", SearchFieldType.NUMBER),
    BCC("bcc_list", SearchFieldType.TEXT),
    REPLY_TO("reply_to_list", SearchFieldType.TEXT),
    MESSAGE_CONTENTS(
        fieldName = "message_contents",
        fieldType = SearchFieldType.CUSTOM,
        customQueryTemplate = "messages.id IN (SELECT docid FROM messages_fulltext WHERE fulltext MATCH ?)",
    ),
    ATTACHMENT_COUNT("attachment_count", SearchFieldType.NUMBER),
    DELETED("deleted", SearchFieldType.NUMBER),
    THREAD_ID("threads.root", SearchFieldType.NUMBER),
    INTEGRATE("integrate", SearchFieldType.NUMBER),
    NEW_MESSAGE("new_message", SearchFieldType.NUMBER),
    READ("read", SearchFieldType.NUMBER),
    FLAGGED("flagged", SearchFieldType.NUMBER),
    VISIBLE("visible", SearchFieldType.NUMBER),
}

/**
 * Represents a search specification that defines the accounts and conditions
 * for searching messages.
 *
 * This interface is used to encapsulate the details of a search operation,
 * including which accounts to search and the conditions that must be met
 * for messages to be included in the search results.
 */
interface MessageSearchSpecification {
    /**
     * Get all the uuids of accounts this search acts on.
     * @return Set of uuids.
     */
    val accountIds: Set<AccountId>

    /**
     * Returns the root node of the condition tree accompanying
     * the search.
     *
     * @return Root node of conditions tree.
     */
    val conditions: SearchConditionTreeNode
}

/**
 * Represents the attributes that can be used to match search conditions.
 */
@Serializable
enum class SearchAttribute {
    /**
     * The value must be contained within the field.
     */
    CONTAINS,

    /**
     * The value must be equal with the field.
     */
    EQUALS,

    /**
     * The value must not be equal with the field.
     */
    NOT_EQUALS,
}

/**
 * Represents a search condition describing what to search for in a specific field
 * and how to match it using an attribute.
 *
 * @param field The field to search in (e.g., subject, sender, date)
 * @param attribute The attribute to apply to the field (e.g., contains, equals, starts with)
 * @param value The value to match against the field and attribute
 */
@Serializable
data class SearchCondition(
    @JvmField
    @Contextual
    val field: SearchField,

    @JvmField
    val attribute: SearchAttribute,

    @JvmField
    val value: String,
)

/**
 * Represents a field that can be searched.
 */
interface SearchField {
    /**
     * The name of the field.
     */
    val fieldName: String

    /**
     * The type of the field.
     */
    val fieldType: SearchFieldType

    /**
     * An optional custom query template for this field.
     * This can be used to define how the field should be queried in a custom way.
     *
     * Only applicable for fields with [SearchFieldType.CUSTOM].
     */
    val customQueryTemplate: String?
}

/**
 * Represents the type of a search field.
 *
 * This enum defines the different types of fields that can be used in a search operation.
 * Each type corresponds to a specific kind of data that the field can hold.
 */
@Serializable
enum class SearchFieldType {
    /**
     * Represents a field that contains text.
     */
    TEXT,

    /**
     * Represents a field that contains numeric values.
     */
    NUMBER,

    /**
     * Represents a field that contains custom search capabilities.
     */
    CUSTOM,
}
