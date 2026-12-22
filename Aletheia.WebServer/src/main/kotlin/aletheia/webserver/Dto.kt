package aletheia.webserver

import aletheia.version.VersionManager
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

/**
 * A piece of a tree row as the desktop GUI draws it: text [t], style classes
 * [c] (see [TreeRenderer]) and, for references, the uuid [r] of the statement
 * referred to (absent if it could not be found).
 */
@Serializable
data class Span(val t: String, val c: String? = null, val r: String? = null)

/** A row of the context tree, as `ContextJTree` shows it (`/api/v1/tree`). */
@Serializable
sealed interface TreeNode {
    /** A statement; contexts can be expanded (their children end with a [Consequent]). */
    @Serializable
    @SerialName("statement")
    data class StatementRow(val uuid: String, val context: Boolean, val spans: List<Span>) : TreeNode

    /**
     * A namespace group: list its contents passing [prefix] as `?prefix=`.
     * [statement] is the statement named after the group, if any, which the
     * collapsed row stands for.
     */
    @Serializable
    @SerialName("group")
    data class GroupRow(
        val prefix: String,
        val statement: String?,
        val collapsed: List<Span>,
        val expanded: List<Span>,
    ) : TreeNode

    /** A context's consequent and solvers, its last child. */
    @Serializable
    @SerialName("consequent")
    data class ConsequentRow(val context: String, val spans: List<Span>) : TreeNode
}

/**
 * A row of a context's catalog, as `CatalogJTree` shows it: a namespace
 * [prefix], the [statement] named so (if any), and whether it has
 * sub-namespaces (list them passing [prefix] as `?prefix=`).
 */
@Serializable
data class CatalogRow(val prefix: String, val statement: String?, val hasChildren: Boolean, val spans: List<Span>)

/**
 * A statement whose name, visible from a context, matches a search: its
 * qualified [name], [statement] uuid and the row as the catalog would draw it.
 */
@Serializable
data class SearchHit(val name: String, val statement: String, val spans: List<Span>)

/** What the web client needs to know from the server's configuration. */
@Serializable
data class ClientConfig(
    /** The context whose catalog is shown next to the tree; null: no catalog. */
    val catalogContext: String? = null,
    /** The server's version, as the GUI's Help/About shows it (git describe). */
    val version: String = VersionManager.getVersion(),
)

/** A step of the way down the tree to a statement: a group or a statement row. */
@Serializable
data class TreeStep(val group: String? = null, val statement: String? = null)

@Serializable
data class Page<T>(val items: List<T>, val offset: Int, val hasMore: Boolean)

@Serializable
data class ErrorDto(val error: String, val message: String?)
