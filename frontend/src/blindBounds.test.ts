import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { accuracyBounds } from "./blindBounds";

// Written by tools/reference/blind_reads_reference.py; the Java tests read the same file.
const fixture = JSON.parse(readFileSync("../docs/blind-reads/worked-example.json", "utf8")) as {
  accuracyBounds: { agreementLow: number; agreementHigh: number; readerError: number; low: number; high: number }[];
};

/** A small seeded generator, so a failure can be reproduced. */
function seeded(seed: number) {
  return () => {
    seed = (seed + 0x6d2b79f5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

describe("how accurate the model could be", () => {
  it("matches the independent reference", () => {
    expect(fixture.accuracyBounds.length).toBeGreaterThan(0);
    for (const b of fixture.accuracyBounds) {
      const got = accuracyBounds({ low: b.agreementLow, high: b.agreementHigh }, b.readerError);
      expect(got.low).toBeCloseTo(b.low, 12);
      expect(got.high).toBeCloseTo(b.high, 12);
    }
  });

  it("cannot be broken by any truth, any number of labels, or mistakes made together", () => {
    const random = seeded(20261226);
    const pick = (n: number) => Math.floor(random() * n);
    let reachedLow = false;
    let reachedHigh = false;
    for (let trial = 0; trial < 30_000; trial++) {
      const n = 1 + pick(12);
      const labels = 2 + pick(4);
      const together = random(); // how often the model simply copies the reader, right or wrong
      const skill = random();
      let agree = 0;
      let readerWrong = 0;
      let modelRight = 0;
      for (let i = 0; i < n; i++) {
        const truth = pick(labels);
        const reader = random() < skill ? truth : pick(labels);
        const model = random() < together ? reader : pick(labels);
        agree += model === reader ? 1 : 0;
        readerWrong += reader !== truth ? 1 : 0;
        modelRight += model === truth ? 1 : 0;
      }
      const rate = agree / n;
      const bounds = accuracyBounds({ low: rate, high: rate }, readerWrong / n);
      const accuracy = modelRight / n;
      expect(accuracy).toBeGreaterThanOrEqual(bounds.low - 1e-12);
      expect(accuracy).toBeLessThanOrEqual(bounds.high + 1e-12);
      if (readerWrong > 0 && bounds.low > 0) reachedLow ||= Math.abs(accuracy - bounds.low) < 1e-12;
      if (readerWrong > 0 && bounds.high < 1) reachedHigh ||= Math.abs(accuracy - bounds.high) < 1e-12;
    }
    // Both ends are reached, so the range is as narrow as the assumption allows.
    expect(reachedLow).toBe(true);
    expect(reachedHigh).toBe(true);
  });
});
