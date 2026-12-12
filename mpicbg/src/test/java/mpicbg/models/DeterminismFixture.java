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
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;

/**
 * Generated inputs for the determinism property tests and measurements.
 *
 * Every input is drawn from one seeded {@link Random} in one fixed sequence and built from fresh objects on every
 * call. Tiles, point matches and points hash by identity, and a fresh object draws a fresh identity hash, so a new
 * construction is what a new run looks like to any code that iterates a hash set of them. Coordinates are random
 * doubles, not small integers, so a change in the order of a sum shows in its last bits.
 */
final class DeterminismFixture
{
	/** A tile's edge, the grid's step (so neighbours overlap by 10) and the noise on a matched point. */
	static final double TILE = 100, STEP = 90, NOISE = 0.3;

	private DeterminismFixture() {}

	/** A configuration and its tiles, in generation order: the grid row by row, the lone tile, then the pair. */
	static final class Grid
	{
		final TileConfiguration tc = new TileConfiguration();

		final List< Tile< ? > > tiles = new ArrayList<>();

		final Tile< ? > fixed;

		Grid( final Tile< ? > fixed )
		{
			this.fixed = fixed;
		}
	}

	/**
	 * An {@code nx} by {@code ny} grid of tiles, each sharing {@code matchesPerLink} noisy point matches with its right
	 * and lower neighbour, plus one tile with no matches and a pair connected only to each other (the cases ec25482 and
	 * 3e5c2a1 fixed). Each tile starts a few units from its true place. The first grid tile is fixed.
	 *
	 * The same {@code seed} gives the same numbers, added to each tile in the same order. {@code addOrderSeed} only
	 * permutes the order tiles are added to the configuration; 0 keeps generation order.
	 */
	static < M extends AbstractAffineModel3D< M > > Grid grid(
			final long seed,
			final int nx,
			final int ny,
			final int matchesPerLink,
			final long addOrderSeed,
			final Supplier< M > model )
	{
		final Random rnd = new Random( seed );
		final int n = nx * ny + 3;
		final double[][] truth = new double[ n ][];
		final List< Tile< M > > tiles = new ArrayList<>( n );

		for ( int k = 0; k < n; ++k )
		{
			final int gx = k % nx, gy = k / nx;
			if ( k < nx * ny )
				truth[ k ] = new double[] { gx * STEP + uniform( rnd, 2 ), gy * STEP + uniform( rnd, 2 ), uniform( rnd, 1 ) };
			else if ( k == nx * ny )
				truth[ k ] = new double[] { nx * STEP + 500, 0, 0 };
			else if ( k == nx * ny + 1 )
				truth[ k ] = new double[] { -500, uniform( rnd, 2 ), uniform( rnd, 1 ) };
			else
				truth[ k ] = new double[] { -500 + STEP + uniform( rnd, 2 ), truth[ k - 1 ][ 1 ] + uniform( rnd, 2 ), uniform( rnd, 1 ) };

			final M m = model.get();
			final AffineModel3D start = new AffineModel3D();
			start.set( 1, 0, 0, truth[ k ][ 0 ] + uniform( rnd, 4 ),
					0, 1, 0, truth[ k ][ 1 ] + uniform( rnd, 4 ),
					0, 0, 1, truth[ k ][ 2 ] + uniform( rnd, 2 ) );
			setTo( m, start );
			tiles.add( new Tile<>( m ) );
		}

		for ( int k = 0; k < nx * ny; ++k )
		{
			final int gx = k % nx, gy = k / nx;
			if ( gx + 1 < nx )
				link( rnd, tiles.get( k ), tiles.get( k + 1 ), truth[ k ], truth[ k + 1 ], true, matchesPerLink );
			if ( gy + 1 < ny )
				link( rnd, tiles.get( k ), tiles.get( k + nx ), truth[ k ], truth[ k + nx ], false, matchesPerLink );
		}
		link( rnd, tiles.get( n - 2 ), tiles.get( n - 1 ), truth[ n - 2 ], truth[ n - 1 ], true, matchesPerLink );

		final Grid grid = new Grid( tiles.get( 0 ) );
		grid.tiles.addAll( tiles );

		final List< Integer > order = new ArrayList<>( n );
		for ( int k = 0; k < n; ++k )
			order.add( k );
		if ( addOrderSeed != 0 )
			Collections.shuffle( order, new Random( addOrderSeed ) );
		for ( final int k : order )
			grid.tc.addTile( tiles.get( k ) );
		grid.tc.fixTile( grid.fixed );

		return grid;
	}

