/*******************************************************************************
 * Copyright (c) 2014, 2016 Quim Testar.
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
package aletheia.persistence;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;

import aletheia.model.authority.Person;
import aletheia.model.authority.SignatureRequest;
import aletheia.model.authority.StatementAuthority;
import aletheia.model.local.ContextLocal;
import aletheia.model.local.RootContextLocal;
import aletheia.model.misc.PersistenceSecretKeySingleton;
import aletheia.model.nomenclator.Nomenclator;
import aletheia.model.statement.RootContext;
import aletheia.model.statement.Statement;

public class PersistenceListenerManager
{

	/**
	 * The collection is thread-safe by itself, so none of the methods locks this
	 * object: it's usually locked while the listeners are being notified, and
	 * waiting for it here might end in a deadlock.
	 */
	public class Listeners<L extends PersistenceListener> implements Iterable<L>
	{
		private final Collection<L> listeners;

		private Listeners()
		{
			this.listeners = new CopyOnWriteArraySet<>();
		}

		/**
		 * @return true if the listener wasn't already registered.
		 */
		public boolean add(L listener)
		{
			return listeners.add(listener);
		}

		/**
		 * @return true if the listener was registered.
		 */
		public boolean remove(L listener)
		{
			return listeners.remove(listener);
		}

		public void clear()
		{
			listeners.clear();
		}

		@Override
		public Iterator<L> iterator()
		{
			return listeners.iterator();
		}

		public boolean isEmpty()
		{
			return listeners.isEmpty();
		}
	}

	private final Listeners<RootContext.TopStateListener> rootContextTopStateListeners;
	private final Listeners<RootContextLocal.StateListener> rootContextLocalStateListeners;
	private final Listeners<Person.AddStateListener> personAddStateListeners;
	private final Listeners<SignatureRequest.AddStateListener> signatureRequestAddStateListeners;
	private final Listeners<PersistenceSecretKeySingleton.StateListener> persistenceSecretKeySingletonStateListeners;

	public class ListenersByUuid<L extends PersistenceListener>
	{
		private class MyListeners extends Listeners<L>
		{
			private UUID uuid;

			private MyListeners(UUID uuid)
			{
				this.uuid = uuid;
			}

			@Override
			public boolean remove(L listener)
			{
				synchronized (ListenersByUuid.this)
				{
					boolean removed = super.remove(listener);
					if (isEmpty())
						map.remove(uuid);
					return removed;
				}
			}

			@Override
			public void clear()
			{
				synchronized (ListenersByUuid.this)
				{
					super.clear();
					map.remove(uuid);
				}
			}

		}

		private final Map<UUID, MyListeners> map;

		public ListenersByUuid()
		{
			this.map = new HashMap<>();
		}

		/**
		 * @return true if the listener wasn't already registered.
		 */
		public synchronized boolean add(UUID uuid, L listener)
		{
			MyListeners listeners = map.get(uuid);
			if (listeners == null)
			{
				listeners = new MyListeners(uuid);
				map.put(uuid, listeners);
			}
			return listeners.add(listener);
		}

		/**
		 * @return true if the listener was registered.
		 */
		public synchronized boolean remove(UUID uuid, L listener)
		{
			Listeners<L> listeners = map.get(uuid);
			if (listeners == null)
				return false;
			return listeners.remove(listener);
		}

		public synchronized Iterable<L> iterable(UUID uuid)
		{
			Listeners<L> listeners = map.get(uuid);
			if (listeners == null)
				return Collections.emptyList();
			return listeners;
		}

		public synchronized Iterable<L> clear(UUID uuid)
		{
			Listeners<L> listeners = map.get(uuid);
			if (listeners == null)
				return Collections.emptyList();
			return listeners;
		}

	}

	private final ListenersByUuid<Nomenclator.Listener> subNomenclatorListeners;
	private final ListenersByUuid<Nomenclator.Listener> rootNomenclatorListeners;
	private final ListenersByUuid<Statement.StateListener> statementStateListeners;
	private final ListenersByUuid<ContextLocal.StateListener> contextLocalStateListeners;
	private final ListenersByUuid<StatementAuthority.StateListener> statementAuthorityStateListeners;
	private final ListenersByUuid<Person.StateListener> personStateListeners;
	private final ListenersByUuid<SignatureRequest.StateListener> signatureRequestStateListeners;

	public PersistenceListenerManager()
	{
		this.rootContextTopStateListeners = new Listeners<>();
		this.rootContextLocalStateListeners = new Listeners<>();
		this.personAddStateListeners = new Listeners<>();
		this.signatureRequestAddStateListeners = new Listeners<>();
		this.persistenceSecretKeySingletonStateListeners = new Listeners<>();

		this.subNomenclatorListeners = new ListenersByUuid<>();
		this.rootNomenclatorListeners = new ListenersByUuid<>();
		this.statementStateListeners = new ListenersByUuid<>();
		this.contextLocalStateListeners = new ListenersByUuid<>();
		this.statementAuthorityStateListeners = new ListenersByUuid<>();
		this.personStateListeners = new ListenersByUuid<>();
		this.signatureRequestStateListeners = new ListenersByUuid<>();

	}

	public Listeners<RootContext.TopStateListener> getRootContextTopStateListeners()
	{
		return rootContextTopStateListeners;
	}

	public Listeners<RootContextLocal.StateListener> getRootContextLocalStateListeners()
	{
		return rootContextLocalStateListeners;
	}

	public Listeners<Person.AddStateListener> getPersonAddStateListeners()
	{
		return personAddStateListeners;
	}

	public Listeners<SignatureRequest.AddStateListener> getSignatureRequestAddStateListeners()
	{
		return signatureRequestAddStateListeners;
	}

	public Listeners<PersistenceSecretKeySingleton.StateListener> getPersistenceSecretKeySingletonStateListeners()
	{
		return persistenceSecretKeySingletonStateListeners;
	}

	public ListenersByUuid<Nomenclator.Listener> getSubNomenclatorListeners()
	{
		return subNomenclatorListeners;
	}

	public ListenersByUuid<Nomenclator.Listener> getRootNomenclatorListeners()
	{
		return rootNomenclatorListeners;
	}

	public ListenersByUuid<Statement.StateListener> getStatementStateListeners()
	{
		return statementStateListeners;
	}

	public ListenersByUuid<ContextLocal.StateListener> getContextLocalStateListeners()
	{
		return contextLocalStateListeners;
	}

	public ListenersByUuid<StatementAuthority.StateListener> getStatementAuthorityStateListeners()
	{
		return statementAuthorityStateListeners;
	}

	public ListenersByUuid<Person.StateListener> getPersonStateListeners()
	{
		return personStateListeners;
	}

	public ListenersByUuid<SignatureRequest.StateListener> getSignatureRequestStateListeners()
	{
		return signatureRequestStateListeners;
	}

}
