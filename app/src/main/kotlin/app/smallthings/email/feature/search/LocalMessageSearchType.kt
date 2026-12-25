package app.smallthings.email.feature.search.legacy

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import app.smallthings.email.feature.search.legacy.api.SearchCondition
import app.smallthings.email.feature.search.legacy.api.SearchFieldType
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder

/**
 * The type of a [LocalMessageSearch], defining how the search is bound to accounts and folders.
 */
@Serializable
sealed interface LocalMessageSearchType {
    /**
     * A search bound to a single account, spanning 1..n folders and the criteria defined in the search.
     */
    @Serializable
    @SerialName("account")
    data object Account : LocalMessageSearchType

    /**
     * The list of new messages, e.g. opened from a notification.
     *
     * This is always bound to a single account (see [LocalMessageSearch.id]). A cross-account variant should be
     * modeled as a unified search, e.g. `Unified(UnifiedFolderSelection.NewMessages)`.
     */
    @Serializable
    @SerialName("new_messages")
    data object NewMessages : LocalMessageSearchType

    /**
     * A search across accounts, made of 1 account → 1 folder relations.
     *
     * The folder of each account is resolved when the search runs, see [LocalMessageSearch.conditionsForAccount].
     */
    @Serializable
    @SerialName("unified")
    data class Unified(val folder: UnifiedFolderSelection) : LocalMessageSearchType
}

/**
 * Selects the folder of each account that is part of a [LocalMessageSearchType.Unified] search.
 */
@Serializable
sealed interface UnifiedFolderSelection {
    /**
     * The special folder with the given [role] in each account.
     */
    @Serializable
    @SerialName("special")
    data class Special(val role: FolderRole) : UnifiedFolderSelection
}

/**
 * Serializer for [LocalMessageSearchType] that falls back to [LocalMessageSearchType.Account] for unknown values.
 */
internal object LocalMessageSearchTypeSerializer : KSerializer<LocalMessageSearchType> {
    private val delegate = LocalMessageSearchType.serializer()

    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(encoder: Encoder, value: LocalMessageSearchType) {
        val jsonEncoder = encoder as? JsonEncoder ?: return delegate.serialize(encoder, value)
        jsonEncoder.encodeJsonElement(jsonEncoder.json.encodeToJsonElement(delegate, value))
    }

    override fun deserialize(decoder: Decoder): LocalMessageSearchType {
        val jsonDecoder = decoder as? JsonDecoder ?: return delegate.deserialize(decoder)
        val element = jsonDecoder.decodeJsonElement()
        return try {
            jsonDecoder.json.decodeFromJsonElement(delegate, element)
        } catch (_: SerializationException) {
            LocalMessageSearchType.Account
        }
    }
}

/**
 * This class is basically a wrapper around a LocalSearch. It allows to expose it as an account.
 * This is a meta-account containing all the messages that match the search.
 */
class SearchAccount(
    val id: AccountId,
    search: LocalMessageSearch,
    val name: String,
    val email: String,
) {
    val relatedSearch: LocalMessageSearch = search

    companion object {
        @JvmStatic
        fun createUnifiedInboxSearch(
            title: String,
            detail: String,
        ): SearchAccount {
            val tmpSearch = LocalMessageSearch.createUnifiedSearch(FolderRole.INBOX)

            return SearchAccount(
                id = UnifiedAccountId,
                search = tmpSearch,
                name = title,
                email = detail,
            )
        }
    }
}

