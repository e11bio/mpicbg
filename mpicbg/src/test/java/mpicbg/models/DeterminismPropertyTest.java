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

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Determinism properties of the e11bio fork's fixes, on generated inputs (see {@link DeterminismFixture}). Each test
 * builds its inputs afresh on every repetition, so an order that came from identity hashes would differ between
 * repetitions as it differs between runs; each compares results bit for bit.
 *
 * - 265b553: a tile keeps its point matches in insertion order, so the same matches added in the same order give a
 *   bit-identical fit. The fit still depends on that order: callers put their matches in a canonical order.
 * - edb6fc2 (with f437189): the work-stealing schedule on one thread, with a seed, gives bit-identical models across
 *   runs and whatever order the tiles were added in. With more threads it promises nothing, by design.
 * - fb14753 (with be66ddc): the coloured schedule, which production uses, gives bit-identical models whatever the
 *   thread count.
 */
public class DeterminismPropertyTest
{
	/**
	 * BigStitcher-Spark Solver's defaults (--maxError 5, --maxIterations 10000, --maxPlateauwidth 200): a converged
	 * run stops on the plateau, as a production solve does, so the stopping decision is part of what is compared.
	 */
	static final double MAX_ALLOWED_ERROR = 5;

	static final int MAX_ITERATIONS = 10000, MAX_PLATEAU_WIDTH = 200;

	@Test
	void aTilesMatchesIterateInTheOrderTheyWereAdded()
	{
		for ( long seed = 1; seed <= 50; ++seed )
		{
			final Random rnd = new Random( seed );
			final Tile< AffineModel3D > tile = new Tile<>( new AffineModel3D() );
			final List< PointMatch > added = new ArrayList<>();
			for ( int i = 0; i < 8; ++i )
			{
				final PointMatch match = new PointMatch( DeterminismFixture.point( rnd, 100 ), DeterminismFixture.point( rnd, 100 ) );
				added.add( match );
				tile.addMatch( match );
			}
			assertIterableEquals( added, tile.getMatches(),
					"seed " + seed + ": a tile's matches do not iterate in the order they were added" );
		}
	}

	@Test
	void theSameMatchesInTheSameOrderGiveABitIdenticalFit() throws Exception
	{
		for ( long seed = 1; seed <= 50; ++seed )
		{
			final long[] first = fitOnce( seed ), second = fitOnce( seed );
			assertArrayEquals( first, second,
					"seed " + seed + ": the same matches, added in the same order, gave a different fit (largest difference "
							+ maxAbs( first, second ) + ")" );
		}
	}

	@Test
	void oneThreadWithASeedIsBitIdenticalAcrossRunsAndTileOrders()
	{
		withSchedule( TileUtil.SCHEDULE_WORK_STEALING, () ->
		{
			for ( long seed = 1; seed <= 10; ++seed )
			{
				long[] reference = null;
				for ( long order = 0; order < 4; ++order )
				{
					final DeterminismFixture.Grid grid = DeterminismFixture.grid( seed, 4, 4, 6, order, TranslationModel3D::new );
					TileUtil.optimizeConcurrently( new ErrorStatistic( MAX_PLATEAU_WIDTH + 1 ), MAX_ALLOWED_ERROR, MAX_ITERATIONS, MAX_PLATEAU_WIDTH, 1.0,
							grid.tc, grid.tc.getTiles(), grid.tc.getFixedTiles(), 1, false, 4242L );
					final long[] models = DeterminismFixture.modelBits( grid );
					if ( reference == null )
						reference = models;
					else
						assertArrayEquals( reference, models, "seed " + seed + ", tile order " + order
								+ ": one thread with a seed gave different models (largest difference "
								+ DeterminismFixture.maxAbsDifference( reference, models ) + ")" );
				}
			}
		} );
	}

