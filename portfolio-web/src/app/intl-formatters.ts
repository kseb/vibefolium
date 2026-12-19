// Bound retained formatter instances while reusing the same locale/options across table cells.
const capacity = 128;
const numbers = new Map<string, Intl.NumberFormat>();
const dates = new Map<string, Intl.DateTimeFormat>();
const collators = new Map<string, Intl.Collator>();

function cached<T>(values: Map<string, T>, locale: string, options: object, create: () => T): T {
  const key = locale + '|' + JSON.stringify(options, Object.keys(options).sort());
  let value = values.get(key);
  if (value !== undefined) values.delete(key);
  else value = create();
  values.set(key, value);
  if (values.size > capacity) values.delete(values.keys().next().value!);
  return value;
}

export function numberFormatter(locale: string, options: Intl.NumberFormatOptions = {}): Intl.NumberFormat {
  return cached(numbers, locale, options, () => new Intl.NumberFormat(locale, options));
}

export function dateFormatter(locale: string, options: Intl.DateTimeFormatOptions = {}): Intl.DateTimeFormat {
  return cached(dates, locale, options, () => new Intl.DateTimeFormat(locale, options));
}

export function collator(locale: string, options: Intl.CollatorOptions = {}): Intl.Collator {
  return cached(collators, locale, options, () => new Intl.Collator(locale, options));
}
