/*
 * Copyright (C) 2010, Google Inc. and others
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Distribution License v. 1.0 which is available at
 * https://www.eclipse.org/org/documents/edl-v10.php.
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */

package org.eclipse.jgit.diff;

/**
 * Compares two {@link org.eclipse.jgit.diff.Sequence}s to create an
 * {@link org.eclipse.jgit.diff.EditList} of changes.
 * <p>
 * An algorithm's {@code diff} method must be callable from concurrent threads
 * without data collisions. This permits some algorithms to use a singleton
 * pattern, with concurrent invocations using the same singleton. Other
 * algorithms may support parameterization, in which case the caller can create
 * a unique instance per thread.
 */
public abstract class DiffAlgorithm {
	/**
	 * Supported diff algorithm
	 */
	public enum SupportedAlgorithm {
		/**
		 * Myers diff algorithm
		 */
		MYERS,

		/**
		 * Histogram diff algorithm
		 */
		HISTOGRAM
	}

	/**
	 * Get diff algorithm
	 *
	 * @param alg
	 *            the diff algorithm for which an implementation should be
	 *            returned
	 * @return an implementation of the specified diff algorithm
	 */
	public static DiffAlgorithm getAlgorithm(SupportedAlgorithm alg) {
		switch (alg) {
		case MYERS:
			return MyersDiff.INSTANCE;
		case HISTOGRAM:
			return new HistogramDiff();
		default:
			throw new IllegalArgumentException();
		}
	}

	/**
	 * Compare two sequences and identify a list of edits between them.
	 *
	 * @param <S>
	 *            type of sequence being compared.
	 * @param cmp
	 *            the comparator supplying the element equivalence function.
	 * @param a
	 *            the first (also known as old or pre-image) sequence. Edits
	 *            returned by this algorithm will reference indexes using the
	 *            'A' side: {@link org.eclipse.jgit.diff.Edit#getBeginA()},
	 *            {@link org.eclipse.jgit.diff.Edit#getEndA()}.
	 * @param b
	 *            the second (also known as new or post-image) sequence. Edits
	 *            returned by this algorithm will reference indexes using the
	 *            'B' side: {@link org.eclipse.jgit.diff.Edit#getBeginB()},
	 *            {@link org.eclipse.jgit.diff.Edit#getEndB()}.
	 * @return a modifiable edit list comparing the two sequences. If empty, the
	 *         sequences are identical according to {@code cmp}'s rules. The
	 *         result list is never null.
	 */
	public <S extends Sequence> EditList diff(
			SequenceComparator<? super S> cmp, S a, S b) {
		Edit region = cmp.reduceCommonStartEnd(a, b, coverEdit(a, b));

		switch (region.getType()) {
		case INSERT:
		case DELETE:
			return EditList.singleton(region);

		case REPLACE: {
			if (region.getLengthA() == 1 && region.getLengthB() == 1)
				return EditList.singleton(region);

			SubsequenceComparator<S> cs = new SubsequenceComparator<>(cmp);
			Subsequence<S> as = Subsequence.a(a, region);
			Subsequence<S> bs = Subsequence.b(b, region);
			EditList e = Subsequence.toBase(diffNonCommon(cs, as, bs), as, bs);
			return normalize(cmp, e, a, b);
		}

		case EMPTY:
			return new EditList(0);

		default:
			throw new IllegalStateException();
		}
	}

	private static <S extends Sequence> Edit coverEdit(S a, S b) {
		return new Edit(0, a.size(), 0, b.size());
	}

