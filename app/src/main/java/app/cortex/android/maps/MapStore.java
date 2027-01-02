package app.cortex.android.maps;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;

import app.cortex.android.CortexStorage;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

final class MapStore extends SQLiteOpenHelper {
    record Fix(double latitude, double longitude, long time, Long elapsedMillis, boolean segmentStart,
               Float accuracy, Double altitude, Float speed) {}
    record Waypoint(long id, String name, double latitude, double longitude) {}
    record Track(long id, long started, int points) {}
    record Parking(double latitude, double longitude, long time, float accuracy) {}

    private static MapStore instance;
    private final File legacy;

    static synchronized MapStore get(Context context) {
        if (instance == null) {
            instance = new MapStore(context.getApplicationContext());
        }
        return instance;
    }

    private MapStore(Context context) {
        super(context, new File(CortexStorage.maps(context), "Data/maps.db").getAbsolutePath(), null, 2);
        legacy = context.getDatabasePath("maps.db");
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE waypoints (id INTEGER PRIMARY KEY, name TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL)");
        db.execSQL("CREATE TABLE tracks (id INTEGER PRIMARY KEY, started INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE fixes (id INTEGER PRIMARY KEY, track_id INTEGER NOT NULL REFERENCES tracks(id) ON DELETE CASCADE, "
            + "lat REAL NOT NULL, lon REAL NOT NULL, recorded INTEGER NOT NULL, "
            + "elapsed_ms INTEGER, segment_start INTEGER NOT NULL DEFAULT 0, accuracy REAL, altitude REAL, speed REAL)");
        db.execSQL("CREATE INDEX fixes_by_track ON fixes (track_id, id)");
        db.execSQL("CREATE TABLE parking (id INTEGER PRIMARY KEY CHECK (id=1), lat REAL NOT NULL, "
            + "lon REAL NOT NULL, recorded INTEGER NOT NULL, accuracy REAL NOT NULL)");
        if (legacy.isFile()) {
            // SQLiteOpenHelper commits the entire creation and copy together, including all track fixes.
            try (SQLiteDatabase source = SQLiteDatabase.openDatabase(legacy.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
                copyTable(source, db, "waypoints");
                copyTable(source, db, "tracks");
                copyTable(source, db, "fixes");
            }
        }
    }

    @Override public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        if (!db.isReadOnly() && legacy.isFile()) {
            // Keep the legacy database until the migrated transaction is checkpointed to the new file.
            try (Cursor checkpoint = db.rawQuery("PRAGMA wal_checkpoint(FULL)", null)) {
                if (checkpoint.moveToFirst() && checkpoint.getInt(0) == 0) {
                    SQLiteDatabase.deleteDatabase(legacy);
                }
            } catch (SQLiteException deferred) {
                // A later open can retry cleanup. The committed destination remains usable.
            }
        }
    }

    private static void copyTable(SQLiteDatabase source, SQLiteDatabase destination, String table) {
        try (Cursor rows = source.query(table, null, null, null, null, null, "id")) {
            while (rows.moveToNext()) {
                ContentValues record = new ContentValues();
                DatabaseUtils.cursorRowToContentValues(rows, record);
                destination.insertOrThrow(table, null, record);
            }
        }
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion == 1) {
            db.execSQL("ALTER TABLE fixes ADD COLUMN elapsed_ms INTEGER");
            db.execSQL("ALTER TABLE fixes ADD COLUMN segment_start INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE fixes ADD COLUMN accuracy REAL");
            db.execSQL("ALTER TABLE fixes ADD COLUMN altitude REAL");
            db.execSQL("ALTER TABLE fixes ADD COLUMN speed REAL");
        }
    }

    void saveWaypoint(String name, double lat, double lon) {
        ContentValues values = position(lat, lon);
        values.put("name", name);
        getWritableDatabase().insertOrThrow("waypoints", null, values);
    }

    void deleteWaypoint(long id) {
        getWritableDatabase().delete("waypoints", "id=?", new String[]{Long.toString(id)});
    }

    Parking parking() {
        try (Cursor row = getReadableDatabase().rawQuery("SELECT lat, lon, recorded, accuracy FROM parking", null)) {
            return row.moveToFirst()
                ? new Parking(row.getDouble(0), row.getDouble(1), row.getLong(2), row.getFloat(3)) : null;
        }
    }

    void saveParking(Parking parking) {
        ContentValues values = position(parking.latitude(), parking.longitude());
        values.put("id", 1);
        values.put("recorded", parking.time());
        values.put("accuracy", parking.accuracy());
        getWritableDatabase().replaceOrThrow("parking", null, values);
    }

    void clearParking() {
        getWritableDatabase().delete("parking", null, null);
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
        values.put("elapsed_ms", fix.elapsedMillis());
        values.put("segment_start", fix.segmentStart() ? 1 : 0);
        values.put("accuracy", fix.accuracy());
        values.put("altitude", fix.altitude());
        values.put("speed", fix.speed());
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
            "SELECT lat, lon, recorded, elapsed_ms, segment_start, accuracy, altitude, speed "
                + "FROM fixes WHERE track_id=? ORDER BY id", new String[]{Long.toString(track)})) {
            while (rows.moveToNext()) {
                result.add(new Fix(rows.getDouble(0), rows.getDouble(1), rows.getLong(2),
                    rows.isNull(3) ? null : rows.getLong(3), rows.getInt(4) != 0,
                    rows.isNull(5) ? null : rows.getFloat(5), rows.isNull(6) ? null : rows.getDouble(6),
                    rows.isNull(7) ? null : rows.getFloat(7)));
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
