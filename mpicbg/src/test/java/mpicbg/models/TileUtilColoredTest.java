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
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Tests for {@link TileUtil#colorClasses} and {@link TileUtil#optimizeColored}.
 *
 * The point of the coloured schedule is that a class holds no two connected tiles, so the
 * order tiles are applied in within a class cannot matter and the optimizer stops being
 * dependent on thread scheduling.
 */
public class TileUtilColoredTest
{
	/** A row of tiles, each connected to the next, with matches pulling them together. */
	private static List< Tile< TranslationModel2D > > chain( final TileConfiguration tc, final int n )
	{
		final List< Tile< TranslationModel2D > > tiles = new ArrayList<>();

		for ( int i = 0; i < n; ++i )
		{
			final Tile< TranslationModel2D > tile = new Tile<>( new TranslationModel2D() );
			tiles.add( tile );
			tc.addTile( tile );
		}

		for ( int i = 0; i < n - 1; ++i )
			tiles.get( i ).connect( tiles.get( i + 1 ), Arrays.asList(
					new PointMatch( new Point( new double[] { 10 * i + 9, 0 } ), new Point( new double[] { 10 * i + 10, 0 } ) ),
					new PointMatch( new Point( new double[] { 10 * i + 8, 5 } ), new Point( new double[] { 10 * i + 9, 5 } ) )
			) );

		return tiles;
	}

	private static List< Tile< ? > > free( final TileConfiguration tc )
	{
		final List< Tile< ? > > tiles = new ArrayList<>( tc.getTiles() );
		TileUtil.sortDeterministically( tiles );
		return tiles;
	}

	@Test
	void classesHoldNoConnectedTiles()
	{
		final TileConfiguration tc = new TileConfiguration();
		chain( tc, 12 );

		final List< List< Tile< ? > > > classes = TileUtil.colorClasses( free( tc ) );

		for ( final List< Tile< ? > > tilesOfColor : classes )
			for ( final Tile< ? > a : tilesOfColor )
				for ( final Tile< ? > b : tilesOfColor )
					if ( a != b )
						assertFalse( a.getConnectedTiles().contains( b ),
								"two connected tiles share a class" );
	}

	@Test
	void everyTileIsInExactlyOneClass()
	{
		final TileConfiguration tc = new TileConfiguration();
		chain( tc, 12 );

		final List< Tile< ? > > tiles = free( tc );
		final List< List< Tile< ? > > > classes = TileUtil.colorClasses( tiles );

		final List< Tile< ? > > flat = new ArrayList<>();
		classes.forEach( flat::addAll );

		assertEquals( tiles.size(), flat.size() );
		assertEquals( new HashSet<>( tiles ), new HashSet<>( flat ) );
	}

	/** A chain needs two classes; anything more would mean the greedy assignment is broken. */
	@Test
	void aChainNeedsTwoClasses()
	{
		final TileConfiguration tc = new TileConfiguration();
		chain( tc, 12 );

		assertEquals( 2, TileUtil.colorClasses( free( tc ) ).size() );
	}

	@Test
	void coloringIsDeterministic()
	{
		final TileConfiguration tc = new TileConfiguration();
		chain( tc, 12 );

		final List< Tile< ? > > tiles = free( tc );
		final List< List< Tile< ? > > > a = TileUtil.colorClasses( tiles );
		final List< List< Tile< ? > > > b = TileUtil.colorClasses( tiles );

		assertEquals( a, b );
	}

	/** Fixed tiles are never applied, so they neither need nor take a class. */
	@Test
	void fixedTilesAreNotColored()
	{
		final TileConfiguration tc = new TileConfiguration();
		final List< Tile< TranslationModel2D > > tiles = chain( tc, 4 );
		tc.fixTile( tiles.get( 0 ) );

		final List< Tile< ? > > freeTiles = new ArrayList<>( tc.getTiles() );
		freeTiles.remove( tiles.get( 0 ) );
		TileUtil.sortDeterministically( freeTiles );

		final List< Tile< ? > > flat = new ArrayList<>();
		TileUtil.colorClasses( freeTiles ).forEach( flat::addAll );

		assertEquals( 3, flat.size() );
		assertFalse( flat.contains( tiles.get( 0 ) ) );
	}

	@Test
	void optimizeColoredConverges() throws Exception
	{
		final TileConfiguration tc = new TileConfiguration();
		final List< Tile< TranslationModel2D > > tiles = chain( tc, 6 );
		tc.fixTile( tiles.get( 0 ) );

		TileUtil.optimizeColored( new ErrorStatistic( 11 ), 0.01, 1000, 10, 1.0,
				tc, tc.getTiles(), tc.getFixedTiles(), 4, false );

		assertTrue( tc.getError() < 1.0, "did not converge, error = " + tc.getError() );
	}

	/** The whole point: same input, same result, whatever the threads did. */
	@Test
	void optimizeColoredIsIndependentOfThreadCount() throws Exception
	{
		final double[] errors = new double[ 2 ];
		final int[] threads = { 1, 8 };

		for ( int run = 0; run < 2; ++run )
		{
			final TileConfiguration tc = new TileConfiguration();
			final List< Tile< TranslationModel2D > > tiles = chain( tc, 8 );
			tc.fixTile( tiles.get( 0 ) );

			TileUtil.optimizeColored( new ErrorStatistic( 11 ), 0.01, 1000, 10, 1.0,
					tc, tc.getTiles(), tc.getFixedTiles(), threads[ run ], false );

			errors[ run ] = tc.getError();
		}

		assertEquals( errors[ 0 ], errors[ 1 ], 1e-12 );
	}
}
