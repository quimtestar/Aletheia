/*******************************************************************************
 * Copyright (c) 2026 Quim Testar.
 *
 * This file is part of the Aletheia Proof Assistant.
 *
 * The Aletheia Proof Assistant is free software: you can redistribute it and/or
 * modify it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the License,
 * or (at your option) any later version.
 *
 * The Aletheia Proof Assistant is distributed in the hope that it will be
 * useful, but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero
 * General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with the Aletheia Proof Assistant. If not, see
 * <http://www.gnu.org/licenses/>.
 *******************************************************************************/
package aletheia.persistence;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.logging.log4j.Logger;

import aletheia.log4j.LoggerManager;
import aletheia.model.statement.Assumption;
import aletheia.model.statement.Context;
import aletheia.model.statement.Declaration;
import aletheia.model.statement.RootContext;
import aletheia.model.statement.Specialization;
import aletheia.model.statement.Statement;
import aletheia.model.statement.UnfoldingContext;
import aletheia.model.term.FunctionTerm;
import aletheia.model.term.IdentifiableVariableTerm;
import aletheia.model.term.ParameterVariableTerm;
import aletheia.model.term.Term;
import aletheia.utilities.collections.CloseableIterator;

/**
 * Checks the logical soundness of all the statements stored in a persistence
 * environment, without relying on what was verified when they were created.
 * <p>
 * Two different things are checked:
 * </p>
 * <ul>
 * <li><b>The internal consistency of each statement.</b> All the conditions
 * that are required to create a statement are checked again on the stored one:
 * its dependencies, the types of its variables, and that its term is actually
 * the one that follows from the statements it is made of.</li>
 * <li><b>The proved marks.</b> The set of provable statements is computed from
 * scratch, starting from no statement proved at all, and must be exactly the
 * set of the statements that are marked as proved. Since a statement is only
 * added to the set after everything its proof needs, circular proofs are never
 * accepted.</li>
 * </ul>
 * <p>
 * The check only reads. It stops at the first discrepancy found, throwing a
 * {@link SanityCheckException}.
 * </p>
 * <p>
 * The persistence manager must be open in read-only mode: if the statements
 * were modified while the check is running, false discrepancies might be
 * reported. An instance must not be used by more than one thread at once.
 * </p>
 * <p>
 * The operations on terms ({@link Term#compose(Term)},
 * {@link Term#unproject()}, {@link Term#equals(Object)}, etc.) are taken as
 * correct: an error in any of them can't be detected here.
 * </p>
 *
 * @author Quim Testar
 */
public class SanityCheck
{
	private static final Logger logger = LoggerManager.instance.logger();

	/**
	 * The maximum number of terms that are kept in the {@link #termCache}.
	 */
	private static final int termCacheSize = 100000;

	/**
	 * The time between two consecutive progress log messages, in nanoseconds.
	 */
	private static final long progressLogInterval = TimeUnit.MINUTES.toNanos(1);

	/**
	 * Thrown when a discrepancy is found in the stored statements.
	 */
	public static class SanityCheckException extends Exception
	{
		private static final long serialVersionUID = 7249018365527810493L;

		private SanityCheckException(String format, Object... args)
		{
			super(String.format(format, args));
		}

		private SanityCheckException(Throwable cause, String format, Object... args)
		{
			super(String.format(format, args), cause);
		}
	}

	private final PersistenceManager persistenceManager;
	private final Transaction transaction;

	/**
	 * The UUID of the context of every existing statement. The root contexts
	 * are mapped to null.
	 */
	private final Map<UUID, UUID> contextUuids;

	/**
	 * The statements that have to be examined. A statement might be examined
	 * more than once: when something it was waiting for gets proved it's pushed
	 * again.
	 */
	private final Deque<UUID> pending;

	/**
	 * The statements whose internal consistency has already been checked.
	 */
	private final Set<UUID> checked;

	/**
	 * The statements that have been found to be provable.
	 */
	private final Set<UUID> proved;

	/**
	 * For each statement not proved yet, the statements that are waiting for
	 * it.
	 */
	private final Map<UUID, Collection<UUID>> waiting;

	/**
	 * The most recently used terms of the statements. The same few statements
	 * are used by many others, so this saves most of the readings.
	 */
	private final Map<UUID, Term> termCache;

