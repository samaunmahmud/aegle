package com.aegle.dicomsr;

import java.math.BigInteger;
import java.util.UUID;

/** The UIDs Aegle writes into a Structured Report, and the one way it mints new ones. */
public final class DicomUids {

    private DicomUids() {}

    /** PS3.4 A.35.13. The IOD the IHE AI Results profile converged on for AI results. */
    public static final String COMPREHENSIVE_3D_SR = "1.2.840.10008.5.1.4.1.1.88.34";

    /** PS3.5 A.2. */
    public static final String EXPLICIT_VR_LITTLE_ENDIAN = "1.2.840.10008.1.2.1";

    /**
     * Aegle's own implementation class UID, under the 2.25 arc so it needs no registered root.
     * Derived once from the UUID 6b0c4d9a-4f6e-4f77-9f5f-3d2b8a1c0e55 and then fixed, because an
     * implementation class UID identifies the software and must not change between runs.
     */
    public static final String IMPLEMENTATION_CLASS_UID = "2.25.142291277082547597597222880693976829525";

    /** PS3.7 D.3.3.2.3: 16 characters at most. */
    public static final String IMPLEMENTATION_VERSION_NAME = "AEGLE_SR_1";

    /**
     * A new UID under the 2.25 arc, which ITU-T X.667 Annex A reserves for UIDs derived from a
     * UUID: the arc is followed by the UUID's 128 bits as a single decimal integer. A hospital
     * running Aegle therefore needs no registered organisation root before it can store a report,
     * and two instances of Aegle can mint UIDs at once without agreeing on a counter.
     *
     * <p>The result is at most 44 characters, inside the 64 the UI value representation allows.
     */
    public static String newUid() {
        UUID uuid = UUID.randomUUID();
        BigInteger high = BigInteger.valueOf(uuid.getMostSignificantBits()).and(UNSIGNED_64);
        BigInteger low = BigInteger.valueOf(uuid.getLeastSignificantBits()).and(UNSIGNED_64);
        return "2.25." + high.shiftLeft(64).or(low);
    }

    private static final BigInteger UNSIGNED_64 = new BigInteger("ffffffffffffffff", 16);
}
