/*-
 * #%L
 * MPICBG Core Library.
 * %%
 * Copyright (C) 2008 - 2025 Stephan Saalfeld et. al.
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 2 of the
 * License, or (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-2.0.html>.
 * #L%
 */
/**
 * License: GPL
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License 2
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */
package mpicbg.models;

import ij.IJ;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 *
 *
 * @author Albert Cardona
 * @author Stephan Saalfeld &lt;saalfelds@janelia.hhmi.org&gt;
 * @author Michael Innerberger
 */
public class TileUtil
{

	/**
	 * Returns a lazy collection of arrays of {@link Tile}, where none of the tiles of one specific array
	 * are connected to any of the tiles in that same array.
	 *
	 * Assumes that all tiles are not connected to all tiles, otherwise this operation will be very expensive
	 * and the returned arrays will contain a single {@link Tile} each.
	 *
	 * @param tiles The {@link Set} of {@link Tile}, where each {@link Tile} contains a {@link Set} of other {@link Tile} to whom it is connected with {@link PointMatch}es.
	 * @param maxArrayElements The maximum number of tiles to include in any one of the returned arrays.
	 * @return A {@link Collection} of {@link Tile} arrays, where, within each array, no one {@link Tile} is connected to any of the other {@link Tile} of the array.
	 */
	static public final Iterable< Tile< ? >[] > generateIndependentGroups(
			final Set< Tile < ? > > tiles,
			final int maxArrayElements )
	{
		return new Iterable<Tile<?>[]>()
		{
			@Override
			public final Iterator<Tile<?>[]> iterator()
			{
				return new Iterator<Tile<?>[]>()
				{
					/**
					 * Set of remaining tiles, which has been shuffled to try to minimize
					 * the probability that neighboring tiles are adjacent when iterating.
					 */
					final HashSet<Tile<?>> remaining = new HashSet<Tile<?>>( shuffle(tiles) );

					private final Collection<Tile<?>> shuffle( final Collection<Tile<?>> ts ) {
						final ArrayList<Tile<?>> s = new ArrayList<Tile<?>>( ts );
						Collections.shuffle( s );
						return s;
					}

					@Override
					public final boolean hasNext() {
						return remaining.size() > 0;
					}

					@Override
					public Tile<?>[] next() {
						final Tile<?>[] array = new Tile[ maxArrayElements ];
						final Iterator<Tile<?>> it = remaining.iterator();
						array[0] = it.next();
						it.remove();
						int next = 1;
						while (next < maxArrayElements && it.hasNext()) {
							final Tile<?> t = it.next();
							for (int i=0; i<next; ++i) {
								if (array[i].getConnectedTiles().contains(t)) {
									continue;
								} else {
									array[next] = t;
									next += 1;
									it.remove();
									break;
								}
							}
						}
						if (maxArrayElements != next) {
							final Tile<?>[] a = new Tile[ next ];
							System.arraycopy(array, 0, a, 0, next);
							return a;
						}
						return array;
					}

					@Override
					public void remove() {
						throw new UnsupportedOperationException();
					}
				};
			}
		};
	}

	/**
	 * Seed for the per-iteration shuffle of the free tiles, overridable with
	 * -Dmpicbg.models.TileUtil.seed=&lt;long&gt;.
	 *
	 * The optimizer applies the tiles in a random order every iteration, so the solution it
	 * lands on depends on that order. Seeding it makes the order reproducible, and changing
	 * the seed re-draws it deliberately (useful to test whether a poor solve is the data or
	 * the draw). This alone does not make the result reproducible: with more than one thread
	 * the tiles are applied by a work-stealing pool, so the schedule still varies per run.
	 */
	static public final String SEED_PROPERTY = "mpicbg.models.TileUtil.seed";

	static public long defaultSeed() {

		return Long.getLong(SEED_PROPERTY, 69997L);
	}

	/**
	 * How a sweep applies the free tiles, overridable with
	 * -Dmpicbg.models.TileUtil.schedule=&lt;workstealing|colored&gt;.
	 *
	 * {@link #SCHEDULE_WORK_STEALING} (the default) hands the tiles to a work-stealing
	 * pool, deferring a tile whose neighbour is being processed. It is fast, but which
	 * thread gets which tile depends on timing, so the sweep order - and with it the
	 * solution the optimizer lands on - varies from run to run.
	 *
	 * {@link #SCHEDULE_COLORED} instead pre-partitions the tiles into classes of mutually
	 * unconnected tiles ({@link #colorClasses}) and applies one class at a time. Tiles
	 * within a class share no {@link PointMatch}, so their order does not matter and the
	 * result no longer depends on the schedule.
	 */
	static public final String SCHEDULE_PROPERTY = "mpicbg.models.TileUtil.schedule";

