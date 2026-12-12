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
package mpicbg.models;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Measurements, not tests: each prints what it found (lines starting MEASURE) and asserts nothing. They look at two
 * places where results may still depend on how a run is scheduled, for pp-i51n4.5's report. The class name does not
 * match surefire's default test patterns, so a build never runs it; run it by name:
 * {@code mvn -pl mpicbg -am test -Dtest=DeterminismMeasurements -Dsurefire.failIfNoSpecifiedTests=false}.
 *
 * 1. The coloured schedule's models across thread counts, on larger grids than the property test's. The error
 *    {@link TileConfiguration#updateErrors} computes with an executor adds per-thread partial sums, so its last bits
 *    may depend on the thread count; the error decides when the plateau stops the optimizer.
 * 2. RANSAC draws from {@link AbstractModel#rnd}, one static {@link Random} for the whole JVM, so a pair's draws depend
 *    on how many RANSAC calls the same JVM made before it. Here the same candidates are filtered after 0, 1 and 10
 *    earlier calls, from a reseeded generator each time.
 */
public class DeterminismMeasurements
{
	/**
	 * BigStitcher-Spark Solver's defaults (--maxError 5, --maxIterations 10000, --maxPlateauwidth 200). The optimizer
	 * stops on the plateau only once the error is at or under the maximum, so with these a converged run stops there,
	 * as a production solve does, and the error's last bits take part in the decision.
	 */
	static final double MAX_ALLOWED_ERROR = 5;

	static final int MAX_ITERATIONS = 10000, MAX_PLATEAU_WIDTH = 200;

	@Test
	void colouredScheduleAcrossThreadCounts()
	{
		DeterminismPropertyTest.withSchedule( TileUtil.SCHEDULE_COLORED, () ->
		{
			final int[] threadCounts = { 1, 2, 3, 4, 8, 16 };
			for ( final int[] size : new int[][] { { 4, 4 }, { 8, 8 }, { 12, 12 } } )
			{
				int configurations = 0, runs = 0, modelsDiffer = 0, errorDiffers = 0, iterationsDiffer = 0;
				double largest = 0;
				int fewest = Integer.MAX_VALUE, most = 0;
				final long t0 = System.currentTimeMillis();
				for ( long seed = 1; seed <= 10; ++seed )
				{
					++configurations;
					long[] referenceModels = null;
					long referenceError = 0;
					int referenceIterations = 0;
					for ( final int threads : threadCounts )
						for ( int repetition = 0; repetition < 3; ++repetition )
						{
							final DeterminismFixture.Grid grid = DeterminismFixture.grid( seed, size[ 0 ], size[ 1 ], 6,
									1 + repetition * 17 + threads, TranslationModel3D::new );
							final ErrorStatistic observer = new ErrorStatistic( MAX_PLATEAU_WIDTH + 1 );
							TileUtil.optimizeConcurrently( observer, MAX_ALLOWED_ERROR, MAX_ITERATIONS, MAX_PLATEAU_WIDTH, 1.0,
									grid.tc, grid.tc.getTiles(), grid.tc.getFixedTiles(), threads, false );
							final long[] models = DeterminismFixture.modelBits( grid );
							final long error = Double.doubleToLongBits( grid.tc.getError() );
							final int iterations = observer.n();
							fewest = Math.min( fewest, iterations );
							most = Math.max( most, iterations );
							if ( referenceModels == null )
							{
								referenceModels = models;
								referenceError = error;
								referenceIterations = iterations;
								continue;
							}
							++runs;
							if ( !Arrays.equals( referenceModels, models ) )
							{
								++modelsDiffer;
								largest = Math.max( largest, DeterminismFixture.maxAbsDifference( referenceModels, models ) );
							}
							if ( error != referenceError )
								++errorDiffers;
							if ( iterations != referenceIterations )
								++iterationsDiffer;
						}
				}
				System.out.printf( "MEASURE item 1, coloured schedule, max error %.1f, max iterations %d, plateau %d, %dx%d grid "
						+ "(+3 tiles), threads %s x 3 repetitions: "
						+ "%d configurations, %d runs against the first 1-thread run; models differ in %d, the error's bits in %d, "
						+ "the iteration count in %d; largest model difference %.3g; iterations %d to %d; %.1f s%n",
						MAX_ALLOWED_ERROR, MAX_ITERATIONS, MAX_PLATEAU_WIDTH,
						size[ 0 ], size[ 1 ], Arrays.toString( threadCounts ), configurations, runs, modelsDiffer, errorDiffers,
						iterationsDiffer, largest, fewest, most, ( System.currentTimeMillis() - t0 ) / 1000.0 );
			}
		} );
	}

	static final int RANSAC_ITERATIONS = 10000, MIN_NUM_INLIERS = 12;

	static final double MAX_EPSILON = 5, MIN_INLIER_RATIO = 0.1, MAX_TRUST = 4;

	@Test
	void ransacAfterEarlierCallsInTheSameJvm() throws Exception
	{
		final int sets = 60;
		final int[] earlier = { 1, 10 };
		final int[] inliersDiffer = new int[ earlier.length ], modelsDiffer = new int[ earlier.length ], outcomeDiffers = new int[ earlier.length ];
		final double[] largest = new double[ earlier.length ];
		/** [earlier][noise level]: sets whose inliers differ, by the noise their inliers were drawn with */
		final int[][] byNoise = new int[ earlier.length ][ 3 ];
		int found = 0;
		final long t0 = System.currentTimeMillis();
		for ( int p = 0; p < sets; ++p )
		{
			final Filtered reference = filterAfter( p, 0 );
			if ( reference.found )
				++found;
			for ( int e = 0; e < earlier.length; ++e )
			{
				final Filtered other = filterAfter( p, earlier[ e ] );
				if ( other.found != reference.found )
					++outcomeDiffers[ e ];
				if ( !other.inliers.equals( reference.inliers ) )
				{
					++inliersDiffer[ e ];
					++byNoise[ e ][ Math.floorMod( p, 3 ) ];
				}
				if ( !Arrays.equals( other.model, reference.model ) )
				{
					++modelsDiffer[ e ];
					largest[ e ] = Math.max( largest[ e ], DeterminismFixture.maxAbsDifference( other.model, reference.model ) );
				}
			}
		}
		for ( int e = 0; e < earlier.length; ++e )
			System.out.printf( "MEASURE item 2, RANSAC (AffineModel3D, %d iterations, epsilon %.1f, min ratio %.2f, min inliers %d, "
					+ "max trust %.1f), %d candidate sets of 40 inliers (noise 0.5, 1.5 or 3.0) and 40 outliers, %d found a model; "
					+ "after %d earlier call(s) in the same JVM: the outcome differs in %d, the inlier set in %d "
					+ "(noise 0.5: %d, 1.5: %d, 3.0: %d, of %d each), the model in %d; largest model difference %.3g; %.1f s in all%n",
					RANSAC_ITERATIONS, MAX_EPSILON, MIN_INLIER_RATIO, MIN_NUM_INLIERS, MAX_TRUST, sets, found, earlier[ e ],
					outcomeDiffers[ e ], inliersDiffer[ e ], byNoise[ e ][ 0 ], byNoise[ e ][ 1 ], byNoise[ e ][ 2 ], sets / 3,
					modelsDiffer[ e ], largest[ e ], ( System.currentTimeMillis() - t0 ) / 1000.0 );
	}

	/**
	 * As a Spark executor runs its matching tasks, 8 at a time in one JVM: each set is filtered while 7 other threads
	 * filter other sets at the same moment, all drawing from the one {@link AbstractModel#rnd}. Each set is compared
	 * with its filtering alone, from the same reseeded generator.
	 */
	@Test
	void ransacWithConcurrentCallsInTheSameJvm() throws Exception
	{
		final int sets = 60, others = 7, rounds = 3;
		final int[] inliersDiffer = new int[ rounds ];
		final int[][] byNoise = new int[ rounds ][ 3 ];
		final long t0 = System.currentTimeMillis();
		for ( int p = 0; p < sets; ++p )
		{
			final Filtered reference = filterAfter( p, 0 );
			for ( int r = 0; r < rounds; ++r )
			{
				final int set = p, round = r;
				final java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier( others + 1 );
				final List< Thread > threads = new ArrayList<>();
				AbstractModel.rnd.setSeed( 69997 );
				for ( int t = 1; t <= others; ++t )
				{
					final long otherSeed = 200000 + 10000L * set + 100L * round + t;
					final Thread thread = new Thread( () ->
					{
						try
						{
							start.await();
							filter( candidates( otherSeed ) );
						}
						catch ( final Exception e )
						{
							throw new RuntimeException( e );
						}
					} );
					threads.add( thread );
					thread.start();
				}
				start.await();
				final Filtered concurrent = filter( candidates( set ) );
				for ( final Thread thread : threads )
					thread.join();
				if ( !concurrent.inliers.equals( reference.inliers ) )
				{
					++inliersDiffer[ r ];
					++byNoise[ r ][ Math.floorMod( p, 3 ) ];
				}
			}
		}
		for ( int r = 0; r < rounds; ++r )
			System.out.printf( "MEASURE item 2, RANSAC as above, %d sets each filtered while %d other threads filter other sets "
					+ "(round %d): the inlier set differs from filtering alone in %d (noise 0.5: %d, 1.5: %d, 3.0: %d, of %d each); "
					+ "%.1f s in all%n", sets, others, r + 1, inliersDiffer[ r ], byNoise[ r ][ 0 ], byNoise[ r ][ 1 ], byNoise[ r ][ 2 ],
					sets / 3, ( System.currentTimeMillis() - t0 ) / 1000.0 );
	}

	static final class Filtered
	{
		boolean found;

		List< Integer > inliers = new ArrayList<>();

		long[] model = new long[ 12 ];
	}

	/** Reseeds the JVM's RANSAC generator as a fresh JVM has it, makes {@code earlierCalls} other calls, then filters set p. */
	static Filtered filterAfter( final int p, final int earlierCalls ) throws Exception
	{
		AbstractModel.rnd.setSeed( 69997 );
		for ( int q = 1; q <= earlierCalls; ++q )
			filter( candidates( 100000 + 1000L * p + q ) );
		return filter( candidates( p ) );
	}

	static Filtered filter( final List< PointMatch > candidates ) throws Exception
	{
		final Map< PointMatch, Integer > index = new IdentityHashMap<>();
		for ( int i = 0; i < candidates.size(); ++i )
			index.put( candidates.get( i ), i );
		final AffineModel3D model = new AffineModel3D();
		final List< PointMatch > inliers = new ArrayList<>();
		final Filtered out = new Filtered();
		out.found = model.filterRansac( candidates, inliers, RANSAC_ITERATIONS, MAX_EPSILON, MIN_INLIER_RATIO, MIN_NUM_INLIERS, MAX_TRUST );
		for ( final PointMatch m : inliers )
			out.inliers.add( index.get( m ) );
		Collections.sort( out.inliers );
		final double[] a = model.getMatrix( null );
		for ( int i = 0; i < 12; ++i )
			out.model[ i ] = Double.doubleToLongBits( a[ i ] );
		return out;
	}

	/** 40 matches of a random affine with noise 0.5, 1.5 or 3.0 (by seed), and 40 random outliers, shuffled. */
	static List< PointMatch > candidates( final long seed )
	{
		final Random rnd = new Random( seed );
		final double[] m = new double[ 12 ];
		for ( int i = 0; i < 12; ++i )
			m[ i ] = ( i % 4 == 3 ) ? DeterminismFixture.uniform( rnd, 20 ) : ( ( i / 4 == i % 4 ) ? 1 : 0 ) + DeterminismFixture.uniform( rnd, 0.02 );
		final AffineModel3D truth = new AffineModel3D();
		truth.set( m[ 0 ], m[ 1 ], m[ 2 ], m[ 3 ], m[ 4 ], m[ 5 ], m[ 6 ], m[ 7 ], m[ 8 ], m[ 9 ], m[ 10 ], m[ 11 ] );
		final double noise = new double[] { 0.5, 1.5, 3.0 }[ ( int ) Math.floorMod( seed, 3L ) ];
		final List< PointMatch > out = new ArrayList<>( 80 );
		for ( int i = 0; i < 40; ++i )
		{
			final Point a = DeterminismFixture.point( rnd, 200 );
			final double[] b = truth.apply( a.getL() );
			for ( int d = 0; d < 3; ++d )
				b[ d ] += rnd.nextGaussian() * noise;
			out.add( new PointMatch( a, new Point( b ) ) );
		}
		for ( int i = 0; i < 40; ++i )
			out.add( new PointMatch( DeterminismFixture.point( rnd, 200 ), DeterminismFixture.point( rnd, 200 ) ) );
		Collections.shuffle( out, rnd );
		return out;
	}
}
