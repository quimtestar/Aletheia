package aletheia.test.statement;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.apache.logging.log4j.Logger;

import aletheia.log4j.LoggerManager;
import aletheia.model.statement.Context;
import aletheia.model.statement.Declaration;
import aletheia.model.statement.Specialization;
import aletheia.model.statement.Statement;
import aletheia.model.statement.UnfoldingContext;
import aletheia.model.term.IdentifiableVariableTerm;
import aletheia.persistence.Transaction;
import aletheia.persistence.berkeleydb.BerkeleyDBPersistenceManager;
import aletheia.test.TransactionalBerkeleyDBPersistenceManagerTest;
import aletheia.utilities.collections.CloseableIterator;

public class StatementTest0001 extends TransactionalBerkeleyDBPersistenceManagerTest
{
	private static final Logger logger = LoggerManager.instance.logger();

	public StatementTest0001()
	{
		super();
	}

	private void checkStatementUuidDependencies(Statement statement) throws Exception
	{
		Set<UUID> uuids = statement.getTerm().freeIdentifiableVariables().stream().map(IdentifiableVariableTerm::getUuid).collect(Collectors.toSet());
		if (statement instanceof UnfoldingContext)
			uuids.add(((UnfoldingContext) statement).getDeclarationUuid());
		else if (statement instanceof Declaration)
		{
			((Declaration) statement).getValue().freeIdentifiableVariables().stream().map(IdentifiableVariableTerm::getUuid)
					.collect(Collectors.toCollection(() -> uuids));
			uuids.add(((Declaration) statement).getValueProofUuid());
		}
		else if (statement instanceof Specialization)
		{
			uuids.add(((Specialization) statement).getGeneralUuid());
			((Specialization) statement).getInstance().freeIdentifiableVariables().stream().map(IdentifiableVariableTerm::getUuid)
					.collect(Collectors.toCollection(() -> uuids));
			uuids.add(((Specialization) statement).getInstanceProofUuid());
		}
		if (!uuids.equals(statement.getUuidDependencies()))
			throw new Exception(String.format("Statement %s UUID dependencies not matching", statement.getUuid()));
	}

	@Override
	protected void run(BerkeleyDBPersistenceManager persistenceManager, Transaction transaction) throws Exception
	{
		logger.debug("Collecting statements");
		Deque<UUID> stack = persistenceManager.statements(transaction).keySet().stream().map(IdentifiableVariableTerm::getUuid)
				.collect(Collectors.toCollection(ArrayDeque::new));
		Set<UUID> proved = new HashSet<>();
		Map<UUID, Collection<UUID>> dependents = new HashMap<>();
		logger.debug("Stack size: {}\tproved size: {}", stack.size(), proved.size());
		long t0 = System.nanoTime();
		while (!stack.isEmpty())
		{
			if (System.nanoTime() - t0 >= TimeUnit.MINUTES.toNanos(1))
			{
				logger.debug("Stack size: {}\tproved size: {}", stack.size(), proved.size());
				t0 = System.nanoTime();
			}
			UUID uuid = stack.pop();
			if (!proved.contains(uuid))
			{
				Statement statement = persistenceManager.getStatement(transaction, uuid);
				checkStatementUuidDependencies(statement);
				boolean proof = true;
				for (UUID dep : statement.getUuidDependencies())
					if (!proved.contains(dep))
					{
						proof = false;
						dependents.computeIfAbsent(dep, k -> new HashSet<>()).add(uuid);
						break;
					}
				if (proof)
					if (statement instanceof Context)
					{
						proof = false;
						Context context = (Context) statement;
						try (CloseableIterator<Statement> iterator = context.solvers(transaction).iterator())
						{
							while (iterator.hasNext())
							{
								UUID solverUuid = iterator.next().getUuid();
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
						throw new Exception(String.format("Statement %s is provable but not marked as proved", uuid));
					proved.add(uuid);
					Collection<UUID> deps = dependents.remove(uuid);
					if (deps != null)
						for (UUID dep : deps)
							stack.push(dep);
				}
			}
		}
		logger.debug("Stack size: {}\tproved size: {}", stack.size(), proved.size());
		logger.debug("Checking for statements marked as proved but not provable");
		Optional<Statement> discrepancy = persistenceManager.statements(transaction).values().stream().filter(s -> s.isProved())
				.filter(s -> !proved.contains(s.getUuid())).findFirst();
		if (discrepancy.isPresent())
			throw new Exception(String.format("Statement %s is marked as proved but not provable", discrepancy.get().getUuid()));
		logger.info("No discrepancies found");
	}

}