	@Test
	void theColouredScheduleIsBitIdenticalWhateverTheThreadCount()
	{
		withSchedule( TileUtil.SCHEDULE_COLORED, () ->
		{
			for ( long seed = 1; seed <= 2; ++seed )
			{
				long[] reference = null;
				for ( final int threads : new int[] { 1, 2, 3, 4, 8, 16 } )
					for ( int repetition = 0; repetition < 20; ++repetition )
					{
						final DeterminismFixture.Grid grid = DeterminismFixture.grid( seed, 6, 6, 6, repetition, TranslationModel3D::new );
						TileUtil.optimizeConcurrently( new ErrorStatistic( MAX_PLATEAU_WIDTH + 1 ), MAX_ALLOWED_ERROR, MAX_ITERATIONS, MAX_PLATEAU_WIDTH, 1.0,
								grid.tc, grid.tc.getTiles(), grid.tc.getFixedTiles(), threads, false );
						final long[] models = DeterminismFixture.modelBits( grid );
						if ( reference == null )
							reference = models;
						else
							assertArrayEquals( reference, models, "seed " + seed + ", " + threads + " threads, repetition "
									+ repetition + ": the coloured schedule gave different models (largest difference "
									+ DeterminismFixture.maxAbsDifference( reference, models ) + ")" );
					}
			}
		} );
	}

	/** A tile with 12 random, noisy matches of a random affine, fitted: the model's 12 numbers as bits. */
	private static long[] fitOnce( final long seed ) throws Exception
	{
		final Random rnd = new Random( seed );
		final double[] m = new double[ 12 ];
		for ( int i = 0; i < 12; ++i )
			m[ i ] = ( i % 4 == 3 ) ? DeterminismFixture.uniform( rnd, 50 ) : ( ( i / 4 == i % 4 ) ? 1 : 0 ) + DeterminismFixture.uniform( rnd, 0.05 );
		final AffineModel3D truth = new AffineModel3D();
		truth.set( m[ 0 ], m[ 1 ], m[ 2 ], m[ 3 ], m[ 4 ], m[ 5 ], m[ 6 ], m[ 7 ], m[ 8 ], m[ 9 ], m[ 10 ], m[ 11 ] );

		final Tile< AffineModel3D > tile = new Tile<>( new AffineModel3D() );
		for ( int i = 0; i < 12; ++i )
		{
			final Point p = DeterminismFixture.point( rnd, 100 );
			final double[] q = truth.apply( p.getL() );
			for ( int d = 0; d < 3; ++d )
				q[ d ] += rnd.nextGaussian() * DeterminismFixture.NOISE;
			tile.addMatch( new PointMatch( p, new Point( q ) ) );
		}
		tile.fitModel();

		final double[] fitted = tile.getModel().getMatrix( null );
		final long[] bits = new long[ fitted.length ];
		for ( int i = 0; i < fitted.length; ++i )
			bits[ i ] = Double.doubleToLongBits( fitted[ i ] );
		return bits;
	}

	private static double maxAbs( final long[] a, final long[] b )
	{
		return DeterminismFixture.maxAbsDifference( a, b );
	}

	/**
	 * pp-i51n4.6: RANSAC given its own generator draws what that generator gives, whatever the shared one did. On these
	 * sets, whose true inliers lie near epsilon (noise 3.0, epsilon 5), the shared generator's state decides the inliers
	 * (16 of 20 moved when measured); with a given generator, seeded the same, the inliers and the model must be the
	 * same after the shared generator has been advanced by any number of draws.
	 */
	@Test
	void aGivenGeneratorDecidesRansacsDrawsWhateverTheSharedOneDid() throws Exception
	{
		for ( long set = 2; set < 62; set += 3 ) // the noise-3.0 sets of DeterminismMeasurements.candidates
		{
			final DeterminismMeasurements.Filtered reference = filterRansacOn( set, 0, new Random( 4242 + set ) );
			for ( final int advance : new int[] { 1, 10, 1000 } )
			{
				final DeterminismMeasurements.Filtered after = filterRansacOn( set, advance, new Random( 4242 + set ) );
				assertEquals( reference.found, after.found, "set " + set + ": RANSAC with its own generator found a model in one state of the shared generator and not in another" );
				assertEquals( reference.inliers, after.inliers, "set " + set + ": RANSAC with its own generator gave other inliers after the shared generator advanced " + advance + " draws" );
				assertArrayEquals( reference.model, after.model, "set " + set + ": RANSAC with its own generator gave another model after the shared generator advanced " + advance + " draws" );
			}
		}
	}