	/**
	 * Reorganize an {@link EditList} for better diff consistency.
	 * <p>
	 * {@code DiffAlgorithms} may return {@link Edit.Type#INSERT} or
	 * {@link Edit.Type#DELETE} edits that can be "shifted". For
	 * example, the deleted section
	 * <pre>
	 * -a
	 * -b
	 * -c
	 *  a
	 *  b
	 *  c
	 * </pre>
	 * can be shifted down by 1, 2 or 3 locations.
	 * <p>
	 * To avoid later merge issues, we shift such edits to a
	 * consistent location. {@code normalize} uses a simple strategy of
	 * shifting such edits to their latest possible location.
	 * <p>
	 * This strategy may not always produce an aesthetically pleasing
	 * diff. For instance, it works well with
	 * <pre>
	 *  function1 {
	 *   ...
	 *  }
	 *
	 * +function2 {
	 * + ...
	 * +}
	 * +
	 * function3 {
	 * ...
	 * }
	 * </pre>
	 * but less so for
	 * <pre>
	 *  #
	 *  # comment1
	 *  #
	 *  function1() {
	 *  }
	 *
	 *  #
	 * +# comment3
	 * +#
	 * +function3() {
	 * +}
	 * +
	 * +#
	 *  # comment2
	 *  #
	 *  function2() {
	 *  }
	 * </pre>
	 * <a href="https://github.com/mhagger/diff-slider-tools">More
	 * sophisticated strategies</a> are possible. {@code normalize}
	 * uses indentation-based shifting for text diffs and otherwise
	 * shifts edits to the end as much as possible.
	 *
	 * @param <S>
	 *            type of sequence being compared.
	 * @param cmp
	 *            the comparator supplying the element equivalence function.
	 * @param e
	 *            a modifiable edit list comparing the provided sequences.
	 * @param a
	 *            the first (also known as old or pre-image) sequence.
	 * @param b
	 *            the second (also known as new or post-image) sequence.
	 * @return a modifiable edit list with edit regions shifted to their
	 *         latest possible location. The result list is never null.
	 * @since 4.7
	 */
	private static <S extends Sequence> EditList normalize(
		SequenceComparator<? super S> cmp, EditList e, S a, S b) {
		RawText rawA = a instanceof RawText ? (RawText) a : null;
		RawText rawB = b instanceof RawText ? (RawText) b : null;
		Edit prev = null;
		for (int i = e.size() - 1; i >= 0; i--) {
			Edit cur = e.get(i);
			Edit.Type curType = cur.getType();

			int minA = i > 0 ? e.get(i - 1).endA : 0;
			int minB = i > 0 ? e.get(i - 1).endB : 0;
			int maxA = (prev == null) ? a.size() : prev.beginA;
			int maxB = (prev == null) ? b.size() : prev.beginB;

			if (curType == Edit.Type.INSERT) {
				int minShift = minShiftInsert(cmp, cur, minA, minB, b);
				int maxShift = maxShiftInsert(cmp, cur, maxA, maxB, b);
				int bestShift = selectBestShift(rawB, cur, minShift,
						maxShift);
				cur.shift(bestShift);
			} else if (curType == Edit.Type.DELETE) {
				int minShift = minShiftDelete(cmp, cur, minA, minB, a);
				int maxShift = maxShiftDelete(cmp, cur, maxA, maxB, a);
				int bestShift = selectBestShift(rawA, cur, minShift,
						maxShift);
				cur.shift(bestShift);
			}
			prev = cur;
		}
		return e;
	}

	private static <S extends Sequence> int maxShiftInsert(
			SequenceComparator<? super S> cmp, Edit cur, int maxA, int maxB,
			S b) {
		int maxShift = 0;
		while (cur.endA + maxShift < maxA && cur.endB + maxShift < maxB
				&& cmp.equals(b, cur.beginB + maxShift, b,
						cur.endB + maxShift)) {
			maxShift++;
		}
		return maxShift;
	}

	private static <S extends Sequence> int minShiftInsert(
			SequenceComparator<? super S> cmp, Edit cur, int minA, int minB,
			S b) {
		int minShift = 0;
		while (cur.beginA + minShift > minA && cur.beginB + minShift > minB
				&& cmp.equals(b, cur.beginB + minShift - 1, b,
						cur.endB + minShift - 1)) {
			minShift--;
		}
		return minShift;
	}

	private static <S extends Sequence> int maxShiftDelete(
			SequenceComparator<? super S> cmp, Edit cur, int maxA, int maxB,
			S a) {
		int maxShift = 0;
		while (cur.endA + maxShift < maxA && cur.endB + maxShift < maxB
				&& cmp.equals(a, cur.beginA + maxShift, a,
						cur.endA + maxShift)) {
			maxShift++;
		}
		return maxShift;
	}

