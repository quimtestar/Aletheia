package aletheia.webserver

import aletheia.gui.contextjtree.sorter.ContextGroupSorter
import aletheia.gui.contextjtree.sorter.ContextSorter
import aletheia.gui.contextjtree.sorter.GroupSorter
import aletheia.gui.contextjtree.sorter.RootGroupSorter
import aletheia.gui.contextjtree.sorter.Sorter
import aletheia.gui.contextjtree.sorter.SorterDependencyFilter
import aletheia.gui.contextjtree.sorter.StatementSorter
import aletheia.model.authority.StatementAuthority
import aletheia.model.identifier.Identifier
import aletheia.model.identifier.NodeNamespace.InvalidNameException
import aletheia.model.parameteridentification.ParameterIdentification
import aletheia.model.statement.Assumption
import aletheia.model.statement.Context
import aletheia.model.statement.Declaration
import aletheia.model.statement.RootContext
import aletheia.model.statement.Specialization
import aletheia.model.statement.Statement
import aletheia.model.statement.UnfoldingContext
import aletheia.model.term.IdentifiableVariableTerm
import aletheia.model.term.Term
import aletheia.persistence.PersistenceManager
import aletheia.persistence.Transaction
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

class NotFoundException(message: String) : RuntimeException(message)
class BadRequestException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Read-only navigation over the context tree. Every public method opens its
 * own short transaction and aborts it when done; methods block, so callers in
 * a coroutine should run them on [kotlinx.coroutines.Dispatchers.IO].
 */
class NavigationService(private val persistenceManager: PersistenceManager) {

    companion object {
        const val DEFAULT_LIMIT = 50
        const val MAX_LIMIT = 200

        /**
         * The names visible from each context searched, in name order, with
         * their lower-case form. Per persistence manager: it is read-only,
         * so they hold as long as it stays open; when it is closed and a new
         * one opened (the database changed), its names go with it.
         */
        private val searchNames =
            Collections.synchronizedMap(WeakHashMap<PersistenceManager, ConcurrentHashMap<UUID, List<Pair<Identifier, String>>>>())
    }

    fun roots(prefix: String?, offset: Int, limit: Int): Page<Node> = read { tx ->
        page(tx, RootGroupSorter(persistenceManager), prefix, offset, limit) { st ->
            st.parentVariableToIdentifier(tx)
        }
    }

    fun children(contextUuid: UUID, prefix: String?, offset: Int, limit: Int): Page<Node> = read { tx ->
        val context = persistenceManager.getStatement(tx, contextUuid) as? Context
            ?: throw NotFoundException("No context with uuid $contextUuid")
        // All the children share the same naming scope: compute it once.
        val names = context.variableToIdentifier(tx)
        page(tx, contextGroupSorter(tx, context), prefix, offset, limit) { names }
    }

    fun statement(uuid: UUID): StatementDetail = read { tx ->
        detail(tx, getStatement(tx, uuid))
    }

    /** From the root context down to the statement itself, both included. */
    fun path(uuid: UUID): List<StatementSummary> = read { tx ->
        getStatement(tx, uuid).statementPath(tx).map { summary(tx, it, it.parentVariableToIdentifier(tx)) }
    }

    /** Resolves an identifier as seen from inside a context (ancestors' identifiers included). */
    fun resolve(contextUuid: UUID, identifier: String): StatementSummary = read { tx ->
        val context = persistenceManager.getStatement(tx, contextUuid) as? Context
            ?: throw NotFoundException("No context with uuid $contextUuid")
        val st = context.identifierToStatement(tx)[parseIdentifier(identifier)]
            ?: throw NotFoundException("Identifier '$identifier' not found in context $contextUuid")
        summary(tx, st, st.parentVariableToIdentifier(tx))
    }

    // --- The context tree as the desktop GUI shows it ----------------------

    /** The top level of the tree: the root contexts, grouped. */
    fun treeRoots(prefix: String?, offset: Int, limit: Int): Page<TreeNode> = read { tx ->
        treePage(tx, RootGroupSorter(persistenceManager), null, prefix, offset, limit) { st ->
            st.parentVariableToIdentifier(tx)
        }
    }

    /**
     * A context's rows (or a group's in it, with [prefix]). The last page of a
     * context's own level ends with its consequent row, beyond [limit].
     */
    fun treeChildren(contextUuid: UUID, prefix: String?, offset: Int, limit: Int): Page<TreeNode> = read { tx ->
        val context = persistenceManager.getStatement(tx, contextUuid) as? Context
            ?: throw NotFoundException("No context with uuid $contextUuid")
        val names = context.variableToIdentifier(tx)
        treePage(tx, contextGroupSorter(tx, context), context, prefix, offset, limit) { names }
    }

