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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Supplier;

import aletheia.test.Test;
import aletheia.utilities.collections.ReverseSortedSet;

/**
 * Checks that a {@link ReverseSortedSet} behaves like a {@link TreeSet} with
 * the same elements and the reverse comparator.
 *
 * It's exhaustive for small sets: every subset of the integers from 0 to
 * {@link #maxElement} is checked with every bound, including the ones that are
 * not in the set and the ones beyond its extremes.
 */
public class UnsortedTest0009 extends Test
{
	private static final int maxElement = 5;

	/**
	 * The results of the checks of a method.
	 */
	private static class Result
	{
		private int checks = 0;
		private int failures = 0;
		private String firstFailure = null;
	}

	/**
	 * The results by method name, in the order they are first checked.
	 */
	private final Map<String, Result> results = new LinkedHashMap<>();

	/**
	 * The value returned by a supplier or, if it throws an exception, the class
	 * of that exception. That way, throwing an exception can also be the
	 * expected result.
	 */
	private static Object valueOrException(Supplier<?> supplier)
	{
		try
		{
			return supplier.get();
		}
		catch (RuntimeException e)
		{
			return e.getClass();
		}
	}

	/**
	 * Compares the expected and the actual results and registers it.
	 *
	 * @param method
	 *            The name of the method being checked.
	 * @param description
	 *            The particular case, to be printed if it's the first that
	 *            fails.
	 * @param expected
	 *            Computes the expected result.
	 * @param actual
	 *            Computes the actual result.
	 */
	private void check(String method, String description, Supplier<?> expected, Supplier<?> actual)
	{
		Object expectedValue = valueOrException(expected);
		Object actualValue = valueOrException(actual);
		Result result = results.computeIfAbsent(method, m -> new Result());
		result.checks++;
		if (!expectedValue.equals(actualValue))
		{
			result.failures++;
			if (result.firstFailure == null)
				result.firstFailure = description + ": expected " + expectedValue + ", actual " + actualValue;
		}
	}

	/**
	 * The elements of a collection in the order they are iterated.
	 */
	private static List<Integer> iterate(Collection<Integer> collection)
	{
		List<Integer> list = new ArrayList<>();
		for (Integer e : collection)
			list.add(e);
		return list;
	}

	/**
	 * Calls to {@link Collection#toArray(Object[])} with an array filled with a
	 * mark, so the positions that are overwritten can be told.
	 *
	 * @return The contents of the returned array and whether it is the same one
	 *         that was given.
	 */
	private static String toArray(Collection<Integer> collection, int length)
	{
		Integer[] given = new Integer[length];
		Arrays.fill(given, -99);
		Integer[] returned = collection.toArray(given);
		return Arrays.toString(returned) + (returned == given ? " (same array)" : " (new array)");
	}

	/**
	 * Checks the methods that don't modify the set.
	 *
	 * @param inner
	 *            The set to reverse.
	 */
	private void checkQueries(SortedSet<Integer> inner)
	{
		SortedSet<Integer> actual = new ReverseSortedSet<>(inner);
		Comparator<? super Integer> comparator = Collections.reverseOrder(inner.comparator());
		SortedSet<Integer> expected = new TreeSet<>(comparator);
		expected.addAll(inner);
		String description = "reverse of " + inner;

		check("iterator", description, () -> iterate(expected), () -> iterate(actual));
		check("size", description, () -> expected.size(), () -> actual.size());
		check("isEmpty", description, () -> expected.isEmpty(), () -> actual.isEmpty());
		check("first", description, () -> expected.first(), () -> actual.first());
		check("last", description, () -> expected.last(), () -> actual.last());
		check("toString", description, () -> expected.toString(), () -> actual.toString());
		check("toArray()", description, () -> Arrays.toString(expected.toArray()), () -> Arrays.toString(actual.toArray()));

		// Arrays that are too short, of the exact length and too long.
		for (int i = 0; i <= inner.size() + 2; i++)
		{
			int length = i;
			check("toArray(T[])", description + ", length " + length, () -> toArray(expected, length), () -> toArray(actual, length));
		}

		for (int i = -1; i <= maxElement + 1; i++)
		{
			int a = i;
			check("contains", description + ", " + a, () -> expected.contains(a), () -> actual.contains(a));
			check("headSet", description + ", to " + a, () -> iterate(expected.headSet(a)), () -> iterate(actual.headSet(a)));
			check("tailSet", description + ", from " + a, () -> iterate(expected.tailSet(a)), () -> iterate(actual.tailSet(a)));
			for (int j = -1; j <= maxElement + 1; j++)
			{
				int b = j;
				check("comparator", description + ", " + a + " and " + b, () -> Integer.signum(comparator.compare(a, b)),
						() -> Integer.signum(actual.comparator().compare(a, b)));
				// The result of an interval with the bounds swapped is not
				// checked.
				if (comparator.compare(a, b) <= 0)
					check("subSet", description + ", from " + a + " to " + b, () -> iterate(expected.subSet(a, b)), () -> iterate(actual.subSet(a, b)));
			}
		}
	}