	/**
	 * Creates a new sanity check. Nothing is done until {@link #run()} is
	 * called.
	 *
	 * @param persistenceManager
	 *            The persistence manager whose statements will be checked. Must
	 *            be in read-only mode.
	 * @param transaction
	 *            The transaction to be used to read the statements.
	 * @throws IllegalArgumentException
	 *             The persistence manager is not in read-only mode.
	 */
	public SanityCheck(PersistenceManager persistenceManager, Transaction transaction)
	{
		if (!persistenceManager.isReadOnly())
			throw new IllegalArgumentException("The sanity check requires a persistence manager in read-only mode");
		this.persistenceManager = persistenceManager;
		this.transaction = transaction;
		this.contextUuids = new HashMap<>();
		this.pending = new ArrayDeque<>();
		this.checked = new HashSet<>();
		this.proved = new HashSet<>();
		this.waiting = new HashMap<>();
		// Ordered by access, so the eldest entry is the least recently used one.
		this.termCache = new LinkedHashMap<>(16, 0.75f, true)
		{
			private static final long serialVersionUID = -4170963825146097358L;

			@Override
			protected boolean removeEldestEntry(Map.Entry<UUID, Term> eldest)
			{
				return size() > termCacheSize;
			}
		};
	}

	/**
	 * Runs the whole check. It might take several minutes.
	 *
	 * @throws SanityCheckException
	 *             A discrepancy has been found.
	 */
	public void run() throws SanityCheckException
	{
		clear();
		collectStatements();
		examineStatements();
		checkProvedMarks();
		logger.info("No discrepancies found");
	}

	private void clear()
	{
		contextUuids.clear();
		pending.clear();
		checked.clear();
		proved.clear();
		waiting.clear();
		termCache.clear();
	}

	private void logProgress()
	{
		logger.info("Pending: {}\tProved: {}\tChecked: {}", pending.size(), proved.size(), checked.size());
	}

	/*
	 * Main steps
	 */

	/**
	 * Fills the {@link #contextUuids} map and marks all the existing statements
	 * as {@link #pending}.
	 */
	private void collectStatements()
	{
		logger.debug("Collecting statements");
		try (CloseableIterator<Statement> iterator = persistenceManager.statements(transaction).values().iterator())
		{
			while (iterator.hasNext())
			{
				Statement statement = iterator.next();
				pending.add(statement.getUuid());
				contextUuids.put(statement.getUuid(), statement.getContextUuid());
			}
		}
	}

	/**
	 * Examines the {@link #pending} statements until there are none left. At
	 * the end, all the statements have been {@link #checked} and
	 * {@link #proved} contains all the provable ones.
	 *
	 * @throws SanityCheckException
	 *             A statement is not consistent, or it's provable but it's not
	 *             marked as proved.
	 */
	private void examineStatements() throws SanityCheckException
	{
		logProgress();
		long lastLog = System.nanoTime();
		while (!pending.isEmpty())
		{
			if (System.nanoTime() - lastLog >= progressLogInterval)
			{
				logProgress();
				lastLog = System.nanoTime();
			}
			UUID uuid = pending.pop();
			if (!proved.contains(uuid))
			{
				Statement statement = persistenceManager.getStatement(transaction, uuid);
				if (checked.add(uuid))
					checkStatement(statement);
				if (isProvable(statement))
					addProved(statement);
			}
		}
		logProgress();
	}

	/**
	 * Checks that there are no statements marked as proved that have not been
	 * found to be provable. The opposite case is checked by
	 * {@link #addProved(Statement)}.
	 *
	 * @throws SanityCheckException
	 *             Such a statement has been found.
	 */
	private void checkProvedMarks() throws SanityCheckException
	{
		logger.debug("Checking for statements marked as proved but not provable");
		try (CloseableIterator<Statement> iterator = persistenceManager.statements(transaction).values().iterator())
		{
			while (iterator.hasNext())
			{
				Statement statement = iterator.next();
				if (statement.isProved() && !proved.contains(statement.getUuid()))
					throw new SanityCheckException("Statement %s: marked as proved but not provable", statement.getUuid());
			}
		}
	}

	/*
	 * Computation of the provable statements
	 */

