package tv.dumbtv.home;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.text.TextUtils;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Where tiles come from, and which of them the user wants on the home screen. */
final class Catalog {
    static final String APPS = "apps", INPUTS = "inputs", FAVS = "favs", RECENT = "recent";
    /** The home screen rows, in their default order. Name, icon and on/off switch below. */
    static final String[] ROWS = {FAVS, RECENT, APPS, INPUTS};

    static String rowTitle(String kind) {
        switch (kind) {
            case FAVS: return "Favorites";
            case RECENT: return "Recently used";
            case APPS: return "All apps";
            default: return "Inputs";
        }
    }

    static int rowIcon(String kind) {
        switch (kind) {
            case FAVS: return Icons.STAR;
            case RECENT: return Icons.CLOCK;
            case APPS: return Icons.GRID;
            default: return Icons.INPUT;
        }
    }

    /**
     * The setting that shows or hides a row, or null for All apps, which always shows so every
     * app stays reachable from the home screen.
     */
    static Config.Choice rowSwitch(String kind) {
        if (FAVS.equals(kind)) return Config.FAVS;
        if (RECENT.equals(kind)) return Config.RECENT;
        if (INPUTS.equals(kind)) return Config.INPUTS;
        return null;
    }
    /** home.conf key: the Favorites dock, package names in dock order. */
    static final String FAVORITES = "favorites";
    /** Id of the "Add favorites" tile shown while the dock is empty. */
    static final String ADD = "+add";
    /** Id of the "Edit favorites" tile at the end of a non-empty dock. */
    static final String EDIT = "+edit";
    /** Ids of the two tiles at the end of All apps: the Appstore, and every installed app. */
    static final String STORE = "+store", LIBRARY = "+library";
    static final String APPSTORE = "com.amazon.venezia";

    /**
     * Amazon's Appstore storefront, or null when it is missing or disabled. Its launch intent
     * opens "Your Apps & Channels" instead, so the store's own entry points come first.
     */
    static Intent storeIntent(Context c) {
        PackageManager pm = c.getPackageManager();
        for (String action : new String[] {"com.amazon.venezia.ade.FEATURED_LAUNCH",
                "com.amazon.venezia.ade.ALL_CATEGORIES_LAUNCH"}) {
            Intent i = new Intent(action).setPackage(APPSTORE);
            if (i.resolveActivity(pm) != null) return i;
        }
        Intent i = pm.getLeanbackLaunchIntentForPackage(APPSTORE);
        return i != null ? i : pm.getLaunchIntentForPackage(APPSTORE);
    }

    /** Tiles that are buttons, not apps: no art to load, no moving, no menu. */
    static boolean special(Item it) {
        return it.id.startsWith("+");
    }

    private Catalog() {}

    /** Every launchable app, TV apps first; drawables are left for {@link #art}. */
    /**
     * Fire OS system screens that register a launcher entry but aren't apps anyone opens:
     * the profile screen ("Fire TV Profile UI"), Amazon's own home screen ("Home"; it has its
     * own way back in Options › More), the screensaver, the two "Downloads" file screens,
     * "System Status Monitor" and Alexa's "What Should I Watch". They cluttered the Favorites
     * picker and All apps.
     */
    static final Set<String> SYSTEM = new HashSet<>(java.util.Arrays.asList(
            "com.amazon.ftv.profilepicker", "com.amazon.tv.launcher", "com.amazon.ftv.screensaver",
            "com.android.documentsui", "com.android.providers.downloads.ui", "com.amazon.ssm",
            "com.amazon.vizzini.ftvcds"));

    static List<Item> apps(Context c) {
        PackageManager pm = c.getPackageManager();
        Map<String, Item> found = new LinkedHashMap<>();
        collect(pm, found, Intent.CATEGORY_LEANBACK_LAUNCHER, true, c.getPackageName());
        collect(pm, found, Intent.CATEGORY_LAUNCHER, false, c.getPackageName());
        List<Item> out = new ArrayList<>(found.values());
        Collator collator = Collator.getInstance();
        Collections.sort(out, (a, b) -> collator.compare(a.label.toString(), b.label.toString()));
        return out;
    }

    private static void collect(PackageManager pm, Map<String, Item> found, String category,
            boolean leanback, String self) {
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
        for (ResolveInfo ri : pm.queryIntentActivities(query, 0)) {
            ActivityInfo ai = ri.activityInfo;
            if (ai.packageName.equals(self) || found.containsKey(ai.packageName)
                    || SYSTEM.contains(ai.packageName)) continue;
            Intent launch = new Intent(Intent.ACTION_MAIN).addCategory(category)
                    .setClassName(ai.packageName, ai.name);
            Item it = new Item(ai.packageName, ri.loadLabel(pm), launch);
            it.info = ai;
            it.leanback = leanback;
            found.put(ai.packageName, it);
        }
    }

    /** Loads a banner, or an icon when the app ships no banner. Slow: call off the UI thread. */
    static void art(PackageManager pm, Item it) {
        if (it.info == null) return;
        it.banner = it.info.loadBanner(pm);
        if (it.banner == null) it.icon = it.info.loadIcon(pm);
    }

    /**
     * The first {@code max} of {@code items} whose {@code key} has not been seen yet. Some apps
     * come as two packages with one name (Fire OS has two Prime Video packages, and opening one
     * records both), and a row should show each name once.
     */
    static <T> List<T> distinct(List<T> items, Function<T, String> key, int max) {
        List<T> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (T it : items) {
            if (out.size() >= max) break;
            if (seen.add(key.apply(it).trim().toLowerCase(Locale.ROOT))) out.add(it);
        }
        return out;
    }

