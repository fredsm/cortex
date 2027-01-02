package app.cortex.android.maps;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

final class MapStore extends SQLiteOpenHelper {
    record Fix(double latitude, double longitude, long time) {}
    record Waypoint(long id, String name, double latitude, double longitude) {}
    record Track(long id, long started, int points) {}

    private static MapStore instance;

    static synchronized MapStore get(Context context) {
        if (instance == null) {
            instance = new MapStore(context.getApplicationContext());
        }
        return instance;
    }

    private MapStore(Context context) {
        super(context, "maps.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE waypoints (id INTEGER PRIMARY KEY, name TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL)");
        db.execSQL("CREATE TABLE tracks (id INTEGER PRIMARY KEY, started INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE fixes (id INTEGER PRIMARY KEY, track_id INTEGER NOT NULL REFERENCES tracks(id) ON DELETE CASCADE, "
            + "lat REAL NOT NULL, lon REAL NOT NULL, recorded INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX fixes_by_track ON fixes (track_id, id)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Missing Maps database migration");
    }

    void saveWaypoint(String name, double lat, double lon) {
        ContentValues values = position(lat, lon);
        values.put("name", name);
        getWritableDatabase().insertOrThrow("waypoints", null, values);
    }

    void deleteWaypoint(long id) {
        getWritableDatabase().delete("waypoints", "id=?", new String[]{Long.toString(id)});
    }

    List<Waypoint> waypoints() {
        List<Waypoint> result = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery(
            "SELECT id, name, lat, lon FROM waypoints ORDER BY name COLLATE NOCASE, id", null)) {
            while (rows.moveToNext()) {
                result.add(new Waypoint(rows.getLong(0), rows.getString(1), rows.getDouble(2), rows.getDouble(3)));
            }
        }
        return result;
    }

    long createTrack() {
        ContentValues values = new ContentValues();
        values.put("started", System.currentTimeMillis());
        return getWritableDatabase().insertOrThrow("tracks", null, values);
    }

    void appendFix(long track, Fix fix) {
        ContentValues values = position(fix.latitude(), fix.longitude());
        values.put("track_id", track);
        values.put("recorded", fix.time());
        getWritableDatabase().insertOrThrow("fixes", null, values);
    }

    void deleteEmptyTrack(long id) {
        getWritableDatabase().delete("tracks", "id=? AND NOT EXISTS (SELECT 1 FROM fixes WHERE track_id=?)",
            new String[]{Long.toString(id), Long.toString(id)});
    }

    List<Track> tracks() {
        List<Track> result = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT tracks.id, started, COUNT(fixes.id) "
            + "FROM tracks JOIN fixes ON track_id=tracks.id GROUP BY tracks.id ORDER BY tracks.id DESC", null)) {
            while (rows.moveToNext()) {
                result.add(new Track(rows.getLong(0), rows.getLong(1), rows.getInt(2)));
            }
        }
        return result;
    }

    List<Fix> fixes(long track) {
        List<Fix> result = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery(
            "SELECT lat, lon, recorded FROM fixes WHERE track_id=? ORDER BY id", new String[]{Long.toString(track)})) {
            while (rows.moveToNext()) {
                result.add(new Fix(rows.getDouble(0), rows.getDouble(1), rows.getLong(2)));
            }
        }
        return result;
    }

    private static ContentValues position(double lat, double lon) {
        ContentValues values = new ContentValues();
        values.put("lat", lat);
        values.put("lon", lon);
        return values;
    }
}
