package app.cortex.android;

import android.content.Context;
import android.content.SharedPreferences;

public enum PowerProfile {
    PERFORMANCE("Performance", "Prioritize responsiveness and detail."),
    NORMAL("Normal", "Balance responsiveness and battery use."),
    POWER_SAVING("Power Saving", "Reduce optional work and background activity.");

    private static final String PREFERENCES = "cortex_settings";
    private static final String KEY = "power_profile";

    final String label;
    final String description;

    PowerProfile(String label, String description) {
        this.label = label;
        this.description = description;
    }

    public static PowerProfile load(Context context) {
        String saved = preferences(context).getString(KEY, NORMAL.name());
        for (PowerProfile profile : values()) {
            if (profile.name().equals(saved)) {
                return profile;
            }
        }
        return NORMAL;
    }

    void save(Context context) {
        preferences(context).edit().putString(KEY, name()).apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }
}
