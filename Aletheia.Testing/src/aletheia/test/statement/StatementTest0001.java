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
package aletheia.test.statement;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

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
import aletheia.persistence.PersistenceManager;
import aletheia.persistence.Transaction;
import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceManager;
import aletheia.test.TransactionalBerkeleyDBPersistenceManagerTest;
import aletheia.utilities.collections.CloseableIterator;

public class StatementTest0001 extends TransactionalBerkeleyDBPersistenceManagerTest
{
	private static final Logger logger = LoggerManager.instance.logger();

	public static class SanityCheckException extends Exception
	{
		private static final long serialVersionUID = 1L;

		private SanityCheckException(String message)
		{
			super(message);
		}

		private SanityCheckException(String message, Throwable cause)
		{
			super(message, cause);
		}
	}

	private static final int termCacheSize = 100000;

	private final Map<UUID, Term> termCache = new LinkedHashMap<>(16, 0.75f, true)
	{
		private static final long serialVersionUID = 1L;

		@Override
		protected boolean removeEldestEntry(Map.Entry<UUID, Term> eldest)
		{
			return size() > termCacheSize;
		}
	};

	public StatementTest0001()
	{
		super();
	}

	private Term statementTerm(PersistenceManager persistenceManager, Transaction transaction, UUID uuid)
	{
		return termCache.computeIfAbsent(uuid, u -> persistenceManager.getStatement(transaction, u).getTerm());
	}

	private void checkUuidDependencies(Statement statement) throws SanityCheckException
	{
		Set<UUID> uuids = statement.getTerm().freeIdentifiableVariables().stream().map(IdentifiableVariableTerm::getUuid).collect(Collectors.toSet());
		if (statement instanceof UnfoldingContext unfoldingContext)
			uuids.add(unfoldingContext.getDeclarationUuid());
		else if (statement instanceof Declaration declaration)
		{
			declaration.getValue().freeIdentifiableVariables().forEach(v -> uuids.add(v.getUuid()));
			uuids.add(declaration.getValueProofUuid());
		}
		else if (statement instanceof Specialization specialization)
		{
			uuids.add(specialization.getGeneralUuid());
			specialization.getInstance().freeIdentifiableVariables().forEach(v -> uuids.add(v.getUuid()));
			uuids.add(specialization.getInstanceProofUuid());
		}
		if (!uuids.equals(statement.getUuidDependencies()))
			throw new SanityCheckException(String.format("Statement %s UUID dependencies not matching", statement.getUuid()));
	}

	private static Set<UUID> ancestorsSet(Map<UUID, UUID> contextUuidMap, UUID contextUuid) throws SanityCheckException
	{
		Set<UUID> ancestors = new HashSet<>();
		for (UUID uuid = contextUuid; uuid != null; uuid = contextUuidMap.get(uuid))
		{
			if (!contextUuidMap.containsKey(uuid))
				throw new SanityCheckException(String.format("Context %s doesn't exist", uuid));
			if (!ancestors.add(uuid))
				throw new SanityCheckException(String.format("Context %s is an ancestor of itself", uuid));
		}
		return ancestors;
	}

	private void checkDependencyVisibility(Map<UUID, UUID> contextUuidMap, Statement statement) throws SanityCheckException
	{
		Set<UUID> ancestors = ancestorsSet(contextUuidMap, statement.getContextUuid());
		for (UUID dep : statement.getUuidDependencies())
			if (!ancestors.contains(contextUuidMap.get(dep)))
				throw new SanityCheckException(String.format("Statement %s: dependency %s not visible", statement.getUuid(), dep));
	}

	private void checkVariableTypes(Transaction transaction, Statement statement, Term term) throws SanityCheckException
	{
		for (IdentifiableVariableTerm variable : term.freeIdentifiableVariables())
		{
			if (!variable.getType().equals(statementTerm(statement.getPersistenceManager(), transaction, variable.getUuid())))
				throw new SanityCheckException(String.format("Statement %s: type of variable %s not matching", statement.getUuid(), variable.getUuid()));
		}
	}

