const dateTime = new Intl.DateTimeFormat("pt-BR", { dateStyle: "medium", timeStyle: "medium" });

export function formatDateTime(value: string | null | undefined): string {
  if (!value) return "—";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "—" : dateTime.format(date);
}

/** "há 5 min" style label; falls back to the absolute date beyond a week. */
export function relativeTime(value: string | null | undefined, now: number = Date.now()): string {
  if (!value) return "nunca";
  const then = new Date(value).getTime();
  if (Number.isNaN(then)) return "—";
  const seconds = Math.max(0, Math.round((now - then) / 1000));
  if (seconds < 60) return "agora há pouco";
  if (seconds < 3600) return `há ${Math.floor(seconds / 60)} min`;
  if (seconds < 86_400) return `há ${Math.floor(seconds / 3600)} h`;
  if (seconds < 7 * 86_400) return `há ${Math.floor(seconds / 86_400)} d`;
  return formatDateTime(value);
}

export function humanize(value: string): string {
  return value.replaceAll("_", " ").toLowerCase().replace(/(^| )\S/g, (letter) => letter.toUpperCase());
}
