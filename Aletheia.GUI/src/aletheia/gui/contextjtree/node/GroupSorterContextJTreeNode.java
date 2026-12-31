/*******************************************************************************
 * Copyright (c) 2015, 2023 Quim Testar.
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
 ******************************************************************************/
package aletheia.gui.contextjtree.node;

import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.UUID;

import org.apache.logging.log4j.Logger;

import aletheia.gui.contextjtree.ContextJTree;
import aletheia.gui.contextjtree.ContextJTreeModel;
import aletheia.gui.contextjtree.renderer.ContextJTreeNodeRenderer;
import aletheia.gui.contextjtree.renderer.GroupSorterContextJTreeNodeRenderer;
import aletheia.gui.contextjtree.sorter.GroupSorter;
import aletheia.gui.contextjtree.sorter.Sorter;
import aletheia.gui.contextjtree.sorter.SorterDependencyFilter;
import aletheia.gui.contextjtree.sorter.StatementSorter;
import aletheia.log4j.LoggerManager;
import aletheia.model.statement.Statement;
import aletheia.persistence.Transaction;
import aletheia.utilities.ListChanges;
import aletheia.utilities.collections.AdaptedIterator;
import aletheia.utilities.collections.Bijection;
import aletheia.utilities.collections.BijectionIterator;
import aletheia.utilities.collections.BufferedList;
import aletheia.utilities.collections.IteratorEnumeration;

public abstract class GroupSorterContextJTreeNode<S extends Statement> extends SorterContextJTreeNode
{
	private static final Logger logger = LoggerManager.instance.logger();
	private static final int sorterListAttempts = 10;

	private class SorterListManager
	{
		private final BufferedList<Sorter> sorterList;
		private final boolean degenerate;
		private final Map<UUID, Integer> uuidIndexes;

		public SorterListManager()
		{
			Transaction transaction = getModel().beginTransaction();
			try
			{
				sorterList = new BufferedList<>(new SorterDependencyFilter<>(getSorter().iterable(transaction), transaction));
				degenerate = getSorter().degenerate(transaction);
				uuidIndexes = new HashMap<>();
				for (ListIterator<Sorter> iterator = sorterList.listIterator(); iterator.hasNext();)
				{
					int i = iterator.nextIndex();
					Sorter sorter = iterator.next();
					if (sorter instanceof StatementSorter)
					{
						Integer old = uuidIndexes.put(((StatementSorter) sorter).getStatement().getUuid(), i);
						if (old != null)
							throw new IllegalArgumentException();
					}
				}

			}
			finally
			{
				transaction.abort();
			}
		}

		public BufferedList<Sorter> getSorterList()
		{
			return sorterList;
		}

		public boolean isDegenerate()
		{
			return degenerate;
		}

		@SuppressWarnings("unused")
		public Map<UUID, Integer> getUuidIndexes()
		{
			return uuidIndexes;
		}

		public synchronized boolean checkStatementInsert(Statement statement)
		{
			Integer index = uuidIndexes.get(statement.getUuid());
			if (index == null)
				return false;
			StatementSorter sorter = (StatementSorter) sorterList.get(index);
			Statement statement_ = sorter.getStatement();
			if (((statement_.getIdentifier() == null) != (statement.getIdentifier() == null))
					|| (statement_.getIdentifier() != null && !statement_.getIdentifier().equals(statement.getIdentifier())))
				return false;
			return true;
		}

		public synchronized boolean checkStatementRemove(Statement statement)
		{
			return !uuidIndexes.containsKey(statement.getUuid());
		}

	}

	/**
	 * A change of the sorter list that the tree hasn't been notified of yet.
	 */
	public class SorterListChange
	{
		private final SorterListManager oldManager;
		private final SorterListManager manager;
		private final ListChanges<Sorter> changes;

		private SorterListChange(SorterListManager oldManager, SorterListManager manager)
		{
			this.oldManager = oldManager;
			this.manager = manager;
			this.changes = new ListChanges<>(oldManager.getSorterList(), manager.getSorterList());
		}

		public ListChanges<Sorter> getChanges()
		{
			return changes;
		}

		/**
		 * Makes the new list visible to the tree. Must be called in the event
		 * dispatch thread, just before notifying the tree model listeners.
		 *
		 * @return False if the tree isn't showing the list this change starts
		 *         from, so the change can't be applied.
		 */
		public boolean show()
		{
			synchronized (GroupSorterContextJTreeNode.this)
			{
				if (!shownSorterListManager.getSorterList().equals(oldManager.getSorterList()))
					return false;
				shownSorterListManager = manager;
				return true;
			}
		}
	}

	/**
	 * Makes the current list visible to the tree. Must be called in the event
	 * dispatch thread, just before notifying a change of the whole structure.
	 */
	public synchronized void showSorterList()
	{
		shownSorterListManager = sorterListManager;
	}

	private SorterListManager sorterListManager;

	/**
	 * The list the tree knows about. It lags behind {@link #sorterListManager}
	 * until the tree is notified of the change.
	 */
	private SorterListManager shownSorterListManager;

