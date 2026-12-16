import client from "./client";
import { logger } from "../utils/logger";
import type { Result } from "../types";

interface ChatResponse {
  code: number;
  data: {
    reply: string;
    response?: string;
    messageId?: string;
  };
  reply?: string;
}

/**
 * Chat using LangGraph + RAG (recommended)
 */
export async function chatWithLangGraph(
  message: string,
  userId?: string,
  context?: Record<string, unknown>
): Promise<ChatResponse> {
  const r = await client.post("/api/rag/langgraph/chat", {
    message,
    user_id: userId,
    context,
  });
  return r.data;
}

/**
 * Unified SSE event payload emitted by the LangGraph streaming endpoint.
 */
export interface StreamEvent {
  type: 'intent' | 'agent' | 'tool_start' | 'tool_end' | 'rag_sources' | 'token' | 'done' | 'error';
  // intent
  intent?: string;
  confidence?: number;
  // agent
  agent?: string;
  tools?: string[];
  // tool_start / tool_end
  tool?: string;
  args?: Record<string, unknown>;
  status?: string;
  duration_ms?: number;
  output?: unknown;
  // rag_sources
  sources?: string;
  chunk_count?: number;
  // token
  content?: string;
  // done
  metadata?: {
    intent?: string;
    agent?: string;
    tool_calls?: Array<{ tool: string; status: string }>;
  };
  // error
  error?: string;
}

/**
 * Stream chat via the LangGraph + RAG endpoint with real SSE support.
 *
 * Calls POST /api/rag/langgraph/stream with cookie-based auth and parses the
 * following SSE event types:
 *   - `intent`       -> onEvent({ type: 'intent', ... })
 *   - `agent`        -> onEvent({ type: 'agent', ... })
 *   - `tool_start`   -> onEvent({ type: 'tool_start', ... })
 *   - `tool_end`     -> onEvent({ type: 'tool_end', ... })
 *   - `rag_sources`  -> onEvent({ type: 'rag_sources', ... })
 *   - `token`        -> onEvent({ type: 'token', content })
 *   - `done`         -> onDone() and return
 *   - `error`        -> onError(new Error(event.error))
 *
 * Aborts automatically if no data arrives for 30 seconds.
 *
 * @param message   User's chat message text
 * @param sessionId Active chat session identifier
 * @param onEvent   Callback invoked for every parsed SSE event
 * @param onDone    Callback invoked when the stream signals completion
 * @param onError   Callback invoked on HTTP/fetch/parse errors or timeout
 * @param context   Optional additional context sent in the request body
 */
