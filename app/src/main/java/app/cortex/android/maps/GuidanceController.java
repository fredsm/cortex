package app.cortex.android.maps;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import app.cortex.android.PowerProfile;

import java.util.Locale;
import java.util.List;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

final class GuidanceController implements LocationListener {
    record Maneuver(double along, String instruction) {}
    private static final long MAX_FIX_AGE = TimeUnit.SECONDS.toNanos(10);
    private static final String[] DIRECTIONS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};

    private final Context context;
    private final LocationManager locations;
    private final Runnable changed;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable expire = this::expireFix;
    private boolean visible;
    private boolean listening;
    private boolean arrived;
    private boolean offRoute;
    private int offRouteSamples;
    private int onRouteSamples;
    private long lastFix;
    private double progress;
    private String name;
    private String status = "";
    private GuidanceGeometry.Position target;
    private GuidanceGeometry.Position current;
    private GuidanceGeometry.Position aim;
    private GuidanceGeometry.Route route;
    private List<Maneuver> maneuvers = Collections.emptyList();

    GuidanceController(Context context, Runnable changed) {
        this.context = context;
        this.locations = context.getSystemService(LocationManager.class);
        this.changed = changed;
    }

    boolean active() { return target != null; }
    boolean arrived() { return arrived; }
    boolean hasPermission() { return TrackRecorder.hasPreciseLocation(context); }
    boolean gpsEnabled() { return locations.isProviderEnabled(LocationManager.GPS_PROVIDER); }
    String name() { return name; }
    String status() { return status; }
    GuidanceGeometry.Position target() { return target; }
    GuidanceGeometry.Position current() { return current; }
    GuidanceGeometry.Position aim() { return aim; }
    GuidanceGeometry.Route route() { return route; }

    void guide(String name, GuidanceGeometry.Position destination, GuidanceGeometry.Route route) {
        stopListening();
        this.name = name;
        this.target = destination;
        this.route = route;
        maneuvers = Collections.emptyList();
        status = "Waiting for a GPS fix…";
        current = null;
        aim = null;
        arrived = false;
        offRoute = false;
        offRouteSamples = 0;
        onRouteSamples = 0;
        progress = -1;
        attemptLocation();
    }

    void setManeuvers(List<Maneuver> steps) {
        maneuvers = steps;
    }

    void stop() {
        stopListening();
        target = null;
        route = null;
        current = null;
        aim = null;
        changed.run();
    }

    void resume() {
        visible = true;
        attemptLocation();
    }

    void pause() {
        visible = false;
        stopListening();
        if (!arrived) {
            current = null;
            aim = null;
        }
    }

    @SuppressLint("MissingPermission")
    void attemptLocation() {
        if (!active() || arrived || !visible) {
            return;
        }
        if (!hasPermission()) {
            status = "Allow precise location to start guidance.";
        } else if (!gpsEnabled()) {
            status = "Turn on device location to start guidance.";
        } else if (!listening) {
            status = "Waiting for a GPS fix…";
            try {
                long interval = switch (PowerProfile.load(context)) {
                    case PERFORMANCE -> 1_000;
                    case NORMAL -> 2_000;
                    case POWER_SAVING -> 5_000;
                };
                lastFix = 0;
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, interval, 0, this, Looper.getMainLooper());
                listening = true;
            } catch (SecurityException | IllegalArgumentException failed) {
                status = "Cortex could not start GPS guidance.";
            }
        }
        changed.run();
    }

    private void stopListening() {
        handler.removeCallbacks(expire);
        if (listening) {
            listening = false;
            locations.removeUpdates(this);
        }
    }

    @Override public void onLocationChanged(Location fix) {
        long elapsed = fix.getElapsedRealtimeNanos();
        if (!visible || !listening || !active() || arrived || elapsed <= lastFix
            || SystemClock.elapsedRealtimeNanos() - elapsed >= MAX_FIX_AGE) {
            return;
        }
        lastFix = elapsed;
        handler.removeCallbacks(expire);
        handler.postDelayed(expire, Math.max(1, TimeUnit.NANOSECONDS.toMillis(
            MAX_FIX_AGE - (SystemClock.elapsedRealtimeNanos() - elapsed))));
        if (!fix.hasAccuracy() || fix.getAccuracy() > 75) {
            current = null;
            aim = null;
            status = "Waiting for a more accurate GPS fix…";
            changed.run();
            return;
        }
        current = new GuidanceGeometry.Position(fix.getLatitude(), fix.getLongitude());
        double arrival = Math.max(12, Math.min(30, fix.getAccuracy()));
        double toTarget = GuidanceGeometry.distance(current, target);
        if (route == null) {
            if (toTarget <= arrival) {
                arrive();
            } else {
                aim = target;
                status = "Straight line  " + distance(toTarget) + " · " + direction(current, target);
            }
        } else {
            followRoute(fix.getAccuracy(), arrival, toTarget);
        }
        changed.run();
    }

    private void followRoute(float accuracy, double arrival, double toTarget) {
        GuidanceGeometry.Match match = route.match(current, progress);
        double outer = Math.max(35, accuracy * 1.5);
        double inner = Math.max(20, accuracy);
        if (match.offset() > outer) {
            onRouteSamples = 0;
            offRouteSamples = Math.min(2, offRouteSamples + 1);
            offRoute = offRoute || offRouteSamples == 2;
        } else if (match.offset() <= inner) {
            offRouteSamples = 0;
            onRouteSamples = Math.min(2, onRouteSamples + 1);
            if (onRouteSamples == 2) {
                offRoute = false;
            }
        } else {
            offRouteSamples = 0;
            onRouteSamples = 0;
        }
        if (!offRoute && match.offset() <= outer) {
            progress = match.along();
        }
        if (match.atLastSegment() && match.remaining() <= arrival && toTarget <= arrival) {
            arrive();
        } else if (offRoute || match.offset() > outer) {
            aim = match.closest();
            status = (offRoute ? "Off route" : "Join route") + " · " + distance(match.offset())
                + " to trail · " + direction(current, aim);
        } else if (match.gapAhead()) {
            aim = match.ahead();
            status = "Route gap ahead · Follow the next saved segment when reachable.";
        } else {
            aim = match.ahead();
            status = distance(match.remaining()) + " along route · " + direction(current, aim);
            for (Maneuver step : maneuvers) {
                double until = step.along() - match.along();
                if (until >= 0 && until <= 80) {
                    status += "\nIn " + distance(until) + " · " + step.instruction();
                    break;
                }
            }
        }
    }

    private void arrive() {
        status = "Arrived";
        aim = null;
        arrived = true;
        stopListening();
    }

    private void expireFix() {
        if (active() && listening) {
            current = null;
            aim = null;
            status = "GPS fix expired. Waiting for a fresh fix…";
            changed.run();
        }
    }

    @Override public void onProviderDisabled(String provider) {
        handler.removeCallbacks(expire);
        current = null;
        aim = null;
        status = "Device location is off.";
        changed.run();
    }

    @Override public void onProviderEnabled(String provider) {
        status = "Waiting for a GPS fix…";
        changed.run();
    }

    private static String distance(double meters) {
        return meters >= 1_000 ? String.format(Locale.getDefault(), "%.2f km", meters / 1_000)
            : String.format(Locale.getDefault(), "%.0f m", meters);
    }

    private static String direction(GuidanceGeometry.Position from, GuidanceGeometry.Position to) {
        int bearing = Math.round((float) GuidanceGeometry.bearing(from, to)) % 360;
        return bearing + "° " + DIRECTIONS[((bearing + 22) / 45) % DIRECTIONS.length];
    }
}