	public GroupSorterContextJTreeNode(ContextJTreeModel model, GroupSorter<S> sorter)
	{
		super(model, sorter);
		sorterListManager = null;
		shownSorterListManager = null;
	}

	@SuppressWarnings("unchecked")
	@Override
	public GroupSorter<S> getSorter()
	{
		return (GroupSorter<S>) super.getSorter();
	}

	private synchronized SorterListManager getSorterListManager()
	{
		return sorterListManager;
	}

	public boolean computedSorterList()
	{
		return sorterListManager != null;
	}

	/**
	 * Reads the list again if another transaction changes it while it's being
	 * read.
	 */
	private SorterListManager makeSorterListManager()
	{
		for (int i = 1; i < sorterListAttempts; i++)
		{
			try
			{
				return new SorterListManager();
			}
			catch (ConcurrentModificationException e)
			{
				logger.trace("Sorter list changed while reading it", e);
			}
		}
		return new SorterListManager();
	}

	private synchronized SorterListManager obtainSorterListManager()
	{
		if (sorterListManager == null)
		{
			sorterListManager = makeSorterListManager();
			shownSorterListManager = sorterListManager;
		}
		return sorterListManager;
	}

	private synchronized List<Sorter> obtainSorterList()
	{
		return obtainSorterListManager().getSorterList();
	}

	private synchronized List<Sorter> obtainShownSorterList()
	{
		obtainSorterListManager();
		return shownSorterListManager.getSorterList();
	}

	private synchronized boolean isObsolete(Sorter sorter)
	{
		return shownSorterListManager != sorterListManager && !obtainSorterList().contains(sorter);
	}

	public synchronized List<Sorter> getSorterList()
	{
		SorterListManager manager = getSorterListManager();
		if (manager == null)
			return null;
		return manager.getSorterList();
	}

	public synchronized boolean isDegenerate()
	{
		SorterListManager manager = getSorterListManager();
		return manager == null || manager.isDegenerate();
	}

	public synchronized boolean checkStatementInsert(Statement statement)
	{
		SorterListManager manager = getSorterListManager();
		if (manager == null)
			return true;
		return manager.checkStatementInsert(statement);
	}

	public synchronized boolean checkStatementRemove(Statement statement)
	{
		SorterListManager manager = getSorterListManager();
		if (manager == null)
			return false;
		return manager.checkStatementRemove(statement);
	}

	@Override
	public Sorter getNodeMapSorter()
	{
		return getSorter();
	}

	protected boolean isCached()
	{
		return getModel().getNodeMap().isCached(getNodeMapSorter());
	}

	@Override
	public ContextJTreeNode getChildAt(int childIndex)
	{
		if (!isCached())
			return new EmptyContextJTreeNode(getModel(), this);
		Sorter sorter = obtainShownSorterList().get(childIndex);
		if (isObsolete(sorter))
			return new EmptyContextJTreeNode(getModel(), this);
		return getModel().getNodeMap().get(sorter);
	}

	@Override
	public int getChildCount()
	{
		return obtainShownSorterList().size();
	}

	@Override
	public int getIndex(ContextJTreeNode node)
	{
		if (node instanceof SorterContextJTreeNode)
			return obtainShownSorterList().indexOf(((SorterContextJTreeNode) node).getSorter());
		else
			return super.getIndex(node);
	}

	@Override
	public boolean getAllowsChildren()
	{
		return true;
	}

	@Override
	public boolean isLeaf()
	{
		return false;
	}

	public Iterator<? extends ContextJTreeNode> childrenIterator()
	{
		if (!isCached())
			return Collections.emptyIterator();
		return new BijectionIterator<>(new Bijection<Sorter, SorterContextJTreeNode>()
		{

			@Override
			public SorterContextJTreeNode forward(Sorter sorter)
			{
				return getModel().getNodeMap().get(sorter);
			}

			@Override
			public Sorter backward(SorterContextJTreeNode sorterContextJTreeNode)
			{
				return sorterContextJTreeNode.getSorter();
			}
		}, obtainSorterList().iterator());
	}

	public Iterable<? extends ContextJTreeNode> childrenIterable()
	{
		return new Iterable<>()
		{

			@Override
			public Iterator<ContextJTreeNode> iterator()
			{
				return new AdaptedIterator<>(childrenIterator());
			}
		};
	}

	@Override
	public Enumeration<ContextJTreeNode> children()
	{
		return new IteratorEnumeration<>(childrenIterator());
	}

	@Override
	protected ContextJTreeNodeRenderer buildRenderer(ContextJTree contextJTree)
	{
		return new GroupSorterContextJTreeNodeRenderer(contextJTree, this);
	}

	public synchronized SorterListChange changeSorterList()
	{
		SorterListManager oldManager = getSorterListManager();
		if (oldManager == null)
			return null;
		sorterListManager = makeSorterListManager();
		return new SorterListChange(oldManager, sorterListManager);
	}

	public void setExpanded(boolean expanded)
	{
		ContextJTreeNodeRenderer renderer = getRenderer();
		if (renderer instanceof GroupSorterContextJTreeNodeRenderer)
			((GroupSorterContextJTreeNodeRenderer) renderer).setExpanded(expanded);
	}

}