export async function streamChat(
  message: string,
  sessionId: string,
  onEvent: (event: StreamEvent) => void,
  onDone: () => void,
  onError: (error: Error) => void,
  context?: Record<string, unknown>,
  externalSignal?: AbortSignal
): Promise<{ ok: boolean; hasReceivedData: boolean }> {
  const baseURL = (import.meta.env.VITE_API_BASE as string) || "";
  const url = `${baseURL}/api/rag/langgraph/stream`;

  const headers: Record<string, string> = {
    "Content-Type": "application/json",
  };
  // Authentication is handled automatically by the browser via HttpOnly cookies.

  const controller = new AbortController();
  const STALL_TIMEOUT_MS = 30000;
  // 单条 SSE 行（无换行）的残留 buffer 上限：正常事件远小于此；后端有界队列
  // + 工具输出截断下不可能出现无换行的 1MB 数据，超限即视为协议异常。
  const MAX_BUFFER_CHARS = 1_000_000;
  let hasReceivedData = false;
  let stallTimer: ReturnType<typeof setTimeout> | null = null;
  // 区分两种 abort 来源：stall 超时（服务端静默）vs 外部取消（组件卸载等，
  // 调用方主动发起）。用于避免把用户/组件主动取消误报为"超时"。
  let abortedByStall = false;
  // 坏 JSON 只告警一次：坏块往往连续出现，逐条告警会刷屏。
  let malformedWarned = false;

  // If an external signal (e.g. from component unmount) aborts, propagate it
  // to the internal controller so the in-flight fetch is cancelled too.
  if (externalSignal) {
    if (externalSignal.aborted) {
      controller.abort();
    } else {
      externalSignal.addEventListener("abort", () => controller.abort(), { once: true });
    }
  }

  const resetStallTimer = () => {
    if (stallTimer) clearTimeout(stallTimer);
    stallTimer = setTimeout(() => {
      abortedByStall = true;
      controller.abort();
    }, STALL_TIMEOUT_MS);
  };

  try {
    resetStallTimer();
    const response = await fetch(url, {
      method: "POST",
      headers,
      body: JSON.stringify({ message, session_id: sessionId, context }),
      credentials: "include",
      signal: controller.signal,
    });

    if (!response.ok) {
      throw new Error(
        `Chat stream request failed: ${response.status} ${response.statusText}`
      );
    }

    const reader = response.body?.getReader();
    if (!reader) {
      throw new Error("ReadableStream not supported in this environment");
    }

    const decoder = new TextDecoder("utf-8");
    let buffer = "";

    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      resetStallTimer();
      buffer += decoder.decode(value, { stream: true });

      // SSE events are separated by newlines; process each complete line.
      let newlineIndex: number;
      while ((newlineIndex = buffer.indexOf("\n")) !== -1) {
        const rawLine = buffer.slice(0, newlineIndex);
        buffer = buffer.slice(newlineIndex + 1);
        const line = rawLine.replace(/\r$/, "").trim();
        if (!line || !line.startsWith("data:")) continue;
        const payload = line.slice(5).trim();
        if (!payload) continue;
        try {
          const evt = JSON.parse(payload) as StreamEvent;
          if (!evt || typeof evt.type !== "string") {
            // Ignore malformed events without a type field.
            continue;
          }
          // 仅 token（承载回复内容）才计入 hasReceivedData：
          // intent/agent/tool_start 等元数据事件不算——若流在产出任何
          // token 前失败/中断，应走 fallback 重试而非静默成功（空回复
          // 消息会被 shouldRenderMessage 过滤，用户看不到任何答复）。
          if (evt.type === "token") {
            hasReceivedData = true;
          }

          if (evt.type === "done") {
            onEvent(evt);
            if (stallTimer) clearTimeout(stallTimer);
            onDone();
            return { ok: true, hasReceivedData };
          }

          if (evt.type === "error") {
            onError(new Error(evt.error || "Chat stream error"));
            if (stallTimer) clearTimeout(stallTimer);
            return { ok: false, hasReceivedData };
          }

          onEvent(evt);
        } catch (err) {
          // Ignore malformed JSON chunks but keep the stream alive.
          // 仅首次告警（含截断的 payload 片段），避免连续坏块刷屏，
          // 同时保留线上排查线索。
          if (!malformedWarned) {
            malformedWarned = true;
            logger.warn("Malformed SSE JSON line ignored in streamChat", {
              payload: payload.slice(0, 120),
              error: err instanceof Error ? err.message : String(err),
            });
          }
        }
      }

      // 残留 buffer（无换行的未完成行）超限：正常的 SSE 事件均以换行结尾，
      // 后端 token/元数据事件远小于该上限，超限说明上游协议异常或恶意
      // 数据流，中止以免内存无界增长。
      if (buffer.length > MAX_BUFFER_CHARS) {
        throw new Error(
          `Chat stream buffer exceeded ${MAX_BUFFER_CHARS} chars without a newline — aborting`
        );
      }
    }

    // Stream ended without explicit done event.
    if (stallTimer) clearTimeout(stallTimer);
    if (hasReceivedData) {
      onDone();
      return { ok: true, hasReceivedData };
    }
    throw new Error("Chat stream ended without data");
  } catch (err) {
    if (stallTimer) clearTimeout(stallTimer);
    const error = err instanceof Error ? err : new Error(String(err));
    if (hasReceivedData) {
      onDone();
      return { ok: true, hasReceivedData };
    }
    if (error.name === "AbortError") {
      if (abortedByStall) {
        // 服务端静默 30s 触发的超时
        onError(new Error(`Chat stream timed out (no data for ${STALL_TIMEOUT_MS / 1000}s)`));
      }
      // 外部取消（组件卸载等调用方主动 abort）：不是错误，不误报"超时"，
      // 也不在即将卸载的组件上触发回调；返回值语义不变，由调用方收尾。
    } else {
      onError(error);
    }
    return { ok: false, hasReceivedData: false };
  }
}

/**
 * Get available chat modes
 */
export async function getChatModes(): Promise<Result<unknown>> {
  const r = await client.get("/api/rag/langgraph/modes");
  return r.data;
}

/**
 * Load persisted chat history for a given session.
 */
export async function getChatHistory(
  sessionId: string
): Promise<{
  code: number;
  data?: {
    session_id: string;
    messages: Array<{ role: string; content: string; timestamp?: string }>;
    message_count: number;
  };
}> {
  const r = await client.get(`/api/rag/langgraph/history/${sessionId}`);
  return r.data;
}

/**
 * Delete persisted chat history for a given session.
 */
export async function deleteChatHistory(
  sessionId: string
): Promise<{ code: number }> {
  const r = await client.delete(`/api/rag/langgraph/history/${sessionId}`);
  return r.data;
}
