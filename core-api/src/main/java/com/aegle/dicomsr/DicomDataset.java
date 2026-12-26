package com.aegle.dicomsr;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * A DICOM data set under construction, encoded as Explicit VR Little Endian.
 *
 * <p>Aegle writes exactly one kind of DICOM object — a Structured Report — and reads none, so it
 * carries no DICOM toolkit. dcm4che is 20 MB of jars and a class loader full of codecs for pixel
 * data this service never touches; the whole of the encoding an SR needs is the few hundred lines
 * here and in {@link SrReportBuilder}. The cost of that choice is that nothing but Aegle's own
 * tests says the bytes are right, so the bytes are checked against two independent readers
 * (pydicom and highdicom) in CI — see {@code tools/validate_dicom_sr.py}.
 *
 * <p>Three rules of PS3.5 do the work here:
 * <ul>
 *   <li>elements are written in ascending tag order, groups compared as unsigned;
 *   <li>a value is padded to an even length — with a space, or with NUL for UI;
 *   <li>the VRs listed in {@link #LONG_FORM} carry two reserved bytes and a 32-bit length, and
 *       every other VR carries a 16-bit length.
 * </ul>
 *
 * <p>Sequences are written with explicit lengths rather than undefined lengths with delimiter
 * items. Both are legal; explicit lengths mean a reader never has to scan for a delimiter, and
 * they made the golden files in {@code docs/dicom-sr} byte-stable.
 *
 * <p>Instances are mutable and not thread-safe; one is built and encoded inside a single request.
 */
public final class DicomDataset {

    /** VRs that PS3.5 Table 7.1-1 gives two reserved bytes and a 32-bit length. */
    private static final List<String> LONG_FORM =
            List.of("OB", "OD", "OF", "OL", "OV", "OW", "SQ", "UC", "UR", "UT", "UN");

    /** PS3.5 Table 6.2-1, for the value representations this writer uses. */
    private static final java.util.Map<String, Integer> MAX_LENGTH = java.util.Map.of(
            "AE", 16, "CS", 16, "DA", 8, "DS", 16, "DT", 26, "IS", 12, "LO", 64, "SH", 16, "UI", 64);

    private record Element(String vr, byte[] value, List<DicomDataset> items) {}

    /** Ascending tag order. Unsigned, because group 0xFFFE sorts above 0x0008, not below zero. */
    private final NavigableMap<Integer, Element> elements = new TreeMap<>(Integer::compareUnsigned);

    /**
     * Adds a string-valued element. A null or empty value is written as a zero-length element,
     * which is how DICOM says "this attribute is absent but known to be absent" for a type 2
     * attribute such as an empty Patient Name.
     */
    public DicomDataset put(int tag, String vr, String value) {
        String text = value == null ? "" : value;
        Integer max = MAX_LENGTH.get(vr);
        if (max != null && text.length() > max) {
            // A caller's bug, not a user's: a value that overruns its value representation makes
            // the whole object non-conformant, and no DICOM reader will tell you so -- pydicom and
            // highdicom both parse an over-long SH without a murmur. Values that can legitimately
            // arrive too long are cut to size by the caller (SrReportBuilder.fit), deliberately.
            throw new IllegalArgumentException(String.format(
                    "(%04X,%04X) is %s, which holds %d characters, but the value is %d",
                    tag >>> 16, tag & 0xFFFF, vr, max, text.length()));
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length % 2 == 1) {
            byte pad = "UI".equals(vr) ? (byte) 0x00 : (byte) 0x20;
            byte[] padded = new byte[bytes.length + 1];
            System.arraycopy(bytes, 0, padded, 0, bytes.length);
            padded[bytes.length] = pad;
            bytes = padded;
        }
        elements.put(tag, new Element(vr, bytes, null));
        return this;
    }

    /** Adds a binary-valued element, used only for the two bytes of FileMetaInformationVersion. */
    public DicomDataset putBytes(int tag, String vr, byte[] value) {
        elements.put(tag, new Element(vr, value.clone(), null));
        return this;
    }

    /** Adds an unsigned short (US) or unsigned long (UL) element. */
    public DicomDataset putUnsigned(int tag, String vr, long value) {
        int width = "US".equals(vr) ? 2 : 4;
        byte[] bytes = new byte[width];
        for (int i = 0; i < width; i++) {
            bytes[i] = (byte) (value >>> (8 * i));
        }
        elements.put(tag, new Element(vr, bytes, null));
        return this;
    }

    /** Adds a sequence. An empty sequence is written as a zero-length SQ, which is legal. */
    public DicomDataset putSequence(int tag, List<DicomDataset> items) {
        elements.put(tag, new Element("SQ", null, List.copyOf(items)));
        return this;
    }

    /** Adds a sequence holding exactly one item, the common shape in an SR. */
    public DicomDataset putItem(int tag, DicomDataset item) {
        return putSequence(tag, List.of(item));
    }

    /** True when the element is present, whatever its length. */
    public boolean has(int tag) {
        return elements.containsKey(tag);
    }

    /** The encoded data set, without file meta information. */
    public byte[] encode() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (var entry : elements.entrySet()) {
            writeElement(out, entry.getKey(), entry.getValue());
        }
        return out.toByteArray();
    }

    private static void writeElement(ByteArrayOutputStream out, int tag, Element element) {
        byte[] value = element.items() == null ? element.value() : encodeItems(element.items());
        writeShort(out, tag >>> 16);
        writeShort(out, tag & 0xFFFF);
        out.writeBytes(element.vr().getBytes(StandardCharsets.US_ASCII));
        if (LONG_FORM.contains(element.vr())) {
            writeShort(out, 0);
            writeLong(out, value.length);
        } else {
            if (value.length > 0xFFFE) {
                throw new IllegalArgumentException(element.vr() + " value of " + value.length
                        + " bytes does not fit a 16-bit length; it needs a long-form VR");
            }
            writeShort(out, value.length);
        }
        out.writeBytes(value);
    }

    /** Item tag (FFFE,E000), explicit length, then the item's own data set. */
    private static byte[] encodeItems(List<DicomDataset> items) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (DicomDataset item : items) {
            byte[] body = item.encode();
            writeShort(out, 0xFFFE);
            writeShort(out, 0xE000);
            writeLong(out, body.length);
            out.writeBytes(body);
        }
        return out.toByteArray();
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
    }

    private static void writeLong(ByteArrayOutputStream out, long value) {
        for (int i = 0; i < 4; i++) {
            out.write((int) ((value >>> (8 * i)) & 0xFF));
        }
    }

    /**
     * Wraps a data set as a Part 10 file: 128 NUL bytes, "DICM", the file meta group, then the
     * data set. The group length in (0002,0000) counts the encoded file meta elements that
     * follow it, which is why the group is encoded twice — once to measure, once to emit.
     */
    public static byte[] toPart10File(String sopClassUid, String sopInstanceUid, DicomDataset dataset) {
        DicomDataset meta = new DicomDataset();
        meta.putBytes(0x00020001, "OB", new byte[] {0x00, 0x01});
        meta.put(0x00020002, "UI", sopClassUid);
        meta.put(0x00020003, "UI", sopInstanceUid);
        meta.put(0x00020010, "UI", DicomUids.EXPLICIT_VR_LITTLE_ENDIAN);
        meta.put(0x00020012, "UI", DicomUids.IMPLEMENTATION_CLASS_UID);
        meta.put(0x00020013, "SH", DicomUids.IMPLEMENTATION_VERSION_NAME);
        byte[] metaBytes = meta.encode();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[128]);
        out.writeBytes("DICM".getBytes(StandardCharsets.US_ASCII));
        DicomDataset groupLength = new DicomDataset();
        groupLength.putUnsigned(0x00020000, "UL", metaBytes.length);
        out.writeBytes(groupLength.encode());
        out.writeBytes(metaBytes);
        out.writeBytes(dataset.encode());
        return out.toByteArray();
    }

    /** The string value of an element, with DICOM's padding removed; null when absent. */
    public String text(int tag) {
        Element element = elements.get(tag);
        if (element == null || element.value() == null) {
            return null;
        }
        String value = new String(element.value(), StandardCharsets.UTF_8);
        return value.strip().replace("\u0000", "");
    }

    /** The items of a sequence, for tests that walk a tree they have just built. */
    public List<DicomDataset> itemsOf(int tag) {
        Element element = elements.get(tag);
        return element == null || element.items() == null ? List.of() : new ArrayList<>(element.items());
    }
}