    /** The rows to expand, from the top level, to reach a statement's row (which is the last step). */
    fun treePath(uuid: UUID): List<TreeStep> = read { tx ->
        val statement = getStatement(tx, uuid)
        val path = statement.statementPath(tx)
        val steps = ArrayList<TreeStep>()
        var level: GroupSorter<*> = RootGroupSorter(persistenceManager)
        for ((i, st) in path.withIndex()) {
            val sorter = level.getByStatementDeep(tx, st)
                ?: throw NotFoundException("Statement ${st.uuid} not reachable in the tree")
            val groups = ArrayList<String>()
            var group: GroupSorter<*>? = sorter.group
            while (group != null && group != level) {
                groups += group.prefix.qualifiedName()
                group = group.group
            }
            groups.asReversed().forEach { steps += TreeStep(group = it) }
            steps += TreeStep(statement = st.uuid.toString())
            if (i < path.size - 1)
                level = (sorter as? ContextSorter ?: throw NotFoundException("Statement ${st.uuid} is not a context"))
                    .makeContextGroupSorter()
        }
        steps
    }

    /**
     * One level of a context's catalog: the namespaces under [prefix] (the
     * top level if null) among the identifiers visible from the context.
     */
    fun catalog(contextUuid: UUID, prefix: String?, offset: Int, limit: Int): Page<CatalogRow> = read { tx ->
        if (offset < 0) throw BadRequestException("offset must be >= 0")
        if (limit !in 1..MAX_LIMIT) throw BadRequestException("limit must be in 1..$MAX_LIMIT")
        val context = persistenceManager.getStatement(tx, contextUuid) as? Context
            ?: throw NotFoundException("No context with uuid $contextUuid")
        val catalog = if (prefix == null) context.catalog() else context.catalog(parseIdentifier(prefix))
        val renderer = TreeRenderer(persistenceManager, tx)
        val items = ArrayList<CatalogRow>()
        var hasMore = false
        var index = 0
        for (sub in catalog.subCatalogs(tx)) {
            if (index++ < offset) continue
            if (items.size == limit) {
                hasMore = true
                break
            }
            val st = sub.statement(tx)
            items += CatalogRow(
                prefix = sub.prefix().qualifiedName(),
                statement = st?.uuid?.toString(),
                hasChildren = !sub.subCatalogs(tx).isEmpty(),
                spans = renderer.catalog(sub, st),
            )
        }
        Page(items, offset, hasMore)
    }

    /**
     * The statements whose names, visible from a context (as in its catalog),
     * contain [query], ignoring case. Names starting with it come first, then
     * those with a segment starting with it, then the rest; each in name order.
     */
    fun search(contextUuid: UUID, query: String, limit: Int): List<SearchHit> = read { tx ->
        if (limit !in 1..MAX_LIMIT) throw BadRequestException("limit must be in 1..$MAX_LIMIT")
        val q = query.trim().lowercase()
        if (q.isEmpty()) return@read emptyList()
        val context = persistenceManager.getStatement(tx, contextUuid) as? Context
            ?: throw NotFoundException("No context with uuid $contextUuid")
        // Ranks 0 (prefix), 1 (segment prefix) and 2 (substring): at most
        // [limit] of each, as the map is in name order.
        val names = searchNames.computeIfAbsent(persistenceManager) { ConcurrentHashMap() }
            .computeIfAbsent(contextUuid) {
                // Only the names (a scan of the keys); statements are read just for the hits.
                context.identifierToStatement(tx).keys.iterator().use { ids ->
                    ids.asSequence().map { it to it.qualifiedName().lowercase() }.toList()
                }
            }
        val ranked = List(3) { ArrayList<Identifier>() }
        for ((id, lower) in names) {
            val rank = when {
                lower.startsWith(q) -> 0
                lower.contains(".$q") -> 1
                lower.contains(q) -> 2
                else -> continue
            }
            if (ranked[rank].size < limit) ranked[rank] += id
            if (ranked[0].size >= limit) break
        }
        val map = context.identifierToStatement(tx)
        val renderer = TreeRenderer(persistenceManager, tx)
        ranked.flatten().take(limit).mapNotNull { id ->
            val st = map[id] ?: return@mapNotNull null
            val name = id.qualifiedName()
            SearchHit(name, st.uuid.toString(), renderer.searchHit(name, st))
        }
    }

