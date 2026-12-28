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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Random;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Supplier;

import aletheia.test.Test;
import aletheia.utilities.collections.BTreeCountedSortedMap;
import aletheia.utilities.collections.CountedIterator;
import aletheia.utilities.collections.CountedSortedMap;

/**
 * Checks that a {@link BTreeCountedSortedMap} and its partial views behave like
 * a {@link TreeMap} with the same entries.
 *
 * The maps are filled and emptied with random operations, always the same ones.
 * Most of the B-trees have a very small order, so they get many levels with few
 * entries.
 */
public class UnsortedTest0010 extends Test
{
	/**
	 * Number of random maps.
	 */
	private static final int repetitions = 10000;

	/**
	 * No map gets that many entries. An iteration that reaches this limit is
	 * considered endless.
	 */
	private static final int iterationLimit = 1000;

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
	 * @param expected
	 *            Computes the expected result.
	 * @param actual
	 *            Computes the actual result.
	 */
	private void check(String method, Supplier<?> expected, Supplier<?> actual)
	{
		Object expectedValue = valueOrException(expected);
		Object actualValue = valueOrException(actual);
		Result result = results.computeIfAbsent(method, m -> new Result());
		result.checks++;
		if (!Objects.equals(expectedValue, actualValue))
		{
			result.failures++;
			if (result.firstFailure == null)
				result.firstFailure = "expected " + expectedValue + ", actual " + actualValue;
		}
	}

	private static void checkIterationLimit(List<?> visited)
	{
		if (visited.size() >= iterationLimit)
			throw new IllegalStateException("Endless iteration");
	}

	private static String toString(Map.Entry<Integer, Integer> entry)
	{
		return entry.getKey() + "=" + entry.getValue();
	}

	/**
	 * The entries of a map in the order they are iterated.
	 */
	private static List<String> iterate(Map<Integer, Integer> map)
	{
		List<String> list = new ArrayList<>();
		for (Map.Entry<Integer, Integer> entry : map.entrySet())
		{
			checkIterationLimit(list);
			list.add(toString(entry));
		}
		return list;
	}

	/**
	 * The entry of a map in the given position.
	 */
	private static Map.Entry<Integer, Integer> entryByOrdinal(SortedMap<Integer, Integer> map, int ordinal)
	{
		if (ordinal < 0 || ordinal >= map.size())
			throw new NoSuchElementException();
		Iterator<Map.Entry<Integer, Integer>> iterator = map.entrySet().iterator();
		for (int i = 0; i < ordinal; i++)
			iterator.next();
		return iterator.next();
	}

	/**
	 * Iterates over a map removing some of the elements.
	 *
	 * @param seed
	 *            Decides which elements are removed.
	 * @return All the visited keys.
	 */
	private static List<Integer> iterateRemoving(Map<Integer, Integer> map, long seed)
	{
		Random random = new Random(seed);
		int ratio = 1 + random.nextInt(3);
		List<Integer> visited = new ArrayList<>();
		Iterator<Integer> iterator = map.keySet().iterator();
		while (iterator.hasNext())
		{
			checkIterationLimit(visited);
			visited.add(iterator.next());
			if (random.nextInt(ratio) == 0)
				iterator.remove();
		}
		return visited;
	}

	/**
	 * The ordinals that the iterator gives for each of the elements.
	 */
	private static List<Integer> iterateOrdinals(CountedSortedMap<Integer, Integer> map)
	{
		List<Integer> ordinals = new ArrayList<>();
		CountedIterator<Integer> iterator = map.keySet().iterator();
		while (iterator.hasNext())
		{
			checkIterationLimit(ordinals);
			iterator.next();
			ordinals.add(iterator.ordinal());
		}
		return ordinals;
	}

	/**
	 * Calls to {@link Iterator#next()} once the iteration is finished, that
	 * must fail and leave the iterator finished.
	 */
	private static boolean nextAtEnd(Map<Integer, Integer> map)
	{
		List<Integer> visited = new ArrayList<>();
		Iterator<Integer> iterator = map.keySet().iterator();
		while (iterator.hasNext())
		{
			checkIterationLimit(visited);
			visited.add(iterator.next());
		}
		try
		{
			iterator.next();
			return false;
		}
		catch (NoSuchElementException e)
		{
			return !iterator.hasNext();
		}
	}

	/**
	 * Checks the internal structure of the B-tree. The method that does it is
	 * not public, so it's accessed by reflection.
	 */
	private void checkStructure(BTreeCountedSortedMap<Integer, Integer> map)
	{
		check("structure", () -> "ok", () -> {
			// An empty tree has no keys to be checked.
			if (map.isEmpty())
				return "ok";
			try
			{
				Method method = BTreeCountedSortedMap.class.getDeclaredMethod("sanityCheck");
				method.setAccessible(true);
				method.invoke(map);
				return "ok";
			}
			catch (InvocationTargetException e)
			{
				return e.getCause();
			}
			catch (ReflectiveOperationException e)
			{
				throw new RuntimeException(e);
			}
		});
	}