	/**
	 * pp-i51n4.6: the old signatures still draw from the shared generator, exactly as the new overload draws from a
	 * generator in the same state: the same inliers and model, and both generators left in the same state.
	 */
	@Test
	void theOldSignaturesStillDrawFromTheSharedGenerator() throws Exception
	{
		for ( long set = 0; set < 30; ++set )
		{
			AbstractModel.rnd.setSeed( 4242 + set );
			final DeterminismMeasurements.Filtered shared = filterRansacOn( set, 0, null );
			final long sharedNext = AbstractModel.rnd.nextLong();
			final Random given = new Random( 4242 + set );
			final DeterminismMeasurements.Filtered byGiven = filterRansacOn( set, 0, given );
			assertEquals( shared.inliers, byGiven.inliers, "set " + set + ": the old signature no longer draws as the new one does from a generator in the same state" );
			assertArrayEquals( shared.model, byGiven.model, "set " + set + ": the old signature no longer draws as the new one does from a generator in the same state" );
			assertEquals( sharedNext, given.nextLong(), "set " + set + ": the old signature no longer draws as the new one does from a generator in the same state" );
		}
	}

	/**
	 * filterRansac on DeterminismMeasurements' candidate set {@code set} (an affine model, its settings), after
	 * advancing the shared generator {@code advance} draws from a fresh JVM's state: through the old signature when
	 * {@code random} is null, else through the new overload with {@code random}. The inliers as candidate indices.
	 */
	static DeterminismMeasurements.Filtered filterRansacOn( final long set, final int advance, final Random random ) throws Exception
	{
		if ( random != null )
		{
			AbstractModel.rnd.setSeed( 69997 );
			for ( int i = 0; i < advance; ++i )
				AbstractModel.rnd.nextDouble();
		}
		final List< PointMatch > candidates = DeterminismMeasurements.candidates( set );
		final Map< PointMatch, Integer > index = new IdentityHashMap<>();
		for ( int i = 0; i < candidates.size(); ++i )
			index.put( candidates.get( i ), i );
		final AffineModel3D model = new AffineModel3D();
		final List< PointMatch > inliers = new ArrayList<>();
		final DeterminismMeasurements.Filtered out = new DeterminismMeasurements.Filtered();
		out.found = ( random == null )
				? model.filterRansac( candidates, inliers, DeterminismMeasurements.RANSAC_ITERATIONS, DeterminismMeasurements.MAX_EPSILON,
						DeterminismMeasurements.MIN_INLIER_RATIO, DeterminismMeasurements.MIN_NUM_INLIERS, DeterminismMeasurements.MAX_TRUST )
				: model.filterRansac( candidates, inliers, DeterminismMeasurements.RANSAC_ITERATIONS, DeterminismMeasurements.MAX_EPSILON,
						DeterminismMeasurements.MIN_INLIER_RATIO, DeterminismMeasurements.MIN_NUM_INLIERS, DeterminismMeasurements.MAX_TRUST, random );
		for ( final PointMatch m : inliers )
			out.inliers.add( index.get( m ) );
		Collections.sort( out.inliers );
		final double[] a = model.getMatrix( null );
		for ( int i = 0; i < 12; ++i )
			out.model[ i ] = Double.doubleToLongBits( a[ i ] );
		return out;
	}

	/** Runs {@code body} with the optimizer's schedule set to {@code schedule}, restoring the property after. */
	static void withSchedule( final String schedule, final Runnable body )
	{
		final String before = System.getProperty( TileUtil.SCHEDULE_PROPERTY );
		System.setProperty( TileUtil.SCHEDULE_PROPERTY, schedule );
		try
		{
			body.run();
		}
		finally
		{
			if ( before == null )
				System.clearProperty( TileUtil.SCHEDULE_PROPERTY );
			else
				System.setProperty( TileUtil.SCHEDULE_PROPERTY, before );
		}
	}
}
