package aletheia.webserver

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** JSON shapes of the navigation API (`/api/v1`). */

@Serializable
enum class StatementKind { RootContext, Context, UnfoldingContext, Assumption, Declaration, Specialization }

@Serializable
enum class SignatureStatusDto { NotValid, Valid, Dependencies, Proof }

/** A link to another statement. */
@Serializable
data class Ref(val uuid: String, val identifier: String?)

/**
 * A term as text, plus the statements its free variables refer to, so a
 * client can turn the identifiers appearing in [text] into links.
 */
@Serializable
data class TermDoc(val text: String, val refs: List<Ref>)

@Serializable
data class StatementSummary(
    val uuid: String,
    val kind: StatementKind,
    val identifier: String?,
    val hexRef: String,
    val term: TermDoc,
    val proved: Boolean,
    /** Null when the statement has no authority. */
    val signature: SignatureStatusDto?,
    /** Only for contexts: whether it has any statements inside. */
    val hasChildren: Boolean? = null,
)

@Serializable
data class StatementDetail(
    val summary: StatementSummary,
    /** Enclosing context; null for a root context. */
    val context: Ref?,
    // Context
    val consequent: TermDoc? = null,
    // Assumption
    val order: Int? = null,
    // Declaration
    val value: TermDoc? = null,
    val valueProof: Ref? = null,
    // Specialization
    val general: Ref? = null,
    val instance: TermDoc? = null,
    val instanceProof: Ref? = null,
    // UnfoldingContext
    val declaration: Ref? = null,
)

/** An entry of a context's (or the roots') child list. */
@Serializable
sealed interface Node {
    @Serializable
    @SerialName("statement")
    data class StatementNode(val statement: StatementSummary) : Node

    /** A namespace group: list its contents passing [prefix] as `?prefix=`. */
    @Serializable
    @SerialName("group")
    data class GroupNode(val prefix: String) : Node
}

@Serializable
data class Page<T>(val items: List<T>, val offset: Int, val hasMore: Boolean)

@Serializable
data class ErrorDto(val error: String, val message: String?)
