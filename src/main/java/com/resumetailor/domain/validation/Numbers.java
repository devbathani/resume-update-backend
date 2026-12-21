package com.resumetailor.domain.validation;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds numbers in text and normalizes them, so "1.2M", "1,200,000" and "1.2 million" compare equal,
 * and "40%" equals "40 percent". Words like "two" are not numbers here.
 */
public final class Numbers {

    public record Found(String raw, double value) {
    }

    private static final Pattern NUMBER = Pattern.compile(
            "(?<![\\w.])(\\d{1,3}(?:,\\d{3})+|\\d+(?:\\.\\d+)?)\\s*(k|K|m|M|mn|b|B|bn|thousand|million|billion|lakh|lakhs|crore|crores|cr)?(\\s*%|x(?![a-zA-Z]))?(?![a-zA-Z0-9])");

    private Numbers() {
    }

    public static List<Found> find(String text) {
        List<Found> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        Matcher m = NUMBER.matcher(text);
        while (m.find()) {
            double value = Double.parseDouble(m.group(1).replace(",", ""));
            String unit = m.group(2);
            if (unit != null) {
                value *= switch (unit.toLowerCase()) {
                    case "k", "thousand" -> 1_000d;
                    case "m", "mn", "million" -> 1_000_000d;
                    case "b", "bn", "billion" -> 1_000_000_000d;
                    case "lakh", "lakhs" -> 100_000d;
                    case "crore", "crores", "cr" -> 10_000_000d;
                    default -> 1d;
                };
            }
            out.add(new Found(m.group().trim(), value));
        }
        return out;
    }

    public static boolean contains(List<Double> values, double value) {
        for (double v : values) {
            if (Math.abs(v - value) <= Math.max(1e-9, Math.abs(value) * 1e-9)) {
                return true;
            }
        }
        return false;
    }

    public static List<Double> values(String text) {
        return find(text).stream().map(Found::value).toList();
    }
}
