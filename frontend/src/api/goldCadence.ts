/** Gold-cadence input text -> number. Empty (or not a number) = the default, 3; an explicit 0 stays 0 (a light job). */
export function parseGoldCadence(text: string): number {
  if (text.trim() === '') return 3;
  const n = Number(text);
  return Number.isFinite(n) && n >= 0 ? Math.floor(n) : 3;
}
