/*******************************************************************************
 * Copyright (c) 2014, 2016 Quim Testar.
 *
 * This file is part of the Aletheia Proof Assistant.
 *
 * The Aletheia Proof Assistant is free software: you can redistribute it
 * and/or modify it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * The Aletheia Proof Assistant is distributed in the hope that it will be
 * useful, but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with the Aletheia Proof Assistant.
 * If not, see <http://www.gnu.org/licenses/>.
 ******************************************************************************/
package aletheia.protocol.collection;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.List;

import aletheia.protocol.Protocol;
import aletheia.protocol.ProtocolException;
import aletheia.protocol.ProtocolInfo;
import aletheia.utilities.collections.BufferedList;

@ProtocolInfo(availableVersions = 0)
public abstract class AbstractIterableProtocol<E, I extends Iterable<E>> extends Protocol<I>
{
	private final ListProtocol<E> listProtocol;

	public AbstractIterableProtocol(int requiredVersion, Protocol<E> elementProtocol)
	{
		super(0);
		checkVersionAvailability(AbstractIterableProtocol.class, requiredVersion);
		this.listProtocol = new ListProtocol<>(0, elementProtocol);
	}

	@Override
	public void send(DataOutput out, I iterable) throws IOException
	{
		listProtocol.send(out, new BufferedList<>(iterable));
	}

	protected abstract I makeIterable(List<E> list);

	@Override
	public I recv(DataInput in) throws IOException, ProtocolException
	{
		return makeIterable(listProtocol.recv(in));
	}

	@Override
	public void skip(DataInput in) throws IOException, ProtocolException
	{
		listProtocol.skip(in);
	}

}
