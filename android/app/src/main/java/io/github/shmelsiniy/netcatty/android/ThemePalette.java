package io.github.shmelsiniy.netcatty.android;

import java.util.Arrays;

final class ThemePalette {
    static final String DEFAULT_ID = "default";
    private static final int WHITE = 0xFFFFFFFF;
    private static final int DARK_INK = 0xFF101A24;

    boolean dark;
    int background;
    int surface;
    int selected;
    int border;
    int text;
    int muted;
    int accent;
    int onAccent;
    int control;
    int destructive;
    int onDestructive;
    int divider;
    int glassStroke;
    int[] glass;
    int[] prominentGlass;

    static ThemePalette of(boolean dark, String presetId, String accentHex) {
        String[] preset = find(dark, presetId);
        ThemePalette palette = preset == null ? defaults(dark) : fromPreset(dark, preset);
        if (accentHex != null && accentHex.matches("#[0-9a-fA-F]{6}")) {
            palette.accent = 0xFF000000 | Integer.parseInt(accentHex.substring(1), 16);
            palette.onAccent = readable(palette.accent);
        }
        return palette;
    }

    static String[] find(boolean dark, String id) {
        for (String[] preset : dark ? UiThemes.DARK : UiThemes.LIGHT) {
            if (preset[0].equals(id)) return preset;
        }
        return null;
    }

    private static ThemePalette defaults(boolean dark) {
        ThemePalette palette = new ThemePalette();
        palette.dark = dark;
        palette.background = dark ? 0xFF121925 : 0xFFE7EAEE;
        palette.surface = dark ? 0xFF181E25 : 0xFFF5F7F9;
        palette.selected = dark ? 0xFF252F3B : 0xFFD5D8DC;
        palette.border = dark ? 0xFF242D38 : 0xFFD7DDE3;
        palette.text = dark ? 0xFFEDF2F7 : 0xFF11192D;
        palette.muted = dark ? 0xFFAAB0BA : 0xFF676F7E;
        palette.accent = dark ? 0xFF38BDF8 : 0xFF0FB77F;
        palette.onAccent = dark ? DARK_INK : palette.text;
        palette.control = dark ? 0xFF202833 : WHITE;
        palette.destructive = dark ? 0xFFF87171 : 0xFFC62828;
        palette.onDestructive = dark ? DARK_INK : WHITE;
        palette.divider = 0xFF506881;
        palette.glassStroke = dark ? 0x665E7795 : 0x99FFFFFF;
        palette.glass = dark ? new int[] {0xE6293444, 0xEC1A2432} : new int[] {0xEFFFFFFF, 0xEDE4ECF3};
        palette.prominentGlass = dark ? new int[] {0xF2314054, 0xF21B2637} : new int[] {0xF8FFFFFF, 0xF2E8F0F7};
        return palette;
    }

    private static ThemePalette fromPreset(boolean dark, String[] preset) {
        ThemePalette palette = new ThemePalette();
        palette.dark = dark;
        palette.background = hsl(preset[2]);
        palette.text = hsl(preset[3]);
        int card = hsl(preset[4]);
        int secondary = hsl(preset[7]);
        palette.surface = card == palette.background ? blend(card, palette.text, 0.03f) : card;
        palette.control = dark ? blend(card, palette.text, 0.06f) : card;
        palette.selected = secondary == palette.background ? blend(secondary, palette.text, 0.1f) : secondary;
        palette.muted = hsl(preset[8]);
        palette.destructive = hsl(preset[9]);
        palette.onDestructive = hsl(preset[10]);
        palette.border = hsl(preset[11]);
        palette.accent = hsl(preset[12]);
        palette.onAccent = hsl(preset[6]);
        palette.divider = blend(palette.background, palette.muted, 0.5f);
        palette.glassStroke = dark ? alpha(blend(palette.border, palette.text, 0.25f), 0x99) : palette.border;
        if (dark) {
            palette.glass = new int[] {alpha(blend(palette.surface, palette.text, 0.08f), 0xE6),
                    alpha(blend(palette.surface, palette.text, 0.02f), 0xEC)};
            palette.prominentGlass = new int[] {alpha(blend(palette.surface, palette.text, 0.10f), 0xF2),
                    alpha(blend(palette.surface, palette.text, 0.03f), 0xF2)};
        } else {
            palette.glass = new int[] {alpha(blend(palette.surface, WHITE, 0.6f), 0xEF),
                    alpha(blend(palette.surface, secondary, 0.5f), 0xED)};
            palette.prominentGlass = new int[] {alpha(blend(palette.surface, WHITE, 0.7f), 0xF8),
                    alpha(blend(palette.surface, secondary, 0.4f), 0xF2)};
        }
        return palette;
    }

    static int hsl(String value) {
        String[] parts = value.replace("%", "").trim().split("\\s+");
        float hue = Float.parseFloat(parts[0]) % 360;
        float saturation = Float.parseFloat(parts[1]) / 100;
        float lightness = Float.parseFloat(parts[2]) / 100;
        float chroma = (1 - Math.abs(2 * lightness - 1)) * saturation;
        float second = chroma * (1 - Math.abs(hue / 60 % 2 - 1));
        float floor = lightness - chroma / 2;
        int sector = (int) (hue / 60);
        float red = sector == 0 || sector == 5 ? chroma : sector == 1 || sector == 4 ? second : 0;
        float green = sector == 1 || sector == 2 ? chroma : sector == 0 || sector == 3 ? second : 0;
        float blue = sector == 3 || sector == 4 ? chroma : sector == 2 || sector == 5 ? second : 0;
        return 0xFF000000 | channel(red + floor) << 16 | channel(green + floor) << 8 | channel(blue + floor);
    }

    private static int channel(float value) {
        return Math.max(0, Math.min(255, Math.round(value * 255)));
    }

    static int blend(int from, int to, float amount) {
        int result = 0xFF000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int start = (from >> shift) & 0xFF;
            int end = (to >> shift) & 0xFF;
            result |= Math.round(start + (end - start) * amount) << shift;
        }
        return result;
    }

    private static int alpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | alpha << 24;
    }

    static int readable(int color) {
        double luminance = 0.299 * ((color >> 16) & 0xFF) + 0.587 * ((color >> 8) & 0xFF) + 0.114 * (color & 0xFF);
        return luminance > 140 ? DARK_INK : WHITE;
    }

    String signature() {
        return Arrays.toString(new int[] {dark ? 1 : 0, background, surface, selected, border, text, muted, accent,
                onAccent, control, destructive});
    }
}
