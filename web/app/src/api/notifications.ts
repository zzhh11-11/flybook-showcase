import client from "./client"; import type { Result, NotificationItem } from "../types";
export async function getUnreadCount(): Promise<Result<number>> { const r = await client.get("/api/notifications/unread-count"); return r.data; }
export async function getNotifications(): Promise<Result<NotificationItem[]>> { const r = await client.get("/api/notifications"); return r.data; }