	/** Every tile's model as 12 numbers, in generation order, as the bits of each double. */
	static long[] modelBits( final Grid grid )
	{
		final long[] out = new long[ grid.tiles.size() * 12 ];
		final double[] a = new double[ 12 ];
		int i = 0;
		for ( final Tile< ? > tile : grid.tiles )
		{
			( ( Affine3D< ? > ) tile.getModel() ).toArray( a );
			for ( final double v : a )
				out[ i++ ] = Double.doubleToLongBits( v );
		}
		return out;
	}

	/** The largest absolute difference between two {@link #modelBits} results. */
	static double maxAbsDifference( final long[] a, final long[] b )
	{
		double max = 0;
		for ( int i = 0; i < a.length; ++i )
			max = Math.max( max, Math.abs( Double.longBitsToDouble( a[ i ] ) - Double.longBitsToDouble( b[ i ] ) ) );
		return max;
	}

	/** A point with random non-dyadic coordinates in [0, scale). */
	static Point point( final Random rnd, final double scale )
	{
		return new Point( new double[] { rnd.nextDouble() * scale, rnd.nextDouble() * scale, rnd.nextDouble() * scale } );
	}

	static double uniform( final Random rnd, final double halfWidth )
	{
		return ( 2 * rnd.nextDouble() - 1 ) * halfWidth;
	}

	private static void link(
			final Random rnd,
			final Tile< ? > a,
			final Tile< ? > b,
			final double[] ta,
			final double[] tb,
			final boolean right,
			final int count )
	{
		final List< PointMatch > matches = new ArrayList<>( count );
		for ( int i = 0; i < count; ++i )
		{
			final double[] w = right
					? new double[] { tb[ 0 ] + rnd.nextDouble() * ( TILE - STEP ), ta[ 1 ] + 5 + rnd.nextDouble() * ( TILE - 10 ), rnd.nextDouble() * 50 }
					: new double[] { ta[ 0 ] + 5 + rnd.nextDouble() * ( TILE - 10 ), tb[ 1 ] + rnd.nextDouble() * ( TILE - STEP ), rnd.nextDouble() * 50 };
			final double[] la = new double[ 3 ], lb = new double[ 3 ];
			for ( int d = 0; d < 3; ++d )
			{
				la[ d ] = w[ d ] - ta[ d ] + rnd.nextGaussian() * NOISE;
				lb[ d ] = w[ d ] - tb[ d ] + rnd.nextGaussian() * NOISE;
			}
			matches.add( new PointMatch( new Point( la ), new Point( lb ) ) );
		}
		a.connect( b, matches );
	}

	@SuppressWarnings( { "rawtypes", "unchecked" } )
	private static void setTo( final AbstractAffineModel3D model, final AffineModel3D start )
	{
		if ( model instanceof TranslationModel3D )
		{
			final double[] m = start.getMatrix( null );
			( ( TranslationModel3D ) model ).set( m[ 3 ], m[ 7 ], m[ 11 ] );
		}
		else if ( model instanceof AffineModel3D )
			( ( AffineModel3D ) model ).set( start );
		else
			throw new IllegalArgumentException( "the fixture sets TranslationModel3D and AffineModel3D tiles only" );
	}
}