	/**
	 * Decides if a statement can be proved with what has been {@link #proved}
	 * so far. All its dependencies must be proved and, if it's a context, at
	 * least one of its solvers too.
	 * <p>
	 * If the answer is no, the statement is left {@link #waiting} for whatever
	 * is missing, so it will be examined again when that gets proved.
	 * </p>
	 *
	 * @param statement
	 *            The statement.
	 * @return Is it provable?
	 * @throws SanityCheckException
	 *             The statement has a solver that is not visible from it.
	 */
	private boolean isProvable(Statement statement) throws SanityCheckException
	{
		return areDependenciesProved(statement) && (!(statement instanceof Context context) || isSolved(context));
	}

	private boolean areDependenciesProved(Statement statement)
	{
		for (UUID dependencyUuid : statement.getUuidDependencies())
			if (!proved.contains(dependencyUuid))
			{
				// All of them are needed, so waiting for the first missing one is enough.
				waitFor(statement.getUuid(), dependencyUuid);
				return false;
			}
		return true;
	}

	/**
	 * Decides if any of the solvers of a context is already {@link #proved}.
	 * <p>
	 * The visibility of the solvers is checked too, since they are obtained
	 * through a persistence index with its own copy of the context they belong
	 * to, which might not match with the statement's one.
	 * </p>
	 */
	private boolean isSolved(Context context) throws SanityCheckException
	{
		// A solver might also be in the context itself, not only in an outer one.
		Set<UUID> visibleContexts = contextPath(context.getUuid());
		try (CloseableIterator<Statement> iterator = context.solvers(transaction).iterator())
		{
			while (iterator.hasNext())
			{
				UUID solverUuid = iterator.next().getUuid();
				if (!isVisible(visibleContexts, solverUuid))
					throw new SanityCheckException("Context %s: solver %s not visible", context.getUuid(), solverUuid);
				if (proved.contains(solverUuid))
					return true;
				// Any of them would do, so we have to wait for all of them.
				waitFor(context.getUuid(), solverUuid);
			}
		}
		return false;
	}

	private void waitFor(UUID uuid, UUID missingUuid)
	{
		waiting.computeIfAbsent(missingUuid, k -> new HashSet<>()).add(uuid);
	}

	/**
	 * Adds a statement to the {@link #proved} ones, and makes the statements
	 * that were {@link #waiting} for it {@link #pending} again.
	 *
	 * @param statement
	 *            The statement.
	 * @throws SanityCheckException
	 *             The statement is not marked as proved.
	 */
	private void addProved(Statement statement) throws SanityCheckException
	{
		if (!statement.isProved())
			throw new SanityCheckException("Statement %s: provable but not marked as proved", statement.getUuid());
		proved.add(statement.getUuid());
		Collection<UUID> released = waiting.remove(statement.getUuid());
		if (released != null)
			released.forEach(pending::push);
	}

	/*
	 * Internal consistency of a statement
	 */

	/**
	 * Checks the internal consistency of a statement.
	 * <p>
	 * The order matters: once the dependencies are known to be right and
	 * visible, all the statements that this one refers to are known to exist,
	 * and once the types of the variables are known to be right, the types
	 * computed from them can be trusted.
	 * </p>
	 *
	 * @param statement
	 *            The statement.
	 * @throws SanityCheckException
	 *             The statement is not consistent.
	 */
	private void checkStatement(Statement statement) throws SanityCheckException
	{
		checkUuidDependencies(statement);
		checkContextPresence(statement);
		checkDependencyVisibility(statement);
		checkVariableTypes(statement);
		checkCastFree(statement);
		if (statement instanceof Assumption assumption)
			checkAssumption(assumption);
		else if (statement instanceof Context context)
			checkContext(context);
		else if (statement instanceof Declaration declaration)
			checkDeclaration(declaration);
		else if (statement instanceof Specialization specialization)
			checkSpecialization(specialization);
	}

