package com.example.dpadplayer.playback;

/** Keeps the exported browser limited to an explicitly allowlisted, non-personal catalog. */
final class MediaBrowsePolicy {
    static final String ROOT_ID = "root";
    static final String SONGS_ID = "songs";
    static final String ALBUMS_ID = "albums";
    static final String ARTISTS_ID = "artists";
    static final String ALBUM_ID = "album";
    static final String ARTIST_ID = "artist";
    static final String ID_TRACK = "track";

    private MediaBrowsePolicy() {}

    static boolean canBrowseCatalog(boolean trustedController, boolean shareExternalCatalog) {
        return trustedController || shareExternalCatalog;
    }

    static boolean isCatalogNode(String parentId) {
        if (parentId == null) return false;
        return ROOT_ID.equals(parentId) || SONGS_ID.equals(parentId)
                || ALBUMS_ID.equals(parentId) || ARTISTS_ID.equals(parentId)
                || hasKey(parentId, ALBUM_ID) || hasKey(parentId, ARTIST_ID);
    }

    private static boolean hasKey(String value, String type) {
        String prefix = type + ":";
        return value.startsWith(prefix) && value.length() > prefix.length();
    }

    static Long playableTrackId(String mediaId) {
        String prefix = ID_TRACK + ":";
        if (mediaId == null || !mediaId.startsWith(prefix)) return null;
        String key = mediaId.substring(prefix.length());
        if (key.isEmpty()) return null;
        for (int i = 0; i < key.length(); i++) {
            char ch = key.charAt(i);
            if (ch < '0' || ch > '9') return null;
        }
        try {
            long id = Long.parseLong(key);
            return id > 0 ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
