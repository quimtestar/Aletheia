package aletheia.webserver

import aletheia.gui.contextjtree.sorter.GroupSorter
import aletheia.model.catalog.SubCatalog
import aletheia.model.authority.StatementAuthority
import aletheia.model.identifier.Identifier
import aletheia.model.local.ContextLocal
import aletheia.model.parameteridentification.CompositionParameterIdentification
import aletheia.model.parameteridentification.FunctionParameterIdentification
import aletheia.model.parameteridentification.ParameterIdentification
import aletheia.model.statement.Assumption
import aletheia.model.statement.Context
import aletheia.model.statement.Declaration
import aletheia.model.statement.RootContext
import aletheia.model.statement.Specialization
import aletheia.model.statement.Statement
import aletheia.model.statement.UnfoldingContext
import aletheia.model.term.CompositionTerm
import aletheia.model.term.FoldingCastTypeTerm
import aletheia.model.term.FunctionTerm
import aletheia.model.term.IdentifiableVariableTerm
import aletheia.model.term.ParameterVariableTerm
import aletheia.model.term.ProjectedCastTypeTerm
import aletheia.model.term.ProjectionTerm
import aletheia.model.term.TauTerm
import aletheia.model.term.Term
import aletheia.model.term.UnprojectedCastTypeTerm
import aletheia.model.term.VariableTerm
import aletheia.persistence.PersistenceManager
import aletheia.persistence.Transaction
import aletheia.utilities.collections.CombinedMap

/**
 * Produces the rows of the context tree as styled text spans, following the
 * desktop GUI's renderers (package `aletheia.gui.contextjtree.renderer` and
 * `AbstractPersistentRenderer.addTerm`) label by label, so that the web
 * client can draw them the way `ContextJTree` does.
 *
 * Span classes (see `style.css`): `b` bold, `i` italic, `id` an identifier
 * slot (as wide as the GUI's editable name field), `tick`, `q` (question
 * mark), `sig` (signature symbol), `sub` (subscription symbol), `grp` (group
 * sorter), `ts` (turnstile), `p`/`u` (proven/unproven label or reference),
 * `ref` (a clickable reference, the statement's uuid in [Span.r]).
 *
 * One instance per transaction: it caches the statements references point to.
 */
class TreeRenderer(private val persistenceManager: PersistenceManager, private val tx: Transaction) {

    private val referenced = HashMap<IdentifiableVariableTerm, Statement?>()

