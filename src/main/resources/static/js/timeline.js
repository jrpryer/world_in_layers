/**
 * The timeline (decision D2): year by year from 1900, then month by month for the last 12 months, then Now.
 * Positions match what the server accepts in the `at` parameter: "YYYY", "YYYY-MM", or nothing for now.
 */
const FIRST_YEAR = 1900;
const RECENT_MONTHS = 12;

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
    positions.push({ at, label, kind: 'month' });
  }
  positions.push({ at: null, label: 'Now', kind: 'now' });
  return positions;
}

export function createTimeline({ onChange }) {
  const $ = (id) => document.getElementById(id);
  const root = $('timeline');
  const slider = $('timeline-slider');
  const label = $('timeline-label');
  const prev = $('timeline-prev');
  const next = $('timeline-next');
  const nowButton = $('timeline-now');
  const note = $('timeline-note');
  const ticks = $('timeline-ticks');

  const positions = buildPositions();
  const last = positions.length - 1;
  let index = last;
  let emitted = null;
  let enabled = true;
  let debounce = null;

  slider.max = String(last);
  const firstMonth = positions.findIndex((p) => p.kind === 'month');
  const tickAt = [
    ...[1900, 1925, 1950, 1975, 2000].map((y) => [positions.findIndex((p) => p.at === String(y)), String(y)]),
    [firstMonth, 'Months'],
    [last, 'Now'],
  ];
  for (const [i, text] of tickAt) {
    if (i >= 0) {
      const tick = document.createElement('span');
      tick.textContent = text;
      tick.className = `tick-${text.toLowerCase()}`;
      tick.style.left = `${(i / last) * 100}%`;
      ticks.append(tick);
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

  slider.addEventListener('input', () => {
    index = Number(slider.value);
    render();
    clearTimeout(debounce);
    debounce = setTimeout(emit, 300); // scrubbing: fetch once the slider pauses
  });
  slider.addEventListener('change', emit);
  prev.addEventListener('click', () => move(index - 1));
  next.addEventListener('click', () => move(index + 1));
  nowButton.addEventListener('click', () => move(last));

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