/**
 * Represents a node in a boolean expression tree for evaluating search conditions.
 *
 * This tree is used to construct logical queries by combining simple {@link SearchCondition}
 * leaf nodes using logical operators: AND, OR, and NOT.
 *
 * The tree consists of:
 *  - Leaf nodes with `operator == CONDITION`, containing a single {@link SearchCondition}
 *  - Internal nodes with `operator == AND` or `OR`, referencing two child nodes
 *  - Unary nodes with `operator == NOT`, referencing one child node (`left`)
 *
 * The tree supports immutable construction via the {@link Builder} class.
 *
 * Example tree:
 *
 *             OR
 *            /  \
 *         NOT   CONDITION(subject contains "invoice")
 *          |
 *        AND
 *       /   \
 *      A    B
 *
 * Where:
 * - A = CONDITION(from CONTAINS "bob@example.com")
 * - B = CONDITION(to CONTAINS "alice@example.com")
 *
 * Represents logic:
 *   NOT (from CONTAINS "bob@example.com" AND to CONTAINS "alice@example.com")
 *   OR subject CONTAINS "invoice"
 *
 * Use `getLeafSet()` to extract all base conditions for analysis or UI rendering.
 *
 * Example usage (Kotlin):
 *
 * ```kotlin
 * val tree = SearchConditionTreeNode.Builder(conditionA)
 *    .and(conditionB)
 *    .not()
 *    .or(conditionC)
 *    .build()
 * ```
 *
 * This would produce: ((NOT (A AND B)) OR C)
 *
 * @see SearchCondition
 * @see LocalMessageSearch
 */
@Serializable
class SearchConditionTreeNode private constructor(
    val operator: Operator,
    val condition: SearchCondition? = null,
    var left: SearchConditionTreeNode? = null,
    var right: SearchConditionTreeNode? = null,
) {

    @Serializable
    enum class Operator {
        AND,
        NOT,
        OR,
        CONDITION,
    }

    fun getLeafSet(): Set<SearchConditionTreeNode> {
        val leafSet = mutableSetOf<SearchConditionTreeNode>()
        collectLeaves(this, leafSet)
        return leafSet
    }

    private fun collectLeaves(node: SearchConditionTreeNode?, leafSet: MutableSet<SearchConditionTreeNode>) {
        if (node == null) return

        when (node.operator) {
            Operator.CONDITION -> leafSet.add(node)

            Operator.NOT -> {
                // Unary: only traverse left
                collectLeaves(node.left, leafSet)
            }

            Operator.AND, Operator.OR -> {
                collectLeaves(node.left, leafSet)
                collectLeaves(node.right, leafSet)
            }
        }
    }

    override fun toString(): String {
        return when (operator) {
            Operator.AND, Operator.OR -> {
                val leftStr = left?.toString() ?: "null"
                val rightStr = right?.toString() ?: "null"
                "($leftStr ${operator.name} $rightStr)"
            }

            Operator.CONDITION -> condition.toString()

            Operator.NOT -> "(NOT ${left?.toString() ?: "null"})"
        }
    }

    class Builder(
        private var root: SearchConditionTreeNode,
    ) {
        constructor(condition: SearchCondition) : this(SearchConditionTreeNode(Operator.CONDITION, condition))

        private fun validateCondition(condition: SearchCondition) {
            if (condition.field.fieldType == SearchFieldType.CUSTOM &&
                condition.attribute != SearchAttribute.CONTAINS
            ) {
                error("Custom fields can only be used with the CONTAINS attribute")
            }
        }

        private fun validateTree(node: SearchConditionTreeNode?) {
            if (node == null) return

            if (node.operator == Operator.CONDITION) {
                if (node.condition == null) {
                    error("CONDITION nodes must have a condition")
                }
                validateCondition(node.condition)
            } else {
                validateTree(node.left)
                validateTree(node.right)
            }
        }

        fun and(condition: SearchCondition): Builder {
            validateCondition(condition)
            return and(SearchConditionTreeNode(Operator.CONDITION, condition))
        }

        fun and(node: SearchConditionTreeNode): Builder {
            validateTree(node)
            root = SearchConditionTreeNode(
                operator = Operator.AND,
                left = root,
                right = node,
            )
            return this
        }

        fun not(): Builder {
            root = SearchConditionTreeNode(
                operator = Operator.NOT,
                left = root,
            )
            return this
        }

        fun or(condition: SearchCondition): Builder {
            validateCondition(condition)
            return or(SearchConditionTreeNode(Operator.CONDITION, condition))
        }

        fun or(node: SearchConditionTreeNode): Builder {
            validateTree(node)
            root = SearchConditionTreeNode(
                operator = Operator.OR,
                left = root,
                right = node,
            )
            return this
        }

        fun build(): SearchConditionTreeNode {
            return root
        }
    }
}