    private inner class Builder {
        val spans = ArrayList<Span>()
        var italic = false

        /** Whether references can be clicked (as in ContextJTree; not in CatalogJTree). */
        var linkRefs = true

        /** Spans before this index are not merged into (see [aside]). */
        private var barrier = 0

        fun text(t: String, vararg classes: String) {
            val c = (classes.toList() + if (italic) listOf("i") else emptyList()).joinToString(" ").ifEmpty { null }
            val last = spans.lastOrNull()
            if (last != null && spans.size > barrier && last.r == null && last.c == c && c?.contains("id") != true)
                spans[spans.size - 1] = last.copy(t = last.t + t)
            else
                spans += Span(t, c)
        }

        fun space(n: Int = 1) = text(" ".repeat(n))

        fun ref(variableToIdentifier: Map<out VariableTerm, Identifier>?, variable: IdentifiableVariableTerm) {
            val st = referenced.getOrPut(variable) { persistenceManager.statements(tx)[variable] }
            val linked = linkRefs && st != null
            val c = listOfNotNull(if (linked) "ref" else null, if (st != null && st.isProved) "p" else "u", if (italic) "i" else null)
            spans += Span(variable.toString(variableToIdentifier), c.joinToString(" "), if (linked) st.uuid.toString() else null)
        }

        // --- AbstractPersistentRenderer.addTerm and friends ---

        fun term(names: Map<IdentifiableVariableTerm, Identifier>, term: Term) = term(names, null, term)

        fun term(names: Map<IdentifiableVariableTerm, Identifier>, pi: ParameterIdentification?, term: Term) =
            term(names, term.parameterNumerator(), pi, null, term)

        fun term(
            names: Map<IdentifiableVariableTerm, Identifier>,
            numerator: Term.ParameterNumerator,
            pi: ParameterIdentification?,
            parameterNames: Map<ParameterVariableTerm, Identifier>?,
            term: Term,
        ) {
            when (term) {
                is ParameterVariableTerm -> text(term.toString(parameterNames, numerator))
                is IdentifiableVariableTerm -> ref(names, term)
                is CompositionTerm -> {
                    val cpi = pi as? CompositionParameterIdentification
                    term(names, numerator, cpi?.head, parameterNames, term.head)
                    space()
                    val nested = term.tail is CompositionTerm
                    if (nested) text("(")
                    term(names, numerator, cpi?.tail, parameterNames, term.tail)
                    if (nested) text(")")
                }
                is FunctionTerm -> function(names, numerator, pi, parameterNames, term)
                is TauTerm -> text("\u03a4", "b")
                is ProjectionTerm -> {
                    var t: Term = term
                    val stack = ArrayDeque<ParameterVariableTerm>()
                    while (t is ProjectionTerm) {
                        stack.addLast(t.function.parameter)
                        t = t.function.body
                    }
                    val n = stack.size
                    while (stack.isNotEmpty()) t = FunctionTerm(stack.removeLast(), t)
                    function(names, numerator, pi, parameterNames, t as FunctionTerm)
                    if (n <= 3) repeat(n) { text("*") } else text("*$n")
                }
                is ProjectedCastTypeTerm -> {
                    text("[")
                    term(names, numerator, pi, parameterNames, term.term)
                    text("]")
                }
                is UnprojectedCastTypeTerm -> {
                    text("{")
                    term(names, numerator, pi, parameterNames, term.term)
                    text("}")
                }
                is FoldingCastTypeTerm -> {
                    text("(")
                    term(names, numerator, pi, parameterNames, term.term)
                    text(":")
                    term(names, numerator, null, parameterNames, term.type)
                    space(); text("|"); space()
                    term(names, numerator, null, parameterNames, term.value)
                    space(); text("\u2190"); space()
                    ref(names, term.variable)
                    text(")")
                }
                else -> error("Unknown term class ${term.javaClass}")
            }
        }

        private fun function(
            names: Map<IdentifiableVariableTerm, Identifier>,
            numerator: Term.ParameterNumerator,
            functionPi: ParameterIdentification?,
            parameterNames: Map<ParameterVariableTerm, Identifier>?,
            functionTerm: FunctionTerm,
        ) {
            val local = HashMap<ParameterVariableTerm, Identifier>()
            val total: Map<ParameterVariableTerm, Identifier> =
                if (parameterNames == null) local else CombinedMap(local, parameterNames)
            text("<")
            var t: Term = functionTerm
            var pi = functionPi
            var first = true
            var numbered = 0
            while (t is FunctionTerm) {
                val parameter = t.parameter
                val body = t.body
                val fpi = pi as? FunctionParameterIdentification
                if (!first) {
                    text(";"); space()
                }
                // The parameter's type is rendered before the parameter is
                // numbered, but shown after it: build it aside.
                val typeSpans = aside { term(names, numerator, fpi?.domain, total, parameter.type) }
                if (body.isFreeVariable(parameter)) {
                    val id = fpi?.parameter
                    if (id == null) {
                        numerator.numberParameter(parameter)
                        numbered++
                    } else
                        local[parameter] = id
                    text(parameter.toString(local, numerator))
                    text(":")
                }
                typeSpans.forEach { append(it) }
                first = false
                t = body
                pi = fpi?.body
            }
            space(); text("\u2192"); space()
            term(names, numerator, pi, total, t)
            numerator.unNumberParameters(numbered)
            text(">")
        }

        private fun aside(block: () -> Unit): List<Span> {
            val mark = spans.size
            val saved = barrier
            barrier = mark
            try {
                block()
            } finally {
                barrier = saved
            }
            val taken = ArrayList(spans.subList(mark, spans.size))
            while (spans.size > mark) spans.removeAt(spans.size - 1)
            return taken
        }

        private fun append(s: Span) {
            val last = spans.lastOrNull()
            if (s.r == null && last != null && last.r == null && last.c == s.c && s.c?.contains("id") != true)
                spans[spans.size - 1] = last.copy(t = last.t + s.t)
            else
                spans += s
        }

        // --- StatementContextJTreeNodeRenderer ---

        /** Proof mark, signature status and subscription mark, then a space. */
        fun statementPrefix(st: Statement) {
            if (st.isProved) text("\u2713", "tick") else text("?", "b", "q")
            when (st.getAuthority(tx)?.signatureStatus()) {
                null -> space()
                StatementAuthority.SignatureStatus.NotValid -> text("\u25cb", "sig")
                StatementAuthority.SignatureStatus.Valid -> text("\u25d4", "sig")
                StatementAuthority.SignatureStatus.Dependencies -> text("\u25d1", "sig")
                StatementAuthority.SignatureStatus.Proof -> text("\u25cf", "sig")
            }
            val local = st.getLocal(tx)
            when {
                local == null -> space()
                local.isSubscribeProof -> text("\u2691", "sub")
                local is ContextLocal && local.isSubscribeStatements -> text("\u2690", "sub")
                else -> space()
            }
            space()
        }

        fun statementTerm(st: Statement, names: Map<IdentifiableVariableTerm, Identifier>) {
            text(":"); space()
            term(names, st.termParameterIdentification, st.term)
        }

        fun bracket(label: String, body: (() -> Unit)? = null) {
            space(); text("["); text(label)
            if (body != null) {
                text(":"); body()
            }
            text("]")
        }
    }