    /**
     * HDMI, the antenna and other inputs: HDMI first in port order, then the antenna, then the rest.
     * Apps such as Peacock or Hulu also register TV inputs for their channels; those are left out.
     */
    static List<Item> inputs(Context c, TvInputManager tv) {
        List<Item> out = new ArrayList<>();
        if (tv == null) return out;
        List<Item> antenna = new ArrayList<>(), other = new ArrayList<>();
        for (TvInputInfo in : tv.getTvInputList()) {
            boolean tuner = isAntenna(in.getId(), in.isPassthroughInput(), in.getType());
            if ((!in.isPassthroughInput() && !tuner) || in.isHidden(c)) continue;
            CharSequence label = in.loadCustomLabel(c);
            if (TextUtils.isEmpty(label)) label = tuner ? "Antenna" : in.loadLabel(c);
            Intent view = new Intent(Intent.ACTION_VIEW, tuner ? TvContract.buildChannelsUriForInput(in.getId())
                    : TvContract.buildChannelUriForPassthroughInput(in.getId()));
            Item it = new Item(in.getId(), label, view);
            it.tuner = tuner;
            it.state = tv.getInputState(in.getId());
            (in.getType() == TvInputInfo.TYPE_HDMI ? out : tuner ? antenna : other).add(it);
        }
        Collator collator = Collator.getInstance();
        Collections.sort(out, (a, b) -> collator.compare(a.label.toString(), b.label.toString()));
        Collections.sort(other, (a, b) -> collator.compare(a.label.toString(), b.label.toString()));
        out.addAll(antenna);
        out.addAll(other);
        return out;
    }

    /**
     * The TV's own antenna tuner: a tuner input that belongs to the TV's hardware. Android gives
     * hardware inputs an id ending in "/HW" and a number; an app's channels input has none.
     */
    static boolean isAntenna(String id, boolean passthrough, int type) {
        return !passthrough && type == TvInputInfo.TYPE_TUNER && id.matches(".*/HW\\d+$");
    }

    /** Channel numbers in order: "2.1" before "5.1" before "19.1", "7" before "7.2". */
    static int compareChannelNumbers(String a, String b) {
        String[] x = a.split("\\D+"), y = b.split("\\D+");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length && !x[i].isEmpty() ? Long.parseLong(x[i]) : -1;
            long q = i < y.length && !y[i].isEmpty() ? Long.parseLong(y[i]) : -1;
            if (p != q) return Long.compare(p, q);
        }
        return a.compareTo(b);
    }

    static CharSequence label(Config cfg, Item it) {
        return cfg.get("name." + it.id, it.label.toString());
    }

    static boolean shown(Config cfg, String kind, Item it) {
        if (cfg.list(kind + ".hide").contains(it.id)) return false;
        return !APPS.equals(kind) || it.leanback || cfg.list("apps.show").contains(it.id);
    }

    static void setShown(Config cfg, String kind, Item it, boolean on) {
        List<String> hide = cfg.list(kind + ".hide");
        hide.remove(it.id);
        if (!on && (it.leanback || !APPS.equals(kind))) hide.add(it.id);
        cfg.setList(kind + ".hide", hide);
        if (APPS.equals(kind) && !it.leanback) {
            List<String> show = cfg.list("apps.show");
            show.remove(it.id);
            if (on) show.add(it.id);
            cfg.setList("apps.show", show);
        }
    }

    /** The shown items, in the user's order; anything never moved keeps catalog order. */
    static List<Item> visible(Config cfg, String kind, List<Item> all) {
        List<String> order = cfg.list(kind + ".order");
        List<Item> out = new ArrayList<>();
        for (Item it : all) {
            if (shown(cfg, kind, it)) out.add(it);
        }
        Collections.sort(out, (a, b) -> Integer.compare(rank(order, a.id), rank(order, b.id)));
        return out;
    }

    private static int rank(List<String> order, String id) {
        int i = order.indexOf(id);
        return i < 0 ? Integer.MAX_VALUE : i;
    }

    /** The Favorites dock in dock order; packages no longer installed are skipped. */
    static List<Item> favorites(Config cfg, List<Item> all) {
        List<Item> out = new ArrayList<>();
        for (String id : cfg.list(FAVORITES)) {
            for (Item it : all) {
                if (it.id.equals(id)) {
                    out.add(it);
                    break;
                }
            }
        }
        return out;
    }

    static boolean isFavorite(Config cfg, Item it) {
        return cfg.list(FAVORITES).contains(it.id);
    }

    /** Adds {@code it} to the end of the dock, or takes it out. */
    static void setFavorite(Config cfg, Item it, boolean on) {
        List<String> favs = cfg.list(FAVORITES);
        favs.remove(it.id);
        if (on) favs.add(it.id);
        cfg.setList(FAVORITES, favs);
    }

    /** Saves {@code ids} as the new order, keeping the old positions of hidden items after them. */
    static void saveOrder(Config cfg, String kind, List<String> ids) {
        if (FAVS.equals(kind)) {
            // the dock is exactly what is on screen; uninstalled entries drop out here
            cfg.setList(FAVORITES, ids);
            return;
        }
        List<String> order = new ArrayList<>(ids);
        for (String id : cfg.list(kind + ".order")) {
            if (!order.contains(id)) order.add(id);
        }
        cfg.setList(kind + ".order", order);
    }
}