	/**
	 * Checks the methods that modify the set. The changes must be done to the
	 * inner set.
	 *
	 * @param inner
	 *            The set to reverse. It's not modified, copies of it are used.
	 */
	private void checkModifications(SortedSet<Integer> inner)
	{
		String description = "reverse of " + inner;
		for (int i = 0; i <= maxElement; i++)
		{
			int a = i;

			SortedSet<Integer> expectedAdd = new TreeSet<>(inner);
			SortedSet<Integer> actualAdd = new TreeSet<>(inner);
			check("add", description + ", " + a, () -> expectedAdd.add(a), () -> new ReverseSortedSet<>(actualAdd).add(a));
			check("add", description + ", " + a, () -> iterate(expectedAdd), () -> iterate(actualAdd));

			SortedSet<Integer> expectedRemove = new TreeSet<>(inner);
			SortedSet<Integer> actualRemove = new TreeSet<>(inner);
			check("remove", description + ", " + a, () -> expectedRemove.remove(a), () -> new ReverseSortedSet<>(actualRemove).remove(a));
			check("remove", description + ", " + a, () -> iterate(expectedRemove), () -> iterate(actualRemove));

			// Removes an element while iterating, that must go on with the
			// rest.
			SortedSet<Integer> actualIterator = new TreeSet<>(inner);
			List<Integer> visited = new ArrayList<>();
			Iterator<Integer> iterator = new ReverseSortedSet<>(actualIterator).iterator();
			while (iterator.hasNext())
			{
				Integer e = iterator.next();
				visited.add(e);
				if (e.equals(a))
					iterator.remove();
			}
			check("iterator.remove", description + ", " + a, () -> iterate(expectedRemove), () -> iterate(actualIterator));
			check("iterator.remove", description + ", " + a + ", visited", () -> iterate(new ReverseSortedSet<>(inner)), () -> visited);
		}

		SortedSet<Integer> actualClear = new TreeSet<>(inner);
		new ReverseSortedSet<>(actualClear).clear();
		check("clear", description, () -> Collections.emptyList(), () -> iterate(actualClear));
	}

	@Override
	public void run() throws Exception
	{
		// Every bit of the mask tells if an element is in the set.
		for (int mask = 0; mask < 1 << (maxElement + 1); mask++)
		{
			SortedSet<Integer> natural = new TreeSet<>();
			for (int i = 0; i <= maxElement; i++)
				if ((mask & (1 << i)) != 0)
					natural.add(i);
			checkQueries(natural);
			checkModifications(natural);

			// The same elements in a set that has its own comparator.
			SortedSet<Integer> withComparator = new TreeSet<>(Collections.reverseOrder());
			withComparator.addAll(natural);
			checkQueries(withComparator);
			checkModifications(withComparator);
		}

		boolean ok = true;
		for (Map.Entry<String, Result> e : results.entrySet())
		{
			Result result = e.getValue();
			System.out.println(e.getKey() + ": " + result.failures + " wrong of " + result.checks);
			if (result.failures > 0)
			{
				System.out.println("\t" + result.firstFailure);
				ok = false;
			}
		}
		if (!ok)
			throw new Exception("ReverseSortedSet does not behave as expected");
	}

}