    /** A statement's row (`ProperStatementContextJTreeNodeRenderer` and subclasses). */
    fun statement(st: Statement, names: Map<IdentifiableVariableTerm, Identifier>): List<Span> {
        val b = Builder()
        b.statementPrefix(st)
        b.space()
        b.text(st.identifier(tx)?.toString() ?: st.variable.toString(), "id")
        b.statementTerm(st, names)
        b.italic = true
        when (st) {
            is Assumption -> b.bracket("Assumption") { b.text(st.order.toString()) }
            is Context -> {
                b.bracket("Context")
                when (st) {
                    is UnfoldingContext -> b.bracket("Unfolding") { b.term(names, st.getDeclaration(tx).variable) }
                    is RootContext -> b.bracket("Root")
                    else -> {}
                }
            }
            is Declaration -> b.bracket("Declaration") {
                b.term(names, st.valueParameterIdentification, st.value)
                val proof = st.getValueProof(tx).variable
                if (proof != st.value) {
                    b.space(); b.text("\u2248"); b.space(); b.term(names, proof)
                }
            }
            is Specialization -> b.bracket("Specialization") {
                b.term(names, st.getGeneral(tx).variable)
                b.space(); b.text("\u2190"); b.space()
                b.term(names, st.instanceParameterIdentification, st.instance)
                val proof = st.getInstanceProof(tx).variable
                if (proof != st.instance) {
                    b.space(); b.text("\u2248"); b.space(); b.term(names, proof)
                }
            }
            else -> {}
        }
        return b.spans
    }

    /** An expanded group's row (`GroupSorterContextJTreeNodeRenderer.ExpandedRenderer`). */
    fun groupExpanded(group: GroupSorter<*>): List<Span> {
        val b = Builder()
        b.space(4)
        b.text("\u21b3", "grp")
        b.text(group.prefix.qualifiedName(), "grp", "id")
        return b.spans
    }

    /**
     * A collapsed group's row (`GroupSorterContextJTreeNodeRenderer.CollapsedRenderer`):
     * when a statement is named after the group, it stands for it.
     */
    fun groupCollapsed(group: GroupSorter<*>, st: Statement?, names: Map<IdentifiableVariableTerm, Identifier>?): List<Span> {
        val b = Builder()
        if (st != null && names != null) {
            b.statementPrefix(st)
            b.text("\u2192", "grp")
            b.text(group.prefix.qualifiedName(), "grp", "id")
            b.statementTerm(st, names)
        } else {
            b.space(4)
            b.text("\u2192", "grp")
            b.text(group.prefix.qualifiedName(), "grp", "id")
        }
        return b.spans
    }

    /**
     * A catalog row (`SubCatalogJTreeNodeRenderer`): the name, padded to 10
     * columns, and, if a statement has this name, its proof mark and term.
     */
    fun catalog(catalog: SubCatalog, st: Statement?): List<Span> =
        named(String.format("%-10s", catalog.name()), st)

    /** A search hit: as a catalog row, with the whole qualified name. */
    fun searchHit(name: String, st: Statement): List<Span> = named(name, st)

    private fun named(name: String, st: Statement?): List<Span> {
        val b = Builder()
        b.linkRefs = false
        if (st == null) {
            b.space(); b.space()
            b.text(name)
        } else {
            if (st.isProved) b.text("\u2713", "tick") else b.text("?", "b", "q")
            b.space()
            b.text(name, if (st.isProved) "p" else "u")
            b.text(":"); b.space()
            b.term(st.parentVariableToIdentifier(tx), st.termParameterIdentification, st.term)
        }
        return b.spans
    }

    /** A context's last child (`ConsequentContextJTreeNodeRenderer`). */
    fun consequent(context: Context): List<Span> {
        val b = Builder()
        val names = context.variableToIdentifier(tx)
        b.text("\u22a2", "ts")
        b.space()
        b.term(names, context.consequentParameterIdentification(tx), context.consequent)
        b.italic = true
        b.space(); b.text("[")
        var first = true
        for (s in context.solvers(tx)) {
            if (!first) {
                b.text(","); b.space()
            }
            first = false
            b.term(names, s.variable)
        }
        b.text("]")
        return b.spans
    }
}
