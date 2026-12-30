# Signing the exported report

`GET /api/studies/{id}/fhir` · `POST /api/studies/{id}/fhir/verify`

## What was missing

A report's `Provenance.signature` already said who verified it and when, in the shape a receiving
system expects. That records an intention. It does not let anyone downstream tell an altered
report from an unaltered one, which is what a signature is for. The README listed it as the third
thing to build next, and this is it.

## Aegle does not own the key

The key is read from wherever the hospital puts it and is **never generated here**. A key Aegle
made up would prove only that Aegle had signed something — the same assurance the database already
gives, wearing cryptography as a costume. If a hospital holds the key, a signature says the report
left Aegle unaltered *and* that the hospital's own system stands behind it; if Aegle holds it, it
says neither.

Where no key is configured, reports go out exactly as before, unsigned, and the export says so.
A report that merely looks signed is worse than one that plainly is not.

```properties
aegle.report-signing.private-key=/run/secrets/report-signing.pk8   # PKCS#8, DER or PEM
aegle.report-signing.public-key=/etc/aegle/report-signing.pub      # for the verify endpoint
aegle.report-signing.key-id=ward-key-1                             # travels as the JWS kid
```

The algorithm comes from the key, not from configuration: a hospital supplies a key, not an
algorithm name, and letting the two be set separately only creates a way for them to disagree.
EC P-256 signs ES256; RSA (2048 bits or more) signs RS256. Anything else is refused at startup
rather than on the first export, because finding out that a key cannot sign should not happen in
front of a patient.

## Signing a document that contains its own signature

The signature lives inside the bundle it signs, so it cannot be part of what is signed. The bundle
is signed with `data` and `sigFormat` absent, and they are written in afterwards; verification
takes them back out and checks what is left.

## Why there is a canonical form

A signature is over bytes, but what travels is a FHIR resource, and two systems serialising the
same resource do not produce the same bytes. JSON says nothing about the order of an object's
members, the whitespace between them, or how a decimal is written. Sign the bytes this server
happened to emit and the signature breaks the first time anything reads the bundle and writes it
out again — which is the normal life of a FHIR resource.

So both sides agree a canonical form: a deliberately small subset of RFC 8785, with members sorted
by UTF-16 code unit and no insignificant whitespace.

Numbers are where a canonicaliser usually goes wrong, because the full scheme needs ECMAScript's
number formatting and a double near the edges of that has more than one plausible text. Aegle does
not need the general case — the only decimals in a report are probabilities, already rounded to
four places — so the rule is narrow and **enforced rather than assumed**: a plain decimal, no
exponent, no trailing zeros, and anything that cannot be written that way is refused outright.
A signature over bytes nobody can reproduce is worse than no signature.

## The detail that catches people out

Java's `SHA256withECDSA` produces a DER sequence of two integers, variable length, sometimes with
a leading zero byte to keep a value positive. JWS does not want that: ES256 is a fixed 64 bytes,
`r` and `s` each padded to 32. Hand the DER straight to a JWS reader and every other implementation
rejects it — and it fails in a way that looks exactly like a wrong key. Both directions are
converted, and a test signs two hundred times to catch the short-component case, because whether
`r` needs padding depends on the signature and most attempts work by luck.

## How it is known to be right

The signatures in `report-signing-example.json` were produced by an **independent Python
implementation** (the `cryptography` library), so the Java is checked against something that did
not come from the same head. Both algorithms were also tested in the other direction during
development — Java signed, Python verified — which is the check that actually catches the ECDSA
encoding bug.

Only public keys are in the repository. No private key ships, and the round-trip tests generate
their own as they run.

## What this still does not do

- **No certificate chain.** The signature says these bytes were signed by the holder of a key. It
  does not say who that is. A receiving system has to be told the public key out of band; binding
  it to a named organisation needs an X.509 chain the hospital's PKI issues.
- **No timestamp authority.** `when` is Aegle's clock. Proving a report existed at a time, against
  a hospital that might later disagree, needs a third party to countersign.
- **The DICOM SR export is unsigned.** DICOM has its own digital signature structures; this covers
  the FHIR bundle only.