    // ---------------------------------------------------------------------

    private fun <T> read(block: (Transaction) -> T): T =
        persistenceManager.beginTransaction().use(block)

    private fun getStatement(tx: Transaction, uuid: UUID): Statement =
        persistenceManager.getStatement(tx, uuid) ?: throw NotFoundException("No statement with uuid $uuid")

    /**
     * The group sorter listing a context's statements, reached the way the
     * GUI does it: descending from the root group sorter along the context's
     * statement path (the sorters offer no public way to start mid-tree).
     */
    private fun contextGroupSorter(tx: Transaction, context: Context): ContextGroupSorter {
        var group: GroupSorter<*> = RootGroupSorter(persistenceManager)
        var result: ContextGroupSorter? = null
        for (st in context.statementPath(tx)) {
            val sorter = group.getByStatementDeep(tx, st) as? ContextSorter
                ?: throw NotFoundException("Context ${context.uuid} not reachable from the root contexts")
            result = sorter.makeContextGroupSorter()
            group = result
        }
        return result ?: throw NotFoundException("Context ${context.uuid} has an empty statement path")
    }

    private fun parseIdentifier(s: String): Identifier =
        try {
            Identifier.parse(s)
        } catch (e: InvalidNameException) {
            throw BadRequestException("Invalid identifier '$s'", e)
        }

    /**
     * Lists one level of the tree the same way the desktop GUI does: the
     * assumptions, then the identified statements grouped by namespace, then
     * the unidentified ones.
     */
    private fun page(
        tx: Transaction,
        top: GroupSorter<*>,
        prefix: String?,
        offset: Int,
        limit: Int,
        namesFor: (Statement) -> Map<IdentifiableVariableTerm, Identifier>,
    ): Page<Node> {
        if (offset < 0) throw BadRequestException("offset must be >= 0")
        if (limit !in 1..MAX_LIMIT) throw BadRequestException("limit must be in 1..$MAX_LIMIT")
        val group: GroupSorter<*> = if (prefix == null) top else {
            when (val found = top.findByPrefix(tx, parseIdentifier(prefix))) {
                is GroupSorter<*> -> found
                else -> throw NotFoundException("No group with prefix '$prefix'")
            }
        }
        val items = ArrayList<Node>()
        var hasMore = false
        val iterator = group.iterable(tx).iterator()
        try {
            var skipped = 0
            while (skipped < offset && iterator.hasNext()) {
                val _ = iterator.next()
                skipped++
            }
            while (iterator.hasNext()) {
                val sorter: Sorter = iterator.next()
                if (items.size == limit) {
                    hasMore = true
                    break
                }
                items += when (sorter) {
                    is GroupSorter<*> -> Node.GroupNode(sorter.prefix.qualifiedName())
                    is StatementSorter -> {
                        val st = sorter.getStatement(tx)
                            ?: continue // deleted since the iterator was opened
                        Node.StatementNode(summary(tx, st, namesFor(st)))
                    }
                    else -> error("Unexpected sorter ${sorter.javaClass}")
                }
            }
        } finally {
            iterator.close()
        }
        return Page(items, offset, hasMore)
    }

    private fun findGroup(tx: Transaction, top: GroupSorter<*>, prefix: String?): GroupSorter<*> =
        if (prefix == null) top else {
            when (val found = top.findByPrefix(tx, parseIdentifier(prefix))) {
                is GroupSorter<*> -> found
                else -> throw NotFoundException("No group with prefix '$prefix'")
            }
        }