	/**
	 * Checks that the stored dependencies of a statement are exactly the
	 * statements it refers to.
	 */
	private void checkUuidDependencies(Statement statement) throws SanityCheckException
	{
		Set<UUID> uuids = new HashSet<>();
		addVariableUuids(uuids, statement.getTerm());
		if (statement instanceof UnfoldingContext unfoldingContext)
			uuids.add(unfoldingContext.getDeclarationUuid());
		else if (statement instanceof Declaration declaration)
		{
			addVariableUuids(uuids, declaration.getValue());
			uuids.add(declaration.getValueProofUuid());
		}
		else if (statement instanceof Specialization specialization)
		{
			uuids.add(specialization.getGeneralUuid());
			addVariableUuids(uuids, specialization.getInstance());
			uuids.add(specialization.getInstanceProofUuid());
		}
		if (!uuids.equals(statement.getUuidDependencies()))
			throw new SanityCheckException("Statement %s: UUID dependencies not matching", statement.getUuid());
	}

	private static void addVariableUuids(Set<UUID> uuids, Term term)
	{
		for (IdentifiableVariableTerm variable : term.freeIdentifiableVariables())
			uuids.add(variable.getUuid());
	}

	/**
	 * Checks that a statement has a context, unless it's a root context.
	 */
	private void checkContextPresence(Statement statement) throws SanityCheckException
	{
		if ((statement.getContextUuid() == null) != (statement instanceof RootContext))
			throw new SanityCheckException("Statement %s: must have no context if and only if it is a root context", statement.getUuid());
	}

	/**
	 * Checks that all the dependencies of a statement exist and are visible
	 * from it. That is, they belong to the same context or to an outer one.
	 */
	private void checkDependencyVisibility(Statement statement) throws SanityCheckException
	{
		Set<UUID> visibleContexts = contextPath(statement.getContextUuid());
		for (UUID dependencyUuid : statement.getUuidDependencies())
			if (!isVisible(visibleContexts, dependencyUuid))
				throw new SanityCheckException("Statement %s: dependency %s not visible", statement.getUuid(), dependencyUuid);
	}

	/**
	 * Checks the types of the free variables in all the terms of a statement.
	 */
	private void checkVariableTypes(Statement statement) throws SanityCheckException
	{
		// The terms are checked one by one, not all their variables together: two
		// variables with the same UUID are equal even if their types are different.
		checkVariableTypes(statement, statement.getTerm());
		if (statement instanceof Declaration declaration)
			checkVariableTypes(statement, declaration.getValue());
		else if (statement instanceof Specialization specialization)
			checkVariableTypes(statement, specialization.getInstance());
	}

	/**
	 * Checks the types of the free variables of a term. Every variable is
	 * stored with its own copy of its type, that must be the term of the
	 * statement that the variable identifies.
	 */
	private void checkVariableTypes(Statement statement, Term term) throws SanityCheckException
	{
		for (IdentifiableVariableTerm variable : term.freeIdentifiableVariables())
			if (!variable.getType().equals(statementTerm(variable.getUuid())))
				throw new SanityCheckException("Statement %s: type of variable %s not matching", statement.getUuid(), variable.getUuid());
	}

	/**
	 * Checks that there are no casts in any of the terms of a statement. The
	 * type of a cast is just declared, not computed, so it can't be trusted.
	 */
	private void checkCastFree(Statement statement) throws SanityCheckException
	{
		if (!statement.getTerm().castFree())
			throw new SanityCheckException("Statement %s: term is not cast free", statement.getUuid());
		if (statement instanceof Declaration declaration)
		{
			if (!declaration.getValue().castFree())
				throw new SanityCheckException("Declaration %s: value is not cast free", declaration.getUuid());
		}
		else if (statement instanceof Specialization specialization)
		{
			if (!specialization.getInstance().castFree())
				throw new SanityCheckException("Specialization %s: instance is not cast free", specialization.getUuid());
		}
	}

	/**
	 * Checks that an assumption is in the assumption list of its context.
	 * <p>
	 * Assumptions need no proof, so there can't be any that doesn't correspond
	 * to a parameter of its context's term. {@link #checkContext(Context)}
	 * checks that for the assumptions in the list, and this method ensures that
	 * there are no others.
	 * </p>
	 */
	private void checkAssumption(Assumption assumption) throws SanityCheckException
	{
		if (!assumption.getContext(transaction).assumptions(transaction).contains(assumption))
			throw new SanityCheckException("Assumption %s: not in the assumption list of its context", assumption.getUuid());
	}

