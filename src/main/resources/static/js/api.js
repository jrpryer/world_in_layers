/** Calls to the read-only server API. Errors carry the server's explanation when it gives one. */

export async function getJson(url, { signal } = {}) {
  const response = await fetch(url, { signal, headers: { Accept: 'application/json' } });
  if (!response.ok) {
    let message = `${response.status} ${response.statusText}`.trim();
    try {
      const body = await response.json();
      message = body.detail || body.message || message;
    }
    catch {
      // not JSON; keep the status text
    }
    throw new Error(message);
  }
  return response.json();
}

export const api = {
  /** Every registered layer and how to draw it. */
  layers: () => getJson('/api/layers'),

  /** One layer's GeoJSON at a timeline position (null = now), with its option values. */
  layerData(id, at, options, signal) {
    const params = new URLSearchParams(options);
    if (at) {
      params.set('at', at);
    }
    return getJson(`/api/layers/${encodeURIComponent(id)}?${params}`, { signal });
  },

  /** Leaders and per-layer sections for the country panel. Options are namespaced by layer id. */
  country(iso, at, optionsByLayer, signal) {
    const params = new URLSearchParams();
    if (at) {
      params.set('at', at);
    }
    for (const [layer, values] of Object.entries(optionsByLayer)) {
      for (const [key, value] of Object.entries(values)) {
        params.set(`${layer}.${key}`, value);
      }
    }
    return getJson(`/api/countries/${encodeURIComponent(iso)}?${params}`, { signal });
  },
};