	/**
	 * Checks the methods that don't modify the map.
	 *
	 * @param view
	 *            The name of the view, to be prepended to the method names.
	 * @param key
	 *            The key to search for. It's also used as a value.
	 * @param ordinal
	 *            The position to search for.
	 */
	private void checkQueries(String view, SortedMap<Integer, Integer> expected, CountedSortedMap<Integer, Integer> actual, int key, int ordinal)
	{
		check(view + "iterator", () -> iterate(expected), () -> iterate(actual));
		check(view + "iterator.next at end", () -> true, () -> nextAtEnd(actual));
		check(view + "iterator.ordinal", () -> {
			List<Integer> ordinals = new ArrayList<>();
			for (int i = 0; i < expected.size(); i++)
				ordinals.add(i);
			return ordinals;
		}, () -> iterateOrdinals(actual));
		check(view + "size", () -> expected.size(), () -> actual.size());
		check(view + "isEmpty", () -> expected.isEmpty(), () -> actual.isEmpty());
		check(view + "firstKey", () -> expected.firstKey(), () -> actual.firstKey());
		check(view + "lastKey", () -> expected.lastKey(), () -> actual.lastKey());
		// Without the cast to Object it would be the search by ordinal.
		check(view + "get(key)", () -> expected.get(key), () -> actual.get((Object) key));
		check(view + "get(ordinal)", () -> toString(entryByOrdinal(expected, ordinal)), () -> toString(actual.get(ordinal)));
		check(view + "containsKey", () -> expected.containsKey(key), () -> actual.containsKey(key));
		check(view + "containsValue", () -> expected.containsValue(key), () -> actual.containsValue(key));
		if (expected.containsKey(key))
			check(view + "ordinalOfKey", () -> expected.headMap(key).size(), () -> actual.ordinalOfKey(key));
	}

	/**
	 * Does the same random operation to both maps.
	 */
	private void checkOperation(Random random, int range, SortedMap<Integer, Integer> expected, CountedSortedMap<Integer, Integer> actual)
	{
		int key = random.nextInt(range);
		int value = random.nextInt(range);
		int ordinal = random.nextInt(expected.size() + 1);
		switch (random.nextInt(6))
		{
		case 0:
			check("remove(key)", () -> expected.remove(key), () -> actual.remove((Object) key));
			break;
		case 1:
			check("remove(ordinal)", () -> {
				Map.Entry<Integer, Integer> entry = entryByOrdinal(expected, ordinal);
				String string = toString(entry);
				expected.remove(entry.getKey());
				return string;
			}, () -> toString(actual.remove(ordinal)));
			break;
		default:
			check("put", () -> expected.put(key, value), () -> actual.put(key, value));
			break;
		}
		check("contents after operation", () -> iterate(expected), () -> iterate(actual));
	}

	/**
	 * Creates a random map and checks it, its views and the removals through
	 * them.
	 */
	private void checkRandomMap(Random random)
	{
		int order = random.nextInt(5) == 0 ? 16 : 1 + random.nextInt(4);
		int range = random.nextInt(3) == 0 ? 200 : 25;
		Comparator<Integer> comparator = random.nextBoolean() ? null : Collections.reverseOrder();
		SortedMap<Integer, Integer> expected = new TreeMap<>(comparator);
		BTreeCountedSortedMap<Integer, Integer> actual = new BTreeCountedSortedMap<>(order, comparator);

		int operations = random.nextInt(2 * range);
		for (int i = 0; i < operations; i++)
			checkOperation(random, range, expected, actual);
		checkStructure(actual);

		int a = random.nextInt(range);
		int b = random.nextInt(range);
		boolean sorted = comparator == null ? a <= b : a >= b;
		int from = sorted ? a : b;
		int to = sorted ? b : a;

		List<String> views = new ArrayList<>();
		List<SortedMap<Integer, Integer>> expectedViews = new ArrayList<>();
		List<CountedSortedMap<Integer, Integer>> actualViews = new ArrayList<>();
		views.add("");
		expectedViews.add(expected);
		actualViews.add(actual);
		views.add("subMap.");
		expectedViews.add(expected.subMap(from, to));
		actualViews.add(actual.subMap(from, to));
		views.add("headMap.");
		expectedViews.add(expected.headMap(to));
		actualViews.add(actual.headMap(to));
		views.add("tailMap.");
		expectedViews.add(expected.tailMap(from));
		actualViews.add(actual.tailMap(from));
		views.add("tailMap.headMap.");
		expectedViews.add(expected.tailMap(from).headMap(to));
		actualViews.add(actual.tailMap(from).headMap(to));

		for (int i = 0; i < views.size(); i++)
		{
			// The ordinal can be out of the bounds on both sides.
			int ordinal = random.nextInt(expectedViews.get(i).size() + 2) - 1;
			checkQueries(views.get(i), expectedViews.get(i), actualViews.get(i), random.nextInt(range), ordinal);
		}

		// Remove elements through one of the views, that must be removed from
		// the map too.
		int i = random.nextInt(views.size());
		SortedMap<Integer, Integer> expectedView = expectedViews.get(i);
		CountedSortedMap<Integer, Integer> actualView = actualViews.get(i);
		String method;
		if (random.nextInt(3) > 0)
		{
			method = views.get(i) + "iterator.remove";
			long seed = random.nextLong();
			check(method, () -> iterateRemoving(expectedView, seed), () -> iterateRemoving(actualView, seed));
		}
		else
		{
			method = views.get(i) + "clear";
			expectedView.clear();
			check(method, () -> true, () -> {
				actualView.clear();
				return true;
			});
		}
		check(method, () -> iterate(expected), () -> iterate(actual));
		check(method, () -> expected.size(), () -> actual.size());
		checkStructure(actual);
	}

	@Override
	public void run() throws Exception
	{
		Random random = new Random(0);
		for (int i = 0; i < repetitions; i++)
			checkRandomMap(random);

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
			throw new Exception("BTreeCountedSortedMap does not behave as expected");
	}

}
