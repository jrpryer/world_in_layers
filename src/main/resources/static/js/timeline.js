/**
 * The timeline (decision D2): year by year from 1900, then month by month for the last 12 months, then Now.
 * Positions match what the server accepts in the `at` parameter: "YYYY", "YYYY-MM", or nothing for now.
 *
 * The track is drawn here rather than by the browser's range input, so its parts can have their own widths
 * (decision D23). While the timeline is on a year, the recent months are folded into one narrow band labelled
 * with the year ("2026"). Once it moves past the last year (onto a month, or Now), the band opens out to a
 * tick for each month and the years close up to make room, and it folds again on the way back. During a
 * drag the scale holds still and settles when the thumb is let go, so it never jumps under the pointer.
 * The real range input stays underneath, invisible, for the keyboard and screen readers. Clicking "Now" at
 * the end of the track returns to the present.
 */
const FIRST_YEAR = 1900;
const RECENT_MONTHS = 12;
const DECADE_LABELS = [1900, 1925, 1950, 1975, 2000];

/** Shares of the track's width: the recent months' band folded and open, and the gap before Now. */
const MONTHS_FOLDED = 0.035;
const MONTHS_OPEN = 0.34;
const NOW_GAP = 0.05;
/**
 * On a phone (a narrow screen), the open months take the whole track: the years go, except the last one
 * (2025), a short stub at the left edge. Sliding onto it, or stepping back with ‹, folds the months again
 * and the years come back.
 */
const COMPACT = window.matchMedia('(max-width: 760px)');
const PREVIOUS_YEAR_STUB = 0.17;
const COMPACT_FOLDED = 0.06;
const COMPACT_NOW_GAP = 0.12;

export function buildPositions(now = new Date()) {
  const year = now.getUTCFullYear();
  const month = now.getUTCMonth();
  const positions = [];
  for (let y = FIRST_YEAR; y < year; y++) {
    positions.push({ at: String(y), label: String(y), kind: 'year' });
  }
  for (let i = RECENT_MONTHS - 1; i >= 0; i--) {
    const d = new Date(Date.UTC(year, month - i, 1));
    const at = `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, '0')}`;
    const label = d.toLocaleDateString('en', { month: 'long', year: 'numeric', timeZone: 'UTC' });
    positions.push({ at, label, kind: 'month', initial: d.toLocaleDateString('en', { month: 'narrow', timeZone: 'UTC' }), year: d.getUTCFullYear() });
  }
  positions.push({ at: null, label: 'Now', kind: 'now' });
  return positions;
}

function el(tag, className, text) {
  const node = document.createElement(tag);
  node.className = className;
  if (text !== undefined) {
    node.textContent = text;
  }
  return node;
}