	private static <S extends Sequence> int minShiftDelete(
			SequenceComparator<? super S> cmp, Edit cur, int minA, int minB,
			S a) {
		int minShift = 0;
		while (cur.beginA + minShift > minA && cur.beginB + minShift > minB
				&& cmp.equals(a, cur.beginA + minShift - 1, a,
						cur.endA + minShift - 1)) {
			minShift--;
		}
		return minShift;
	}

	private static final int MAX_INDENT = 200;
	private static final int MAX_BLANKS = 20;
	private static final int START_OF_FILE_PENALTY = 1;
	private static final int END_OF_FILE_PENALTY = 21;
	private static final int TOTAL_BLANK_WEIGHT = -30;
	private static final int POST_BLANK_WEIGHT = 6;
	private static final int RELATIVE_INDENT_PENALTY = -4;
	private static final int RELATIVE_INDENT_WITH_BLANK_PENALTY = 10;
	private static final int RELATIVE_OUTDENT_PENALTY = 24;
	private static final int RELATIVE_OUTDENT_WITH_BLANK_PENALTY = 17;
	private static final int RELATIVE_DEDENT_PENALTY = 23;
	private static final int RELATIVE_DEDENT_WITH_BLANK_PENALTY = 17;
	private static final int INDENT_WEIGHT = 60;
	private static final int INDENT_HEURISTIC_MAX_SLIDING = 100;

	private static int selectBestShift(RawText text, Edit edit, int minShift,
			int maxShift) {
		if (minShift == 0 && maxShift == 0) {
			return 0;
		}
		if (text == null) {
			return maxShift;
		}
		int lowerBound = Math.max(minShift,
				maxShift - INDENT_HEURISTIC_MAX_SLIDING);
		int bestShift = maxShift;
		SplitScore bestScore = null;
		for (int shift = lowerBound; shift <= maxShift; shift++) {
			SplitScore score = scoreEditShift(text, edit, shift);
			if (bestScore == null || scoreCompare(score, bestScore) <= 0) {
				bestScore = score;
				bestShift = shift;
			}
		}
		return bestShift;
	}

	private static SplitScore scoreEditShift(RawText text, Edit edit,
			int shift) {
		int start;
		int end;
		if (edit.getType() == Edit.Type.INSERT) {
			start = edit.beginB + shift;
			end = edit.endB + shift;
		} else if (edit.getType() == Edit.Type.DELETE) {
			start = edit.beginA + shift;
			end = edit.endA + shift;
		} else {
			return new SplitScore();
		}
		SplitScore score = new SplitScore();
		scoreAddSplit(text, start, score);
		scoreAddSplit(text, end, score);
		return score;
	}

	private static void scoreAddSplit(RawText text, int split,
			SplitScore score) {
		SplitMeasurement measurement = measureSplit(text, split);
		int postBlank;
		int totalBlank;
		int indent;
		boolean anyBlanks;

		if (measurement.preIndent == -1 && measurement.preBlank == 0) {
			score.penalty += START_OF_FILE_PENALTY;
		}

		if (measurement.endOfFile) {
			score.penalty += END_OF_FILE_PENALTY;
		}

		postBlank = (measurement.indent == -1)
				? 1 + measurement.postBlank
				: 0;
		totalBlank = measurement.preBlank + postBlank;

		score.penalty += TOTAL_BLANK_WEIGHT * totalBlank;
		score.penalty += POST_BLANK_WEIGHT * postBlank;

		indent = measurement.indent != -1 ? measurement.indent
				: measurement.postIndent;
		anyBlanks = totalBlank != 0;
		score.effectiveIndent += indent;

		if (indent == -1) {
			return;
		}
		if (measurement.preIndent == -1) {
			return;
		}
		if (indent > measurement.preIndent) {
			score.penalty += anyBlanks
					? RELATIVE_INDENT_WITH_BLANK_PENALTY
					: RELATIVE_INDENT_PENALTY;
		} else if (indent == measurement.preIndent) {
			return;
		} else if (measurement.postIndent != -1
				&& measurement.postIndent > indent) {
			score.penalty += anyBlanks
					? RELATIVE_OUTDENT_WITH_BLANK_PENALTY
					: RELATIVE_OUTDENT_PENALTY;
		} else {
			score.penalty += anyBlanks
					? RELATIVE_DEDENT_WITH_BLANK_PENALTY
					: RELATIVE_DEDENT_PENALTY;
		}
	}