    /**
     * One level of the tree in the GUI's order: the group's sorters passed
     * through [SorterDependencyFilter], as `GroupSorterContextJTreeNode` does.
     */
    private fun treePage(
        tx: Transaction,
        top: GroupSorter<*>,
        context: Context?,
        prefix: String?,
        offset: Int,
        limit: Int,
        namesFor: (Statement) -> Map<IdentifiableVariableTerm, Identifier>,
    ): Page<TreeNode> {
        if (offset < 0) throw BadRequestException("offset must be >= 0")
        if (limit !in 1..MAX_LIMIT) throw BadRequestException("limit must be in 1..$MAX_LIMIT")
        val group = findGroup(tx, top, prefix)
        val buffered = ArrayList<Sorter>()
        val iterator = group.iterable(tx).iterator()
        try {
            while (iterator.hasNext()) buffered += iterator.next()
        } finally {
            iterator.close()
        }
        val sorters = SorterDependencyFilter(buffered, tx).toList()
        val renderer = TreeRenderer(persistenceManager, tx)
        val end = minOf(sorters.size, offset.toLong().plus(limit).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        val items = ArrayList<TreeNode>()
        for (i in offset until end) {
            items += when (val sorter = sorters[i]) {
                is GroupSorter<*> -> {
                    val st = sorter.getStatement(tx)
                    TreeNode.GroupRow(
                        prefix = sorter.prefix.qualifiedName(),
                        statement = st?.uuid?.toString(),
                        collapsed = renderer.groupCollapsed(sorter, st, st?.let(namesFor)),
                        expanded = renderer.groupExpanded(sorter),
                    )
                }
                is StatementSorter -> {
                    val st = sorter.getStatement(tx) ?: continue // deleted meanwhile
                    TreeNode.StatementRow(st.uuid.toString(), st is Context, renderer.statement(st, namesFor(st)))
                }
                else -> error("Unexpected sorter ${sorter.javaClass}")
            }
        }
        val hasMore = end < sorters.size
        if (!hasMore && context != null && prefix == null)
            items += TreeNode.ConsequentRow(context.uuid.toString(), renderer.consequent(context))
        return Page(items, offset, hasMore)
    }

    private fun kind(st: Statement): StatementKind = when (st) {
        is RootContext -> StatementKind.RootContext
        is UnfoldingContext -> StatementKind.UnfoldingContext
        is Context -> StatementKind.Context
        is Assumption -> StatementKind.Assumption
        is Declaration -> StatementKind.Declaration
        is Specialization -> StatementKind.Specialization
        else -> error("Unknown statement class ${st.javaClass}")
    }

    private fun signature(tx: Transaction, st: Statement): SignatureStatusDto? =
        when (st.getAuthority(tx)?.signatureStatus()) {
            null -> null
            StatementAuthority.SignatureStatus.NotValid -> SignatureStatusDto.NotValid
            StatementAuthority.SignatureStatus.Valid -> SignatureStatusDto.Valid
            StatementAuthority.SignatureStatus.Dependencies -> SignatureStatusDto.Dependencies
            StatementAuthority.SignatureStatus.Proof -> SignatureStatusDto.Proof
        }

    private fun termDoc(
        term: Term,
        names: Map<IdentifiableVariableTerm, Identifier>,
        parameterIdentification: ParameterIdentification?,
    ): TermDoc {
        val refs = term.freeVariables()
            .filterIsInstance<IdentifiableVariableTerm>()
            .map { Ref(it.uuid.toString(), names[it]?.qualifiedName()) }
            .sortedWith(compareBy(nullsLast()) { it: Ref -> it.identifier }.thenBy { it.uuid })
        return TermDoc(term.toString(names, parameterIdentification), refs)
    }

    private fun ref(tx: Transaction, st: Statement?): Ref? =
        st?.let { Ref(it.uuid.toString(), it.identifier(tx)?.qualifiedName()) }

    private fun summary(tx: Transaction, st: Statement, names: Map<IdentifiableVariableTerm, Identifier>) =
        StatementSummary(
            uuid = st.uuid.toString(),
            kind = kind(st),
            identifier = st.identifier?.qualifiedName(),
            hexRef = st.hexRef(),
            term = termDoc(st.term, names, st.termParameterIdentification),
            proved = st.isProved,
            signature = signature(tx, st),
            hasChildren = (st as? Context)?.let { !it.localSortedStatements(tx).isEmpty() },
        )

    private fun detail(tx: Transaction, st: Statement): StatementDetail {
        val names = st.parentVariableToIdentifier(tx)
        val base = StatementDetail(
            summary = summary(tx, st, names),
            context = if (st is RootContext) null else ref(tx, st.getContext(tx)),
        )
        return when (st) {
            is UnfoldingContext -> base.copy(
                consequent = termDoc(st.consequent, st.variableToIdentifier(tx), st.consequentParameterIdentification(tx)),
                declaration = ref(tx, st.getDeclaration(tx)),
            )
            is Context -> base.copy(
                consequent = termDoc(st.consequent, st.variableToIdentifier(tx), st.consequentParameterIdentification(tx)),
            )
            is Assumption -> base.copy(order = st.order)
            is Declaration -> base.copy(
                value = termDoc(st.value, names, st.valueParameterIdentification),
                valueProof = ref(tx, st.getValueProof(tx)),
            )
            is Specialization -> base.copy(
                general = ref(tx, st.getGeneral(tx)),
                instance = termDoc(st.instance, names, st.instanceParameterIdentification),
                instanceProof = ref(tx, st.getInstanceProof(tx)),
            )
            else -> base
        }
    }
}
