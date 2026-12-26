/**
 * How accurate a model could be, given how often it agrees with a blind reader and how often that
 * reader may be wrong.
 *
 * If the model is right and the reader is right, they agree. So every study on which the model is
 * wrong is one where they differ or one where the reader is wrong too, and the model's error rate
 * can sit no further from the rate they differ at than the reader's own error rate. That holds for
 * any number of labels and however the two sets of mistakes overlap, which matters: a hard film is
 * hard for both of them.
 *
 * @param agreement   the interval on agreement, as shares from 0 to 1
 * @param readerError the most often the blind readers could be wrong. An assumption, and the
 *                    person looking at the page has to be the one who makes it
 */
export function accuracyBounds(agreement: { low: number; high: number }, readerError: number) {
  return {
    low: Math.max(0, agreement.low - readerError),
    high: Math.min(1, agreement.high + readerError),
  };
}