	private static int scoreCompare(SplitScore first, SplitScore second) {
		int indentCompare = (first.effectiveIndent > second.effectiveIndent)
				? 1
				: (first.effectiveIndent < second.effectiveIndent ? -1 : 0);
		return INDENT_WEIGHT * indentCompare
				+ (first.penalty - second.penalty);
	}

	private static SplitMeasurement measureSplit(RawText text, int split) {
		SplitMeasurement measurement = new SplitMeasurement();
		if (split >= text.size()) {
			measurement.endOfFile = true;
			measurement.indent = -1;
		} else {
			measurement.endOfFile = false;
			measurement.indent = getIndent(text, split);
		}

		measurement.preBlank = 0;
		measurement.preIndent = -1;
		for (int i = split - 1; i >= 0; i--) {
			measurement.preIndent = getIndent(text, i);
			if (measurement.preIndent != -1) {
				break;
			}
			measurement.preBlank++;
			if (measurement.preBlank == MAX_BLANKS) {
				measurement.preIndent = 0;
				break;
			}
		}

		measurement.postBlank = 0;
		measurement.postIndent = -1;
		for (int i = split + 1; i < text.size(); i++) {
			measurement.postIndent = getIndent(text, i);
			if (measurement.postIndent != -1) {
				break;
			}
			measurement.postBlank++;
			if (measurement.postBlank == MAX_BLANKS) {
				measurement.postIndent = 0;
				break;
			}
		}
		return measurement;
	}

	private static int getIndent(RawText text, int idx) {
		String line = text.getString(idx);
		int indent = 0;
		for (int i = 0; i < line.length(); i++) {
			char ch = line.charAt(i);
			if (!Character.isWhitespace(ch)) {
				return indent;
			}
			if (ch == ' ') {
				indent += 1;
			} else if (ch == '\t') {
				indent += 8 - (indent % 8);
			}
			if (indent >= MAX_INDENT) {
				return MAX_INDENT;
			}
		}
		return -1;
	}

	private static class SplitMeasurement {
		private boolean endOfFile;
		private int indent;
		private int preBlank;
		private int preIndent;
		private int postBlank;
		private int postIndent;
	}

	private static class SplitScore {
		private int effectiveIndent;
		private int penalty;
	}

	/**
	 * Compare two sequences and identify a list of edits between them.
	 *
	 * This method should be invoked only after the two sequences have been
	 * proven to have no common starting or ending elements. The expected
	 * elimination of common starting and ending elements is automatically
	 * performed by the {@link #diff(SequenceComparator, Sequence, Sequence)}
	 * method, which invokes this method using
	 * {@link org.eclipse.jgit.diff.Subsequence}s.
	 *
	 * @param <S>
	 *            type of sequence being compared.
	 * @param cmp
	 *            the comparator supplying the element equivalence function.
	 * @param a
	 *            the first (also known as old or pre-image) sequence. Edits
	 *            returned by this algorithm will reference indexes using the
	 *            'A' side: {@link org.eclipse.jgit.diff.Edit#getBeginA()},
	 *            {@link org.eclipse.jgit.diff.Edit#getEndA()}.
	 * @param b
	 *            the second (also known as new or post-image) sequence. Edits
	 *            returned by this algorithm will reference indexes using the
	 *            'B' side: {@link org.eclipse.jgit.diff.Edit#getBeginB()},
	 *            {@link org.eclipse.jgit.diff.Edit#getEndB()}.
	 * @return a modifiable edit list comparing the two sequences.
	 */
	public abstract <S extends Sequence> EditList diffNonCommon(
			SequenceComparator<? super S> cmp, S a, S b);
}
