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

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Tests for {@link TileUtil#optimizeConcurrently}.
 *
 * Regression tests for the infinite loop / exception when tiles have no
 * point matches (disconnected tiles).
 */
public class TileUtilConcurrentTest
{
	/**
	 * optimizeConcurrently must handle a mix of connected and
	 * disconnected tiles without throwing or hanging.
	 */
	@Test
	void optimizeConcurrentlyWithDisconnectedTiles()
	{
		final TileConfiguration tc = new TileConfiguration();

		final Tile< TranslationModel2D > t1 = new Tile<>( new TranslationModel2D() );
		final Tile< TranslationModel2D > t2 = new Tile<>( new TranslationModel2D() );
		final Tile< TranslationModel2D > tDisconnected = new Tile<>( new TranslationModel2D() );

		// Connect t1 and t2 with point matches
		t1.connect( t2, Arrays.asList(
				new PointMatch( new Point( new double[] { 0, 0 } ), new Point( new double[] { 1, 0 } ) ),
				new PointMatch( new Point( new double[] { 10, 0 } ), new Point( new double[] { 11, 0 } ) )
		) );

		// tDisconnected has no connections at all
		tc.addTile( t1 );
		tc.addTile( t2 );
		tc.addTile( tDisconnected );
		tc.fixTile( t1 );

		assertTimeoutPreemptively( Duration.ofSeconds( 10 ), () ->
		{
			TileUtil.optimizeConcurrently(
					new ErrorStatistic( 201 ),
					5.0,
					1000,
					200,
					1.0,
					tc,
					tc.getTiles(),
					tc.getFixedTiles(),
					4 );
		} );
	}

	/**
	 * optimizeConcurrently must handle the case where ALL tiles are
	 * disconnected (no connections at all).
	 */
	@Test
	void optimizeConcurrentlyAllDisconnected()
	{
		final TileConfiguration tc = new TileConfiguration();

		for ( int i = 0; i < 10; i++ )
			tc.addTile( new Tile<>( new TranslationModel2D() ) );

		tc.fixTile( tc.getTiles().iterator().next() );

		assertTimeoutPreemptively( Duration.ofSeconds( 10 ), () ->
		{
			TileUtil.optimizeConcurrently(
					new ErrorStatistic( 201 ),
					5.0,
					1000,
					200,
					1.0,
					tc,
					tc.getTiles(),
					tc.getFixedTiles(),
					4 );
		} );
	}

	/**
	 * A tile without point matches has no sort key, and sorting the tiles must not trip
	 * over that: a fixed tile that never matched anything reaches the sort through
	 * TileConfiguration.apply/updateErrors/preAlign.
	 */
	@Test
	void tilesWithoutMatchesCanBeSorted()
	{
		final TileConfiguration tc = new TileConfiguration();

		final Tile< TranslationModel2D > t1 = new Tile<>( new TranslationModel2D() );
		final Tile< TranslationModel2D > t2 = new Tile<>( new TranslationModel2D() );
		final Tile< TranslationModel2D > tDisconnected = new Tile<>( new TranslationModel2D() );

		t1.connect( t2, Arrays.asList(
				new PointMatch( new Point( new double[] { 0, 0 } ), new Point( new double[] { 1, 0 } ) ),
				new PointMatch( new Point( new double[] { 10, 0 } ), new Point( new double[] { 11, 0 } ) )
		) );

		tc.addTile( t1 );
		tc.addTile( t2 );
		tc.addTile( tDisconnected );

		final List< Tile< ? > > tiles = new ArrayList<>( tc.getTiles() );
		TileUtil.sortDeterministically( tiles );

		assertEquals( 3, tiles.size() );
		assertSame( tDisconnected, tiles.get( tiles.size() - 1 ), "a tile without matches sorts last" );
	}
}
