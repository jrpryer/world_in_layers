/**
 * A small colour picker that opens beside what was clicked: preset colours, the device's own picker for
 * anything else, and "Reset" back to the default. Used to recolour a layer from its legend and a size-comparison
 * copy from its swatch, so the visitor can tell layers apart their own way.
 */

/** Distinct, saturated colours that read on both the light and the dark map. */
export const PRESET_COLORS = [
  '#3987e5', '#1098ad', '#2f9e44', '#82c91e', '#f2c12e', '#e8590c', '#e03131', '#d6336c', '#7048e8', '#8c5a3c',
];

let open = null; // { box, close }

/** Closes the picker if one is open. */
export function closeColorPicker() {
  open?.close();
}

/**
 * Opens the picker beside `anchor`.
 * @param current the colour in use (#rrggbb), marked in the presets and the starting point of "Custom"
 * @param onPick called with the chosen #rrggbb
 * @param onReset when given, a "Reset" button calls it (back to the default colour)
 * @param title what's being recoloured ("Colour for News impact")
 */
export function openColorPicker(anchor, { current, onPick, onReset = null, title = 'Colour' }) {
  closeColorPicker();
  const box = document.createElement('div');
  box.className = 'color-picker card';
  box.setAttribute('role', 'dialog');
  box.setAttribute('aria-label', title);
  const heading = document.createElement('p');
  heading.className = 'color-picker-title';
  heading.textContent = title;
  const swatches = document.createElement('div');
  swatches.className = 'color-picker-swatches';
  const pick = (hex) => {
    onPick(hex);
    close();
  };
  for (const hex of PRESET_COLORS) {
    const button = document.createElement('button');
    button.type = 'button';
    button.style.background = hex;
    button.setAttribute('aria-label', hex);
    button.title = hex;
    if (current && hex.toLowerCase() === current.toLowerCase()) {
      button.setAttribute('aria-pressed', 'true');
    }
    button.addEventListener('click', () => pick(hex));
    swatches.append(button);
  }
  const actions = document.createElement('div');
  actions.className = 'color-picker-actions';
  // the device's own picker, for any colour at all
  const custom = document.createElement('label');
  custom.className = 'text-button color-picker-custom';
  const input = document.createElement('input');
  input.type = 'color';
  input.value = /^#[0-9a-f]{6}$/i.test(current || '') ? current : PRESET_COLORS[0];
  input.addEventListener('change', () => pick(input.value));
  custom.append(input, document.createTextNode('Custom…'));
  actions.append(custom);
  if (onReset) {
    const reset = document.createElement('button');
    reset.type = 'button';
    reset.className = 'text-button';
    reset.textContent = 'Reset';
    reset.addEventListener('click', () => {
      onReset();
      close();
    });
    actions.append(reset);
  }
  box.append(heading, swatches, actions);
  document.body.append(box);

  // beside the anchor, kept on screen
  const at = anchor.getBoundingClientRect();
  const size = box.getBoundingClientRect();
  const left = Math.max(8, Math.min(at.left, window.innerWidth - size.width - 8));
  const below = at.bottom + 6 + size.height <= window.innerHeight - 8;
  box.style.left = `${left}px`;
  box.style.top = `${below ? at.bottom + 6 : Math.max(8, at.top - size.height - 6)}px`;

  const outside = (event) => {
    if (!box.contains(event.target) && !anchor.contains(event.target)) {
      close();
    }
  };
  const escape = (event) => {
    if (event.key === 'Escape') {
      event.stopPropagation(); // closes the picker only, not the card behind it
      close();
    }
  };
  function close() {
    box.remove();
    document.removeEventListener('pointerdown', outside, true);
    document.removeEventListener('keydown', escape, true);
    if (open?.box === box) {
      open = null;
    }
  }
  // listen from the next tick, so the click that opened the picker doesn't close it at once
  setTimeout(() => {
    document.addEventListener('pointerdown', outside, true);
    document.addEventListener('keydown', escape, true);
  });
  open = { box, close };
  swatches.querySelector('button')?.focus({ preventScroll: true });
}