	static public final String SCHEDULE_WORK_STEALING = "workstealing";

	static public final String SCHEDULE_COLORED = "colored";

	static public String defaultSchedule() {

		return System.getProperty(SCHEDULE_PROPERTY, SCHEDULE_WORK_STEALING);
	}

	static public void optimizeConcurrently(
			final ErrorStatistic observer,
			final double maxAllowedError,
			final int maxIterations,
			final int maxPlateauwidth,
			final double damp,
			final TileConfiguration tc,
			final Set<Tile<?>> tiles,
			final Set<Tile<?>> fixedTiles,
			final int nThreads) {

		optimizeConcurrently(observer,
							 maxAllowedError,
							 maxIterations,
							 maxPlateauwidth,
							 damp,
							 tc,
							 tiles,
							 fixedTiles,
							 nThreads,
							 false);
	}

	static public void optimizeConcurrently(
			final ErrorStatistic observer,
			final double maxAllowedError,
			final int maxIterations,
			final int maxPlateauwidth,
			final double damp,
			final TileConfiguration tc,
			final Set<Tile<?>> tiles,
			final Set<Tile<?>> fixedTiles,
			final int nThreads,
			final boolean verbose) {

		optimizeConcurrently(observer,
							 maxAllowedError,
							 maxIterations,
							 maxPlateauwidth,
							 damp,
							 tc,
							 tiles,
							 fixedTiles,
							 nThreads,
							 verbose,
							 defaultSeed());
	}

	static public void optimizeConcurrently(
			final ErrorStatistic observer,
			final double maxAllowedError,
			final int maxIterations,
			final int maxPlateauwidth,
			final double damp,
			final TileConfiguration tc,
			final Set<Tile<?>> tiles,
			final Set<Tile<?>> fixedTiles,
			final int nThreads,
			final boolean verbose,
			final long seed) {

		if (SCHEDULE_COLORED.equals(defaultSchedule())) {
			optimizeColored(observer, maxAllowedError, maxIterations, maxPlateauwidth, damp, tc, tiles, fixedTiles, nThreads, verbose);
			return;
		}

		// only ThreadPoolExecutors know how many threads are currently running
		final ThreadPoolExecutor executor = (ThreadPoolExecutor) Executors.newFixedThreadPool(nThreads);

		try {
			final long t0 = System.currentTimeMillis();

			final List<Tile<?>> freeTiles = new ArrayList<>(tiles.size() - fixedTiles.size());
			for (final Tile<?> t : tiles) {
				if (fixedTiles.contains(t)) continue;
				if (t.getMatches().isEmpty()) continue;
				freeTiles.add(t);
			}
			sortDeterministically(freeTiles);
			final Random rnd = new Random(seed);
			Collections.shuffle(freeTiles, rnd);

			final long t1 = System.currentTimeMillis();
			System.out.println("Shuffling took " + (t1 - t0) + " ms");

			/* initialize the configuration with the current model of each tile */
			tc.apply(executor);

			final long t2 = System.currentTimeMillis();
			System.out.println("First apply took " + (t2 - t1) + " ms");

			int i = 0;
			boolean proceed = i < maxIterations;
			final Set<Tile<?>> executingTiles = ConcurrentHashMap.newKeySet();

			while (proceed) {
				Collections.shuffle(freeTiles, rnd);
				final Deque<Tile<?>> pending = new ConcurrentLinkedDeque<>(freeTiles);
				final List<Future<Void>> tasks = new ArrayList<>(nThreads);

				for (int j = 0; j < nThreads; j++) {
					final boolean cleanUp = (j == 0);
					tasks.add(executor.submit(() -> fitAndApplyWorker(pending, executingTiles, damp, cleanUp)));
				}

				for (final Future<Void> task : tasks) {
					try {
						task.get();
					} catch (final InterruptedException | ExecutionException e) {
						throw new RuntimeException(e);
					}
				}

				tc.updateErrors(executor);
				observer.add(tc.getError());

				if (verbose) {
					IJ.log(i + ": " + tc.getError() + " " + observer.max);
				}

				if (i > maxPlateauwidth) {
					proceed = tc.getError() > maxAllowedError;

					int d = maxPlateauwidth;
					while (!proceed && d >= 1) {
						try {
							proceed = Math.abs(observer.getWideSlope(d)) > 0.0001;
						} catch (final Exception e) {
							e.printStackTrace();
						}
						d /= 2;
					}
				}

				proceed &= ++i < maxIterations;
			}

			final long t3 = System.currentTimeMillis();

			System.out.println("Concurrent tile optimization: " + i + " iterations in " + (t3 - t2) + " ms (" + (i > 0 ? (t3 - t2) / i : 0) + " ms/iter), total took " + (t3 - t0) + " ms");

		} finally {
			executor.shutdownNow();
		}
	}

