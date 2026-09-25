/** API success responses can be JSON or intentionally empty (202/204). */
export async function readJsonOrVoid<T>(response: Response): Promise<T> {
  const body = await response.text();
  if (!body) return undefined as T;
  return JSON.parse(body) as T;
}
