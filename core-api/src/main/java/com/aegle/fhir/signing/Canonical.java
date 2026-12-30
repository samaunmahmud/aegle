package com.aegle.fhir.signing;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * One set of bytes for a bundle, so that a signature over it can be checked by somebody else.
 *
 * <p>A signature is over bytes, but what travels is a FHIR resource, and two systems serialising
 * the same resource do not produce the same bytes: JSON says nothing about the order of an
 * object's members, how much whitespace sits between them, or how a decimal is written. Sign the
 * bytes this server happened to emit and the signature breaks the moment anything reads the
 * bundle and writes it out again, which is the normal life of a FHIR resource. So both sides
 * agree a canonical form first, and sign that.
 *
 * <p>This is a deliberately small subset of RFC 8785 (JSON Canonicalization Scheme): members
 * sorted by their UTF-16 code units, no insignificant whitespace, and the shortest unambiguous
 * form of each value.
 *
 * <p>Numbers are where a canonicaliser usually goes wrong, because the full scheme requires
 * ECMAScript's number formatting, and a double near the edges of that has more than one plausible
 * text. Aegle does not need the general case: the only decimals in a report are probabilities,
 * already rounded to four places by the builder, and everything else is a whole number. So the
 * rule here is narrow and enforced rather than assumed -- a plain decimal, no exponent, no
 * trailing zeros -- and anything that cannot be written that way is refused outright. A signature
 * over bytes nobody can reproduce is worse than no signature, so this throws rather than guesses.
 *
 * <p>Pure: no Spring, no I/O, no clock.
 */
public final class Canonical {

    /** Beyond this many places a double's decimal text stops being the obvious one. */
    public static final int MAX_DECIMAL_PLACES = 6;

    private Canonical() {
    }

    /** The canonical UTF-8 bytes of a value built from maps, lists, strings, numbers and booleans. */
    public static byte[] bytes(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out);
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** The canonical form as text, for tests and for putting in an error message. */
    public static String text(Object value) {
        return new String(bytes(value), StandardCharsets.UTF_8);
    }

    private static void write(Object value, StringBuilder out) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof Map<?, ?> map) {
            writeObject(map, out);
        } else if (value instanceof Collection<?> list) {
            writeArray(list, out);
        } else if (value instanceof String text) {
            writeString(text, out);
        } else if (value instanceof Boolean flag) {
            out.append(flag.booleanValue());
        } else if (value instanceof Number number) {
            out.append(number(number));
        } else {
            throw new IllegalArgumentException(
                    "Nothing in a signed bundle may be a " + value.getClass().getName()
                            + ": the canonical form has no agreed text for it.");
        }
    }

    private static void writeObject(Map<?, ?> map, StringBuilder out) {
        List<String> keys = new ArrayList<>();
        for (Object key : map.keySet()) {
            if (!(key instanceof String name)) {
                throw new IllegalArgumentException("A JSON member name has to be a string.");
            }
            keys.add(name);
        }
        // Sorted by UTF-16 code unit, which is what RFC 8785 asks for and what String.compareTo
        // already does. Member order is the commonest reason a re-serialised bundle stops
        // verifying, and it is invisible until it happens.
        keys.sort(String::compareTo);

        out.append('{');
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            writeString(keys.get(i), out);
            out.append(':');
            write(map.get(keys.get(i)), out);
        }
        out.append('}');
    }

    private static void writeArray(Collection<?> list, StringBuilder out) {
        out.append('[');
        boolean first = true;
        for (Object item : list) {
            if (!first) {
                out.append(',');
            }
            first = false;
            write(item, out);
        }
        out.append(']');
    }

    /**
     * The number as the shortest plain decimal that means exactly it.
     *
     * <p>Refuses anything needing an exponent, and anything beyond {@link #MAX_DECIMAL_PLACES}.
     * Both are shapes whose text two implementations might disagree about, and disagreeing about
     * one character breaks the signature with no clue as to why.
     */
    public static String number(Number number) {
        if (number instanceof Integer || number instanceof Long || number instanceof Short
                || number instanceof Byte) {
            return number.toString();
        }
        double d = number.doubleValue();
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            throw new IllegalArgumentException("A signed bundle cannot carry " + d + ".");
        }
        BigDecimal exact = new BigDecimal(Double.toString(d)).stripTrailingZeros();
        if (exact.scale() > MAX_DECIMAL_PLACES) {
            throw new IllegalArgumentException(
                    "A signed bundle cannot carry " + d + ": more than " + MAX_DECIMAL_PLACES
                            + " decimal places has no single agreed text. Round it before signing.");
        }
        if (exact.scale() < 0) {
            // stripTrailingZeros turns 100 into 1E+2, whose plain text is the one to sign.
            exact = exact.setScale(0);
        }
        return exact.toPlainString();
    }

    /** JSON string escaping, using the short forms RFC 8785 requires. */
    private static void writeString(String text, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