	/**
	 * Deterministic variant of {@link #optimizeConcurrently}: the free tiles are partitioned
	 * into classes of mutually unconnected tiles and applied one class at a time.
	 *
	 * A {@link Tile#apply(double)} writes the world coordinates of that tile's own points,
	 * and {@link Tile#fitModel()} reads the points of its connected tiles, so two tiles may
	 * only be applied concurrently if they are not connected - which is exactly what a class
	 * guarantees. The order within a class therefore cannot affect the result, and the class
	 * order is fixed, so the whole sweep is independent of thread scheduling. Fixed tiles are
	 * never applied and so never conflict.
	 *
	 * Convergence is tested exactly as in {@link #optimizeConcurrently}.
	 */
	static public void optimizeColored(
			final ErrorStatistic observer,
			final double maxAllowedError,
			final int maxIterations,
			final int maxPlateauwidth,
			final double damp,
			final TileConfiguration tc,
			final Set<Tile<?>> tiles,
			final Set<Tile<?>> fixedTiles,
			final int nThreads,
			final boolean verbose) {

		final ThreadPoolExecutor executor = (ThreadPoolExecutor) Executors.newFixedThreadPool(nThreads);

		try {
			final long t0 = System.currentTimeMillis();

			final List<Tile<?>> freeTiles = new ArrayList<>(tiles.size() - fixedTiles.size());
			for (final Tile<?> t : tiles) {
				if (fixedTiles.contains(t)) continue;
				if (t.getMatches().isEmpty()) continue;
				freeTiles.add(t);
			}
			sortDeterministically(freeTiles);

			final List<List<Tile<?>>> classes = colorClasses(freeTiles);

			final long t1 = System.currentTimeMillis();
			System.out.println("Coloring " + freeTiles.size() + " tiles into " + classes.size() + " classes took " + (t1 - t0) + " ms");

			/* initialize the configuration with the current model of each tile */
			tc.apply(executor);

			final long t2 = System.currentTimeMillis();
			System.out.println("First apply took " + (t2 - t1) + " ms");

			int i = 0;
			boolean proceed = i < maxIterations;

			while (proceed) {
				for (final List<Tile<?>> tilesOfColor : classes)
					applyConcurrently(tilesOfColor, damp, executor, nThreads);

				tc.updateErrors(executor);
				observer.add(tc.getError());

				if (verbose) {
					IJ.log(i + ": " + tc.getError() + " " + observer.max);
				}

				if (i > maxPlateauwidth) {
					proceed = tc.getError() > maxAllowedError;

					int d = maxPlateauwidth;
					while (!proceed && d >= 1) {
						try {
							proceed = Math.abs(observer.getWideSlope(d)) > 0.0001;
						} catch (final Exception e) {
							e.printStackTrace();
						}
						d /= 2;
					}
				}

				proceed &= ++i < maxIterations;
			}

			final long t3 = System.currentTimeMillis();

			System.out.println("Colored tile optimization: " + i + " iterations in " + (t3 - t2) + " ms (" + (i > 0 ? (t3 - t2) / i : 0) + " ms/iter), total took " + (t3 - t0) + " ms");

		} finally {
			executor.shutdownNow();
		}
	}

	/**
	 * Partition tiles into classes such that no class holds two connected tiles.
	 *
	 * Greedy: each tile takes the lowest class that none of its neighbours has taken yet,
	 * which needs at most (max degree + 1) classes - about nine for a tile grid, so the
	 * classes stay large enough to keep a pool busy. Deterministic for a given input order,
	 * so pass a list that is itself deterministic ({@link #sortDeterministically}).
	 */
	static List<List<Tile<?>>> colorClasses(final List<Tile<?>> tiles) {

		final HashMap<Tile<?>, Integer> colorOf = new HashMap<>();
		final List<List<Tile<?>>> classes = new ArrayList<>();

		for (final Tile<?> tile : tiles) {
			final Set<Integer> used = new HashSet<>();
			for (final Tile<?> connected : tile.getConnectedTiles()) {
				final Integer color = colorOf.get(connected);
				if (color != null)
					used.add(color);
			}

			int color = 0;
			while (used.contains(color))
				++color;

			colorOf.put(tile, color);
			while (classes.size() <= color)
				classes.add(new ArrayList<>());
			classes.get(color).add(tile);
		}

		return classes;
	}