	private void checkVariableTypes(Transaction transaction, Statement statement) throws SanityCheckException
	{
		checkVariableTypes(transaction, statement, statement.getTerm());
		if (statement instanceof Declaration declaration)
			checkVariableTypes(transaction, statement, declaration.getValue());
		else if (statement instanceof Specialization specialization)
			checkVariableTypes(transaction, statement, specialization.getInstance());
	}

	private void checkCastFree(Statement statement) throws SanityCheckException
	{
		if (!statement.getTerm().castFree())
			throw new SanityCheckException(String.format("Statement %s: term is not cast free", statement.getUuid()));
		if (statement instanceof Declaration declaration)
		{
			if (!declaration.getValue().castFree())
				throw new SanityCheckException(String.format("Declaration %s: value is not cast free", declaration.getUuid()));
		}
		else if (statement instanceof Specialization specialization)
		{
			if (!specialization.getInstance().castFree())
				throw new SanityCheckException(String.format("Specialization %s: instance is not cast free", specialization.getUuid()));
		}
	}

	private void checkContextInnerConsistency(Transaction transaction, Context context) throws SanityCheckException, Term.TypeException
	{
		Term term = context.getInnerTerm(transaction).unproject();
		for (Assumption assumption : context.assumptions(transaction))
		{
			if (term instanceof FunctionTerm functionTerm)
			{
				ParameterVariableTerm var = functionTerm.getParameter();
				if (!var.getType().equals(assumption.getTerm()))
					throw new SanityCheckException(
							String.format("Context %s: assumption %s doesn't match its parameter", context.getUuid(), assumption.getUuid()));
				term = functionTerm.getBody().replace(var, assumption.getVariable());
			}
			else
				throw new SanityCheckException(String.format("Context %s: assumption %s has no matching parameter", context.getUuid(), assumption.getUuid()));
		}
		if (!term.equals(context.getConsequent()))
			throw new SanityCheckException(String.format("Context %s: consequent not matching", context.getUuid()));
	}

	private void checkDeclarationConsistency(Transaction transaction, Declaration declaration) throws SanityCheckException
	{
		if (!declaration.getValue().getType().equals(declaration.getTerm()))
			throw new SanityCheckException(String.format("Declaration %s: value type not matching", declaration.getUuid()));
		if (!declaration.getValue().getType().equals(statementTerm(declaration.getPersistenceManager(), transaction, declaration.getValueProofUuid())))
			throw new SanityCheckException(String.format("Declaration %s: value proof not matching", declaration.getUuid()));
	}

	private void checkSpecializationConsistency(Transaction transaction, Specialization specialization) throws SanityCheckException, Term.TypeException
	{
		Term composed;
		try
		{
			composed = statementTerm(specialization.getPersistenceManager(), transaction, specialization.getGeneralUuid()).compose(specialization.getInstance())
					.unproject();
		}
		catch (Term.ComposeTypeException e)
		{
			throw new SanityCheckException(String.format("Specialization %s: general can't be composed with instance", specialization.getUuid()), e);
		}
		if (!composed.equals(specialization.getTerm()))
			throw new SanityCheckException(String.format("Specialization %s: term doesn't match general composed with instance", specialization.getUuid()));
		if (!specialization.getInstance().getType()
				.equals(statementTerm(specialization.getPersistenceManager(), transaction, specialization.getInstanceProofUuid())))
			throw new SanityCheckException(String.format("Specialization %s: instance proof not matching", specialization.getUuid()));
	}

	private void checkAssumptionConsistency(Transaction transaction, Assumption assumption) throws SanityCheckException
	{
		if (!assumption.getContext(transaction).assumptions(transaction).contains(assumption))
			throw new SanityCheckException(String.format("Assumption %s: not in the assumption list of its context", assumption.getUuid()));
	}

	private void checkRootContexticity(Statement statement) throws SanityCheckException
	{
		if ((statement.getContextUuid() == null) != (statement instanceof RootContext))
			throw new SanityCheckException(String.format("Statement %s: must have no context if and only if it is a root context", statement.getUuid()));
	}

