import client from "./client";

interface CurrentTimeResponse {
  code: number;
  data: string;
}

/**
 * Fetch the current server time.
 * Falls back to the client clock if the request fails or the response is invalid.
 */
export async function getCurrentTime(): Promise<Date> {
  try {
    const r = await client.get<CurrentTimeResponse>("/api/time/current");
    const res = r.data;
    if (res.code === 200 && typeof res.data === "string") {
      const parsed = new Date(res.data);
      if (!Number.isNaN(parsed.getTime())) {
        return parsed;
      }
    }
  } catch {
    // Ignore network/parse errors and fall back to local time.
  }
  return new Date();
}