	/**
	 * Checks that the assumptions and the consequent of a context are the ones
	 * that follow from its term. Each assumption must match with a parameter,
	 * and the consequent is what remains after all the parameters have been
	 * replaced by the assumptions.
	 */
	private void checkContext(Context context) throws SanityCheckException
	{
		try
		{
			// The unfolding of a declaration might introduce new projections.
			Term term = context.getInnerTerm(transaction).unproject();
			for (Assumption assumption : context.assumptions(transaction))
			{
				if (!(term instanceof FunctionTerm functionTerm))
					throw new SanityCheckException("Context %s: assumption %s has no matching parameter", context.getUuid(), assumption.getUuid());
				ParameterVariableTerm parameter = functionTerm.getParameter();
				if (!parameter.getType().equals(assumption.getTerm()))
					throw new SanityCheckException("Context %s: assumption %s doesn't match its parameter", context.getUuid(), assumption.getUuid());
				term = functionTerm.getBody().replace(parameter, assumption.getVariable());
			}
			// If there were any parameter left this would be a function, which can't
			// be equal to the consequent.
			if (!term.equals(context.getConsequent()))
				throw new SanityCheckException("Context %s: consequent not matching", context.getUuid());
		}
		catch (Term.TypeException e)
		{
			throw new SanityCheckException(e, "Context %s: consequent can't be computed", context.getUuid());
		}
	}

	/**
	 * Checks that the term of a declaration is the type of its value, and that
	 * it is also the term of the statement that proves it.
	 */
	private void checkDeclaration(Declaration declaration) throws SanityCheckException
	{
		Term valueType = declaration.getValue().getType();
		if (!valueType.equals(declaration.getTerm()))
			throw new SanityCheckException("Declaration %s: value type not matching", declaration.getUuid());
		if (!valueType.equals(statementTerm(declaration.getValueProofUuid())))
			throw new SanityCheckException("Declaration %s: value proof not matching", declaration.getUuid());
	}

	/**
	 * Checks that the term of a specialization is the result of composing the
	 * general statement's term with the instance, and that the type of the
	 * instance is the term of the statement that proves it.
	 */
	private void checkSpecialization(Specialization specialization) throws SanityCheckException
	{
		Term composed;
		try
		{
			// Terms are always stored unprojected.
			composed = statementTerm(specialization.getGeneralUuid()).compose(specialization.getInstance()).unproject();
		}
		catch (Term.TypeException e)
		{
			throw new SanityCheckException(e, "Specialization %s: general can't be composed with instance", specialization.getUuid());
		}
		if (!composed.equals(specialization.getTerm()))
			throw new SanityCheckException("Specialization %s: term doesn't match general composed with instance", specialization.getUuid());
		if (!specialization.getInstance().getType().equals(statementTerm(specialization.getInstanceProofUuid())))
			throw new SanityCheckException("Specialization %s: instance proof not matching", specialization.getUuid());
	}

	/*
	 * Auxiliary methods
	 */

	/**
	 * The set formed by a context and all its ancestors. A statement in the
	 * given context can only use the statements that belong to one of these.
	 *
	 * @param contextUuid
	 *            The UUID of the context, or null for the empty set.
	 * @return The set of UUIDs.
	 * @throws SanityCheckException
	 *             One of the contexts doesn't exist, or is an ancestor of
	 *             itself.
	 */
	private Set<UUID> contextPath(UUID contextUuid) throws SanityCheckException
	{
		Set<UUID> path = new HashSet<>();
		for (UUID uuid = contextUuid; uuid != null; uuid = contextUuids.get(uuid))
		{
			if (!contextUuids.containsKey(uuid))
				throw new SanityCheckException("Context %s: doesn't exist", uuid);
			if (!path.add(uuid))
				throw new SanityCheckException("Context %s: is an ancestor of itself", uuid);
		}
		return path;
	}

	/**
	 * Decides if a statement belongs to one of the given contexts. It's always
	 * false for the statements that don't exist and for the root contexts.
	 */
	private boolean isVisible(Set<UUID> visibleContexts, UUID uuid)
	{
		return visibleContexts.contains(contextUuids.get(uuid));
	}

	/**
	 * The term of a statement, that must exist. Uses the {@link #termCache}.
	 */
	private Term statementTerm(UUID uuid)
	{
		return termCache.computeIfAbsent(uuid, u -> persistenceManager.getStatement(transaction, u).getTerm());
	}

}
