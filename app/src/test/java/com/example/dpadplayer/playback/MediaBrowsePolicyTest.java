package com.example.dpadplayer.playback;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class MediaBrowsePolicyTest {
    @Test
    public void grantsPublicCatalogToTrustedControllersByDefault() {
        assertTrue(MediaBrowsePolicy.canBrowseCatalog(true, false));
        assertFalse(MediaBrowsePolicy.canBrowseCatalog(false, false));
    }

    @Test
    public void allowsUntrustedHeadUnitsOnlyWhileCatalogSharingIsOn() {
        assertTrue(MediaBrowsePolicy.canBrowseCatalog(false, true));
        assertFalse(MediaBrowsePolicy.canBrowseCatalog(false, false));
    }

    @Test
    public void allowsRootAndNormalCatalogSubscriptions() {
        for (String id : new String[]{"root", "songs", "albums", "artists", "album:19", "artist:Band: Live"}) {
            assertTrue(id, MediaBrowsePolicy.isCatalogNode(id));
        }
    }

    @Test
    public void rejectsPrivateAndUnknownSubscriptionsEvenWhenRootIsSkipped() {
        for (String id : new String[]{null, "", "playlists", "playlist:1", "recent", "top", "stats",
                "queue", "track:42", "album:", "artist:", "album", "root:playlists"}) {
            assertFalse(String.valueOf(id), MediaBrowsePolicy.isCatalogNode(id));
        }
    }

    @Test
    public void parsesOnlyCompletePositiveTrackIds() {
        assertEquals(Long.valueOf(42), MediaBrowsePolicy.playableTrackId("track:42"));
        assertEquals(Long.valueOf(Long.MAX_VALUE),
                MediaBrowsePolicy.playableTrackId("track:9223372036854775807"));
        for (String id : new String[]{null, "", "album:42", "playlist:42", "track:", "track:0",
                "track:-1", "track:+1", "track:1:2", "track: 1", "track:1 ", "track:9223372036854775808"}) {
            assertNull(String.valueOf(id), MediaBrowsePolicy.playableTrackId(id));
        }
    }
}
