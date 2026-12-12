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
import java.util.List;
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