export function createTimeline({ onChange }) {
  const $ = (id) => document.getElementById(id);
  const root = $('timeline');
  const slider = $('timeline-slider');
  const rail = $('timeline-rail');
  const label = $('timeline-label');
  const prev = $('timeline-prev');
  const next = $('timeline-next');
  const note = $('timeline-note');
  const ticks = $('timeline-ticks');

  const positions = buildPositions();
  const last = positions.length - 1;
  const firstMonth = positions.findIndex((p) => p.kind === 'month');
  const monthCount = last - firstMonth;
  let index = last;
  let emitted = null;
  let enabled = true;
  let debounce = null;
  let open = true; // the recent months' band: open (a tick per month) or folded into the year
  let dragging = false;

  slider.max = String(last);

  /** The months' band as drawn: where it starts and how wide it is (shares of the track). */
  function bandSpan(isOpen = open) {
    if (COMPACT.matches) {
      // a phone's short track: open, the months fill it; folded, a wider band and gap so "2026" and "Now" don't touch
      return isOpen
        ? { start: PREVIOUS_YEAR_STUB, width: 1 - PREVIOUS_YEAR_STUB - COMPACT_NOW_GAP }
        : { start: 1 - COMPACT_FOLDED - COMPACT_NOW_GAP, width: COMPACT_FOLDED };
    }
    const width = isOpen ? MONTHS_OPEN : MONTHS_FOLDED;
    return { start: 1 - width - NOW_GAP, width };
  }

  /**
   * Where position i sits along the track (0-1), with the months' band open or folded. On a phone with the
   * band open, only the last year has a place (the stub at the left edge); the others are off the track (-1).
   */
  function fraction(i, isOpen = open) {
    const { start, width } = bandSpan(isOpen);
    if (i < firstMonth) {
      if (isOpen && COMPACT.matches) {
        return i === firstMonth - 1 ? 0 : -1;
      }
      return (i / firstMonth) * start;
    }
    if (i < last) {
      return start + ((i - firstMonth + 0.5) / monthCount) * width;
    }
    return 1;
  }

  // ---------------------------------------------------------------- the drawn track
  const fill = el('div', 'tl-fill');
  const band = el('div', 'tl-band');
  const thumb = el('div', 'tl-thumb');
  const monthMarks = positions.slice(firstMonth, last).map(() => el('i', 'tl-month-mark'));
  band.append(...monthMarks);
  rail.append(el('div', 'tl-line'), fill, band, thumb); // the band over the fill, so its month ticks show

  // labels under the track: decades, the months (folded: their year; open: an initial each), and Now
  const decadeLabels = DECADE_LABELS.map((y) => [positions.findIndex((p) => p.at === String(y)), el('span', `tl-label tick-${y}`, String(y))])
    .filter(([i]) => i >= 0);
  const monthPositions = positions.slice(firstMonth, last);
  const firstYear = monthPositions[0].year;
  const lastYear = monthPositions.at(-1).year;
  const yearText = firstYear === lastYear ? String(lastYear) : `${firstYear}–${String(lastYear).slice(2)}`;
  const foldedLabel = el('span', 'tl-label tl-year', yearText);
  const openYearLabel = el('span', 'tl-label tl-year-open', yearText);
  const monthLabels = monthPositions.map((p, k) => {
    const span = el('span', 'tl-label tl-month', p.initial);
    span.title = p.label;
    if (k > 0 && p.year !== monthPositions[k - 1].year) {
      span.classList.add('tl-new-year'); // January after December: the year changes here
    }
    return span;
  });
  const nowButton = el('button', 'tl-now', 'Now');
  nowButton.type = 'button';
  nowButton.title = 'Back to the present day';
  // on a phone with the months open: the stub for the year before them ("‹ 2025"), to slide back onto
  const previousYear = positions[firstMonth - 1];
  const previousLabel = el('span', 'tl-label tl-previous', `‹ ${previousYear.label}`);
  previousLabel.title = `Slide here (or press ‹) for ${previousYear.label} and the years before`;
  ticks.append(...decadeLabels.map(([, span]) => span), previousLabel, foldedLabel, openYearLabel, ...monthLabels, nowButton);

  const pct = (f) => `${(f * 100).toFixed(3)}%`;

  /** Lays the track out for the current band (open or folded); CSS animates the change. */
  function layout() {
    root.classList.toggle('months-open', open);
    root.classList.toggle('compact', COMPACT.matches);
    const { start, width: months } = bandSpan();
    band.style.left = pct(start);
    band.style.width = pct(months);
    monthMarks.forEach((mark, k) => {
      mark.style.left = pct((k + 0.5) / monthCount);
    });
    for (const [i, span] of decadeLabels) {
      span.style.left = pct(Math.max(0, fraction(i))); // off the track on a phone: faded out at the left edge
    }
    previousLabel.style.left = '0%';
    foldedLabel.style.left = pct(start + months / 2);
    openYearLabel.style.left = pct(start);
    monthLabels.forEach((span, k) => {
      span.style.left = pct(fraction(firstMonth + k));
    });
    nowButton.style.left = pct(1);
    placeThumb();
  }

  function placeThumb() {
    const f = Math.max(0, fraction(index));
    thumb.style.left = pct(f);
    fill.style.width = pct(f);
    monthLabels.forEach((span, k) => span.classList.toggle('current', firstMonth + k === index));
  }

  /** Open the months' band once the timeline is past the last year; fold it on the way back. */
  function settle() {
    const shouldOpen = index >= firstMonth;
    if (shouldOpen !== open) {
      open = shouldOpen;
      layout();
    }
  }

  function render() {
    const p = positions[index];
    slider.value = String(index);
    slider.disabled = !enabled;
    slider.setAttribute('aria-valuetext', p.label);
    label.textContent = p.label;
    prev.disabled = !enabled || index === 0;
    next.disabled = !enabled || index === last;
    nowButton.disabled = !enabled || index === last;
    root.classList.toggle('disabled', !enabled);
    if (!dragging) {
      settle();
    }
    placeThumb();
  }

  function emit() {
    clearTimeout(debounce);
    const at = positions[index].at;
    if (at !== emitted) {
      emitted = at;
      onChange(at);
    }
  }

  function move(to) {
    index = Math.max(0, Math.min(last, to));
    render();
    emit();
  }

  /** The position nearest a point on the track, on the scale as it's drawn now. */
  function indexAt(clientX) {
    const box = rail.getBoundingClientRect();
    const f = Math.max(0, Math.min(1, (clientX - box.left) / box.width));
    let best = -1;
    for (let i = 0; i <= last; i++) {
      const at = fraction(i);
      // positions off the track (the older years on a phone while the months are open) can't be picked
      if (at >= 0 && (best < 0 || Math.abs(at - f) < Math.abs(fraction(best) - f))) {
        best = i;
      }
    }
    return best;
  }

  // dragging on the drawn track (the hidden input doesn't take the pointer)
  const track = rail.parentElement;
  track.addEventListener('pointerdown', (event) => {
    if (!enabled || event.button !== 0 || event.target === nowButton) {
      return;
    }
    dragging = true;
    root.classList.add('dragging');
    track.setPointerCapture(event.pointerId);
    slider.focus({ preventScroll: true });
    index = indexAt(event.clientX);
    render();
    event.preventDefault();
  });
  track.addEventListener('pointermove', (event) => {
    if (!dragging) {
      return;
    }
    const i = indexAt(event.clientX);
    if (i !== index) {
      index = i;
      render();
      clearTimeout(debounce);
      debounce = setTimeout(emit, 300); // scrubbing: fetch once the thumb pauses
    }
  });
  const endDrag = () => {
    if (!dragging) {
      return;
    }
    dragging = false;
    root.classList.remove('dragging');
    render(); // now the band opens or folds to suit where the thumb was let go
    emit();
  };
  track.addEventListener('pointerup', endDrag);
  track.addEventListener('pointercancel', endDrag);

  // the keyboard, through the real slider: arrows, Page Up/Down, Home, End
  slider.addEventListener('input', () => {
    index = Number(slider.value);
    render();
    clearTimeout(debounce);
    debounce = setTimeout(emit, 300);
  });
  slider.addEventListener('change', emit);
  prev.addEventListener('click', () => move(index - 1));
  next.addEventListener('click', () => move(index + 1));
  nowButton.addEventListener('click', () => move(last));
  COMPACT.addEventListener('change', layout); // e.g. a phone turned sideways past the breakpoint

  layout();
  render();

  return {
    /** Moves the slider without notifying (used when restoring state from the URL). */
    setAt(at) {
      const i = positions.findIndex((p) => p.at === at);
      index = i >= 0 ? i : last;
      emitted = positions[index].at;
      render();
    },
    /** The position actually shown (an `at` the timeline doesn't know falls back to now). */
    current: () => positions[index].at,
    setEnabled(value) {
      enabled = value;
      render();
    },
    setNote(text) {
      note.textContent = text;
    },
    labelFor(at) {
      return positions.find((p) => p.at === at)?.label ?? at ?? 'Now';
    },
  };
}
