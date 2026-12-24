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
package aletheia.test.unsorted;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.Vector;

import aletheia.test.Test;
import aletheia.utilities.collections.DiamondPriorityDiscardingQueue;

/**
 * Checks that a {@link DiamondPriorityDiscardingQueue} returns its elements in
 * order.
 */
public class UnsortedTest0008 extends Test
{
	/**
	 * The random cases are run for every queue height from 0 to this one.
	 */
	private static final int maxHeight = 5;

	/**
	 * Number of random cases for each height.
	 */
	private static final int repetitions = 10000;

	/**
	 * Inserts the elements to a new queue, extracts them all and compares the
	 * result with the same elements sorted (only the first ones, if they don't
	 * fit in the queue).
	 *
	 * @param height
	 *            The height of the queue.
	 * @param elements
	 *            The elements, in the order they are inserted.
	 * @param verbose
	 *            Print the elements and the result?
	 * @return Is the result the expected one?
	 */
	private static boolean check(int height, List<Integer> elements, boolean verbose)
	{
		DiamondPriorityDiscardingQueue<Integer> queue = new DiamondPriorityDiscardingQueue<>(height);
		queue.addAll(elements);
		List<Integer> actual = new ArrayList<>();
		while (!queue.isEmpty())
			actual.add(queue.poll());

		List<Integer> expected = new ArrayList<>(elements);
		Collections.sort(expected);
		expected = expected.subList(0, Math.min(expected.size(), queue.getCapacity()));

		boolean ok = actual.equals(expected);
		if (verbose)
		{
			System.out.println("Inserted: " + elements);
			System.out.println("Expected: " + expected);
			System.out.println("Actual:   " + actual);
			System.out.println(ok ? "OK" : "WRONG");
			System.out.println();
		}
		return ok;
	}

	/**
	 * Checks that no element of the queue's heap is greater than any of its
	 * children. The heap has the shape of a diamond: in the widening half every
	 * element has two children and, from the widest row on, only one, that is
	 * shared with the element next to it.
	 *
	 * Not called by the test itself. It's meant for debugging: called after
	 * each insertion and each extraction, it tells which one breaks the heap.
	 * The fields it needs are private, so it accesses them by reflection.
	 *
	 * @param queue
	 *            The queue.
	 * @throws RuntimeException
	 *             If the invariant is not satisfied.
	 */
	@SuppressWarnings("unused")
	private static <E> void checkInvariant(DiamondPriorityDiscardingQueue<E> queue)
	{
		try
		{
			Field comparatorField = DiamondPriorityDiscardingQueue.class.getDeclaredField("comparator");
			comparatorField.setAccessible(true);
			@SuppressWarnings("unchecked")
			Comparator<E> comparator = (Comparator<E>) comparatorField.get(queue);
			int height = queue.getHeight();
			Field heapField = DiamondPriorityDiscardingQueue.class.getDeclaredField("heap");
			heapField.setAccessible(true);
			@SuppressWarnings("unchecked")
			Vector<E> heap = (Vector<E>) heapField.get(queue);
			int size = queue.size();
			for (int i = 0; i < size; i++)
			{
				E e = heap.get(i);
				if (i < ((1 << height) - 1))
				{
					// Widening half: two children, like in a binary heap.
					E l = 2 * i + 1 < size ? heap.get(2 * i + 1) : null;
					E r = 2 * i + 2 < size ? heap.get(2 * i + 2) : null;
					if ((l != null && comparator.compare(e, l) > 0) || (r != null && comparator.compare(e, r) > 0))
						throw new RuntimeException("Invariant check fail");
				}
				else
				{
					// Widest row and narrowing half: a single child.
					int j = (3 * (1 << height) + i - 1) / 2;
					E u = j < size ? heap.get(j) : null;
					if (u != null && comparator.compare(e, u) > 0)
						throw new RuntimeException("Invariant check fail");
				}
			}
		}
		catch (NoSuchFieldException | SecurityException | IllegalArgumentException | IllegalAccessException e)
		{
			throw new RuntimeException(e);
		}
	}

	/**
	 * Runs two fixed cases and the random ones.
	 *
	 * @throws Exception
	 *             If any of the results is not the expected one.
	 */
	@Override
	public void run() throws Exception
	{
		boolean ok = true;

		// Fails if remove() treats the first element of the widest row as if it
		// had two children.
		ok &= check(2, Arrays.asList(2, 9, 4, 8, 7, 3, 10, 1, 6, 5), true);

		// Fails if the previous error is corrected, but not the comparison in
		// the narrowing half of the diamond.
		ok &= check(3, Arrays.asList(1, 17, 11, 14, 2, 4, 7, 13, 3, 18, 16, 8, 5, 6, 9, 10, 15, 12), true);

		// Random cases, always the same ones. With twice the capacity, half of
		// the elements are discarded.
		Random random = new Random(0);
		for (int height = 0; height <= maxHeight; height++)
		{
			int capacity = new DiamondPriorityDiscardingQueue<Integer>(height).getCapacity();
			int failures = 0;
			for (int i = 0; i < repetitions; i++)
			{
				List<Integer> elements = new ArrayList<>();
				for (int j = 1; j <= 2 * capacity; j++)
					elements.add(j);
				Collections.shuffle(elements, random);
				if (!check(height, elements, false))
					failures++;
			}
			System.out.println("Height " + height + " (capacity " + capacity + "): " + failures + " wrong of " + repetitions);
			if (failures > 0)
				ok = false;
		}
		if (!ok)
			throw new Exception("The queue does not return the elements in order");
	}

}