	private void checkStatement(Transaction transaction, Map<UUID, UUID> contextUuidMap, Statement statement) throws SanityCheckException, Term.TypeException
	{
		checkUuidDependencies(statement);
		checkDependencyVisibility(contextUuidMap, statement);
		checkVariableTypes(transaction, statement);
		checkCastFree(statement);
		checkRootContexticity(statement);
		if (statement instanceof Context context)
			checkContextInnerConsistency(transaction, context);
		else if (statement instanceof Declaration declaration)
			checkDeclarationConsistency(transaction, declaration);
		else if (statement instanceof Specialization specialization)
			checkSpecializationConsistency(transaction, specialization);
		else if (statement instanceof Assumption assumption)
			checkAssumptionConsistency(transaction, assumption);
	}

	@Override
	protected void run(BerkeleyDBPersistenceManager persistenceManager, Transaction transaction) throws Exception
	{
		logger.debug("Collecting statements");
		Deque<UUID> stack = new ArrayDeque<>();
		Map<UUID, UUID> contextUuidMap = new HashMap<>();
		for (Statement statement : persistenceManager.statements(transaction).values())
		{
			stack.add(statement.getUuid());
			contextUuidMap.put(statement.getUuid(), statement.getContextUuid());
		}
		Set<UUID> proved = new HashSet<>();
		Map<UUID, Collection<UUID>> dependents = new HashMap<>();
		Set<UUID> checked = new HashSet<>();
		logger.debug("Stack: {}\tProved: {}\tChecked: {}", stack.size(), proved.size(), checked.size());
		long t0 = System.nanoTime();
		while (!stack.isEmpty())
		{
			if (System.nanoTime() - t0 >= TimeUnit.MINUTES.toNanos(1))
			{
				logger.debug("Stack: {}\tProved: {}\tChecked: {}", stack.size(), proved.size(), checked.size());
				t0 = System.nanoTime();
			}
			UUID uuid = stack.pop();
			if (!proved.contains(uuid))
			{
				Statement statement = persistenceManager.getStatement(transaction, uuid);
				if (checked.add(uuid))
					checkStatement(transaction, contextUuidMap, statement);
				boolean proof = true;
				for (UUID dep : statement.getUuidDependencies())
					if (!proved.contains(dep))
					{
						proof = false;
						dependents.computeIfAbsent(dep, k -> new HashSet<>()).add(uuid);
						break;
					}
				if (proof)
					if (statement instanceof Context context)
					{
						proof = false;
						Set<UUID> visibleContexts = ancestorsSet(contextUuidMap, uuid);
						try (CloseableIterator<Statement> iterator = context.solvers(transaction).iterator())
						{
							while (iterator.hasNext())
							{
								UUID solverUuid = iterator.next().getUuid();
								if (!visibleContexts.contains(contextUuidMap.get(solverUuid)))
									throw new SanityCheckException(String.format("Context %s: solver %s not visible", uuid, solverUuid));
								if (proved.contains(solverUuid))
								{
									proof = true;
									break;
								}
								dependents.computeIfAbsent(solverUuid, k -> new HashSet<>()).add(uuid);
							}
						}
					}
				if (proof)
				{
					if (!statement.isProved())
						throw new SanityCheckException(String.format("Statement %s is provable but not marked as proved", uuid));
					proved.add(uuid);
					Collection<UUID> deps = dependents.remove(uuid);
					if (deps != null)
						for (UUID dep : deps)
							stack.push(dep);
				}
			}
		}
		logger.debug("Stack: {}\tProved: {}\tChecked: {}", stack.size(), proved.size(), checked.size());
		logger.debug("Checking for statements marked as proved but not provable");
		Optional<Statement> discrepancy = persistenceManager.statements(transaction).values().stream().filter(s -> s.isProved())
				.filter(s -> !proved.contains(s.getUuid())).findFirst();
		if (discrepancy.isPresent())
			throw new SanityCheckException(String.format("Statement %s is marked as proved but not provable", discrepancy.get().getUuid()));
		logger.info("No discrepancies found");
	}

}
