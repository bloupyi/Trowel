package com.stackmc.trowel;

import java.util.Collection;
import java.util.Locale;

/** "Did you mean": the closest known word to a typo. */
public final class Suggest {

    private Suggest() {
    }

    /** The closest candidate, or {@code null} when none is close enough to be a typo. */
    public static String closest(String typed, Collection<String> candidates) {
        String word = typed.toLowerCase(Locale.ROOT);
        int allowed = Math.max(1, Math.min(3, word.length() / 3));
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (String candidate : candidates) {
            int distance = distance(word, candidate.toLowerCase(Locale.ROOT), allowed);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return bestDistance <= allowed ? best : null;
    }

    /** " Did you mean x?", or nothing. */
    public static String hint(String typed, Collection<String> candidates) {
        String best = closest(typed, candidates);
        return best == null ? "" : " Did you mean " + best + "?";
    }

    private static volatile java.util.List<String> blocks;

    /** " Did you mean stone?" for a mistyped block name. */
    public static String block(String typed) {
        java.util.List<String> names = blocks;
        if (names == null) {
            java.util.List<String> built = new java.util.ArrayList<>();
            for (org.bukkit.Material material : org.bukkit.Material.values()) {
                if (!material.isLegacy() && material.isBlock()) {
                    built.add(material.getKey().getKey());
                }
            }
            blocks = names = built;
        }
        String bare = typed.toLowerCase(Locale.ROOT).replaceFirst("^minecraft:", "");
        int state = bare.indexOf('[');
        return hint(state < 0 ? bare : bare.substring(0, state), names);
    }

    /** Levenshtein distance with transpositions, giving up past {@code limit}. */
    static int distance(String a, String b, int limit) {
        if (Math.abs(a.length() - b.length()) > limit) {
            return limit + 1;
        }
        int[] previous2 = new int[b.length() + 1];
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            int rowMin = current[0];
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int value = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    value = Math.min(value, previous2[j - 2] + 1);
                }
                current[j] = value;
                rowMin = Math.min(rowMin, value);
            }
            if (rowMin > limit) {
                return limit + 1;
            }
            int[] spare = previous2;
            previous2 = previous;
            previous = current;
            current = spare;
        }
        return previous[b.length()];
    }
}
