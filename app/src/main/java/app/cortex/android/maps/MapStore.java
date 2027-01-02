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
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

final class MapStore extends SQLiteOpenHelper {
    static final long DEFAULT_GROUP = 1;
    static final long UNKNOWN_TIME = Long.MIN_VALUE;

    record Fix(double latitude, double longitude, long time, Long elapsedMillis, boolean segmentStart,
               Float accuracy, Double altitude, Float speed, boolean external) {
        Fix(double latitude, double longitude, long time, Long elapsedMillis, boolean segmentStart,
            Float accuracy, Double altitude, Float speed) {
            this(latitude, longitude, time, elapsedMillis, segmentStart, accuracy, altitude, speed, false);
        }
    }
    record Waypoint(long id, long group, String name, double latitude, double longitude,
                    long time, Double altitude, String description) {}
    record Group(long id, String name, int points) {}
    record WaypointSession(long id, long group, String groupName, long started, int points) {}
    record Track(long id, long started, int points, String name, boolean imported) {
        String title() {
            if (!name.isEmpty()) {
                return name;
            }
            return started == UNKNOWN_TIME ? "Undated track"
                : DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(started));
        }
    }
    record Place(long id, String name, double latitude, double longitude, String category,
                 String address, String tags, String notes, boolean favorite,
                 Double altitude, Float accuracy, long created, long updated) {}
    record SearchResult(String name, double latitude, double longitude, String detail, long group) {}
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
        super(context, new File(CortexStorage.maps(context), "Data/maps.db").getAbsolutePath(), null, 6);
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
        addCollections(db);
        addNativeTracks(db);
        addPlaceMetadata(db);
        addWaypointSessions(db);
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
        if (oldVersion < 3) {
            addCollections(db);
        }
        if (oldVersion < 4) {
            addNativeTracks(db);
        }
        if (oldVersion < 5) {
            addPlaceMetadata(db);
        }
        if (oldVersion < 6) {
            addWaypointSessions(db);
        }
    }

    private static void addWaypointSessions(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE waypoint_sessions (id INTEGER PRIMARY KEY AUTOINCREMENT, "
            + "group_id INTEGER REFERENCES waypoint_groups(id) ON DELETE SET NULL, "
            + "group_name TEXT NOT NULL, started INTEGER NOT NULL, ended INTEGER)");
        db.execSQL("CREATE UNIQUE INDEX one_live_waypoint_session ON waypoint_sessions((1)) WHERE ended IS NULL");
        db.execSQL("ALTER TABLE waypoints ADD COLUMN session_id INTEGER REFERENCES waypoint_sessions(id)");
        db.execSQL("CREATE INDEX waypoints_by_session ON waypoints(session_id, id)");
    }

    private static void addNativeTracks(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE tracks ADD COLUMN interval_seconds INTEGER NOT NULL DEFAULT 5");
        db.execSQL("ALTER TABLE fixes ADD COLUMN external INTEGER NOT NULL DEFAULT 0");
        db.execSQL("CREATE TABLE track_pauses (id INTEGER PRIMARY KEY, track_id INTEGER NOT NULL "
            + "REFERENCES tracks(id) ON DELETE CASCADE, after_points INTEGER NOT NULL, began INTEGER NOT NULL, ended INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX pauses_by_track ON track_pauses(track_id, id)");
        db.execSQL("CREATE TABLE parking_history (id INTEGER PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL, "
            + "recorded INTEGER NOT NULL, accuracy REAL NOT NULL)");
        db.execSQL("CREATE TABLE last_position (id INTEGER PRIMARY KEY CHECK(id=1), lat REAL NOT NULL, lon REAL NOT NULL, "
            + "recorded INTEGER NOT NULL, accuracy REAL NOT NULL)");
        db.execSQL("ALTER TABLE saved_places ADD COLUMN tags TEXT NOT NULL DEFAULT ''");
    }

    private static void addPlaceMetadata(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE saved_places ADD COLUMN altitude REAL");
        db.execSQL("ALTER TABLE saved_places ADD COLUMN accuracy REAL");
        db.execSQL("ALTER TABLE saved_places ADD COLUMN created INTEGER");
        db.execSQL("ALTER TABLE saved_places ADD COLUMN updated INTEGER");
    }

    private static void addCollections(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE waypoint_groups (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE)");
        db.execSQL("INSERT INTO waypoint_groups (id, name) VALUES (1, 'Default')");
        // Existing rows use the default group without dropping or recreating their table.
        db.execSQL("ALTER TABLE waypoints ADD COLUMN group_id INTEGER REFERENCES waypoint_groups(id)");
        db.execSQL("ALTER TABLE waypoints ADD COLUMN recorded INTEGER");
        db.execSQL("ALTER TABLE waypoints ADD COLUMN altitude REAL");
        db.execSQL("ALTER TABLE waypoints ADD COLUMN description TEXT NOT NULL DEFAULT ''");
        db.execSQL("UPDATE waypoints SET group_id=1");
        db.execSQL("CREATE INDEX waypoints_by_group ON waypoints (group_id)");
        db.execSQL("ALTER TABLE tracks ADD COLUMN name TEXT NOT NULL DEFAULT ''");
        db.execSQL("ALTER TABLE tracks ADD COLUMN imported INTEGER NOT NULL DEFAULT 0");
        db.execSQL("CREATE TABLE saved_places (id INTEGER PRIMARY KEY, name TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, "
            + "category TEXT NOT NULL, address TEXT NOT NULL, notes TEXT NOT NULL, favorite INTEGER NOT NULL)");
    }

    void saveWaypoint(Waypoint waypoint) {
        if (waypoint.id() == 0) {
            insertWaypoint(getWritableDatabase(), waypoint);
        } else {
            getWritableDatabase().update("waypoints", waypointValues(waypoint), "id=?", id(waypoint.id()));
        }
    }

    private static void insertWaypoint(SQLiteDatabase db, Waypoint waypoint) {
        db.insertOrThrow("waypoints", null, waypointValues(waypoint));
    }

    private static ContentValues waypointValues(Waypoint waypoint) {
        ContentValues values = position(waypoint.latitude(), waypoint.longitude());
        values.put("name", waypoint.name());
        values.put("group_id", waypoint.group());
        values.put("recorded", waypoint.time() == UNKNOWN_TIME ? null : waypoint.time());
        values.put("altitude", waypoint.altitude());
        values.put("description", waypoint.description());
        return values;
    }

    void deleteWaypoint(long id) {
        getWritableDatabase().delete("waypoints", "id=?", id(id));
    }

    List<Group> groups() {
        List<Group> result = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT g.id, g.name, COUNT(w.id) FROM waypoint_groups g "
            + "LEFT JOIN waypoints w ON g.id=COALESCE(w.group_id, 1) GROUP BY g.id ORDER BY g.id<>1, g.name", null)) {
            while (rows.moveToNext()) {
                result.add(new Group(rows.getLong(0), rows.getString(1), rows.getInt(2)));
            }
        }
        return result;
    }

    void saveGroup(long group, String name) {
        ContentValues values = new ContentValues();
        values.put("name", name);
        SQLiteDatabase db = getWritableDatabase();
        if (group == 0) {
            db.insertOrThrow("waypoint_groups", null, values);
        } else if (group != DEFAULT_GROUP) {
            db.update("waypoint_groups", values, "id=?", id(group));
        }
    }

    void deleteGroup(long group) {
        if (group == DEFAULT_GROUP) {
            return;
        }
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("group_id", DEFAULT_GROUP);
            db.update("waypoints", values, "group_id=?", id(group));
            db.delete("waypoint_groups", "id=?", id(group));
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    Parking parking() {
        try (Cursor row = getReadableDatabase().rawQuery("SELECT lat, lon, recorded, accuracy FROM parking", null)) {
            return row.moveToFirst()
                ? new Parking(row.getDouble(0), row.getDouble(1), row.getLong(2), row.getFloat(3)) : null;
        }
    }

    void saveParking(Parking parking) {
        changeParking(parking);
    }

    void clearParking() {
        changeParking(null);
    }

    private void changeParking(Parking replacement) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.execSQL("INSERT INTO parking_history (lat, lon, recorded, accuracy) SELECT lat, lon, recorded, accuracy FROM parking");
            if (replacement == null) {
                db.delete("parking", null, null);
            } else {
                db.replaceOrThrow("parking", null, parkingValues(replacement));
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static ContentValues parkingValues(Parking parking) {
        ContentValues values = position(parking.latitude(), parking.longitude());
        values.put("id", 1);
        values.put("recorded", parking.time());
        values.put("accuracy", parking.accuracy());
        return values;
    }

    List<Parking> parkingHistory() {
        List<Parking> result = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery(
            "SELECT lat, lon, recorded, accuracy FROM parking_history ORDER BY id DESC", null)) {
            while (rows.moveToNext()) {
                result.add(new Parking(rows.getDouble(0), rows.getDouble(1), rows.getLong(2), rows.getFloat(3)));
            }
        }
        return result;
    }

    Parking lastPosition() {
        try (Cursor row = getReadableDatabase().rawQuery("SELECT lat, lon, recorded, accuracy FROM last_position", null)) {
            return row.moveToFirst() ? new Parking(row.getDouble(0), row.getDouble(1), row.getLong(2), row.getFloat(3)) : null;
        }
    }

    void saveLastPosition(Parking position) {
        getWritableDatabase().replaceOrThrow("last_position", null, parkingValues(position));
    }

    List<Waypoint> waypoints(long group) {
        return readWaypoints(group == 0 ? "1" : "COALESCE(group_id, 1)=CAST(? AS INTEGER)",
            group == 0 ? null : id(group), "name COLLATE NOCASE, id");
    }

    List<Waypoint> savedMapWaypoints(long group) {
        String filter = "(session_id IS NULL OR session_id NOT IN (SELECT id FROM waypoint_sessions WHERE ended IS NULL))";
        return readWaypoints(group == 0 ? filter : filter + " AND COALESCE(group_id, 1)=CAST(? AS INTEGER)",
            group == 0 ? null : id(group), "name COLLATE NOCASE, id");
    }

    List<Waypoint> sessionWaypoints(long session) {
        return readWaypoints("session_id=?", id(session), "id");
    }

    List<Waypoint> liveWaypoints() {
        return readWaypoints("session_id IN (SELECT id FROM waypoint_sessions WHERE ended IS NULL)", null, "id");
    }

    private List<Waypoint> readWaypoints(String filter, String[] args, String order) {
        List<Waypoint> result = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT id, COALESCE(group_id, 1), name, lat, lon, "
            + "recorded, altitude, description FROM waypoints WHERE " + filter + " ORDER BY " + order, args)) {
            while (rows.moveToNext()) {
                result.add(new Waypoint(rows.getLong(0), rows.getLong(1), rows.getString(2), rows.getDouble(3),
                    rows.getDouble(4), rows.isNull(5) ? UNKNOWN_TIME : rows.getLong(5),
                    rows.isNull(6) ? null : rows.getDouble(6), rows.getString(7)));
            }
        }
        return result;
    }

    WaypointSession liveWaypointSession() {
        List<WaypointSession> sessions = waypointSessions("s.ended IS NULL");
        return sessions.isEmpty() ? null : sessions.get(0);
    }

    List<WaypointSession> waypointHistory() {
        return waypointSessions("s.ended IS NOT NULL");
    }

    private List<WaypointSession> waypointSessions(String filter) {
        List<WaypointSession> sessions = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT s.id, COALESCE(s.group_id, 1), "
            + "COALESCE(g.name, s.group_name), s.started, COUNT(w.id) FROM waypoint_sessions s "
            + "LEFT JOIN waypoint_groups g ON g.id=s.group_id LEFT JOIN waypoints w ON w.session_id=s.id "
            + "WHERE " + filter + " GROUP BY s.id ORDER BY s.id DESC", null)) {
            while (rows.moveToNext()) {
                sessions.add(new WaypointSession(rows.getLong(0), rows.getLong(1), rows.getString(2),
                    rows.getLong(3), rows.getInt(4)));
            }
        }
        return sessions;
    }

    void startWaypointSession(Group group) {
        ContentValues values = new ContentValues();
        values.put("group_id", group.id());
        values.put("group_name", group.name());
        values.put("started", System.currentTimeMillis());
        getWritableDatabase().insertOrThrow("waypoint_sessions", null, values);
    }

    void finishWaypointSession(long session) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (db.delete("waypoint_sessions", "id=? AND ended IS NULL AND NOT EXISTS "
                + "(SELECT 1 FROM waypoints WHERE session_id=waypoint_sessions.id)", id(session)) == 0) {
                ContentValues values = new ContentValues();
                values.put("ended", System.currentTimeMillis());
                db.update("waypoint_sessions", values, "id=? AND ended IS NULL", id(session));
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    boolean appendLiveWaypoint(long session, String name, double lat, double lon, long time, Double altitude) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            WaypointSession active = liveWaypointSession();
            if (active == null || active.id() != session) {
                return false;
            }
            String label = name.isEmpty() ? "Waypoint " + (active.points() + 1) : name;
            ContentValues values = waypointValues(new Waypoint(0, active.group(), label, lat, lon, time, altitude, ""));
            values.put("session_id", session);
            db.insertOrThrow("waypoints", null, values);
            db.setTransactionSuccessful();
            return true;
        } finally {
            db.endTransaction();
        }
    }

    long createTrack(int interval) {
        return insertTrack(getWritableDatabase(), System.currentTimeMillis(), "", false, interval);
    }

    private static long insertTrack(SQLiteDatabase db, long started, String name, boolean imported, int interval) {
        ContentValues values = new ContentValues();
        values.put("started", started);
        values.put("name", name);
        values.put("imported", imported ? 1 : 0);
        values.put("interval_seconds", interval);
        return db.insertOrThrow("tracks", null, values);
    }

    void appendFix(long track, Fix fix) {
        insertFix(getWritableDatabase(), track, fix);
    }

    private static void insertFix(SQLiteDatabase db, long track, Fix fix) {
        ContentValues values = position(fix.latitude(), fix.longitude());
        values.put("track_id", track);
        values.put("recorded", fix.time());
        values.put("elapsed_ms", fix.elapsedMillis());
        values.put("segment_start", fix.segmentStart() ? 1 : 0);
        values.put("accuracy", fix.accuracy());
        values.put("altitude", fix.altitude());
        values.put("speed", fix.speed());
        values.put("external", fix.external() ? 1 : 0);
        db.insertOrThrow("fixes", null, values);
    }

    void appendPause(long track, NativeTrack.Pause pause) {
        insertPause(getWritableDatabase(), track, pause);
    }

    private static void insertPause(SQLiteDatabase db, long track, NativeTrack.Pause pause) {
        ContentValues values = new ContentValues();
        values.put("track_id", track);
        values.put("after_points", pause.afterPoints());
        values.put("began", pause.start());
        values.put("ended", pause.end());
        db.insertOrThrow("track_pauses", null, values);
    }

    NativeTrack.Data nativeTrack(long track) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor row = db.rawQuery("SELECT started, interval_seconds FROM tracks WHERE id=?", id(track));
             Cursor pauses = db.rawQuery("SELECT after_points, began, ended FROM track_pauses WHERE track_id=? ORDER BY id", id(track))) {
            if (!row.moveToFirst()) {
                return null;
            }
            List<NativeTrack.Pause> events = new ArrayList<>();
            while (pauses.moveToNext()) {
                events.add(new NativeTrack.Pause(pauses.getInt(0), pauses.getLong(1), pauses.getLong(2)));
            }
            return new NativeTrack.Data(row.getLong(0), row.getInt(1), fixes(track), events);
        }
    }

    long importNativeTrack(NativeTrack.Data data, String name) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            long track = insertTrack(db, data.started(), name, true, data.interval());
            for (Fix fix : data.fixes()) {
                insertFix(db, track, fix);
            }
            for (NativeTrack.Pause pause : data.pauses()) {
                insertPause(db, track, pause);
            }
            db.setTransactionSuccessful();
            return track;
        } finally {
            db.endTransaction();
        }
    }

    void deleteEmptyTrack(long id) {
        getWritableDatabase().delete("tracks", "id=? AND NOT EXISTS (SELECT 1 FROM fixes WHERE track_id=?)",
            new String[]{Long.toString(id), Long.toString(id)});
    }

    List<Track> tracks() {
        List<Track> result = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT tracks.id, started, COUNT(fixes.id), name, imported "
            + "FROM tracks JOIN fixes ON track_id=tracks.id GROUP BY tracks.id ORDER BY tracks.id DESC", null)) {
            while (rows.moveToNext()) {
                result.add(new Track(rows.getLong(0), rows.getLong(1), rows.getInt(2), rows.getString(3), rows.getInt(4) != 0));
            }
        }
        return result;
    }

    boolean isImportedTrack(long track) {
        try (Cursor row = getReadableDatabase().rawQuery("SELECT imported FROM tracks WHERE id=?", id(track))) {
            return row.moveToFirst() && row.getInt(0) != 0;
        }
    }

    void importGpx(GpxFile.Data data, long group) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Waypoint waypoint : data.waypoints()) {
                insertWaypoint(db, new Waypoint(0, group, waypoint.name(), waypoint.latitude(), waypoint.longitude(),
                    waypoint.time(), waypoint.altitude(), waypoint.description()));
            }
            for (GpxFile.Track track : data.tracks()) {
                long started = UNKNOWN_TIME;
                for (Fix fix : track.fixes()) {
                    if (fix.time() != UNKNOWN_TIME) {
                        started = fix.time();
                        break;
                    }
                }
                long id = insertTrack(db, started, track.name(), true, 5);
                for (Fix fix : track.fixes()) {
                    insertFix(db, id, fix);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    List<Place> places(boolean favoritesOnly, String search) {
        String pattern = "%" + escapeLike(search) + "%";
        List<Place> result = new ArrayList<>();
        String favorites = favoritesOnly ? "favorite=1 AND " : "";
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT id, name, lat, lon, category, address, tags, notes, favorite, "
            + "altitude, accuracy, created, updated "
            + "FROM saved_places WHERE " + favorites
            + "(name LIKE ? ESCAPE '\\' OR category LIKE ? ESCAPE '\\' OR address LIKE ? ESCAPE '\\' "
            + "OR tags LIKE ? ESCAPE '\\' OR notes LIKE ? ESCAPE '\\') "
            + "ORDER BY favorite DESC, name COLLATE NOCASE, id", new String[]{pattern, pattern, pattern, pattern, pattern})) {
            while (rows.moveToNext()) {
                result.add(new Place(rows.getLong(0), rows.getString(1), rows.getDouble(2), rows.getDouble(3),
                    rows.getString(4), rows.getString(5), rows.getString(6), rows.getString(7), rows.getInt(8) != 0,
                    rows.isNull(9) ? null : rows.getDouble(9), rows.isNull(10) ? null : rows.getFloat(10),
                    rows.isNull(11) ? UNKNOWN_TIME : rows.getLong(11), rows.isNull(12) ? UNKNOWN_TIME : rows.getLong(12)));
            }
        }
        return result;
    }

    List<SearchResult> search(String query, int scope) {
        String escaped = escapeLike(query);
        String anywhere = "%" + escaped + "%";
        String scopeFilter = switch (scope) {
            case 1 -> "kind=1 AND ";
            case 2 -> "kind=2 AND ";
            default -> "";
        };
        List<SearchResult> results = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery(
            "WITH catalog(name, lat, lon, detail, notes, preferred, kind, group_id, item_id) AS ("
                + "SELECT name, lat, lon, trim(category || ' ' || address), tags || ' ' || notes, favorite, 1, 0, id FROM saved_places "
                + "UNION ALL SELECT w.name, w.lat, w.lon, COALESCE(g.name, 'Default'), w.description, 0, 2, "
                + "COALESCE(w.group_id, 1), w.id FROM waypoints w LEFT JOIN waypoint_groups g ON w.group_id=g.id) "
                + "SELECT name, lat, lon, detail, kind, group_id FROM catalog WHERE " + scopeFilter
                + "(name LIKE ? ESCAPE '\\' OR detail LIKE ? ESCAPE '\\' OR notes LIKE ? ESCAPE '\\') "
                + "ORDER BY CASE WHEN name=? COLLATE NOCASE THEN 0 WHEN name LIKE ? ESCAPE '\\' THEN 1 ELSE 2 END, "
                + "preferred DESC, name COLLATE NOCASE, kind, item_id LIMIT 100",
            new String[]{anywhere, anywhere, anywhere, query, escaped + "%"})) {
            while (rows.moveToNext()) {
                String kind = rows.getInt(4) == 1 ? "Saved place" : "Waypoint";
                String detail = rows.getString(3);
                results.add(new SearchResult(rows.getString(0), rows.getDouble(1), rows.getDouble(2),
                    detail.isEmpty() ? kind : kind + " · " + detail, rows.getLong(5)));
            }
        }
        return results;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    void savePlace(Place place) {
        ContentValues values = position(place.latitude(), place.longitude());
        values.put("name", place.name());
        values.put("category", place.category());
        values.put("address", place.address());
        values.put("tags", place.tags());
        values.put("notes", place.notes());
        values.put("favorite", place.favorite() ? 1 : 0);
        values.put("altitude", place.altitude());
        values.put("accuracy", place.accuracy());
        values.put("created", place.created() == UNKNOWN_TIME ? null : place.created());
        values.put("updated", place.updated() == UNKNOWN_TIME ? null : place.updated());
        SQLiteDatabase db = getWritableDatabase();
        if (place.id() == 0) {
            db.insertOrThrow("saved_places", null, values);
        } else {
            db.update("saved_places", values, "id=?", id(place.id()));
        }
    }

    void deletePlace(long place) {
        getWritableDatabase().delete("saved_places", "id=?", id(place));
    }

    private static String[] id(long id) { return new String[]{Long.toString(id)}; }

    List<Fix> fixes(long track) {
        List<Fix> result = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery(
            "SELECT lat, lon, recorded, elapsed_ms, segment_start, accuracy, altitude, speed, external "
                + "FROM fixes WHERE track_id=? ORDER BY id", new String[]{Long.toString(track)})) {
            while (rows.moveToNext()) {
                result.add(fix(rows));
            }
        }
        return result;
    }

    String latestRecordingSummary() {
        TrackMetrics metrics = new TrackMetrics();
        try (Cursor rows = getReadableDatabase().rawQuery(
            "SELECT lat, lon, recorded, elapsed_ms, segment_start, accuracy, altitude, speed, external "
                + "FROM fixes WHERE track_id=(SELECT t.id FROM tracks t WHERE imported=0 AND EXISTS "
                + "(SELECT 1 FROM fixes f WHERE f.track_id=t.id) ORDER BY t.id DESC LIMIT 1) ORDER BY id", null)) {
            while (rows.moveToNext()) {
                metrics.append(fix(rows));
            }
        }
        return metrics.summary();
    }

    Fix firstFix(long track) {
        try (Cursor row = getReadableDatabase().rawQuery(
            "SELECT lat, lon, recorded, elapsed_ms, segment_start, accuracy, altitude, speed, external "
                + "FROM fixes WHERE track_id=? ORDER BY id LIMIT 1", id(track))) {
            return row.moveToFirst() ? fix(row) : null;
        }
    }

    private static Fix fix(Cursor rows) {
        return new Fix(rows.getDouble(0), rows.getDouble(1), rows.getLong(2),
            rows.isNull(3) ? null : rows.getLong(3), rows.getInt(4) != 0,
            rows.isNull(5) ? null : rows.getFloat(5), rows.isNull(6) ? null : rows.getDouble(6),
            rows.isNull(7) ? null : rows.getFloat(7), rows.getInt(8) != 0);
    }

    private static ContentValues position(double lat, double lon) {
        ContentValues values = new ContentValues();
        values.put("lat", lat);
        values.put("lon", lon);
        return values;
    }
}