	/**
	 * Fit and apply every tile of one class in parallel.
	 *
	 * The tiles of a class are unconnected, so neither the order they are applied in nor
	 * the way they are handed to threads can affect the result - which lets the workers
	 * take the next tile whenever they are free, instead of being given a fixed slice each.
	 * Tiles differ in how many point matches they carry, so fixed slices finish at
	 * different times, and a slice-per-thread split also idles part of the pool whenever a
	 * class holds fewer tiles than the split's rounding assumes (80 tiles over 64 threads
	 * became 40 slices of two, leaving 24 threads with nothing to do).
	 */
	private static void applyConcurrently(
			final List<Tile<?>> tilesOfColor,
			final double damp,
			final ThreadPoolExecutor executor,
			final int nThreads) {

		final int n = tilesOfColor.size();
		final AtomicInteger nextTile = new AtomicInteger();
		final int nTasks = Math.min(nThreads, n);
		final List<Future<Void>> tasks = new ArrayList<>(nTasks);

		for (int j = 0; j < nTasks; j++) {
			tasks.add(executor.submit(() -> {
				for (int k = nextTile.getAndIncrement(); k < n; k = nextTile.getAndIncrement()) {
					final Tile<?> tile = tilesOfColor.get(k);
					tile.fitModel();
					tile.apply(damp);
				}
				return null;
			}));
		}

		for (final Future<Void> task : tasks) {
			try {
				task.get();
			} catch (final InterruptedException | ExecutionException e) {
				throw new RuntimeException(e);
			}
		}
	}

	/**
	 * Order the free tiles by the (fixed) local coordinates of their {@link PointMatch}es.
	 *
	 * They arrive in the iteration order of a {@link java.util.HashSet}, which follows
	 * identity hash codes and therefore differs from run to run; seeding the shuffle only
	 * makes the permutation reproducible, not the list it permutes. All tile models are
	 * identical at this point, so their point matches are the only stable identity available.
	 * Tiles without matches have no key and go last; they are never applied.
	 */
	static void sortDeterministically(final List<Tile<?>> tiles) {

		final HashMap<Tile<?>, double[]> keys = new HashMap<>();

		for (final Tile<?> t : tiles) {
			double[] min = null;
			for (final PointMatch pm : t.getMatches())
				if (min == null || compare(pm.getP1().getL(), min) < 0)
					min = pm.getP1().getL();
			keys.put(t, min);
		}

		tiles.sort((a, b) -> compare(keys.get(a), keys.get(b)));
	}

	private static int compare(final double[] a, final double[] b) {

		// a tile without point matches has no key; it is never applied and contributes
		// nothing to the error, so sort those last and leave the others' order untouched
		if (a == null || b == null)
			return a == null ? (b == null ? 0 : 1) : -1;

		for (int d = 0; d < Math.min(a.length, b.length); ++d) {
			final int c = Double.compare(a[d], b[d]);
			if (c != 0) return c;
		}
		return 0;
	}

	private static Void fitAndApplyWorker(
			final Deque<Tile<?>> pendingTiles,
			final Set<Tile<?>> executingTiles,
			final double damp,
			final boolean cleanUp
	) throws NotEnoughDataPointsException, IllDefinedDataPointsException {

		final int n = pendingTiles.size();
		for (int i = 0; (i < n) || cleanUp; i++){
			// the polled tile can only be null if the deque is empty, i.e., there is no more work
			final Tile<?> tile = pendingTiles.pollFirst();
			if (tile == null)
				return null;

			executingTiles.add(tile);
			final boolean canBeProcessed = Collections.disjoint(tile.getConnectedTiles(), executingTiles);

			if (canBeProcessed) {
				try {
					tile.fitModel();
					tile.apply(damp);
				} finally {
					// clean up if there was an exception, otherwise this can cause a deadlock
					executingTiles.remove(tile);
				}
			} else {
				executingTiles.remove(tile);
				pendingTiles.addLast(tile);
			}
		}
		return null;
	}
}
